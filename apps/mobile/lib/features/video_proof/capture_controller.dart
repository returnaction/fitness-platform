import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:uuid/uuid.dart';

import '../../core/network/identity_api_error.dart';
import 'capture_commitments.dart';
import 'capture_requests.dart';
import 'capture_recovery.dart';
import 'task_preparation.dart';

enum CaptureStage {
  preview,
  authorizing,
  retryAuthorization,
  opening,
  waiting,
  initial,
  confirming,
  countdown,
  exercise,
  waitingFinal,
  finalAction,
  finishing,
  stopped,
}

class CaptureController extends ChangeNotifier {
  CaptureController(this.preview, this.api, this.recovery);
  final TaskPreview preview;
  final CaptureRequests api;
  final CaptureRecovery recovery;
  CaptureStage stage = CaptureStage.preview;
  CapturePrompt? prompt;
  CaptureCommitments? _commitments;
  TaskNotice? notice;
  MethodChannel? _camera;
  CaptureAttempt? _attempt;
  // A controller owns one recording request, including all of its retries.
  late final String _creationKey = const Uuid().v4();
  Timer? _timer;
  void Function()? _cancelRetry;
  Duration? _startBy;
  Duration? _taskEnd;
  Duration? _started;
  Duration? _countdownAt;
  bool _sentStart = false;
  int remaining = 0;
  int countdown = 0;

  bool get stopped => stage == CaptureStage.stopped;
  bool get finishing => stage == CaptureStage.finishing;
  bool get busy => !stopped && !finishing && stage != CaptureStage.preview;
  bool get recording => busy && _started != null;
  bool get warning =>
      recording && remaining <= _attempt!.settings['warningBeforeEndSeconds']!;
  bool get offline => recording && (_commitments?.disconnected ?? false);
  Duration get _now => preview.elapsed();
  Duration get _left => preview.timeLeft - _now;
  bool get canStart =>
      stage == CaptureStage.preview && _left >= const Duration(minutes: 1);
  String? get previewWarning {
    if (_left <= Duration.zero) return 'This task has expired.';
    if (!canStart) {
      return 'Less than a minute remains. You cannot start a new recording.';
    }
    return null;
  }

  void ready(MethodChannel camera) {
    _camera = camera;
    _refreshPreview();
  }

  void _refreshPreview() {
    if (stage != CaptureStage.preview) return;
    notifyListeners();
    final left = _left;
    if (left > Duration.zero) {
      final untilChange = left >= const Duration(minutes: 1)
          ? left - const Duration(minutes: 1) + const Duration(milliseconds: 1)
          : left;
      _timer = Timer(untilChange, _refreshPreview);
    }
  }

  void _show(CaptureStage value) {
    stage = value;
    notifyListeners();
  }

  Future<void> start() async {
    if (_camera == null) return;
    if (!canStart && stage != CaptureStage.retryAuthorization) return;
    _timer?.cancel();
    _show(CaptureStage.authorizing);
    try {
      late Duration sentAt;
      final attempt = await _authorize(() {
        if (stopped) throw const CaptureStopped();
        sentAt = _now;
      });
      if (!api.current) return stop('APP_BACKGROUNDED');
      if (stopped) {
        unawaited(recovery.interrupt(api, attempt.id, _reason, verify: false));
        return;
      }
      _attempt = attempt;
      recovery.claim(attempt.id);
      // Include time in transit. A replay has its own serverTime and send instant.
      _taskEnd = sentAt + attempt.taskBudget;
      _startBy = sentAt + attempt.startBudget;
      _show(CaptureStage.opening);
      if (!_active()) return;
      _timer = Timer.periodic(
        const Duration(milliseconds: 100),
        (_) => _tick(),
      );
      final identity = await api.captureIdentity(attempt.id);
      if (!_active()) return;
      await _camera!.invokeMethod<void>('beginCapture', {
        ...identity,
        'captureSettings': attempt.settings,
        'startBudgetMs': (_startBy! - _now).inMilliseconds,
        'taskBudgetMs': (_taskEnd! - _now).inMilliseconds,
      });
      if (!_active()) return;
      _started = _now;
      remaining = attempt.settings['maxDurationSeconds']!;
      _commitments = CaptureCommitments(
        api: api,
        identity: identity,
        maxAge: Duration(seconds: attempt.settings['maxCommitmentAgeSeconds']!),
        now: () => _now,
        active: _active,
        onFailure: _commitmentFailed,
        onFinal: (action) {
          prompt = action;
          _show(CaptureStage.finalAction);
        },
      );
      _show(CaptureStage.waiting);
      final result = await _retry(
        () => api.start(attempt.id, () {
          if (stage != CaptureStage.waiting || !_active()) return false;
          _sentStart = true;
          return true;
        }),
      );
      if (!_active()) return;
      await _camera!.invokeMethod<void>('initialReceived');
      if (!_active()) return;
      prompt = result;
      partReady();
      _show(CaptureStage.initial);
    } catch (error) {
      if (stopped &&
          _attempt == null &&
          (isTemporaryCaptureError(error) || error is CaptureStopped)) {
        unawaited(recovery.abandonCreation(api, _creationKey, _reason));
        return;
      }
      if (stopped) return;
      if (_attempt == null && api.current && isTemporaryCaptureError(error)) {
        _show(CaptureStage.retryAuthorization);
      } else if (_attempt == null) {
        stop('CAMERA_START_FAILED', message: _denied(error));
      } else if (error is PlatformException) {
        interrupt(error.code);
      } else {
        stop(
          'CAMERA_START_FAILED',
          message: _denied(error),
          verify: _sentStart,
        );
      }
    }
  }

