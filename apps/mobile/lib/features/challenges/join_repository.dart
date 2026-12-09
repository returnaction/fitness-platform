import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:uuid/uuid.dart';

import '../../core/network/identity_api_client.dart';
import '../../core/network/identity_api_error.dart';
import '../auth/auth_controller.dart';
import '../auth/auth_repository.dart';
import '../coins/daily_reward_controller.dart';
import '../home/wallet_repository.dart';
import 'catalog.dart';
import 'challenge_page.dart';
import 'challenge_store.dart';
import 'join_attempt.dart';

final challengeListRevisionProvider = Provider((ref) => Object());

final joinRepositoryProvider = Provider(
  (ref) => JoinRepository(
    ref.watch(identityApiClientProvider),
    ref.watch(authRepositoryProvider),
    ref.watch(challengeStoreProvider),
    ref.watch(uuidProvider),
    onFinished: () {
      ref.invalidate(walletProvider);
      ref.invalidate(challengeListRevisionProvider);
      ref.invalidate(joinHistoryProvider);
      if (ref.exists(dailyRewardControllerProvider)) {
        ref.read(dailyRewardControllerProvider).balanceChanged();
      }
    },
  ),
);

final joinHistoryProvider = FutureProvider.autoDispose((ref) async {
  final auth = ref.watch(authRepositoryProvider);
  final store = ref.watch(challengeStoreProvider);
  final generation = auth.sessionGeneration;
  final owner = await auth.profileAccountId();
  final workspace = await store.read(owner);
  if (generation != auth.sessionGeneration) {
    throw const SessionChangedException();
  }
  return (
    owner: owner,
    attempts: workspace.joins.values.toList().reversed.toList(),
  );
});

class JoinRepository {
  JoinRepository(this.api, this.auth, this.store, this.uuid, {this.onFinished});
  final void Function()? onFinished;
  final IdentityApiClient api;
  final AuthRepository auth;
  final ChallengeStore store;
  final Uuid uuid;
  final _requests = <(String, String, int), Future<JoinAttempt>>{};

  Future<JoinAttempt> prepare(String owner, ChallengeSummary challenge) async {
    final generation = auth.sessionGeneration;
    await _checkOwner(owner, generation);
    return store.change(owner, (workspace) {
      for (final attempt in workspace.joins.values) {
        if (attempt.challengeId == challenge.id && attempt.status != 'FAILED') {
          return attempt;
        }
      }
      final attempt = JoinAttempt(
        key: uuid.v4(),
        challengeId: challenge.id,
        title: challenge.title,
        stake: challenge.stake,
      );
      workspace.joins[attempt.key] = attempt;
      return attempt;
    });
  }

  Future<void> _checkOwner(String owner, int generation) async {
    if (await auth.profileAccountId() != owner ||
        auth.sessionGeneration != generation) {
      throw const SessionChangedException();
    }
  }

  Future<JoinAttempt> resolve(String owner, String key) {
    final identity = (owner, key, auth.sessionGeneration);
    return _requests.putIfAbsent(
      identity,
      () => _resolve(owner, key).whenComplete(() {
        _requests.remove(identity);
      }),
    );
  }

  Future<JoinAttempt> _resolve(String owner, String key) async {
    final generation = auth.sessionGeneration;
    await _checkOwner(owner, generation);
    final attempt = (await store.read(owner)).joins[key]!;
    if (auth.sessionGeneration != generation) {
      throw const SessionChangedException();
    }
    final id = attempt.operationId;
    if (attempt.finished || (attempt.status == 'UNKNOWN' && id == null)) {
      return attempt;
    }
    try {
      final reply = await auth.authenticatedRequest(
        (token) => id != null
            ? api.get(
                '/api/v1/challenge-operations/$id',
                headers: {'Authorization': 'Bearer $token'},
              )
            : api.post(
                '/api/v1/challenges/${attempt.challengeId}/joins',
                headers: {
                  'Authorization': 'Bearer $token',
                  'Idempotency-Key': key,
                },
              ),
      );
      if (id != null) {
        _applyStatus(attempt, reply);
      } else if (reply['status'] == 'PENDING') {
        final id = reply['operationId'];
        if (id is! String ||
            !Uuid.isValidUUID(fromString: id) ||
            reply['statusUrl'] != '/api/v1/challenge-operations/$id') {
          throw const FormatException('Unexpected pending operation.');
        }
        attempt.operationId = id;
        attempt.status = 'PENDING';
      } else {
        _success(attempt, reply);
      }
    } on IdentityApiException catch (error) {
      final code = error.code;
      if (code == 'idempotency_key_conflict' || code == 'operation_not_found') {
        attempt.status = 'UNKNOWN';
      } else if (const {
        'insufficient_coins',
        'already_joined',
        'challenge_full',
        'recruitment_closed',
        'scheduled_start_passed',
        'join_in_progress',
        'stake_already_reserved',
        'challenge_not_found',
      }.contains(code)) {
        attempt.status = 'FAILED';
      } else {
        rethrow;
      }
      attempt.code = code;
    }
    await _checkOwner(owner, generation);
    await store.change(owner, (workspace) {
      if (auth.sessionGeneration != generation) {
        throw const SessionChangedException();
      }
      workspace.joins[key] = attempt;
    });
    if (attempt.finished && generation == auth.sessionGeneration) {
      onFinished?.call();
    }
    return attempt;
  }

  void _applyStatus(JoinAttempt attempt, Json reply) {
    if (reply['operationId'] != attempt.operationId) {
      throw const FormatException('Unexpected operation identifier.');
    }
    attempt.code = null;
    switch (reply['status']) {
      case 'PENDING':
        attempt.status = 'PENDING';
      case 'FAILED':
        attempt.code = (reply['error'] as Json)['code'] as String;
        attempt.status = 'FAILED';
      case 'SUCCEEDED':
        _success(attempt, reply['result'] as Json);
      default:
        throw const FormatException('Unexpected operation status.');
    }
  }

  void _success(JoinAttempt attempt, Json result) {
    if (result['challengeId'] != attempt.challengeId ||
        result['participationStatus'] != 'JOINED' ||
        result.containsKey('status')) {
      throw const FormatException('Unexpected join result.');
    }
    attempt.status = 'SUCCEEDED';
  }
}
