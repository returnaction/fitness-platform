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
import 'package:fitness_app/features/challenges/my_task_screen.dart';
import 'package:fitness_app/features/challenges/my_tasks.dart';
import 'package:fitness_app/features/challenges/my_tasks_controller.dart';
import 'package:fitness_app/core/security/durable_secure_storage.dart';
import 'package:fitness_app/features/video_proof/capture_controller.dart';
import 'package:fitness_app/features/video_proof/capture_recovery.dart';
import 'package:fitness_app/features/video_proof/capture_requests.dart';
import 'package:fitness_app/features/video_proof/registration_preparation.dart';
import 'package:fitness_app/features/video_proof/registration_requests.dart';
import 'package:fitness_app/features/video_proof/task_preparation.dart'
    show TaskNotice, TaskPreview;
import 'package:fitness_app/features/video_proof/task_preview_screen.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import 'my_tasks_test.dart' show fixture;
import 'registration_preparation_test.dart'
    show MemoryStore, id, proof, reply, response, token;

const devices = '/api/v1/video-proof/devices';
const issue = '$devices/registration-challenges';
const nextId = '20b873e0-20d1-4a80-8237-f6481eec7250';
const device = '56dc835a-6c77-484b-9169-efb22be9db91';
const otherDevice = '8d3aa5b8-b3e4-4016-a995-a0a942e09d32';
const active = {
  'deviceId': device,
  'registeredAt': '2026-12-13T05:00:03Z',
  'status': 'ACTIVE',
};
const command = {'registrationChallengeId': id, ...proof};
const nextProof = {
  'certificateChain': ['bGVhZjI', 'cm9vdA'],
  'signature': 'c2lnMg',
};
const nextCommand = {'registrationChallengeId': nextId, ...nextProof};

// Keep request bodies and private storage out of failure messages.
void expectPrivate(Object? actual, Object? expected) {
  expect(equals(expected).matches(actual, {}), isTrue);
}

ResponseBody failure(int status, String code) => response(status, {
  'error': {'code': code},
}, retry: status == 429 ? 60 : null);

class _Gateway implements HttpClientAdapter {
  final requests = <RequestOptions>[];
  Iterable<RequestOptions> get posts =>
      requests.where((r) => r.path == devices);
  Iterable<Object?> get issuanceKeys => requests
      .where((r) => r.path == issue)
      .map((r) => r.headers['Idempotency-Key']);
  FutureOr<ResponseBody> Function(RequestOptions) register = (_) =>
      response(201, active);
  DateTime? expiry;
  ResponseBody? firstIssuanceError;
  FutureOr<ResponseBody>? rejectedCapture;
  ResponseBody? attemptStatus;
  late FutureOr<ResponseBody> Function() preparation;

  @override
  Future<ResponseBody> fetch(
    RequestOptions options,
    Stream<Uint8List>? stream,
    Future<void>? cancelFuture,
  ) async {
    requests.add(options);
    if (stream != null) await stream.drain<void>();
    switch (options.path) {
      case issue:
        if (issuanceKeys.length == 1 && firstIssuanceError != null) {
          return firstIssuanceError!;
        }
        return response(201, {
          ...reply,
          if (expiry != null) 'expiresAt': expiry!.toIso8601String(),
          if (issuanceKeys.toSet().length > 1)
            'registrationChallengeId': nextId,
        });
      case devices:
        return register(options);
      case '/api/v1/video-proof/capture-attempts':
        return rejectedCapture!;
      case '/api/v1/video-proof/capture-attempts/$nextId':
        return attemptStatus!;
      case '/api/v1/auth/logout':
        return response(200, {});
      case '/api/v1/auth/login':
        final owner = options.data['email'].split('@').first as String;
        return response(200, {
          'accessToken': token(owner),
          'refreshToken': 'test',
        });
      case '/api/v1/auth/refresh':
        return response(200, {
          'accessToken': '${token('boris')}2',
          'refreshToken': 'rotated',
        });
      default:
        if (options.path.endsWith('/preparation')) return preparation();
        throw StateError('Unexpected operation');
    }
  }

  @override
  void close({bool force = false}) {}
}

class _Disk extends MemoryStore {
  bool unreadable = false;
  Future<void> Function(String)? beforeWrite;

  @override
  Future<String?> read(String key) async {
    if (unreadable) throw PlatformException(code: 'unavailable');
    return super.read(key);
  }

  @override
  Future<void> write(String key, String value) async {
    await beforeWrite?.call(value);
    await super.write(key, value);
  }

  Object? get record => jsonDecode(values.values.single);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  const keys = MethodChannel('fitness/device_registration');
  const permissions = MethodChannel('fitness/task_permissions');
  late _Gateway gateway;
  late _Disk disk;
  late ProviderContainer container;
  late AuthRepository auth;
  late IdentityApiClient api;
  late TokenStorage tokens;
  late List<(String, String)> generated;
  late Set<(String, String)> available;
  late bool keyError;
  late bool granted;
  late int permissionCalls;

  void openApp([SecureValueStore? storage]) {
    auth = AuthRepository(api, tokens, SessionOperationCoordinator());
    container = ProviderContainer(
      overrides: [
        authRepositoryProvider.overrideWithValue(auth),
        identityApiClientProvider.overrideWithValue(api),
        registrationStorageProvider.overrideWithValue(storage ?? disk),
      ],
    );
  }

  RegistrationPreparation current() =>
      container.read(deviceRegistrationsProvider).current;
  Future<String> ensure() async =>
      (await current().ensureRegistered()).deviceId;
  Future<void> switchTo(String owner) async {
    await auth.logout();
    await auth.login(email: '$owner@example.test', password: 'test');
  }

  setUp(() async {
    gateway = _Gateway();
    disk = _Disk();
    generated = [];
    available = {};
    keyError = false;
    granted = true;
    permissionCalls = 0;
    final dio = Dio(BaseOptions(baseUrl: 'http://127.0.0.1:8088'))
      ..httpClientAdapter = gateway;
    addTearDown(dio.close);
    api = IdentityApiClient(dio);
    tokens = TokenStorage(MemoryStore());
    await tokens.write(
      SessionTokens(accessToken: token('boris'), refreshToken: 'test'),
    );
    openApp();
    addTearDown(() => container.dispose());
    const parts = MethodChannel('fitness/capture_parts');
    messenger.setMockMethodCallHandler(parts, (call) async {
      if (call.method == 'hasUploadNetwork') return true;
      expect(call.method, anyOf('interruptedAttempts', 'storedAttempts'));
      return <String>[];
    });
    addTearDown(() => messenger.setMockMethodCallHandler(parts, null));
    messenger.setMockMethodCallHandler(keys, (call) async {
      final key = (
        call.arguments['accountId'] as String,
        call.arguments['registrationChallengeId'] as String,
      );
      if (call.method == 'hasKey') {
        if (keyError) throw PlatformException(code: 'key_unavailable');
        return available.contains(key);
      }
      expect(call.method, 'prepare');
      generated.add(key);
      available.add(key);
      return key.$2 == id ? proof : nextProof;
    });
    messenger.setMockMethodCallHandler(permissions, (call) async {
      expect(call.method, 'request');
      permissionCalls++;
      return granted;
    });
    addTearDown(() {
      messenger.setMockMethodCallHandler(keys, null);
      messenger.setMockMethodCallHandler(permissions, null);
    });
  });

  final unavailable = throwsA(isA<RegistrationPreparationException>());
  final stale = throwsA(isA<SessionChangedException>());
  test('P27 blocks both commands until exactly Retry-After, then retries the same POST', () async {
    final start = DateTime.utc(2026, 12, 14);
    var now = start;
    final requests = RegistrationRequests(api, now: () => now);
    final pending = PreparedRegistration.fromProof(id, proof);
    gateway.register = (_) => response(429, {
      'error': {'code': 'registration_rate_limit_exceeded'},
    }, retry: 17);
    Future<RegisteredDevice> submit() =>
        requests.register(token('boris'), pending);
    await expectLater(submit(), throwsA(isA<IdentityApiException>()));
    gateway.register = (_) => response(200, active);

    for (final (millis, seconds) in [(0, 17), (1000, 16), (16999, 1)]) {
      now = start.add(Duration(milliseconds: millis));
      final blocked = throwsA(
        isA<RegistrationPreparationException>().having(
          (e) => e.message,
          'remaining time',
          'Try again in $seconds seconds.',
        ),
      );
      await expectLater(submit(), blocked);
      await expectLater(requests.fetch(token('boris')), blocked);
      expect(gateway.requests, hasLength(1));
    }

    now = start.add(const Duration(seconds: 17));
    expect((await submit()).deviceId, device);
    expect(gateway.posts, hasLength(2));
    for (final post in gateway.posts) {
      expectPrivate(post.data, command);
    }
    expect(gateway.issuanceKeys, isEmpty);
  });

