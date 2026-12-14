import 'dart:convert';

import 'package:flutter/services.dart';
import 'package:uuid/uuid.dart';

import '../../core/network/identity_api_client.dart';
import '../../core/network/identity_api_error.dart';
import '../auth/auth_repository.dart';

class PreparedRegistration {
  const PreparedRegistration._(
    this.registrationChallengeId,
    this.certificateChain,
    this.signature,
  );

  final String registrationChallengeId;
  final List<String> certificateChain;
  final String signature;

  Map<String, Object> toJson() => {
    'registrationChallengeId': registrationChallengeId,
    'certificateChain': certificateChain,
    'signature': signature,
  };
}

class RegistrationPreparationException implements Exception {
  const RegistrationPreparationException(this.message);

  final String message;
}

/// Один экземпляр на попытку регистрации. Повторы используют тот же ключ
/// идемпотентности до ответа 410, включая повтор после потери ответа.
class RegistrationPreparation {
  RegistrationPreparation(this._api, this._auth)
    : _generation = _auth.sessionGeneration;

  static const _channel = MethodChannel('fitness/device_registration');
  final AuthApiClient _api;
  final AuthRepository _auth;
  final int _generation;
  String _requestKey = const Uuid().v4();
  Future<PreparedRegistration>? _pending;
  DateTime? _retryAt;
  bool _cancelled = false;

  void cancel() => _cancelled = true;

  Future<PreparedRegistration> prepare() =>
      _pending ??= _prepare().whenComplete(() => _pending = null);

  Future<bool> hasKey(String registrationChallengeId) async {
    _checkSession();
    try {
      final owner = await _auth.profileAccountId();
      _checkSession();
      final exists = await _channel.invokeMethod<Object>('hasKey', {
        'accountId': owner,
        'registrationChallengeId': registrationChallengeId,
      });
      if (exists is! bool) throw _unavailable;
      return exists;
    } on PlatformException {
      throw _unavailable;
    } finally {
      _checkSession();
    }
  }

  Future<PreparedRegistration> _prepare() async {
    _checkSession();
    try {
      final retryAt = _retryAt;
      if (retryAt != null && DateTime.now().isBefore(retryAt)) {
        throw RegistrationPreparationException(
          'Try again in ${retryAt.difference(DateTime.now()).inSeconds + 1} seconds.',
        );
      }
      final owner = await _auth.profileAccountId();
      _checkSession();
      final response = await _auth.authenticatedRequest((token) {
        _checkSession();
        return _api.post(
          '/api/v1/video-proof/devices/registration-challenges',
          headers: {
            'Authorization': 'Bearer $token',
            'Idempotency-Key': _requestKey,
          },
        );
      });
      _checkSession();
      final id = response['registrationChallengeId'];
      final encoded = response['challenge'];
      final expiry = response['expiresAt'];
      if (response.length != 3 ||
          id is! String ||
          !Uuid.isValidUUID(fromString: id) ||
          encoded is! String ||
          !RegExp(r'^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$').hasMatch(encoded) ||
          expiry is! String ||
          !RegExp(r'^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?Z$')
              .hasMatch(expiry)) {
        throw const FormatException('Invalid registration challenge.');
      }
      final expiresAt = DateTime.tryParse(expiry);
      if (expiresAt == null ||
          !expiresAt.toIso8601String().startsWith(expiry.substring(0, 19))) {
        throw const FormatException('Invalid challenge expiry.');
      }
      _checkExpiry(expiresAt);
      final proof = await _channel.invokeMethod<Object>('prepare', {
        'accountId': owner,
        'registrationChallengeId': id,
        'challenge': base64Url.decode('$encoded='),
        'expiresAt': expiresAt.millisecondsSinceEpoch,
      });
      _checkSession();
      _checkExpiry(expiresAt);
      if (proof case {
        'certificateChain': List chain,
        'signature': String signature,
      }) {
        if (chain.isNotEmpty &&
            chain.length <= 10 &&
            chain.every((item) => item is String && item.isNotEmpty) &&
            signature.isNotEmpty) {
          return PreparedRegistration._(
            id,
            List<String>.unmodifiable(chain),
            signature,
          );
        }
      }
      throw _unavailable;
    } on IdentityApiException catch (error) {
      if (error.statusCode == 410) _requestKey = const Uuid().v4();
      final seconds = error.retryAfterSeconds;
      if (error.statusCode == 429 && seconds != null && seconds > 0) {
        _retryAt = DateTime.now().add(Duration(seconds: seconds));
      }
      rethrow;
    } on PlatformException catch (error) {
      if (error.code == 'challenge_expired') _expired();
      throw _unavailable;
    } finally {
      _checkSession();
    }
  }

  void _checkSession() {
    _auth.checkSession(_generation);
    if (_cancelled) {
      throw const RegistrationPreparationException('Preparation cancelled.');
    }
  }

  void _checkExpiry(DateTime expiresAt) {
    if (!DateTime.now().isBefore(expiresAt)) _expired();
  }

  Never _expired() {
    // Часы телефона могут спешить. Только серверный 410 требует новой выдачи.
    throw const RegistrationPreparationException(
      'Challenge expired. Check your device clock and try again.',
    );
  }

  static const _unavailable = RegistrationPreparationException(
    'Could not use the device key. Try again.',
  );
}
