import 'catalog.dart';

class JoinAttempt {
  JoinAttempt({
    required this.key,
    required this.challengeId,
    required this.title,
    required this.stake,
  });
  final String key, challengeId, title;
  final int stake;
  String status = 'SENDING';
  String? operationId, code;
  bool get finished => status == 'SUCCEEDED' || status == 'FAILED';

  Json toJson() => {
    'key': key,
    'challengeId': challengeId,
    'title': title,
    'stake': stake,
    'status': status,
    'operationId': operationId,
    'code': code,
  };
  factory JoinAttempt.fromJson(Json json) =>
      JoinAttempt(
          key: json['key'],
          challengeId: json['challengeId'],
          title: json['title'],
          stake: json['stake'],
        )
        ..status = json['status']
        ..operationId = json['operationId']
        ..code = json['code'];
}

String joinReason(String? code) => switch (code) {
  'insufficient_coins' => 'Not enough coins',
  'already_joined' => 'You already participate',
  'challenge_full' => 'Another player took the last place',
  'recruitment_closed' || 'scheduled_start_passed' => 'Recruitment closed',
  'challenge_not_found' => 'Challenge not found',
  'stake_already_reserved' =>
    'A stake is already reserved. This entry was declined.',
  'join_in_progress' => 'Another entry is being checked',
  'idempotency_key_conflict' || 'operation_not_found' => 'Entry status unknown',
  _ => 'Entry declined',
};
