import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/network/identity_api_client.dart';
import '../../core/network/identity_api_error.dart';
import '../auth/auth_repository.dart';
import 'capture_commitments.dart';
import 'capture_requests.dart';
import 'registration_challenge.dart';
import 'registration_preparation.dart';
import 'task_preparation.dart';

// The same player can leave the route while start or abort is in flight.
final captureRecoveryProvider = Provider((ref) {
  final recovery = CaptureRecovery();
  ref.onDispose(recovery.dispose);
  return recovery;
});

// Once a background scan deletes an interrupted recording, the next scan
// cannot reconstruct the reason. Hand it to this session's task card once.
class _RecordingFailure extends TaskNotice {
  const _RecordingFailure(super.message, {super.blockStart});
}

class CaptureRecovery extends ChangeNotifier {
  final _notices = <(AuthRepository, int, String), TaskNotice>{};

  TaskNotice? takeNotice(AuthRepository auth, String taskId) =>
      _notices.remove((auth, auth.sessionGeneration, taskId));

  final _pending = <String, _Interruption>{};
  final _recovering = <String, Future<TaskNotice?>>{};
  // A concurrent account scan must not drain a recording while its live
  // controller still owns the encoder, the queue or the finish request.
  final _closing = <String>{};

  void beginClosing(String id) => _closing.add(id);
  void endClosing(String id) => _closing.remove(id);
  static const _parts = CaptureCommitments.channel;
  static const unknown = TaskNotice(
    'Could not confirm the recording. Your files are kept on this device. Check again.',
  );
  static const waiting = TaskNotice(
    'Recording saved on this device. Waiting for upload authorization…',
  );
  static const rejected = TaskNotice(
    'Recording could not be submitted. Files kept until the server confirms the result.',
  );

  // A task can disappear from My Tasks before the player returns. A status
  // read does not require camera permissions or a new device registration.
  Future<TaskNotice?> checkStoredAttempts(
    AuthRepository auth,
    IdentityApiClient client,
    String account, {
    String? taskId,
  }) async {
    final generation = auth.sessionGeneration;
    if (taskId != null) {
      final notice = takeNotice(auth, taskId);
      if (notice != null) return notice;
    }
    final List<dynamic>? attempts;
    try {
      attempts = await CaptureCommitments.channel.invokeListMethod<dynamic>(
        'storedAttempts',
        {'accountId': account},
      );
    } on MissingPluginException {
      return null;
    } on PlatformException {
      return unknown;
    }
    for (final item in attempts ?? const []) {
      if (auth.sessionGeneration != generation) return null;
      if (taskId != null && item['taskId'] != taskId) continue;
      final api = CaptureRequests(
        auth,
        client,
        item['taskId'],
        RegisteredDevice.forStatus(
          item['registrationChallengeId'],
          item['deviceId'],
        ),
      );
      final id = item['attemptId'] as String;
      try {
        final notice = await _restoreAttempt(
          api,
          id,
          background: taskId == null,
        );
        if (taskId != null && notice != null) {
          takeNotice(auth, taskId);
          return notice;
        }
      } on Exception {
        // No confirmed terminal state. Keep the files for the next visit.
        if (taskId != null) return unknown;
      }
    }
    return null;
  }

  Future<void> interrupt(
    CaptureRequests api,
    String id,
    String reason, {
    required bool verify,
    Future<void>? stopped,
  }) => _remember(_Interruption(api, reason, () async => id, stopped), verify);

  // A process restart can recover the disk queue, never a live recording.
  Future<TaskNotice?> restore(CaptureRequests api) async {
    final ids = await CaptureCommitments.channel.invokeListMethod<String>(
      'interruptedAttempts',
      await api.captureIdentity(),
    );
    for (final id in ids!) {
      if (!api.current) return null;
      final notice = await _restoreAttempt(api, id, background: false);
      if (notice != null) return notice;
    }
    return null;
  }

