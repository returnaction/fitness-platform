import 'dart:convert';
import 'dart:typed_data';

import 'package:uuid/uuid.dart';

class RegistrationChallenge {
  RegistrationChallenge._(this.id, this.bytes, this.expiresAt);

  final String id;
  final Uint8List bytes;
  final DateTime expiresAt;

  factory RegistrationChallenge.fromJson(Map<String, dynamic> json) {
    final id = json['registrationChallengeId'];
    final challenge = json['challenge'];
    final expiry = json['expiresAt'];
    if (json.length != 3 ||
        id is! String ||
        !Uuid.isValidUUID(fromString: id) ||
        challenge is! String ||
        expiry is! String) {
      throw const FormatException('Invalid registration challenge.');
    }
    return RegistrationChallenge._(
      id,
      _decode(challenge),
      _parseExpiry(expiry),
    );
  }

  static Uint8List _decode(String encoded) {
    if (encoded.length != 43) {
      throw const FormatException('Expected 32 bytes in unpadded Base64URL.');
    }
    // Ошибка декодирования может содержать исходное значение.
    final Uint8List bytes;
    try {
      bytes = base64Url.decode(base64Url.normalize(encoded));
    } on FormatException {
      throw const FormatException('Invalid challenge encoding.');
    }
    if (bytes.length != 32 ||
        base64Url.encode(bytes).replaceAll('=', '') != encoded) {
      throw const FormatException('Expected 32 bytes in unpadded Base64URL.');
    }
    return bytes;
  }

  static DateTime _parseExpiry(String value) {
    // DateTime автоматически переносит 31 февраля на март.
    final parsed = DateTime.tryParse(value);
    if (parsed == null ||
        !RegExp(r'^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?Z$')
            .hasMatch(value) ||
        !parsed.toIso8601String().startsWith(value.substring(0, 19))) {
      throw const FormatException('Invalid challenge expiry.');
    }
    return parsed;
  }
}
