import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:uuid/uuid.dart';

import '../../core/network/identity_api_client.dart';
import '../../core/network/identity_api_error.dart';
import '../auth/auth_controller.dart';
import '../auth/auth_repository.dart';
import 'catalog.dart';
import 'challenge_page.dart';
import 'challenge_store.dart';
import 'join_attempt.dart';

final joinRepositoryProvider = Provider(
  (ref) => JoinRepository(
    ref.watch(identityApiClientProvider),
    ref.watch(authRepositoryProvider),
    ref.watch(challengeStoreProvider),
    ref.watch(uuidProvider),
  ),
);

class JoinRepository {
  JoinRepository(this.api, this.auth, this.store, this.uuid);
  final IdentityApiClient api;
  final AuthRepository auth;
  final ChallengeStore store;
  final Uuid uuid;
  final _requests = <(String, String), Future<JoinAttempt>>{};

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
    final identity = (owner, key);
    return _requests.putIfAbsent(
      identity,
      () => _resolve(owner, key).whenComplete(() {
        _requests.remove(identity);
      }),
    );
  }

  Future<JoinAttempt> _resolve(String owner, String key) async {
    final generation = auth.sessionGeneration;
    final attempt = (await store.read(owner)).joins[key]!;
    await _checkOwner(owner, generation);
    if (attempt.finished ||
        attempt.status == 'UNKNOWN' ||
        attempt.operationId != null) {
      return attempt;
    }
    try {
      final reply = await auth.authenticatedRequest(
        (token) => api.post(
          '/api/v1/challenges/${attempt.challengeId}/joins',
          headers: {'Authorization': 'Bearer $token', 'Idempotency-Key': key},
        ),
      );
      if (reply['status'] == 'PENDING') {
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
      if (code == 'idempotency_key_conflict') {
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
    await store.change(owner, (workspace) => workspace.joins[key] = attempt);
    return attempt;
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
