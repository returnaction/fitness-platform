import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:uuid/uuid.dart';

import '../../core/network/identity_api_client.dart';
import '../../core/network/identity_api_error.dart';
import '../auth/auth_controller.dart';
import '../auth/auth_repository.dart';
import 'registration_challenge.dart';

/// Живёт в контейнере приложения, поэтому закрытие экрана не сбрасывает повтор и Retry-After.
final deviceRegistrationsProvider = Provider<DeviceRegistrations>((ref) {
  final registrations = DeviceRegistrations._(
    ref.watch(identityApiClientProvider),
    ref.watch(authRepositoryProvider),
  );
  ref.onDispose(registrations._dispose);
  return registrations;
});

class DeviceRegistrations {
  DeviceRegistrations._(this._api, this._auth);

  final AuthApiClient _api;
  final AuthRepository _auth;
  RegistrationPreparation? _current;

  RegistrationPreparation get current {
    final previous = _current;
    if (previous != null && previous._generation == _auth.sessionGeneration) {
      if (!previous._cancelled) return previous;
      // Отмена ожидания не отменяет выдачу на сервере.
      return _current = RegistrationPreparation._(_auth, previous._request);
    }
    return _current = RegistrationPreparation._(_auth, _ChallengeRequest(_api));
  }

  void _dispose() => _current?.cancel();
}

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

class RegistrationPreparation {
  RegistrationPreparation._(this._auth, this._request)
    : _generation = _auth.sessionGeneration;

  static const _channel = MethodChannel('fitness/device_registration');
  final AuthRepository _auth;
  final _ChallengeRequest _request;
  final int _generation;
  Future<PreparedRegistration>? _pending;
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
      final owner = await _auth.profileAccountId();
      _checkSession();
      final challenge = await _auth.authenticatedRequest((token) {
        _checkSession();
        return _request.fetch(token);
      });
      _checkSession();
      _checkExpiry(challenge);
      final proof = await _prepareDeviceKey(owner, challenge);
      _checkExpiry(challenge);
      return proof;
    } finally {
      // Не отдаём другому аккаунту ни ответ, ни ошибку предыдущей сессии.
      _checkSession();
    }
  }

  Future<PreparedRegistration> _prepareDeviceKey(
    String owner,
    RegistrationChallenge challenge,
  ) async {
    final Object? proof;
    try {
      proof = await _channel.invokeMethod<Object>('prepare', {
        'accountId': owner,
        'registrationChallengeId': challenge.id,
        'challenge': challenge.bytes,
        'expiresAt': challenge.expiresAt.millisecondsSinceEpoch,
      });
    } on PlatformException catch (error) {
      if (error.code == 'challenge_expired') throw _expired;
      throw _unavailable;
    }
    if (proof
        case {'certificateChain': List chain, 'signature': String signature}
        when chain.isNotEmpty &&
            chain.length <= 10 &&
            chain.every((item) => item is String && item.isNotEmpty) &&
            signature.isNotEmpty) {
      return PreparedRegistration._(
        challenge.id,
        List<String>.unmodifiable(chain),
        signature,
      );
    }
    throw _unavailable;
  }

  void _checkSession() {
    _auth.checkSession(_generation);
    if (_cancelled) {
      throw const RegistrationPreparationException('Preparation cancelled.');
    }
  }

  void _checkExpiry(RegistrationChallenge challenge) {
    if (!DateTime.now().isBefore(challenge.expiresAt)) throw _expired;
  }

  static const _expired = RegistrationPreparationException(
    'Challenge expired. Check your device clock and try again.',
  );

  static const _unavailable = RegistrationPreparationException(
    'Could not use the device key. Try again.',
  );
}

/// Один ключ повтора на выдачу. Локальные часы телефона могут спешить,
/// поэтому только ответ 410 от сервера разрешает начать новую выдачу.
class _ChallengeRequest {
  _ChallengeRequest(this._api);

  final AuthApiClient _api;
  String _key = const Uuid().v4();
  DateTime? _retryAt;

  Future<RegistrationChallenge> fetch(String token) async {
    final wait = _retryAt?.difference(DateTime.now());
    if (wait != null && wait > Duration.zero) {
      final seconds = (wait.inMicroseconds / Duration.microsecondsPerSecond)
          .ceil();
      throw RegistrationPreparationException('Try again in $seconds seconds.');
    }
    final key = _key;
    try {
      final response = await _api.post(
        '/api/v1/video-proof/devices/registration-challenges',
        headers: {'Authorization': 'Bearer $token', 'Idempotency-Key': key},
      );
      return RegistrationChallenge.fromJson(response);
    } on IdentityApiException catch (error) {
      if (error.statusCode == 410 && key == _key) _key = const Uuid().v4();
      final seconds = error.retryAfterSeconds;
      if (error.statusCode == 429 && seconds != null && seconds > 0) {
        _retryAt = DateTime.now().add(Duration(seconds: seconds));
      }
      rethrow;
    }
  }
}
