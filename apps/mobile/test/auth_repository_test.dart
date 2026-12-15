import 'dart:async';
import 'dart:convert';

import 'package:fitness_app/core/network/identity_api_client.dart';
import 'package:fitness_app/core/network/identity_api_error.dart';
import 'package:fitness_app/core/security/token_storage.dart';
import 'package:fitness_app/features/auth/auth_repository.dart';
import 'package:fitness_app/features/auth/model/session_tokens.dart';
import 'package:fitness_app/features/auth/session_operation_coordinator.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  for (final lost in [false, true]) {
    test(
      'T015 concurrent worker and screen use a single refresh, lost=$lost',
      () async {
        final storage = TokenStorage(_MemorySecureValueStore());
        final subject = base64Url.encode(utf8.encode('{"sub":"test-owner"}'));
        final access = 'a.$subject.old';
        final rotated = 'a.$subject.new';
        await storage.write(
          SessionTokens(accessToken: access, refreshToken: 'once'),
        );
        var refreshes = 0;
        final started = Completer<void>();
        final finish = Completer<void>();
        final api = _FakeAuthApiClient(
          postAction: (path, {data, headers}) async {
            expect(path, '/api/v1/auth/refresh');
            expect(data, {'refreshToken': 'once'});
            refreshes++;
            started.complete();
            await finish.future;
            if (lost) throw const IdentityNetworkException();
            return {'accessToken': rotated, 'refreshToken': 'replacement'};
          },
        );
        final auth = AuthRepository(
          api,
          storage,
          SessionOperationCoordinator(),
        );
        expect(await auth.refreshUploadAccess('other-owner', access), isNull);
        expect(refreshes, 0);
        final reject = Completer<void>();
        final screenStarted = Completer<void>();
        final screen = auth.authenticatedRequest((token) async {
          if (token == access) {
            screenStarted.complete();
            await reject.future;
            throw const IdentityApiException(
              statusCode: 401,
              code: 'invalid_access_token',
              message: '',
            );
          }
          return token;
        });
        await screenStarted.future;
        final worker = auth.refreshUploadAccess('test-owner', access);
        await started.future;
        reject.complete();
        final result = Future.wait([screen, worker]);
        finish.complete();
        if (lost) {
          await expectLater(result, throwsA(isA<SessionRequestException>()));
          expect(await storage.read(), isNull);
        } else {
          expect(await result, [rotated, rotated]);
          expect(await auth.refreshUploadAccess('test-owner', access), rotated);
        }
        expect(refreshes, 1);
      },
    );
  }

  test(
    'T015 worker can retry the same session after identity_unavailable',
    () async {
      final storage = TokenStorage(_MemorySecureValueStore());
      final subject = base64Url.encode(utf8.encode('{"sub":"test-owner"}'));
      final access = 'a.$subject.old';
      final rotated = 'a.$subject.new';
      await storage.write(
        SessionTokens(accessToken: access, refreshToken: 'once'),
      );
      var requests = 0;
      final api = _FakeAuthApiClient(
        postAction: (path, {data, headers}) async {
          expect(path, '/api/v1/auth/refresh');
          expect(data, {'refreshToken': 'once'});
          if (++requests == 1) {
            throw const IdentityApiException(
              statusCode: 503,
              code: 'identity_unavailable',
              message: '',
            );
          }
          return {'accessToken': rotated, 'refreshToken': 'replacement'};
        },
      );
      final auth = AuthRepository(api, storage, SessionOperationCoordinator());
      await expectLater(
        auth.refreshUploadAccess('test-owner', access),
        throwsA(
          isA<SessionRequestException>().having(
            (e) => e.result,
            'result',
            SessionRestoreResult.temporarilyUnavailable,
          ),
        ),
      );
      expect((await storage.read())?.refreshToken, 'once');
      expect(await auth.refreshUploadAccess('test-owner', access), rotated);
      expect((await storage.read())?.refreshToken, 'replacement');
      expect(requests, 2);
    },
  );

  for (final status in [401, 403, 502, 504]) {
    test(
      'refresh $status discards tokens and never sends them again',
      () async {
        final storage = await _storageWithTokens();
        var requests = 0;
        final api = _FakeAuthApiClient(
          postAction: (_, {data, headers}) async {
            requests++;
            throw IdentityApiException(
              statusCode: status,
              code: 'failure',
              message: 'Failure',
            );
          },
        );
        final repository = AuthRepository(
          api,
          storage,
          SessionOperationCoordinator(),
        );
        expect(await repository.restore(), SessionRestoreResult.guest);
        expect(await repository.restore(), SessionRestoreResult.guest);
        expect(requests, 1);
        expect(await storage.read(), isNull);
      },
    );
  }

  test('old refresh is absent on disk before the request starts', () async {
    final storage = await _storageWithTokens();
    final api = _FakeAuthApiClient(
      postAction: (_, {data, headers}) async {
        expect(await storage.read(), isNull);
        return {
          'accessToken': 'rotated-access',
          'refreshToken': 'rotated-refresh',
        };
      },
    );
    final repository = AuthRepository(
      api,
      storage,
      SessionOperationCoordinator(),
    );
    expect(await repository.restore(), SessionRestoreResult.authenticated);
    expect((await storage.read())?.refreshToken, 'rotated-refresh');
  });

  test('failed removal prevents sending a refresh request', () async {
    final store = _MemorySecureValueStore();
    final storage = TokenStorage(store);
    await storage.write(
      const SessionTokens(accessToken: 'a', refreshToken: 'r'),
    );
    store.failDelete = true;
    final api = _FakeAuthApiClient();
    final repository = AuthRepository(
      api,
      storage,
      SessionOperationCoordinator(),
    );
    expect(await repository.restore(), SessionRestoreResult.storageFailure);
    expect(api.lastPostPath, isNull);
  });

  test('failed rotated-pair write cannot resurrect the used refresh', () async {
    final store = _MemorySecureValueStore();
    final storage = TokenStorage(store);
    await storage.write(
      const SessionTokens(accessToken: 'a', refreshToken: 'r'),
    );
    final api = _FakeAuthApiClient(
      postAction: (_, {data, headers}) async {
        store.failWrite = true;
        return {'accessToken': 'new-a', 'refreshToken': 'new-r'};
      },
    );
    final repository = AuthRepository(
      api,
      storage,
      SessionOperationCoordinator(),
    );
    expect(await repository.restore(), SessionRestoreResult.storageFailure);
    expect(await storage.read(), isNull);
  });

  test(
    'logout reports failed local deletion and allows local cleanup',
    () async {
      final store = _MemorySecureValueStore();
      final storage = TokenStorage(store);
      await storage.write(
        const SessionTokens(accessToken: 'a', refreshToken: 'r'),
      );
      store.failDelete = true;
      final repository = AuthRepository(
        _FakeAuthApiClient(),
        storage,
        SessionOperationCoordinator(),
      );
      expect((await repository.logout()).localTokensCleared, isFalse);
      store.failDelete = false;
      expect(await repository.discardLocalSession(), isTrue);
      expect(await storage.read(), isNull);
    },
  );

  test('keeps tokens after confirmed Gateway identity_unavailable', () async {
    final storage = await _storageWithTokens();
    final repository = AuthRepository(
      _FakeAuthApiClient(
        postAction: (_, {data, headers}) => throw const IdentityApiException(
          statusCode: 503,
          code: 'identity_unavailable',
          message: 'Identity service is unavailable.',
        ),
      ),
      storage,
      SessionOperationCoordinator(),
    );

    expect(
      await repository.restore(),
      SessionRestoreResult.temporarilyUnavailable,
    );
    expect((await storage.read())?.refreshToken, 'refresh');
  });

  test('clears tokens after an uncertain refresh result', () async {
    final storage = await _storageWithTokens();
    final repository = AuthRepository(
      _FakeAuthApiClient(
        postAction: (_, {data, headers}) =>
            throw const IdentityNetworkException(),
      ),
      storage,
      SessionOperationCoordinator(),
    );

    expect(await repository.restore(), SessionRestoreResult.guest);
    expect(await storage.read(), isNull);
  });

  test('clears local tokens when remote logout fails', () async {
    final storage = await _storageWithTokens();
    final repository = AuthRepository(
      _FakeAuthApiClient(
        postWithoutResponseAction: (_, {data, headers}) =>
            throw const IdentityNetworkException(),
      ),
      storage,
      SessionOperationCoordinator(),
    );

    final result = await repository.logoutAll();

    expect(result.remoteSucceeded, isFalse);
    expect(result.localTokensCleared, isTrue);
    expect(await storage.read(), isNull);
  });

  test(
    'sends registration through the shared API client with its key',
    () async {
      final api = _FakeAuthApiClient(
        postAction: (_, {data, headers}) => Future.value({
          'session': {'accessToken': 'access', 'refreshToken': 'refresh'},
        }),
      );
      final storage = TokenStorage(_MemorySecureValueStore());
      final repository = AuthRepository(
        api,
        storage,
        SessionOperationCoordinator(),
      );

      await repository.register(
        email: 'anna@example.com',
        password: 'correct horse battery staple',
        idempotencyKey: 'f76d6ed9-2dcf-4f79-91b1-123456789abc',
      );

      expect(api.lastPostPath, '/api/v1/auth/register');
      expect(api.lastPostHeaders?['Idempotency-Key'], isNotNull);
      expect((await storage.read())?.accessToken, 'access');
    },
  );

  test('sends the access token only for logout-all', () async {
    final api = _FakeAuthApiClient();
    final storage = await _storageWithTokens();
    final repository = AuthRepository(
      api,
      storage,
      SessionOperationCoordinator(),
    );

    await repository.logoutAll();

    expect(api.lastPostWithoutResponsePath, '/api/v1/auth/logout-all');
    expect(
      api.lastPostWithoutResponseHeaders?['Authorization'],
      'Bearer access',
    );
  });
}

