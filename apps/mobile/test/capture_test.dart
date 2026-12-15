import 'dart:async';

import 'package:dio/dio.dart' show CancelToken;
import 'package:fitness_app/core/network/identity_api_client.dart';
import 'package:fitness_app/core/network/identity_api_error.dart';
import 'package:fitness_app/features/auth/auth_repository.dart';
import 'package:fitness_app/features/video_proof/capture_controller.dart';
import 'package:fitness_app/features/video_proof/capture_recovery.dart';
import 'package:fitness_app/features/video_proof/capture_requests.dart';
import 'package:fitness_app/features/video_proof/registration_store.dart';
import 'package:fitness_app/features/video_proof/task_preparation.dart';
import 'package:fitness_app/features/video_proof/task_preview_screen.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

const _task = 'c58e1a60-9c4c-4c94-922e-b56fed705380';
const _attempt = '4da14c91-1794-43c6-aecf-da9eecdd2c66';
const _device = '56dc835a-6c77-484b-9169-efb22be9db91';
const _prompt = 'a58d180e-8e50-4a8a-846d-f12dba47bd95';
const _key = '965834cd-2af4-402b-950d-345355716b00';
const _path = '/api/v1/video-proof/capture-attempts';
const _now = '2026-12-13T16:04:00Z';
const _deadline = '2026-12-13T16:05:00Z';
const _opened = '2026-12-13T16:04:28Z';
const _settings = {
  'maxDurationSeconds': 600,
  'finishGracePeriodSeconds': 30,
  'fragmentDurationSeconds': 10,
  'maxCommitmentAgeSeconds': 10,
  'maxInitSizeBytes': 1000000,
  'maxMediaPartSizeBytes': 10000000,
  'cameraStartTimeoutSeconds': 30,
  'initialPromptTimeoutSeconds': 10,
  'countdownSeconds': 3,
  'networkTimeoutSeconds': 30,
  'warningBeforeEndSeconds': 60,
  'videoWidth': 1280,
  'videoHeight': 720,
  'videoBitrate': 2000000,
  'audioBitrate': 96000,
  'frameRate': 30,
};

typedef _Response = ({int? status, Map<String, dynamic> body});
const _initial = (
  status: 200,
  body: <String, dynamic>{
    'attemptId': _attempt,
    'state': 'CAPTURING',
    'startedAt': _opened,
    'serverTime': _opened,
    'prompt': {
      'promptId': _prompt,
      'phase': 'INITIAL',
      'action': 'BLINK_TWICE',
      'issuedAt': _opened,
    },
  },
);
const _complete = (
  status: 200,
  body: <String, dynamic>{
    'attemptId': _attempt,
    'promptId': _prompt,
    'phase': 'INITIAL',
    'completedAt': _opened,
    'serverTime': _opened,
  },
);

class _Auth extends Fake implements AuthRepository {
  @override
  int sessionGeneration = 1;
  @override
  void checkSession(int generation) {
    if (sessionGeneration != generation) throw const SessionChangedException();
  }

  @override
  Future<String> profileAccountId() async => 'test-owner';
  @override
  Future<T> authenticatedRequest<T>(Future<T> Function(String) request) =>
      request('fixture');
}

class _Api extends Fake implements IdentityApiClient {
  final calls = <String>[];
  final keys = <String>[];
  final reasons = <String>[];
  final settings = {..._settings};
  Future<_Response> Function()? create;
  Future<_Response> Function()? lookup;
  Future<_Response> Function()? start;
  Future<_Response> Function()? complete;
  Future<_Response> Function(Map)? commitment;
  CancelToken? currentPost;
  CancelToken? currentFinal;
  Future<_Response> Function()? finalPrompt;
  bool offline = false;
  String? abortError;
  String state = 'CAPTURING';

  _Response created({
    int status = 201,
    String state = 'AUTHORIZED',
    String now = _now,
  }) => (
    status: status,
    body: <String, dynamic>{
      'attemptId': _attempt,
      'state': state,
      'taskDeadlineAt': _deadline,
      'serverTime': now,
      'cameraStartDeadlineAt': '2026-12-13T16:04:30Z',
      'captureSettings': settings,
    },
  );

  @override
  Future<_Response> postWithStatus(
    String path, {
    Object? data,
    Map<String, String>? headers,
    CancelToken? cancelToken,
  }) async {
    expectSync(headers!['Authorization'], 'Bearer fixture');
    if (path == _path) {
      final replayOnly = data is Map && data['replayOnly'] == true;
      calls.add(replayOnly ? 'lookup' : 'create');
      expectSync(data, {
        'taskId': _task,
        'deviceId': _device,
        if (replayOnly) 'replayOnly': true,
      });
      keys.add(headers['Idempotency-Key']!);
      if (replayOnly) {
        return lookup == null ? created(status: 200) : await lookup!();
      }
      return create == null ? created() : await create!();
    }
    expectSync(headers.containsKey('Idempotency-Key'), isFalse);
    if (path == '$_path/$_attempt/start') {
      calls.add('start');
      expectSync(data, {'signature': 'signed-start'});
      return start == null ? _initial : await start!();
    }
    if (path == '$_path/$_attempt/prompts/$_prompt/complete') {
      calls.add('complete');
      expectSync(data, {'signature': 'signed-complete'});
      return complete == null ? _complete : await complete!();
    }
    if (path == '$_path/$_attempt/commitments') {
      calls.add('part${(data as Map)['partNumber']}');
      currentPost = cancelToken;
      return commitment!(data);
    }
    if (path == '$_path/$_attempt/final-prompt') {
      calls.add('final');
      currentFinal = cancelToken;
      expectSync(data, {'signature': 'signed-final-prompt-1'});
      return finalPrompt!();
    }
    expectSync(path, '$_path/$_attempt/abort');
    calls.add('abort');
    final reason = (data as Map)['reason'] as String;
    reasons.add(reason);
    expectSync(data, {'signature': 'signed-abort', 'reason': reason});
    if (abortError case final code?) {
      abortError = null;
      throw IdentityApiException(statusCode: 409, code: code, message: '');
    }
    return (
      status: 200,
      body: {
        'attemptId': _attempt,
        'state': 'FAILED',
        'failureCode': reason,
        'finishedAt': _opened,
        'serverTime': _opened,
        'sealedAt': null,
      },
    );
  }

