import 'catalog.dart';

class ChallengePage {
  ChallengePage.fromJson(Json json, {bool personal = false})
    : items = [
        for (final item in json['items'] as List)
          if (personal)
            MyChallengeSummary.fromJson(item as Json)
          else
            ChallengeSummary.fromJson(item as Json),
      ],
      nextCursor = json['nextCursor'] as String?;

  final List<ChallengeSummary> items;
  final String? nextCursor;
}

enum ChallengeSection { find, mine }

enum ParticipationStatus {
  joined,
  active,
  awaitingDecision,
  eliminated;

  static ParticipationStatus parse(Object? value) => switch (value) {
    'JOINED' => joined,
    'ACTIVE' => active,
    'AWAITING_DECISION' => awaitingDecision,
    'ELIMINATED' => eliminated,
    _ => throw const FormatException('Unknown participation status.'),
  };
}

class MyChallengeSummary extends ChallengeSummary {
  MyChallengeSummary.fromJson(super.json)
    : statusLabel = switch (json['status']) {
        'OPEN' => 'Awaiting start',
        'ACTIVE' => 'In progress',
        _ => throw const FormatException('Unknown challenge status.'),
      },
      participation = ParticipationStatus.parse(json['participationStatus']),
      creator = json['isCreator'] as bool,
      super.fromJson();

  final String statusLabel;
  final ParticipationStatus participation;
  final bool creator;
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
