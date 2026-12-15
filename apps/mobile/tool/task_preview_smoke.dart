// Isolated Android acceptance entry point. Build only in a copy with a separate
// applicationId. Supply test/fixtures/my_tasks_boris.json as base64 TASKS.
import 'dart:convert';

import 'package:dio/dio.dart' show CancelToken;
import 'package:fitness_app/core/network/identity_api_client.dart';
import 'package:fitness_app/core/network/identity_api_error.dart';
import 'package:fitness_app/core/security/durable_secure_storage.dart';
import 'package:fitness_app/core/security/token_storage.dart';
import 'package:fitness_app/features/auth/auth_controller.dart';
import 'package:fitness_app/features/auth/auth_repository.dart';
import 'package:fitness_app/features/challenges/my_task_screen.dart';
import 'package:fitness_app/features/challenges/my_tasks.dart';
import 'package:fitness_app/features/challenges/my_tasks_controller.dart';
import 'package:fitness_app/features/challenges/my_tasks_list.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:uuid/uuid.dart';

const _device = '00000000-0000-4000-8000-000000000002';
const _api = '/api/v1/video-proof';
const _attempts = '$_api/capture-attempts';
typedef _Reply = ({int? status, Map<String, dynamic> body});

// Only this entry point simulates transport failures. No radio changes.
class _Commitments {
  final _requests = <int, String>{};
  final _accepted = <int, String>{};
  int _lost = 0;
  String? _finalBody;
  Map<String, String>? _prompt;
  String? _finishRequest;
  String? sealedAt;
  int? get lastAccepted => _accepted.isEmpty ? null : _accepted.length - 2;

  Map<String, Object?> snapshot() => {
    'requests': _requests.map((n, body) => MapEntry('$n', body)),
    'accepted': _accepted.map((n, time) => MapEntry('$n', time)),
    'lost': _lost,
    'finalBody': _finalBody,
    'prompt': _prompt,
    'finish': _finishRequest,
    'sealedAt': sealedAt,
  };

  void restore(Map data) {
    for (final entry in (data['requests'] as Map).entries) {
      _requests[int.parse(entry.key)] = entry.value;
    }
    for (final entry in (data['accepted'] as Map).entries) {
      _accepted[int.parse(entry.key)] = entry.value;
    }
    _lost = data['lost'];
    _finalBody = data['finalBody'];
    _prompt = (data['prompt'] as Map?)?.cast<String, String>();
    _finishRequest = data['finish'];
    sealedAt = data['sealedAt'];
  }

  _Reply finish(String id, Map data, String? key, String time, bool loseFirst) {
    final manifest = data['manifest'] as Map;
    final parts = manifest['parts'] as List;
    final request = jsonEncode([key, data]);
    var bytes = 0;
    var duration = 0;
    for (var index = 0; index < parts.length; index++) {
      final number = index - 1;
      final part = jsonDecode(_requests[number]!);
      if (!_accepted.containsKey(number) ||
          parts[index]['partNumber'] != number) {
        throw StateError('Unconfirmed or unordered part');
      }
      bytes += part['sizeBytes'] as int;
      duration += part['durationMs'] as int;
    }
    if (key == null ||
        !Uuid.isValidUUID(fromString: key) ||
        manifest['attemptId'] != id ||
        manifest['deviceId'] != _device ||
        _prompt == null ||
        manifest['finalPromptId'] != _prompt!['promptId'] ||
        parts.length < 2 ||
        parts.length != _accepted.length ||
        manifest['mediaPartCount'] != parts.length - 1 ||
        manifest['lastCommitmentHash'] != parts.last['commitmentHash'] ||
        manifest['totalBytes'] != bytes ||
        manifest['totalDurationMs'] != duration ||
        (_finishRequest != null && request != _finishRequest)) {
      throw StateError('Changed or incomplete finish');
    }
    final first = _finishRequest == null;
    _finishRequest = request;
    if (first && loseFirst) {
      debugPrint('T012 simulated network failure before finish');
      throw const IdentityNetworkException();
    }
    sealedAt ??= time;
    debugPrint(
      'T012 fixture: finish parts=${parts.length} durationMs=$duration retry=${!first}',
    );
    return (
      status: 202,
      body: {'attemptId': id, 'state': 'SEALED', 'serverTime': time},
    );
  }

