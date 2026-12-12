import 'package:flutter/material.dart';

import 'challenge_detail_screen.dart';
import 'my_tasks_controller.dart';
import 'my_tasks_list.dart';

class MyTaskScreen extends StatelessWidget {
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
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Exercise')),
    body: SafeArea(
      child: ValueListenableBuilder(
        valueListenable: controller,
        builder: (context, state, _) {
          if (state.connectionState != ConnectionState.done) {
            return const Center(child: CircularProgressIndicator());
          }
          if (state.hasError) {
            return ListView(
              padding: const EdgeInsets.all(20),
              children: [TaskReadError(state.error!, controller.refresh)],
            );
          }
          final response = state.requireData;
          final selected = response.findTask(taskId);
          if (selected == null) {
            final expired = !response.serverTime.isBefore(deadlineAt);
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
              FilledButton(
                onPressed: () {
                  ScaffoldMessenger.of(context)
                    ..hideCurrentSnackBar()
                    ..showSnackBar(
                      const SnackBar(
                        content: Text('Starting a task is not available yet.'),
                      ),
                    );
                },
                child: const Text('Start task'),
              ),
              OutlinedButton(
                onPressed: () => Navigator.push<void>(
                  context,
                  MaterialPageRoute<void>(
                    builder: (_) => ChallengeDetailScreen(
                      id: group.challengeId,
                      programOnly: true,
                      onUnavailable: controller.refresh,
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