  test('A01 A03 A04 C01 two consumers share the full command, then reuse the binding after restart', () async {
    final first = container.listen(deviceRegistrationsProvider, (_, _) {});
    final result = first.read().current.ensureRegistered();
    first.close();
    final second = current().ensureRegistered();
    for (final registration in await Future.wait([result, second])) {
      expect(registration.deviceId, device);
      expect(registration.registrationChallengeId, id);
    }
    expectPrivate(disk.record, {
      'registrationChallengeId': id,
      'deviceId': device,
    });
    expect(await ensure(), device);
    container.dispose();
    openApp();
    expect(await ensure(), device);
    expect(generated, [('boris', id)]);
    expect(gateway.requests.map((r) => r.path), [issue, devices]);
    final sent = gateway.posts.single;
    expect(sent.method, 'POST');
    expect(sent.contentType, 'application/json');
    expect(sent.headers.containsKey('Idempotency-Key'), isFalse);
    expect(sent.headers['Authorization'] == 'Bearer ${token('boris')}', isTrue);
    expectPrivate(sent.data, command);
  });

  test('A05 A06 A07 only a missing key permits replacement', () async {
    await ensure();
    final binding = disk.record;
    disk.unreadable = true;
    await expectLater(ensure(), unavailable);
    disk.unreadable = false;
    keyError = true;
    await expectLater(ensure(), unavailable);
    expectPrivate(disk.record, binding);
    keyError = false;
    expect(await ensure(), device);
    expect(gateway.requests, hasLength(2));
    available.clear();
    gateway.register = (_) =>
        response(201, {...active, 'deviceId': otherDevice});
    expect(await ensure(), otherDevice);
    expect(generated, [('boris', id), ('boris', nextId)]);
    expect(gateway.issuanceKeys.toSet(), hasLength(2));
  });

  test('A07 corrupt storage never triggers issuance', () async {
    await ensure();
    disk.values[disk.values.keys.single] = '{';
    await expectLater(ensure(), unavailable);
    expect(gateway.requests, hasLength(2));
  });

  test('A02 B01–05 D11 server committed before timeout, expired replay after restart', () async {
    final committed = <String, Object>{};
    final expiry = gateway.expiry = DateTime.now().toUtc().add(
      const Duration(seconds: 2),
    );
    gateway.register = (r) {
      expectPrivate(disk.record, command);
      if (committed.isEmpty) {
        committed.addAll(active);
        throw DioException.receiveTimeout(
          timeout: const Duration(seconds: 30),
          requestOptions: r,
        );
      }
      expectPrivate(r.data, command);
      return response(200, committed);
    };
    await expectLater(ensure(), throwsA(isA<IdentityNetworkException>()));
    container.dispose();
    await Future<void>.delayed(
      expiry.difference(DateTime.now()) + const Duration(milliseconds: 10),
    );
    openApp();
    expect(await ensure(), device);
    expect(gateway.requests.map((r) => r.path), [issue, devices, devices]);
    expect(generated, hasLength(1));
    expectPrivate(disk.record, {
      'registrationChallengeId': id,
      'deviceId': device,
    });
  });

  test('B07 failure writing confirmation leaves an exact replay', () async {
    disk.beforeWrite = (value) async {
      if (jsonDecode(value)['deviceId'] != null) {
        throw PlatformException(code: 'disk');
      }
    };
    await expectLater(ensure(), unavailable);
    expectPrivate(disk.record, command);
    disk.beforeWrite = null;
    gateway.register = (_) => response(200, active);
    expect(await ensure(), device);
    expectPrivate(gateway.posts.map((r) => r.data).toList(), [
      command,
      command,
    ]);
    expect(generated, hasLength(1));
  });

  for (final restart in [false, true]) {
    test(
      'P26 confirmation flush fails after a successful POST, restart=$restart',
      () async {
        final persisted = <String, String>{};
        var failConfirmation = true;
        Future<void> flush() async {
          if (disk.record case {'deviceId': String _} when failConfirmation) {
            failConfirmation = false;
            throw PlatformException(code: 'disk');
          }
          persisted
            ..clear()
            ..addAll(disk.values);
        }

        container.dispose();
        openApp(DurableSecureStorage(disk, flush: flush));
        await expectLater(ensure(), unavailable);
        expectPrivate(jsonDecode(persisted.values.single), command);
        expectPrivate(disk.record, {
          'registrationChallengeId': id,
          'deviceId': device,
        });

        if (restart) {
          container.dispose();
          disk.values
            ..clear()
            ..addAll(persisted);
          openApp(
            DurableSecureStorage(disk, flush: flush, verifyFirstRead: true),
          );
        }
        gateway.register = (_) => response(200, active);
        expect(await ensure(), device);
        expect(gateway.posts, hasLength(restart ? 2 : 1));
        expectPrivate(gateway.posts.last.data, command);
        expect(generated, hasLength(1));
        expectPrivate(jsonDecode(persisted.values.single), {
          'registrationChallengeId': id,
          'deviceId': device,
        });
      },
    );
  }

  test('B09 uncommitted pending remains visible but cannot be sent until flush succeeds', () async {
    var failed = true;
    Future<void> flush() async {
      if (failed) throw PlatformException(code: 'commit_failed');
    }

    container.dispose();
    openApp(DurableSecureStorage(disk, flush: flush));
    await expectLater(ensure(), unavailable);
    expectPrivate(disk.record, command);
    await expectLater(ensure(), unavailable);
    expect(gateway.posts, isEmpty);
    failed = false;
    expect(await ensure(), device);
    expectPrivate(gateway.posts.single.data, command);
    expect(generated, hasLength(1));
  });

  test('confirmed registration reads do not force disk writes', () async {
    var commits = 0;
    container.dispose();
    openApp(
      DurableSecureStorage(
        disk,
        flush: () async {
          commits++;
        },
      ),
    );
    expect(await ensure(), device);
    expect(commits, 2);
    expect(await ensure(), device);
    expect(await ensure(), device);
    expect(commits, 2);
    container.dispose();
    openApp(
      DurableSecureStorage(
        disk,
        flush: () async {
          commits++;
        },
        verifyFirstRead: true,
      ),
    );
    expect(await ensure(), device);
    expect(await ensure(), device);
    expect(commits, 3);
    expect(gateway.posts, hasLength(1));
  });

  test(
    'a new engine confirms a previous failed disk write before replay',
    () async {
      var fail = true;
      Future<void> flush() async {
        if (fail) throw PlatformException(code: 'commit_failed');
      }

      container.dispose();
      openApp(DurableSecureStorage(disk, flush: flush));
      await expectLater(ensure(), unavailable);
      container.dispose();
      openApp(DurableSecureStorage(disk, flush: flush, verifyFirstRead: true));
      await expectLater(ensure(), unavailable);
      expect(gateway.posts, isEmpty);
      fail = false;
      expect(await ensure(), device);
      expect(gateway.posts, hasLength(1));
      expect(generated, hasLength(1));
    },
  );

  test('B09 failed persistence prevents POST', () async {
    disk.beforeWrite = (value) async {
      throw PlatformException(code: 'disk');
    };
    await expectLater(ensure(), unavailable);
    expect(gateway.posts, isEmpty);
    expect(disk.values.keys, isEmpty);
    disk.beforeWrite = null;
    expect(await ensure(), device);
    expect(gateway.issuanceKeys.toSet(), hasLength(1));
  });

  for (final (status, code) in [
    (404, 'registration_challenge_not_found'),
    (409, 'device_registration_required'),
    (410, 'registration_challenge_expired'),
  ]) {
    test(
      'B06 D05 D06 $code replaces the key once after lost confirmation',
      () async {
        gateway.register = (r) => throw DioException.connectionError(
          requestOptions: r,
          reason: 'response lost',
        );
        await expectLater(ensure(), throwsA(isA<IdentityNetworkException>()));
        gateway.register = (r) => r.data['registrationChallengeId'] == id
            ? failure(status, code)
            : response(201, {...active, 'deviceId': otherDevice});
        expect(await ensure(), otherDevice);
        expect(gateway.requests.map((r) => r.path), [
          issue,
          devices,
          devices,
          issue,
          devices,
        ]);
        expect(gateway.issuanceKeys.toSet(), hasLength(2));
        expectPrivate(gateway.posts.map((r) => r.data).toList(), [
          command,
          command,
          nextCommand,
        ]);
        expect(generated, [('boris', id), ('boris', nextId)]);
        expect(available, contains(('boris', id)));
        expectPrivate(disk.record, {
          'registrationChallengeId': nextId,
          'deviceId': otherDevice,
        });
      },
    );
  }

  test('B06 bounded replacement on repeated 404', () async {
    gateway.register = (_) => failure(404, 'registration_challenge_not_found');
    await expectLater(ensure(), throwsA(isA<IdentityApiException>()));
    expect(gateway.posts, hasLength(2));
  });

