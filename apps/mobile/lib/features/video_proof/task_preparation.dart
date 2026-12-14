import 'package:flutter/services.dart';
import 'package:uuid/uuid.dart';

import '../../core/network/identity_api_client.dart';
import '../../core/network/identity_api_error.dart';
import '../auth/auth_repository.dart';
import 'registration_challenge.dart';
import 'registration_preparation.dart';

const _permissions = MethodChannel('fitness/task_permissions');

enum TaskAction implements TaskPreparation {
  waiting,
  resume,
  verifying,
  uploaded,
}

class TaskPreview implements TaskPreparation {
  TaskPreview(
    this.maxDurationSeconds,
    this.timeLeft, {
    Duration Function()? elapsed,
  }) : elapsed = elapsed ?? _monotonicClock();

  final int maxDurationSeconds;
  final Duration timeLeft;
  final Duration Function() elapsed;

  static Duration Function() _monotonicClock() {
    final clock = Stopwatch()..start();
    return () => clock.elapsed;
  }
}

sealed class TaskPreparation {
  static TaskPreparation parse(String taskId, Map<String, dynamic> body) {
    if (body['taskId'] != taskId ||
        body['serverTime'] is! String ||
        body['deadlineAt'] is! String) {
      throw const FormatException('Invalid task preparation.');
    }
    final now = parseVideoProofInstant(body['serverTime']);
    final deadline = parseVideoProofInstant(body['deadlineAt']);

    switch (body) {
      case {'nextAction': 'PREVIEW', 'maxDurationSeconds': int duration}
          when body.length == 5 && duration > 0 && duration <= 0x7fffffff:
        return TaskPreview(duration, deadline.difference(now));
      case {'nextAction': 'WAIT_FOR_AUTHORIZATION', 'attemptId': String id}
          when body.length == 5 && Uuid.isValidUUID(fromString: id):
        return TaskAction.waiting;
      case {
            'nextAction': 'RESUME_UPLOAD',
            'attemptId': String id,
            'uploadDeadlineAt': String deadline,
          }
          when body.length == 6 && Uuid.isValidUUID(fromString: id):
        parseVideoProofInstant(deadline);
        return TaskAction.resume;
      case {'nextAction': 'VERIFYING'} when body.length == 4:
        return TaskAction.verifying;
      case {'nextAction': 'UPLOADED'} when body.length == 4:
        return TaskAction.uploaded;
      default:
        throw const FormatException('Invalid task action.');
    }
  }
}

Future<TaskPreparation> readTaskPreparation(
  AuthRepository auth,
  IdentityApiClient api,
  String taskId,
) async {
  final response = await auth.authenticatedRequest(
    (token) => api.getWithStatus(
      '/api/v1/video-proof/tasks/${Uri.encodeComponent(taskId)}/preparation',
      headers: {'Authorization': 'Bearer $token'},
    ),
  );
  if (response.status != 200) {
    throw const FormatException('Unexpected task preparation status.');
  }
  return TaskPreparation.parse(taskId, response.body);
}

Future<bool> requestTaskPermissions() async =>
    await _permissions.invokeMethod<bool>('request') == true;

Future<void> openTaskSettings() =>
    _permissions.invokeMethod<void>('openSettings');

const taskPermissionsRequired = TaskNotice(
  'Camera and microphone access is required.',
  showSettings: true,
);

class TaskNotice {
  const TaskNotice(
    this.message, {
    this.blockStart = false,
    this.refreshTasks = false,
    this.showSettings = false,
  });

  final String message;
  final bool blockStart;
  final bool refreshTasks;
  final bool showSettings;
}

TaskNotice preparationError(Object error) => switch (error) {
  RegistrationPreparationException(:final message) => TaskNotice(message),
  IdentityApiException(statusCode: 429, retryAfterSeconds: final seconds?) =>
    TaskNotice('Try again in $seconds seconds.'),
  IdentityApiException(statusCode: 404, code: 'task_not_found') ||
  IdentityApiException(
    statusCode: 409,
    code: 'task_unavailable',
  ) => const TaskNotice(
    'This task is no longer available.',
    blockStart: true,
    refreshTasks: true,
  ),
  IdentityApiException(statusCode: 409, code: 'task_deadline_passed') =>
    const TaskNotice(
      'This task has expired.',
      blockStart: true,
      refreshTasks: true,
    ),
  IdentityApiException(statusCode: 409, code: 'upload_deadline_passed') =>
    const TaskNotice(
      'The upload deadline has passed. You cannot record this task again.',
      blockStart: true,
    ),
  IdentityApiException(statusCode: 409, code: 'integrity_check_failed') =>
    const TaskNotice(
      'The video failed the integrity check. You cannot record this task again.',
      blockStart: true,
    ),
  IdentityApiException(statusCode: 409, code: 'proof_upload_denied') =>
    const TaskNotice(
      'The upload was denied. You cannot record this task again.',
      blockStart: true,
    ),
  IdentityApiException(statusCode: 409, code: 'capture_already_active') =>
    const TaskNotice(
      'A recording is already active for this task.',
      blockStart: true,
    ),
  IdentityApiException(code: 'device_revoked') => TaskNotice(
    RegistrationPreparationException.revoked.message,
    blockStart: true,
  ),
  IdentityApiException(
    code: 'device_attestation_failed' || 'invalid_device_signature',
  ) =>
    const TaskNotice('Device verification failed.'),
  _ => const TaskNotice('Could not prepare this task. Try again.'),
};