  _Reply accept(String id, Map data, String time) {
    final number = data['partNumber'] as int;
    final immutable = jsonEncode(data);
    if (number > _accepted.length - 1 ||
        _requests.putIfAbsent(number, () => immutable) != immutable ||
        data.length != 6 ||
        (number == -1) != (data['previousCommitmentHash'] == null)) {
      throw StateError('Unexpected or changed commitment');
    }
    if (const bool.fromEnvironment('T011_TIMEOUT') && _prompt != null) {
      debugPrint('T011 offline after FINAL');
      throw const IdentityNetworkException();
    }
    final first = _accepted.putIfAbsent(number, () => time);
    if (const bool.fromEnvironment('T011_RECOVERY') &&
        ((number == 0 && _lost < 4) || (number == 6 && _lost == 4))) {
      _lost++;
      debugPrint('T011 lost ACK $number');
      throw const IdentityNetworkException();
    }
    debugPrint('T011 ACK $number durationMs=${data['durationMs']}');
    return (
      status: 200,
      body: {
        'attemptId': id,
        'partNumber': number,
        'receivedAt': first,
        'serverTime': time,
      },
    );
  }

  _Reply issue(String id, Map data, String time) {
    final body = jsonEncode(data);
    if (_finalBody == null) {
      _finalBody = body;
      _prompt = {
        'promptId': const Uuid().v4(),
        'phase': 'FINAL',
        'action': 'TURN_HEAD_RIGHT',
        'issuedAt': time,
      };
      if (const bool.fromEnvironment('T011_RECOVERY')) {
        debugPrint('T011 lost FINAL response');
        throw const IdentityNetworkException();
      }
    }
    if (_finalBody != body) throw StateError('Changed FINAL retry');
    debugPrint('T011 FINAL after part ${_accepted.length - 2}');
    return (
      status: 200,
      body: {
        'attemptId': id,
        'state': 'CAPTURING',
        'serverTime': time,
        'prompt': _prompt,
      },
    );
  }
}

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

// This test-only server has to outlive the client process. Keep a separate
// encrypted snapshot per attempt and flush it before acknowledging a write.
class SmokeCaptureApi implements IdentityApiClient {
  SmokeCaptureApi(
    this.tasks,
    this._storage, {
    this.loseFirstFinish = const bool.fromEnvironment('T012_RETRY'),
  });
  final SecureValueStore _storage;
  final bool loseFirstFinish;
  final MyTasksResponse tasks;
  String? _task;
  String? _attempt;
  String? _prompt;
  DateTime? _started;
  late DateTime _deadline;
  late _Commitments _parts;
  Map<String, dynamic>? _termination;

  Future<void> _save() => _storage.write(
    'smoke.t012.$_attempt',
    jsonEncode({
      'task': _task,
      'prompt': _prompt,
      'started': _started?.toIso8601String(),
      'deadline': _deadline.toIso8601String(),
      'parts': _parts.snapshot(),
      'termination': _termination,
    }),
  );

  Future<_Reply> _record(_Reply Function() command) async {
    try {
      return command();
    } finally {
      // A deliberately lost ACK/FINAL/finish must survive force-stop too.
      await _save();
    }
  }

  Future<SmokeCaptureApi> _forAttempt(String id) async {
    if (id == _attempt) return this;
    final raw = await _storage.read('smoke.t012.$id');
    if (raw == null) throw StateError('Unknown smoke attempt');
    final saved = jsonDecode(raw) as Map;
    return SmokeCaptureApi(tasks, _storage, loseFirstFinish: loseFirstFinish)
      .._attempt = id
      .._task = saved['task']
      .._prompt = saved['prompt']
      .._started = saved['started'] == null
          ? null
          : DateTime.parse(saved['started'])
      .._deadline = DateTime.parse(saved['deadline'])
      .._termination = saved['termination']
      .._parts = (_Commitments()..restore(saved['parts']));
  }

