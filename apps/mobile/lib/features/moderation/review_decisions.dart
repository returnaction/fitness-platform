import 'package:flutter/material.dart';

import '../challenges/catalog.dart';
import 'review_editor.dart';
import 'review_models.dart';

enum Verdict {
  approve(
    'APPROVE',
    'Засчитать',
    'Цель выполнена',
    Icons.check,
    Color(0xff19765c),
    Colors.white,
  ),
  fail(
    'DISAPPROVE_WRONG_EXERCISE_OR_REPS',
    'Не выполнено',
    'Без апелляции',
    Icons.close,
    Color(0xffecedf6),
    Color(0xff384368),
  ),
  technique(
    'DISAPPROVE_TECHNIQUE',
    'Нарушена техника',
    'Апелляция · 24 ч',
    Icons.warning_amber,
    Color(0xfffff0d6),
    Color(0xff884d14),
  ),
  reject(
    'REJECT_UNSUITABLE_CONTENT',
    'Reject',
    'Без апелляции',
    Icons.outlined_flag,
    Color(0xffffe5e8),
    Color(0xffa52c46),
  );

  const Verdict(
    this.code,
    this.label,
    this.note,
    this.icon,
    this.background,
    this.foreground,
  );
  final String code, label, note;
  final IconData icon;
  final Color background, foreground;

  String get outcome => switch (this) {
    approve => 'Если допуск останется в силе, задание будет засчитано. Апелляция не требуется.',
    fail => 'При действующем допуске участник выбывает без права на апелляцию.',
    technique => 'При действующем допуске участник может подать апелляцию в течение 24 часов с момента решения, если другие обязательные задания дня не провалены.',
    reject => 'При действующем допуске участник выбывает без права на апелляцию. Видео не будет показано другим участникам и не попадёт в обучение.',
  };
}

class ReviewActions extends StatelessWidget {
  const ReviewActions({super.key, required this.onChoose});
  final ValueChanged<Verdict>? onChoose;

  @override
  Widget build(BuildContext context) => Container(
    padding: const EdgeInsets.fromLTRB(12, 8, 12, 10),
    decoration: const BoxDecoration(
      border: Border(top: BorderSide(color: Color(0xffe6e7ef))),
    ),
    child: Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        const Row(
          children: [
            Expanded(
              child: Text(
                'Решение',
                style: TextStyle(fontSize: 16, fontWeight: FontWeight.w600),
              ),
            ),
            Flexible(
              flex: 2,
              child: Text(
                'Выбор за модератором',
                style: TextStyle(color: Color(0xff5d6682), fontSize: 12),
              ),
            ),
          ],
        ),
        for (final pair in [
          [Verdict.approve, Verdict.fail],
          [Verdict.technique, Verdict.reject],
        ]) ...[
          const SizedBox(height: 8),
          IntrinsicHeight(
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              spacing: 8,
              children: [
                for (final choice in pair)
                  Expanded(
                    child: FilledButton(
                      style: FilledButton.styleFrom(
                        backgroundColor: choice.background,
                        foregroundColor: choice.foreground,
                        shape: RoundedRectangleBorder(
                          borderRadius: BorderRadius.circular(16),
                        ),
                        minimumSize: const Size(0, 60),
                        padding: const EdgeInsets.symmetric(
                          horizontal: 4,
                          vertical: 6,
                        ),
                      ),
                      onPressed: onChoose == null
                          ? null
                          : () => onChoose!(choice),
                      child: Column(
                        mainAxisAlignment: MainAxisAlignment.center,
                        children: [
                          Row(
                            mainAxisAlignment: MainAxisAlignment.center,
                            spacing: 4,
                            children: [
                              Icon(choice.icon, size: 17),
                              Flexible(
                                child: Text(
                                  choice.label,
                                  textAlign: TextAlign.center,
                                  style: const TextStyle(
                                    fontWeight: FontWeight.w600,
                                    fontSize: 13,
                                  ),
                                ),
                              ),
                            ],
                          ),
                          Text(
                            choice.note,
                            style: const TextStyle(fontSize: 11),
                            textAlign: TextAlign.center,
                          ),
                        ],
                      ),
                    ),
                  ),
              ],
            ),
          ),
        ],
      ],
    ),
  );
}

Future<String?> chooseReason(BuildContext context) {
  String? selected;
  return showModalBottomSheet<String>(
    context: context,
    useSafeArea: true,
    builder: (context) => StatefulBuilder(
      builder: (context, update) => SafeArea(
        child: SingleChildScrollView(
          padding: const EdgeInsets.all(18),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                'Почему не выполнено?',
                style: Theme.of(context).textTheme.titleLarge,
              ),
              const Text('Выберите причину отказа. Апелляция недоступна.'),
              for (final reason in const [
                'Другое упражнение',
                'Другой вариант',
                'Мало повторений',
                'Не выдержано время',
              ])
                ListTile(
                  title: Text(reason),
                  selected: selected == reason,
                  trailing: selected == reason ? const Icon(Icons.check) : null,
                  onTap: () => update(() => selected = reason),
                ),
              FilledButton(
                onPressed: selected == null
                    ? null
                    : () => Navigator.pop(context, selected),
                child: const Text('Подтвердить отказ'),
              ),
              TextButton(
                onPressed: () => Navigator.pop(context),
                child: const Text('Отмена'),
              ),
            ],
          ),
        ),
      ),
    ),
  );
}

class ReviewReceipt extends StatelessWidget {
  const ReviewReceipt({
    super.key,
    required this.review,
    required this.catalog,
    required this.decision,
  });
  final ReviewCase review;
  final ExerciseCatalog catalog;
  final Decision decision;

  @override
  Widget build(BuildContext context) {
    final choice = Verdict.values.singleWhere(
      (value) => value.code == decision.verdict,
    );
    final task = review.task;
    return SingleChildScrollView(
      padding: const EdgeInsets.all(22),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: 16,
        children: [
          Container(
            padding: const EdgeInsets.all(16),
            decoration: BoxDecoration(
              color: choice.background,
              borderRadius: BorderRadius.circular(22),
            ),
            child: Icon(choice.icon, size: 34, color: choice.foreground),
          ),
          Text(
            'Решение сохранено',
            style: Theme.of(context).textTheme.headlineSmall,
          ),
          Text(
            decision.reason ?? choice.label,
            style: Theme.of(context).textTheme.titleMedium,
          ),
          Text(choice.outcome),
          Container(
            width: double.infinity,
            decoration: BoxDecoration(
              color: const Color(0xffeef0fa),
              borderRadius: BorderRadius.circular(18),
            ),
            padding: const EdgeInsets.all(16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              spacing: 6,
              children: [
                Text('${task.exerciseName} · ${task.variationName}'),
                Text('Цель · ${task.target.label}'),
                if (decision.observed case final observed?)
                  ReviewObservation(catalog: catalog, observed: observed),
              ],
            ),
          ),
          if (decision.observed case final observed?)
            ReviewChanges(review: review, catalog: catalog, observed: observed),
          SizedBox(
            width: double.infinity,
            child: FilledButton(
              onPressed: () => Navigator.pop(context),
              child: const Text('К очереди'),
            ),
          ),
        ],
      ),
    );
  }
}
