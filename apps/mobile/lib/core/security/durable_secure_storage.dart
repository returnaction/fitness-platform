import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import 'token_storage.dart';

/// Confirms encrypted writes before an operation can depend on them.
class DurableSecureStorage implements SecureValueStore {
  DurableSecureStorage(
    this._storage, {
    Future<void> Function()? flush,
    bool verifyFirstRead = false,
  }) : _flush = flush ?? _flushAndroid,
       _needsFlush = verifyFirstRead;

  static const _channel = MethodChannel('fitness/profile_storage');
  final SecureValueStore _storage;
  final Future<void> Function() _flush;
  bool _needsFlush;

  static Future<void> _flushAndroid() async {
    if (kIsWeb || defaultTargetPlatform != TargetPlatform.android) return;
    await confirm('flush');
  }

  static Future<void> confirm(String method) async {
    if (await _channel.invokeMethod<bool>(method) != true) {
      throw PlatformException(code: 'storage_flush_failed');
    }
  }

  @override
  Future<String?> read(String key) async {
    final value = await _storage.read(key);
    // SharedPreferences may still expose a change whose commit failed, even
    // to a new Flutter engine in the same process. One commit covers the file.
    if (_needsFlush) await _confirmChanges();
    return value;
  }

  @override
  Future<void> write(String key, String value) async {
    _needsFlush = true;
    await _storage.write(key, value);
    await _confirmChanges();
  }

  @override
  Future<void> delete(String key) async {
    _needsFlush = true;
    await _storage.delete(key);
    await _confirmChanges();
  }

  Future<void> _confirmChanges() async {
    await _flush();
    _needsFlush = false;
  }
}
