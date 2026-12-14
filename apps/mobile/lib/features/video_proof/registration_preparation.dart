import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:uuid/uuid.dart';

import '../../core/network/identity_api_client.dart';
import '../../core/network/identity_api_error.dart';
import '../auth/auth_controller.dart';
import '../auth/auth_repository.dart';
import 'registration_challenge.dart';
import 'registration_store.dart';

export 'registration_store.dart'
    show
        PreparedRegistration,
        RegisteredDevice,
        RegistrationPreparationException,
        registrationStorageProvider;

/// Живёт в контейнере приложения, поэтому закрытие экрана не сбрасывает повтор и Retry-After.
final deviceRegistrationsProvider = Provider<DeviceRegistrations>((ref) {
  final registrations = DeviceRegistrations._(
    ref.watch(identityApiClientProvider),
    ref.watch(authRepositoryProvider),
    RegistrationStore(ref.watch(registrationStorageProvider)),
  );
  ref.onDispose(registrations._dispose);
  return registrations;
});

class DeviceRegistrations {
  DeviceRegistrations._(this._api, this._auth, this._store);

  final IdentityApiClient _api;
  final AuthRepository _auth;
  final RegistrationStore _store;
  RegistrationPreparation? _current;

  RegistrationPreparation get current {
    final previous = _current;
    if (previous != null && previous._generation == _auth.sessionGeneration) {
      if (!previous._cancelled) return previous;
      // Отмена ожидания не отменяет выдачу на сервере.
      return _current = RegistrationPreparation._(
        _auth,
        _store,
        previous._request,
      );
    }
    return _current = RegistrationPreparation._(
      _auth,
      _store,
      _RegistrationRequests(_api),
    );
  }

  void _dispose() => _current?.cancel();
}

class RegistrationPreparation {
  RegistrationPreparation._(this._auth, this._store, this._request)
    : _generation = _auth.sessionGeneration;

  static const _channel = MethodChannel('fitness/device_registration');
  final AuthRepository _auth;
  final RegistrationStore _store;
  final _RegistrationRequests _request;
  final int _generation;
  Future<PreparedRegistration>? _pending;
  Future<RegisteredDevice>? _registration;
  bool _cancelled = false;

  void cancel() => _cancelled = true;

  Future<RegisteredDevice> ensureRegistered() => _registration ??=
      _ensureRegistered().whenComplete(() => _registration = null);

  Future<RegisteredDevice> _ensureRegistered() async {
    _checkSession();
    try {
      final owner = await _auth.profileAccountId();
      _checkSession();
      final saved = await _store.read(owner);
      _checkSession();
      if (saved == null) return await _register(owner);
      if (saved is RevokedRegistration) {
        throw RegistrationPreparationException.revoked;
      }
      if (!await _hasKey(owner, saved.registrationChallengeId)) {
        await _discard(owner);
        return await _register(owner);
      }
      if (saved is RegisteredDevice) return saved;
      return await _register(owner, saved as PreparedRegistration);
    } finally {
      _checkSession();
    }
  }

  Future<void> _discard(String owner) async {
    _checkSession();
    // Удаление может стать видимым в памяти ещё до подтверждения записи на диск.
    _request.nextChallenge();
    await _store.discard(owner);
    _checkSession();
  }

  Future<RegisteredDevice> _register(
    String owner, [
    PreparedRegistration? pending,
  ]) async {
    // Потерянный ответ восстанавливается исходной подписью независимо от expiresAt.
    var command = pending;
    try {
      command ??= await _newCommand(owner);
      return await _submit(owner, command);
    } on IdentityApiException catch (error) {
      final expired =
          error.statusCode == 410 &&
          error.code == 'registration_challenge_expired';
      if (command == null) {
        // Выдача уже сменила Idempotency-Key после 410.
        if (!expired) rethrow;
      } else {
        final removed =
            error.statusCode == 404 &&
            error.code == 'registration_challenge_not_found';
        final required =
            error.statusCode == 409 &&
            error.code == 'device_registration_required';
        if (!expired && !removed && !required) rethrow;
        await _discard(owner);
      }
      return _submit(owner, await _newCommand(owner));
    }
  }

  Future<PreparedRegistration> _newCommand(String owner) async {
    final command = await _prepareOnce(owner);
    _checkSession();
    await _store.save(owner, command);
    return command;
  }

  Future<RegisteredDevice> _submit(
    String owner,
    PreparedRegistration command,
  ) async {
    _checkSession();
    final RegisteredDevice device;
    try {
      device = await _auth.authenticatedRequest((token) {
        _checkSession();
        return _request.register(token, command);
      });
    } on IdentityApiException catch (error) {
      if (error.statusCode == 409 && error.code == 'device_revoked') {
        _checkSession();
        await _store.save(
          owner,
          RevokedRegistration(command.registrationChallengeId),
        );
      }
      rethrow;
    }
    _checkSession();
    _request.nextChallenge();
    await _store.save(owner, device);
    return device;
  }

  Future<PreparedRegistration> prepare() => _prepareOnce(null);

  Future<PreparedRegistration> _prepareOnce(String? owner) =>
      _pending ??= _prepare(owner).whenComplete(() => _pending = null);

  Future<bool> hasKey(String registrationChallengeId) async {
    _checkSession();
    try {
      return await _hasKey(
        await _auth.profileAccountId(),
        registrationChallengeId,
      );
    } finally {
      _checkSession();
    }
  }

  Future<bool> _hasKey(String owner, String registrationChallengeId) async {
    _checkSession();
    try {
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

  Future<PreparedRegistration> _prepare(String? owner) async {
    _checkSession();
    try {
      owner ??= await _auth.profileAccountId();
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
    try {
      final proof = await _channel.invokeMethod<Object>('prepare', {
        'accountId': owner,
        'registrationChallengeId': challenge.id,
        'challenge': challenge.bytes,
        'expiresAt': challenge.expiresAt.millisecondsSinceEpoch,
      });
      return PreparedRegistration.fromProof(challenge.id, proof);
    } on FormatException {
      throw _unavailable;
    } on PlatformException catch (error) {
      if (error.code == 'challenge_expired') throw _expired;
      throw _unavailable;
    }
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

/// Один ключ повтора на выдачу и общий Retry-After для обеих команд сессии.
class _RegistrationRequests {
  _RegistrationRequests(this._api);

  final IdentityApiClient _api;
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
      if (error.statusCode == 410 && key == _key) nextChallenge();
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
    final wait = _retryAt?.difference(DateTime.now());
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
        _retryAt = DateTime.now().add(Duration(seconds: seconds));
      }
      rethrow;
    }
  }
}