  @override
  Future<_Response> getWithStatus(
    String path, {
    required Map<String, String> headers,
  }) async {
    calls.add('get');
    expectSync(path, '$_path/$_attempt');
    expectSync(headers['X-Device-Id'], _device);
    expectSync(headers['X-Device-Signature'], 'signed-get');
    if (offline) throw const IdentityNetworkException();
    return (
      status: 200,
      body: {
        'taskId': _task,
        'attemptId': _attempt,
        'state': state,
        'serverTime': _opened,
        'taskDeadlineAt': _deadline,
        'startedAt': _opened,
        'finishedAt': null,
        'sealedAt': null,
        'lastAcceptedPartNumber': null,
      },
    );
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  const signatures = MethodChannel('fitness/capture_signature');
  const camera = MethodChannel('fitness/task_preview/100');
  late _Api api;
  late _Auth auth;
  late CaptureRecovery recovery;
  late CaptureController controller;
  late List<String> native;
  Completer<void>? frames;
  Completer<void>? signing;
  String? preflightError;
  late int expectedStartMs, expectedTaskMs;
  late bool missingKey;
  late int signedReads;
  const parts = MethodChannel('fitness/capture_parts');
  late int next, latest;
  late List<int> acked;
  late List<String> interrupted;
  late int deleted;
  setUp(() {
    auth = _Auth();
    api = _Api();
    recovery = CaptureRecovery();
    native = [];
    frames = null;
    signing = null;
    preflightError = null;
    expectedStartMs = 30000;
    expectedTaskMs = 60000;
    missingKey = false;
    signedReads = 0;
    next = -1;
    latest = -2;
    acked = [];
    deleted = 0;
    interrupted = [];
    messenger.setMockMethodCallHandler(parts, (call) async {
      expectSync(call.arguments['accountId'], 'test-owner');
      if (call.method == 'storedAttempts') {
        return [
          for (final id in interrupted)
            {
              'attemptId': id,
              'taskId': _task,
              'deviceId': _device,
              'registrationChallengeId': _key,
            },
        ];
      }
      expectSync(call.arguments['registrationChallengeId'], _key);
      expectSync(call.arguments['deviceId'], _device);
      expectSync(call.arguments['taskId'], _task);
      if (call.method == 'interruptedAttempts') return interrupted;
      expectSync(call.arguments['attemptId'], _attempt);
      switch (call.method) {
        case 'nextPart':
          return next > latest
              ? null
              : {'partNumber': next, 'signature': 'recorded-$next'};
        case 'latestPartNumber':
          return latest;
        case 'rewindParts':
          next = call.arguments['partNumber'] as int;
        case 'ackPart':
          expectSync(call.arguments['partNumber'], next);
          acked.add(next++);
        case 'deleteParts':
          deleted++;
        default:
          throw StateError(call.method);
      }
      return null;
    });
    addTearDown(() => messenger.setMockMethodCallHandler(parts, null));
    var finalSignatures = 0;
    messenger.setMockMethodCallHandler(signatures, (call) async {
      if (call.method == 'final-prompt') {
        return 'signed-final-prompt-${++finalSignatures}';
      }
      expectSync(call.arguments['accountId'], 'test-owner');
      expectSync(call.arguments['registrationChallengeId'], _key);
      expectSync(call.arguments['deviceId'], _device);
      expectSync(call.arguments['attemptId'], _attempt);
      if (call.method == 'complete') {
        expectSync(call.arguments['promptId'], _prompt);
      }
      if (call.method == 'start') await signing?.future;
      if (call.method == 'get') {
        signedReads++;
        if (missingKey) throw PlatformException(code: 'key_unavailable');
      }
      return 'signed-${call.method}';
    });
    messenger.setMockMethodCallHandler(camera, (call) async {
      native.add(call.method);
      if (call.method == 'beginCapture') {
        expectSync(call.arguments['accountId'], 'test-owner');
        expectSync(call.arguments['registrationChallengeId'], _key);
        expectSync(call.arguments['deviceId'], _device);
        expectSync(call.arguments['taskId'], _task);
        expectSync(call.arguments['attemptId'], _attempt);
        expectSync(call.arguments['captureSettings'], api.settings);
        expectSync(call.arguments['startBudgetMs'], expectedStartMs);
        expectSync(call.arguments['taskBudgetMs'], expectedTaskMs);
        if (preflightError != null) {
          throw PlatformException(code: preflightError!);
        }
        await frames?.future;
      }
      return null;
    });
    addTearDown(() {
      messenger.setMockMethodCallHandler(signatures, null);
      messenger.setMockMethodCallHandler(camera, null);
    });
  });

  CaptureController build(WidgetTester tester, {int minutes = 1}) {
    final origin = tester.binding.clock.now();
    return CaptureController(
      TaskPreview(
        400,
        Duration(minutes: minutes),
        elapsed: () => tester.binding.clock.now().difference(origin),
      ),
      CaptureRequests(
        auth,
        api,
        _task,
        RegisteredDevice.fromResponse(_key, {
          'deviceId': _device,
          'registeredAt': _now,
          'status': 'ACTIVE',
        }),
      ),
      recovery,
    );
  }

  Future<void> start(WidgetTester tester) async {
    controller = build(tester)..ready(camera);
    controller.start();
    await tester.pump();
  }

  _Response accepted(Map part, {int ageMs = 0}) => (
    status: 200,
    body: {
      'attemptId': _attempt,
      'partNumber': part['partNumber'],
      'serverTime': _opened,
      'receivedAt': DateTime.parse(_opened)
          .subtract(Duration(milliseconds: ageMs))
          .toIso8601String(),
    },
  );

  const issued = (
    status: 200,
    body: <String, dynamic>{
      'attemptId': _attempt,
      'state': 'CAPTURING',
      'serverTime': _opened,
      'prompt': {
        'promptId': 'c92705ee-9c89-490b-8ddb-30ad4b3b2587',
        'phase': 'FINAL',
        'action': 'TURN_HEAD_RIGHT',
        'issuedAt': _opened,
      },
    },
  );

  Future<void> exercise(WidgetTester tester) async {
    latest = -1;
    api.commitment = (part) async => accepted(part);
    api.finalPrompt = () async => issued;
    await start(tester);
    await controller.confirm();
    await tester.pump(const Duration(seconds: 3));
    expect(controller.stage, CaptureStage.exercise);
    expect(acked, [-1]);
  }

  Future<void> closePart(WidgetTester tester) async {
    latest++;
    controller.partReady();
    await tester.pump();
  }

  testWidgets('T011 system outage between POSTs invalidates the last ACK', (
    tester,
  ) async {
    await exercise(tester);
    await closePart(tester);
    controller.connectionLost();
    await controller.connectionRestored();
    controller.finishExercise();
    await tester.pump();
    expect(api.calls, isNot(contains('final')));
    await closePart(tester);
    expect(controller.stage, CaptureStage.finalAction);
    controller.dispose();
    await tester.pump();
  });

  testWidgets(
    'T011 late ACK cannot clear the system outage before onAvailable',
    (tester) async {
      await exercise(tester);
      final delayed = Completer<_Response>();
      api.commitment = (_) => delayed.future;
      await closePart(tester);
      controller.connectionLost();
      delayed.complete(accepted({'partNumber': 0}));
      await tester.pump();
      controller.finishExercise();
      api.commitment = (part) async => accepted(part);
      await closePart(tester);
      await controller.connectionRestored();
      expect(api.calls, isNot(contains('final')));
      await closePart(tester);
      expect(controller.stage, CaptureStage.finalAction);
      controller.dispose();
      await tester.pump();
    },
  );

  testWidgets('T011 successful INITIAL retry sets the cutoff before media 0', (
    tester,
  ) async {
    latest = -1;
    api.commitment = (part) async => accepted(part);
    api.finalPrompt = () async => issued;
    await start(tester);
    await tester.pump(const Duration(seconds: 2));
    api.complete = () async => throw const IdentityNetworkException();
    final confirmation = controller.confirm();
    await tester.pump();
    api.complete = () async => _complete;
    await tester.pump(const Duration(milliseconds: 500));
    await confirmation;
    await tester.pump(const Duration(seconds: 3));
    controller.finishExercise();
    await tester.pump(const Duration(milliseconds: 4500));
    expect(api.calls, isNot(contains('final')));
    await closePart(tester);
    expect(acked, [-1, 0]);
    expect(controller.stage, CaptureStage.finalAction);
    expect(api.calls.skip(3), ['complete', 'complete', 'part0', 'final']);
    controller.dispose();
    await tester.pump();
  });

  testWidgets('T011 a delayed INITIAL cannot clear a newer Android outage', (
    tester,
  ) async {
    latest = -1;
    api.commitment = (part) async => accepted(part);
    api.finalPrompt = () async => issued;
    await start(tester);
    final delayed = Completer<_Response>();
    api.complete = () => delayed.future;
    final confirmation = controller.confirm();
    await tester.pump();
    controller.connectionLost();
    delayed.complete(_complete);
    await tester.pump();
    await confirmation;
    await tester.pump(const Duration(seconds: 3));
    controller.finishExercise();
    await closePart(tester);
    await controller.connectionRestored();
    expect(acked, [-1, 0]);
    expect(api.calls, isNot(contains('final')));
    await closePart(tester);
    expect(controller.stage, CaptureStage.finalAction);
    controller.dispose();
    await tester.pump();
  });

  testWidgets('T011 outage during start gates FINAL on a later fragment', (
    tester,
  ) async {
    api.settings['fragmentDurationSeconds'] = 7;
    api.start = () async => throw const IdentityNetworkException();
    api.commitment = (part) async => accepted(part);
    api.finalPrompt = () async => issued;

    await start(tester);
    await closePart(tester);
    await tester.pump(const Duration(seconds: 7));
    await closePart(tester);
    expect(acked, isEmpty);
    api.start = () async => _initial;
    await tester.pump(const Duration(milliseconds: 500));
    expect(acked, [-1, 0]);
    await controller.confirm();
    await tester.pump(const Duration(seconds: 3));
    controller.finishExercise();
    await tester.pump();
    expect(controller.stage, CaptureStage.waitingFinal);
    expect(api.calls, isNot(contains('final')));
    await tester.pump(const Duration(milliseconds: 3500));
    await closePart(tester);
    expect(acked, [-1, 0, 1]);
    expect(controller.stage, CaptureStage.finalAction);
    expect(api.calls.last, 'final');
    controller.dispose();
    await tester.pump();
  });

  testWidgets('T011 late part and response after stop do not restart sending', (
    tester,
  ) async {
    await exercise(tester);
    final delayed = Completer<_Response>();
    api.commitment = (_) => delayed.future;
    await closePart(tester);
    controller.stop('USER_CANCELLED');
    await tester.pump();
    await closePart(tester);
    delayed.complete(accepted({'partNumber': 0}));
    await tester.pump(const Duration(seconds: 5));
    expect(acked, [-1]);
    expect(api.calls.skip(4), ['part0', 'abort']);
    expect(deleted, 1);
    controller.dispose();
  });

  testWidgets(
    'T011 one in flight, ordered backlog, second outage, automatic FINAL, lost FINAL reply',
    (tester) async {
      await exercise(tester);
      controller.finishExercise();
      controller.finishExercise();
      await tester.pump();
      expect(api.calls, ['create', 'start', 'part-1', 'complete']);

      final blocked = Completer<_Response>();
      api.commitment = (part) => blocked.future;
      await closePart(tester);
      await closePart(tester);
      expect(api.calls.last, 'part0');
      expect(api.calls.where((name) => name == 'part0'), hasLength(1));
      expect(acked, [-1]);
      blocked.completeError(const IdentityNetworkException());
      await tester.pump();
      api.commitment = (part) async => accepted(part);
      await tester.pump(const Duration(seconds: 1));
      expect(acked, [-1, 0, 1]);
      expect(controller.stage, CaptureStage.waitingFinal);
      expect(api.calls, isNot(contains('final')));

      api.commitment = (part) async => throw const IdentityNetworkException();
      await closePart(tester);
      api.commitment = (part) async => accepted(part);
      await tester.pump(const Duration(seconds: 1));
      expect(acked, [-1, 0, 1, 2]);
      expect(api.calls, isNot(contains('final')));

      api.finalPrompt = () async => throw const IdentityNetworkException();
      await closePart(tester);
      expect(api.calls.last, 'final');
      expect(controller.stage, CaptureStage.waitingFinal);
      api.finalPrompt = () async => issued;
      await tester.pump(const Duration(seconds: 1));
      expect(api.calls.skip(4), [
        'part0',
        'part0',
        'part1',
        'part2',
        'part2',
        'part3',
        'final',
        'final',
      ]);
      expect(controller.prompt?.id, (issued.body['prompt'] as Map)['promptId']);
      expect(controller.stage, CaptureStage.finalAction);
      expect(deleted, 0);
      controller.dispose();
      await tester.pump();
    },
  );

  for (final age in [10000, 10001]) {
    testWidgets(
      'T011 media age $age ms uses receivedAt and includes the boundary',
      (tester) async {
        await exercise(tester);
        await tester.pump(const Duration(seconds: 12));
        api.commitment = (part) async => accepted(part, ageMs: age);
        await closePart(tester);
        controller.finishExercise();
        await tester.pump();
        if (age > 10000) {
          expect(api.calls, isNot(contains('final')));
          api.commitment = (part) async => accepted(part);
          await closePart(tester);
        }
        expect(controller.stage, CaptureStage.finalAction);
        expect(api.calls.where((name) => name == 'final'), hasLength(1));
        controller.dispose();
        await tester.pump();
      },
    );
  }

  testWidgets(
    'T011 stalled FINAL is cancelled and retried before the task deadline',
    (tester) async {
      await exercise(tester);
      await tester.pump(const Duration(seconds: 7));
      await closePart(tester);
      for (var i = 0; i < 3; i++) {
        await tester.pump(const Duration(seconds: 10));
        await closePart(tester);
      }
      // At 40 s the server issues FINAL but the socket never receives a response.
      final pending = Completer<_Response>();
      api.finalPrompt = () {
        api.currentFinal?.whenCancel.then(
          (_) => pending.completeError(const IdentityNetworkException()),
        );
        return pending.future;
      };
      controller.finishExercise();
      await tester.pump();
      final first = api.currentFinal;
      api.finalPrompt = () async => issued;
      await tester.pump(const Duration(milliseconds: 2999));
      expect(api.calls.where((name) => name == 'final'), hasLength(1));
      expect(first?.isCancelled, isFalse);
      await tester.pump(const Duration(milliseconds: 1));
      expect(first!.isCancelled, isTrue);
      await tester.pump(const Duration(seconds: 1));
      expect(api.calls.skipWhile((name) => name != 'final'), [
        'final',
        'final',
      ]);
      expect(api.currentFinal!.isCancelled, isFalse);
      expect(controller.stage, CaptureStage.finalAction);
      expect(api.reasons, isEmpty);
      controller.dispose();
      await tester.pump();
    },
  );

  testWidgets('T011 stopping cancels FINAL independently of the part POST', (
    tester,
  ) async {
    await exercise(tester);
    await closePart(tester);
    final delayed = Completer<_Response>();
    api.finalPrompt = () => delayed.future;
    controller.finishExercise();
    await tester.pump();
    final part = Completer<_Response>();
    api.commitment = (_) => part.future;
    await closePart(tester);
    expect(api.currentPost!.isCancelled, isFalse);
    controller.stop('USER_CANCELLED');
    expect(api.currentFinal!.isCancelled, isTrue);
    expect(api.currentPost!.isCancelled, isTrue);
    delayed.complete(issued);
    part.complete(accepted({'partNumber': 1}));
    await tester.pump(const Duration(seconds: 5));
    expect(api.calls.where((name) => name == 'final'), hasLength(1));
    expect(controller.stopped, isTrue);
    expect(acked, [-1, 0]);
    controller.dispose();
  });

  testWidgets(
    'T011 reconnect retries a lost FINAL once without a new part or GET',
    (tester) async {
      await exercise(tester);
      await closePart(tester);
      api.finalPrompt = () async {
        await api.currentFinal!.whenCancel;
        throw const IdentityNetworkException();
      };
      controller.finishExercise();
      await tester.pump();
      final first = api.currentFinal!;
      controller.connectionLost();
      await tester.pump();
      expect(first.isCancelled, isTrue);
      api.finalPrompt = () async => issued;
      await tester.pump(const Duration(seconds: 5));
      expect(api.calls.where((name) => name == 'final'), hasLength(1));
      await controller.connectionRestored();
      await tester.pump();
      expect(controller.stage, CaptureStage.finalAction);
      await tester.pump(const Duration(seconds: 4));
      expect(api.calls.skipWhile((name) => name != 'final'), [
        'final',
        'final',
      ]);
      controller.dispose();
      await tester.pump();
    },
  );

  testWidgets('T011 cancels a stalled POST before replaying the same part', (
    tester,
  ) async {
    await exercise(tester);
    final requests = <Map>[];
    api.commitment = (part) async {
      requests.add(part);
      if (requests.length == 1) {
        await api.currentPost!.whenCancel;
        throw const IdentityNetworkException();
      }
      return accepted(part);
    };
    await closePart(tester);
    final first = api.currentPost!;
    await tester.pump(const Duration(milliseconds: 2999));
    expect(first.isCancelled, isFalse);
    await tester.pump(const Duration(milliseconds: 1));
    expect(first.isCancelled, isTrue);
    await tester.pump(const Duration(milliseconds: 999));
    expect(requests, hasLength(1));
    await tester.pump(const Duration(milliseconds: 1));
    expect(requests, [requests.first, requests.first]);
    expect(api.currentPost!.isCancelled, isFalse);
    expect(acked, [-1, 0]);
    expect(controller.stage, CaptureStage.exercise);
    controller.dispose();
    await tester.pump();
  });

  testWidgets(
    'T011 network deadline cancels a pending POST before its own timeout',
    (tester) async {
      await exercise(tester);
      await tester.pump(const Duration(seconds: 26));
      api.commitment = (part) async {
        await api.currentPost!.whenCancel;
        throw const IdentityNetworkException();
      };
      await closePart(tester);
      expect(api.currentPost!.isCancelled, isFalse);
      await tester.pump(const Duration(seconds: 1));
      expect(api.currentPost!.isCancelled, isTrue);
      await tester.pump(const Duration(seconds: 5));
      expect(api.calls.where((name) => name == 'part0'), hasLength(1));
      expect(api.reasons, ['NETWORK_TIMEOUT']);
      controller.dispose();
    },
  );

  testWidgets('T011 retries 1/2/4/5/5 from disk never move timeout', (
    tester,
  ) async {
    await exercise(tester);
    final origin = tester.binding.clock.now();
    final times = <int>[];
    api.commitment = (part) async {
      expectSync(part, {'partNumber': 0, 'signature': 'recorded-0'});
      times.add(tester.binding.clock.now().difference(origin).inSeconds);
      throw const IdentityApiException(
        statusCode: 503,
        code: 'service_unavailable',
        message: '',
      );
    };
    await closePart(tester);
    await closePart(tester);
    await tester.pump(const Duration(seconds: 27));
    expect(times, [0, 1, 3, 7, 12, 17, 22]);
    expect(api.reasons, ['NETWORK_TIMEOUT']);
    expect(native.last, 'stopCapture');
    expect(acked, [-1]);
    controller.dispose();
  });

  testWidgets('T011 successful replay cannot renew the network timeout', (
    tester,
  ) async {
    await exercise(tester);
    await tester.pump(const Duration(seconds: 19));
    api.commitment = (part) async => accepted(part, ageMs: 12000);
    await closePart(tester);
    await tester.pump(const Duration(seconds: 17));
    expect(controller.recording, isTrue);
    await tester.pump(const Duration(seconds: 1));
    expect(api.reasons, ['NETWORK_TIMEOUT']);
    controller.dispose();
  });

  testWidgets('T011 recover missing part then conflict stops and aborts', (
    tester,
  ) async {
    await exercise(tester);
    next = 1;
    latest = 1;
    api.commitment = (part) async {
      if (acked.length == 1 && part['partNumber'] == 1) {
        throw const IdentityApiException(
          statusCode: 409,
          code: 'unexpected_part_number',
          expectedPartNumber: 0,
          message: '',
        );
      }
      if (part['partNumber'] == 1) {
        throw const IdentityApiException(
          statusCode: 409,
          code: 'commitment_conflict',
          message: '',
        );
      }
      return accepted(part);
    };
    controller.partReady();
    await tester.pump();
    expect(api.calls.skip(4), ['part1', 'part0', 'part1', 'abort']);
    expect(acked, [-1, 0]);
    expect(api.reasons, ['COMMITMENT_CONFLICT']);
    expect(native.last, 'stopCapture');
    expect(deleted, 1);
    controller.dispose();
  });

  testWidgets(
    'T011 cleanup without a listed task uses the old device and confirmed state only',
    (tester) async {
      interrupted = [_attempt];
      Future<void> visit() =>
          recovery.checkStoredAttempts(auth, api, 'test-owner');
      api.offline = true;
      await visit();
      api.offline = false;
      api.state = 'CAPTURING';
      await visit();
      expect(deleted, 0);
      api.state = 'FAILED';
      await visit();
      expect(deleted, 1);
      expect(api.calls, ['get', 'get', 'get']);
      expect(native, isEmpty);
    },
  );

  testWidgets(
    'T011 restart restores disk queue but never resumes capture or deletes on unknown state',
    (tester) async {
      interrupted = [_attempt];
      controller = build(tester);
      api.offline = true;
      await expectLater(
        recovery.restore(controller.api),
        throwsA(isA<IdentityNetworkException>()),
      );
      expect(deleted, 0);
      api.offline = false;
      await recovery.restore(controller.api);
      expect(api.calls, ['get', 'get', 'abort']);
      expect(api.reasons, ['CAMERA_INTERRUPTED']);
      expect(deleted, 1);
      expect(native, isEmpty);
      controller.dispose();
    },
  );

  testWidgets(
    'T010 exact minute, repeated create with the original key, no double start',
    (tester) async {
      api.create = () async {
        if (api.keys.length == 1) throw const IdentityNetworkException();
        return api.created(status: 200);
      };
      await start(tester);
      await controller.start();
      expect(api.keys, hasLength(2));
      expect(api.keys.toSet(), hasLength(1));
      expect(controller.stage, CaptureStage.initial);
      expect(controller.remaining, 600);
      expect(native, ['beginCapture', 'initialReceived']);
      controller.dispose();
      await tester.pump();
    },
  );

  testWidgets('T010 Gateway 504 recovers the saved attempt with the same key', (
    tester,
  ) async {
    api.create = () async {
      if (api.keys.length == 1) {
        throw const IdentityApiException(
          statusCode: 504,
          code: 'gateway_timeout',
          message: '',
        );
      }
      return api.created(status: 200);
    };
    await start(tester);
    expect(api.calls, ['create', 'create', 'start']);
    expect(api.keys.toSet(), hasLength(1));
    expect(controller.stage, CaptureStage.initial);
    expect(native, ['beginCapture', 'initialReceived']);
    controller.dispose();
    await tester.pump();
  });

  testWidgets('T010 two lost replies allow manual replay below one minute', (
    tester,
  ) async {
    api.create = () async => throw const IdentityNetworkException();
    await start(tester);
    expect(controller.stage, CaptureStage.retryAuthorization);
    expect(api.calls, ['create', 'create']);
    expect(native, isEmpty);
    await tester.pump(const Duration(seconds: 7));
    api.create = () async =>
        api.created(status: 200, now: '2026-12-13T16:04:07Z');
    expectedStartMs = 23000;
    expectedTaskMs = 53000;
    controller.start();
    controller.start();
    await tester.pump();
    expect(api.calls, ['create', 'create', 'create', 'start']);
    expect(api.keys.toSet(), hasLength(1));
    expect(native, ['beginCapture', 'initialReceived']);
    controller.dispose();
    await tester.pump();
  });

  testWidgets(
    'T010 cancellation during lost create only looks up the original attempt',
    (tester) async {
      final lost = Completer<_Response>();
      api.create = () => lost.future;
      await start(tester);
      controller.stop('USER_CANCELLED');
      controller.dispose();
      lost.completeError(const IdentityNetworkException());
      await tester.pump();
      expect(api.calls, ['create', 'lookup', 'abort']);
      expect(api.keys.toSet(), hasLength(1));
      expect(api.reasons, ['USER_CANCELLED']);
      expect(native, isEmpty);
    },
  );

  testWidgets(
    'T010 offline exit retains lookup for the same session and no missing attempt is created',
    (tester) async {
      api.create = () async => throw const IdentityNetworkException();
      api.lookup = () async => throw const IdentityNetworkException();
      await start(tester);
      controller.interrupt('APP_BACKGROUNDED');
      controller.dispose();
      await tester.pump();
      api.lookup = () async => throw const IdentityApiException(
        statusCode: 404,
        code: 'capture_attempt_not_found',
        message: '',
      );
      await recovery.resume(_task);
      await recovery.resume(_task);
      expect(api.calls, ['create', 'create', 'lookup', 'lookup']);
      expect(api.keys.toSet(), hasLength(1));
      expect(api.reasons, isEmpty);
      expect(native, isEmpty);
    },
  );

  testWidgets('T010 previous player cannot replay a pending create', (
    tester,
  ) async {
    api.create = () async => throw const IdentityNetworkException();
    await start(tester);
    auth.sessionGeneration++;
    await controller.start();
    controller.dispose();
    await tester.pump();
    await recovery.resume(_task);
    expect(api.calls, ['create', 'create']);
    expect(native, isEmpty);
  });

  for (final state in ['CAPTURING', 'AUTHORIZED', 'FAILED']) {
    testWidgets('T010 deadline disagreement reads $state before deciding', (
      tester,
    ) async {
      api.settings['networkTimeoutSeconds'] = 90;
      api.abortError = 'invalid_capture_state';
      api.state = state;
      await start(tester);
      await tester.pump(const Duration(seconds: 60));
      expect(controller.stopped, isTrue);
      expect(controller.notice!.blockStart, isFalse);
      expect(controller.notice!.refreshTasks, isTrue);
      expect(controller.notice!.message, isNot(contains('expired')));
      expect(native.last, 'stopCapture');
      expect(api.calls, [
        'create',
        'start',
        'abort',
        'get',
        if (state != 'FAILED') 'abort',
      ]);
      expect(api.reasons, [
        'TASK_DEADLINE_PASSED',
        if (state == 'CAPTURING') 'CAMERA_INTERRUPTED',
        if (state == 'AUTHORIZED') 'CAMERA_START_FAILED',
      ]);
      await recovery.resume(_task);
      expect(signedReads, 1);
      controller.dispose();
    });
  }

  testWidgets(
    'T010 restored connection closes only the abandoned authorization',
    (tester) async {
      api.create = () async => throw TimeoutException('lost reply');
      api.lookup = () async => throw const IdentityNetworkException();
      await start(tester);
      controller.stop('USER_CANCELLED');
      controller.dispose();
      await tester.pump();
      api.lookup = () async => api.created(status: 200);
      api.state = 'AUTHORIZED';
      await recovery.resume(_task);
      await recovery.resume(_task);
      expect(api.calls, [
        'create',
        'create',
        'lookup',
        'lookup',
        'get',
        'abort',
      ]);
      expect(api.keys.toSet(), hasLength(1));
      expect(api.reasons, ['USER_CANCELLED']);
      expect(native, isEmpty);
    },
  );

  testWidgets(
    'T010 Android deadline signal also reconciles without restarting',
    (tester) async {
      await start(tester);
      api.abortError = 'invalid_capture_state';
      controller.interrupt('TASK_DEADLINE_PASSED');
      await tester.pump();
      expect(api.calls, ['create', 'start', 'abort', 'get', 'abort']);
      expect(api.reasons, ['TASK_DEADLINE_PASSED', 'CAMERA_INTERRUPTED']);
      expect(controller.notice!.blockStart, isFalse);
      expect(native, ['beginCapture', 'initialReceived', 'stopCapture']);
      controller.dispose();
    },
  );

  testWidgets('T010 below a minute, then deadline: no POST and no capture', (
    tester,
  ) async {
    controller = build(tester)..ready(camera);
    expect(controller.canStart, isTrue);
    await tester.pump(const Duration(milliseconds: 1));
    await controller.start();
    expect(controller.previewWarning, contains('minute'));
    await tester.pump(const Duration(minutes: 1));
    expect(controller.previewWarning, contains('expired'));
    expect(api.calls, isEmpty);
    expect(native, isEmpty);
    controller.dispose();
  });

  for (final failure in [
    'insufficient_time_to_start',
    'task_deadline_passed',
    'device_revoked',
    'capture_already_active',
    'submission_already_exists',
    'idempotency_conflict',
  ]) {
    testWidgets('T010 $failure prevents camera and timer', (tester) async {
      api.create = () async => throw IdentityApiException(
        statusCode: 409,
        code: failure,
        message: '',
      );
      await start(tester);
      expect(controller.stopped, isTrue);
      expect(controller.notice, isNotNull);
      expect(controller.remaining, 0);
      expect(native, isEmpty);
      expect(api.calls, ['create']);
      controller.dispose();
    });
  }

  for (final state in ['CAPTURING', 'FAILED', 'ABORTED', 'COMPLETED']) {
    testWidgets('T010 replay $state cannot resume camera', (tester) async {
      api.create = () async => api.created(status: 200, state: state);
      await start(tester);
      expect(controller.stopped, isTrue);
      expect(native, isEmpty);
      controller.dispose();
    });
  }

  testWidgets('T010 insufficient space with server profile aborts AUTHORIZED', (
    tester,
  ) async {
    preflightError = 'INSUFFICIENT_STORAGE';
    api.settings['videoBitrate'] = 3000000;
    await start(tester);
    expect(api.calls, ['create', 'abort']);
    expect(api.reasons, ['INSUFFICIENT_STORAGE']);
    expect(native, ['beginCapture', 'stopCapture']);
    expect(controller.remaining, 0);
    controller.dispose();
  });

  for (final originalWins in [true, false]) {
    testWidgets(
      'T010 overlapping start and complete accept first success, original wins=$originalWins',
      (tester) async {
        final start1 = Completer<_Response>();
        final start2 = Completer<_Response>();
        final complete1 = Completer<_Response>();
        final complete2 = Completer<_Response>();
        api.start = () => api.calls.where((name) => name == 'start').length == 1
            ? start1.future
            : start2.future;
        api.complete = () =>
            api.calls.where((name) => name == 'complete').length == 1
            ? complete1.future
            : complete2.future;
        await start(tester);
        await tester.pump(const Duration(seconds: 4));
        expect(api.calls, ['create', 'start', 'start']);
        (originalWins ? start1 : start2).complete(_initial);
        await tester.pump();
        expect(controller.stage, CaptureStage.initial);
        controller.confirm();
        await tester.pump();
        (originalWins ? start2 : start1).complete(_initial);
        await tester.pump(const Duration(seconds: 4));
        expect(controller.stage, CaptureStage.confirming);
        expect(api.calls, ['create', 'start', 'start', 'complete', 'complete']);
        (originalWins ? complete1 : complete2).complete(_complete);
        await tester.pump();
        expect(controller.countdown, 3);
        await tester.pump(const Duration(seconds: 1));
        (originalWins ? complete2 : complete1).complete(_complete);
        await tester.pump();
        expect(controller.countdown, 2);
        await tester.pump(const Duration(seconds: 2));
        expect(controller.stage, CaptureStage.exercise);
        expect(native, ['beginCapture', 'initialReceived']);
        controller.dispose();
        await tester.pump();
      },
    );
  }

  testWidgets('T010 delayed create consumes original deadline before opening', (
    tester,
  ) async {
    final response = Completer<_Response>();
    api.create = () => response.future;
    await start(tester);
    await tester.pump(const Duration(seconds: 31));
    response.complete(api.created());
    await tester.pump();
    expect(api.calls, ['create', 'abort']);
    expect(native, isNot(contains('beginCapture')));
    expect(controller.stopped, isTrue);
    controller.dispose();
  });

  testWidgets('T010 replay budgets use the send instant of that replay', (
    tester,
  ) async {
    final first = Completer<_Response>();
    final retry = Completer<_Response>();
    api.create = () => api.keys.length == 1 ? first.future : retry.future;
    await start(tester);
    await tester.pump(const Duration(seconds: 9));
    first.completeError(const IdentityNetworkException());
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 2500));
    expectedStartMs = 18500;
    expectedTaskMs = 48500;
    retry.complete(api.created(status: 200, now: '2026-12-13T16:04:09Z'));
    await tester.pump();
    expect(api.keys.toSet(), hasLength(1));
    expect(controller.stage, CaptureStage.initial);
    controller.dispose();
    await tester.pump();
  });

  for (final code in [
    'device_revoked',
    'device_registration_required',
    'key_unavailable',
  ]) {
    testWidgets(
      'T010 permanent $code cannot indefinitely block preparation after offline GET',
      (tester) async {
        controller = build(tester);
        api.offline = true;
        await recovery.interrupt(
          controller.api,
          _attempt,
          'INITIAL_PROMPT_TIMEOUT',
          verify: true,
        );
        expect(api.calls, ['get']);
        api.offline = false;
        missingKey = code == 'key_unavailable';
        if (!missingKey) api.abortError = code;
        await recovery.resume(_task);
        await recovery.resume(_task);
        expect(signedReads, 2);
        expect(api.calls, missingKey ? ['get'] : ['get', 'get', 'abort']);
        controller.dispose();
      },
    );
  }

  testWidgets('T010 replay at the original 30s boundary cannot reopen camera', (
    tester,
  ) async {
    api.create = () async =>
        api.created(status: 200, now: '2026-12-13T16:04:30Z');
    await start(tester);
    expect(api.calls, ['create', 'abort']);
    expect(native, isNot(contains('beginCapture')));
    expect(controller.stopped, isTrue);
    controller.dispose();
  });

  testWidgets('T010 malformed capture profile never opens camera', (
    tester,
  ) async {
    api.settings.remove('initialPromptTimeoutSeconds');
    await start(tester);
    expect(api.calls, ['create']);
    expect(native, isEmpty);
    expect(controller.stopped, isTrue);
    controller.dispose();
  });

  testWidgets(
    'T010 stale authorization arriving after Home aborts without capture',
    (tester) async {
      final delayed = Completer<_Response>();
      api.create = () => delayed.future;
      await start(tester);
      controller.interrupt('APP_BACKGROUNDED');
      controller.dispose();
      delayed.complete(api.created());
      await tester.pump();
      expect(native, isEmpty);
      expect(api.reasons, ['APP_BACKGROUNDED']);
    },
  );

  testWidgets(
    'T010 refusal of first start stops camera without displaying a prompt',
    (tester) async {
      api.start = () async => throw const IdentityApiException(
        statusCode: 409,
        code: 'capture_start_timeout',
        message: '',
      );
      api.state = 'FAILED';
      await start(tester);
      expect(api.calls, ['create', 'start', 'get']);
      expect(controller.prompt, isNull);
      expect(native, ['beginCapture', 'stopCapture']);
      controller.dispose();
    },
  );

  testWidgets('T010 mismatched INITIAL cannot unlock exercise', (tester) async {
    api.complete = () async =>
        (status: 200, body: {..._complete.body, 'promptId': _key});
    await start(tester);
    controller.confirm();
    await tester.pump();
    expect(controller.countdown, 0);
    expect(controller.stopped, isTrue);
    expect(native.last, 'stopCapture');
    controller.dispose();
  });

  testWidgets(
    'T010 27s camera, 28s lost response, 31s same INITIAL without reopening',
    (tester) async {
      frames = Completer();
      final lost = Completer<_Response>();
      final retried = Completer<_Response>();
      api.start = () => api.calls.length == 2 ? lost.future : retried.future;
      await start(tester);
      expect(api.calls, ['create']);
      await tester.pump(const Duration(seconds: 27));
      frames!.complete();
      await tester.pump();
      expect(api.calls, ['create', 'start']);
      await tester.pump(const Duration(seconds: 1));
      lost.completeError(const IdentityNetworkException());
      await tester.pump();
      await tester.pump(const Duration(seconds: 3));
      retried.complete(_initial);
      await tester.pump();
      expect(api.calls, ['create', 'start', 'start']);
      expect(controller.prompt?.id, _prompt);
      expect(controller.stage, CaptureStage.initial);
      expect(controller.remaining, 596);
      expect(native, ['beginCapture', 'initialReceived']);
      controller.dispose();
      await tester.pump();
    },
  );

  testWidgets('T010 first start signature arrives at 31s, never send', (
    tester,
  ) async {
    frames = Completer();
    signing = Completer();
    await start(tester);
    await tester.pump(const Duration(seconds: 27));
    frames!.complete();
    await tester.pump();
    await tester.pump(const Duration(seconds: 4));
    signing!.complete();
    await tester.pump();
    expect(api.calls, ['create', 'abort']);
    expect(native, ['beginCapture', 'stopCapture']);
    controller.dispose();
  });

  for (final limit in [10, 4]) {
    testWidgets(
      'T010 wait $limit s: unknown start, signed GET, abort, ignore late success',
      (tester) async {
        frames = Completer();
        api.settings['initialPromptTimeoutSeconds'] = limit;
        final delayed = Completer<_Response>();
        api.start = () => delayed.future;
        await start(tester);
        await tester.pump(const Duration(seconds: 27));
        frames!.complete();
        await tester.pump();
        await tester.pump(Duration(milliseconds: limit * 1000 - 1));
        expect(controller.recording, isTrue);
        await tester.pump(const Duration(milliseconds: 1));
        delayed.complete(_initial);
        await tester.pump();
        expect(controller.stopped, isTrue);
        expect(controller.prompt, isNull);
        expect(api.calls.sublist(api.calls.length - 2), ['get', 'abort']);
        expect(api.reasons, ['INITIAL_PROMPT_TIMEOUT']);
        expect(native, ['beginCapture', 'stopCapture']);
        controller.dispose();
        await tester.pump(const Duration(seconds: 4));
      },
    );
  }

  testWidgets(
    'T010 offline GET after timeout resumes only reconciliation on reconnect',
    (tester) async {
      api.offline = true;
      final delayed = Completer<_Response>();
      api.start = () => delayed.future;
      await start(tester);
      await tester.pump(const Duration(seconds: 10));
      expect(api.calls.last, 'get');
      expect(api.reasons, isEmpty);
      api.offline = false;
      await recovery.resume(_task);
      expect(api.calls.sublist(api.calls.length - 2), ['get', 'abort']);
      expect(api.reasons, ['INITIAL_PROMPT_TIMEOUT']);
      expect(native, ['beginCapture', 'stopCapture']);
      delayed.complete(_initial);
      await tester.pump(const Duration(seconds: 4));
      controller.dispose();
    },
  );

  for (final seconds in [3, 5]) {
    testWidgets(
      'T010 one countdown of $seconds s, metadata waits for start, not complete',
      (tester) async {
        api.settings['countdownSeconds'] = seconds;
        final delayed = Completer<_Response>();
        api.start = () => delayed.future;
        final confirmed = Completer<_Response>();
        api.complete = () async {
          if (api.calls.where((name) => name == 'complete').length == 1) {
            throw const IdentityNetworkException();
          }
          return confirmed.future;
        };
        await start(tester);
        api.commitment = (part) async => accepted(part);
        await closePart(tester);
        expect(acked, isEmpty);
        expect(api.calls, ['create', 'start']);
        delayed.complete(_initial);
        await tester.pump();
        expect(acked, [-1]);
        controller.confirm();
        controller.confirm();
        await tester.pump();
        expect(api.calls, ['create', 'start', 'part-1', 'complete']);
        expect(controller.countdown, 0);
        await closePart(tester);
        expect(acked, [-1, 0]);
        await tester.pump(const Duration(milliseconds: 500));
        expect(api.calls, [
          'create',
          'start',
          'part-1',
          'complete',
          'part0',
          'complete',
        ]);
        confirmed.complete(_complete);
        await tester.pump();
        await closePart(tester);
        expect(acked, [-1, 0, 1]);
        for (var i = seconds; i > 0; i--) {
          await controller.confirm();
          expect(controller.stage, CaptureStage.countdown);
          expect(controller.countdown, i);
          await tester.pump(const Duration(seconds: 1));
        }
        expect(controller.stage, CaptureStage.exercise);
        expect(controller.recording, isTrue);
        expect(native, ['beginCapture', 'initialReceived']);
        controller.dispose();
        await tester.pump();
      },
    );
  }

  testWidgets('T010 late complete after interruption never starts countdown', (
    tester,
  ) async {
    final delayed = Completer<_Response>();
    api.complete = () => delayed.future;
    await start(tester);
    controller.confirm();
    await tester.pump();
    controller.interrupt('MICROPHONE_INTERRUPTED');
    delayed.complete(_complete);
    await tester.pump();
    expect(controller.stopped, isTrue);
    expect(controller.countdown, 0);
    expect(api.reasons, ['MICROPHONE_INTERRUPTED']);
    expect(native.last, 'stopCapture');
    controller.dispose();
  });

  testWidgets(
    'T010 account changes during signing, no start or abort for new session',
    (tester) async {
      signing = Completer();
      await start(tester);
      auth.sessionGeneration++;
      signing!.complete();
      await tester.pump();
      expect(controller.stopped, isTrue);
      expect(native.last, 'stopCapture');
      expect(api.calls, ['create']);
      controller.dispose();
    },
  );

  testWidgets(
    'T010 enabled CTA, single manual confirmation and cancel on Back',
    (tester) async {
      messenger.setMockMethodCallHandler(SystemChannels.platform_views, (
        call,
      ) async {
        final args = call.arguments;
        if (call.method == 'resize') {
          return {'width': args['width'], 'height': args['height']};
        }
        if (call.method != 'create') return null;
        final channel = MethodChannel('fitness/task_preview/${args['id']}');
        messenger.setMockMethodCallHandler(channel, (request) async {
          native.add(request.method);
          return null;
        });
        return args['id'];
      });
      controller = build(tester, minutes: 2);
      await tester.pumpWidget(
        MaterialApp(
          home: Builder(
            builder: (context) => TextButton(
              onPressed: () => Navigator.push<TaskNotice>(
                context,
                MaterialPageRoute(
                  builder: (_) => TaskPreviewScreen(
                    title: 'Duel',
                    goal: '20 reps',
                    capture: controller,
                  ),
                ),
              ),
              child: const Text('Open'),
            ),
          ),
        ),
      );
      await tester.tap(find.text('Open'));
      await tester.pumpAndSettle();
      api.create = () async => throw const IdentityNetworkException();
      final button = find.text('Start recording');
      await tester.ensureVisible(button);
      await tester.tap(button);
      await tester.pumpAndSettle();
      expect(native, ['start']);
      expect(find.text('Cancel'), findsOneWidget);
      api.create = () async => api.created(status: 200);
      final retry = find.text('Retry start');
      await tester.ensureVisible(retry);
      await tester.tap(retry);
      await tester.pumpAndSettle();
      expect(api.keys.toSet(), hasLength(1));
      expect(find.text('Blink twice'), findsOneWidget);
      final done = find.text('Done');
      await tester.ensureVisible(done);
      await tester.tap(done);
      await tester.pump();
      expect(find.text('3'), findsOneWidget);
      await tester.pump(const Duration(seconds: 3));
      expect(find.text('Exercise in progress'), findsOneWidget);
      await tester.binding.handlePopRoute();
      await tester.pumpAndSettle();
      final cancel = find.text('Stop recording');
      await tester.ensureVisible(cancel);
      await tester.tap(cancel);
      await tester.pumpAndSettle();
      expect(api.reasons, ['USER_CANCELLED']);
      expect(native, [
        'start',
        'beginCapture',
        'initialReceived',
        'stopCapture',
      ]);
      expect(find.text('Open'), findsOneWidget);
    },
  );

  test('T010 all four localized actions', () {
    expect(CaptureAction.values.map((a) => a.label('ru')), [
      'Поверни голову влево',
      'Поверни голову вправо',
      'Моргни два раза',
      'Подними открытую ладонь',
    ]);
  });
}
