import 'catalog.dart';
import 'challenge_page.dart';

class ChallengeDetail extends PublishedChallengeSummary {
  ChallengeDetail.fromJson(super.json)
    : description = json['description'] as String?,
      minimum = json['minParticipants'] as int,
      days = [for (final day in json['days'] as List) ChallengeDay(day)],
      participants = [
        for (final p in json['participants'] as List)
          (nickname: p['nickname'] as String, creator: p['isCreator'] as bool),
      ],
      super.fromJson();

  final String? description;
  final int minimum;
  final List<ChallengeDay> days;
  final List<({String nickname, bool creator})> participants;

  String? get closedReason {
    if (status == ChallengeStatus.active) return 'Challenge already started';
    if (status == ChallengeStatus.cancelled) {
      return '$joined joined. $minimum needed to start.';
    }
    if (maximum != null && joined >= maximum!) return 'No places available';
    return null;
  }
}

class ChallengeDay {
  ChallengeDay(Json day)
    : number = day['dayNumber'] as int,
      opensAt = _localTime(day['opensAt'] as String?),
      deadlineAt = _localTime(day['deadlineAt'] as String?),
      exercises = [for (final task in day['tasks'] as List) _exercise(task)];
  final int number;
  final DateTime? opensAt, deadlineAt;
  final List<({String exercise, String variation, String goal})> exercises;

  static DateTime? _localTime(String? value) =>
      value == null ? null : DateTime.parse(value).toLocal();

  static ({String exercise, String variation, String goal}) _exercise(
    Json task,
  ) => (
    exercise: task['exerciseName'] as String,
    variation: task['variationName'] as String,
    goal: formatTaskGoal(task['target'] as Json),
  );
}

String formatTaskGoal(Json target) {
  final unit = switch ((target['metric'], target['unit'])) {
    ('REPETITIONS', 'REP') => 'reps',
    ('DURATION', 'SECOND') => 'seconds',
    _ => throw const FormatException('Unknown exercise goal.'),
  };
  return '${target['value'] as int} $unit';
}
