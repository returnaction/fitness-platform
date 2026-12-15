import 'dart:async';

import 'package:dio/dio.dart' show CancelToken;
import 'package:flutter/services.dart';
import 'package:uuid/uuid.dart';

import '../../config/app_config.dart';
import '../../core/network/identity_api_client.dart';
import '../../core/network/identity_api_error.dart';
import '../auth/auth_repository.dart';
import 'registration_challenge.dart';
import 'registration_preparation.dart';
import 'upload_channel.dart';

typedef _Json = Map<String, dynamic>;
typedef _Response = ({int? status, _Json body});

String _id(Object? value) {
  if (value is String && Uuid.isValidUUID(fromString: value)) return value;
  throw const FormatException('Invalid capture identifier.');
}

DateTime _time(Object? value) {
  if (value is String) return parseVideoProofInstant(value);
  throw const FormatException('Invalid capture time.');
}

const _settings = {
  'maxDurationSeconds',
  'finishGracePeriodSeconds',
  'fragmentDurationSeconds',
  'maxCommitmentAgeSeconds',
  'maxInitSizeBytes',
  'maxMediaPartSizeBytes',
  'cameraStartTimeoutSeconds',
  'initialPromptTimeoutSeconds',
  'countdownSeconds',
  'networkTimeoutSeconds',
  'warningBeforeEndSeconds',
  'videoWidth',
  'videoHeight',
  'videoBitrate',
  'audioBitrate',
  'frameRate',
};

class CaptureAttempt {
  CaptureAttempt._(this.id, this.settings, this.startBudget, this.taskBudget);

  final String id;
  final Map<String, int> settings;
  final Duration startBudget;
  final Duration taskBudget;

  factory CaptureAttempt.fromJson(Map<String, dynamic> body) {
    final now = _time(body['serverTime']);
    final deadline = _time(body['taskDeadlineAt']);
    final startBy = _time(body['cameraStartDeadlineAt']);
    final settings = body['captureSettings'];
    if (body.length != 6 ||
        startBy.isAfter(deadline) ||
        settings is! _Json ||
        settings.length != _settings.length) {
      throw const FormatException('Invalid capture authorization.');
    }
    final values = <String, int>{};
    for (final key in _settings) {
      final value = settings[key];
      if (value is! int ||
          value < 1 ||
          (!key.endsWith('Bytes') && value > 0x7fffffff)) {
        throw const FormatException('Invalid capture settings.');
      }
      values[key] = value;
    }
    return CaptureAttempt._(
      _id(body['attemptId']),
      Map.unmodifiable(values),
      startBy.difference(now),
      deadline.difference(now),
    );
  }
}

enum CaptureAction {
  left('TURN_HEAD_LEFT', 'Turn your head left', 'Поверни голову влево'),
  right('TURN_HEAD_RIGHT', 'Turn your head right', 'Поверни голову вправо'),
  blink('BLINK_TWICE', 'Blink twice', 'Моргни два раза'),
  palm('RAISE_OPEN_PALM', 'Raise an open palm', 'Подними открытую ладонь');

  const CaptureAction(this.code, this.english, this.russian);
  final String code;
  final String english;
  final String russian;
  String label(String language) => language == 'ru' ? russian : english;
}

typedef CapturePrompt = ({String id, CaptureAction action});

typedef CaptureStatus = ({
  String state,
  String? submissionId,
  String? submissionStatus,
  bool authorizationBlocked,
  DateTime serverTime,
  DateTime deadline,
  DateTime? startedAt,
  DateTime? sealedAt,
  String? failure,
  int? lastPart,
});

bool _submissionMatches(_Json body) =>
    switch ((body['state'], body['submissionStatus'])) {
      ('UPLOAD_STARTED', 'UPLOADING' || 'VERIFYING') ||
      ('COMPLETED', 'UPLOADED') ||
      ('FAILED', 'FAILED') => true,
      _ => false,
    };

