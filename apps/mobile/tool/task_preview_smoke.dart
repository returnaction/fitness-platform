// Isolated Android acceptance entry point. Build only in a copy with a separate
// applicationId. Supply test/fixtures/my_tasks_boris.json as base64 TASKS.
import 'dart:convert';

import 'package:fitness_app/core/network/identity_api_client.dart';
import 'package:fitness_app/features/auth/auth_controller.dart';
import 'package:fitness_app/features/auth/auth_repository.dart';
import 'package:fitness_app/features/challenges/my_task_screen.dart';
import 'package:fitness_app/features/challenges/my_tasks.dart';
import 'package:fitness_app/features/challenges/my_tasks_controller.dart';
import 'package:fitness_app/features/challenges/my_tasks_list.dart';
import 'package:fitness_app/features/video_proof/registration_preparation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

class _Session implements AuthRepository {
  @override
  int get sessionGeneration => 1;

  @override
  Future<T> authenticatedRequest<T>(Future<T> Function(String) action) =>
      action('fixture');

  @override
  dynamic noSuchMethod(Invocation invocation) =>
      throw UnsupportedError('Offline');
}

class _Preparation implements IdentityApiClient {
  _Preparation(this.tasks);
  final MyTasksResponse tasks;

  @override
  Future<({int? status, Map<String, dynamic> body})> getWithStatus(
    String path, {
    required Map<String, String> headers,
  }) async {
    final id = path.split('/').reversed.elementAt(1);
    final selected = tasks.findTask(id)!;
    if (path != '/api/v1/video-proof/tasks/$id/preparation') {
      throw UnsupportedError('Unexpected request');
    }
    return (
      status: 200,
      body: <String, dynamic>{
        'taskId': id,
        'nextAction': 'PREVIEW',
        'maxDurationSeconds': const int.fromEnvironment(
          'DURATION',
          defaultValue: 600,
        ),
        'serverTime': tasks.serverTime.toIso8601String(),
        'deadlineAt': selected.group.deadlineAt.toIso8601String(),
      },
    );
  }

  @override
  dynamic noSuchMethod(Invocation invocation) =>
      throw UnsupportedError('Offline');
}

class _Registered implements DeviceRegistrations, RegistrationPreparation {
  @override
  RegistrationPreparation get current => this;

  @override
  Future<RegisteredDevice> ensureRegistered() async =>
      RegisteredDevice.fromResponse('00000000-0000-4000-8000-000000000001', {
        'deviceId': '00000000-0000-4000-8000-000000000002',
        'status': 'ACTIVE',
        'registeredAt': '2026-12-11T16:00:00Z',
      });

  @override
  dynamic noSuchMethod(Invocation invocation) =>
      throw UnsupportedError('Offline');
}

void main() {
  final tasks = MyTasksResponse.fromJson(
    jsonDecode(
      utf8.decode(base64Decode(const String.fromEnvironment('TASKS'))),
    ),
  );
  final controller = MyTasksController(() async => tasks, () => true)
    ..refresh();
  runApp(
    ProviderScope(
      overrides: [
        authRepositoryProvider.overrideWithValue(_Session()),
        identityApiClientProvider.overrideWithValue(_Preparation(tasks)),
        deviceRegistrationsProvider.overrideWithValue(_Registered()),
      ],
      child: MaterialApp(
        home: Builder(
          builder: (context) => Scaffold(
            appBar: AppBar(title: const Text('My Tasks · T009')),
            body: CustomScrollView(
              slivers: [
                MyTasksList(
                  controller: controller,
                  onOpen: (taskId, deadlineAt) => Navigator.push<void>(
                    context,
                    MaterialPageRoute<void>(
                      builder: (_) => MyTaskScreen(
                        controller: controller,
                        taskId: taskId,
                        deadlineAt: deadlineAt,
                      ),
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    ),
  );
}