  void connectionLost() {
    if (!recording) return;
    _commitments?.networkLost();
    notifyListeners();
  }

  Future<void> connectionRestored() async {
    if (!stopped) await _commitments?.connectionRestored();
    if (recording) notifyListeners();
  }

  void partReady() {
    // INITIAL proves that start was accepted. Parts closed before that
    // response stay on disk, including those captured during a retry.
    if (!stopped && prompt != null) _commitments!.partReady();
  }

  void finishExercise() {
    if (stage != CaptureStage.exercise || !_active()) return;
    _show(CaptureStage.waitingFinal);
    _commitments!.finishExercise();
  }

  Future<void> confirmFinal() async {
    if (stage != CaptureStage.finalAction || !_active()) return;
    _show(CaptureStage.finishing);
    final queue = _commitments!;
    final id = _attempt!.id;
    try {
      await _camera!.invokeMethod<void>('finishCapture', {
        'finalPromptId': prompt!.id,
      });
      if (!_active()) return;
      await queue.drainClosedRecording();
      if (!_active()) return;
      _timer?.cancel();
      final result = await recovery.finish(
        api,
        queue.identity,
        _finishRemaining,
      );
      if (finishing) _closeFinished(api.current ? result : null);
    } on PlatformException catch (error) {
      if (!finishing) return;
      if (const {
        'capture_incomplete',
        'CAMERA_INTERRUPTED',
        'TASK_DEADLINE_PASSED',
        'CAPTURE_TIMEOUT',
        'MICROPHONE_INTERRUPTED',
        'DEVICE_OVERHEATED',
        'INSUFFICIENT_STORAGE',
        'SCREEN_LOCKED',
        'APP_BACKGROUNDED',
      }.contains(error.code)) {
        final reason = error.code == 'capture_incomplete'
            ? 'CAMERA_INTERRUPTED'
            : error.code;
        unawaited(recovery.interrupt(api, _attempt!.id, reason, verify: true));
        _closeFinished(
          const TaskNotice(
            'Recording interrupted before all parts were saved.',
          ),
        );
      } else {
        _closeFinished(CaptureRecovery.unknown);
      }
    } catch (error) {
      if (finishing) _commitmentFailed(error);
    } finally {
      recovery.release(id);
      if (notice == CaptureRecovery.unknown) recovery.recheck(api, id);
    }
  }

  Duration _finishRemaining() {
    if (!finishing || !api.current) return Duration.zero;
    final settings = _attempt!.settings;
    final captureEnd =
        _started! +
        Duration(
          seconds:
              settings['maxDurationSeconds']! +
              settings['finishGracePeriodSeconds']!,
        );
    final networkEnd =
        (_commitments!.lastAcceptedAt ?? _started!) +
        Duration(seconds: settings['networkTimeoutSeconds']!);
    final end = captureEnd < networkEnd ? captureEnd : networkEnd;
    return (end < _taskEnd! ? end : _taskEnd!) - _now;
  }

  void _closeFinished(TaskNotice? result) {
    _timer?.cancel();
    _commitments?.dispose();
    notice = result;
    _show(CaptureStage.stopped);
  }