  // The account scan can race a user opening the task. Both await the same
  // queue and must not send or acknowledge its head twice.
  Future<TaskNotice?> _restoreAttempt(
    CaptureRequests api,
    String id, {
    required bool background,
  }) {
    return _recovering.putIfAbsent(id, () async {
      try {
        final notice = await _restoreStored(api, id, background);
        if (background && api.current && notice is _RecordingFailure) {
          _notices[(api.auth, api.auth.sessionGeneration, api.taskId)] = notice;
          if (hasListeners) notifyListeners();
        }
        return notice;
      } finally {
        _recovering.remove(id);
      }
    });
  }

  Future<TaskNotice?> _restoreStored(
    CaptureRequests api,
    String id,
    bool background,
  ) async {
    if (_closing.contains(id)) return unknown;
    final clock = Stopwatch()..start();
    final status = await api.status(id);
    if (_closing.contains(id)) return unknown;
    if (status.state != 'CAPTURING' && status.state != 'AUTHORIZED') {
      return _result(api, id, status);
    }
    final identity = await api.captureIdentity(id);
    final reason = await _parts.invokeMethod<String>('abortReason', identity);
    if (reason == null && status.state == 'CAPTURING') {
      try {
        final settings = await _parts.invokeMapMethod<String, dynamic>(
          'finishState',
          identity,
        );
        if (_closing.contains(id)) return unknown;
        if (settings != null) {
          return await _resumeFinish(api, identity, status, settings, clock);
        }
      } on PlatformException catch (error) {
        if (error.code != 'capture_incomplete') rethrow;
        if (_closing.contains(id)) return unknown;
        return _incomplete(api, id);
      }
    }
    if (background && reason == null) return null;
    await _resolve(
      _Interruption(api, reason ?? 'CAMERA_INTERRUPTED', () async => id),
      false,
    );
    return null;
  }

  Future<TaskNotice> _incomplete(CaptureRequests api, String id) async {
    await interrupt(api, id, 'CAMERA_INTERRUPTED', verify: true);
    return const _RecordingFailure(
      'The recording was interrupted before all parts were saved.',
    );
  }

  Future<TaskNotice> _resumeFinish(
    CaptureRequests api,
    Map<String, String> identity,
    CaptureStatus status,
    Map<String, dynamic> saved,
    Stopwatch clock,
  ) async {
    final id = identity['attemptId']!;
    if (saved['finishRejected'] == true) return rejected;
    final end = status.startedAt!.add(
      Duration(
        seconds:
            (saved['maxDurationSeconds'] as int) +
            (saved['finishGracePeriodSeconds'] as int),
      ),
    );
    final limit = (end.isBefore(status.deadline) ? end : status.deadline)
        .difference(status.serverTime);
    final network = Duration(seconds: saved['networkTimeoutSeconds']);
    final previous = saved['lastAcceptedAt'];
    // The last response may have been lost. A repeat of the unacknowledged
    // part returns its original receivedAt without extending the server limit.
    final acked = saved['lastAckedPartNumber'] as int;
    final accepted = status.lastPart;
    if (accepted == null ||
        accepted < 0 ||
        accepted < acked ||
        previous == null) {
      return unknown;
    }
    final last = accepted == acked
        ? parseVideoProofInstant(previous).difference(status.serverTime)
        : Duration.zero;
    late CaptureCommitments queue;
    Duration remaining() {
      if (!api.current) return Duration.zero;
      final networkEnd = (queue.lastAcceptedAt ?? last) + network;
      return (networkEnd < limit ? networkEnd : limit) - clock.elapsed;
    }

    bool active() => remaining() > Duration.zero;
    queue = CaptureCommitments(
      api: api,
      identity: identity,
      maxAge: Duration(seconds: saved['maxCommitmentAgeSeconds']),
      now: () => clock.elapsed,
      active: active,
      onFailure: (_) => queue.dispose(),
      onFinal: (_) {},
    );
    if (!active()) return unknown;
    final deadline = Timer.periodic(const Duration(milliseconds: 100), (_) {
      if (!active()) queue.dispose();
    });
    try {
      await queue.drainClosedRecording();
      return await finish(api, identity, remaining);
    } on IdentityApiException catch (error) {
      if (error.code != 'commitment_conflict') rethrow;
      await interrupt(api, id, 'COMMITMENT_CONFLICT', verify: true);
      return const _RecordingFailure(
        'Conflicting video updates. Try recording again.',
      );
    } finally {
      deadline.cancel();
      queue.dispose();
    }
  }

