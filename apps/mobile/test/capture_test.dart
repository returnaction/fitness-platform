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
  SessionRestoreResult? refreshFailure;

  @override
  Future<String?> refreshUploadAccess(String owner, String rejected) async {
    if (refreshFailure case final result?) {
      throw SessionRequestException(result);
    }
    return owner == 'test-owner' && rejected == 'fixture' ? 'rotated' : null;
  }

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
  CancelToken? currentFinish;
  Future<_Response> Function()? finalPrompt;
  Future<_Response> Function()? finish;
  final finishes = <Object?>[];
  final finishKeys = <String?>[];
  String statusTime = _opened;
  int? lastAccepted;
  bool loseAbort = false;
  String failure = 'TASK_DEADLINE_PASSED';
  bool previouslySealed = false;
  bool offline = false;
  bool blocked = false;
  Completer<_Response>? delayedStatus;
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
    if (path == '$_path/$_attempt/finish') {
      calls.add('finish');
      currentFinish = cancelToken;
      finishes.add(data);
      finishKeys.add(headers['Idempotency-Key']);
      return finish!();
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
    if (loseAbort) {
      loseAbort = false;
      throw const IdentityNetworkException();
    }
    expectSync(data, {'signature': 'signed-abort', 'reason': reason});
    if (abortError case final code?) {
      abortError = null;
      throw IdentityApiException(statusCode: 409, code: code, message: '');
    }
    return (
      status: 200,
      body: {
        'attemptId': _attempt,
        'state': reason == 'USER_CANCELLED' ? 'ABORTED' : 'FAILED',
        if (reason != 'USER_CANCELLED') 'failureCode': reason,
        'finishedAt': _opened,
        'serverTime': _opened,
        if (reason != 'USER_CANCELLED') 'sealedAt': null,
      },
    );
  }

  @override
  Future<_Response> getWithStatus(
    String path, {
    required Map<String, String> headers,
    CancelToken? cancelToken,
  }) async {
    if (path == '/api/v1/video-proof/tasks/$_task/preparation') {
      calls.add('preparation');
      return (
        status: 200,
        body: {
          'taskId': _task,
          'serverTime': _opened,
          'deadlineAt': _deadline,
          'nextAction': 'RESUME_UPLOAD',
          'attemptId': _attempt,
          'uploadDeadlineAt': '2026-12-13T17:05:00Z',
        },
      );
    }
    calls.add('get');
    expectSync(path, '$_path/$_attempt');
    expectSync(headers['X-Device-Id'], _device);
    expectSync(headers['X-Device-Signature'], 'signed-get');
    if (offline) throw const IdentityNetworkException();
    if (delayedStatus case final pending?) return pending.future;
    return statusResponse();
  }

  _Response statusResponse() {
    final failedUpload =
        state == 'FAILED' &&
        (failure == 'INTEGRITY_CHECK_FAILED' ||
            failure == 'UPLOAD_DEADLINE_PASSED');
    return (
      status: 200,
      body: {
        'taskId': _task,
        'attemptId': _attempt,
        'state': state,
        'serverTime': statusTime,
        'taskDeadlineAt': _deadline,
        'startedAt': state == 'AUTHORIZED' ? null : _opened,
        'finishedAt':
            state == 'FAILED' || state == 'ABORTED' || state == 'COMPLETED'
            ? statusTime
            : null,
        'sealedAt': state == 'SEALED' || previouslySealed ? statusTime : null,
        'lastAcceptedPartNumber': state == 'SEALED' || previouslySealed
            ? 1
            : lastAccepted,
        if (state == 'COMPLETED' ||
            state == 'UPLOAD_STARTED' ||
            failedUpload) ...{
          'submissionId': _key,
          'submissionStatus': failedUpload
              ? 'FAILED'
              : state == 'COMPLETED'
              ? 'UPLOADED'
              : 'UPLOADING',
          'uploadDeadlineAt': _deadline,
        },
        if (state == 'SEALED') 'authorizationRecoveryBlocked': blocked,
        if (state == 'FAILED') 'failureCode': failure,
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
  Map<String, dynamic>? closed;
  String? savedReason;
  bool screenLocked = false;
  late int prepared;
  Completer<void>? closing;
  bool corrupt = false;
  String? finishError;
  const finishId = 'c92705ee-9c89-490b-8ddb-30ad4b3b2587';
  const savedManifest = {
    'attemptId': _attempt,
    'deviceId': _device,
    'finalPromptId': finishId,
    'mediaPartCount': 2,
    'totalDurationMs': 10500,
    'totalBytes': 120,
    'lastCommitmentHash': 'hash1',
    'parts': [
      {'partNumber': -1, 'commitmentHash': 'init'},
      {'partNumber': 0, 'commitmentHash': 'hash0'},
      {'partNumber': 1, 'commitmentHash': 'hash1'},
    ],
  };
  const pending = (
    status: 202,
    body: <String, dynamic>{
      'state': 'SEALED',
      'attemptId': _attempt,
      'serverTime': _opened,
    },
  );
  final uploads = <Map>[];
  final recoveries = <Map>[];
  bool lostPart = false;
  String? uploadFailureCode;
  Completer<void>? savingFailure;
  int savedFailures = 0;
  setUp(() {
    savingFailure = null;
    savedFailures = 0;
    uploadFailureCode = null;
    lostPart = false;
    recoveries.clear();
    uploads.clear();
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
    closed = null;
    savedReason = null;
    screenLocked = false;
    prepared = 0;
    closing = null;
    corrupt = false;
    finishError = null;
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
              if (lostPart) 'lostPart': true,
              'uploadFailureCode': ?uploadFailureCode,
            },
        ];
      }
      expectSync(call.arguments['registrationChallengeId'], _key);
      expectSync(call.arguments['deviceId'], _device);
      expectSync(call.arguments['taskId'], _task);
      if (call.method == 'interruptedAttempts') return interrupted;
      expectSync(call.arguments['attemptId'], _attempt);
      switch (call.method) {
        case 'saveUploadFailure':
          savedFailures++;
          uploadFailureCode = call.arguments['uploadFailureCode'];
          await savingFailure?.future;
        case 'enqueueUpload':
          uploads.add(call.arguments as Map);
        case 'recoverUpload':
          recoveries.add(call.arguments as Map);
        case 'saveAbort':
          savedReason = screenLocked
              ? 'SCREEN_LOCKED'
              : call.arguments['reason'];
          return savedReason;
        case 'abortReason':
          return savedReason;
        case 'finishState':
          if (corrupt) throw PlatformException(code: 'capture_incomplete');
          return closed;
        case 'markFinishRejected':
          closed?['finishRejected'] = true;
        case 'prepareFinish':
          expectSync(next, latest + 1);
          prepared++;
          return {
            'manifest': savedManifest,
            'key': _key,
            'signature': 'signed-finish',
          };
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
          expectSync(call.arguments['receivedAt'], isA<String>());
          acked.add(next++);
        case 'deleteParts':
          deleted++;
          interrupted.remove(call.arguments['attemptId']);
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
      if (call.method == 'finishCapture') {
        expectSync(call.arguments, {'finalPromptId': finishId});
        if (finishError != null) throw PlatformException(code: finishError!);
        await closing?.future;
        latest++;
      }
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

  Future<void> finalAction(WidgetTester tester) async {
    await exercise(tester);
    await closePart(tester);
    controller.finishExercise();
    await tester.pump();
    expect(controller.stage, CaptureStage.finalAction);
  }

  void savedRecording(WidgetTester tester) {
    controller = build(tester);
    interrupted = [_attempt];
    latest = 1;
    next = 1;
    api.lastAccepted = 0;
    api.commitment = (part) async => accepted(part);
    closed = {
      ..._settings,
      'lastAcceptedAt': _opened,
      'lastAckedPartNumber': 0,
    };
  }

  testWidgets(
    'T015 after 202 read only GET until submission is known, even after losing network',
    (tester) async {
      recovery.attach(auth, api, (_, _) {});
      await finalAction(tester);
      interrupted = [_attempt];
      api.finish = () async {
        api.state = 'SEALED';
        return pending;
      };
      await controller.confirmFinal();
      expect(controller.notice, CaptureRecovery.waiting);
      controller.dispose();
      api.offline = true;
      await tester.pump(const Duration(seconds: 15));
      expect(recoveries, isEmpty);
      api.offline = false;
      api.state = 'UPLOAD_STARTED';
      api.previouslySealed = true;
      await tester.pump(const Duration(seconds: 15));
      await tester.pump(const Duration(minutes: 1));
      expect(api.calls.skip(7), ['finish', 'get', 'get', 'get']);
      expect(uploads, isEmpty);
      expect(
        recoveries.single.keys,
        unorderedEquals([
          'accountId',
          'taskId',
          'registrationChallengeId',
          'deviceId',
          'attemptId',
          'submissionId',
          'access',
          'baseUrl',
        ]),
      );
      expect(recoveries.single['submissionId'], _key);
      expect(recoveries.single['access'], 'fixture');
      expect(deleted, 0);
      recovery.dispose();
    },
  );

  testWidgets(
    'T015 blocked SEALED waits for foreground or login, no camera or finish',
    (tester) async {
      interrupted = [_attempt];
      api.state = 'SEALED';
      api.blocked = true;
      recovery.attach(auth, api, (_, _) {});
      await tester.pump();
      await tester.pump(const Duration(minutes: 2));
      expect(api.calls, ['get']);
      recovery.dispose();
      recovery = CaptureRecovery()..attach(auth, api, (_, _) {});
      await tester.pump();
      await tester.pump(const Duration(minutes: 2));
      expect(api.calls, ['get', 'get']);
      recovery.background();
      api.blocked = false;
      recovery.foreground();
      await tester.pump();
      recovery.background();
      await tester.pump(const Duration(minutes: 1));
      expect(api.calls, ['get', 'get', 'get']);
      recovery.foreground();
      await tester.pump();
      api.state = 'UPLOAD_STARTED';
      api.previouslySealed = true;
      await tester.pump(const Duration(seconds: 15));
      expect(recoveries.single['submissionId'], _key);
      expect(api.finishes, isEmpty);
      expect(native, isEmpty);
      expect(deleted, 0);
      recovery.dispose();
    },
  );

  testWidgets(
    'T015 old session GET cannot replace newer recovery or delete files',
    (tester) async {
      interrupted = [_attempt];
      final old = Completer<_Response>();
      api.delayedStatus = old;
      recovery.attach(auth, api, (_, _) {});
      await tester.pump();
      recovery.detach();
      auth.sessionGeneration++;
      api.delayedStatus = null;
      api.state = 'UPLOAD_STARTED';
      api.previouslySealed = true;
      recovery.attach(auth, api, (_, _) {});
      await tester.pump();
      expect(recoveries, hasLength(1));
      api.state = 'COMPLETED';
      old.complete(api.statusResponse());
      await tester.pump(const Duration(minutes: 1));
      expect(api.calls, ['get', 'get']);
      expect(deleted, 0);
      expect(recoveries, hasLength(1));
      recovery.dispose();
    },
  );

  testWidgets(
    'T015 temporary session failure during SEALED polling retries GET',
    (tester) async {
      interrupted = [_attempt];
      api.state = 'SEALED';
      recovery.attach(auth, api, (_, _) {});
      await tester.pump();
      final pendingRead = Completer<_Response>();
      api.delayedStatus = pendingRead;
      await tester.pump(const Duration(seconds: 15));
      pendingRead.completeError(
        const SessionRequestException(
          SessionRestoreResult.temporarilyUnavailable,
        ),
      );
      await tester.pump();
      expect(recoveries, isEmpty);
      expect(deleted, 0);
      api.delayedStatus = null;
      api.state = 'UPLOAD_STARTED';
      api.previouslySealed = true;
      await tester.pump(const Duration(seconds: 15));
      expect(api.calls, ['get', 'get', 'get']);
      expect(recoveries.single['submissionId'], _key);
      expect(api.finishes, isEmpty);
      recovery.dispose();
    },
  );

  for (final state in ['UPLOAD_STARTED', 'FAILED', 'COMPLETED']) {
    testWidgets('T015 stale loss cannot precede current $state', (
      tester,
    ) async {
      interrupted = [_attempt];
      lostPart = true;
      api.state = state;
      api.previouslySealed = true;
      api.failure = 'UPLOAD_DEADLINE_PASSED';
      final messages = <String>[];
      recovery.attach(auth, api, (message, shown) {
        messages.add(message);
        shown?.call();
      });
      await tester.pump();
      expect(api.calls, ['get']);
      expect(messages, isNot(contains(CaptureRecovery.lost.message)));
      if (state == 'UPLOAD_STARTED') {
        expect(recoveries.single['submissionId'], _key);
        expect(deleted, 0);
      } else {
        expect(recoveries, isEmpty);
        expect(deleted, 1);
        if (state == 'FAILED') {
          expect(
            messages.single,
            contains('загрузить видео в установленный срок'),
          );
        } else {
          expect(
            recovery.takeNotice(auth, _task)?.message,
            'Фрагменты загружены',
          );
        }
      }
      recovery.dispose();
    });
  }

  testWidgets('T015 deadline before sealing does not block a new admission', (
    tester,
  ) async {
    interrupted = [_attempt];
    api.state = 'FAILED';
    api.failure = 'TASK_DEADLINE_PASSED';
    recovery.attach(auth, api, (_, _) => fail('Unexpected sealed refusal'));
    await tester.pump();
    expect(savedFailures, 0);
    expect(deleted, 1);
    expect(recovery.takeNotice(auth, _task), isNull);
    recovery.dispose();
  });

  testWidgets('T015 post-seal refusal survives restart without a task card', (
    tester,
  ) async {
    interrupted = [_attempt];
    api.state = 'SEALED';
    final messages = <String>[];
    recovery.attach(auth, api, (message, _) => messages.add(message));
    await tester.pump();
    api.state = 'FAILED';
    api.previouslySealed = true;
    api.failure = 'TASK_DEADLINE_PASSED';
    await tester.pump(const Duration(seconds: 15));
    expect(messages.single, contains('Срок выполнения задания истёк'));
    expect(uploadFailureCode, api.failure);
    expect(deleted, 0);
    recovery.dispose();
    recovery = CaptureRecovery()
      ..attach(auth, api, (message, shown) {
        messages.add(message);
        shown!();
      });
    await tester.pump();
    expect(messages, [messages.first, messages.first]);
    expect(api.calls, ['get', 'get']);
    expect(deleted, 1);
    recovery.dispose();
  });

  testWidgets(
    'T015 offline abort waits for network, reads state before retry',
    (tester) async {
      recovery.attach(auth, api, (_, _) {});
      await start(tester);
      interrupted = [_attempt];
      api.offline = true;
      api.loseAbort = true;
      controller.stop('USER_CANCELLED');
      await tester.pump();
      expect(api.calls.skip(api.calls.length - 2), ['abort', 'get']);
      expect(deleted, 0);
      api.offline = false;
      await tester.pump(const Duration(seconds: 15));
      expect(api.calls.skip(api.calls.length - 2), ['get', 'abort']);
      expect(api.reasons, ['USER_CANCELLED', 'USER_CANCELLED']);
      expect(deleted, 1);
      final before = api.calls.length;
      await tester.pump(const Duration(minutes: 1));
      expect(api.calls, hasLength(before));
      controller.dispose();
      recovery.dispose();
    },
  );

  for (final state in ['AUTHORIZED', 'CAPTURING']) {
    testWidgets(
      'T015 process lost live capture in $state, abort without camera',
      (tester) async {
        interrupted = [_attempt];
        api.state = state;
        recovery.attach(auth, api, (_, _) {});
        await tester.pump();
        expect(api.calls, ['get', 'abort']);
        expect(api.reasons, [
          state == 'AUTHORIZED' ? 'CAMERA_START_FAILED' : 'CAMERA_INTERRUPTED',
        ]);
        expect(native, isEmpty);
        expect(deleted, 1);
        expect(
          recovery.takeNotice(auth, _task)?.message,
          contains('interrupted'),
        );
        recovery.dispose();
      },
    );
  }

  testWidgets(
    'T015 worker channel delivers loss and access only to current owner',
    (tester) async {
      final messages = <String>[];
      recovery.attach(auth, api, (message, _) => messages.add(message));
      await tester.pump();
      Future<Object?> invoke(String method, String owner) async {
        final encoded = parts.codec.encodeMethodCall(
          MethodCall(method, {
            'accountId': owner,
            if (method == 'refreshUploadAccess') 'access': 'fixture',
            if (method == 'uploadPartLost') ...{
              'taskId': _task,
              'attemptId': _attempt,
            },
          }),
        );
        Object? answer;
        await messenger.handlePlatformMessage(parts.name, encoded, (data) {
          if (data != null) answer = parts.codec.decodeEnvelope(data);
        });
        return answer;
      }

      expect(await invoke('refreshUploadAccess', 'other'), isNull);
      expect(await invoke('refreshUploadAccess', 'test-owner'), 'rotated');
      auth.refreshFailure = SessionRestoreResult.temporarilyUnavailable;
      await expectLater(
        invoke('refreshUploadAccess', 'test-owner'),
        throwsA(
          isA<PlatformException>().having(
            (e) => e.code,
            'code',
            'identity_unavailable',
          ),
        ),
      );
      auth.refreshFailure = SessionRestoreResult.guest;
      expect(await invoke('refreshUploadAccess', 'test-owner'), isNull);
      auth.refreshFailure = null;
      await invoke('uploadPartLost', 'other');
      expect(messages, isEmpty);
      await invoke('uploadPartLost', 'test-owner');
      expect(messages, [CaptureRecovery.lost.message]);
      recovery.background();
      recovery.foreground();
      await tester.pump();
      expect(recovery.takeNotice(auth, _task), isNull);
      await invoke('uploadPartLost', 'test-owner');
      expect(messages, [CaptureRecovery.lost.message]);
      expect(recovery.takeNotice(auth, _task), CaptureRecovery.lost);
      auth.sessionGeneration++;
      expect(await invoke('refreshUploadAccess', 'test-owner'), isNull);
      expect(recovery.takeNotice(auth, _task), isNull);
      recovery.dispose();
      expect(await invoke('refreshUploadAccess', 'test-owner'), isNull);
    },
  );

  testWidgets(
    'T016 partial progress cannot hide a missing fragment or overwrite completion',
    (tester) async {
      recovery.attach(auth, api, (_, _) {});
      await tester.pump();
      Future<void> report(String method, [bool done = false]) async {
        final event = parts.codec.encodeMethodCall(
          MethodCall(method, {
            'accountId': 'test-owner',
            'attemptId': _attempt,
            'taskId': _task,
            'status': done ? 'UPLOADED' : 'UPLOADING',
            'totalParts': 3,
            'confirmedParts': done ? 3 : 2,
            'totalBytes': 120,
            'confirmedBytes': done ? 120 : 110,
          }),
        );
        await messenger.handlePlatformMessage(parts.name, event, (_) {});
      }

      await report('uploadPartLost');
      expect(recovery.takeNotice(auth, _task), CaptureRecovery.lost);
      await report('uploadProgress');
      final partial = recovery.takeNotice(auth, _task) as UploadNotice;
      expect(partial.partLost, isTrue);
      expect(partial.progress?.bytes, 110);
      await report('uploadProgress', true);
      final notice = recovery.resolveNotice(
        auth,
        _task,
        const UploadNotice(TaskAction.resume),
      );
      expect(notice?.message, 'Фрагменты загружены');
      await report('uploadProgress');
      expect(recovery.takeNotice(auth, _task), notice);
      recovery.dispose();
    },
  );

  testWidgets(
    'T016 leaving VERIFYING resumes the original queue once, not on every poll',
    (tester) async {
      recovery.attach(auth, api, (_, _) {});
      await tester.pump();
      interrupted = [_attempt];
      api.state = 'UPLOAD_STARTED';
      api.previouslySealed = true;
      const progress = (bytes: 50, totalBytes: 120, parts: 1, totalParts: 3);
      recovery.resolveNotice(
        auth,
        _task,
        const UploadNotice(TaskAction.verifying, progress: progress),
      );
      for (var poll = 0; poll < 2; poll++) {
        final previous = recovery.takeNotice(auth, _task) as UploadNotice;
        await recovery.refreshUpload(auth, api, _task, previous, () => true);
        final next = recovery.takeNotice(auth, _task) as UploadNotice;
        expect(next.action, TaskAction.resume);
        expect(next.progress, progress);
      }
      expect(api.calls, ['preparation', 'get', 'preparation']);
      expect(recoveries.single['attemptId'], _attempt);
      expect(recoveries.single['submissionId'], _key);
      expect(uploads, isEmpty);
      expect(deleted, 0);
      recovery.dispose();
    },
  );

  testWidgets(
    'T016 offline past deadline and restart keep unconfirmed files until a signed final refusal',
    (tester) async {
      interrupted = [_attempt];
      api.state = 'UPLOAD_STARTED';
      api.previouslySealed = true;
      api.statusTime = '2026-12-13T17:10:00Z';
      final verifying = api.statusResponse();
      verifying.body['submissionStatus'] = 'VERIFYING';
      api.delayedStatus = Completer<_Response>()..complete(verifying);
      recovery.attach(auth, api, (_, _) {});
      await tester.pump();
      expect(
        recovery.takeNotice(auth, _task)?.message,
        'Проверяем доставку видео',
      );
      expect(deleted, 0);
      recovery.dispose();
      api.delayedStatus = null;
      api.offline = true;
      recovery = CaptureRecovery()..attach(auth, api, (_, _) {});
      await tester.pump();
      await tester.pump(const Duration(minutes: 2));
      expect(interrupted, [_attempt]);
      expect(deleted, 0);
      expect(savedFailures, 0);
      api.offline = false;
      api.state = 'FAILED';
      api.failure = 'UPLOAD_DEADLINE_PASSED';
      await tester.pump(const Duration(seconds: 15));
      expect(savedFailures, 1);
      expect(uploadFailureCode, api.failure);
      expect(
        recovery.takeNotice(auth, _task)?.message,
        contains(uploadDeadlineFailure),
      );
      recovery.dispose();
    },
  );

  Future<void> workerFailed(String owner, String code) async {
    final event = parts.codec.encodeMethodCall(
      MethodCall('uploadFailed', {
        'accountId': owner,
        'attemptId': _attempt,
        'registrationChallengeId': _key,
        'deviceId': _device,
        'taskId': _task,
        'uploadFailureCode': code,
      }),
    );
    await messenger.handlePlatformMessage(parts.name, event, (_) {});
  }

  testWidgets(
    'T015 foreground shows retained worker failure before acknowledging receipt',
    (tester) async {
      final messages = <String>[];
      late VoidCallback visible;
      recovery.attach(auth, api, (message, shown) {
        messages.add(message);
        visible = shown!;
      });
      await tester.pump();
      await workerFailed('other', 'UPLOAD_DEADLINE_PASSED');
      await workerFailed('test-owner', 'CAMERA_INTERRUPTED');
      expect(messages, isEmpty);
      recovery.background();
      interrupted = [_attempt];
      uploadFailureCode = 'UPLOAD_DEADLINE_PASSED';
      await workerFailed('test-owner', uploadFailureCode!);
      expect(messages, isEmpty);
      expect(deleted, 0);
      recovery.foreground();
      await tester.pump();
      await workerFailed('test-owner', uploadFailureCode!);
      expect(messages.single, contains('загрузить видео в установленный срок'));
      expect(deleted, 0);
      visible();
      await tester.pump();
      expect(deleted, 1);
      expect(interrupted, isEmpty);
      expect(api.calls, isEmpty);
      expect(recovery.takeNotice(auth, _task)?.blockStart, isTrue);
      expect(recovery.takeNotice(auth, _task)?.message, messages.single);
      recovery.dispose();
    },
  );

  testWidgets(
    'T015 worker failure wins over outstanding SEALED GET and survives logout before display',
    (tester) async {
      final old = Completer<_Response>();
      api.delayedStatus = old;
      interrupted = [_attempt];
      late VoidCallback visible;
      final messages = <String>[];
      recovery.attach(auth, api, (message, shown) {
        messages.add(message);
        visible = shown!;
      });
      await tester.pump();
      expect(api.calls, ['get']);
      uploadFailureCode = 'INTEGRITY_CHECK_FAILED';
      await workerFailed('test-owner', uploadFailureCode!);
      expect(messages.single, contains('подтвердить целостность записи'));
      api.state = 'SEALED';
      old.complete(api.statusResponse());
      await tester.pump();
      await tester.pump(const Duration(minutes: 1));
      expect(api.calls, ['get']);
      expect(recovery.takeNotice(auth, _task)?.message, messages.single);
      auth.sessionGeneration++;
      visible();
      await tester.pump();
      expect(deleted, 0);
      expect(recovery.takeNotice(auth, _task), isNull);
      recovery.dispose();
      recovery = CaptureRecovery()
        ..attach(auth, api, (message, shown) {
          messages.add(message);
          shown!();
        });
      await tester.pump();
      expect(messages, [messages.first, messages.first]);
      expect(deleted, 1);
      expect(api.calls, ['get']);
      recovery.dispose();
    },
  );

  for (final (code, reason) in [
    ('UPLOAD_DEADLINE_PASSED', 'загрузить видео в установленный срок'),
    ('TASK_NOT_FOUND', 'Задание недоступно'),
    ('TASK_UNAVAILABLE', 'Задание недоступно'),
    ('TASK_DEADLINE_PASSED', 'Срок выполнения задания истёк'),
  ]) {
    testWidgets('T015 GET 11 after Home persists $code until visible', (
      tester,
    ) async {
      final messages = <String>[];
      late VoidCallback shown;
      interrupted = [_attempt];
      final delayed = Completer<_Response>();
      api.delayedStatus = delayed;
      recovery.attach(auth, api, (message, visible) {
        messages.add(message);
        shown = visible!;
      });
      await tester.pump();
      recovery.background();
      api.state = 'FAILED';
      api.previouslySealed = true;
      api.failure = code;
      delayed.complete(api.statusResponse());
      await tester.pump();
      expect(savedFailures, 1);
      expect(uploadFailureCode, api.failure);
      expect(messages, isEmpty);
      expect(deleted, 0);
      recovery.foreground();
      await tester.pump();
      expect(messages.single, contains(reason));
      expect(api.calls, ['get']);
      expect(deleted, 0);
      shown();
      await tester.pump();
      expect(deleted, 1);
      recovery.dispose();
    });
  }

  testWidgets(
    'T015 abort reconciliation racing worker failure reports once and keeps receipt until shown',
    (tester) async {
      final messages = <String>[];
      late VoidCallback shown;
      recovery.attach(auth, api, (message, visible) {
        messages.add(message);
        shown = visible!;
      });
      await tester.pump();
      controller = build(tester);
      interrupted = [_attempt];
      savingFailure = Completer<void>();
      api.state = 'FAILED';
      api.previouslySealed = true;
      api.failure = 'INTEGRITY_CHECK_FAILED';
      final reconcile = recovery.interrupt(
        controller.api,
        _attempt,
        'CAMERA_INTERRUPTED',
        verify: true,
      );
      await tester.pump();
      expect(savedFailures, 1);
      expect(uploadFailureCode, api.failure);
      expect(messages, isEmpty);
      await workerFailed('test-owner', api.failure);
      savingFailure!.complete();
      await tester.pump();
      await reconcile;
      expect(messages.single, contains('подтвердить целостность записи'));
      expect(api.calls, ['get']);
      expect(deleted, 0);
      shown();
      await tester.pump();
      expect(deleted, 1);
      controller.dispose();
      recovery.dispose();
    },
  );

  const throttle = IdentityApiException(
    statusCode: 429,
    code: 'rate_limited',
    retryAfterSeconds: 2,
    message: '',
  );
  const busy = IdentityApiException(
    statusCode: 503,
    code: 'service_unavailable',
    message: '',
  );

  for (final stage in [
    CaptureStage.exercise,
    CaptureStage.waitingFinal,
    CaptureStage.finishing,
  ]) {
    testWidgets('T012 429 on a part during $stage keeps the recording', (
      tester,
    ) async {
      if (stage == CaptureStage.finishing) {
        await finalAction(tester);
        api.finish = () async {
          api.state = 'SEALED';
          return pending;
        };
      } else {
        await exercise(tester);
        if (stage == CaptureStage.waitingFinal) controller.finishExercise();
      }
      final sent = <Map>[];
      api.commitment = (part) async {
        sent.add(part);
        if (sent.length == 1) throw throttle;
        return accepted(part);
      };
      if (stage == CaptureStage.finishing) {
        controller.confirmFinal();
        await tester.pump();
      } else {
        await closePart(tester);
      }
      controller.partReady();
      await tester.pump(const Duration(milliseconds: 1999));
      expect(controller.stage, stage);
      expect(controller.offline, isFalse);
      expect(api.finishKeys, isEmpty);
      expect(sent, hasLength(1));
      await tester.pump(const Duration(milliseconds: 1));
      expect(sent, [sent.first, sent.first]);
      expect(api.reasons, isEmpty);
      expect(deleted, 0);
      if (stage == CaptureStage.finishing) {
        expect(controller.notice, CaptureRecovery.waiting);
        expect(api.finishKeys, [_key]);
      } else {
        expect(controller.recording, isTrue);
        expect(
          controller.stage,
          stage == CaptureStage.exercise ? stage : CaptureStage.finalAction,
        );
      }
      controller.dispose();
      await tester.pump();
    });
  }

  testWidgets(
    'T012 finish survives a 1.2 s outage with one signature and one key',
    (tester) async {
      await finalAction(tester);
      final start = tester.binding.clock.now();
      final times = <int>[];
      api.finish = () async {
        final ms = tester.binding.clock.now().difference(start).inMilliseconds;
        times.add(ms);
        if (ms < 1200) throw busy;
        api.state = 'SEALED';
        return pending;
      };
      final done = controller.confirmFinal();
      await tester.pump();
      await tester.pump(const Duration(seconds: 3));
      await done;
      expect(times, [0, 1000, 3000]);
      expect(api.calls.skip(7), [
        'finish',
        'get',
        'finish',
        'get',
        'finish',
        'get',
      ]);
      expect(api.finishKeys, [_key, _key, _key]);
      expect(api.finishes, List.filled(3, api.finishes.first));
      expect(prepared, 1);
      expect(controller.notice, CaptureRecovery.waiting);
      expect(deleted, 0);
      controller.dispose();
    },
  );

  testWidgets(
    'T012 finish honors Retry-After on restart without reopening camera',
    (tester) async {
      savedRecording(tester);
      api.finish = () async {
        if (api.finishes.length == 1) throw throttle;
        api.state = 'SEALED';
        return pending;
      };
      final done = recovery.restore(controller.api);
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 1999));
      expect(api.calls, ['get', 'part1', 'finish', 'get']);
      await tester.pump(const Duration(milliseconds: 1));
      expect(await done, CaptureRecovery.waiting);
      expect(api.finishKeys, [_key, _key]);
      expect(api.finishes.first, api.finishes.last);
      expect(prepared, 1);
      expect(native, isEmpty);
      controller.dispose();
    },
  );

  testWidgets('T012 stalled finish is cancelled before GET and replay', (
    tester,
  ) async {
    await finalAction(tester);
    api.finish = () async {
      if (api.finishes.length == 1) {
        await api.currentFinish!.whenCancel;
        throw const IdentityNetworkException();
      }
      api.state = 'SEALED';
      return pending;
    };
    final done = controller.confirmFinal();
    await tester.pump();
    final first = api.currentFinish!;
    await tester.pump(const Duration(milliseconds: 4999));
    expect(first.isCancelled, isFalse);
    await tester.pump(const Duration(milliseconds: 1));
    expect(first.isCancelled, isTrue);
    expect(api.calls.skip(7), ['finish', 'get']);
    await tester.pump(const Duration(seconds: 1));
    await done;
    expect(api.currentFinish!.isCancelled, isFalse);
    expect(api.finishKeys, [_key, _key]);
    expect(controller.notice, CaptureRecovery.waiting);
    controller.dispose();
  });

  testWidgets('T012 failed status read retries GET only until SEALED', (
    tester,
  ) async {
    await finalAction(tester);
    api.offline = true;
    api.finish = () async => throw busy;
    final done = controller.confirmFinal();
    await tester.pump();
    api.offline = false;
    api.state = 'SEALED';
    await tester.pump(const Duration(seconds: 1));
    await done;
    expect(api.calls.skip(7), ['finish', 'get', 'get']);
    expect(controller.notice, CaptureRecovery.waiting);
    expect(deleted, 0);
    controller.dispose();
  });

  testWidgets('T014 completed upload leaves recovery after one status read', (
    tester,
  ) async {
    interrupted = [_attempt];
    api.previouslySealed = true;
    api.state = 'UPLOAD_STARTED';
    await recovery.checkStoredAttempts(auth, api, 'test-owner');
    expect(deleted, 0);
    api.state = 'COMPLETED';
    final notice = await recovery.checkStoredAttempts(
      auth,
      api,
      'test-owner',
      taskId: _task,
    );
    expect(notice?.message, 'Фрагменты загружены');
    expect(deleted, 1);
    await recovery.checkStoredAttempts(auth, api, 'test-owner');
    expect(signedReads, 2);
    expect(interrupted, isEmpty);
  });

  testWidgets('T012 Retry-After cannot outlive network deadline', (
    tester,
  ) async {
    await finalAction(tester);
    api.finish = () async => throw const IdentityApiException(
      statusCode: 429,
      code: 'rate_limited',
      retryAfterSeconds: 30,
      message: '',
    );
    await controller.confirmFinal();
    await tester.pump(const Duration(seconds: 31));
    expect(controller.notice, CaptureRecovery.unknown);
    expect(api.calls.skip(7), ['finish', 'get']);
    expect(deleted, 0);
    controller.dispose();
  });

  testWidgets(
    'T012 interrupted background close is reported once to its owner',
    (tester) async {
      savedRecording(tester);
      corrupt = true;
      await recovery.checkStoredAttempts(auth, api, 'test-owner');
      expect(api.reasons, ['CAMERA_INTERRUPTED']);
      expect(deleted, 1);
      interrupted.clear();
      expect(recovery.takeNotice(auth, 'different-task'), isNull);
      expect(recovery.takeNotice(_Auth(), _task), isNull);
      final notice = await recovery.checkStoredAttempts(
        auth,
        api,
        'test-owner',
        taskId: _task,
      );
      expect(notice!.message, contains('interrupted'));
      expect(recovery.takeNotice(auth, _task), isNull);
      expect(api.finishes, isEmpty);
      controller.dispose();
    },
  );

  testWidgets(
    'T012 confirmation closes once then waits for final ACK and sends one signed finish',
    (tester) async {
      await finalAction(tester);
      closing = Completer<void>();
      final last = Completer<_Response>();
      api.commitment = (part) => last.future;
      api.finish = () async {
        api.state = 'SEALED';
        return pending;
      };
      controller.confirmFinal();
      controller.confirmFinal();
      await tester.pump();
      expect(controller.recording, isFalse);
      expect(native.where((method) => method == 'finishCapture'), hasLength(1));
      expect(api.calls.last, 'final');
      closing!.complete();
      await tester.pump();
      expect(api.calls.last, 'part1');
      expect(prepared, 0);
      last.complete(accepted({'partNumber': 1}));
      await tester.pump();
      expect(acked, [-1, 0, 1]);
      expect(prepared, 1);
      expect(api.calls.skip(6), ['part1', 'finish', 'get']);
      expect(api.finishKeys, [_key]);
      expect(api.finishes.single, {
        'manifest': savedManifest,
        'signature': 'signed-finish',
      });
      expect(uploads, isEmpty);
      expect(controller.notice, CaptureRecovery.waiting);
      expect(deleted, 0);
      controller.dispose();
    },
  );

  testWidgets(
    'T012 finish sent before deadline, response lost after deadline, never abort or retry SEALED',
    (tester) async {
      await finalAction(tester);
      final lost = Completer<_Response>();
      api.finish = () => lost.future;
      controller.confirmFinal();
      await tester.pump();
      expect(api.calls.last, 'finish');
      await tester.pump(const Duration(minutes: 1));
      api.state = 'SEALED';
      api.statusTime = _deadline;
      lost.completeError(const IdentityNetworkException());
      await tester.pump();
      expect(api.calls.skip(7), ['finish', 'get']);
      expect(controller.notice, CaptureRecovery.waiting);
      expect(deleted, 0);
      controller.dispose();
    },
  );

  const shortDeadline = '2026-12-13T16:04:28.002Z';
  for (final (submission, deadline, enqueue) in [
    ('UPLOADING', _deadline, true),
    ('VERIFYING', _deadline, false),
    ('UPLOADING', shortDeadline, false),
  ]) {
    testWidgets(
      'T014 lost finish retries identical request, enqueues once only with time left ($submission $deadline)',
      (tester) async {
        await finalAction(tester);
        final reply = deadline == shortDeadline ? Completer<void>() : null;
        api.finish = () async {
          if (api.finishes.length == 1) throw const IdentityNetworkException();
          if (reply != null) await reply.future;
          return (
            status: 200,
            body: {
              'attemptId': _attempt,
              'serverTime': _opened,
              'state': 'UPLOAD_STARTED',
              'submissionId': _key,
              'submissionStatus': submission,
              'uploadStartedAt': _opened,
              'uploadDeadlineAt': deadline,
              'totalParts': 3,
              'totalBytes': 120,
              'maxPartsPerRequest': 5,
            },
          );
        };
        final done = controller.confirmFinal();
        await tester.pump();
        expect(api.calls.skip(7), ['finish', 'get']);
        await tester.pump(const Duration(seconds: 1));
        if (reply != null) {
          expect(api.finishKeys, [_key, _key]);
          // A fake pump cannot advance the real Stopwatch in CaptureRequests.
          await tester.runAsync(
            () => Future<void>.delayed(const Duration(milliseconds: 10)),
          );
          reply.complete();
          await tester.pump();
        }
        await done;
        expect(api.calls.skip(7), ['finish', 'get', 'finish']);
        expect(api.finishKeys, [_key, _key]);
        expect(api.finishes[0], api.finishes[1]);
        if (enqueue) {
          expect(uploads.single['submissionId'], _key);
          expect(uploads.single['maxPartsPerRequest'], 5);
          expect(uploads.single['totalParts'], 3);
          expect(uploads.single['remainingMs'], greaterThan(0));
          expect(uploads.single['access'], 'fixture');
        } else {
          expect(uploads, isEmpty);
          expect(recoveries.single['submissionId'], _key);
        }
        expect(
          controller.notice!.message,
          submission == 'VERIFYING'
              ? 'Проверяем доставку видео'
              : 'Загружаем видео',
        );
        expect(prepared, 1);
        expect(deleted, 0);
        controller.dispose();
      },
    );
  }

  testWidgets(
    'T012 offline finish retries only GET, restart reconciles SEALED',
    (tester) async {
      await finalAction(tester);
      api.offline = true;
      api.finish = () async => throw const IdentityNetworkException();
      final done = controller.confirmFinal();
      await tester.pump();
      await tester.pump(const Duration(seconds: 30));
      await done;
      expect(controller.notice, CaptureRecovery.unknown);
      expect(api.calls.last, 'get');
      controller.dispose();
      interrupted = [_attempt];
      api.offline = false;
      api.state = 'SEALED';
      await CaptureRecovery().checkStoredAttempts(auth, api, 'test-owner');
      expect(api.calls.skip(7), ['finish', ...List.filled(9, 'get')]);
      expect(deleted, 0);
    },
  );

  testWidgets(
    'T012 completing the final fragment may use grace but never add more video',
    (tester) async {
      api.settings['maxDurationSeconds'] = 8;
      await finalAction(tester);
      closing = Completer<void>();
      api.finish = () async {
        api.state = 'SEALED';
        return pending;
      };
      controller.confirmFinal();
      await tester.pump(const Duration(seconds: 6));
      expect(controller.finishing, isTrue);
      closing!.complete();
      await tester.pump();
      expect(api.calls.last, 'get');
      expect(api.finishKeys, [_key]);
      controller.dispose();
    },
  );

  testWidgets('T012 409 while new ACK in flight retries once, no polling', (
    tester,
  ) async {
    await exercise(tester);
    await closePart(tester);
    final waiting = Completer<_Response>();
    api.finalPrompt = () => waiting.future;
    controller.finishExercise();
    await tester.pump();
    await closePart(tester);
    api.finalPrompt = () async => issued;
    waiting.completeError(
      const IdentityApiException(
        statusCode: 409,
        code: 'fresh_commitment_required',
        message: '',
      ),
    );
    await tester.pump();
    expect(api.calls.skip(5), ['final', 'part1', 'final']);
    expect(controller.stage, CaptureStage.finalAction);
    expect(controller.recording, isTrue);
    controller.dispose();
    await tester.pump();
  });

  testWidgets(
    'T012 409 waits for an event, timeout stops, late FINAL cannot restart capture',
    (tester) async {
      api.settings['maxDurationSeconds'] = 13;
      await exercise(tester);
      await closePart(tester);
      api.finalPrompt = () async => throw const IdentityApiException(
        statusCode: 409,
        code: 'fresh_commitment_required',
        message: '',
      );
      controller.finishExercise();
      await tester.pump();
      await tester.pump(const Duration(seconds: 5));
      expect(api.calls.skip(5), ['final']);
      final lateResponse = Completer<_Response>();
      api.finalPrompt = () => lateResponse.future;
      await closePart(tester);
      await tester.pump(const Duration(seconds: 5));
      lateResponse.complete(issued);
      await tester.pump();
      expect(api.reasons, ['CAPTURE_TIMEOUT']);
      expect(controller.stopped, isTrue);
      expect(native.last, 'stopCapture');
      controller.dispose();
    },
  );

  testWidgets(
    'T012 final issued five seconds before limit and not completed by limit',
    (tester) async {
      api.settings['maxDurationSeconds'] = 8;
      await finalAction(tester);
      expect(controller.remaining, 5);
      await tester.pump(const Duration(seconds: 5));
      expect(api.reasons, ['CAPTURE_TIMEOUT']);
      expect(api.finishKeys, isEmpty);
      controller.dispose();
    },
  );

  testWidgets('T012 warning from capture limit, not task deadline', (
    tester,
  ) async {
    api.settings['networkTimeoutSeconds'] = 90;
    await exercise(tester);
    await tester.pump(const Duration(seconds: 56));
    expect(controller.remaining, 541);
    expect(controller.warning, isFalse);
    await tester.pump(const Duration(seconds: 1));
    expect(api.reasons, ['TASK_DEADLINE_PASSED']);
    expect(controller.warning, isFalse);
    controller.dispose();
  });

  testWidgets('T012 warning appears exactly one minute before capture limit', (
    tester,
  ) async {
    api.settings['maxDurationSeconds'] = 70;
    await exercise(tester);
    await tester.pump(const Duration(seconds: 6));
    expect(controller.remaining, 61);
    expect(controller.warning, isFalse);
    await tester.pump(const Duration(seconds: 1));
    expect(controller.warning, isTrue);
    controller.dispose();
    await tester.pump();
  });

  for (final reason in [
    'SCREEN_LOCKED',
    'DEVICE_OVERHEATED',
    'APP_BACKGROUNDED',
    'MICROPHONE_INTERRUPTED',
  ]) {
    testWidgets(
      'T012 $reason stops both streams and preserves reason after lost abort',
      (tester) async {
        await exercise(tester);
        api.loseAbort = true;
        api.offline = true;
        controller.interrupt(reason);
        await tester.pump();
        expect(native.last, 'stopCapture');
        expect(savedReason, reason);
        expect(deleted, 0);
        api.offline = false;
        interrupted = [_attempt];
        await CaptureRecovery().restore(controller.api);
        expect(api.reasons, [reason, reason]);
        expect(deleted, 1);
        controller.dispose();
      },
    );
  }

  testWidgets(
    'T012 Android identifies a lock even if Flutter hid the route first',
    (tester) async {
      await exercise(tester);
      screenLocked = true;
      controller.interrupt('APP_BACKGROUNDED');
      await tester.pump();
      expect(api.reasons, ['SCREEN_LOCKED']);
      controller.dispose();
    },
  );

  testWidgets(
    'T012 session change during close cannot finish or abort as new player',
    (tester) async {
      await finalAction(tester);
      closing = Completer<void>();
      controller.confirmFinal();
      await tester.pump();
      auth.sessionGeneration++;
      closing!.complete();
      await tester.pump();
      expect(api.calls.last, 'final');
      expect(controller.stopped, isTrue);
      expect(deleted, 0);
      controller.dispose();
    },
  );

  testWidgets('T012 native failure at stop keeps exact reason, no finish', (
    tester,
  ) async {
    await finalAction(tester);
    finishError = 'DEVICE_OVERHEATED';
    await controller.confirmFinal();
    await tester.pump();
    expect(api.reasons, ['DEVICE_OVERHEATED']);
    expect(api.finishes, isEmpty);
    controller.dispose();
  });

  testWidgets(
    'T012 restart of closed recording drains queue before one finish, no camera',
    (tester) async {
      savedRecording(tester);
      api.finish = () async {
        api.state = 'SEALED';
        return pending;
      };
      await Future.wait([
        recovery.checkStoredAttempts(auth, api, 'test-owner'),
        recovery.checkStoredAttempts(auth, api, 'test-owner', taskId: _task),
      ]);
      expect(api.calls, ['get', 'part1', 'finish', 'get']);
      expect(api.finishKeys, [_key]);
      expect(native, isEmpty);
      expect(deleted, 0);
      controller.dispose();
    },
  );

  testWidgets(
    'T012 permanent rejection never repeats a conflicting manifest on restart',
    (tester) async {
      savedRecording(tester);
      api.finish = () async => throw const IdentityApiException(
        statusCode: 409,
        code: 'idempotency_conflict',
        message: '',
      );
      await recovery.restore(controller.api);
      await CaptureRecovery().restore(controller.api);
      expect(api.calls, ['get', 'part1', 'finish', 'get', 'get']);
      expect(deleted, 0);
      controller.dispose();
    },
  );

  testWidgets(
    'T012 restart after expired task never resumes, even with intact files',
    (tester) async {
      savedRecording(tester);
      api.statusTime = _deadline;
      await recovery.restore(controller.api);
      expect(deleted, 0);
      api.state = 'FAILED';
      await recovery.restore(controller.api);
      expect(api.calls, ['get', 'get']);
      expect(native, isEmpty);
      expect(deleted, 1);
      controller.dispose();
    },
  );

  testWidgets(
    'T012 stale network deadline and replayed lost response do not grant more time',
    (tester) async {
      savedRecording(tester);
      api.statusTime = '2026-12-13T16:04:59Z';
      await recovery.restore(controller.api);
      expect(api.calls, ['get']);
      api.lastAccepted = 1;
      api.commitment = (part) async => accepted(part, ageMs: 31000);
      final pendingRecovery = recovery.restore(controller.api);
      final check = expectLater(
        pendingRecovery,
        throwsA(isA<CaptureStopped>()),
      );
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 100));
      await check;
      expect(api.calls, ['get', 'get', 'part1']);
      expect(deleted, 0);
      controller.dispose();
    },
  );

  for (final status in ['ABORTED', 'FAILED']) {
    testWidgets('T012 lost abort after commit: delete only after GET $status', (
      tester,
    ) async {
      await exercise(tester);
      api.loseAbort = true;
      api.state = status;
      api.offline = true;
      controller.stop(status == 'ABORTED' ? 'USER_CANCELLED' : 'SCREEN_LOCKED');
      await tester.pump();
      expect(api.calls.skip(4), ['abort', 'get']);
      expect(deleted, 0);
      api.offline = false;
      await recovery.resume(_task);
      expect(api.calls.skip(4), ['abort', 'get', 'get']);
      expect(deleted, 1);
      controller.dispose();
    });
  }

  testWidgets('T012 FINAL 429 respects Retry-After despite reconnect', (
    tester,
  ) async {
    await exercise(tester);
    await closePart(tester);
    api.finalPrompt = () async => throw const IdentityApiException(
      statusCode: 429,
      code: 'rate_limited',
      retryAfterSeconds: 3,
      message: '',
    );
    controller.finishExercise();
    await tester.pump();
    api.finalPrompt = () async => issued;
    controller.connectionLost();
    await controller.connectionRestored();
    await tester.pump(const Duration(seconds: 2));
    expect(api.calls.skip(5), ['final']);
    expect(controller.recording, isTrue);
    await tester.pump(const Duration(seconds: 1));
    expect(controller.stage, CaptureStage.finalAction);
    expect(api.calls.skip(5), ['final', 'final']);
    controller.dispose();
    await tester.pump();
  });

  testWidgets('T012 FINAL Retry-After cannot extend the recording limit', (
    tester,
  ) async {
    api.settings['maxDurationSeconds'] = 6;
    await exercise(tester);
    await closePart(tester);
    api.finalPrompt = () async => throw const IdentityApiException(
      statusCode: 429,
      code: 'rate_limit_exceeded',
      retryAfterSeconds: 8,
      message: '',
    );
    controller.finishExercise();
    await tester.pump();
    await tester.pump(const Duration(seconds: 8));
    expect(api.calls.skip(5), ['final', 'abort']);
    expect(api.reasons, ['CAPTURE_TIMEOUT']);
    controller.dispose();
  });

  testWidgets(
    'T012 interrupted close or corrupt part cannot produce a shorter finish',
    (tester) async {
      savedRecording(tester);
      corrupt = true;
      final notice = await recovery.checkStoredAttempts(
        auth,
        api,
        'test-owner',
        taskId: _task,
      );
      expect(notice!.message, contains('interrupted'));
      expect(api.calls.first, 'get');
      expect(api.reasons, ['CAMERA_INTERRUPTED']);
      expect(api.finishes, isEmpty);
      expect(deleted, 1);
      expect(native, isEmpty);
      controller.dispose();
    },
  );

  testWidgets(
    'T012 invalid FAILED cannot delete files, confirmed post-seal refusal blocks retake',
    (tester) async {
      savedRecording(tester);
      api.state = 'FAILED';
      api.failure = 'TASK_UNAVAILABLE';
      await expectLater(
        recovery.restore(controller.api),
        throwsFormatException,
      );
      expect(deleted, 0);
      api.previouslySealed = true;
      final notice = await recovery.restore(controller.api);
      expect(notice!.blockStart, isTrue);
      expect(notice.message, contains('Задание недоступно'));
      expect(deleted, 1);
      controller.dispose();
    },
  );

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
      recovery.claim(_attempt);
      await visit();
      expect(deleted, 0);
      recovery.release(_attempt);
      api.state = 'FAILED';
      await visit();
      expect(deleted, 1);
      expect(api.calls, ['get', 'get']);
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

  for (final confirm in [false, true]) {
    testWidgets(
      confirm
          ? 'T012 Back and account scan while closing never abort or interrupt finish'
          : 'T010 enabled CTA, single manual confirmation and cancel on Back',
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
            if (request.method == 'finishCapture') {
              await closing!.future;
              latest++;
            }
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
        final keep = find.text('Continue recording');
        await tester.ensureVisible(keep);
        api.commitment = (part) async => accepted(part);
        api.finalPrompt = () async => issued;
        await closePart(tester);
        expect(acked, [-1]);
        await tester.tap(keep);
        await tester.pump();
        expect(controller.recording, isTrue);
        expect(api.reasons, isEmpty);
        await closePart(tester);
        final finish = find.text('Finish exercise');
        await tester.ensureVisible(finish);
        await tester.tap(finish);
        await tester.pump();
        expect(find.text('Turn your head right'), findsOneWidget);
        expect(find.text('Confirm and send'), findsOneWidget);
        tester.binding.platformDispatcher.localeTestValue = const Locale('ru');
        addTearDown(tester.binding.platformDispatcher.clearLocaleTestValue);
        await tester.pump();
        expect(find.text('Поверни голову вправо'), findsOneWidget);
        expect(api.calls.where((name) => name == 'final'), hasLength(1));
        tester.binding.platformDispatcher.clearLocaleTestValue();
        if (confirm) {
          await tester.pump();
          closing = Completer<void>();
          api.finish = () async {
            api.state = 'SEALED';
            return pending;
          };
          final send = find.text('Confirm and send');
          await tester.ensureVisible(send);
          await tester.tap(send);
          await tester.pump();
          await tester.binding.handlePopRoute();
          await tester.pump(const Duration(milliseconds: 500));
          expect(find.byType(BackButton), findsNothing);
          expect(find.text('Finishing recording…'), findsOneWidget);
          expect(find.text('Stop recording'), findsNothing);
          interrupted = [_attempt];
          corrupt = true;
          await recovery.checkStoredAttempts(auth, api, 'test-owner');
          expect(api.calls.last, 'final');
          closing!.complete();
          await tester.pumpAndSettle();
          expect(api.finishKeys, [_key]);
          expect(api.reasons, isEmpty);
          expect(native.last, 'finishCapture');
          expect(find.text('Open'), findsOneWidget);
          return;
        }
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
  }

  test('T010 all four localized actions', () {
    expect(CaptureAction.values.map((a) => a.label('ru')), [
      'Поверни голову влево',
      'Поверни голову вправо',
      'Моргни два раза',
      'Подними открытую ладонь',
    ]);
  });
}
