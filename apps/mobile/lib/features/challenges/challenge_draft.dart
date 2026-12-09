import 'catalog.dart';

class ProgramTask {
  ProgramTask(
    this.exerciseId,
    this.variationId,
    this.metric,
    this.value,
    this.exerciseName,
    this.variationName,
  );
  final int exerciseId, variationId, value;
  final String metric, exerciseName, variationName;

  Json get fields => {
    'exerciseId': exerciseId,
    'variationId': variationId,
    'metric': metric,
    'targetValue': value,
  };
  Json toJson() => {
    ...fields,
    'exerciseName': exerciseName,
    'variationName': variationName,
  };
  factory ProgramTask.fromJson(Json json) => ProgramTask(
    json['exerciseId'],
    json['variationId'],
    json['metric'],
    json['targetValue'],
    json['exerciseName'],
    json['variationName'],
  );
  String get summary =>
      '$value ${metric == 'DURATION' ? 'seconds' : 'reps'} · $variationName';

  bool availableIn(ExerciseCatalog catalog) {
    final exercise = catalog.exercise(exerciseId);
    return exercise != null &&
        exercise.metric == metric &&
        exercise.variations.any((v) => v.id == variationId && v.accepts(value));
  }
}

class ChallengeDraft {
  static const scheduledAtField = 'start.scheduledAt';
  static const maxPlaces = 2147483647;
  ChallengeDraft(this.id);
  final String id;
  String title = '',
      description = '',
      mode = '',
      stake = '10',
      min = '3',
      max = '8';
  bool scheduled = false;
  DateTime? start;
  List<List<ProgramTask>> days = [[]];

  bool get duel => mode == 'HEAD_TO_HEAD';
  bool needsFutureStart(DateTime now) =>
      scheduled && !(start?.isAfter(now) ?? false);
  String get format => duel ? 'Duel' : 'Group';
  String get places => duel
      ? '2 participants'
      : max.isEmpty
      ? 'At least $min participants'
      : '$min–$max participants';

  Json toJson() => {
    'id': id,
    'title': title,
    'description': description,
    'mode': mode,
    'stake': stake,
    'min': min,
    'max': max,
    'scheduled': scheduled,
    'start': start?.toUtc().toIso8601String(),
    'days': [
      for (final day in days) [for (final task in day) task.toJson()],
    ],
  };

  factory ChallengeDraft.fromJson(Json json) => ChallengeDraft(json['id'])
    ..title = json['title']
    ..description = json['description']
    ..mode = json['mode']
    ..stake = json['stake']
    ..min = json['min']
    ..max = json['max']
    ..scheduled = json['scheduled']
    ..start = json['start'] == null
        ? null
        : DateTime.parse(json['start']).toLocal()
    ..days = [
      for (final day in json['days'] as List)
        [for (final task in day as List) ProgramTask.fromJson(task as Json)],
    ];

  ({String field, String message})? termsError(DateTime now) {
    if (mode != 'HEAD_TO_HEAD' && mode != 'GROUP') {
      return (field: 'mode', message: 'Choose a format.');
    }
    if (title.trim().isEmpty || title.length > 100) {
      return (field: 'title', message: 'Enter a title of 1–100 characters.');
    }
    if (description.length > 200) {
      return (
        field: 'description',
        message: 'Keep the description within 200 characters.',
      );
    }
    final amount = int.tryParse(stake);
    if (amount == null || amount < 1) {
      return (field: 'stakeAmount', message: 'Enter a positive whole stake.');
    }
    if (!duel) {
      final lower = int.tryParse(min), upper = int.tryParse(max);
      if (lower == null || lower < 2 || lower > maxPlaces) {
        return (
          field: 'participants.min',
          message: 'Enter at least 2 and at most 2147483647 places.',
        );
      }
      if (max.isNotEmpty &&
          (upper == null || upper < lower || upper > maxPlaces)) {
        return (
          field: 'participants.max',
          message: 'Maximum places must cover the minimum and fit within 2147483647.',
        );
      }
      if (!scheduled && max.isEmpty) {
        return (
          field: 'participants.max',
          message: 'Set a maximum for a start when full.',
        );
      }
    }
    if (needsFutureStart(now)) {
      return (field: scheduledAtField, message: 'Choose a future start time.');
    }
    return null;
  }

  Json payload() => {
    'title': title,
    if (description.isNotEmpty) 'description': description,
    'mode': mode,
    'visibility': 'PUBLIC',
    'stakeAmount': int.parse(stake),
    'participants': {
      'min': duel ? 2 : int.parse(min),
      'max': duel ? 2 : int.tryParse(max),
    },
    'start': {
      'mode': scheduled ? 'AT_SCHEDULE' : 'WHEN_FULL',
      if (scheduled) 'scheduledAt': start!.toUtc().toIso8601String(),
      'extension': {'maxCount': 0, 'intervalSeconds': null},
    },
    'days': [
      for (final (i, day) in days.indexed)
        {
          'dayNumber': i + 1,
          'tasks': [
            for (final (j, task) in day.indexed)
              {'position': j + 1, ...task.fields},
          ],
        },
    ],
  };
}
