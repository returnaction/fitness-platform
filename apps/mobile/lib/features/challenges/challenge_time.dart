import 'package:flutter/material.dart';

String formatChallengeTime(BuildContext context, DateTime localTime) {
  final date = MaterialLocalizations.of(context).formatMediumDate(localTime);
  final time = TimeOfDay.fromDateTime(localTime).format(context);
  return '$date · $time';
}

String challengeStartCondition(
  BuildContext context,
  DateTime? scheduledStart,
) => scheduledStart == null
    ? 'Starts when full'
    : 'Scheduled start: ${formatChallengeTime(context, scheduledStart)}';
