// Isolated Android acceptance entry point. Build only in a copy with a separate
// applicationId. Supply test/fixtures/my_tasks_boris.json as base64 TASKS.
import 'dart:convert';

import 'package:fitness_app/core/network/identity_api_client.dart';
import 'package:fitness_app/features/auth/auth_controller.dart';
import 'package:fitness_app/features/auth/auth_repository.dart';
import 'package:fitness_app/features/challenges/my_task_screen.dart';
import 'package:fitness_app/features/challenges/my_tasks.dart';
import 'package:fitness_app/features/challenges/my_tasks_controller.dart';
import 'package:fitness_app/features/challenges/my_tasks_list.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:uuid/uuid.dart';

const _device = '00000000-0000-4000-8000-000000000002';
const _api = '/api/v1/video-proof';
const _attempts = '$_api/capture-attempts';
typedef _Reply = ({int? status, Map<String, dynamic> body});

class _Session implements AuthRepository {
  @override
  int get sessionGeneration => 1;

  @override
  Future<String> profileAccountId() async => 'offline-camera-fixture';

  @override
  void checkSession(int generation) {
    if (generation != sessionGeneration) throw StateError('Unexpected session');
  }

  @override
  Future<T> authenticatedRequest<T>(Future<T> Function(String) action) =>
      action('fixture');

  @override
  dynamic noSuchMethod(Invocation invocation) =>
      throw UnsupportedError('Offline');
}

class _Preparation implements IdentityApiClient {
  _Preparation(this.tasks);
  final MyTasksResponse tasks;
  String? _task;
  String? _attempt;
  String? _prompt;
  DateTime? _started;
  late DateTime _deadline;

  // Use the real Android Keystore and capture channels. No HTTP, no proof logs.
  @override
  Future<_Reply> postWithStatus(
    String path, {
    Object? data,
    Map<String, String>? headers,
  }) async {
    final now = DateTime.now().toUtc();
    final time = now.toIso8601String();
    if (path == '$_api/devices/registration-challenges') {
      return (
        status: 201,
        body: {
          'registrationChallengeId': const Uuid().v4(),
          'challenge': base64Url.encode(List.filled(32, 1)).replaceAll('=', ''),
          'expiresAt': now.add(const Duration(minutes: 2)).toIso8601String(),
        },
      );
    }
    if (path == _attempts &&
        data is Map &&
        data['taskId'] == _task &&
        data['deviceId'] == _device &&
        headers?['Idempotency-Key'] != null) {
      _attempt = const Uuid().v4();
      _prompt = const Uuid().v4();
      _started = null;
      return (
        status: 201,
        body: {
          'attemptId': _attempt,
          'state': 'AUTHORIZED',
          'serverTime': time,
          'taskDeadlineAt': _deadline.toIso8601String(),
          'cameraStartDeadlineAt': now
              .add(const Duration(seconds: 30))
              .toIso8601String(),
          'captureSettings': {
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
          },
        },
      );
    }
    if (data is! Map ||
        data['signature'] is! String ||
        data['signature'] == '') {
      throw StateError('Expected signed command');
    }
    if (path == '$_api/devices') {
      return (
        status: 201,
        body: {'deviceId': _device, 'status': 'ACTIVE', 'registeredAt': time},
      );
    }
    if (path == '$_attempts/$_attempt/start') {
      debugPrint('T010 fixture: signed start');
      _started ??= now;
      final issued = _started!.toIso8601String();
      final attempt = _attempt;
      final prompt = _prompt;
      await Future<void>.delayed(
        const Duration(milliseconds: int.fromEnvironment('START_DELAY_MS')),
      );
      return (
        status: 200,
        body: {
          'attemptId': attempt,
          'state': 'CAPTURING',
          'startedAt': issued,
          'serverTime': time,
          'prompt': {
            'promptId': prompt,
            'phase': 'INITIAL',
            'action': 'RAISE_OPEN_PALM',
            'issuedAt': issued,
          },
        },
      );
    }
    if (path == '$_attempts/$_attempt/prompts/$_prompt/complete') {
      debugPrint('T010 fixture: signed INITIAL completion');
      return (
        status: 200,
        body: {
          'attemptId': _attempt,
          'promptId': _prompt,
          'phase': 'INITIAL',
          'completedAt': time,
          'serverTime': time,
        },
      );
    }
    if (path == '$_attempts/$_attempt/abort') {
      if (data['reason'] == 'INITIAL_PROMPT_TIMEOUT') {
        debugPrint('T010 fixture: signed abort INITIAL_PROMPT_TIMEOUT');
      }
      final cancelled = data['reason'] == 'USER_CANCELLED';
      return (
        status: 200,
        body: {
          'attemptId': _attempt,
          'state': cancelled ? 'ABORTED' : 'FAILED',
          'finishedAt': time,
          'serverTime': time,
          if (!cancelled) ...{'failureCode': data['reason'], 'sealedAt': null},
        },
      );
    }
    throw UnsupportedError('Unexpected command');
  }