bool _validFailure(_Json body) => switch (body['failureCode']) {
  'CAMERA_START_FAILED' ||
  'CAMERA_INTERRUPTED' ||
  'MICROPHONE_INTERRUPTED' ||
  'APP_BACKGROUNDED' ||
  'SCREEN_LOCKED' ||
  'INSUFFICIENT_STORAGE' ||
  'DEVICE_OVERHEATED' ||
  'NETWORK_TIMEOUT' ||
  'CAPTURE_TIMEOUT' ||
  'ACTIVITY_TIMEOUT' ||
  'INITIAL_PROMPT_TIMEOUT' ||
  'COMMITMENT_CONFLICT' => body['sealedAt'] == null,
  'TASK_NOT_FOUND' ||
  'TASK_UNAVAILABLE' ||
  'INTEGRITY_CHECK_FAILED' ||
  'UPLOAD_DEADLINE_PASSED' => body['sealedAt'] != null,
  'TASK_DEADLINE_PASSED' => true,
  _ => false,
};

bool isTemporaryCaptureError(Object error) =>
    error is IdentityNetworkException ||
    error is TimeoutException ||
    error is IdentityApiException && (error.statusCode ?? 0) >= 500;

// A throttle is a temporary delivery failure, not a network outage.
// Creation, start and abort have separate replay rules.
bool canRetryDelivery(Object error) =>
    isTemporaryCaptureError(error) ||
    error is SessionRequestException &&
        error.result == SessionRestoreResult.temporarilyUnavailable ||
    error is IdentityApiException && error.statusCode == 429;

class CaptureBackoff {
  int _seconds = 1;

  Duration next(Object error) {
    final minimum = error is IdentityApiException
        ? error.retryAfterSeconds
        : null;
    final seconds = minimum != null && minimum > _seconds ? minimum : _seconds;
    _seconds = _seconds < 4 ? _seconds * 2 : 5;
    return Duration(seconds: seconds);
  }
}

class CaptureRequests {
  CaptureRequests(
    this.auth,
    this._api,
    this.taskId,
    this.device, {
    this.registration,
  }) : _generation = auth.sessionGeneration;

  static const _path = '/api/v1/video-proof/capture-attempts';
  static const _signatures = MethodChannel('fitness/capture_signature');
  final AuthRepository auth;
  final IdentityApiClient _api;
  final String taskId;
  final RegisteredDevice device;
  final RegistrationPreparation? registration;
  final int _generation;

  bool get current => auth.sessionGeneration == _generation;
  int get generation => _generation;

  Future<CaptureAttempt> create(String key, {void Function()? onSend}) async {
    final response = await _requestAttempt(key, onSend: onSend);
    if (response.status != 201 && response.status != 200) {
      throw const FormatException('Unexpected capture status.');
    }
    if (response.body['state'] != 'AUTHORIZED') {
      throw const RegistrationPreparationException(
        'This recording cannot be started again.',
      );
    }
    return CaptureAttempt.fromJson(response.body);
  }

  // A normal POST could create a recording after the user has left.
  Future<String?> findAuthorization(String key) async {
    final response = await _requestAttempt(key, replayOnly: true);
    if (response.status != 200) {
      throw const FormatException('Unexpected replay status.');
    }
    return response.body['state'] == 'AUTHORIZED'
        ? _id(response.body['attemptId'])
        : null;
  }

  Future<_Response> _requestAttempt(
    String key, {
    void Function()? onSend,
    bool replayOnly = false,
  }) async {
    auth.checkSession(_generation);
    try {
      return await auth.authenticatedRequest((token) {
        onSend?.call();
        return _api.postWithStatus(
          _path,
          data: {
            'taskId': taskId,
            'deviceId': device.deviceId,
            if (replayOnly) 'replayOnly': true,
          },
          headers: {'Authorization': 'Bearer $token', 'Idempotency-Key': key},
        );
      });
    } on IdentityApiException catch (error) {
      if (error.statusCode == 409 &&
              (error.code == 'device_registration_required' ||
                  error.code == 'device_revoked') ||
          error.statusCode == 404 && error.code == 'device_not_found') {
        await registration?.rejectDevice(
          device,
          revoked: error.code == 'device_revoked',
        );
      }
      rethrow;
    }
  }

  Future<Map<String, String>> captureIdentity([String? attemptId]) async {
    auth.checkSession(_generation);
    final owner = await auth.profileAccountId();
    auth.checkSession(_generation);
    return {
      'accountId': owner,
      'registrationChallengeId': device.registrationChallengeId,
      'deviceId': device.deviceId,
      'taskId': taskId,
      'attemptId': ?attemptId,
    };
  }

