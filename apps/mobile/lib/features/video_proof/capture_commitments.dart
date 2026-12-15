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
  CancelToken? _partInFlight;
  int _retrySeconds = 1;

  bool _disconnected = false;
  bool get disconnected => _disconnected;
  bool _networkUnavailable = false;
  int _outage = 0;
  int get outage => _outage;
  int _mustExceed = -1;
  int _accepted = -2;
  bool _waitingForFinal = false;
  CancelToken? _finalInFlight;
  bool _sentFinal = false;
  Timer? _finalRetry;
  bool _rateLimited = false;
  Completer<void>? _drained;

  // Called only after Android has closed and published the final part.
  Future<void> drainClosedRecording() {
    final drained = _drained = Completer<void>();
    partReady();
    return drained.future;
  }

  void dispose() {
    _partInFlight?.cancel();
    _finalInFlight?.cancel();
    _retry?.cancel();
    _finalRetry?.cancel();
    if (_drained case final drained? when !drained.isCompleted) {
      drained.completeError(const CaptureStopped());
    }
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
          if (_drained case final drained? when !drained.isCompleted) {
            drained.complete();
          }
          return;
        }
        await _send(part);
      }
    } catch (error) {
      if (!active()) return;
      if (!isTemporaryCaptureError(error)) {
        final drained = _drained;
        if (drained != null && !drained.isCompleted) {
          drained.completeError(error);
        } else {
          onFailure(error);
        }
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
    final ({Duration age, String receivedAt}) receipt;
    final token = CancelToken();
    _partInFlight = token;
    try {
      receipt = await api.commitPart(_id, part, token, () {
        if (!active()) throw const CaptureStopped();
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
      _partInFlight = null;
    }
    if (!active()) return;
    // Use request time as a conservative local bound. A delayed or repeated
    // response must never grant a new full network timeout.
    lastAcceptedAt = sentAt - receipt.age;
    _retrySeconds = 1;
    await requestSucceeded(sentDuring);
    if (!active()) return;
    await channel.invokeMethod<void>('ackPart', {
      ...identity,
      'partNumber': number,
      'receivedAt': receipt.receivedAt,
    });
    if (!active()) return;
    _accepted = number;
    _tryFinal();
  }

  void networkLost() {
    _networkUnavailable = true;
    connectionLost();
    if (_sentFinal) _finalInFlight?.cancel();
  }

  void connectionLost() {
    _outage++;
    _disconnected = true;
  }

  // A retry of start or INITIAL can establish recovery before the next part.
  // A response from before a later outage cannot clear its freshness barrier.
  Future<void> requestSucceeded(int sentDuring) async {
    if (_disconnected && !_networkUnavailable && sentDuring == _outage) {
      await connectionRestored();
    }
  }

  Future<void> connectionRestored() async {
    _networkUnavailable = false;
    if (!_disconnected || !active()) return;
    if (_sentFinal && !_rateLimited) {
      _finalRetry?.cancel();
      _finalRetry = null;
      _tryFinal();
    }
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
    if (!_waitingForFinal || _networkUnavailable) return;
    if (_finalInFlight != null || _finalRetry != null) return;
    if (!_sentFinal && !_fresh) return;
    unawaited(_requestFinal());
  }

  Future<void> _requestFinal() async {
    final token = CancelToken();
    _finalInFlight = token;
    final requestedAfter = _accepted;
    try {
      final prompt = await api.finalPrompt(_id, token, () {
        // Signing and session refresh can outlive the freshness window.
        if (!active() || _networkUnavailable || (!_sentFinal && !_fresh)) {
          return false;
        }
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
      } else if (isTemporaryCaptureError(error) ||
          error is IdentityApiException && error.statusCode == 429) {
        // The server might already have issued FINAL. Repeat that operation
        // without waiting for another part or issuing a separate GET.
        _rateLimited = error is IdentityApiException && error.statusCode == 429;
        if (!_sentFinal && !_rateLimited) connectionLost();
        if (_networkUnavailable && !_rateLimited) return;
        final seconds = error is IdentityApiException
            ? error.retryAfterSeconds
            : null;
        _finalRetry = Timer(
          Duration(seconds: seconds != null && seconds > 0 ? seconds : 1),
          () {
            _rateLimited = false;
            _finalRetry = null;
            if (active()) _tryFinal();
          },
        );
      } else {
        onFailure(error);
      }
    } finally {
      _finalInFlight = null;
      if (active()) _tryFinal();
    }
  }
}
