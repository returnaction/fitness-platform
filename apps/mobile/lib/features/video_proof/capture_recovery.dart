import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/network/identity_api_error.dart';
import 'capture_requests.dart';

// The same player can leave the route while start or abort is in flight.
final captureRecoveryProvider = Provider((ref) => CaptureRecovery());

class CaptureRecovery {
  final _pending = <String, _Interruption>{};

  Future<void> interrupt(
    CaptureRequests api,
    String id,
    String reason, {
    required bool verify,
  }) => _remember(_Interruption(api, reason, () async => id), verify);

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
    if (verify && await api.openState(id) == null) return;
    try {
      await api.abort(id, entry.reason);
    } catch (error) {
      final earlyDeadline =
          entry.reason == 'TASK_DEADLINE_PASSED' &&
          error is IdentityApiException &&
          error.statusCode == 409 &&
          error.code == 'invalid_capture_state';
      if (!earlyDeadline && !isTemporaryCaptureError(error)) rethrow;
      final state = await api.openState(id);
      if (state == null) return;
      // The phone has already released both streams. The server decides
      // whether the deadline has passed when committing this interruption.
      final interruption = state == 'AUTHORIZED'
          ? 'CAMERA_START_FAILED'
          : 'CAMERA_INTERRUPTED';
      await api.abort(id, earlyDeadline ? interruption : entry.reason);
    }
  }
}

class _Interruption {
  _Interruption(this.api, this.reason, this.attemptId);
  final CaptureRequests api;
  final Future<String?> Function() attemptId;
  final String reason;
}
