import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/network/identity_api_error.dart';
import '../auth/auth_controller.dart';
import '../challenges/catalog.dart';
import '../challenges/challenge_repository.dart';
import 'review_decisions.dart';
import 'review_editor.dart';
import 'review_models.dart';
import 'review_player.dart';
import 'review_repository.dart';

// A lost POST response may remove the item from the server queue. Keep only the
// command and its summary inputs, never the playback URL, until session change.
typedef _Attempt = ({
  ReviewCase review,
  ExerciseCatalog catalog,
  Decision decision,
});
final pendingReviewsProvider = Provider((ref) {
  ref.watch(moderatorAccessProvider);
  return <String, _Attempt>{};
});

class ReviewScreen extends ConsumerStatefulWidget {
  const ReviewScreen({super.key, required this.caseId});
  final String caseId;

  @override
  ConsumerState<ReviewScreen> createState() => _ReviewScreenState();
}

class _ReviewScreenState extends ConsumerState<ReviewScreen> {
  ReviewCase? _review;
  late ExerciseCatalog _catalog;
  late Observation _observed;
  Decision? _decision;
  bool _sending = false;
  bool _recorded = false;
  bool _ready = false;
  Key _playerKey = UniqueKey();
  bool _unavailable = false;
  String? _error;

  bool get _active =>
      mounted &&
      ref.read(moderatorAccessProvider) &&
      ModalRoute.of(context)!.isActive;

  @override
  void initState() {
    super.initState();
    final pending = ref.read(pendingReviewsProvider)[widget.caseId];
    if (pending == null) {
      _load();
    } else {
      _review = pending.review;
      _catalog = pending.catalog;
      _decision = pending.decision;
      _observed = pending.decision.observed ?? const Observation();
    }
  }

  Future<void> _load() async {
    setState(() => _error = null);
    try {
      final review = await ref
          .read(reviewRepositoryProvider)
          .detail(widget.caseId);
      if (!_active) return;
      final catalog = await ref.read(challengeRepositoryProvider).catalog();
      if (!_active) return;
      setState(() {
        _review = review;
        _observed = review.ai ?? const Observation();
        _catalog = catalog;
      });
    } catch (error) {
      if (!_active) return;
      if (_denied(error)) {
        _closeCase();
      } else {
        setState(() => _error = 'Не удалось загрузить задание.');
      }
    }
  }

  bool _denied(Object error) =>
      error is IdentityApiException &&
      const {401, 403, 404, 409}.contains(error.statusCode);

  void _closeCase() {
    if (!_active) return;
    setState(() => _unavailable = true);
  }

  Future<void> _choose(Verdict choice) async {
    if (!_ready || _decision != null || !_active) return;
    FocusScope.of(context).unfocus();
    final reason = switch (choice) {
      Verdict.approve => null,
      Verdict.technique => 'Нарушена техника',
      Verdict.reject => 'Неподходящее видео',
      Verdict.fail => await chooseReason(context),
    };
    // The link may expire while the reason sheet is open. The server
    // checks the admission again when recording the confirmed decision.
    if (!_active ||
        _unavailable ||
        _decision != null ||
        (choice == Verdict.fail && reason == null)) {
      return;
    }
    final review = _review!;
    final decision = Decision(
      key: ref.read(uuidProvider).v4(),
      caseId: review.caseId,
      caseVersion: review.version,
      verdict: choice.code,
      reason: reason,
      observed: choice == Verdict.reject ? null : _observed,
    );
    ref.read(pendingReviewsProvider)[review.caseId] = (
      review: review,
      catalog: _catalog,
      decision: decision,
    );
    _decision = decision;
    await _send();
  }

  Future<void> _send() async {
    if (_sending || _recorded || !_active) return;
    setState(() {
      _ready = false;
      _error = null;
      _sending = true;
    });
    try {
      await ref.read(reviewRepositoryProvider).decide(_decision!);
      if (!_active) return;
      _recorded = true;
    } catch (error) {
      if (!_active) return;
      if (_denied(error)) {
        _unavailable = true;
      } else if (error is IdentityApiException &&
          const {400, 422}.contains(error.statusCode)) {
        _decision = null;
        _playerKey = UniqueKey();
        _error = 'Решение не принято. Проверьте поля и повторите выбор.';
      } else {
        // The outcome is unknown. A retry must reuse the whole frozen command.
        return;
      }
    } finally {
      if (_active) {
        if (_recorded || _unavailable || _decision == null) {
          ref.read(pendingReviewsProvider).remove(widget.caseId);
        }
        setState(() => _sending = false);
      }
    }
  }

