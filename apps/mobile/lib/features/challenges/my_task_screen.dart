import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../auth/auth_controller.dart';
import '../video_proof/registration_preparation.dart';
import '../video_proof/task_preparation.dart';
import 'challenge_detail_screen.dart';
import 'my_tasks_controller.dart';
import 'my_tasks_list.dart';

class MyTaskScreen extends ConsumerStatefulWidget {
  const MyTaskScreen({
    super.key,
    required this.controller,
    required this.taskId,
    required this.deadlineAt,
  });

  final MyTasksController controller;
  final String taskId;
  final DateTime deadlineAt;

  @override
  ConsumerState<MyTaskScreen> createState() => _MyTaskScreenState();
}

class _MyTaskScreenState extends ConsumerState<MyTaskScreen> {
  bool _preparing = false;
  TaskNotice? _notice;

  Future<void> _start() async {
    if (_preparing || _notice?.blockStart == true) return;
    final auth = ref.read(authRepositoryProvider);
    final generation = auth.sessionGeneration;
    final route = ModalRoute.of(context);
    bool active() =>
        mounted &&
        route?.isCurrent == true &&
        generation == auth.sessionGeneration;

    setState(() {
      _preparing = true;
      _notice = const TaskNotice('Preparing task…');
    });
    TaskNotice? result;
    try {
      final action = await readTaskPreparation(
        auth,
        ref.read(identityApiClientProvider),
        widget.taskId,
      );
      if (!active()) return;
      result = switch (action) {
        TaskAction.preview => await _prepareDevice(active),
        TaskAction.waiting => const TaskNotice('Waiting for authorization.'),
        TaskAction.resume => const TaskNotice('Resume upload.'),
        TaskAction.verifying => const TaskNotice('Verification in progress.'),
        TaskAction.uploaded => const TaskNotice(
          'Video uploaded.',
          blockStart: true,
        ),
      };
    } catch (error) {
      if (!active()) return;
      result = preparationError(error);
      if (result.refreshTasks) await widget.controller.refresh();
    } finally {
      if (mounted) {
        setState(() {
          _preparing = false;
          _notice = active() ? result : null;
        });
      }
    }
  }

  Future<TaskNotice?> _prepareDevice(bool Function() active) async {
    final tasks = widget.controller;
    final taskId = widget.taskId;
    bool available() =>
        active() &&
        tasks.value.connectionState == ConnectionState.done &&
        tasks.value.data?.findTask(taskId) != null;

    // The timer can refresh My Tasks during either the GET or the Android dialog.
    await tasks.refreshing;
    if (!available()) return null;
    final granted = await requestTaskPermissions();
    await tasks.refreshing;
    if (!available()) return null;
    if (!granted) {
      return const TaskNotice('Camera and microphone access is required.');
    }
    await ref.read(deviceRegistrationsProvider).current.ensureRegistered();
    return const TaskNotice('Device registered. Recording has not started.');
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Exercise')),
    body: SafeArea(
      child: ValueListenableBuilder(
        valueListenable: widget.controller,
        builder: (context, state, _) {
          if (state.connectionState != ConnectionState.done) {
            return const Center(child: CircularProgressIndicator());
          }
          if (state.hasError) {
            return ListView(
              padding: const EdgeInsets.all(20),
              children: [
                TaskReadError(state.error!, widget.controller.refresh),
              ],
            );
          }
          final response = state.requireData;
          final selected = response.findTask(widget.taskId);
          if (selected == null) {
            final expired = !response.serverTime.isBefore(widget.deadlineAt);
            return Center(
              child: Padding(
                padding: const EdgeInsets.all(20),
                child: Text(
                  expired
                      ? 'This task has expired.'
                      : 'This task is no longer available.',
                ),
              ),
            );
          }

          final (:group, :task) = selected;
          final styles = Theme.of(context).textTheme;
          final due = taskDeadline(context, group.deadlineAt);
          return ListView(
            padding: const EdgeInsets.all(20),
            children: [
              Text(group.title, style: styles.titleLarge),
              Text('Day ${group.dayNumber} · $due'),
              const SizedBox(height: 20),
              Text(task.exercise, style: styles.headlineSmall),
              Text(task.variation),
              Text('Goal: ${task.goal}', style: styles.titleLarge),
              if (task.description.isNotEmpty) Text(task.description),
              const SizedBox(height: 16),
              Text('Instructions', style: styles.titleMedium),
              Text(task.instructions),
              const SizedBox(height: 24),
              if (_notice case final notice?) Text(notice.message),
              FilledButton(
                onPressed: _preparing || _notice?.blockStart == true
                    ? null
                    : _start,
                child: const Text('Start task'),
              ),
              OutlinedButton(
                onPressed: _preparing
                    ? null
                    : () => Navigator.push<void>(
                        context,
                        MaterialPageRoute<void>(
                          builder: (_) => ChallengeDetailScreen(
                            id: group.challengeId,
                            programOnly: true,
                            onUnavailable: widget.controller.refresh,
                          ),
                        ),
                      ),
                child: const Text('Full program'),
              ),
            ],
          );
        },
      ),
    ),
  );
}
