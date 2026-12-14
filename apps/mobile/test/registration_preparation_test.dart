import 'dart:async';
import 'dart:convert';

import 'package:dio/dio.dart';
import 'package:fitness_app/core/network/identity_api_client.dart';
import 'package:fitness_app/core/network/identity_api_error.dart';
import 'package:fitness_app/core/security/token_storage.dart';
import 'package:fitness_app/features/auth/auth_controller.dart';
import 'package:fitness_app/features/auth/auth_repository.dart';
import 'package:fitness_app/features/auth/model/session_tokens.dart';
import 'package:fitness_app/features/auth/session_operation_coordinator.dart';
import 'package:fitness_app/features/video_proof/registration_preparation.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:uuid/uuid.dart';

const id = 'c88be017-4990-44bf-9804-948392df2e6e';
const challenge = 'u8T3kL9mR2wQ7xN4pZ6vH1sD5aF0jB8cE3gY7nK2qWs';
const reply = {
  'registrationChallengeId': id,
  'challenge': challenge,
  'expiresAt': '2099-12-13T05:05:00Z',
};
const proof = {
  'certificateChain': ['bGVhZg', 'cm9vdA'],
  'signature': 'c2lnbmF0dXJl',
};

String token(String owner) =>
    'test.${base64Url.encode(utf8.encode(jsonEncode({'sub': owner})))}.test';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  const channel = MethodChannel('fitness/device_registration');
  late Gateway gateway;
  late AuthRepository auth;
  late IdentityApiClient api;
  late ProviderContainer container;
  late RegistrationPreparation preparation;
  RegistrationPreparation current() =>
      container.read(deviceRegistrationsProvider).current;
  late Future<Object?> Function(MethodCall) native;
  late List<MethodCall> calls;
  final unavailable = throwsA(isA<RegistrationPreparationException>());

  setUp(() async {
    gateway = Gateway();
    final dio = Dio(BaseOptions(baseUrl: 'http://127.0.0.1:8088'))
      ..httpClientAdapter = gateway;
    addTearDown(dio.close);
    api = IdentityApiClient(dio);
    final storage = TokenStorage(MemoryStore());
    await storage.write(
      SessionTokens(accessToken: token('boris'), refreshToken: 'refresh'),
    );
    auth = AuthRepository(api, storage, SessionOperationCoordinator());
    container = ProviderContainer(
      overrides: [
        identityApiClientProvider.overrideWithValue(api),
        authRepositoryProvider.overrideWithValue(auth),
      ],
    );
    addTearDown(container.dispose);
    preparation = current();
    native = (_) async => proof;
    calls = [];
    messenger.setMockMethodCallHandler(channel, (call) {
      calls.add(call);
      return native(call);
    });
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
  });

  test(
    'concurrent taps share a bodyless request and one native preparation',
    () async {
      final results = await Future.wait([
        preparation.prepare(),
        current().prepare(),
      ]);
      final request = gateway.requests.single;
      expect(
        request.path,
        '/api/v1/video-proof/devices/registration-challenges',
      );
      expect(request.method, 'POST');
      expect(request.data, isNull);
      expect(gateway.bodyBytes, 0);
      expect(request.headers['Authorization'], 'Bearer ${token('boris')}');
      expect(Uuid.isValidUUID(fromString: gateway.keys.single), isTrue);
      expect(calls.single.method, 'prepare');
      expect(calls.single.arguments, {
        'accountId': 'boris',
        'registrationChallengeId': id,
        'challenge': base64Url.decode('$challenge='),
        'expiresAt': DateTime.parse(reply['expiresAt']!).millisecondsSinceEpoch,
      });
      expect(results.first.toJson(), {'registrationChallengeId': id, ...proof});
      expect(
        results.first.toString(),
        isNot(contains(proof['signature'] as String)),
      );
    },
  );

  test(
    'reopening a screen during preparation joins the in-flight call',
    () async {
      final subscription = container.listen(
        deviceRegistrationsProvider,
        (_, _) {},
      );
      final pending = Completer<ResponseBody>();
      gateway.pending = pending;
      final first = preparation.prepare();
      await gateway.sent.future;
      subscription.close();
      await container.pump();
      final second = current().prepare();
      pending.complete(response(201, reply));
      final results = await Future.wait([first, second]);
      expect(results.first, same(results.last));
      expect(gateway.requests, hasLength(1));
      expect(calls, hasLength(1));
    },
  );

  test('cancel and reopen respects Retry-After, a new account starts independently', () async {
    gateway.responses.add(response(429, {}, retry: 60));
    await expectLater(
      preparation.prepare(),
      throwsA(isA<IdentityApiException>()),
    );
    preparation.cancel();
    await expectLater(current().prepare(), unavailable);
    expect(gateway.requests, hasLength(1));
    gateway.responses.add(
      response(200, {'accessToken': token('anna'), 'refreshToken': 'next'}),
    );
    await auth.login(email: 'anna@example.test', password: 'test');
    await current().prepare();
    expect(gateway.keys.toSet(), hasLength(2));
    expect(calls.single.arguments['accountId'], 'anna');
  });

  test(
    'cancel and retry after lost response retains the original key',
    () async {
      final pending = Completer<ResponseBody>();
      gateway.pending = pending;
      final first = preparation.prepare();
      await gateway.sent.future;
      preparation.cancel();
      pending.complete(response(201, reply));
      await expectLater(first, unavailable);
      gateway.pending = null;
      gateway.responses.add(response(200, reply));
      await current().prepare();
      expect(gateway.keys, hasLength(2));
      expect(gateway.keys.first, gateway.keys.last);
      expect(calls, hasLength(1));
    },
  );

  test('lost challenge response retries the same issuance', () async {
    final pending = Completer<ResponseBody>();
    gateway.pending = pending;
    final attempt = preparation.prepare();
    await gateway.sent.future;
    final issued = {gateway.keys.single: reply};
    pending.completeError(
      DioException(
        requestOptions: gateway.requests.single,
        type: DioExceptionType.receiveTimeout,
      ),
    );
    await expectLater(attempt, throwsA(isA<IdentityNetworkException>()));
    expect(calls, isEmpty);
    final retry = Completer<ResponseBody>();
    gateway.pending = retry;
    final retried = current().prepare();
    await gateway.retrySent.future;
    expect(gateway.keys.first, gateway.keys.last);
    retry.complete(response(200, issued[gateway.keys.last]!));
    expect((await retried).registrationChallengeId, id);
    expect(
      calls.single.arguments['challenge'],
      base64Url.decode('$challenge='),
    );
  });

  for (final status in [401, 503]) {
    test('retry after $status retains original Idempotency-Key', () async {
      gateway.responses.add(
        response(status, {
          'error': {'code': 'invalid_access_token'},
        }),
      );
      if (status == 401) {
        gateway.responses.add(
          response(200, {
            'accessToken': token('boris'),
            'refreshToken': 'next',
          }),
        );
      } else {
        await expectLater(
          preparation.prepare(),
          throwsA(isA<IdentityApiException>()),
        );
        expect(calls, isEmpty);
      }
      gateway.responses.add(response(200, reply));
      await preparation.prepare();
      expect(gateway.keys, hasLength(2));
      expect(gateway.keys.first, gateway.keys.last);
      expect(calls, hasLength(1));
    });
  }

  test(
    '429 enforces Retry-After before allowing another HTTP request',
    () async {
      gateway.responses.add(response(429, {}, retry: 60));
      await expectLater(
        preparation.prepare(),
        throwsA(
          isA<IdentityApiException>().having(
            (e) => e.retryAfterSeconds,
            'seconds',
            60,
          ),
        ),
      );
      await expectLater(preparation.prepare(), unavailable);
      expect(gateway.requests, hasLength(1));
      expect(calls, isEmpty);
    },
  );

  test(
    'expired request rotates idempotency key only on the next manual try',
    () async {
      gateway.responses.addAll([
        response(201, {...reply, 'expiresAt': '2000-01-01T00:00:00Z'}),
        response(410, {
          'error': {'code': 'registration_challenge_expired'},
        }),
      ]);
      await expectLater(preparation.prepare(), unavailable);
      await expectLater(
        preparation.prepare(),
        throwsA(isA<IdentityApiException>()),
      );
      expect(calls, isEmpty);
      expect(gateway.keys.first, gateway.keys.last);
      await preparation.prepare();
      expect(gateway.keys.toSet(), hasLength(2));
      expect(calls, hasLength(1));
    },
  );

  test(
    'consumed or expired challenge and failed refresh never reach Kotlin',
    () async {
      gateway.responses.addAll([
        response(409, {}),
        response(200, {...reply, 'expiresAt': '2000-01-01T00:00:00Z'}),
        response(401, {
          'error': {'code': 'invalid_access_token'},
        }),
        response(401, {}),
      ]);
      await expectLater(
        preparation.prepare(),
        throwsA(isA<IdentityApiException>()),
      );
      await expectLater(preparation.prepare(), unavailable);
      await expectLater(
        preparation.prepare(),
        throwsA(isA<SessionRequestException>()),
      );
      expect(calls, isEmpty);
    },
  );

  test('malformed UUID, Base64URL or timestamp never reaches Kotlin', () async {
    for (final invalid in [
      {'registrationChallengeId': 'bad'},
      {'challenge': null},
      {'challenge': '${challenge.substring(0, 42)}!'},
      {'challenge': '${challenge.substring(0, 40)}%3D'},
      {'challenge': '$challenge='},
      {'challenge': challenge.substring(1)},
      {'challenge': '${challenge.substring(0, 42)}t'},
      {'expiresAt': '2099-02-31T12:00:00Z'},
      {'expiresAt': '2099-01-01T12:00:00'},
    ]) {
      gateway.responses.add(response(201, {...reply, ...invalid}));
      await expectLater(preparation.prepare(), throwsFormatException);
    }
    expect(calls, isEmpty);
  });

  test(
    'missing key is different from unavailable or invalidated key',
    () async {
      native = (_) async => false;
      expect(await preparation.hasKey(id), isFalse);
      expect(calls.single.method, 'hasKey');
      expect(calls.single.arguments, {
        'accountId': 'boris',
        'registrationChallengeId': id,
      });
      native = (_) async => throw PlatformException(code: 'key_unavailable');
      await expectLater(preparation.hasKey(id), unavailable);
      expect(gateway.requests, isEmpty);
      await expectLater(preparation.prepare(), unavailable);
      native = (_) async => proof;
      await preparation.prepare();
      expect(gateway.keys.first, gateway.keys.last);
    },
  );

  test('rejects malformed or incomplete native result', () async {
    for (final invalid in [
      null,
      {},
      {...proof, 'signature': ''},
      {
        ...proof,
        'certificateChain': [''],
      },
    ]) {
      native = (_) async => invalid;
      await expectLater(preparation.prepare(), unavailable);
    }
  });

  test('cancellation while HTTP is pending skips generation', () async {
    final pending = Completer<ResponseBody>();
    gateway.pending = pending;
    final result = preparation.prepare();
    await gateway.sent.future;
    preparation.cancel();
    pending.complete(response(201, reply));
    await expectLater(result, unavailable);
    expect(calls, isEmpty);
  });

  for (final method in ['prepare', 'hasKey']) {
    test('late $method fails after a parallel refresh clears tokens', () async {
      final started = Completer<void>();
      final pending = Completer<Object?>();
      native = (_) {
        started.complete();
        return pending.future;
      };
      final result = method == 'prepare'
          ? preparation.prepare()
          : preparation.hasKey(id);
      await started.future;
      gateway.responses.addAll([
        response(401, {
          'error': {'code': 'invalid_access_token'},
        }),
        response(401, {}),
      ]);
      final failure = throwsA(isA<SessionRequestException>());
      await expectLater(
        auth.authenticatedRequest((_) => api.get('/resource', headers: {})),
        failure,
      );
      pending.complete(method == 'prepare' ? proof : true);
      await expectLater(result, failure);
    });
  }

  for (final fail in [false, true]) {
    test(
      'a late native ${fail ? "error" : "result"} cannot reach the next account',
      () async {
        final started = Completer<void>();
        final pending = Completer<Object?>();
        native = (_) {
          started.complete();
          return pending.future;
        };
        final previous = preparation.prepare();
        await started.future;
        gateway.responses.add(
          response(200, {
            'accessToken': token('anna'),
            'refreshToken': 'anna-refresh',
          }),
        );
        await auth.login(email: 'anna@example.test', password: 'test');
        native = (_) async => proof;
        await current().prepare();
        expect(calls.map((call) => call.arguments['accountId']), [
          'boris',
          'anna',
        ]);
        if (fail) {
          pending.completeError(PlatformException(code: 'key_unavailable'));
        } else {
          pending.complete(proof);
        }
        await expectLater(previous, throwsA(isA<SessionChangedException>()));
      },
    );
  }
}

