import 'dart:convert';

class SessionTokens {
  const SessionTokens({required this.accessToken, required this.refreshToken});

  final String accessToken;
  final String refreshToken;

  // Navigation hint only. The Gateway and services authorize every operation.
  bool get isModerator {
    final parts = accessToken.split('.');
    if (parts.length != 3 || parts.any((part) => part.isEmpty)) return false;
    try {
      final bytes = base64Url.decode(base64Url.normalize(parts[1]));
      final payload = jsonDecode(utf8.decode(bytes));
      final roles = payload is Map ? payload['roles'] : null;
      return roles is List &&
          roles.every((role) => role is String) &&
          roles.contains('MODERATOR');
    } on FormatException {
      return false;
    }
  }

  Map<String, String> toJson() => {
    'accessToken': accessToken,
    'refreshToken': refreshToken,
  };

  factory SessionTokens.fromJson(Map<String, dynamic> json) {
    final accessToken = json['accessToken'];
    final refreshToken = json['refreshToken'];
    if (accessToken is! String ||
        accessToken.isEmpty ||
        refreshToken is! String ||
        refreshToken.isEmpty) {
      throw const FormatException(
        'Identity response is missing session tokens.',
      );
    }
    return SessionTokens(accessToken: accessToken, refreshToken: refreshToken);
  }
}
