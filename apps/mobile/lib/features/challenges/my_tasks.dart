import 'catalog.dart';
import 'challenge_detail.dart' show formatTaskGoal;

class MyTasksResponse {
  MyTasksResponse.fromJson(Json json)
    : serverTime = DateTime.parse(json['serverTime'] as String).toUtc(),
      items = List.unmodifiable(
        (json['items'] as List).cast<Json>().map(ChallengeTasks.fromJson),
      );

  final DateTime serverTime;
  final List<ChallengeTasks> items;

  ({ChallengeTasks group, MyTask task})? findTask(String taskId) {
    for (final group in items) {
      for (final task in group.tasks) {
        if (task.taskId == taskId) return (group: group, task: task);
      }
    }
    return null;
  }
}

class ChallengeTasks {
  ChallengeTasks.fromJson(Json json) : this._(json, json['currentDay'] as Json);

  ChallengeTasks._(Json json, Json day)
    : challengeId = json['challengeId'] as String,
      title = json['title'] as String,
      dayNumber = day['dayNumber'] as int,
      deadlineAt = DateTime.parse(day['deadlineAt'] as String).toUtc(),
      tasks = List.unmodifiable(
        (day['tasks'] as List).cast<Json>().map(MyTask.fromJson),
      ) {
    if (tasks.isEmpty) throw const FormatException('Empty task group.');
  }

  final String challengeId;
  final String title;
  final int dayNumber;
  final DateTime deadlineAt;
  final List<MyTask> tasks;
}

class MyTask {
  MyTask.fromJson(Json json)
    : taskId = json['taskId'] as String,
      exercise = json['exerciseName'] as String,
      variation = json['variationName'] as String,
      description = json['description'] as String,
      instructions = json['instructions'] as String,
      goal = formatTaskGoal(json['target'] as Json);

  final String taskId, exercise, variation, description, instructions, goal;
}
