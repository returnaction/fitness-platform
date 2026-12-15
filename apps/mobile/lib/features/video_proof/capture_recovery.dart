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
  final _throttled = <(AuthRepository, int, String), Timer>{};

  // An upload failure is final for this task, even after its notification
  // journal is acknowledged and the user reopens the card.
  final _failures = <String, _RecordingFailure>{};
  final _announced = <String>{};

  TaskNotice? uploadFailure(AuthRepository auth, String taskId) =>
      _owns(auth, auth.sessionGeneration) ? _failures[taskId] : null;

  TaskNotice? takeNotice(AuthRepository auth, String taskId) {
    final key = (auth, auth.sessionGeneration, taskId);
    final notice = _notices[key];
    if (notice is! UploadNotice) _notices.remove(key);
    return uploadFailure(auth, taskId) ?? notice;
  }

  // Keep the result available after the worker has deleted the local queue.
  // A fast worker can finish while the camera route is still popping.
  TaskNotice? resolveNotice(
    AuthRepository auth,
    String taskId,
    TaskNotice? result,
  ) {
    final current = takeNotice(auth, taskId);
    if (current is UploadNotice && current.action == TaskAction.uploaded) {
      return current;
    }
    final uploaded =
        result is UploadNotice && result.action == TaskAction.uploaded;
    if (current != null && !uploaded) return current;
    if (result is UploadNotice) {
      _notices[(auth, auth.sessionGeneration, taskId)] = result;
    }
    return result;
  }

  final _pending = <String, _Interruption>{};
  final _recovering = <(AuthRepository, int, String), Future<TaskNotice?>>{};
  // A concurrent account scan must not drain a recording while its live
  // controller still owns the encoder, the queue or the finish request.
  final _live = <String>{};

  void claim(String id) => _live.add(id);
  void release(String id) => _live.remove(id);
  static const _parts = CaptureCommitments.channel;
  static const unknown = TaskNotice(
    'Could not confirm the recording. Your files are kept on this device. Check again.',
  );
  static const waiting = TaskNotice(
    'Recording saved on this device. Waiting for upload authorization…',
    blockStart: true,
  );
  static const lost = UploadNotice(TaskAction.resume, partLost: true);
  static const rejected = TaskNotice(
    'Recording could not be submitted. Files kept until the server confirms the result.',
  );

  final _polls = <String, Timer>{};
  final _lost = <String>{};
  AuthRepository? _auth;
  IdentityApiClient? _client;
  int? _generation;
  void Function(String, VoidCallback?)? _showMessage;
  bool _active = false;

  bool _owns(AuthRepository auth, int generation) =>
      auth == _auth &&
      generation == _generation &&
      generation == auth.sessionGeneration;

  void attach(
    AuthRepository auth,
    IdentityApiClient client,
    void Function(String, VoidCallback?) showMessage,
  ) {
    _auth = auth;
    _client = client;
    _generation = auth.sessionGeneration;
    _showMessage = showMessage;
    _parts.setMethodCallHandler(_workerCall);
    foreground();
  }

  Future<String?> _workerCall(MethodCall call) async {
    final auth = _auth;
    final generation = _generation;
    if (auth == null || generation == null || !_owns(auth, generation)) {
      return null;
    }
    final args = call.arguments;
    if (args is! Map || args['accountId'] is! String) return null;
    try {
      if (call.method == 'refreshUploadAccess' && args['access'] is String) {
        final access = await auth.refreshUploadAccess(
          args['accountId'],
          args['access'],
        );
        return _owns(auth, generation) ? access : null;
      }
      if ((call.method == 'uploadPartLost' ||
              call.method == 'uploadFailed' ||
              call.method == 'uploadProgress') &&
          args['taskId'] is String &&
          args['attemptId'] is String &&
          await auth.profileAccountId() == args['accountId'] &&
          _owns(auth, generation)) {
        if (call.method == 'uploadProgress') {
          final notice = UploadNotice.fromWorker(args);
          if (notice != null) _publish(auth, args['taskId'], notice);
        } else if (call.method == 'uploadFailed') {
          _reportFailure(auth, generation, args['accountId'], args);
        } else {
          _reportLoss(auth, args['taskId'], args['attemptId']);
        }
      }
    } on SessionRequestException catch (error) {
      // A confirmed Identity outage keeps the same session and permits a retry.
      if (_owns(auth, generation) &&
          error.result == SessionRestoreResult.temporarilyUnavailable) {
        throw PlatformException(code: 'identity_unavailable');
      }
    } on Exception {
      // Session restoration is owned by AuthRepository. Keep the queue paused.
    }
    return null;
  }

  void _reportLoss(AuthRepository auth, String task, String id) {
    if (!_active || _failures.containsKey(task)) return;
    if (_lost.add(id)) _showMessage?.call(lost.message, null);
    _publish(auth, task, lost);
  }

  static const _sealedFailures = {
    'TASK_NOT_FOUND',
    'TASK_UNAVAILABLE',
    'TASK_DEADLINE_PASSED',
    'INTEGRITY_CHECK_FAILED',
    'UPLOAD_DEADLINE_PASSED',
  };

  TaskNotice? _reportFailure(
    AuthRepository auth,
    int generation,
    String account,
    Map item,
  ) {
    final code = item['uploadFailureCode'];
    if (!_active ||
        !_owns(auth, generation) ||
        !_sealedFailures.contains(code) ||
        item['registrationChallengeId'] is! String ||
        item['deviceId'] is! String) {
      return null;
    }
    auth.checkSession(generation);
    final task = item['taskId'] as String;
    final id = item['attemptId'] as String;
    final notice = _failures.putIfAbsent(task, () => _failure(code));
    _polls.remove(id)?.cancel();
    if (!_announced.add(id)) return notice;
    _publish(auth, task, notice);
    // Android already removed the video. A queued SnackBar can disappear
    // at logout before becoming visible. Keep the receipt until it was shown.
    _showMessage?.call(notice.message, () async {
      if (!_owns(auth, generation)) return;
      if (!_active) {
        _announced.remove(id);
        return;
      }
      try {
        auth.checkSession(generation);
        await _parts.invokeMethod<void>('deleteParts', {
          'accountId': account,
          'taskId': task,
          'attemptId': id,
          'registrationChallengeId': item['registrationChallengeId'],
          'deviceId': item['deviceId'],
        });
      } on Exception {
        if (_owns(auth, generation)) _announced.remove(id);
      }
    });
    return notice;
  }

  void _publish(AuthRepository auth, String task, TaskNotice notice) {
    final key = (auth, auth.sessionGeneration, task);
    final current = _notices[key];
    if (current is UploadNotice) {
      if (current.action == TaskAction.uploaded) return;
      // The worker can confirm other parts after reporting a loss. Keep
      // both the warning and the server's byte count until the next state.
      if (notice is UploadNotice &&
          notice.action == TaskAction.resume &&
          (current.partLost || notice.partLost)) {
        notice = UploadNotice(
          TaskAction.resume,
          partLost: true,
          progress: notice.progress ?? current.progress,
        );
      }
      if (notice is UploadNotice &&
          current.action == notice.action &&
          current.localQueue == notice.localQueue &&
          current.partLost == notice.partLost &&
          current.progress == notice.progress) {
        return;
      }
      if (notice is UploadNotice &&
          notice.action != TaskAction.uploaded &&
          (notice.progress?.bytes ?? -1) < (current.progress?.bytes ?? -1)) {
        return;
      }
    }
    _notices[key] = notice;
    if (hasListeners) notifyListeners();
  }

  // A server-side verification can finish after WorkManager has stopped.
  // A change to RESUME_UPLOAD restarts a stopped worker once. For terminal
  // responses only a signed read can authorize cleanup of remaining files.
  Future<void> refreshUpload(
    AuthRepository auth,
    IdentityApiClient client,
    String task,
    UploadNotice previous,
    bool Function() visible,
  ) async {
    final generation = auth.sessionGeneration;
    final key = (auth, generation, task);
    bool current() {
      if (!visible() || auth.sessionGeneration != generation) return false;
      final latest = _notices[key];
      // Backgrounding drops the cached loss warning for the next visit.
      // An open card still needs a verdict if the foreground scan failed.
      if (latest == null && previous.partLost) {
        return _owns(auth, generation) && !_failures.containsKey(task);
      }
      return identical(latest, previous);
    }

    if (!current() || _throttled.containsKey(key)) return;
    TaskNotice next;
    try {
      final action = await readTaskPreparation(auth, client, task);
      if (!current() || action is! TaskAction || action == TaskAction.waiting) {
        return;
      }
      if (action == previous.action) return;
      next = UploadNotice(
        action,
        progress: action == TaskAction.uploaded ? null : previous.progress,
        localQueue: previous.localQueue,
      );
      if (action == TaskAction.verifying || !previous.localQueue) {
        _publish(auth, task, next);
        return;
      }
    } on IdentityApiException catch (error) {
      // A newer progress event invalidates the response for display, but
      // Retry-After still applies to this session's requests for the task.
      final retry = error.retryAfterSeconds;
      if (retry != null &&
          retry > 0 &&
          (_owns(auth, generation) || current())) {
        _throttled[key]?.cancel();
        _throttled[key] = Timer(
          Duration(seconds: retry),
          () => _throttled.remove(key),
        );
      }
      if (!current() ||
          error.statusCode != 409 ||
          !const {
            'upload_deadline_passed',
            'integrity_check_failed',
            'proof_upload_denied',
          }.contains(error.code)) {
        return;
      }
      next = preparationError(error);
    } on Exception {
      return;
    }
    final resuming = next is UploadNotice && next.action == TaskAction.resume;
    try {
      final account = await auth.profileAccountId();
      if (!current()) return;
      final restored = await checkStoredAttempts(
        auth,
        client,
        account,
        taskId: task,
        refresh: true,
      );
      if (resuming) {
        next = switch (restored) {
          null => const UploadNotice(TaskAction.resume, localQueue: false),
          UploadNotice(action: TaskAction.uploaded) => restored,
          UploadNotice(action: TaskAction.resume) => next,
          _ => previous,
        };
      }
    } on Exception {
      // The next foreground scan can still reconcile the signed attempt.
      if (resuming) return;
    }
    if (current()) _publish(auth, task, next);
  }

  void foreground() {
    if (_active) return;
    _active = true;
    unawaited(_scan());
  }

  Future<void> _scan() async {
    final auth = _auth;
    final client = _client;
    final generation = _generation;
    if (auth == null ||
        client == null ||
        generation == null ||
        !_owns(auth, generation)) {
      return;
    }
    try {
      final owner = await auth.profileAccountId();
      if (_active && _owns(auth, generation)) {
        for (final entry in _pending.values.toList()) {
          if (entry.api.auth == auth && entry.api.current) {
            unawaited(_retryInterruption(entry));
          }
        }
        await checkStoredAttempts(auth, client, owner);
      }
    } on Exception {
      // A missing session cannot authorize any attempt on this phone.
    }
  }

  void background() {
    _active = false;
    // A previous MISSING can become CONFIRMED while the app is away.
    _notices.removeWhere(
      (_, notice) => notice is UploadNotice && notice.partLost,
    );
    for (final timer in _polls.values) {
      timer.cancel();
    }
    _polls.clear();
  }

  void detach() {
    for (final timer in _throttled.values) {
      timer.cancel();
    }
    _throttled.clear();
    if (_auth == null) return;
    background();
    _parts.setMethodCallHandler(null);
    _lost.clear();
    _failures.clear();
    _announced.clear();
    _notices.clear();
    _auth = null;
    _client = null;
    _showMessage = null;
  }

  @override
  void dispose() {
    detach();
    super.dispose();
  }

  // Match the server's default SEALED recovery interval. Only one outstanding
  // read per attempt. A blocked authorization waits for the next foreground.
  void recheck(CaptureRequests api, String id, {int? retryAfter}) {
    _schedule(api, id, () async {
      try {
        await _restoreAttempt(api, id, background: true);
      } on Exception {
        // Transient failures schedule another read inside _restoreAttempt.
      }
    }, retryAfter);
  }

  void _schedule(
    CaptureRequests api,
    String id,
    Future<void> Function() retry,
    int? retryAfter,
  ) {
    if (!_active ||
        !_owns(api.auth, api.generation) ||
        _failures.containsKey(api.taskId)) {
      return;
    }
    _polls.remove(id)?.cancel();
    _polls[id] = Timer(
      Duration(
        seconds: retryAfter != null && retryAfter > 15 ? retryAfter : 15,
      ),
      () async {
        _polls.remove(id);
        if (!_active || !_owns(api.auth, api.generation)) return;
        await retry();
      },
    );
  }

  // A task can disappear from My Tasks before the player returns. A status
  // read does not require camera permissions or a new device registration.
  Future<TaskNotice?> checkStoredAttempts(
    AuthRepository auth,
    IdentityApiClient client,
    String account, {
    String? taskId,
    bool refresh = false,
  }) async {
    final generation = auth.sessionGeneration;
    if (taskId != null && !refresh) {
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
      if (item['uploadFailureCode'] != null) {
        final notice = _reportFailure(auth, generation, account, item);
        if (taskId != null) return notice ?? unknown;
        continue;
      }
      final pending = _pending[item['taskId']];
      if (pending != null && pending.api.current && pending.api.auth == auth) {
        if (taskId != null) return unknown;
        continue;
      }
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
    final key = (api.auth, api.generation, id);
    return _recovering.putIfAbsent(key, () async {
      if (_owns(api.auth, api.generation)) _polls.remove(id)?.cancel();
      try {
        final notice = await _restoreStored(api, id, background);
        final failure = uploadFailure(api.auth, api.taskId);
        if (failure != null) return failure;
        if (background &&
            api.current &&
            notice != null &&
            (notice is _RecordingFailure ||
                notice.blockStart && _owns(api.auth, api.generation))) {
          _publish(api.auth, api.taskId, notice);
        }
        return notice;
      } on Exception catch (error) {
        final failure = uploadFailure(api.auth, api.taskId);
        if (failure != null) return failure;
        if (canRetryDelivery(error)) {
          recheck(
            api,
            id,
            retryAfter: error is IdentityApiException
                ? error.retryAfterSeconds
                : null,
          );
        }
        rethrow;
      } finally {
        _recovering.remove(key);
      }
    });
  }

  Future<TaskNotice?> _restoreStored(
    CaptureRequests api,
    String id,
    bool background,
  ) async {
    if (_live.contains(id)) return unknown;
    final clock = Stopwatch()..start();
    final status = await api.status(id);
    api.auth.checkSession(api.generation);
    final failure = uploadFailure(api.auth, api.taskId);
    if (failure != null) return failure;
    if (_live.contains(id)) return unknown;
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
        if (_live.contains(id)) return unknown;
        if (settings != null) {
          return await _resumeFinish(api, identity, status, settings, clock);
        }
      } on PlatformException catch (error) {
        if (error.code != 'capture_incomplete') rethrow;
        if (_live.contains(id)) return unknown;
        return _incomplete(api, id);
      }
    }
    final interrupted = status.state == 'AUTHORIZED'
        ? 'CAMERA_START_FAILED'
        : 'CAMERA_INTERRUPTED';
    await _resolve(
      _Interruption(api, reason ?? interrupted, () async => id),
      false,
    );
    if (background && reason == null) {
      return const _RecordingFailure(
        'The recording was interrupted. Try again.',
      );
    }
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
        if (state == 'UPLOADED') {
          await _deleteParts(api, id);
          return _accepted(state);
        }
        if (state == 'UPLOADING' || state == 'VERIFYING') {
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
      if (status == null) {
        recheck(api, id);
        return state == 'SEALED' ? waiting : unknown;
      }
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

  UploadNotice _accepted(String state) => switch (state) {
    'UPLOADED' => const UploadNotice(TaskAction.uploaded),
    'VERIFYING' => const UploadNotice(TaskAction.verifying),
    _ => const UploadNotice(TaskAction.resume),
  };

  _RecordingFailure _failure(String? code) {
    final reason = switch (code) {
      'TASK_DEADLINE_PASSED' => 'Срок выполнения задания истёк',
      'TASK_NOT_FOUND' || 'TASK_UNAVAILABLE' => 'Задание недоступно',
      'INTEGRITY_CHECK_FAILED' => uploadIntegrityFailure,
      'UPLOAD_DEADLINE_PASSED' => uploadDeadlineFailure,
      _ => 'Загрузка отклонена',
    };
    return _RecordingFailure(
      '$reason. Повторная запись недоступна.',
      blockStart: true,
    );
  }

  Future<TaskNotice?> _result(
    CaptureRequests api,
    String id,
    CaptureStatus status,
  ) async {
    final failure = uploadFailure(api.auth, api.taskId);
    if (failure != null) return failure;
    if (status.state == 'FAILED' || status.state == 'ABORTED') {
      if (status.sealedAt != null && _owns(api.auth, api.generation)) {
        // GET 11 can win the race with the worker or finish after Home.
        // Persist the same receipt before either path can acknowledge it.
        final identity = await api.captureIdentity(id);
        final reported = uploadFailure(api.auth, api.taskId);
        if (reported != null) return reported;
        if (!_owns(api.auth, api.generation)) return unknown;
        final receipt = {...identity, 'uploadFailureCode': status.failure!};
        await _parts.invokeMethod<void>('saveUploadFailure', receipt);
        return _reportFailure(
              api.auth,
              api.generation,
              identity['accountId']!,
              receipt,
            ) ??
            unknown;
      }
      await _deleteParts(api, id);
      if (status.sealedAt == null) return null;
      return _failure(status.failure);
    }
    if (status.state == 'COMPLETED') {
      _lost.remove(id);
      await _deleteParts(api, id);
    }
    if (status.state == 'SEALED') {
      if (!status.authorizationBlocked) recheck(api, id);
      return waiting;
    }
    if (status.state == 'UPLOAD_STARTED') {
      await api.recoverUpload(id, status.submissionId!);
    }
    if (status.state == 'AUTHORIZED') return unknown;
    return _accepted(status.submissionStatus!);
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
    await _retryInterruption(entry, verify: verify);
  }

  Future<void> _retryInterruption(
    _Interruption entry, {
    bool verify = true,
  }) async {
    final api = entry.api;
    if (!identical(_pending[api.taskId], entry) || !api.current) return;
    try {
      await _resolve(entry, verify);
    } on Exception catch (error) {
      if (canRetryDelivery(error)) {
        _schedule(
          api,
          'abort:${api.taskId}',
          () => _retryInterruption(entry),
          error is IdentityApiException ? error.retryAfterSeconds : null,
        );
      }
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

  Future<void> _resolve(_Interruption entry, bool verify) => entry.resolving ??=
      _resolveOnce(entry, verify).whenComplete(() => entry.resolving = null);

  Future<void> _resolveOnce(_Interruption entry, bool verify) async {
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
    if (identical(_pending[api.taskId], entry)) {
      _pending.remove(api.taskId);
      _polls.remove('abort:${api.taskId}')?.cancel();
    }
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
    final status = await api.status(id);
    if (status.state == 'AUTHORIZED' || status.state == 'CAPTURING') {
      return status.state;
    }
    await stopped;
    final notice = await _result(api, id, status);
    if (notice != null &&
        notice != unknown &&
        api.current &&
        uploadFailure(api.auth, api.taskId) == null) {
      _publish(api.auth, api.taskId, notice);
    }
    return null;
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
  Future<void>? resolving;
  _Interruption(this.api, this.reason, this.attemptId, [this.stopped]);
  final Future<void>? stopped;
  final CaptureRequests api;
  final Future<String?> Function() attemptId;
  final String reason;
}
