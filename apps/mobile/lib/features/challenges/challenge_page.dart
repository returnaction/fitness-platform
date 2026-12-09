import 'catalog.dart';

class ChallengePage {
  ChallengePage.fromJson(Json json)
    : items = [
        for (final item in json['items'] as List)
          ChallengeSummary.fromJson(item as Json),
      ],
      nextCursor = json['nextCursor'] as String?;

  final List<ChallengeSummary> items;
  final String? nextCursor;
}

class ChallengeSummary {
  ChallengeSummary.fromJson(Json json)
    : id = json['challengeId'] as String,
      title = json['title'] as String,
      mode = switch (json['mode']) {
        'GROUP' => 'Group',
        'HEAD_TO_HEAD' => 'Duel',
        _ => throw const FormatException('Unknown challenge mode.'),
      },
      joined = json['joined'] as int,
      maximum = json['maxParticipants'] as int?,
      stake = json['stakeAmount'] as int;

  final String id, title, mode;
  final int joined, stake;
  final int? maximum;
}