  @override
  Future<({int? status, Map<String, dynamic> body})> getWithStatus(
    String path, {
    required Map<String, String> headers,
  }) async {
    final now = DateTime.now().toUtc();
    if (path == '$_attempts/$_attempt' &&
        headers['X-Device-Id'] == _device &&
        headers['X-Device-Signature']?.isNotEmpty == true) {
      debugPrint('T010 fixture: signed GET');
      return (
        status: 200,
        body: {
          'attemptId': _attempt,
          'taskId': _task,
          'state': _started == null ? 'AUTHORIZED' : 'CAPTURING',
          'taskDeadlineAt': _deadline.toIso8601String(),
          'serverTime': now.toIso8601String(),
          'startedAt': _started?.toIso8601String(),
          'finishedAt': null,
          'sealedAt': null,
          'lastAcceptedPartNumber': null,
        },
      );
    }
    final id = path.split('/').reversed.elementAt(1);
    final selected = tasks.findTask(id)!;
    if (path != '/api/v1/video-proof/tasks/$id/preparation') {
      throw UnsupportedError('Unexpected request');
    }
    _task = id;
    _deadline = now.add(selected.group.deadlineAt.difference(tasks.serverTime));
    return (
      status: 200,
      body: <String, dynamic>{
        'taskId': id,
        'nextAction': 'PREVIEW',
        'maxDurationSeconds': const int.fromEnvironment(
          'DURATION',
          defaultValue: 600,
        ),
        'serverTime': now.toIso8601String(),
        'deadlineAt': _deadline.toIso8601String(),
      },
    );
  }

  @override
  dynamic noSuchMethod(Invocation invocation) =>
      throw UnsupportedError('Offline');
}

void main() {
  final tasks = MyTasksResponse.fromJson(
    jsonDecode(
      utf8.decode(base64Decode(const String.fromEnvironment('TASKS'))),
    ),
  );
  final controller = MyTasksController(() async => tasks, () => true)
    ..refresh();
  runApp(
    ProviderScope(
      overrides: [
        authRepositoryProvider.overrideWithValue(_Session()),
        identityApiClientProvider.overrideWithValue(_Preparation(tasks)),
      ],
      child: MaterialApp(
        home: Builder(
          builder: (context) => Scaffold(
            appBar: AppBar(title: const Text('My Tasks · T010')),
            body: CustomScrollView(
              slivers: [
                MyTasksList(
                  controller: controller,
                  onOpen: (taskId, deadlineAt) => Navigator.push<void>(
                    context,
                    MaterialPageRoute<void>(
                      builder: (_) => MyTaskScreen(
                        controller: controller,
                        taskId: taskId,
                        deadlineAt: deadlineAt,
                      ),
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    ),
  );
}