ResponseBody response(int status, Object json, {int? retry}) =>
    ResponseBody.fromString(
      jsonEncode(json),
      status,
      headers: {
        'content-type': ['application/json'],
        if (retry != null) 'retry-after': ['$retry'],
      },
    );

class Gateway implements HttpClientAdapter {
  final requests = <RequestOptions>[];
  final responses = <ResponseBody>[];
  final sent = Completer<void>();
  final retrySent = Completer<void>();
  Completer<ResponseBody>? pending;
  int bodyBytes = 0;

  List<String> get keys => requests
      .map((r) => r.headers['Idempotency-Key'])
      .whereType<String>()
      .toList();

  @override
  Future<ResponseBody> fetch(
    RequestOptions options,
    Stream<Uint8List>? stream,
    Future<void>? cancelFuture,
  ) async {
    requests.add(options);
    if (stream != null) {
      await for (final bytes in stream) {
        bodyBytes += bytes.length;
      }
    }
    if (!sent.isCompleted) sent.complete();
    if (requests.length == 2) retrySent.complete();
    if (pending case final delayed?) return delayed.future;
    return responses.isEmpty ? response(201, reply) : responses.removeAt(0);
  }

  @override
  void close({bool force = false}) {}
}

class MemoryStore implements SecureValueStore {
  final values = <String, String>{};

  @override
  Future<void> delete(String key) async => values.remove(key);

  @override
  Future<String?> read(String key) async => values[key];

  @override
  Future<void> write(String key, String value) async => values[key] = value;
}
