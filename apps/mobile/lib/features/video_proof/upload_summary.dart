import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../auth/auth_controller.dart';
import 'capture_recovery.dart';
import 'task_preparation.dart';
import 'upload_channel.dart';

class UploadSummary extends ConsumerStatefulWidget {
  const UploadSummary({
    super.key,
    required this.taskId,
    required this.title,
    required this.goal,
    required this.notice,
  });

  final String taskId;
  final String title;
  final String goal;
  final UploadNotice notice;

  @override
  ConsumerState<UploadSummary> createState() => _UploadSummaryState();
}

class _UploadSummaryState extends ConsumerState<UploadSummary>
    with WidgetsBindingObserver {
  Timer? _network;
  Timer? _status;
  bool _offline = false;
  int _revision = 0;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _watch();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _watch();
    } else {
      _stop();
    }
  }

  @override
  void didUpdateWidget(UploadSummary oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.notice != widget.notice) _watch();
  }

  void _stop() {
    _revision++;
    _network?.cancel();
    _status?.cancel();
  }

  void _watch() {
    _stop();
    if (widget.notice.action == TaskAction.uploaded ||
        WidgetsBinding.instance.lifecycleState != AppLifecycleState.resumed) {
      return;
    }
    final revision = _revision;
    bool current() => mounted && revision == _revision;
    Future<void> checkNetwork() async {
      try {
        final online = await UploadChannel.parts.invokeMethod<bool>(
          'hasUploadNetwork',
        );
        if (current() && online != null && _offline == online) {
          setState(() => _offline = !online);
        }
      } on Exception {
        // Missing connectivity information cannot establish a failed upload.
      }
      if (current()) _network = Timer(const Duration(seconds: 3), checkNetwork);
    }

    Future<void> refresh() async {
      if (!_offline || widget.notice.action == TaskAction.verifying) {
        await ref
            .read(captureRecoveryProvider)
            .refreshUpload(
              ref.read(authRepositoryProvider),
              ref.read(identityApiClientProvider),
              widget.taskId,
              widget.notice,
              current,
            );
      }
      if (current()) _status = Timer(const Duration(seconds: 15), refresh);
    }

    if (widget.notice.action == TaskAction.resume &&
        widget.notice.localQueue &&
        !widget.notice.partLost) {
      unawaited(checkNetwork());
    } else {
      _offline = false;
    }
    _status = Timer(const Duration(seconds: 15), refresh);
  }

  @override
  void dispose() {
    _stop();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final styles = Theme.of(context).textTheme;
    final colors = Theme.of(context).colorScheme;
    final notice = widget.notice;
    final progress = notice.progress;
    final complete = notice.action == TaskAction.uploaded;
    final checking = notice.action == TaskAction.verifying;
    final offline = !complete && !checking && !notice.partLost && _offline;
    final fraction = complete
        ? 1.0
        : progress == null
        ? null
        : progress.bytes / progress.totalBytes;
    final (icon, explanation) = switch (notice.action) {
      TaskAction.uploaded => (
        Icons.check_circle_outline,
        'Все фрагменты сохранены отдельно. Результат упражнения пока не оценён.',
      ),
      TaskAction.verifying => (
        Icons.fact_check_outlined,
        'Сервер сверяет фрагменты. Приложение можно закрыть.',
      ),
      _ when notice.partLost => (
        Icons.warning_amber_outlined,
        'Ждём окончательного ответа сервера. Повторная запись недоступна.',
      ),
      _ when !notice.localQueue => (
        Icons.phone_android_outlined,
        'Чтобы продолжить загрузку, откройте приложение на устройстве, где сделана запись.',
      ),
      _ when offline => (
        Icons.cloud_off_outlined,
        'После восстановления связи отправим оставшиеся фрагменты.',
      ),
      _ => (
        Icons.cloud_upload_outlined,
        'Можно вернуться к заданиям. Загрузка продолжится в фоне.',
      ),
    };
    return ListView(
      key: const ValueKey('upload'),
      padding: const EdgeInsets.all(24),
      children: [
        Icon(icon, size: 64, color: colors.primary),
        const SizedBox(height: 16),
        Text(
          offline ? 'Ожидаем подключения к интернету' : notice.message,
          textAlign: TextAlign.center,
          style: styles.headlineSmall,
        ),
        const SizedBox(height: 12),
        Text(
          widget.title,
          textAlign: TextAlign.center,
          style: styles.titleMedium,
        ),
        Text(widget.goal, textAlign: TextAlign.center),
        const SizedBox(height: 24),
        if (fraction != null) ...[
          Wrap(
            alignment: WrapAlignment.spaceBetween,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              Text(
                complete || progress == null
                    ? '100%'
                    : '${100 * progress.bytes ~/ progress.totalBytes}%',
                style: styles.titleLarge,
              ),
              if (progress != null)
                Text('${progress.parts} из ${progress.totalParts}'),
            ],
          ),
          const SizedBox(height: 8),
          LinearProgressIndicator(
            value: fraction,
            minHeight: 8,
            borderRadius: BorderRadius.circular(4),
          ),
          const SizedBox(height: 16),
        ],
        Text(explanation, textAlign: TextAlign.center),
        const SizedBox(height: 24),
        FilledButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('К моим заданиям'),
        ),
      ],
    );
  }
}