Future<TokenStorage> _storageWithTokens() async {
  final storage = TokenStorage(_MemorySecureValueStore());
  await storage.write(
    const SessionTokens(accessToken: 'access', refreshToken: 'refresh'),
  );
  return storage;
}

class _FakeAuthApiClient implements AuthApiClient {
  _FakeAuthApiClient({this.postAction, this.postWithoutResponseAction});

  final Future<Map<String, dynamic>> Function(
    String path, {
    Object? data,
    Map<String, String>? headers,
  })?
  postAction;
  final Future<void> Function(
    String path, {
    Object? data,
    Map<String, String>? headers,
  })?
  postWithoutResponseAction;
  String? lastPostPath;
  Map<String, String>? lastPostHeaders;
  String? lastPostWithoutResponsePath;
  Map<String, String>? lastPostWithoutResponseHeaders;

  @override
  Future<Map<String, dynamic>> post(
    String path, {
    Object? data,
    Map<String, String>? headers,
  }) {
    lastPostPath = path;
    lastPostHeaders = headers;
    return postAction?.call(path, data: data, headers: headers) ??
        Future<Map<String, dynamic>>.value({});
  }

  @override
  Future<void> postWithoutResponse(
    String path, {
    Object? data,
    Map<String, String>? headers,
  }) {
    lastPostWithoutResponsePath = path;
    lastPostWithoutResponseHeaders = headers;
    return postWithoutResponseAction?.call(
          path,
          data: data,
          headers: headers,
        ) ??
        Future<void>.value();
  }
}

class _MemorySecureValueStore implements SecureValueStore {
  final _values = <String, String>{};
  bool failDelete = false;
  bool failWrite = false;

  @override
  Future<void> delete(String key) async {
    if (failDelete) throw StateError('unavailable');
    _values.remove(key);
  }

  @override
  Future<String?> read(String key) async => _values[key];

  @override
  Future<void> write(String key, String value) async {
    if (failWrite) throw StateError('unavailable');
    _values[key] = value;
  }
}