  // Use the real Android Keystore and capture channels. No HTTP, no proof logs.
  @override
  Future<({int? status, Map<String, dynamic> body})> postWithStatus(
    String path, {
    Object? data,
    Map<String, String>? headers,
    CancelToken? cancelToken,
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
      _parts = _Commitments();
      _termination = null;
      await _save();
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
            'fragmentDurationSeconds': const int.fromEnvironment(
              'FRAGMENT_SECONDS',
              defaultValue: 10,
            ),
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
    if (path.startsWith('$_attempts/')) {
      final id = path.substring(_attempts.length + 1).split('/').first;
      if (id != _attempt) {
        final saved = await _forAttempt(id);
        return saved.postWithStatus(
          path,
          data: data,
          headers: headers,
          cancelToken: cancelToken,
        );
      }
    }
    if (path == '$_attempts/$_attempt/start') {
      debugPrint('T010 fixture: signed start');
      _started ??= now;
      await _save();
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
    if (path == '$_attempts/$_attempt/commitments') {
      return _record(() => _parts.accept(_attempt!, data, time));
    }
    if (path == '$_attempts/$_attempt/final-prompt') {
      return _record(() => _parts.issue(_attempt!, data, time));
    }
    if (path == '$_attempts/$_attempt/finish') {
      final first = _parts._finishRequest == null;
      try {
        return await _record(
          () => _parts.finish(
            _attempt!,
            data,
            headers?['Idempotency-Key'],
            time,
            loseFirstFinish,
          ),
        );
      } finally {
        if (first && const bool.fromEnvironment('T012_PAUSE')) {
          debugPrint('T012 ready for force-stop before finish reply');
          await Future<void>.delayed(const Duration(seconds: 12));
        }
      }
    }
    if (path == '$_attempts/$_attempt/abort') {
      debugPrint('T011 abort ${data['reason']}');
      if (data['reason'] == 'INITIAL_PROMPT_TIMEOUT') {
        debugPrint('T010 fixture: signed abort INITIAL_PROMPT_TIMEOUT');
      }
      final cancelled = data['reason'] == 'USER_CANCELLED';
      _termination ??= {
        'state': cancelled ? 'ABORTED' : 'FAILED',
        'finishedAt': time,
        if (!cancelled) 'failureCode': data['reason'],
      };
      await _save();
      return (
        status: 200,
        body: {
          'attemptId': _attempt,
          ..._termination!,
          'serverTime': time,
          if (_termination!['state'] == 'FAILED') 'sealedAt': null,
        },
      );
    }
    throw UnsupportedError('Unexpected command');
  }

  @override
  Future<({int? status, Map<String, dynamic> body})> getWithStatus(
    String path, {
    required Map<String, String> headers,
    CancelToken? cancelToken,
  }) async {
    final now = DateTime.now().toUtc();
    if (path.startsWith('$_attempts/') &&
        headers['X-Device-Id'] == _device &&
        headers['X-Device-Signature']?.isNotEmpty == true) {
      final id = path.substring(_attempts.length + 1);
      if (id != _attempt) {
        final saved = await _forAttempt(id);
        return saved.getWithStatus(
          path,
          headers: headers,
          cancelToken: cancelToken,
        );
      }
      debugPrint('T010 fixture: signed GET');
      return (
        status: 200,
        body: {
          'attemptId': _attempt,
          'taskId': _task,
          'state': _parts.sealedAt != null
              ? 'SEALED'
              : (_started == null ? 'AUTHORIZED' : 'CAPTURING'),
          if (_parts.sealedAt != null) 'authorizationRecoveryBlocked': false,
          'taskDeadlineAt': _deadline.toIso8601String(),
          'serverTime': now.toIso8601String(),
          'startedAt': _started?.toIso8601String(),
          'finishedAt': null,
          'sealedAt': _parts.sealedAt,
          'lastAcceptedPartNumber': _parts.lastAccepted,
          ...?_termination,
        },
      );
    }
    final id = path.split('/').reversed.elementAt(1);
    if (path != '/api/v1/video-proof/tasks/$id/preparation') {
      throw UnsupportedError('Unexpected request');
    }
    final selected = tasks.findTask(id)!;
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
        identityApiClientProvider.overrideWithValue(
          SmokeCaptureApi(
            tasks,
            DurableSecureStorage(
              FlutterSecureValueStore(const FlutterSecureStorage()),
            ),
          ),
        ),
      ],
      child: MaterialApp(
        home: Builder(
          builder: (context) => Scaffold(
            appBar: AppBar(title: const Text('My Tasks · T012')),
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
