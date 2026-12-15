import 'package:flutter/services.dart';

// Keep native owner changes ordered even if a platform call hasn't returned
// when the session is invalidated. Never hold the token queue across the call.
class UploadChannel {
  static const parts = MethodChannel('fitness/capture_parts');
  static Future<void>? _pending;

  static Future<void> _run(Future<void> Function() action) {
    final previous = _pending;
    final operation = previous == null
        ? action()
        : previous.then((_) => action());
    final done = operation.then<void>((_) {}, onError: (_, _) {});
    _pending = done;
    return operation.whenComplete(() {
      if (_pending == done) _pending = null;
    });
  }

  static Future<void> start(
    String method,
    Map<String, Object> arguments,
    void Function() checkSession, {
    Duration Function()? remaining,
  }) => _run(() async {
    checkSession();
    if (remaining != null) {
      final ms = remaining().inMilliseconds;
      if (ms <= 0) return;
      arguments['remainingMs'] = ms;
    }
    await parts.invokeMethod<void>(method, arguments);
  });

  static Future<void> pause() => _run(() async {
    try {
      await parts.invokeMethod<void>('pauseUploads');
    } on MissingPluginException {
      // No native worker on this platform.
    }
  });
}
