import 'package:uuid/uuid.dart';

import '../../core/network/identity_api_client.dart';
import '../../core/network/identity_api_error.dart';
import 'registration_challenge.dart';
import 'registration_store.dart';

/// Один ключ повтора на выдачу и общий Retry-After для обеих команд сессии.
class RegistrationRequests {
  RegistrationRequests(this._api, {this._now = DateTime.now});

  final IdentityApiClient _api;
  final DateTime Function() _now;
  String? _key;
  DateTime? _retryAt;

  void nextChallenge() => _key = null;

  Future<RegistrationChallenge> fetch(String token) async {
    final key = _key ??= const Uuid().v4();
    try {
      final response = await _post(
        token,
        '/api/v1/video-proof/devices/registration-challenges',
        idempotencyKey: key,
      );
      return RegistrationChallenge.fromJson(response);
    } on IdentityApiException catch (error) {
      if (error.statusCode == 410 &&
          error.code == 'registration_challenge_expired' &&
          key == _key) {
        nextChallenge();
      }
      rethrow;
    }
  }

  Future<RegisteredDevice> register(
    String token,
    PreparedRegistration command,
  ) async {
    final response = await _post(
      token,
      '/api/v1/video-proof/devices',
      data: command.toJson(),
    );
    return RegisteredDevice.fromResponse(
      command.registrationChallengeId,
      response,
    );
  }

  Future<Map<String, dynamic>> _post(
    String token,
    String path, {
    String? idempotencyKey,
    Object? data,
  }) async {
    final wait = _retryAt?.difference(_now());
    if (wait != null && wait > Duration.zero) {
      final seconds = (wait.inMicroseconds / Duration.microsecondsPerSecond)
          .ceil();
      throw RegistrationPreparationException('Try again in $seconds seconds.');
    }
    try {
      final response = await _api.postWithStatus(
        path,
        data: data,
        headers: {
          'Authorization': 'Bearer $token',
          'Idempotency-Key': ?idempotencyKey,
        },
      );
      if (response.status != 200 && response.status != 201) {
        throw const FormatException('Unexpected registration status.');
      }
      return response.body;
    } on IdentityApiException catch (error) {
      final seconds = error.retryAfterSeconds;
      if (error.statusCode == 429 && seconds != null && seconds > 0) {
        _retryAt = _now().add(Duration(seconds: seconds));
      }
      rethrow;
    }
  }
}