  test('B08 malformed successful responses never replace pending', () async {
    for (final (status, body) in [
      (202, active),
      (200, {...active, 'registeredAt': '2026-02-31T00:00:00Z'}),
      (201, {...active, 'deviceId': 'not-a-uuid'}),
      (200, {...active, 'status': 'REVOKED'}),
      (200, {...active, 'extra': 'unexpected'}),
    ]) {
      gateway.register = (_) => response(status, body);
      await expectLater(ensure(), throwsA(isA<FormatException>()));
      expectPrivate(disk.record, command);
    }
    expect(generated, hasLength(1));
  });

  test(
    'C03 C04 logout preserves independent account bindings and aliases',
    () async {
      expect(await ensure(), device);
      await switchTo('anna');
      gateway.register = (_) =>
          response(201, {...active, 'deviceId': otherDevice});
      expect(await ensure(), otherDevice);
      await switchTo('boris');
      expect(await ensure(), device);
      expect(disk.values.keys, hasLength(2));
      expect(generated, [('boris', id), ('anna', nextId)]);
      expect(gateway.posts, hasLength(2));
    },
  );

  for (final owner in ['anna', 'boris']) {
    for (final status in [201, 503]) {
      test('C05 C06 late $status after signing in as $owner', () async {
        final sent = Completer<void>();
        final delayed = Completer<ResponseBody>();
        gateway.register = (_) {
          sent.complete();
          return delayed.future;
        };
        final old = ensure();
        await sent.future;
        await switchTo(owner);
        delayed.complete(
          status == 201
              ? response(201, active)
              : failure(503, 'service_unavailable'),
        );
        await expectLater(old, stale);
        expectPrivate(disk.record, command);
        gateway.register = (_) => owner == 'anna'
            ? response(201, {...active, 'deviceId': otherDevice})
            : response(200, active);
        expect(await ensure(), owner == 'anna' ? otherDevice : device);
        expect(generated, hasLength(owner == 'anna' ? 2 : 1));
      });
    }
  }

  test(
    'C07 changing account while writing cannot redirect the binding',
    () async {
      final writing = Completer<void>();
      final resume = Completer<void>();
      disk.beforeWrite = (value) async {
        if (jsonDecode(value)['deviceId'] == device) {
          writing.complete();
          await resume.future;
        }
      };
      final old = ensure();
      await writing.future;
      await switchTo('anna');
      resume.complete();
      await expectLater(old, stale);
      gateway.register = (_) =>
          response(201, {...active, 'deviceId': otherDevice});
      expect(await ensure(), otherDevice);
      expect(disk.values.keys, hasLength(2));
      await switchTo('boris');
      expect(await ensure(), device);
    },
  );

  test('C08 cancel after POST retains the command', () async {
    final sent = Completer<void>();
    final delayed = Completer<ResponseBody>();
    gateway.register = (_) {
      sent.complete();
      return delayed.future;
    };
    final old = ensure();
    await sent.future;
    current().cancel();
    delayed.complete(response(201, active));
    await expectLater(old, unavailable);
    expectPrivate(disk.record, command);
    gateway.register = (_) => response(200, active);
    expect(await ensure(), device);
    expectPrivate(gateway.posts.map((r) => r.data).toList(), [
      command,
      command,
    ]);
    expect(generated, hasLength(1));
  });

  test(
    'D01 one session refresh replays devices with the rotated token',
    () async {
      gateway.register = (_) => gateway.posts.length == 1
          ? failure(401, 'invalid_access_token')
          : response(201, active);
      expect(await ensure(), device);
      expect(gateway.requests.map((r) => r.path), [
        issue,
        devices,
        '/api/v1/auth/refresh',
        devices,
      ]);
      expectPrivate(gateway.posts.map((r) => r.data).toList(), [
        command,
        command,
      ]);
      expect(
        gateway.posts.last.headers['Authorization'] ==
            'Bearer ${token('boris')}2',
        isTrue,
      );
    },
  );

  test('D02 consumed issuance never submits another key', () async {
    gateway.firstIssuanceError = failure(
      409,
      'registration_challenge_consumed',
    );
    await expectLater(ensure(), throwsA(isA<IdentityApiException>()));
    expect(gateway.requests.map((r) => r.path), [issue]);
    expect(generated, isEmpty);
  });

  test(
    'a different 410 during issuance preserves the original operation',
    () async {
      gateway.firstIssuanceError = failure(410, 'unexpected_error');
      await expectLater(ensure(), throwsA(isA<IdentityApiException>()));
      expect(gateway.requests, hasLength(1));
      expect(await ensure(), device);
      expect(gateway.issuanceKeys.toSet(), hasLength(1));
      expect(generated, hasLength(1));
    },
  );

  test('D06 expired issuance gets one new Idempotency-Key', () async {
    gateway.firstIssuanceError = failure(410, 'registration_challenge_expired');
    expect(await ensure(), device);
    expect(gateway.requests.map((r) => r.path), [issue, issue, devices]);
    expect(gateway.issuanceKeys.toSet(), hasLength(2));
    expect(generated, [('boris', nextId)]);
    expectPrivate(gateway.posts.single.data, nextCommand);
  });

  for (final (status, code) in [
    (409, 'device_registration_required'),
    (404, 'device_not_found'),
    (409, 'device_revoked'),
  ]) {
    test(
      'T010 rejected device $code never reuses a stale registration',
      () async {
        final old = await current().ensureRegistered();
        gateway.rejectedCapture = failure(status, code);
        final capture = CaptureRequests(
          auth,
          api,
          nextId,
          old,
          registration: current(),
        );
        await expectLater(
          capture.create(nextId),
          throwsA(isA<IdentityApiException>()),
        );
        if (code == 'device_revoked') {
          await expectLater(ensure(), unavailable);
          expect(generated, hasLength(1));
          return;
        }
        gateway.register = (_) =>
            response(201, {...active, 'deviceId': otherDevice});
        expect(await ensure(), otherDevice);
        await current().rejectDevice(old, revoked: false);
        expect(await ensure(), otherDevice);
        expect(generated, [('boris', id), ('boris', nextId)]);
      },
    );
  }

  test('D04 known revocation survives restart, cleanup and key loss', () async {
    gateway.register = (_) => failure(409, 'device_revoked');
    await expectLater(
      ensure(),
      throwsA(
        isA<IdentityApiException>().having(
          (e) => e.code,
          'code',
          'device_revoked',
        ),
      ),
    );
    container.dispose();
    openApp();
    gateway.register = (_) => failure(404, 'registration_challenge_not_found');
    final revoked = throwsA(
      isA<RegistrationPreparationException>().having(
        (e) => e.message,
        'message',
        contains('revoked'),
      ),
    );
    await expectLater(ensure(), revoked);
    available.clear();
    await expectLater(ensure(), revoked);
    expect(gateway.requests.map((r) => r.path), [issue, devices]);
    expect(generated, hasLength(1));
    expectPrivate(disk.record, {
      'registrationChallengeId': id,
      'status': 'REVOKED',
    });
    await switchTo('anna');
    gateway.register = (_) =>
        response(201, {...active, 'deviceId': otherDevice});
    expect(await ensure(), otherDevice);
  });

  for (final (status, code) in [
    (400, 'invalid_request'),
    (409, 'registration_challenge_consumed'),
    (409, 'device_key_already_registered'),
    (422, 'invalid_device_signature'),
    (422, 'device_attestation_failed'),
    (429, 'registration_rate_limit_exceeded'),
    (503, 'attestation_unavailable'),
    (503, 'service_unavailable'),
    (404, 'task_not_found'),
    (503, 'registration_challenge_not_found'),
  ]) {
    test(
      'D02 D03 D07–10 D12 $status $code never silently replaces the device',
      () async {
        gateway.register = (_) => failure(status, code);
        await expectLater(
          ensure(),
          throwsA(
            isA<IdentityApiException>().having((e) => e.code, 'code', code),
          ),
        );
        expect(gateway.posts, hasLength(1));
        expectPrivate(disk.record, command);
        if (status == 429) {
          current().cancel();
          await expectLater(ensure(), unavailable);
          expect(gateway.posts, hasLength(1));
        } else if (status == 503) {
          gateway.register = (_) => response(200, active);
          expect(await ensure(), device);
          expectPrivate(gateway.posts.map((r) => r.data).toList(), [
            command,
            command,
          ]);
        }
        expect(generated, hasLength(1));
      },
    );
  }

