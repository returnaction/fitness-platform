import 'dart:convert';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:uuid/uuid.dart';

import '../../core/security/durable_secure_storage.dart';
import '../../core/security/token_storage.dart';
import '../auth/session_operation_coordinator.dart';
import 'registration_challenge.dart';

final registrationStorageProvider = Provider<SecureValueStore>((ref) {
  const storage = FlutterSecureStorage(
    aOptions: AndroidOptions(
      storageNamespace: 'fitness_registration_v1',
      resetOnError: false,
    ),
  );
  return DurableSecureStorage(
    FlutterSecureValueStore(storage),
    flush: () => DurableSecureStorage.confirm('flushRegistration'),
    verifyFirstRead: true,
  );
});

class RegistrationPreparationException implements Exception {
  const RegistrationPreparationException(this.message);

  static const revoked = RegistrationPreparationException(
    'This device registration was revoked.',
  );

  final String message;
}

sealed class DeviceRegistration {
  const DeviceRegistration(this.registrationChallengeId);

  final String registrationChallengeId;

  Map<String, Object> toJson();

  static DeviceRegistration decode(String raw) {
    final json = jsonDecode(raw);
    if (json is Map && _uuid(json['registrationChallengeId'])) {
      final id = json['registrationChallengeId'] as String;
      if (json.length == 2 && json['status'] == 'REVOKED') {
        return RevokedRegistration(id);
      }
      if (json.length == 2 && _uuid(json['deviceId'])) {
        return RegisteredDevice._(id, json['deviceId']);
      }
      if (json.length == 3) return PreparedRegistration.fromProof(id, json);
    }
    throw const FormatException('Invalid stored registration.');
  }
}

bool _uuid(Object? value) =>
    value is String && Uuid.isValidUUID(fromString: value);

// A later 404 after challenge cleanup must not override a known revocation.
final class RevokedRegistration extends DeviceRegistration {
  const RevokedRegistration(super.registrationChallengeId);

  @override
  Map<String, Object> toJson() => {
    'registrationChallengeId': registrationChallengeId,
    'status': 'REVOKED',
  };
}

final class PreparedRegistration extends DeviceRegistration {
  const PreparedRegistration._(
    super.registrationChallengeId,
    this.certificateChain,
    this.signature,
  );

  factory PreparedRegistration.fromProof(String id, Object? proof) {
    if (proof
        case {'certificateChain': List chain, 'signature': String signature}
        when chain.isNotEmpty &&
            chain.length <= 10 &&
            chain.every((item) => item is String && item.isNotEmpty) &&
            signature.isNotEmpty) {
      return PreparedRegistration._(
        id,
        List<String>.unmodifiable(chain),
        signature,
      );
    }
    throw const FormatException('Invalid device proof.');
  }

  final List<String> certificateChain;
  final String signature;

  @override
  Map<String, Object> toJson() => {
    'registrationChallengeId': registrationChallengeId,
    'certificateChain': certificateChain,
    'signature': signature,
  };
}

final class RegisteredDevice extends DeviceRegistration {
  const RegisteredDevice._(super.registrationChallengeId, this.deviceId);

  // Decrypted attempt metadata may refer to a now-revoked device. Only use it for signed status reads.
  factory RegisteredDevice.forStatus(String challenge, String device) =>
      RegisteredDevice._(challenge, device);

  factory RegisteredDevice.fromResponse(String id, Map<String, dynamic> body) {
    if (body.length != 3 ||
        !_uuid(body['deviceId']) ||
        body['status'] != 'ACTIVE' ||
        body['registeredAt'] is! String) {
      throw const FormatException('Invalid device registration response.');
    }
    parseVideoProofInstant(body['registeredAt']);
    return RegisteredDevice._(id, body['deviceId']);
  }

  final String deviceId;

  @override
  Map<String, Object> toJson() => {
    'registrationChallengeId': registrationChallengeId,
    'deviceId': deviceId,
  };
}

class RegistrationStore {
  RegistrationStore(this._storage);

  final SecureValueStore _storage;
  // При повторном входе новое чтение ждёт завершения предыдущей записи.
  final _queue = SessionOperationCoordinator();

  Future<DeviceRegistration?> read(String owner) => _run(owner, (key) async {
    final raw = await _storage.read(key);
    return raw == null ? null : DeviceRegistration.decode(raw);
  });

  Future<void> save(String owner, DeviceRegistration value) =>
      _run(owner, (key) => _storage.write(key, jsonEncode(value.toJson())));

  Future<void> discard(String owner) => _run(owner, _storage.delete);

  // A delayed rejection of the LOCAL key must not discard a newer registration.
  Future<void> reject(
    String owner,
    RegisteredDevice device, {
    required bool revoked,
  }) => _run(owner, (key) async {
    final raw = await _storage.read(key);
    if (raw == null) return;
    final current = DeviceRegistration.decode(raw);
    if (current is! RegisteredDevice ||
        current.deviceId != device.deviceId ||
        current.registrationChallengeId != device.registrationChallengeId) {
      return;
    }
    if (revoked) {
      await _storage.write(
        key,
        jsonEncode(
          RevokedRegistration(device.registrationChallengeId).toJson(),
        ),
      );
    } else {
      await _storage.delete(key);
    }
  });

  Future<T> _run<T>(String owner, Future<T> Function(String) action) =>
      _queue.run(() async {
        // Android-плагин при сбое журналирует имя записи. Не передаём ему accountId.
        final key = const Uuid().v5(
          Namespace.url.value,
          'fitness:registration:$owner',
        );
        try {
          return await action(key);
        } catch (_) {
          throw const RegistrationPreparationException(
            'Could not access device registration storage. Try again.',
          );
        }
      });
}
