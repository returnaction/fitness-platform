import 'package:flutter/material.dart';

import 'challenge_draft.dart';
import 'quantity_field.dart';

class ChallengeTerms extends StatefulWidget {
  const ChallengeTerms({
    super.key,
    required this.draft,
    required this.onChange,
    required this.balance,
    required this.refreshBalance,
    this.fieldError,
    this.message,
  });
  final ChallengeDraft draft;
  final VoidCallback onChange, refreshBalance;
  final int? balance;
  final String? fieldError, message;

  @override
  State<ChallengeTerms> createState() => _ChallengeTermsState();
}

class _ChallengeTermsState extends State<ChallengeTerms> {
  ChallengeDraft get draft => widget.draft;
  late final amount = TextEditingController(text: draft.stake);
  late final minimum = TextEditingController(text: draft.min);
  late final maximum = TextEditingController(text: draft.max);

  @override
  void dispose() {
    amount.dispose();
    minimum.dispose();
    maximum.dispose();
    super.dispose();
  }

  Future<void> pickStart() async {
    final now = DateTime.now();
    final initial = draft.start != null && draft.start!.isAfter(now)
        ? draft.start!
        : now;
    final date = await showDatePicker(
      context: context,
      firstDate: DateUtils.dateOnly(now),
      lastDate: DateTime(9999, 12, 31),
      initialDate: initial,
    );
    if (!mounted || date == null) return;
    final time = await showTimePicker(
      context: context,
      initialTime: TimeOfDay.fromDateTime(initial),
    );
    if (!mounted || time == null) return;
    draft.start = DateTime(
      date.year,
      date.month,
      date.day,
      time.hour,
      time.minute,
    );
    widget.onChange();
  }

  Widget field(
    String path,
    String label,
    String value,
    ValueChanged<String> change, {
    int? limit,
  }) => TextFormField(
    key: ValueKey(label),
    initialValue: value,
    maxLength: limit,
    decoration: InputDecoration(
      labelText: label,
      errorText: widget.fieldError == path ? widget.message : null,
    ),
    onChanged: (v) {
      change(v);
      widget.onChange();
    },
  );

  @override
  Widget build(BuildContext context) {
    final coins = int.tryParse(draft.stake);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Text(draft.format, style: Theme.of(context).textTheme.titleLarge),
        const Text('Public challenge'),
        field(
          'title',
          'Title',
          draft.title,
          (v) => draft.title = v,
          limit: 100,
        ),
        field(
          'description',
          'Description (optional)',
          draft.description,
          (v) => draft.description = v,
          limit: 200,
        ),
        if (draft.duel)
          const Text('2 places, including you')
        else ...[
          Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Expanded(
                child: QuantityField(
                  controller: minimum,
                  label: 'Minimum places',
                  quantity: 'minimum places',
                  labelAbove: true,
                  first: 2,
                  last: (int.tryParse(draft.max) ?? ChallengeDraft.maxPlaces)
                      .clamp(2, ChallengeDraft.maxPlaces),
                  step: 1,
                  onChanged: (v) {
                    draft.min = v;
                    widget.onChange();
                  },
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: QuantityField(
                  controller: maximum,
                  label: 'Maximum places',
                  quantity: 'maximum places',
                  labelAbove: true,
                  first: (int.tryParse(draft.min) ?? 2).clamp(
                    2,
                    ChallengeDraft.maxPlaces,
                  ),
                  last: ChallengeDraft.maxPlaces,
                  step: 1,
                  onChanged: (v) {
                    draft.max = v;
                    widget.onChange();
                  },
                ),
              ),
            ],
          ),
          Text(
            draft.scheduled
                ? 'Including you. Leave maximum blank for no limit.'
                : 'Including you',
          ),
          if (widget.fieldError == 'participants.min' ||
              widget.fieldError == 'participants.max')
            Text(
              widget.message!,
              style: TextStyle(color: Theme.of(context).colorScheme.error),
            ),
        ],
        DropdownButtonFormField<bool>(
          isExpanded: true,
          initialValue: draft.scheduled,
          decoration: const InputDecoration(labelText: 'Start'),
          items: const [
            DropdownMenuItem(value: false, child: Text('When full')),
            DropdownMenuItem(value: true, child: Text('At a scheduled time')),
          ],
          onChanged: (v) {
            draft.scheduled = v!;
            widget.onChange();
          },
        ),
        if (draft.scheduled)
          OutlinedButton(
            onPressed: pickStart,
            child: Text(
              draft.start == null
                  ? 'Choose date and time'
                  : localStart(draft.start!),
            ),
          ),
        const SizedBox(height: 16),
        if (widget.fieldError == 'start.scheduledAt') Text(widget.message!),
        const Text('Stake per participant, coins'),
        QuantityField(
          controller: amount,
          label: 'Stake',
          quantity: 'stake',
          first: 1,
          last: 9223372036854775807,
          step: 1,
          error: widget.fieldError == 'stakeAmount' ? widget.message : null,
          onChanged: (text) {
            draft.stake = text;
            widget.onChange();
          },
        ),
        Row(
          children: [
            Expanded(
              child: Text(
                widget.balance == null
                    ? 'Balance unavailable'
                    : 'Available: ${widget.balance} coins',
              ),
            ),
            IconButton(
              tooltip: 'Refresh balance',
              onPressed: widget.refreshBalance,
              icon: const Icon(Icons.refresh),
            ),
          ],
        ),
        if (coins != null && widget.balance != null && coins > widget.balance!)
          Text('Short by ${coins - widget.balance!} coins.'),
      ],
    );
  }
}

String localStart(DateTime value) {
  final date = value.toLocal();
  final offset = date.timeZoneOffset;
  final minutes = offset.inMinutes.abs();
  String pad(int n) => n.toString().padLeft(2, '0');
  return '${date.year}-${pad(date.month)}-${pad(date.day)} ${pad(date.hour)}:${pad(date.minute)} '
      '${date.timeZoneName} (UTC${offset.isNegative ? '-' : '+'}${pad(minutes ~/ 60)}:${pad(minutes % 60)})';
}
