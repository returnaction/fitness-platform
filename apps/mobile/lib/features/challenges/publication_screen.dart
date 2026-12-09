import 'dart:async';
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/network/identity_api_error.dart';
import '../auth/auth_controller.dart';
import '../home/wallet_repository.dart';
import 'challenge_repository.dart';
import 'challenge_store.dart';

enum PublicationAction { done, edit }

class PublicationScreen extends ConsumerStatefulWidget {
  const PublicationScreen({
    super.key,
    required this.owner,
    required this.attempt,
    this.send = false,
    required this.canEdit,
  });
  final String owner;
  final Publication attempt;
  final bool send, canEdit;
  @override
  ConsumerState<PublicationScreen> createState() => _PublicationScreenState();
}

class _PublicationScreenState extends ConsumerState<PublicationScreen>
    with WidgetsBindingObserver {
  late Publication attempt = widget.attempt;
  Timer? timer;
  int interval = 3;
  bool active = true, busy = false;
  Object? failure;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    if (widget.send || attempt.status == 'PENDING') resolve();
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
    if (active && attempt.status == 'PENDING' && failure == null) resolve();
  }

  Future<void> resolve({bool recover = false}) async {
    if (busy || !active) return;
    timer?.cancel();
    setState(() {
      busy = true;
      failure = null;
    });
    try {
      final result = await ref
          .read(challengeRepositoryProvider)
          .resolve(widget.owner, attempt.key, recover: recover);
      if (!mounted) return;
      attempt = result;
      if (attempt.failed || attempt.succeeded) ref.invalidate(walletProvider);
      if (attempt.succeeded) {
        ref.invalidate(publishedChallengesRevisionProvider);
      }
      interval = 3;
    } catch (e) {
      if (!mounted) return;
      failure = e;
      interval = min(interval * 2, 60);
    } finally {
      if (mounted) {
        setState(() => busy = false);
        final problem = failure;
        final stop =
            problem is IdentityApiException &&
            [400, 401, 403].contains(problem.statusCode);
        if (active && attempt.status == 'PENDING' && !stop) {
          timer = Timer(Duration(seconds: interval), resolve);
        }
      }
    }
  }

  String reason() => switch (attempt.code) {
    'insufficient_coins' =>
      'Not enough coins. Refresh your balance or change the stake.',
    'scheduled_start_passed' =>
      'The start time has passed. Choose a new start time.',
    'validation_error' => 'Review the program or conditions.',
    _ => 'Publication could not be completed.',
  };

  @override
  Widget build(BuildContext context) {
    final finished = attempt.succeeded || attempt.failed;
    final balance = finished ? ref.watch(walletProvider).asData?.value : null;
    final canCheck =
        attempt.operationId != null && attempt.code != 'operation_not_found';
    return Scaffold(
      appBar: AppBar(title: const Text('Publication')),
      body: ListView(
        padding: const EdgeInsets.all(20),
        children: [
          Text(attempt.title, style: Theme.of(context).textTheme.headlineSmall),
          if (attempt.succeeded) ...[
            const Text('Published · You have joined'),
            Text('Your reserved stake: ${attempt.body['stakeAmount']} coins'),
          ] else if (attempt.failed) ...[
            Text(reason()),
            if (attempt.field != null) Text('Field: ${attempt.field}'),
            if (!widget.canEdit)
              const Text(
                'Finish or discard your current draft before editing this program.',
              ),
            FilledButton(
              onPressed: widget.canEdit
                  ? () => Navigator.pop(context, PublicationAction.edit)
                  : null,
              child: const Text('Edit and retry'),
            ),
          ] else if (attempt.unknown)
            const Text('Publication status unknown')
          else
            const Text('Checking publication'),
          if (attempt.requestId != null)
            SelectableText('Request ID: ${attempt.requestId}'),
          if (balance != null)
            Text(
              'Available: ${balance.availableBalance} · Locked: ${balance.lockedBalance} coins',
            ),
          if (busy) const LinearProgressIndicator(),
          if (failure != null) Text(challengeError(failure!)),
          if (failure case IdentityApiException(statusCode: 401))
            TextButton(
              onPressed: () => ref
                  .read(authControllerProvider.notifier)
                  .discardLocalSession(),
              child: const Text('Sign in again'),
            ),
          if (!finished &&
              (!attempt.unknown ||
                  attempt.code != 'idempotency_key_conflict' ||
                  canCheck))
            FilledButton(
              onPressed: busy ? null : () => resolve(recover: attempt.unknown),
              child: Text(
                canCheck ? 'Check status' : 'Retry original publication',
              ),
            ),
          if (finished)
            OutlinedButton(
              onPressed: () => Navigator.pop(context, PublicationAction.done),
              child: const Text('Done'),
            ),
        ],
      ),
    );
  }
}