  // ECDSA signatures can differ for identical messages. Reuse the exact
  // signed request while recovering a lost FINAL response.
  ({String id, String signature})? _finalRequest;

  Future<String> _signature(
    String method,
    String attemptId,
    String? promptId,
    String? reason,
  ) async {
    final cached = _finalRequest;
    if (method == 'final-prompt' && cached?.id == attemptId) {
      return cached!.signature;
    }
    final identity = await captureIdentity(attemptId);
    final signature = await _signatures.invokeMethod<String>(method, {
      ...identity,
      'promptId': ?promptId,
      'reason': ?reason,
    });
    auth.checkSession(_generation);
    if (signature == null || signature.isEmpty) {
      throw PlatformException(code: 'key_unavailable');
    }
    if (method == 'final-prompt') {
      _finalRequest = (id: attemptId, signature: signature);
    }
    return signature;
  }

  Future<_Response> _signed(
    String method,
    String attemptId, {
    String? promptId,
    String? reason,
    bool Function()? canSend,
    CancelToken? cancelToken,
  }) async {
    final signature = await _signature(method, attemptId, promptId, reason);
    auth.checkSession(_generation);
    return auth.authenticatedRequest((token) {
      if (canSend != null && !canSend()) throw const CaptureStopped();
      final path = '$_path/$attemptId';
      final headers = {'Authorization': 'Bearer $token'};
      if (method == 'get') {
        final read = CancelToken();
        final timeout = Timer(const Duration(seconds: 3), read.cancel);
        return _api
            .getWithStatus(
              path,
              cancelToken: read,
              headers: {
                ...headers,
                'X-Device-Id': device.deviceId,
                'X-Device-Signature': signature,
              },
            )
            .whenComplete(timeout.cancel);
      }
      final suffix = promptId == null ? method : 'prompts/$promptId/complete';
      return _post(
        '$path/$suffix',
        headers: headers,
        data: {'signature': signature, 'reason': ?reason},
        cancelToken: cancelToken,
      );
    });
  }

  // Start the timeout after signing and authentication, including on token refresh.
  Future<_Response> _post(
    String path, {
    required Map<String, String> headers,
    required Map<String, dynamic> data,
    CancelToken? cancelToken,
    Duration timeoutAfter = const Duration(seconds: 3),
  }) async {
    final timeout = cancelToken == null
        ? null
        : Timer(timeoutAfter, cancelToken.cancel);
    try {
      return await _api.postWithStatus(
        path,
        headers: headers,
        data: data,
        cancelToken: cancelToken,
      );
    } finally {
      timeout?.cancel();
    }
  }

  _Json _checked(_Response response, String id) {
    final body = response.body;
    if (response.status != 200 || body['attemptId'] != id) {
      throw const FormatException('Mismatched capture response.');
    }
    _time(body['serverTime']);
    return body;
  }

  Future<CapturePrompt> start(String id, bool Function() canSend) async {
    final body = _checked(await _signed('start', id, canSend: canSend), id);
    final prompt = body['prompt'];
    if (body.length != 5 ||
        body['state'] != 'CAPTURING' ||
        prompt is! _Json ||
        prompt.length != 4 ||
        prompt['phase'] != 'INITIAL' ||
        _time(body['startedAt']) != _time(prompt['issuedAt'])) {
      throw const FormatException('Invalid INITIAL.');
    }
    return _prompt(prompt);
  }

  CapturePrompt _prompt(_Json prompt) {
    final action = CaptureAction.values
        .where((a) => a.code == prompt['action'])
        .firstOrNull;
    if (action == null) throw const FormatException('Unknown capture action.');
    return (id: _id(prompt['promptId']), action: action);
  }

  Future<void> complete(
    String id,
    String promptId,
    bool Function() canSend,
  ) async {
    final body = _checked(
      await _signed('complete', id, promptId: promptId, canSend: canSend),
      id,
    );
    if (body.length != 5 ||
        body['promptId'] != promptId ||
        body['phase'] != 'INITIAL') {
      throw const FormatException('Mismatched INITIAL confirmation.');
    }
    _time(body['completedAt']);
  }

