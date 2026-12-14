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
  }) async {
    if (!api.current) return;
    final entry = _Interruption(api, id, reason);
    _pending[api.taskId] = entry;
    try {
      await _resolve(entry, verify);
    } catch (_) {
      // Unknown outcome. Retry signed GET when this task is opened again.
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
    final id = entry.id;
    if (!verify || await api.isOpen(id)) {
      try {
        await api.abort(id, entry.reason);
      } catch (error) {
        if (error is IdentityNetworkException ||
            error is IdentityApiException && (error.statusCode ?? 0) >= 500) {
          if (await api.isOpen(id)) await api.abort(id, entry.reason);
        } else {
          rethrow;
        }
      }
    }
  }
}

class _Interruption {
  _Interruption(this.api, this.id, this.reason);
  final CaptureRequests api;
  final String id;
  final String reason;
}
