import 'dart:async';

import 'package:dio/dio.dart';
import 'package:fitness_app/core/network/identity_api_client.dart';
import 'package:fitness_app/core/network/identity_api_error.dart';
import 'package:fitness_app/core/security/token_storage.dart';
import 'package:fitness_app/features/auth/auth_repository.dart';
import 'package:fitness_app/features/auth/model/session_tokens.dart';
import 'package:fitness_app/features/auth/session_operation_coordinator.dart';
import 'package:fitness_app/features/moderation/review_models.dart';
import 'package:fitness_app/features/moderation/review_repository.dart';
import 'package:flutter_test/flutter_test.dart';

import 'wallet_repository_test.dart' show Adapter, Store, failure, response;

const _path = '/api/v1/moderation/review-cases';
const _id = '11111111-1111-4111-8111-111111111111';
const _asset = '22222222-2222-4222-8222-222222222222';
const _target = {'metric': 'REPETITIONS', 'value': 30, 'unit': 'REP'};
const _row = {
  'caseId': _id,
  'state': 'OPEN',
  'version': 3,
  'aiStatus': 'SUCCESS',
  'createdAt': '2026-12-16T09:02:00Z',
  'exerciseName': 'Push-ups',
  'variationName': 'Standard',
  'target': _target,
};
const _task = {
  'schemaVersion': 1,
  'exerciseId': 2,
  'variationId': 2,
  'exerciseName': 'Push-ups',
  'variationName': 'Standard',
  'description': 'Standard push-ups.',
  'instructions': 'Keep your back straight.',
  'target': _target,
};
const _hint = {
  'exerciseId': null,
  'variationId': null,
  'value': 28,
  'unit': 'REP',
  'technique': null,
};
const _detail = {
  'caseId': _id,
  'state': 'OPEN',
  'version': 3,
  'asset': {'id': _asset, 'generation': 1},
  'task': _task,
  'aiStatus': 'SUCCESS',
  'ai': _hint,
};
const _command = Decision(
  key: '66666666-6666-4666-8666-666666666666',
  caseId: _id,
  caseVersion: 3,
  verdict: 'APPROVE',
  reason: null,
  observed: Observation(value: 30, unit: 'REP'),
);
const _receipt = {
  'decisionId': '33333333-3333-4333-8333-333333333333',
  'caseId': _id,
  'verdict': 'APPROVE',
  'caseState': 'DECIDED',
  'decisionStatus': 'RECORDED',
};