  // Age is measured on one server clock, even when replaying a lost response.
  Future<({Duration age, String receivedAt})> commitPart(
    String id,
    Map<String, dynamic> description,
    CancelToken cancelToken,
    void Function() onSend,
  ) async {
    auth.checkSession(_generation);
    final response = await auth.authenticatedRequest((token) {
      onSend();
      return _post(
        '$_path/$id/commitments',
        headers: {'Authorization': 'Bearer $token'},
        data: description,
        cancelToken: cancelToken,
      );
    });
    final body = _checked(response, id);
    if (body.length != 4 ||
        body['partNumber'] is! int ||
        body['partNumber'] != description['partNumber']) {
      throw const FormatException('Mismatched commitment response.');
    }
    final age = _time(body['serverTime']).difference(_time(body['receivedAt']));
    if (age.isNegative) throw const FormatException('Invalid commitment time.');
    return (age: age, receivedAt: body['receivedAt'] as String);
  }

  Future<CapturePrompt> finalPrompt(
    String id,
    CancelToken cancelToken,
    bool Function() canSend,
  ) async {
    final body = _checked(
      await _signed(
        'final-prompt',
        id,
        canSend: canSend,
        cancelToken: cancelToken,
      ),
      id,
    );
    final prompt = body['prompt'];
    if (body.length != 4 ||
        body['state'] != 'CAPTURING' ||
        prompt is! _Json ||
        prompt.length != 4 ||
        prompt['phase'] != 'FINAL') {
      throw const FormatException('Invalid FINAL.');
    }
    _time(prompt['issuedAt']);
    return _prompt(prompt);
  }

  Future<String> finish(
    String id,
    Map<String, dynamic> saved,
    bool Function() canSend,
  ) async {
    // Platform channels return untyped nested maps. Keep the exact signed
    // values, converting only the map key types for JSON encoding.
    final manifest = Map<String, dynamic>.from(saved['manifest'] as Map);
    final parts = (manifest['parts'] as List)
        .map((part) => Map<String, dynamic>.from(part as Map))
        .toList();
    manifest['parts'] = parts;
    final key = _id(saved['key']);
    if (manifest['attemptId'] != id ||
        manifest['deviceId'] != device.deviceId ||
        saved['signature'] is! String ||
        (saved['signature'] as String).isEmpty) {
      throw const FormatException('Mismatched finish request.');
    }
    auth.checkSession(_generation);
    final elapsed = Stopwatch()..start();
    final response = await auth.authenticatedRequest((token) {
      if (!canSend()) throw const CaptureStopped();
      // Leave room for the server's 3 s authorization RPC and a status read.
      return _post(
        '$_path/$id/finish',
        cancelToken: CancelToken(),
        timeoutAfter: const Duration(seconds: 5),
        headers: {'Authorization': 'Bearer $token', 'Idempotency-Key': key},
        data: {'manifest': manifest, 'signature': saved['signature']},
      );
    });
    final body = response.body;
    if (response.status == 202 &&
        body.length == 3 &&
        body['attemptId'] == id &&
        body['state'] == 'SEALED') {
      _time(body['serverTime']);
      return 'SEALED';
    }
    _checked(response, id);
    if (body.length != 10 ||
        !_submissionMatches(body) ||
        body['maxPartsPerRequest'] is! int ||
        (body['maxPartsPerRequest'] as int) <= 0 ||
        body['totalParts'] is! int ||
        body['totalParts'] != parts.length ||
        body['totalBytes'] is! int ||
        body['totalBytes'] != manifest['totalBytes']) {
      throw const FormatException('Invalid finish response.');
    }
    _id(body['submissionId']);
    _time(body['uploadStartedAt']);
    final budget = _time(body['uploadDeadlineAt'])
        .difference(_time(body['serverTime']));
    if (body['state'] == 'UPLOAD_STARTED') {
      if (body['submissionStatus'] == 'UPLOADING' && budget > elapsed.elapsed) {
        await _startUpload(
          id,
          body['submissionId'],
          initial: {
            'maxPartsPerRequest': body['maxPartsPerRequest'],
            'totalParts': body['totalParts'],
          },
          remaining: () => budget - elapsed.elapsed,
        );
      } else {
        await recoverUpload(id, body['submissionId']);
      }
    }
    return body['submissionStatus'] as String;
  }

