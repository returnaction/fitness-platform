import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../auth/auth_controller.dart';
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
  String? _message;

  Future<void> _start() async {
    if (_preparing) return;
    final auth = ref.read(authRepositoryProvider);
    final generation = auth.sessionGeneration;
    final route = ModalRoute.of(context);
    bool active() {
      if (!mounted ||
          route?.isCurrent != true ||
          generation != auth.sessionGeneration) {
        return false;
      }
      // The deadline timer may have refreshed My Tasks while Android was asking for access.
      final state = widget.controller.value;
      return state.connectionState == ConnectionState.done &&
          state.data?.findTask(widget.taskId) != null;
    }

    setState(() {
      _preparing = true;
      _message = 'Preparing task…';
    });
    String? message;
    try {
      message = await prepareTask(ref, widget.taskId, active);
    } catch (error) {
      message = preparationError(error);
    }
    if (!mounted) return;
    setState(() {
      _preparing = false;
      _message = active() ? message : null;
    });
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
              if (_message case final message?) Text(message),
              FilledButton(
                onPressed: _preparing ? null : _start,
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
