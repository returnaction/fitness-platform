import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/network/identity_api_client.dart';
import '../../core/network/identity_api_error.dart';
import '../auth/auth_repository.dart';
import 'capture_commitments.dart';
import 'capture_requests.dart';
import 'registration_preparation.dart';

// The same player can leave the route while start or abort is in flight.
final captureRecoveryProvider = Provider((ref) => CaptureRecovery());

class CaptureRecovery {
  final _pending = <String, _Interruption>{};

  // A task can disappear from My Tasks before the player returns. A status
  // read does not require camera permissions or a new device registration.
  Future<void> checkStoredAttempts(
    AuthRepository auth,
    IdentityApiClient client,
    String account,
  ) async {
    final generation = auth.sessionGeneration;
    final List<dynamic>? attempts;
    try {
      attempts = await CaptureCommitments.channel.invokeListMethod<dynamic>(
        'storedAttempts',
        {'accountId': account},
      );
    } on MissingPluginException {
      return;
    } on PlatformException {
      return;
    }
    for (final item in attempts ?? const []) {
      if (auth.sessionGeneration != generation) return;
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
        await _openState(api, id);
      } on Exception {
        // No confirmed terminal state. Keep the files for the next visit.
        continue;
      }
    }
  }

  Future<void> interrupt(
    CaptureRequests api,
    String id,
    String reason, {
    required bool verify,
    Future<void>? stopped,
  }) => _remember(_Interruption(api, reason, () async => id, stopped), verify);

  // A process restart can recover the disk queue, never a live recording.
  Future<void> restore(CaptureRequests api) async {
    final ids = await CaptureCommitments.channel.invokeListMethod<String>(
      'interruptedAttempts',
      await api.captureIdentity(),
    );
    for (final id in ids!) {
      if (!api.current) return;
      await _resolve(
        _Interruption(api, 'CAMERA_INTERRUPTED', () async => id),
        true,
      );
    }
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
    if (verify && await _openState(api, id, entry.stopped) == null) return;
    try {
      await api.abort(id, entry.reason);
    } catch (error) {
      final earlyDeadline =
          entry.reason == 'TASK_DEADLINE_PASSED' &&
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
      await api.abort(id, earlyDeadline ? interruption : entry.reason);
    }
    await _deleteParts(api, id, entry.stopped);
  }

  Future<String?> _openState(
    CaptureRequests api,
    String id, [
    Future<void>? stopped,
  ]) async {
    final state = await api.state(id);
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
