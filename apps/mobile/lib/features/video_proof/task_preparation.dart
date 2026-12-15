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

// Only Video Proof can establish completion. The byte counters merely
// describe progress, including the init fragment, at the last confirmation.
class UploadNotice extends TaskNotice {
  const UploadNotice(
    this.action, {
    this.progress,
    this.localQueue = true,
    this.partLost = false,
  }) : assert(action != TaskAction.waiting),
       super(
         action == TaskAction.uploaded
             ? 'Фрагменты загружены'
             : action == TaskAction.verifying
             ? 'Проверяем доставку видео'
             : partLost
             ? 'Фрагмент утрачен. Завершить загрузку невозможно.'
             : 'Загружаем видео',
         blockStart: true,
       );

  final TaskAction action;
  final bool localQueue;
  final bool partLost;
  final ({int bytes, int totalBytes, int parts, int totalParts})? progress;

  static UploadNotice? fromWorker(Map args) {
    final action = switch (args['status']) {
      'UPLOADING' => TaskAction.resume,
      'VERIFYING' => TaskAction.verifying,
      'UPLOADED' => TaskAction.uploaded,
      _ => null,
    };
    final bytes = args['confirmedBytes'];
    final totalBytes = args['totalBytes'];
    final parts = args['confirmedParts'];
    final totalParts = args['totalParts'];
    if (action == null ||
        bytes is! int ||
        totalBytes is! int ||
        parts is! int ||
        totalParts is! int ||
        totalBytes <= 0 ||
        bytes < 0 ||
        bytes > totalBytes ||
        totalParts < 2 ||
        parts < 0 ||
        parts > totalParts ||
        (bytes == 0) != (parts == 0) ||
        (bytes == totalBytes) != (parts == totalParts) ||
        action == TaskAction.uploaded && parts != totalParts) {
      return null;
    }
    return UploadNotice(
      action,
      progress: (
        bytes: bytes,
        totalBytes: totalBytes,
        parts: parts,
        totalParts: totalParts,
      ),
    );
  }
}

const uploadDeadlineFailure = 'Не удалось загрузить видео в установленный срок';
const uploadIntegrityFailure = 'Не удалось подтвердить целостность записи';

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
      '$uploadDeadlineFailure. Повторная запись недоступна.',
      blockStart: true,
    ),
  IdentityApiException(statusCode: 409, code: 'integrity_check_failed') =>
    const TaskNotice(
      '$uploadIntegrityFailure. Повторная запись недоступна.',
      blockStart: true,
    ),
  IdentityApiException(statusCode: 409, code: 'proof_upload_denied') =>
    const TaskNotice(
      'Загрузка отклонена. Повторная запись недоступна.',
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
