import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/network/identity_api_client.dart';
import '../../core/network/identity_api_error.dart';
import '../auth/auth_controller.dart';
import '../auth/auth_repository.dart';
import 'catalog.dart';
import 'challenge_detail.dart';
import 'challenge_page.dart';
import 'my_tasks.dart';
import 'challenge_store.dart';

final publishedChallengesRevisionProvider = Provider((ref) => Object());

final challengeRepositoryProvider = Provider(
  (ref) => ChallengeRepository(
    ref.watch(identityApiClientProvider),
    ref.watch(authRepositoryProvider),
    ref.watch(challengeStoreProvider),
  ),
);

class ChallengeRepository {
  ChallengeRepository(this._api, this._auth, this._store);
  final IdentityApiClient _api;
  final AuthRepository _auth;
  final ChallengeStore _store;
  final _inFlight = <(String, String), Future<Publication>>{};

  Future<ChallengePage> listAvailable({String? cursor}) =>
      _list(ChallengeSection.find, cursor);

  Future<ChallengePage> listMine({String? cursor}) =>
      _list(ChallengeSection.mine, cursor);

  Future<MyTasksResponse> getMyTasks() =>
      _auth.authenticatedRequest((token) async {
        final json = await _api.get(
          '/api/v1/challenges/me/tasks',
          headers: {'Authorization': 'Bearer $token'},
        );
        return MyTasksResponse.fromJson(json);
      });

  Future<ChallengePage> _list(ChallengeSection section, String? cursor) {
    final personal = section == ChallengeSection.mine;
    final path = Uri(
      path: personal ? '/api/v1/challenges/me' : '/api/v1/challenges',
      queryParameters: cursor == null ? null : {'cursor': cursor},
    ).toString();
    return _auth.authenticatedRequest((token) async {
      final json = await _api.get(
        path,
        headers: {'Authorization': 'Bearer $token'},
      );
      return ChallengePage.fromJson(json, personal: personal);
    });
  }

  Future<ChallengeDetail> detail(String id) =>
      _auth.authenticatedRequest((token) async {
        final json = await _api.get(
          '/api/v1/challenges/$id',
          headers: {'Authorization': 'Bearer $token'},
        );
        final detail = ChallengeDetail.fromJson(json);
        if (detail.id != id || detail.joined != detail.participants.length) {
          throw const FormatException('Unexpected challenge detail.');
        }
        return detail;
      });

  Future<ExerciseCatalog> catalog() => _auth.authenticatedRequest(
    (token) async => ExerciseCatalog(
      await _api.get(
        '/api/v1/exercise-catalog',
        headers: {'Authorization': 'Bearer $token'},
      ),
    ),
  );

  Future<Publication> resolve(
    String owner,
    String key, {
    bool recover = false,
  }) {
    final identity = (owner, key);
    return _inFlight.putIfAbsent(
      identity,
      () => _resolve(owner, key, recover).whenComplete(() {
        _inFlight.remove(identity);
      }),
    );
  }

  Future<Publication> _resolve(String owner, String key, bool recover) async {
    final attempt = (await _store.read(owner)).attempts[key]!;
    if (attempt.failed || attempt.succeeded || (attempt.unknown && !recover)) {
      return attempt;
    }
    final generation = _auth.sessionGeneration;
    if (await _auth.profileAccountId() != owner ||
        generation != _auth.sessionGeneration) {
      throw const SessionChangedException();
    }
    final id = attempt.operationId;
    final post =
        id == null || (recover && attempt.code == 'operation_not_found');
    try {
      final json = await _auth.authenticatedRequest((token) {
        final headers = {'Authorization': 'Bearer $token'};
        if (post) {
          return _api.post(
            '/api/v1/challenges',
            data: attempt.body,
            headers: {...headers, 'Idempotency-Key': key},
          );
        }
        return _api.get('/api/v1/challenge-operations/$id', headers: headers);
      });
      _applyReply(attempt, json, post);
    } on IdentityApiException catch (error) {
      if (error.statusCode == 422 ||
          error.code == 'insufficient_coins' ||
          error.code == 'scheduled_start_passed') {
        attempt.status = 'FAILED';
      } else if (error.code == 'idempotency_key_conflict' ||
          error.code == 'operation_not_found') {
        attempt.status = 'UNKNOWN';
      } else {
        rethrow;
      }
      attempt.code = error.code;
      attempt.requestId = error.requestId;
      attempt.field = error.details.firstOrNull?.field;
    }
    await _store.change(owner, (workspace) {
      if (workspace.attempts.containsKey(key)) {
        workspace.attempts[key] = attempt;
      }
    });
    return attempt;
  }

  void _applyReply(Publication attempt, Json reply, bool post) {
    if (!post && reply['operationId'] != attempt.operationId) {
      throw const FormatException('Unexpected operation.');
    }
    switch (reply['status']) {
      case 'OPEN' when post:
        _success(attempt, reply);
      case 'SUCCEEDED' when !post:
        _success(attempt, reply['result'] as Json);
      case 'PENDING':
        final id = reply['operationId'];
        if (id is! String ||
            !RegExp(r'^[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$')
                .hasMatch(id)) {
          throw const FormatException('Invalid operation identifier.');
        }
        attempt.operationId = id;
        attempt.code = null;
        attempt.requestId = null;
        attempt.status = 'PENDING';
      case 'FAILED' when !post:
        final error = reply['error'] as Json;
        attempt.code = error['code'] as String;
        attempt.requestId = error['requestId'] as String?;
        attempt.status = 'FAILED';
      default:
        throw const FormatException('Unexpected publication status.');
    }
  }

  void _success(Publication attempt, Json result) {
    if (result['status'] != 'OPEN' ||
        result['participationStatus'] != 'JOINED' ||
        result['challengeId'] is! String) {
      throw const FormatException('Invalid publication result.');
    }
    attempt.challengeId = result['challengeId'];
    attempt.status = 'SUCCEEDED';
  }
}

String challengeError(Object error) {
  if (error is IdentityApiException) {
    final message = switch (error.statusCode) {
      401 => 'Sign in again to continue.',
      403 => 'Access denied.',
      400 => 'Invalid request.',
      _ => 'Service temporarily unavailable. Try again.',
    };
    return error.requestId == null
        ? message
        : '$message Request ID: ${error.requestId}';
  }
  return 'Could not complete the request. Try again.';
}
