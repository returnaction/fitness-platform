import 'dart:async';

import 'package:dio/dio.dart' show CancelToken;
import 'package:flutter/services.dart';
import 'package:uuid/uuid.dart';

import '../../core/network/identity_api_client.dart';
import '../../core/network/identity_api_error.dart';
import '../auth/auth_repository.dart';
import 'registration_challenge.dart';
import 'registration_preparation.dart';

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

bool isTemporaryCaptureError(Object error) =>
    error is IdentityNetworkException ||
    error is TimeoutException ||
    error is IdentityApiException && (error.statusCode ?? 0) >= 500;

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
        return _api.getWithStatus(
          path,
          headers: {
            ...headers,
            'X-Device-Id': device.deviceId,
            'X-Device-Signature': signature,
          },
        );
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

  // Only commitments and FINAL use a short per-send timeout. Start it after
  // signing and authentication, including on a resend after a token refresh.
  Future<_Response> _post(
    String path, {
    required Map<String, String> headers,
    required Map<String, dynamic> data,
    CancelToken? cancelToken,
  }) async {
    final timeout = cancelToken == null
        ? null
        : Timer(const Duration(seconds: 3), cancelToken.cancel);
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
  Future<Duration> commitPart(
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
    return age;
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

  Future<String> state(String id) async {
    final body = _checked(await _signed('get', id), id);
    if (body['taskId'] != taskId) {
      throw const FormatException('Mismatched task.');
    }
    _time(body['taskDeadlineAt']);
    return switch (body['state']) {
      'AUTHORIZED' ||
      'CAPTURING' ||
      'SEALED' ||
      'UPLOAD_STARTED' ||
      'COMPLETED' ||
      'ABORTED' ||
      'FAILED' => body['state'] as String,
      _ => throw const FormatException('Invalid capture state.'),
    };
  }

  Future<void> abort(String id, String reason) async {
    final body = _checked(await _signed('abort', id, reason: reason), id);
    _time(body['finishedAt']);
    if (body['state'] != 'ABORTED' &&
        (body['state'] != 'FAILED' ||
            body['failureCode'] is! String ||
            !body.containsKey('sealedAt'))) {
      throw const FormatException('Invalid abort response.');
    }
  }
}

class CaptureStopped implements Exception {
  const CaptureStopped();
}
