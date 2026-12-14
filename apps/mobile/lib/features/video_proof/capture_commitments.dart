import 'dart:async';

import 'package:dio/dio.dart' show CancelToken;
import 'package:flutter/services.dart';

import '../../core/network/identity_api_error.dart';
import 'capture_requests.dart';

// Android owns the durable queue, signed requests and encrypted video.
// Flutter only drains descriptions, with one outstanding POST per attempt.
class CaptureCommitments {
  CaptureCommitments({
    required this.api,
    required this.identity,
    required this.maxAge,
    required this.now,
    required this.active,
    required this.onFailure,
    required this.onFinal,
  });

  static const channel = MethodChannel('fitness/capture_parts');
  final CaptureRequests api;
  final Map<String, String> identity;
  final Duration maxAge;
  final Duration Function() now;
  final bool Function() active;
  final void Function(Object) onFailure;
  final void Function(CapturePrompt) onFinal;
  String get _id => identity['attemptId']!;

  Duration? lastAcceptedAt;
  bool _sending = false;
  bool _ready = false;
  Timer? _retry;
  CancelToken? _inFlight;
  int _retrySeconds = 1;

  bool _disconnected = false;
  bool _networkUnavailable = false;
  int _outage = 0;
  int _mustExceed = -1;
  int _accepted = -2;
  bool _waitingForFinal = false;
  bool _requestingFinal = false;
  bool _sentFinal = false;
  Timer? _finalRetry;

  void dispose() {
    _inFlight?.cancel();
    _retry?.cancel();
    _finalRetry?.cancel();
  }

  void partReady() {
    _ready = true;
    if (!_sending && _retry == null) unawaited(_drain());
  }

  Future<void> _drain() async {
    _sending = true;
    try {
      while (active()) {
        _ready = false;
        final part = await channel.invokeMapMethod<String, dynamic>(
          'nextPart',
          identity,
        );
        if (!active()) return;
        // partReady may race the native read of an empty queue.
        if (part == null) {
          if (_ready) continue;
          return;
        }
        await _send(part);
      }
    } catch (error) {
      if (!active()) return;
      if (!isTemporaryCaptureError(error)) {
        onFailure(error);
        return;
      }
      connectionLost();
      _retry = Timer(Duration(seconds: _retrySeconds), () {
        _retry = null;
        partReady();
      });
      _retrySeconds = _retrySeconds < 4 ? _retrySeconds * 2 : 5;
    } finally {
      _sending = false;
    }
  }

  Future<void> _send(Map<String, dynamic> part) async {
    final number = part['partNumber'] as int;
    late Duration sentAt;
    late int sentDuring;
    final Duration age;
    final token = CancelToken();
    _inFlight = token;
    Timer? timeout;
    try {
      age = await api.commitPart(_id, part, token, () {
        if (!active()) throw const CaptureStopped();
        // Cancel the actual HTTP request before retrying. The controller
        // cancels it earlier if any recording deadline is reached.
        timeout ??= Timer(const Duration(seconds: 3), token.cancel);
        sentAt = now();
        sentDuring = _outage;
      });
    } on IdentityApiException catch (error) {
      final missing = error.expectedPartNumber;
      if (error.statusCode != 409 ||
          error.code != 'unexpected_part_number' ||
          missing == null ||
          missing < -1 ||
          missing >= number) {
        rethrow;
      }
      if (!active()) return;
      await channel.invokeMethod<void>('rewindParts', {
        ...identity,
        'partNumber': missing,
      });
      return;
    } finally {
      timeout?.cancel();
      _inFlight = null;
    }
    if (!active()) return;
    // Use request time as a conservative local bound. A delayed or repeated
    // response must never grant a new full network timeout.
    lastAcceptedAt = sentAt - age;
    _retrySeconds = 1;
    // An old HTTP response cannot override a newer Android onLost callback.
    if (_disconnected && !_networkUnavailable && sentDuring == _outage) {
      await connectionRestored();
    }
    if (!active()) return;
    await channel.invokeMethod<void>('ackPart', {
      ...identity,
      'partNumber': number,
    });
    if (!active()) return;
    _accepted = number;
    _tryFinal();
  }

  void networkLost() {
    _networkUnavailable = true;
    connectionLost();
  }

  void connectionLost() {
    _outage++;
    _disconnected = true;
  }

  Future<void> connectionRestored() async {
    _networkUnavailable = false;
    if (!_disconnected || !active()) return;
    final outage = _outage;
    try {
      final latest = (await channel.invokeMethod<int>(
        'latestPartNumber',
        identity,
      ))!;
      // Another disconnect may have happened while reading the queue.
      if (!active() || !_disconnected || outage != _outage) return;
      if (latest > _mustExceed) _mustExceed = latest;
      _disconnected = false;
    } on PlatformException catch (error) {
      if (active()) onFailure(error);
    }
  }

  void finishExercise() {
    _waitingForFinal = true;
    _tryFinal();
  }

  bool get _fresh =>
      !_disconnected &&
      _accepted > _mustExceed &&
      now() - lastAcceptedAt! <= maxAge;

  void _tryFinal() {
    if (!_waitingForFinal || _requestingFinal || _finalRetry != null) return;
    if (!_sentFinal && !_fresh) return;
    unawaited(_requestFinal());
  }

  Future<void> _requestFinal() async {
    _requestingFinal = true;
    final requestedAfter = _accepted;
    try {
      final prompt = await api.finalPrompt(_id, () {
        // Signing and session refresh can outlive the freshness window.
        if (!active() || (!_sentFinal && !_fresh)) return false;
        _sentFinal = true;
        return true;
      });
      if (!active()) return;
      _waitingForFinal = false;
      onFinal(prompt);
    } catch (error) {
      if (!active() || error is CaptureStopped) return;
      if (error is IdentityApiException &&
          error.statusCode == 409 &&
          error.code == 'fresh_commitment_required') {
        _sentFinal = false;
        if (requestedAfter > _mustExceed) _mustExceed = requestedAfter;
      } else if (isTemporaryCaptureError(error)) {
        // The server might already have issued FINAL. Repeat that operation
        // without waiting for another part or issuing a separate GET.
        if (!_sentFinal) connectionLost();
        _finalRetry = Timer(const Duration(seconds: 1), () {
          _finalRetry = null;
          _tryFinal();
        });
      } else {
        onFailure(error);
      }
    } finally {
      _requestingFinal = false;
      if (active()) _tryFinal();
    }
  }
}
