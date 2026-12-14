import 'dart:convert';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';

import '../../core/security/durable_secure_storage.dart';
import '../../core/security/token_storage.dart';
import '../auth/session_operation_coordinator.dart';
import 'catalog.dart';
import 'challenge_draft.dart';
import 'join_attempt.dart';

final challengeStoreProvider = Provider(
  (ref) => ChallengeStore(
    DurableSecureStorage(
      FlutterSecureValueStore(const FlutterSecureStorage()),
    ),
  ),
);

class Publication {
  Publication(this.key, this.form, this.body);
  final String key;
  final Json form, body;
  String? operationId, challengeId, code, requestId, field;
  String status = 'SENDING';
  bool get failed => status == 'FAILED';
  bool get succeeded => status == 'SUCCEEDED';
  bool get unknown => status == 'UNKNOWN';
  String get title => body['title'] as String;

  Json toJson() => {
    'key': key,
    'form': form,
    'body': body,
    'operationId': operationId,
    'challengeId': challengeId,
    'code': code,
    'requestId': requestId,
    'field': field,
    'status': status,
  };
  factory Publication.fromJson(Json json) =>
      Publication(json['key'], json['form'], json['body'])
        ..operationId = json['operationId']
        ..challengeId = json['challengeId']
        ..code = json['code']
        ..requestId = json['requestId']
        ..field = json['field']
        ..status = json['status'];
}

class ChallengeWorkspace {
  ChallengeDraft? draft;
  final attempts = <String, Publication>{};
  final joins = <String, JoinAttempt>{};

  Json toJson() => {
    'version': 1,
    'draft': draft?.toJson(),
    'attempts': [for (final item in attempts.values) item.toJson()],
    'joins': [for (final item in joins.values) item.toJson()],
  };

  static ChallengeWorkspace decode(String? raw) {
    final workspace = ChallengeWorkspace();
    if (raw == null) return workspace;
    final json = jsonDecode(raw) as Json;
    if (json['version'] != 1) {
      throw const FormatException('Unknown challenge data version.');
    }
    if (json['draft'] != null) {
      workspace.draft = ChallengeDraft.fromJson(json['draft']);
    }
    for (final item in json['attempts'] as List) {
      final publication = Publication.fromJson(item as Json);
      workspace.attempts[publication.key] = publication;
    }
    for (final item in json['joins'] as List? ?? const []) {
      final attempt = JoinAttempt.fromJson(item as Json);
      workspace.joins[attempt.key] = attempt;
    }
    return workspace;
  }
}

class ChallengeStore {
  ChallengeStore(this._storage);
  final SecureValueStore _storage;
  final _queue = SessionOperationCoordinator();

  String _key(String owner) => 'challenges_v1_$owner';
  Future<ChallengeWorkspace> read(String owner) => _queue.run(
    () async => ChallengeWorkspace.decode(await _storage.read(_key(owner))),
  );

  Future<T> change<T>(String owner, T Function(ChallengeWorkspace) edit) =>
      _queue.run(() async {
        final workspace = ChallengeWorkspace.decode(
          await _storage.read(_key(owner)),
        );
        final result = edit(workspace);
        await _storage.write(_key(owner), jsonEncode(workspace.toJson()));
        return result;
      });

  Future<void> save(String owner, ChallengeDraft draft) {
    final snapshot = draft.toJson();
    return change(owner, (workspace) {
      if (workspace.draft?.id != draft.id) throw StateError('Editor closed.');
      workspace.draft = ChallengeDraft.fromJson(snapshot);
    });
  }

  Future<Publication> submit(String owner, ChallengeDraft draft, String key) {
    final form = draft.toJson(), body = draft.payload();
    return change(owner, (workspace) {
      if (workspace.draft?.id != draft.id) throw StateError('Editor closed.');
      final attempt = Publication(key, form, body);
      workspace.attempts[key] = attempt;
      workspace.draft = null;
      return attempt;
    });
  }
}