  void _commitmentFailed(Object error) {
    if (finishing) {
      if (error is IdentityApiException &&
          error.code == 'commitment_conflict') {
        unawaited(
          recovery.interrupt(
            api,
            _attempt!.id,
            'COMMITMENT_CONFLICT',
            verify: true,
          ),
        );
      }
      _closeFinished(CaptureRecovery.unknown);
      return;
    }
    if (error is IdentityApiException &&
        error.statusCode == 409 &&
        error.code == 'commitment_conflict') {
      stop(
        'COMMITMENT_CONFLICT',
        message: const TaskNotice(
          'Conflicting video updates. Try recording again.',
        ),
      );
      return;
    }
    stop('CAMERA_INTERRUPTED', message: _denied(error), verify: true);
  }

  Future<CaptureAttempt> _authorize(void Function() onSend) async {
    try {
      return await api.create(_creationKey, onSend: onSend);
    } catch (error) {
      if (!isTemporaryCaptureError(error) || stopped || !api.current) rethrow;
      return api.create(_creationKey, onSend: onSend);
    }
  }

  Future<void> confirm() async {
    if (stage != CaptureStage.initial || !_active()) return;
    _show(CaptureStage.confirming);
    try {
      await _retry(
        () => api.complete(
          _attempt!.id,
          prompt!.id,
          () => stage == CaptureStage.confirming && _active(),
        ),
      );
      if (!_active()) return;
      _countdownAt = _now;
      countdown = _attempt!.settings['countdownSeconds']!;
      _show(CaptureStage.countdown);
    } catch (error) {
      if (!stopped) {
        stop('CAMERA_INTERRUPTED', message: _denied(error), verify: true);
      }
    }
  }

  Future<T> _retry<T>(Future<T> Function() send) async {
    final commitments = _commitments!;
    final result = Completer<({T value, int sentDuring})>();
    Timer? retry;
    _cancelRetry = () {
      if (!result.isCompleted) result.completeError(const CaptureStopped());
    };
    // Send again if a reply is slow. All replies still compete until the
    // operation's deadline, including the first one after a retry was sent.
    Future<void> request() async {
      if (result.isCompleted || !_active()) return;
      final next = Timer(const Duration(seconds: 3), request);
      retry = next;
      final sentDuring = commitments.outage;
      try {
        final value = await send();
        if (!result.isCompleted) {
          result.complete((value: value, sentDuring: sentDuring));
        }
      } catch (error) {
        if (result.isCompleted) return;
        if (!isTemporaryCaptureError(error)) {
          result.completeError(error);
        } else {
          commitments.connectionLost();
          if (next.isActive) {
            next.cancel();
            retry = Timer(const Duration(milliseconds: 500), request);
          }
        }
      }
    }

    try {
      unawaited(request());
      final response = await result.future;
      await commitments.requestSucceeded(response.sentDuring);
      return response.value;
    } finally {
      retry?.cancel();
      _cancelRetry = null;
    }
  }

  bool _active() {
    if (stopped) return false;
    if (finishing) {
      if (_finishRemaining() <= Duration.zero) {
        _closeFinished(api.current ? CaptureRecovery.unknown : null);
      }
      return finishing;
    }
    if (!api.current) {
      stop('APP_BACKGROUNDED');
      return false;
    }
    final now = _now;
    final settings = _attempt!.settings;
    final started = _started;
    if (now >= _taskEnd!) {
      interrupt('TASK_DEADLINE_PASSED');
    } else if (!_sentStart && now >= _startBy!) {
      stop(
        'CAMERA_START_FAILED',
        message: const TaskNotice(
          'The camera start deadline has passed. Try again.',
        ),
      );
    } else if (started != null) {
      final elapsed = now - started;
      if (elapsed.inSeconds >= settings['maxDurationSeconds']!) {
        stop(
          'CAPTURE_TIMEOUT',
          message: const TaskNotice('Recording time is up.'),
        );
      } else if (stage == CaptureStage.waiting &&
          elapsed.inSeconds >= settings['initialPromptTimeoutSeconds']!) {
        stop(
          'INITIAL_PROMPT_TIMEOUT',
          verify: _sentStart,
          message: const TaskNotice(
            'The first action did not arrive in time. Try again.',
          ),
        );
      } else if ((now - (_commitments?.lastAcceptedAt ?? started)).inSeconds >=
          settings['networkTimeoutSeconds']!) {
        stop(
          'NETWORK_TIMEOUT',
          message: const TaskNotice(
            'Recording interrupted. The server has not received video updates.',
          ),
        );
      }
    }
    return !stopped;
  }