  group('My task', () {
    late MyTasksController tasks;
    late MyTasksResponse data;
    late String taskId;
    final start = find.text('Start task');
    final preview = find.text('Start recording');
    final durations = <int>[];
    final disposed = <int>[];
    late MethodChannel camera;
    String? cameraError;
    Completer<void>? firstFrame;
    ResponseBody action(String name, {int duration = 600}) => response(200, {
      'taskId': taskId,
      'nextAction': name,
      'serverTime': data.serverTime.toIso8601String(),
      'deadlineAt': data.items.first.deadlineAt.toIso8601String(),
      if (name == 'PREVIEW') 'maxDurationSeconds': duration,
      if (name == 'WAIT_FOR_AUTHORIZATION' || name == 'RESUME_UPLOAD')
        'attemptId': nextId,
      if (name == 'RESUME_UPLOAD') 'uploadDeadlineAt': '2026-12-13T05:00:00Z',
    });

    setUp(() {
      data = MyTasksResponse.fromJson(fixture('boris'));
      taskId = data.items.first.tasks.first.taskId;
      tasks = MyTasksController(() async => data, () => true);
      tasks.value = AsyncSnapshot.withData(ConnectionState.done, data);
      addTearDown(tasks.dispose);
      gateway.preparation = () => action('PREVIEW');
    });

    Future<void> open(WidgetTester tester) async {
      durations.clear();
      disposed.clear();
      firstFrame = null;
      cameraError = null;
      messenger.setMockMethodCallHandler(SystemChannels.platform_views, (
        call,
      ) async {
        final args = call.arguments;
        if (call.method == 'resize') {
          return {'width': args['width'], 'height': args['height']};
        }
        if (call.method == 'dispose') disposed.add(args['id'] as int);
        if (call.method != 'create') return null;
        expect(args['viewType'], 'fitness/task_preview');
        final params = const StandardMessageCodec().decodeMessage(
          ByteData.sublistView(args['params'] as Uint8List),
        ) as Map;
        camera = MethodChannel('fitness/task_preview/${args['id']}');
        messenger.setMockMethodCallHandler(camera, (command) async {
          expect(command.method, 'start');
          expect(command.arguments, isNull);
          durations.add(params['maxDurationSeconds'] as int);
          await firstFrame?.future;
          if (cameraError case final error?) {
            throw PlatformException(code: error);
          }
          return null;
        });
        return args['id'];
      });
      // Create the session queue inside the widget test's FakeAsync zone.
      container.dispose();
      openApp();
      await tester.pumpWidget(
        UncontrolledProviderScope(
          container: container,
          child: MaterialApp(
            home: Builder(
              builder: (context) => TextButton(
                onPressed: () => Navigator.push<void>(
                  context,
                  MaterialPageRoute(
                    builder: (_) => MyTaskScreen(
                      controller: tasks,
                      taskId: taskId,
                      deadlineAt: data.items.first.deadlineAt,
                    ),
                  ),
                ),
                child: const Text('Open'),
              ),
            ),
          ),
        ),
      );
      await tester.tap(find.text('Open'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(start);
    }

    testWidgets('T009 opens the selected duel twice without start or abort', (
      tester,
    ) async {
      taskId = data.items[1].tasks.first.taskId;
      gateway.preparation = () => action('PREVIEW', duration: 300);
      await open(tester);
      for (var i = 0; i < 2; i++) {
        await tester.ensureVisible(start);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(find.text('Duel with Anna'), findsOneWidget);
        expect(find.text('Push-ups · 20 reps'), findsOneWidget);
        expect(
          tester
              .widget<FilledButton>(
                find.widgetWithText(FilledButton, 'Start recording'),
              )
              .onPressed,
          isNotNull,
        );
        await tester.pageBack();
        await tester.pumpAndSettle();
        expect(disposed, hasLength(i + 1));
      }
      expect(durations, [300, 300]);
      expect(gateway.requests.map((r) => r.path), [
        '/api/v1/video-proof/tasks/$taskId/preparation',
        issue,
        devices,
        '/api/v1/video-proof/tasks/$taskId/preparation',
      ]);
    });

    testWidgets('T009 T017 permission denial, settings and explicit retry', (
      tester,
    ) async {
      final calls = <String>[];
      messenger.setMockMethodCallHandler(permissions, (call) async {
        calls.add(call.method);
        return call.method == 'request' ? granted : null;
      });
      granted = false;
      await open(tester);
      await tester.tap(start);
      await tester.pumpAndSettle();
      expect(durations, isEmpty);
      expect(
        find.text('Camera and microphone access is required.'),
        findsOneWidget,
      );
      final settings = find.text('Open settings');
      await tester.ensureVisible(settings);
      await tester.tap(settings);
      await tester.pumpAndSettle();
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
      granted = true;
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      await tester.pumpAndSettle();
      expect(calls, ['request', 'openSettings']);
      expect(gateway.requests, hasLength(1));
      expect(durations, isEmpty);
      await tester.ensureVisible(start);
      await tester.tap(start);
      await tester.tap(start);
      await tester.pumpAndSettle();
      expect(calls, ['request', 'openSettings', 'request']);
      final path = '/api/v1/video-proof/tasks/$taskId/preparation';
      expect(gateway.requests.map((r) => r.path), [path, path, issue, devices]);
      expect(durations, [600]);
      expect(preview, findsOneWidget);
    });

    testWidgets('T017 identical push-ups keep distinct recording commands', (
      tester,
    ) async {
      final duel = data.items[1].tasks.single.taskId;
      final group = data.items.first.tasks.first.taskId;
      taskId = duel;
      await open(tester);
      for (final (selected, title, reps) in [
        (duel, 'Duel with Anna', 20),
        (group, 'Evening group', 10),
      ]) {
        if (selected == group) {
          taskId = group;
          await tester.tap(find.text('Open'));
          await tester.pumpAndSettle();
        }
        expect(find.text('Goal: $reps reps'), findsOneWidget);
        await tester.ensureVisible(start);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(find.text(title), findsOneWidget);
        expect(find.text('Push-ups · $reps reps'), findsOneWidget);
        // A competing recording for this task must not block the other one.
        gateway.rejectedCapture = failure(409, 'capture_already_active');
        await tester.ensureVisible(preview);
        await tester.tap(preview);
        await tester.pumpAndSettle();
        expect(
          find.text('A recording is already active for this task.'),
          findsOneWidget,
        );
        expectPrivate(gateway.requests.last.data, {
          'taskId': selected,
          'deviceId': device,
        });
        await tester.pageBack();
        await tester.pumpAndSettle();
      }
      const create = '/api/v1/video-proof/capture-attempts';
      expect(gateway.requests.map((r) => r.path), [
        '/api/v1/video-proof/tasks/$duel/preparation',
        issue,
        devices,
        create,
        '/api/v1/video-proof/tasks/$group/preparation',
        create,
      ]);
      final commands = gateway.requests.where((r) => r.path == create);
      expect(commands.map((r) => r.method), ['POST', 'POST']);
      expect(
        commands
            .map((r) => r.headers['Idempotency-Key'])
            .whereType<String>()
            .toSet(),
        hasLength(2),
      );
      expect(disposed, hasLength(2));
    });

    testWidgets('T009 no preview if task removed during registration', (
      tester,
    ) async {
      final delayed = Completer<ResponseBody>();
      gateway.register = (_) => delayed.future;
      await open(tester);
      await tester.tap(start);
      await tester.pumpAndSettle();
      expect(gateway.posts, hasLength(1));
      data = MyTasksResponse.fromJson({
        'serverTime': data.serverTime.toIso8601String(),
        'items': [],
      });
      await tasks.refresh();
      delayed.complete(response(201, active));
      await tester.pumpAndSettle();
      expect(durations, isEmpty);
      expect(find.text('This task is no longer available.'), findsOneWidget);
    });

    testWidgets('T009 keeps the same preview visible when the window shrinks', (
      tester,
    ) async {
      await open(tester);
      await tester.tap(start);
      await tester.pumpAndSettle();
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetDevicePixelRatio);
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetPadding);
      addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);

      final view = find.byType(AndroidView);
      for (final (width, height, scale) in [
        (360.0, 800.0, 1.0),
        (640.0, 320.0, 1.0),
        (440.0, 240.0, 1.3),
        (800.0, 220.0, 2.0),
        (360.0, 800.0, 2.0),
      ]) {
        tester.view.physicalSize = Size(width, height);
        tester.view.padding = const FakeViewPadding(top: 24, bottom: 16);
        tester.platformDispatcher.textScaleFactorTestValue = scale;
        await tester.pumpAndSettle();
        expect(tester.takeException(), isNull);
        final frame = tester.getRect(view);
        final availableHeight = height - 24 - 16 - kToolbarHeight;
        expect(frame.width, greaterThanOrEqualTo(width * 0.6));
        expect(frame.height, greaterThanOrEqualTo(availableHeight * 0.6));
        await tester.ensureVisible(preview);
        await tester.pumpAndSettle();
        expect(frame.overlaps(tester.getRect(preview)), isFalse);
        expect(tester.getCenter(preview).dy, lessThan(height - 16));
      }
      expect(durations, [600]);
      expect(disposed, isEmpty);
      await tester.pageBack();
      await tester.pumpAndSettle();
      expect(disposed, hasLength(1));
    });

    testWidgets('T009 waits exactly ten seconds for the first frame', (
      tester,
    ) async {
      await open(tester);
      firstFrame = Completer<void>();
      final route = MaterialPageRoute<TaskNotice>(
        builder: (_) => TaskPreviewScreen(
          title: 'Duel with Anna',
          goal: 'Push-ups · 20 reps',
          capture: CaptureController(
            TaskPreview(600, const Duration(minutes: 10)),
            CaptureRequests(
              auth,
              api,
              taskId,
              RegisteredDevice.fromResponse(id, active),
            ),
            CaptureRecovery(),
          ),
        ),
      );
      // Anchor the fake clock to the first build, independently of registration.
      final result = Navigator.of(tester.element(start)).push(route);
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 9999));
      expect(durations, [600]);
      expect(route.isCurrent, isTrue);
      expect(disposed, isEmpty);
      expect(preview, findsNothing);
      await tester.pump(const Duration(milliseconds: 1));
      expect(route.isCurrent, isFalse);
      await tester.pumpAndSettle();
      expect((await result)?.message, contains('720p front camera'));
      expect(disposed, hasLength(1));
      firstFrame!.complete();
      await tester.pumpAndSettle();
      expect(preview, findsNothing);
    });

    testWidgets('T009 missing first frame disposes the view before retry', (
      tester,
    ) async {
      await open(tester);
      firstFrame = Completer<void>();
      await tester.tap(start);
      await tester.pumpAndSettle();
      expect(find.textContaining('720p front camera'), findsOneWidget);
      expect(disposed, hasLength(1));
      firstFrame!.complete();
      await tester.pumpAndSettle();
      expect(preview, findsNothing);
      await tester.ensureVisible(start);
      await tester.tap(start);
      await tester.pumpAndSettle();
      expect(preview, findsOneWidget);
      expect(durations, [600, 600]);
      expect(gateway.posts, hasLength(1));
    });

    testWidgets('T009 storage failure, retry and loss of camera', (
      tester,
    ) async {
      await open(tester);
      cameraError = 'INSUFFICIENT_STORAGE';
      await tester.tap(start);
      await tester.pumpAndSettle();
      expect(find.textContaining('Free up storage'), findsOneWidget);
      expect(disposed, hasLength(1));
      cameraError = null;
      await tester.ensureVisible(start);
      await tester.tap(start);
      await tester.pumpAndSettle();
      expect(preview, findsOneWidget);
      await messenger.handlePlatformMessage(
        camera.name,
        camera.codec.encodeMethodCall(
          const MethodCall('failed', 'CAMERA_UNAVAILABLE'),
        ),
        null,
      );
      await tester.pumpAndSettle();
      expect(find.textContaining('720p front camera'), findsOneWidget);
      expect(disposed, hasLength(2));
      expect(gateway.requests, hasLength(4));
    });

    for (final ready in [false, true]) {
      testWidgets('T009 Android pauses before Flutter hides, ready=$ready', (
        tester,
      ) async {
        await open(tester);
        if (!ready) cameraError = 'PREVIEW_PAUSED';
        await tester.tap(start);
        await tester.pumpAndSettle();
        if (ready) {
          expect(preview, findsOneWidget);
          await messenger.handlePlatformMessage(
            camera.name,
            camera.codec.encodeMethodCall(const MethodCall('paused')),
            null,
          );
          await tester.pumpAndSettle();
        }
        expect(disposed, hasLength(1));
        expect(find.textContaining('720p front camera'), findsNothing);
        expect(start, findsOneWidget);
        expect(gateway.requests, hasLength(3));
        cameraError = null;
        await tester.ensureVisible(start);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(preview, findsOneWidget);
        expect(durations, [600, 600]);
        expect(gateway.posts, hasLength(1));
      });
    }

    for (final openDuringScan in [false, true]) {
      testWidgets(
        'T012 shows a background refusal once, card already open=$openDuringScan',
        (tester) async {
          await open(tester);
          if (!openDuringScan) {
            await tester.pageBack();
            await tester.pumpAndSettle();
          }
          const parts = MethodChannel('fitness/capture_parts');
          const signing = MethodChannel('fitness/capture_signature');
          var deleted = false;
          messenger.setMockMethodCallHandler(parts, (call) async {
            if (call.method == 'deleteParts') {
              expectSync(call.arguments['attemptId'], nextId);
              deleted = true;
              return null;
            }
            expectSync(call.method, 'storedAttempts');
            return [
              if (!deleted)
                {
                  'attemptId': nextId,
                  'deviceId': device,
                  'taskId': taskId,
                  'registrationChallengeId': id,
                },
            ];
          });
          messenger.setMockMethodCallHandler(
            signing,
            (call) async => 'signed-get',
          );
          addTearDown(() => messenger.setMockMethodCallHandler(signing, null));
          gateway.attemptStatus = response(200, {
            'attemptId': nextId,
            'taskId': taskId,
            'state': 'FAILED',
            'startedAt': '2026-12-13T04:59:23Z',
            'sealedAt': '2026-12-13T05:00:00Z',
            'serverTime': '2026-12-13T05:00:01Z',
            'taskDeadlineAt': '2026-12-13T05:10:00Z',
            'finishedAt': '2026-12-13T05:00:01Z',
            'lastAcceptedPartNumber': 3,
            'failureCode': 'TASK_UNAVAILABLE',
          });
          final recovery = container.read(captureRecoveryProvider);
          final scan = recovery.checkStoredAttempts(auth, api, 'boris');
          await tester.pumpAndSettle();
          await scan;
          expect(deleted, isTrue);
          if (!openDuringScan) await tester.tap(find.text('Open'));
          await tester.pumpAndSettle();
          final reason = find.textContaining('Повторная запись недоступна.');
          expect(reason, findsOneWidget);
          expect(
            tester
                .widget<FilledButton>(
                  find.widgetWithText(FilledButton, 'Start task'),
                )
                .onPressed,
            isNull,
          );
          expect(permissionCalls, 0);
          await tester.pageBack();
          await tester.pumpAndSettle();
          await tester.tap(find.text('Open'));
          await tester.pumpAndSettle();
          expect(reason, findsNothing);
        },
      );
    }

    testWidgets(
      'T012 hidden camera returns its interruption to the current player',
      (tester) async {
        final delayed = Completer<ResponseBody>();
        gateway.rejectedCapture = delayed.future;
        await open(tester);
        await tester.tap(start);
        await tester.pumpAndSettle();
        await tester.ensureVisible(preview);
        await tester.tap(preview);
        await tester.pumpAndSettle();
        expect(find.text('Checking task access…'), findsOneWidget);
        tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
        tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        delayed.complete(failure(409, 'task_deadline_passed'));
        await tester.pumpAndSettle();
        expect(find.textContaining('app left the foreground'), findsOneWidget);
        expect(disposed, hasLength(1));
        expect(durations, [600]);
      },
    );

    testWidgets('T012 hidden during preparation does not open a late preview', (
      tester,
    ) async {
      final delayed = Completer<ResponseBody>();
      gateway.preparation = () => delayed.future;
      await open(tester);
      await tester.tap(start);
      await tester.pumpAndSettle();
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      delayed.complete(action('PREVIEW'));
      await tester.pumpAndSettle();
      expect(durations, isEmpty);
      expect(gateway.posts, isEmpty);
      expect(preview, findsNothing);
    });

    for (final sealed in [false, true]) {
      testWidgets(
        'T012 pending attempt blocks camera and registration, sealed=$sealed',
        (tester) async {
          await open(tester);
          const parts = MethodChannel('fitness/capture_parts');
          const signing = MethodChannel('fitness/capture_signature');
          messenger.setMockMethodCallHandler(parts, (call) async {
            expect(call.method, 'storedAttempts');
            return [
              {
                'attemptId': nextId,
                'deviceId': device,
                'taskId': taskId,
                'registrationChallengeId': id,
              },
            ];
          });
          messenger.setMockMethodCallHandler(signing, (call) async {
            expect(call.method, 'get');
            return 'signed-get';
          });
          addTearDown(() => messenger.setMockMethodCallHandler(signing, null));
          gateway.attemptStatus = sealed
              ? response(200, {
                  'attemptId': nextId,
                  'taskId': taskId,
                  'state': 'SEALED',
                  'startedAt': '2026-12-13T04:59:23Z',
                  'sealedAt': '2026-12-13T05:00:00Z',
                  'serverTime': '2026-12-13T05:00:01Z',
                  'taskDeadlineAt': '2026-12-13T05:10:00Z',
                  'finishedAt': null,
                  'authorizationRecoveryBlocked': false,
                  'lastAcceptedPartNumber': 3,
                })
              : failure(503, 'service_unavailable');
          await tester.tap(start);
          await tester.pumpAndSettle();
          expect(
            find.textContaining(
              sealed ? 'Waiting for upload authorization' : 'Could not confirm',
            ),
            findsOneWidget,
          );
          expect(gateway.requests, hasLength(1));
          expect(permissionCalls, 0);
          expect(durations, isEmpty);
        },
      );
    }

    testWidgets('T009 background closes preview without automatic reopening', (
      tester,
    ) async {
      await open(tester);
      await tester.tap(start);
      await tester.pumpAndSettle();
      expect(preview, findsOneWidget);
      for (final state in [
        AppLifecycleState.paused,
        AppLifecycleState.resumed,
      ]) {
        tester.binding.handleAppLifecycleStateChanged(state);
      }
      await tester.pumpAndSettle();
      expect(disposed, hasLength(1));
      expect(start, findsOneWidget);
      expect(durations, [600]);
      expect(gateway.requests, hasLength(3));
    });

    testWidgets(
      'P23 unavailable Video Proof stops before permissions and allows retry',
      (tester) async {
        gateway.preparation = () => failure(502, 'upstream_unavailable');
        await open(tester);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(
          find.text('Could not prepare this task. Try again.'),
          findsOneWidget,
        );
        expect(permissionCalls, 0);
        expect(gateway.requests, hasLength(1));

        gateway.preparation = () => action('PREVIEW');
        await tester.ensureVisible(start);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(preview, findsOneWidget);
        expect(permissionCalls, 1);
        expect(gateway.posts, hasLength(1));
      },
    );

    for (final (status, code, message) in [
      (422, 'device_attestation_failed', 'Device verification failed.'),
      (429, 'registration_rate_limit_exceeded', 'Try again in 17 seconds.'),
    ]) {
      testWidgets('P24 P27 show $code and preserve pending on reopening', (
        tester,
      ) async {
        gateway.register = (_) => response(status, {
          'error': {'code': code},
        }, retry: status == 429 ? 17 : null);
        await open(tester);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(find.text(message), findsOneWidget);
        expectPrivate(disk.record, command);
        await tester.pageBack();
        await tester.pumpAndSettle();
        await tester.tap(find.text('Open'));
        await tester.pumpAndSettle();
        await tester.ensureVisible(start);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(preview, findsNothing);
        if (status == 429) {
          expect(
            find.textContaining(
              RegExp(r'^Try again in ([1-9]|1[0-7]) seconds\.$'),
            ),
            findsOneWidget,
          );
          final reads = gateway.requests.where(
            (r) =>
                r.method == 'GET' &&
                r.path == '/api/v1/video-proof/tasks/$taskId/preparation',
          );
          expect(reads, hasLength(2));
        }
        expect(gateway.issuanceKeys, hasLength(1));
        expect(generated, hasLength(1));
        expect(gateway.posts, hasLength(status == 429 ? 1 : 2));
        expectPrivate(gateway.posts.last.data, command);
      });
    }

    for (final (code, message) in [
      ('proof_upload_denied', 'Загрузка отклонена.'),
      ('integrity_check_failed', 'Не удалось подтвердить целостность записи.'),
      (
        'upload_deadline_passed',
        'Не удалось загрузить видео в установленный срок.',
      ),
      ('capture_already_active', 'A recording is already active'),
    ]) {
      testWidgets('409 $code prevents a second start', (tester) async {
        gateway.preparation = () => failure(409, code);
        await open(tester);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(find.textContaining(message), findsOneWidget);
        expect(find.textContaining('Try again'), findsNothing);
        expect(
          tester
              .widget<FilledButton>(
                find.widgetWithText(FilledButton, 'Start task'),
              )
              .onPressed,
          isNull,
        );
        expect(permissionCalls, 0);
        expect(gateway.requests, hasLength(1));
      });
    }

    for (final code in ['task_deadline_passed', 'task_unavailable']) {
      testWidgets('409 $code refreshes My Tasks once', (tester) async {
        var reads = 0;
        tasks = MyTasksController(() async {
          reads++;
          return MyTasksResponse.fromJson({
            'serverTime': data.items.first.deadlineAt.toIso8601String(),
            'items': [],
          });
        }, () => true);
        tasks.value = AsyncSnapshot.withData(ConnectionState.done, data);
        addTearDown(tasks.dispose);
        gateway.preparation = () => failure(409, code);
        await open(tester);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(reads, 1);
        expect(start, findsNothing);
        expect(permissionCalls, 0);
        expect(gateway.requests, hasLength(1));
      });
    }

    testWidgets(
      'a late GET waits for the newest refresh before requesting permissions',
      (tester) async {
        final first = Completer<MyTasksResponse>();
        final latest = Completer<MyTasksResponse>();
        final preparation = Completer<ResponseBody>();
        gateway.preparation = () => preparation.future;
        var reads = 0;
        tasks = MyTasksController(
          () => ++reads == 1 ? first.future : latest.future,
          () => true,
        );
        tasks.value = AsyncSnapshot.withData(ConnectionState.done, data);
        addTearDown(tasks.dispose);
        await open(tester);
        await tester.tap(start);
        await tester.pump();
        final oldRead = tasks.refresh();
        preparation.complete(action('PREVIEW'));
        await tester.pump();
        final newRead = tasks.refresh();
        first.complete(data);
        await tester.pump();
        expect(permissionCalls, 0);
        latest.complete(data);
        await tester.pumpAndSettle();
        await Future.wait([oldRead, newRead]);
        expect(reads, 2);
        expect(permissionCalls, 1);
        expect(gateway.posts, hasLength(1));
        tasks.reset();
        await tester.pump();
      },
    );

    for (final retained in [true, false]) {
      testWidgets('permission waits for refresh, task retained = $retained', (
        tester,
      ) async {
        final reload = Completer<MyTasksResponse>();
        tasks = MyTasksController(() => reload.future, () => true);
        tasks.value = AsyncSnapshot.withData(ConnectionState.done, data);
        addTearDown(tasks.dispose);
        final permission = Completer<bool>();
        messenger.setMockMethodCallHandler(permissions, (call) {
          permissionCalls++;
          return permission.future;
        });
        await open(tester);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(permissionCalls, 1);
        final refreshing = tasks.refresh();
        permission.complete(true);
        await tester.pump(const Duration(milliseconds: 20));
        expect(gateway.posts, isEmpty);
        reload.complete(
          retained
              ? data
              : MyTasksResponse.fromJson({
                  'serverTime': data.serverTime.toIso8601String(),
                  'items': [],
                }),
        );
        await tester.pumpAndSettle();
        await refreshing;
        expect(gateway.posts, hasLength(retained ? 1 : 0));
        expect(permissionCalls, 1);
        expect(preview, retained ? findsOneWidget : findsNothing);
        expect(start, findsNothing);
        tasks.reset();
        await tester.pump();
      });
    }

    for (final (status, actionName) in [
      (200, 'UPLOADED'),
      (200, 'VERIFYING'),
      (200, 'WAIT_FOR_AUTHORIZATION'),
      (200, 'RESUME_UPLOAD'),
      (200, 'PREVIEW'),
      (202, 'PREVIEW'),
    ]) {
      testWidgets('incomplete or unexpected $status $actionName is rejected', (
        tester,
      ) async {
        gateway.preparation = () => response(status, {
          'taskId': taskId,
          'nextAction': actionName,
          if (actionName != 'UPLOADED' && actionName != 'VERIFYING') ...{
            'serverTime': data.serverTime.toIso8601String(),
            'deadlineAt': data.items.first.deadlineAt.toIso8601String(),
          },
          if (status == 202) 'maxDurationSeconds': 600,
          if (actionName == 'RESUME_UPLOAD') 'attemptId': nextId,
        });
        await open(tester);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(find.textContaining('Could not prepare'), findsOneWidget);
        expect(permissionCalls, 0);
        expect(gateway.requests, hasLength(1));
      });
    }

    testWidgets(
      'C02 E01 E02 E05 E08 double tap, rebuild, and no camera attempt',
      (tester) async {
        await open(tester);
        await tasks.refresh();
        await tester.pumpAndSettle();
        expect(gateway.requests, isEmpty);
        final reading = Completer<ResponseBody>();
        gateway.preparation = () => reading.future;
        await tester.tap(start);
        await tester.tap(start);
        await tester.pump();
        expect(find.text('Preparing task…'), findsOneWidget);
        expect(permissionCalls, 0);
        reading.complete(action('PREVIEW'));
        await tester.pumpAndSettle();
        expect(preview, findsOneWidget);
        expect(durations, [600]);
        expect(permissionCalls, 1);
        expect(gateway.requests.map((r) => r.path), [
          '/api/v1/video-proof/tasks/$taskId/preparation',
          issue,
          devices,
        ]);
        expect(gateway.requests.first.method, 'GET');
        expect(
          gateway.requests.first.headers['Authorization'] ==
              'Bearer ${token('boris')}',
          isTrue,
        );
        expect(generated, hasLength(1));
        tasks.reset();
        await tester.pump();
      },
    );

    for (final (name, message) in [
      ('WAIT_FOR_AUTHORIZATION', 'Waiting for authorization.'),
      ('RESUME_UPLOAD', 'Загружаем видео'),
      ('VERIFYING', 'Проверяем доставку видео'),
      ('UPLOADED', 'Фрагменты загружены'),
      ('PREVIEW', 'Camera and microphone access is required.'),
      ('denied', 'This task is no longer available.'),
    ]) {
      testWidgets('E03 E04 E07 $name stops before registration', (
        tester,
      ) async {
        granted = false;
        gateway.preparation = () =>
            name == 'denied' ? failure(409, 'task_unavailable') : action(name);
        await open(tester);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(find.text(message), findsOneWidget);
        if (name == 'RESUME_UPLOAD') {
          expect(find.textContaining('где сделана запись'), findsOneWidget);
          expect(find.textContaining('продолжится в фоне'), findsNothing);
          expect(start, findsNothing);
        }
        expect(permissionCalls, name == 'PREVIEW' ? 1 : 0);
        expect(gateway.requests, hasLength(1));
        expect(generated, isEmpty);
        expect(disk.values.keys, isEmpty);
        tasks.reset();
        await tester.pump();
      });
    }

    const uploadChannel = MethodChannel('fitness/capture_parts');
    Future<void> workerStatus(
      WidgetTester tester,
      String status,
      int bytes, {
      String owner = 'boris',
      String? task,
    }) async {
      final event = uploadChannel.codec.encodeMethodCall(
        MethodCall('uploadProgress', {
          'accountId': owner,
          'taskId': task ?? taskId,
          'attemptId': nextId,
          'status': status,
          'confirmedBytes': bytes,
          'totalBytes': 10000000000,
          'confirmedParts': bytes == 10000000000 ? 3 : 1,
          'totalParts': 3,
        }),
      );
      await messenger.handlePlatformMessage(uploadChannel.name, event, (_) {});
      await tester.pumpAndSettle();
    }

    testWidgets('T016 progress while GET is pending respects the 429 delay', (
      tester,
    ) async {
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      await open(tester);
      final recovery = container.read(captureRecoveryProvider);
      recovery.attach(auth, api, (_, _) {});
      await tester.pump();
      await workerStatus(tester, 'UPLOADING', 1000000000);
      final delayed = Completer<ResponseBody>();
      gateway.preparation = () => delayed.future;
      await tester.pump(const Duration(seconds: 15));
      expect(gateway.requests, hasLength(1));
      await workerStatus(tester, 'UPLOADING', 3000000000);
      delayed.complete(failure(429, 'rate_limited'));
      await tester.pumpAndSettle();
      gateway.preparation = () => action('RESUME_UPLOAD');
      await tester.pump(const Duration(seconds: 59));
      expect(gateway.requests, hasLength(1));
      expect(find.text('30%'), findsOneWidget);
      await tester.pump(const Duration(seconds: 1));
      await tester.pumpAndSettle();
      expect(gateway.requests, hasLength(2));
      tasks.reset();
      await tester.pump();
    });

    testWidgets(
      'T016 a lost part keeps polling until the signed final refusal',
      (tester) async {
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await open(tester);
        final recovery = container.read(captureRecoveryProvider);
        recovery.attach(auth, api, (_, _) {});
        await tester.pump();
        await workerStatus(tester, 'UPLOADING', 6000000000);
        final receipts = <(String, String)>[];
        var scanUnavailable = false;
        const signing = MethodChannel('fitness/capture_signature');
        messenger.setMockMethodCallHandler(
          signing,
          (call) async => 'signed-get',
        );
        addTearDown(() => messenger.setMockMethodCallHandler(signing, null));
        messenger.setMockMethodCallHandler(uploadChannel, (call) async {
          switch (call.method) {
            case 'storedAttempts':
              if (scanUnavailable) throw PlatformException(code: 'unavailable');
              return [
                {
                  'attemptId': nextId,
                  'deviceId': device,
                  'taskId': taskId,
                  'registrationChallengeId': id,
                },
              ];
            case 'saveUploadFailure':
              receipts.add((
                call.arguments['attemptId'],
                call.arguments['uploadFailureCode'],
              ));
              return null;
            case 'hasUploadNetwork':
              return true;
            default:
              throw StateError(call.method);
          }
        });
        gateway.attemptStatus = response(200, {
          'attemptId': nextId,
          'taskId': taskId,
          'state': 'FAILED',
          'startedAt': '2026-12-13T04:59:23Z',
          'sealedAt': '2026-12-13T05:00:00Z',
          'serverTime': '2026-12-13T06:02:01Z',
          'taskDeadlineAt': '2026-12-13T10:00:00Z',
          'finishedAt': '2026-12-13T06:00:01Z',
          'lastAcceptedPartNumber': 1,
          'failureCode': 'UPLOAD_DEADLINE_PASSED',
          'submissionId': id,
          'submissionStatus': 'FAILED',
          'uploadDeadlineAt': '2026-12-13T06:00:00Z',
        });
        final lost = uploadChannel.codec.encodeMethodCall(
          MethodCall('uploadPartLost', {
            'accountId': 'boris',
            'attemptId': nextId,
            'taskId': taskId,
          }),
        );
        await messenger.handlePlatformMessage(uploadChannel.name, lost, (_) {});
        await tester.pumpAndSettle();
        expect(find.textContaining('Фрагмент утрачен'), findsOneWidget);
        gateway.preparation = () => action('RESUME_UPLOAD');
        await tester.pump(const Duration(seconds: 15));
        await tester.pumpAndSettle();
        expect(gateway.requests, hasLength(1));
        expect(find.text('60%'), findsOneWidget);
        expect(find.textContaining('Фрагмент утрачен'), findsOneWidget);
        expect(receipts, isEmpty);
        // Returning to the open card must restart polling even if the
        // foreground scan cannot restore the local attempt this time.
        tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
        recovery.background();
        await tester.pump(const Duration(minutes: 1));
        expect(gateway.requests, hasLength(1));
        scanUnavailable = true;
        recovery.foreground();
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await tester.pumpAndSettle();
        scanUnavailable = false;
        gateway.preparation = () => failure(409, 'upload_deadline_passed');
        await tester.pump(const Duration(seconds: 15));
        await tester.pumpAndSettle();
        expect(
          find.textContaining('Не удалось загрузить видео'),
          findsOneWidget,
        );
        expect(receipts, [(nextId, 'UPLOAD_DEADLINE_PASSED')]);
        expect(
          gateway.requests.last.path,
          '/api/v1/video-proof/capture-attempts/$nextId',
        );
        expect(
          gateway.requests.last.headers['X-Device-Signature'],
          'signed-get',
        );
        await tester.pump(const Duration(minutes: 1));
        expect(gateway.requests, hasLength(3));
        expect(permissionCalls, 0);
      },
    );

    testWidgets(
      'T016 progress follows confirmed bytes, survives a pause and reopens only for its owner',
      (tester) async {
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await open(tester);
        var online = false;
        messenger.setMockMethodCallHandler(uploadChannel, (call) async {
          if (call.method == 'storedAttempts') return [];
          expect(call.method, 'hasUploadNetwork');
          expect(call.arguments, isNull);
          return online;
        });
        final recovery = container.read(captureRecoveryProvider);
        recovery.attach(auth, api, (_, _) {});
        await tester.pump();
        await workerStatus(tester, 'UPLOADED', 10000000000, owner: 'other');
        await workerStatus(tester, 'UPLOADED', 10000000000, task: nextId);
        await workerStatus(tester, 'UPLOADED', 7500000000);
        expect(start, findsOneWidget);
        await workerStatus(tester, 'UPLOADING', 7500000000);
        expect(find.text('Ожидаем подключения к интернету'), findsOneWidget);
        expect(find.text('75%'), findsOneWidget);
        expect(find.text('1 из 3'), findsOneWidget);
        expect(start, findsNothing);
        online = true;
        await tester.pump(const Duration(seconds: 3));
        await tester.pumpAndSettle();
        expect(find.text('Загружаем видео'), findsOneWidget);
        await workerStatus(tester, 'UPLOADING', 7500000000);
        await workerStatus(tester, 'UPLOADING', 5000000000);
        expect(find.text('75%'), findsOneWidget);
        tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
        await tester.pump(const Duration(minutes: 1));
        expect(gateway.requests, isEmpty);
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        await workerStatus(tester, 'VERIFYING', 10000000000);
        expect(find.text('Проверяем доставку видео'), findsOneWidget);
        expect(find.text('Фрагменты загружены'), findsNothing);
        final delayed = Completer<ResponseBody>();
        gateway.preparation = () => delayed.future;
        await tester.pump(const Duration(seconds: 15));
        expect(gateway.requests, hasLength(1));
        await workerStatus(tester, 'UPLOADED', 10000000000);
        delayed.complete(action('VERIFYING'));
        await workerStatus(tester, 'UPLOADING', 5000000000);
        expect(find.text('Фрагменты загружены'), findsOneWidget);
        expect(find.text('3 из 3'), findsOneWidget);
        await tester.tap(find.text('К моим заданиям'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Open'));
        await tester.pumpAndSettle();
        expect(start, findsNothing);
        expect(find.text('Фрагменты загружены'), findsOneWidget);
        await tester.pump(const Duration(minutes: 1));
        expect(gateway.requests, hasLength(1));
        expect(permissionCalls, 0);
        await tester.pageBack();
        await tester.pumpAndSettle();
        recovery.detach();
        final signIn = switchTo('vera');
        await tester.pumpAndSettle();
        await signIn;
        recovery.attach(auth, api, (_, _) {});
        await tester.tap(find.text('Open'));
        await tester.pumpAndSettle();
        await workerStatus(tester, 'UPLOADED', 10000000000);
        expect(find.text('Фрагменты загружены'), findsNothing);
        expect(start, findsOneWidget);
      },
    );

    testWidgets(
      'T016 fresh session reads UPLOADED only on Start without opening the camera',
      (tester) async {
        gateway.preparation = () => action('UPLOADED');
        await open(tester);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(find.text('Фрагменты загружены'), findsOneWidget);
        await tester.pageBack();
        await tester.pumpAndSettle();
        await tester.pumpWidget(const SizedBox());
        // open recreates the provider container, including CaptureRecovery.
        await open(tester);
        expect(start, findsOneWidget);
        expect(gateway.requests, hasLength(1));
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(find.text('Фрагменты загружены'), findsOneWidget);
        expect(start, findsNothing);
        expect(gateway.requests.map((r) => r.method), ['GET', 'GET']);
        expect(
          gateway.requests.map((r) => r.path),
          everyElement('/api/v1/video-proof/tasks/$taskId/preparation'),
        );
        expect(permissionCalls, 0);
        expect(preview, findsNothing);
      },
    );

    testWidgets(
      'T016 verification discovers a server-side completion without a client command',
      (tester) async {
        tester.binding.handleAppLifecycleStateChanged(
          AppLifecycleState.resumed,
        );
        gateway.preparation = () => action('VERIFYING');
        await open(tester);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(find.text('Проверяем доставку видео'), findsOneWidget);
        gateway.preparation = () => failure(429, 'rate_limit_exceeded');
        await tester.pump(const Duration(seconds: 15));
        await tester.pumpAndSettle();
        expect(gateway.requests, hasLength(2));
        await tester.pump(const Duration(seconds: 59));
        expect(gateway.requests, hasLength(2));
        gateway.preparation = () => failure(503, 'service_unavailable');
        await tester.pump(const Duration(seconds: 1));
        await tester.pumpAndSettle();
        expect(gateway.requests, hasLength(3));
        expect(find.text('Проверяем доставку видео'), findsOneWidget);
        gateway.preparation = () => action('UPLOADED');
        await tester.pump(const Duration(seconds: 15));
        await tester.pumpAndSettle();
        expect(find.text('Фрагменты загружены'), findsOneWidget);
        expect(start, findsNothing);
        await tester.pump(const Duration(minutes: 1));
        expect(gateway.requests.map((r) => r.method), [
          'GET',
          'GET',
          'GET',
          'GET',
        ]);
        expect(permissionCalls, 0);
      },
    );

    testWidgets('a different task in PREVIEW cannot start registration', (
      tester,
    ) async {
      await open(tester);
      taskId = nextId;
      await tester.tap(start);
      await tester.pumpAndSettle();
      expect(
        find.text('Could not prepare this task. Try again.'),
        findsOneWidget,
      );
      expect(permissionCalls, 0);
      expect(gateway.requests, hasLength(1));
    });

    for (final duringPermission in [false, true]) {
      testWidgets(
        'task disappears while waiting for ${duringPermission ? "Android" : "GET"}',
        (tester) async {
          final reading = Completer<ResponseBody>();
          final permission = Completer<bool>();
          gateway.preparation = () => reading.future;
          messenger.setMockMethodCallHandler(permissions, (call) {
            permissionCalls++;
            return permission.future;
          });
          await open(tester);
          await tester.tap(start);
          if (duringPermission) reading.complete(action('PREVIEW'));
          await tester.pumpAndSettle();
          tasks.value = AsyncSnapshot.withData(
            ConnectionState.done,
            MyTasksResponse.fromJson({
              'serverTime': '2026-12-13T00:00:00Z',
              'items': [],
            }),
          );
          await tester.pumpAndSettle();
          expect(find.text('This task has expired.'), findsOneWidget);
          if (!duringPermission) reading.complete(action('PREVIEW'));
          permission.complete(true);
          await tester.pumpAndSettle();
          expect(permissionCalls, duringPermission ? 1 : 0);
          expect(gateway.requests, hasLength(1));
          expect(generated, isEmpty);
        },
      );
    }

    testWidgets('T017 same task, previous player replies after new preview', (
      tester,
    ) async {
      final previous = Completer<ResponseBody>();
      gateway.preparation = () => previous.future;
      final result = action('UPLOADED');
      await open(tester);
      await tester.tap(start);
      await tester.pumpAndSettle();
      expect(find.text('Preparing task…'), findsOneWidget);
      expect(
        gateway.requests.single.path,
        '/api/v1/video-proof/tasks/$taskId/preparation',
      );

      final switching = switchTo('vera');
      await tester.pumpAndSettle();
      await switching;
      await tester.pageBack();
      await tester.pumpAndSettle();
      data = MyTasksResponse.fromJson(fixture('vera'));
      expect(data.items.first.tasks.first.taskId, taskId);
      tasks.value = AsyncSnapshot.withData(ConnectionState.done, data);
      gateway.preparation = () => action('PREVIEW');
      await tester.tap(find.text('Open'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(start);
      await tester.tap(start);
      await tester.pumpAndSettle();
      expect(preview, findsOneWidget);
      expectPrivate(
        gateway.requests
            .where((r) => r.path.endsWith('/preparation'))
            .map((r) => r.headers['Authorization']),
        ['Bearer ${token('boris')}', 'Bearer ${token('vera')}'],
      );
      previous.complete(result);
      await tester.pumpAndSettle();
      expect(durations, [600]);
      expect(generated, [('vera', id)]);
      expect(gateway.posts, hasLength(1));
      expect(permissionCalls, 1);
      expect(preview, findsOneWidget);
      await tester.pageBack();
      await tester.pumpAndSettle();
      expect(start, findsOneWidget);
      expect(find.text('Фрагменты загружены'), findsNothing);
      expect(find.textContaining('Could not prepare'), findsNothing);
    });

    testWidgets('session changes while Android permission is pending', (
      tester,
    ) async {
      final result = Completer<bool>();
      messenger.setMockMethodCallHandler(permissions, (call) {
        permissionCalls++;
        return result.future;
      });
      await open(tester);
      await tester.tap(start);
      await tester.pumpAndSettle();
      expect(permissionCalls, 1);
      final switching = switchTo('anna');
      await tester.pumpAndSettle();
      await switching;
      result.complete(true);
      await tester.pumpAndSettle();
      expect(gateway.issuanceKeys, isEmpty);
      expect(preview, findsNothing);
      expect(find.textContaining('Could not prepare'), findsNothing);
    });

    testWidgets(
      'E06 leaving during GET prevents permissions and registration',
      (tester) async {
        final reading = Completer<ResponseBody>();
        gateway.preparation = () => reading.future;
        await open(tester);
        await tester.tap(start);
        await tester.pump();
        await tester.pageBack();
        await tester.pumpAndSettle();
        reading.complete(action('PREVIEW'));
        await tester.pumpAndSettle();
        expect(permissionCalls, 0);
        expect(gateway.requests, hasLength(1));
      },
    );

    testWidgets(
      'B03 closing and reopening the screen shares an in-flight POST',
      (tester) async {
        final delayed = Completer<ResponseBody>();
        gateway.register = (_) => delayed.future;
        await open(tester);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(gateway.posts, hasLength(1));
        await tester.pageBack();
        await tester.pumpAndSettle();
        await tester.tap(find.text('Open'));
        await tester.pumpAndSettle();
        await tester.ensureVisible(start);
        await tester.tap(start);
        await tester.pumpAndSettle();
        expect(permissionCalls, 2);
        delayed.complete(response(201, active));
        await tester.pumpAndSettle();
        expect(preview, findsOneWidget);
        expect(durations, [600]);
        expect(gateway.posts, hasLength(1));
        expect(generated, hasLength(1));
      },
    );
  });
}
