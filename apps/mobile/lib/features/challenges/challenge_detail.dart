import 'catalog.dart';
import 'challenge_page.dart';

class ChallengeDetail extends ChallengeSummary {
  ChallengeDetail.fromJson(super.json)
    : description = json['description'] as String?,
      active = switch (json['status']) {
        'OPEN' => false,
        'ACTIVE' => true,
        _ => throw const FormatException('Unknown challenge status.'),
      },
      scheduledStart = switch (json['startMode']) {
        'WHEN_FULL' => null,
        'AT_SCHEDULE' => DateTime.parse(
          json['scheduledAt'] as String,
        ).toLocal(),
        _ => throw const FormatException('Unknown start mode.'),
      },
      days = [for (final day in json['days'] as List) ChallengeDay(day)],
      participants = [
        for (final p in json['participants'] as List)
          (nickname: p['nickname'] as String, creator: p['isCreator'] as bool),
      ],
      super.fromJson();

  final String? description;
  final bool active;
  final DateTime? scheduledStart;
  final List<ChallengeDay> days;
  final List<({String nickname, bool creator})> participants;

  String? get closedReason {
    if (active) return 'Challenge already started';
    if (maximum != null && joined >= maximum!) return 'No places available';
    return null;
  }
}

class ChallengeDay {
  ChallengeDay(Json day)
    : number = day['dayNumber'] as int,
      exercises = [for (final task in day['tasks'] as List) _exercise(task)];
  final int number;
  final List<({String exercise, String variation, String goal})> exercises;

  static ({String exercise, String variation, String goal}) _exercise(
    Json task,
  ) {
    final target = task['target'] as Json;
    final unit = switch ((target['metric'], target['unit'])) {
      ('REPETITIONS', 'REP') => 'reps',
      ('DURATION', 'SECOND') => 'seconds',
      _ => throw const FormatException('Unknown exercise goal.'),
    };
    return (
      exercise: task['exerciseName'] as String,
      variation: task['variationName'] as String,
      goal: '${target['value'] as int} $unit',
    );
  }
}
