import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../home/wallet_balance.dart';
import '../auth/auth_controller.dart';
import 'challenge_page.dart';
import 'challenge_badge.dart';
import 'challenge_detail_screen.dart';
import 'challenge_repository.dart';
import 'challenge_time.dart';

class ChallengeList extends ConsumerStatefulWidget {
  const ChallengeList({
    super.key,
    required this.section,
    required this.refreshVersion,
    required this.publicationRevision,
    required this.onFind,
    required this.onMyChallenges,
  });

  final ChallengeSection section;
  final int refreshVersion;
  final Object publicationRevision;
  final VoidCallback onFind, onMyChallenges;

  @override
  ConsumerState<ChallengeList> createState() => _ChallengeListState();
}

class _ListPage {
  final items = <String, ChallengeSummary>{};
  String? nextCursor, error;
  bool loading = false;
}

class _ChallengeListState extends ConsumerState<ChallengeList> {
  final pages = <ChallengeSection, _ListPage>{};

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void didUpdateWidget(ChallengeList oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.publicationRevision != widget.publicationRevision) {
      pages.remove(ChallengeSection.mine);
    }
    if (oldWidget.refreshVersion != widget.refreshVersion) {
      _load(restart: true);
    } else if (!pages.containsKey(widget.section)) {
      _load();
    }
  }

  Future<void> _load({bool restart = false}) async {
    final section = widget.section;
    final page = restart ? _ListPage() : pages[section] ?? _ListPage();
    if (page.loading) return;
    final auth = ref.read(authRepositoryProvider);
    final generation = auth.sessionGeneration;
    bool current() =>
        mounted &&
        identical(pages[section], page) &&
        generation == auth.sessionGeneration;
    setState(() {
      pages[section] = page;
      page.loading = true;
      page.error = null;
    });
    try {
      final repo = ref.read(challengeRepositoryProvider);
      final result = section == ChallengeSection.mine
          ? await repo.listMine(cursor: page.nextCursor)
          : await repo.listAvailable(cursor: page.nextCursor);
      if (!current()) return;
      setState(() {
        for (final item in result.items) {
          page.items[item.id] = item;
        }
        page.nextCursor = result.nextCursor;
        page.loading = false;
      });
    } catch (error) {
      if (!current()) return;
      setState(() {
        page.error = challengeError(error);
        page.loading = false;
      });
    }
  }

  void _openDetail(ChallengeSummary item, MyChallengeSummary? mine) {
    final openMyChallenges = widget.onMyChallenges;
    Navigator.push(
      context,
      MaterialPageRoute<void>(
        builder: (_) => ChallengeDetailScreen(
          id: item.id,
          participation: mine?.participation,
          onUnavailable: mine == null
              ? null
              : () {
                  if (mounted && widget.section == ChallengeSection.mine) {
                    _load(restart: true);
                  }
                },
          onMyChallenges: openMyChallenges,
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final page = pages[widget.section]!;
    final items = page.items.values.toList(growable: false);
    return SliverMainAxisGroup(
      slivers: [
        SliverList.builder(
          itemCount: items.length,
          itemBuilder: (context, index) {
            final item = items[index];
            final mine = item is MyChallengeSummary ? item : null;
            final count = item.maximum == null
                ? '${item.joined} ${item.joined == 1 ? 'participant' : 'participants'}'
                : '${item.joined} of ${item.maximum} participants';
            return Column(
              children: [
                ListTile(
                  key: ValueKey(item.id),
                  contentPadding: EdgeInsets.zero,
                  onTap: () => _openDetail(item, mine),
                  title: Wrap(
                    spacing: 8,
                    crossAxisAlignment: WrapCrossAlignment.center,
                    children: [
                      Text(item.title),
                      if (mine?.creator == true)
                        const ChallengeBadge('Organizer'),
                    ],
                  ),
                  subtitle: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text('${item.mode} · $count'),
                      if (mine != null) ...[
                        Text(mine.status.label),
                        if (mine.status == ChallengeStatus.open)
                          Text(
                            challengeStartCondition(
                              context,
                              mine.scheduledStart,
                            ),
                          ),
                        if (mine.refundLabel case final label?) Text(label),
                      ],
                      if (mine?.participation == ParticipationStatus.eliminated)
                        const ChallengeBadge(
                          'You were eliminated',
                          error: true,
                        ),
                    ],
                  ),
                  trailing: Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      if (mine?.refundLabel == null)
                        Text('${formatCoins(item.stake)} coins'),
                      if (mine != null)
                        const Icon(Icons.chevron_right, size: 20),
                    ],
                  ),
                ),
                const Divider(height: 1),
              ],
            );
          },
        ),
        SliverToBoxAdapter(
          child: Column(
            children: [
              if (page.loading)
                const LinearProgressIndicator()
              else if (page.error != null) ...[
                Text(page.error!),
                TextButton(onPressed: _load, child: const Text('Retry')),
              ] else if (page.nextCursor != null)
                TextButton(onPressed: _load, child: const Text('Load more'))
              else if (items.isEmpty &&
                  widget.section == ChallengeSection.mine) ...[
                const Text('No current challenges.'),
                TextButton(
                  onPressed: widget.onFind,
                  child: const Text('Find a challenge'),
                ),
              ] else if (items.isEmpty)
                const Text('No challenges available.'),
            ],
          ),
        ),
      ],
    );
  }
}
