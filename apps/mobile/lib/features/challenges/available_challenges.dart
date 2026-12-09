import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../home/wallet_balance.dart';
import '../home/wallet_repository.dart';
import 'challenge_page.dart';
import 'challenge_detail_screen.dart';
import 'challenge_repository.dart';

class AvailableChallenges extends ConsumerStatefulWidget {
  const AvailableChallenges({super.key});

  @override
  ConsumerState<AvailableChallenges> createState() =>
      _AvailableChallengesState();
}

class _AvailableChallengesState extends ConsumerState<AvailableChallenges> {
  final _items = <ChallengeSummary>[];
  final _ids = <String>{};
  String? _nextCursor, _error;
  bool _loading = false;
  int _request = 0;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load({bool restart = false}) async {
    if (_loading && !restart) return;
    final request = ++_request;
    setState(() {
      if (restart) {
        _nextCursor = null;
        _items.clear();
        _ids.clear();
      }
      _loading = true;
      _error = null;
    });
    try {
      final page = await ref
          .read(challengeRepositoryProvider)
          .listAvailable(cursor: _nextCursor);
      if (!mounted || request != _request) return;
      setState(() {
        _items.addAll(page.items.where((item) => _ids.add(item.id)));
        _nextCursor = page.nextCursor;
        _loading = false;
      });
    } catch (error) {
      if (!mounted || request != _request) return;
      setState(() {
        _error = challengeError(error);
        _loading = false;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final balance = ref.watch(walletProvider).asData?.value;
    return SliverMainAxisGroup(
      slivers: [
        SliverToBoxAdapter(
          child: Row(
            children: [
              Expanded(
                child: Text(
                  'Available challenges',
                  style: Theme.of(context).textTheme.titleLarge,
                ),
              ),
              if (balance != null)
                Text('${formatCoins(balance.availableBalance)} coins'),
              IconButton(
                tooltip: 'Refresh challenges',
                onPressed: () => _load(restart: true),
                icon: const Icon(Icons.refresh),
              ),
            ],
          ),
        ),
        SliverList.builder(
          itemCount: _items.length,
          itemBuilder: (context, index) {
            final item = _items[index];
            final count = item.maximum == null
                ? '${item.joined} ${item.joined == 1 ? 'participant' : 'participants'}'
                : '${item.joined} of ${item.maximum} participants';
            return ListTile(
              key: ValueKey(item.id),
              onTap: () => Navigator.push(
                context,
                MaterialPageRoute<void>(
                  builder: (_) => ChallengeDetailScreen(id: item.id),
                ),
              ),
              title: Text(item.title),
              subtitle: Text('${item.mode} · $count'),
              trailing: Text('${formatCoins(item.stake)} coins'),
            );
          },
        ),
        SliverToBoxAdapter(
          child: Column(
            children: [
              if (_loading)
                const LinearProgressIndicator()
              else if (_error != null) ...[
                Text(_error!),
                TextButton(onPressed: _load, child: const Text('Retry')),
              ] else if (_nextCursor != null)
                TextButton(onPressed: _load, child: const Text('Load more'))
              else if (_items.isEmpty)
                const Text('No challenges available.'),
            ],
          ),
        ),
      ],
    );
  }
}
