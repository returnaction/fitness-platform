import 'package:flutter/material.dart';

import 'challenge_repository.dart' show challengeError;
import 'challenge_time.dart';
import 'my_tasks.dart';
import 'my_tasks_controller.dart';

String taskDeadline(BuildContext context, DateTime utc) =>
    'Due ${formatChallengeTime(context, utc.toLocal())}';

class TaskReadError extends StatelessWidget {
  const TaskReadError(this.error, this.retry, {super.key});

  final Object error;
  final VoidCallback retry;

  @override
  Widget build(BuildContext context) => Column(
    mainAxisSize: MainAxisSize.min,
    children: [
      Text(challengeError(error)),
      TextButton(onPressed: retry, child: const Text('Retry')),
    ],
  );
}

class MyTasksList extends StatelessWidget {
  const MyTasksList({
    super.key,
    required this.controller,
    required this.onOpen,
  });

  final MyTasksController controller;
  final void Function(String taskId, DateTime deadlineAt) onOpen;

  @override
  Widget build(BuildContext context) => ValueListenableBuilder(
    valueListenable: controller,
    builder: (context, state, _) {
      final loading = state.connectionState != ConnectionState.done;
      final groups = state.data?.items;
      if (loading && (groups == null || groups.isEmpty)) {
        return const SliverToBoxAdapter(child: LinearProgressIndicator());
      }
      if (state.hasError) {
        return SliverToBoxAdapter(
          child: TaskReadError(state.error!, controller.refresh),
        );
      }
      final items = state.requireData.items;
      if (items.isEmpty) {
        return const SliverToBoxAdapter(
          child: Text('No tasks right now. Pull down to refresh.'),
        );
      }
      return SliverList.builder(
        itemCount: items.length,
        itemBuilder: (context, index) => _group(context, items[index], loading),
      );
    },
  );

  Widget _group(BuildContext context, ChallengeTasks group, bool loading) {
    final due = taskDeadline(context, group.deadlineAt);
    return Card(
      key: ValueKey(group.challengeId),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          if (loading) const LinearProgressIndicator(),
          ListTile(
            title: Text(group.title),
            subtitle: Text('Day ${group.dayNumber} · $due'),
          ),
          for (final task in group.tasks)
            ListTile(
              key: ValueKey(task.taskId),
              title: Text(task.exercise),
              subtitle: Text('${task.variation} · ${task.goal}'),
              trailing: const Icon(Icons.chevron_right),
              enabled: !loading,
              onTap: loading
                  ? null
                  : () => onOpen(task.taskId, group.deadlineAt),
            ),
        ],
      ),
    );
  }
}