  void _tick() {
    if (!_active() || !recording) return;
    final now = _now;
    final settings = _attempt!.settings;
    final seconds =
        settings['maxDurationSeconds']! - (now - _started!).inSeconds;
    final count = stage == CaptureStage.countdown
        ? settings['countdownSeconds']! - (now - _countdownAt!).inSeconds
        : 0;
    if (remaining == seconds && countdown == count) return;
    remaining = seconds;
    countdown = count;
    if (stage == CaptureStage.countdown && countdown <= 0) {
      stage = CaptureStage.exercise;
    }
    notifyListeners();
  }

  void interrupt(String code) {
    if (finishing) return;
    if (code == 'INITIAL_PROMPT_TIMEOUT') {
      stop(
        code,
        verify: _sentStart,
        message: const TaskNotice(
          'The first action did not arrive in time. Try again.',
        ),
      );
      return;
    }
    if (code == 'CAPTURE_TIMEOUT' || code == 'TASK_DEADLINE_PASSED') {
      stop(
        code,
        message: TaskNotice(
          code == 'CAPTURE_TIMEOUT'
              ? 'Recording time is up.'
              : 'Recording stopped. Checking task status.',
          refreshTasks: code == 'TASK_DEADLINE_PASSED',
        ),
      );
      return;
    }
    final reason = switch (code) {
      'INSUFFICIENT_STORAGE' ||
      'DEVICE_OVERHEATED' ||
      'MICROPHONE_INTERRUPTED' ||
      'CAMERA_INTERRUPTED' ||
      'APP_BACKGROUNDED' ||
      'SCREEN_LOCKED' => code,
      _ => 'CAMERA_START_FAILED',
    };
    final message = switch (code) {
      'INSUFFICIENT_STORAGE' => 'Not enough storage. Free up space or wait for the previous upload to finish.',
      'DEVICE_OVERHEATED' => 'Let your phone cool down and try again.',
      'LOW_BATTERY' => 'Connect your charger and try again.',
      'PERMISSION_DENIED' => taskPermissionsRequired.message,
      'MICROPHONE_INTERRUPTED' => 'The microphone was interrupted. Try again.',
      'APP_BACKGROUNDED' || 'SCREEN_LOCKED' =>
        'Recording stopped because the app left the foreground.',
      _ => 'The camera was interrupted. Try again.',
    };
    stop(
      reason,
      message: TaskNotice(message, showSettings: code == 'PERMISSION_DENIED'),
    );
  }

  String _reason = 'APP_BACKGROUNDED';
  void stop(String reason, {TaskNotice? message, bool verify = false}) {
    if (stopped) return;
    if (finishing) {
      _closeFinished(CaptureRecovery.unknown);
      return;
    }
    _timer?.cancel();
    _cancelRetry?.call();
    _commitments?.dispose();
    _reason = reason;
    final attempt = _attempt;
    if (stage == CaptureStage.retryAuthorization) {
      unawaited(recovery.abandonCreation(api, _creationKey, reason));
    } else if (attempt != null) {
      unawaited(
        recovery.interrupt(
          api,
          attempt.id,
          reason,
          verify: verify,
          stopped: _stopCamera(),
        ).whenComplete(() => recovery.release(attempt.id)),
      );
    }
    notice = message;
    _show(CaptureStage.stopped);
  }

  Future<void> _stopCamera() async {
    try {
      await _camera?.invokeMethod<void>('stopCapture');
    } on PlatformException {
      // The Android view also releases resources on pause/dispose.
    } on MissingPluginException {
      // The route may already have disposed the channel.
    }
  }

  @override
  void dispose() {
    stop('APP_BACKGROUNDED');
    super.dispose();
  }
}

TaskNotice _denied(Object error) => switch (error) {
  IdentityApiException(code: 'insufficient_time_to_start') => const TaskNotice(
    'Less than a minute remains. You cannot start a new recording.',
    blockStart: true,
  ),
  IdentityApiException(code: 'submission_already_exists') => const TaskNotice(
    'A recording was already submitted for this task.',
    blockStart: true,
  ),
  IdentityApiException(
    code: 'device_registration_required' || 'device_not_found',
  ) =>
    const TaskNotice('Register this device again to start recording.'),
  IdentityApiException(code: 'capture_start_timeout') => const TaskNotice(
    'The camera start deadline has passed. Try again.',
  ),
  IdentityApiException(code: 'idempotency_conflict') => const TaskNotice(
    'This recording request conflicts with an earlier one. Reopen the task.',
  ),
  _ => preparationError(error),
};