  // GET 11 gives us only the submission identity. The worker reads GET 14
  // for authoritative progress and deadlines, including VERIFYING.
  Future<void> recoverUpload(String id, String submission) =>
      _startUpload(id, submission);

  Future<void> _startUpload(
    String id,
    String submission, {
    Map<String, int>? initial,
    Duration Function()? remaining,
  }) async {
    final identity = await captureIdentity(id);
    auth.checkSession(_generation);
    await auth.authenticatedRequest(
      (token) => UploadChannel.start(
        initial == null ? 'recoverUpload' : 'enqueueUpload',
        {
          ...identity,
          'access': token,
          'baseUrl': AppConfig.apiBaseUrl,
          'submissionId': submission,
          ...?initial,
        },
        () => auth.checkSession(_generation),
        remaining: remaining,
      ),
    );
  }

  Future<CaptureStatus> status(String id) async {
    final body = _checked(await _signed('get', id), id);
    final state = switch (body['state']) {
      'AUTHORIZED' ||
      'CAPTURING' ||
      'SEALED' ||
      'UPLOAD_STARTED' ||
      'COMPLETED' ||
      'ABORTED' ||
      'FAILED' => body['state'] as String,
      _ => throw const FormatException('Invalid capture state.'),
    };
    final started = body['startedAt'];
    final sealed = body['sealedAt'];
    final last = body['lastAcceptedPartNumber'];
    final terminal =
        state == 'FAILED' || state == 'ABORTED' || state == 'COMPLETED';
    final submission =
        state == 'UPLOAD_STARTED' ||
        state == 'COMPLETED' ||
        body['failureCode'] == 'UPLOAD_DEADLINE_PASSED' ||
        body['failureCode'] == 'INTEGRITY_CHECK_FAILED';
    if (body['taskId'] != taskId ||
        !body.keys.toSet().containsAll({
          'startedAt',
          'sealedAt',
          'finishedAt',
          'lastAcceptedPartNumber',
        }) ||
        (last != null && (last is! int || last < -1)) ||
        (state == 'AUTHORIZED' && (started != null || last != null)) ||
        (state == 'CAPTURING' && started == null) ||
        (state != 'FAILED' &&
            (sealed != null) != (state == 'SEALED' || submission)) ||
        (sealed != null && (started == null || last is! int || last < 0)) ||
        (state == 'SEALED' && body['authorizationRecoveryBlocked'] is! bool) ||
        (state == 'FAILED'
            ? !_validFailure(body)
            : body.containsKey('failureCode')) ||
        body.length !=
            9 +
                (submission ? 3 : 0) +
                (state == 'FAILED' || state == 'SEALED' ? 1 : 0) ||
        terminal != (body['finishedAt'] != null)) {
      throw const FormatException('Invalid attempt status.');
    }
    if (terminal) _time(body['finishedAt']);
    if (submission) {
      if (!_submissionMatches(body) || sealed == null) {
        throw const FormatException('Invalid submission status.');
      }
      _id(body['submissionId']);
      _time(body['uploadDeadlineAt']);
    }
    return (
      state: state,
      submissionId: body['submissionId'] as String?,
      submissionStatus: body['submissionStatus'] as String?,
      authorizationBlocked: body['authorizationRecoveryBlocked'] == true,
      serverTime: _time(body['serverTime']),
      deadline: _time(body['taskDeadlineAt']),
      startedAt: started == null ? null : _time(started),
      sealedAt: sealed == null ? null : _time(sealed),
      failure: body['failureCode'] as String?,
      lastPart: last as int?,
    );
  }

  Future<void> abort(String id, String reason) async {
    final body = _checked(await _signed('abort', id, reason: reason), id);
    _time(body['finishedAt']);
    if (body['state'] == 'ABORTED' && body.length == 4) return;
    if (body['state'] == 'FAILED' &&
        body.length == 6 &&
        _validFailure(body) &&
        body.containsKey('sealedAt')) {
      if (body['sealedAt'] != null) _time(body['sealedAt']);
      return;
    }
    throw const FormatException('Invalid abort response.');
  }
}

class CaptureStopped implements Exception {
  const CaptureStopped();
}
