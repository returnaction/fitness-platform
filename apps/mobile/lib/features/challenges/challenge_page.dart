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

enum ChallengeSection { find, mine, tasks }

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

enum ChallengeStatus {
  open('Awaiting start'),
  active('In progress'),
  cancelled('Cancelled. Not enough participants');

  const ChallengeStatus(this.label);
  final String label;
}

class PublishedChallengeSummary extends ChallengeSummary {
  PublishedChallengeSummary.fromJson(super.json)
    : status = switch (json['status']) {
        'OPEN' => ChallengeStatus.open,
        'ACTIVE' => ChallengeStatus.active,
        'CANCELLED' => ChallengeStatus.cancelled,
        _ => throw const FormatException('Unknown challenge status.'),
      },
      scheduledStart = switch (json['startMode']) {
        'WHEN_FULL' => null,
        'AT_SCHEDULE' => DateTime.parse(
          json['scheduledAt'] as String,
        ).toLocal(),
        _ => throw const FormatException('Unknown start mode.'),
      },
      refundLabel = switch (json['myRefundStatus']) {
        'PENDING' => 'Returning your stake: ${json['stakeAmount']} coins',
        'REFUNDED' => 'Your stake was returned: ${json['stakeAmount']} coins',
        null => null,
        _ => throw const FormatException('Unknown refund status.'),
      },
      super.fromJson();

  final ChallengeStatus status;
  final DateTime? scheduledStart;
  final String? refundLabel;
}

class MyChallengeSummary extends PublishedChallengeSummary {
  MyChallengeSummary.fromJson(super.json)
    : participation = ParticipationStatus.parse(json['participationStatus']),
      creator = json['isCreator'] as bool,
      super.fromJson();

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
