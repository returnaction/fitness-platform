import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/network/identity_api_error.dart';
import '../home/wallet_repository.dart';
import 'challenge_detail.dart';
import 'challenge_badge.dart';
import 'challenge_page.dart';
import 'challenge_repository.dart';
import 'challenge_time.dart';
import 'join_screen.dart';
import 'join_repository.dart';

class ChallengeDetailScreen extends ConsumerStatefulWidget {
  const ChallengeDetailScreen({
    super.key,
    required this.id,
    this.programOnly = false,
    this.participation,
    this.onUnavailable,
    this.onMyChallenges,
  });
  final String id;
  final bool programOnly;
  final ParticipationStatus? participation;
  final VoidCallback? onUnavailable, onMyChallenges;
  @override
  ConsumerState<ChallengeDetailScreen> createState() => _ChallengeDetailState();
}

class _ChallengeDetailState extends ConsumerState<ChallengeDetailScreen> {
  late Future<ChallengeDetail> _detail = ref
      .read(challengeRepositoryProvider)
      .detail(widget.id);

  @override
  Widget build(BuildContext context) {
    final balance = ref.watch(walletProvider).asData?.value;
    return Scaffold(
      appBar: AppBar(
        title: const Text('Challenge'),
        actions: [
          if (balance != null)
            Padding(
              padding: const EdgeInsets.all(12),
              child: Center(child: Text('${balance.availableBalance} coins')),
            ),
        ],
      ),
      body: FutureBuilder(
        future: _detail,
        builder: (context, snapshot) {
          if (snapshot.connectionState != ConnectionState.done) {
            return const Center(child: CircularProgressIndicator());
          }
          if (snapshot.hasError) {
            final error = snapshot.error!;
            final message = switch (error) {
              IdentityApiException(code: 'challenge_not_found') =>
                'Challenge not found',
              IdentityApiException(code: 'recruitment_closed') =>
                'Recruitment closed',
              _ => null,
            };
            return PopScope<void>(
              onPopInvokedWithResult: (popped, _) {
                if (popped && message != null) widget.onUnavailable?.call();
              },
              child: Center(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(message ?? challengeError(error)),
                    if (message == null)
                      TextButton(
                        onPressed: () => setState(() {
                          _detail = ref
                              .read(challengeRepositoryProvider)
                              .detail(widget.id);
                        }),
                        child: const Text('Retry'),
                      )
                    else
                      TextButton(
                        onPressed: () => Navigator.maybePop(context),
                        child: Text(
                          widget.programOnly ? 'Back' : 'Back to list',
                        ),
                      ),
                  ],
                ),
              ),
            );
          }
          final detail = snapshot.requireData;
          final cancelled = detail.status == ChallengeStatus.cancelled;
          final closed = detail.closedReason;
          return CustomScrollView(
            slivers: [
              SliverPadding(
                padding: const EdgeInsets.all(16),
                sliver: SliverList.list(
                  children: [
                    Text(
                      detail.title,
                      style: Theme.of(context).textTheme.headlineSmall,
                    ),
                    Text('${detail.mode} · ${detail.status.label}'),
                    if (widget.participation != null && !cancelled)
                      Align(
                        alignment: Alignment.centerLeft,
                        child:
                            widget.participation ==
                                ParticipationStatus.eliminated
                            ? const ChallengeBadge(
                                'You were eliminated',
                                error: true,
                              )
                            : const Text('You participate'),
                      ),
                    if (detail.description?.isNotEmpty == true)
                      Text(detail.description!),
                    if (detail.status == ChallengeStatus.open)
                      Text(
                        challengeStartCondition(context, detail.scheduledStart),
                      ),
                    if (detail.status == ChallengeStatus.active)
                      if (detail.days.first.opensAt case final start?)
                        Text('Started: ${formatChallengeTime(context, start)}'),
                    Text(detail.refundLabel ?? 'Stake: ${detail.stake} coins'),
                    if (!widget.programOnly &&
                        (widget.participation == null || cancelled))
                      if (closed != null)
                        Text(closed)
                      else
                        _EntryButton(
                          detail: detail,
                          onMyChallenges: widget.onMyChallenges,
                        ),
                    const SizedBox(height: 12),
                    Text(
                      'Program',
                      style: Theme.of(context).textTheme.titleMedium,
                    ),
                    for (final day in detail.days)
                      ExpansionTile(
                        key: PageStorageKey(day.number),
                        initiallyExpanded: day == detail.days.first,
                        title: Text('Day ${day.number}'),
                        subtitle: day.deadlineAt == null
                            ? null
                            : Text(
                                'Deadline: ${formatChallengeTime(context, day.deadlineAt!)}',
                              ),
                        children: [
                          if (day.exercises.isEmpty)
                            const ListTile(title: Text('No exercises')),
                          for (final task in day.exercises)
                            ListTile(
                              title: Text(task.exercise),
                              subtitle: Text(
                                '${task.variation} · ${task.goal}',
                              ),
                            ),
                        ],
                      ),
                    Text(
                      'Participants · ${detail.joined}${detail.maximum == null ? '' : ' of ${detail.maximum}'}',
                    ),
                  ],
                ),
              ),
              SliverList.builder(
                itemCount: detail.participants.length,
                itemBuilder: (_, i) {
                  final person = detail.participants[i];
                  return ListTile(
                    title: Text(person.nickname),
                    trailing: person.creator ? const Text('Organizer') : null,
                  );
                },
              ),
            ],
          );
        },
      ),
    );
  }
}

class _EntryButton extends ConsumerWidget {
  const _EntryButton({required this.detail, this.onMyChallenges});
  final ChallengeDetail detail;
  final VoidCallback? onMyChallenges;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final saved = ref.watch(joinHistoryProvider);
    return saved.when(
      loading: () => const LinearProgressIndicator(),
      error: (_, _) => TextButton(
        onPressed: () => ref.invalidate(joinHistoryProvider),
        child: const Text('Reload saved entries'),
      ),
      data: (history) {
        final attempt = history.attempts
            .where((a) => a.challengeId == detail.id && a.status != 'FAILED')
            .firstOrNull;
        return FilledButton(
          onPressed: () => Navigator.push(
            context,
            MaterialPageRoute<void>(
              builder: (_) => attempt == null
                  ? JoinConfirmation(
                      challenge: detail,
                      onMyChallenges: onMyChallenges,
                    )
                  : JoinResultScreen(
                      owner: history.owner,
                      initial: attempt,
                      onMyChallenges: onMyChallenges,
                    ),
            ),
          ),
          child: Text(
            attempt == null
                ? 'Join for ${detail.stake} coins'
                : attempt.finished
                ? 'Entry result'
                : 'Check entry',
          ),
        );
      },
    );
  }
}