void main() {
  late ReviewRepository reviews;
  late AuthRepository auth;
  late List<RequestOptions> requests;
  late FutureOr<ResponseBody> Function(RequestOptions) reply;

  setUp(() async {
    final adapter = Adapter((request) async => reply(request));
    requests = adapter.requests;
    final dio = Dio(BaseOptions(baseUrl: 'http://127.0.0.1:8088'))
      ..httpClientAdapter = adapter;
    addTearDown(dio.close);
    final storage = TokenStorage(Store());
    await storage.write(
      const SessionTokens(accessToken: 'access', refreshToken: 'refresh'),
    );
    final api = IdentityApiClient(dio);
    auth = AuthRepository(api, storage, SessionOperationCoordinator());
    reviews = ReviewRepository(api, auth);
  });

  test('queue reads snapshots only and preserves an opaque cursor', () async {
    const cursor = 'a+b/c?x=1&y=2';
    reply = (request) => request.uri.query.isEmpty
        ? response({
            'items': [_row],
            'nextCursor': cursor,
          })
        : response({'items': [], 'nextCursor': null});
    final page = await reviews.list();
    expect(requests.single.path, _path);
    expect(requests.single.headers['Authorization'], 'Bearer access');
    final row = page.items.single;
    expect(row.caseId, _id);
    expect(row.exerciseName, 'Push-ups');
    expect(row.variationName, 'Standard');
    expect(row.target.label, '30 раз');
    expect(row.aiStatus, 'SUCCESS');
    expect((await reviews.list(cursor: page.nextCursor)).items, isEmpty);
    expect(requests.last.uri.queryParameters, {'cursor': cursor});
    expect(requests.map((r) => r.method), ['GET', 'GET']);
  });

  test('detail and playback are separate authenticated reads', () async {
    reply = (_) => response(_detail);
    final review = await reviews.detail(_id);
    expect(requests.single.path, '$_path/$_id');
    expect(review.task.instructions, _task['instructions']);
    expect(review.ai!.value, 28);
    expect(review.ai!.exerciseId, isNull);
    expect(review.ai!.technique, isNull);
    reply = (_) => response({
      'url': 'https://media.example.invalid/preview',
      'expiresAt': '2026-12-16T09:08:20Z',
    });
    final link = await reviews.playback(review);
    expect(link.url.host, 'media.example.invalid');
    expect(link.expiresAt, DateTime.utc(2026, 12, 16, 9, 8, 20));
    expect(
      requests.last.uri.path,
      '/api/v1/video-proof/assets/$_asset/playback',
    );
    expect(requests.last.uri.queryParameters, {'caseId': _id});
    for (final request in requests) {
      expect(request.method, 'GET');
      expect(request.headers['Authorization'], 'Bearer access');
      expect(request.data, isNull);
    }
  });

  test('zero is a successful count and absent hints stay null', () async {
    reply = (_) => response({
      ..._detail,
      'ai': {..._hint, 'value': 0},
    });
    expect((await reviews.detail(_id)).ai!.value, 0);
    for (final status in ['NOT_RECOGNIZED', 'DISABLED', null]) {
      reply = (_) => response({
        ..._detail,
        'aiStatus': status,
        'ai': null,
        if (status == null)
          'task': {
            ..._task,
            'exerciseId': 6,
            'variationId': 12,
            'exerciseName': 'Plank',
            'variationName': 'Forearms',
            'target': {'value': 60, 'metric': 'DURATION', 'unit': 'SECOND'},
          },
      });
      final review = await reviews.detail(_id);
      expect(review.aiStatus, status);
      expect(review.ai, isNull);
      expect(review.task.target.label, status == null ? '60 сек' : '30 раз');
    }
  });

  test('invalid queue or detail cannot masquerade as usable data', () async {
    for (final page in [
      {'items': []},
      {
        'items': [
          {..._row, 'state': 'DECIDED'},
        ],
        'nextCursor': null,
      },
      {
        'items': [
          {..._row, 'aiStatus': 'RETRY'},
        ],
        'nextCursor': null,
      },
      {
        'items': [
          {..._row, 'createdAt': '2026-02-31T12:00:00Z'},
        ],
        'nextCursor': null,
      },
    ]) {
      reply = (_) => response(page);
      await expectLater(reviews.list(), throwsFormatException);
    }
    for (final detail in [
      {..._detail, 'caseId': _asset},
      {
        ..._detail,
        'asset': {'id': '../other', 'generation': 1},
      },
      {..._detail, 'version': 0},
      {..._detail, 'ai': null},
      {
        ..._detail,
        'ai': {..._hint, 'value': -1},
      },
      {
        ..._detail,
        'ai': {..._hint, 'technique': 'INCORRECT'},
      },
      {..._detail, 'aiStatus': 'NOT_RECOGNIZED'},
      {
        ..._detail,
        'task': {..._task, 'variationId': 3},
      },
      {
        ..._detail,
        'task': {
          ..._task,
          'target': {..._target, 'unit': 'SECOND'},
        },
      },
    ]) {
      reply = (_) => response(detail);
      await expectLater(reviews.detail(_id), throwsFormatException);
    }
    reply = (_) => response(_detail, 202);
    await expectLater(reviews.detail(_id), throwsFormatException);
  });

  test('malformed playback URL never appears in an error', () async {
    final review = ReviewCase.fromJson(_detail);
    for (final url in ['file:///private', 'https://[bad', 'https://a@b/']) {
      reply = (_) => response({
        'url': '$url?example=hidden',
        'expiresAt': '2026-12-16T09:08:20Z',
      });
      await expectLater(
        reviews.playback(review),
        throwsA(
          isA<FormatException>().having(
            (e) => e.toString(),
            'message',
            isNot(contains('hidden')),
          ),
        ),
      );
    }
  });

  test('a late playback response is discarded on logout', () async {
    final started = Completer<void>();
    final pending = Completer<ResponseBody>();
    reply = (request) {
      if (request.path == '/api/v1/auth/logout') return response({});
      started.complete();
      return pending.future;
    };
    final check = expectLater(
      reviews.playback(ReviewCase.fromJson(_detail)),
      throwsA(isA<SessionChangedException>()),
    );
    await started.future;
    await auth.logout();
    pending.complete(
      response({
        'url': 'https://media.example.invalid/preview',
        'expiresAt': '2026-12-16T09:08:20Z',
      }),
    );
    await check;
  });

  test(
    '401 refresh resends the identical decision, only bearer changes',
    () async {
      reply = (request) {
        if (request.path == '/api/v1/auth/refresh') {
          return response({'accessToken': 'next', 'refreshToken': 'rotated'});
        }
        if (requests.length == 1) return failure(401, 'invalid_access_token');
        return response(_receipt, 201);
      };
      await reviews.decide(_command);
      expect(requests, hasLength(3));
      expect(requests.last.headers['Authorization'], 'Bearer next');
      for (final request in [requests.first, requests.last]) {
        expect(request.path, '$_path/$_id/decisions');
        expect(request.method, 'POST');
        expect(request.headers['Idempotency-Key'], _command.key);
        expect(request.data, {
          'caseVersion': 3,
          'verdict': 'APPROVE',
          'reason': null,
          'observed': {..._hint, 'value': 30},
        });
      }
    },
  );

  test('Reject discards observations and blank fields do not become zero', () {
    const reject = Decision(
      key: '66666666-6666-4666-8666-666666666666',
      caseId: _id,
      caseVersion: 3,
      verdict: 'REJECT_UNSUITABLE_CONTENT',
      reason: 'Неподходящее видео',
      observed: Observation(value: 28, unit: 'REP'),
    );
    expect(reject.toJson()['observed'], isNull);
    final blank = Decision(
      key: _command.key,
      caseId: _id,
      caseVersion: 3,
      verdict: 'APPROVE',
      reason: null,
      observed: const Observation(),
    );
    expect(blank.toJson()['observed'], isNull);
  });

  test('only matching 201 DECIDED / RECORDED confirms the command', () async {
    for (final receipt in [
      {..._receipt, 'caseId': _asset},
      {..._receipt, 'verdict': 'DISAPPROVE_TECHNIQUE'},
      {..._receipt, 'decisionStatus': 'PENDING'},
      {..._receipt, 'caseState': 'OPEN'},
      {..._receipt, 'decisionId': ''},
    ]) {
      reply = (_) => response(receipt, 201);
      await expectLater(reviews.decide(_command), throwsFormatException);
    }
    reply = (_) => response(_receipt);
    await expectLater(reviews.decide(_command), throwsFormatException);
  });

  test(
    'decision errors preserve status and code without blind retry',
    () async {
      for (final (status, code) in [
        (403, 'forbidden'),
        (404, 'case_not_found'),
        (409, 'admission_inactive'),
        (422, 'validation_error'),
        (503, 'dependency_unavailable'),
      ]) {
        reply = (_) => failure(status, code);
        await expectLater(
          reviews.decide(_command),
          throwsA(
            isA<IdentityApiException>()
                .having((e) => e.statusCode, 'status', status)
                .having((e) => e.code, 'code', code),
          ),
        );
      }
      expect(requests, hasLength(5));
    },
  );
}