  Future<TaskNotice> finish(
    CaptureRequests api,
    Map<String, String> identity,
    Duration Function() remaining,
  ) async {
    final id = identity['attemptId']!;
    bool canSend() => remaining() > Duration.zero;
    if (!canSend()) return unknown;
    final saved = await _parts.invokeMapMethod<String, dynamic>(
      'prepareFinish',
      identity,
    );
    if (saved == null) return unknown;
    final backoff = CaptureBackoff();
    while (canSend()) {
      String? state;
      Duration? retryIn;
      bool permanent = false;
      try {
        state = await api.finish(id, saved, canSend);
        if (state == 'COMPLETED') {
          await _deleteParts(api, id);
          return _accepted(state);
        }
        if (state == 'UPLOAD_STARTED') {
          return _accepted(state);
        }
      } on Exception catch (error) {
        if (canRetryDelivery(error)) retryIn = backoff.next(error);
        permanent =
            error is IdentityApiException &&
            const {400, 404, 409, 422}.contains(error.statusCode);
        if (permanent && api.current) {
          await _parts.invokeMethod<void>('markFinishRejected', identity);
        }
      }
      // Neither a lost response nor 202 permits a new recording or deletion.
      final status = await _readAfterFinish(
        api,
        id,
        remaining,
        retry: retryIn != null,
      );
      if (status == null) return state == 'SEALED' ? waiting : unknown;
      if (status.state != 'CAPTURING') {
        return await _result(api, id, status) ??
            const _RecordingFailure(
              'Recording interrupted. Check task availability.',
            );
      }
      if (permanent) return rejected;
      if (retryIn == null ||
          retryIn >= remaining() ||
          retryIn >= status.deadline.difference(status.serverTime)) {
        return unknown;
      }
      await Future<void>.delayed(retryIn);
    }
    return unknown;
  }

  // A failed status read never authorizes a second POST. Even when the
  // window has closed, read once to reconcile a possibly committed finish.
  Future<CaptureStatus?> _readAfterFinish(
    CaptureRequests api,
    String id,
    Duration Function() remaining, {
    required bool retry,
  }) async {
    final backoff = CaptureBackoff();
    while (api.current) {
      try {
        return await api.status(id);
      } on Exception catch (error) {
        if (!retry || !canRetryDelivery(error)) return null;
        final delay = backoff.next(error);
        if (delay >= remaining()) return null;
        await Future<void>.delayed(delay);
        if (remaining() <= Duration.zero) return null;
      }
    }
    return null;
  }

  TaskNotice _accepted(String state) => state == 'COMPLETED'
      ? const TaskNotice('Video uploaded.', blockStart: true)
      : const TaskNotice(
          'Recording confirmed. Checking upload status.',
          blockStart: true,
        );

  Future<TaskNotice?> _result(
    CaptureRequests api,
    String id,
    CaptureStatus status,
  ) async {
    if (status.state == 'FAILED' || status.state == 'ABORTED') {
      await _deleteParts(api, id);
      if (status.sealedAt == null) return null;
      final reason = switch (status.failure) {
        'TASK_DEADLINE_PASSED' => 'The task deadline has passed.',
        'TASK_NOT_FOUND' ||
        'TASK_UNAVAILABLE' => 'This task is no longer available.',
        'INTEGRITY_CHECK_FAILED' => 'The recording failed the integrity check.',
        'UPLOAD_DEADLINE_PASSED' => 'The upload deadline has passed.',
        _ => 'Upload failed.',
      };
      return _RecordingFailure(
        '$reason You cannot record this task again.',
        blockStart: true,
      );
    }
    if (status.state == 'COMPLETED') await _deleteParts(api, id);
    if (status.state == 'SEALED') return waiting;
    if (status.state == 'AUTHORIZED') return unknown;
    return _accepted(status.state);
  }

