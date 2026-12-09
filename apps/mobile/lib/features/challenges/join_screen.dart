import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../auth/auth_controller.dart';
import '../home/wallet_balance.dart';
import '../home/wallet_repository.dart';
import 'challenge_page.dart';
import 'challenge_repository.dart';
import 'challenge_store.dart';
import 'join_attempt.dart';
import 'join_repository.dart';

class JoinConfirmation extends ConsumerStatefulWidget {
  const JoinConfirmation({
    super.key,
    required this.challenge,
    this.onMyChallenges,
  });
  final ChallengeSummary challenge;
  final VoidCallback? onMyChallenges;

  @override
  ConsumerState<JoinConfirmation> createState() => _ConfirmationState();
}

class _ConfirmationState extends ConsumerState<JoinConfirmation> {
  late Future<WalletBalance> wallet = _readBalance();
  Future<WalletBalance> _readBalance() =>
      ref.read(walletRepositoryProvider).getOwnWalletBalance();
  bool busy = false;
  String? failure;

  Future<void> confirm() async {
    if (busy) return;
    setState(() {
      busy = true;
      failure = null;
    });
    try {
      final auth = ref.read(authRepositoryProvider);
      final generation = auth.sessionGeneration;
      final owner = await auth.profileAccountId();
      if (!mounted || generation != auth.sessionGeneration) return;
      final attempt = await ref
          .read(joinRepositoryProvider)
          .prepare(owner, widget.challenge);
      if (!mounted || generation != auth.sessionGeneration) return;
      ref.invalidate(joinHistoryProvider);
      final openMyChallenges = widget.onMyChallenges;
      Navigator.pushReplacement(
        context,
        MaterialPageRoute<void>(
          builder: (_) => JoinResultScreen(
            owner: owner,
            initial: attempt,
            onMyChallenges: openMyChallenges,
          ),
        ),
      );
    } catch (e) {
      if (mounted) {
        setState(() {
          busy = false;
          failure = challengeError(e);
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Confirm entry')),
    body: ListView(
      padding: const EdgeInsets.all(20),
      children: [
        Text(
          widget.challenge.title,
          style: Theme.of(context).textTheme.headlineSmall,
        ),
        Text('Stake to reserve: ${widget.challenge.stake} coins'),
        FutureBuilder(
          future: wallet,
          builder: (context, snapshot) {
            if (snapshot.connectionState != ConnectionState.done) {
              return const LinearProgressIndicator();
            }
            if (snapshot.hasError) {
              return Column(
                children: [
                  const Text('Could not load your balance.'),
                  TextButton(
                    onPressed: () => setState(() {
                      wallet = _readBalance();
                    }),
                    child: const Text('Refresh balance'),
                  ),
                ],
              );
            }
            final available = snapshot.requireData.availableBalance;
            return Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text('Available: $available coins'),
                if (available >= widget.challenge.stake)
                  Text(
                    'Expected balance: ${available - widget.challenge.stake} coins',
                  ),
                const Text('Your stake stays reserved during participation.'),
                FilledButton(
                  onPressed: busy ? null : confirm,
                  child: const Text('Confirm'),
                ),
              ],
            );
          },
        ),
        if (failure != null) Text(failure!),
      ],
    ),
  );
}

class JoinResultScreen extends ConsumerStatefulWidget {
  const JoinResultScreen({
    super.key,
    required this.owner,
    required this.initial,
    this.onMyChallenges,
  });
  final String owner;
  final JoinAttempt initial;
  final VoidCallback? onMyChallenges;
  @override
  ConsumerState<JoinResultScreen> createState() => _JoinResultState();
}

class _JoinResultState extends ConsumerState<JoinResultScreen>
    with WidgetsBindingObserver {
  late JoinAttempt attempt = widget.initial;
  Object? failure;
  bool busy = false;
  Timer? timer;
  bool active = true;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    resolve();
  }

  @override
  void dispose() {
    timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    active = state == AppLifecycleState.resumed;
    timer?.cancel();
    if (active && attempt.status == 'PENDING') resolve();
  }

  Future<void> resolve() async {
    if (busy || !active) return;
    timer?.cancel();
    setState(() {
      busy = true;
      failure = null;
    });
    final auth = ref.read(authRepositoryProvider);
    final generation = auth.sessionGeneration;
    try {
      final value = await ref
          .read(joinRepositoryProvider)
          .resolve(widget.owner, attempt.key);
      if (!mounted || auth.sessionGeneration != generation) return;
      ref.invalidate(joinHistoryProvider);
      setState(() => attempt = value);
    } catch (e) {
      if (mounted && auth.sessionGeneration == generation) {
        setState(() => failure = e);
      }
    } finally {
      if (mounted) setState(() => busy = false);
      if (mounted &&
          active &&
          auth.sessionGeneration == generation &&
          attempt.status == 'PENDING' &&
          failure == null) {
        timer = Timer(const Duration(seconds: 3), resolve);
      }
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Challenge entry')),
    body: ListView(
      padding: const EdgeInsets.all(20),
      children: [
        Text(attempt.title, style: Theme.of(context).textTheme.headlineSmall),
        if (attempt.status == 'SUCCEEDED') ...[
          const Text('You have joined!'),
          Text('Stake reserved: ${attempt.stake} coins'),
        ] else if (attempt.code != null)
          Text(joinReason(attempt.code))
        else
          const Text('Checking your entry…'),
        if (attempt.finished) ...[
          if (attempt.status == 'FAILED') Text('Stake: ${attempt.stake} coins'),
          ref
              .watch(walletProvider)
              .when(
                skipLoadingOnRefresh: false,
                loading: () => const LinearProgressIndicator(),
                error: (_, _) => Column(
                  children: [
                    const Text('Could not update your balance.'),
                    TextButton(
                      onPressed: () => ref.invalidate(walletProvider),
                      child: const Text('Refresh balance'),
                    ),
                  ],
                ),
                data: (balance) => Text(
                  'Available: ${balance.availableBalance} · Locked: ${balance.lockedBalance} coins',
                ),
              ),
        ],
        if (busy) const LinearProgressIndicator(),
        if (failure != null) ...[
          Text(challengeError(failure!)),
          TextButton(
            onPressed: busy ? null : resolve,
            child: Text(
              attempt.operationId == null
                  ? 'Retry original entry'
                  : 'Check status',
            ),
          ),
        ],
        if (attempt.status == 'UNKNOWN' &&
            attempt.operationId != null &&
            failure == null)
          TextButton(
            onPressed: busy ? null : resolve,
            child: const Text('Check status'),
          ),
        TextButton(
          onPressed: () async {
            if (attempt.finished) {
              try {
                await ref
                    .read(challengeStoreProvider)
                    .change(widget.owner, (w) => w.joins.remove(attempt.key));
              } catch (_) {
                // The saved result can still be opened from the Challenges tab.
              }
              if (!context.mounted) return;
              ref.invalidate(joinHistoryProvider);
            }
            if (attempt.status == 'SUCCEEDED') widget.onMyChallenges?.call();
            Navigator.popUntil(context, (route) => route.isFirst);
          },
          child: Text(
            attempt.status == 'SUCCEEDED' && widget.onMyChallenges != null
                ? 'My challenges'
                : 'Back to list',
          ),
        ),
      ],
    ),
  );
}
