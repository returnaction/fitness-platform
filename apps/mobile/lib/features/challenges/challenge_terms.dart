import 'dart:math' as math;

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
    this.dateValidationAttempt = 0,
  });
  final ChallengeDraft draft;
  final VoidCallback onChange, refreshBalance;
  final int? balance;
  final String? fieldError, message;
  final int dateValidationAttempt;

  @override
  State<ChallengeTerms> createState() => _ChallengeTermsState();
}

class _ChallengeTermsState extends State<ChallengeTerms>
    with SingleTickerProviderStateMixin {
  ChallengeDraft get draft => widget.draft;
  late final amount = TextEditingController(text: draft.stake);
  late final minimum = TextEditingController(text: draft.min);
  late final maximum = TextEditingController(text: draft.max);
  final dateFieldKey = GlobalKey();
  late final shake = AnimationController(
    vsync: this,
    duration: const Duration(milliseconds: 320),
  );
  String? get dateError =>
      draft.scheduled && widget.fieldError == ChallengeDraft.scheduledAtField
      ? widget.message
      : null;

  @override
  void initState() {
    super.initState();
    if (dateError != null) revealDateError();
  }

  @override
  void didUpdateWidget(ChallengeTerms oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (dateError != null &&
        widget.dateValidationAttempt != oldWidget.dateValidationAttempt) {
      revealDateError();
    }
  }

  void revealDateError() {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted || dateError == null) return;
      final fieldContext = dateFieldKey.currentContext;
      if (fieldContext == null) return;
      Scrollable.ensureVisible(fieldContext, alignment: 0.5);
      if (!MediaQuery.disableAnimationsOf(context)) shake.forward(from: 0);
    });
  }

  @override
  void dispose() {
    shake.dispose();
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
        const SizedBox(height: 16),
        Text('Start', style: Theme.of(context).textTheme.titleMedium),
        const SizedBox(height: 8),
        IntrinsicHeight(
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              startButton(false, 'When full'),
              const SizedBox(width: 8),
              startButton(true, 'At a scheduled time'),
            ],
          ),
        ),
        if (draft.scheduled) ...[
          const SizedBox(height: 8),
          Column(
            key: dateFieldKey,
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              AnimatedBuilder(
                animation: shake,
                builder: (_, child) {
                  final t = shake.value;
                  return Transform.translate(
                    offset: Offset(
                      dateError == null
                          ? 0
                          : 5 * (1 - t) * math.sin(4 * math.pi * t),
                      0,
                    ),
                    child: child,
                  );
                },
                child: OutlinedButton.icon(
                  style: dateError == null
                      ? null
                      : OutlinedButton.styleFrom(
                          foregroundColor: Theme.of(context).colorScheme.error,
                          side: BorderSide(
                            color: Theme.of(context).colorScheme.error,
                          ),
                        ),
                  onPressed: pickStart,
                  icon: const Icon(Icons.calendar_today_outlined, size: 18),
                  label: Text(
                    draft.start == null
                        ? 'Choose date and time'
                        : localStart(draft.start!),
                  ),
                ),
              ),
              if (dateError case final message?) ...[
                const SizedBox(height: 4),
                Semantics(
                  liveRegion: true,
                  child: Text(
                    message,
                    style: TextStyle(
                      color: Theme.of(context).colorScheme.error,
                    ),
                  ),
                ),
              ],
            ],
          ),
        ],
        const SizedBox(height: 16),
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

  Widget startButton(bool scheduled, String label) {
    final selected = draft.scheduled == scheduled;
    final colors = Theme.of(context).colorScheme;
    return Expanded(
      child: Semantics(
        selected: selected,
        inMutuallyExclusiveGroup: true,
        child: OutlinedButton(
          style: OutlinedButton.styleFrom(
            minimumSize: const Size(0, 52),
            padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 8),
            backgroundColor: selected ? colors.primary : colors.surface,
            foregroundColor: selected ? colors.onPrimary : colors.onSurface,
            side: BorderSide(color: selected ? colors.primary : colors.outline),
            shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(8),
            ),
          ),
          onPressed: () {
            if (selected) return;
            draft.scheduled = scheduled;
            widget.onChange();
          },
          child: Row(
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              if (selected) ...[
                const Icon(Icons.check, size: 18),
                const SizedBox(width: 6),
              ],
              Flexible(child: Text(label, textAlign: TextAlign.center)),
            ],
          ),
        ),
      ),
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