  Future<void> abandonCreation(
    CaptureRequests api,
    String key,
    String reason,
  ) => _remember(
    _Interruption(api, reason, () => api.findAuthorization(key)),
    false,
  );

  Future<void> _remember(_Interruption entry, bool verify) async {
    if (!entry.api.current) return;
    _pending[entry.api.taskId] = entry;
    try {
      await _resolve(entry, verify);
    } catch (_) {
      // An offline lookup or abort is resumed on the next visit to this task.
    }
  }

  Future<void> resume(String taskId) async {
    final entry = _pending[taskId];
    if (entry == null) return;
    if (!entry.api.current) {
      _pending.remove(taskId);
      return;
    }
    await _resolve(entry, true);
  }

  Future<void> _resolve(_Interruption entry, bool verify) async {
    final api = entry.api;
    try {
      await _reconcile(entry, verify);
    } on PlatformException catch (error) {
      // Registration preparation checks whether the key still exists.
      // Signing errors alone never permit replacing or deleting the key.
      if (error.code != 'key_unavailable') rethrow;
    } on IdentityApiException catch (error) {
      if (error.statusCode == 409 &&
          (error.code == 'device_revoked' ||
              error.code == 'device_registration_required')) {
        await api.registration?.rejectDevice(
          api.device,
          revoked: error.code == 'device_revoked',
        );
      } else if (error.statusCode != 404 ||
          error.code != 'capture_attempt_not_found') {
        rethrow;
      }
    }
    if (identical(_pending[api.taskId], entry)) _pending.remove(api.taskId);
  }

  Future<void> _reconcile(_Interruption entry, bool verify) async {
    final api = entry.api;
    final id = await entry.attemptId();
    if (id == null) return;
    await entry.stopped;
    var reason = entry.reason;
    try {
      // Android can distinguish a locked screen from a generic lifecycle pause.
      reason =
          await _parts.invokeMethod<String>('saveAbort', {
            ...await api.captureIdentity(id),
            'reason': entry.reason,
          }) ??
          reason;
    } on PlatformException {
      // Even if storage is full, the server can still record the interruption.
    }
    if (verify && await _openState(api, id, entry.stopped) == null) return;
    try {
      await api.abort(id, reason);
    } catch (error) {
      final earlyDeadline =
          reason == 'TASK_DEADLINE_PASSED' &&
          error is IdentityApiException &&
          error.statusCode == 409 &&
          error.code == 'invalid_capture_state';
      if (!earlyDeadline && !isTemporaryCaptureError(error)) rethrow;
      final state = await _openState(api, id, entry.stopped);
      if (state == null) return;
      // The phone has already released both streams. The server decides
      // whether the deadline has passed when committing this interruption.
      final interruption = state == 'AUTHORIZED'
          ? 'CAMERA_START_FAILED'
          : 'CAMERA_INTERRUPTED';
      await api.abort(id, earlyDeadline ? interruption : reason);
    }
    await _deleteParts(api, id, entry.stopped);
  }

  Future<String?> _openState(
    CaptureRequests api,
    String id, [
    Future<void>? stopped,
  ]) async {
    final state = (await api.status(id)).state;
    if (state == 'ABORTED' || state == 'FAILED') {
      await _deleteParts(api, id, stopped);
    }
    return state == 'AUTHORIZED' || state == 'CAPTURING' ? state : null;
  }

  Future<void> _deleteParts(
    CaptureRequests api,
    String id, [
    Future<void>? stopped,
  ]) async {
    // The encoder may still be closing its last fragment after abort.
    await stopped;
    if (!api.current) return;
    await CaptureCommitments.channel.invokeMethod<void>(
      'deleteParts',
      await api.captureIdentity(id),
    );
  }
}

class _Interruption {
  _Interruption(this.api, this.reason, this.attemptId, [this.stopped]);
  final Future<void>? stopped;
  final CaptureRequests api;
  final Future<String?> Function() attemptId;
  final String reason;
}
