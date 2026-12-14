import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/network/identity_api_error.dart';
import '../auth/auth_controller.dart';
import 'registration_challenge.dart';
import 'registration_preparation.dart';

const _permissions = MethodChannel('fitness/task_permissions');

Future<String?> prepareTask(
  WidgetRef ref,
  String taskId,
  bool Function() active,
) async {
  final auth = ref.read(authRepositoryProvider);
  final api = ref.read(identityApiClientProvider);
  final body = await auth.authenticatedRequest(
    (token) => api.get(
      '/api/v1/video-proof/tasks/${Uri.encodeComponent(taskId)}/preparation',
      headers: {'Authorization': 'Bearer $token'},
    ),
  );
  if (!active()) return null;
  if (body['taskId'] != taskId) throw const FormatException('Unexpected task.');
  switch (body['nextAction']) {
    case 'WAIT_FOR_AUTHORIZATION':
      return 'Waiting for authorization.';
    case 'RESUME_UPLOAD':
      return 'Resume upload.';
    case 'VERIFYING':
      return 'Verification in progress.';
    case 'UPLOADED':
      return 'Video uploaded.';
    case 'PREVIEW':
      _validatePreview(body);
    default:
      throw const FormatException('Unknown task action.');
  }

  final granted = await _permissions.invokeMethod<bool>('request');
  if (!active()) return null;
  if (granted != true) return 'Camera and microphone access is required.';
  await ref.read(deviceRegistrationsProvider).current.ensureRegistered();
  return 'Device registered. Recording has not started.';
}

void _validatePreview(Map<String, dynamic> body) {
  if (body
      case {
        'serverTime': String server,
        'deadlineAt': String deadline,
        'maxDurationSeconds': int duration,
      }
      when body.length == 5 && duration > 0) {
    parseVideoProofInstant(server);
    parseVideoProofInstant(deadline);
    return;
  }
  throw const FormatException('Invalid preview response.');
}

String preparationError(Object error) => switch (error) {
  RegistrationPreparationException(:final message) => message,
  IdentityApiException(statusCode: 429, retryAfterSeconds: final seconds?) =>
    'Try again in $seconds seconds.',
  IdentityApiException(code: 'task_not_found' || 'task_unavailable') =>
    'This task is no longer available.',
  IdentityApiException(code: 'task_deadline_passed') =>
    'This task has expired.',
  IdentityApiException(code: 'device_revoked') =>
    RegistrationPreparationException.revoked.message,
  IdentityApiException(
    code: 'device_attestation_failed' || 'invalid_device_signature',
  ) =>
    'Device verification failed.',
  _ => 'Could not prepare this task. Try again.',
};