  Widget _notice(String message, String label, VoidCallback onPressed) =>
      Center(
        child: SingleChildScrollView(
          padding: const EdgeInsets.all(20),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            spacing: 12,
            children: [
              Text(message, textAlign: TextAlign.center),
              FilledButton(onPressed: onPressed, child: Text(label)),
            ],
          ),
        ),
      );

  Widget _body() {
    if (_unavailable) {
      return _notice(
        'Карточка недоступна или уже закрыта.',
        'Обновить очередь',
        () => Navigator.pop(context),
      );
    }
    final review = _review;
    if (review == null && _error != null) {
      return _notice(_error!, 'Повторить', _load);
    }
    if (_sending || review == null) {
      return const Center(child: CircularProgressIndicator());
    }
    if (_recorded) {
      return ReviewReceipt(
        review: review,
        catalog: _catalog,
        decision: _decision!,
      );
    }
    if (_decision case final decision?) {
      return _notice(
        'Нет подтверждения решения «${decision.reason ?? 'Засчитать'}». Можно повторить отправку с теми же данными.',
        'Повторить отправку',
        _send,
      );
    }

    final task = review.task;
    final actions = ReviewActions(onChoose: _ready ? _choose : null);
    return LayoutBuilder(
      builder: (context, constraints) {
        final inline =
            constraints.maxHeight < 450 ||
            MediaQuery.textScalerOf(context).scale(14) > 20;
        return Column(
          children: [
            Expanded(
              child: SingleChildScrollView(
                keyboardDismissBehavior:
                    ScrollViewKeyboardDismissBehavior.onDrag,
                padding: const EdgeInsets.fromLTRB(14, 4, 14, 10),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  spacing: 10,
                  children: [
                    if (_error != null)
                      Text(
                        _error!,
                        style: TextStyle(
                          color: Theme.of(context).colorScheme.error,
                        ),
                      ),
                    Row(
                      spacing: 8,
                      children: [
                        Expanded(
                          child: Text(
                            task.exerciseName,
                            style: const TextStyle(
                              fontWeight: FontWeight.w700,
                              fontSize: 23,
                            ),
                          ),
                        ),
                        ConstrainedBox(
                          constraints: BoxConstraints(
                            maxWidth: constraints.maxWidth * 0.4,
                          ),
                          child: DecoratedBox(
                            decoration: BoxDecoration(
                              color: const Color(0xffe6ecff),
                              borderRadius: BorderRadius.circular(20),
                            ),
                            child: Padding(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 12,
                                vertical: 5,
                              ),
                              child: Text(
                                task.target.label,
                                style: const TextStyle(
                                  color: Color(0xff374f9b),
                                  fontWeight: FontWeight.bold,
                                ),
                              ),
                            ),
                          ),
                        ),
                      ],
                    ),
                    Text(
                      task.instructions,
                      style: const TextStyle(color: Color(0xff5d6682)),
                    ),
                    ReviewPlayer(
                      key: _playerKey,
                      load: () =>
                          ref.read(reviewRepositoryProvider).playback(review),
                      onUnavailable: _closeCase,
                      onReady: (ready) {
                        if (_active) setState(() => _ready = ready);
                      },
                    ),
                    ReviewEditor(
                      review: review,
                      catalog: _catalog,
                      observed: _observed,
                      onChanged: (value) => setState(() => _observed = value),
                    ),
                    if (inline) actions,
                  ],
                ),
              ),
            ),
            if (!inline) actions,
          ],
        );
      },
    );
  }

  @override
  Widget build(BuildContext context) {
    if (!ref.watch(moderatorAccessProvider)) return const SizedBox.shrink();
    return PopScope(
      canPop: !_sending,
      child: Scaffold(
        backgroundColor: const Color(0xfffcfbff),
        appBar: AppBar(
          automaticallyImplyLeading: !_sending,
          titleSpacing: 0,
          title: const Text(
            'Проверка видео',
            style: TextStyle(fontSize: 16, fontWeight: FontWeight.w600),
          ),
          actions: [
            if (!_sending && !_recorded)
              TextButton(
                onPressed: () => Navigator.pop(context),
                child: const Text('К очереди'),
              ),
          ],
        ),
        body: SafeArea(child: _body()),
      ),
    );
  }
}
