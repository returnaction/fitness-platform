import 'package:fitness_app/features/challenges/catalog.dart';
import 'package:fitness_app/features/moderation/review_editor.dart';
import 'package:fitness_app/features/moderation/review_models.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

Json exercise(
  int id,
  String name,
  String metric,
  Map<int, String> variations,
) => {
  'id': id,
  'name': name,
  'description': 'Описание',
  'metric': metric,
  'defaultVariationId': variations.keys.first,
  'variations': [
    for (final entry in variations.entries)
      {
        'id': entry.key,
        'name': entry.value,
        'description': 'Описание',
        'instructions': 'Инструкция',
        'minTarget': 10,
        'maxTarget': 100,
        'targetStep': 5,
      },
  ],
};

const grips = {
  2: 'Обычные',
  3: 'Ноги на возвышении',
  4: 'Узкий хват',
  5: 'Широкий хват',
  6: 'С колен',
};

final catalog = ExerciseCatalog({
  'categories': [
    {
      'name': 'Упражнения',
      'exercises': [
        exercise(2, 'Отжимания', 'REPETITIONS', grips),
        exercise(1, 'Приседания', 'REPETITIONS', {1: 'Обычные'}),
        exercise(6, 'Планка', 'DURATION', {12: 'На предплечьях'}),
      ],
    },
  ],
});

ReviewTask pushUps(int variant, int target) => ReviewTask(
  exerciseId: 2,
  variationId: variant,
  exerciseName: 'Отжимания',
  variationName: grips[variant]!,
  description: 'Описание',
  instructions: 'Инструкция',
  target: ReviewTarget(value: target, unit: 'REP'),
);
const plank = ReviewTask(
  exerciseId: 6,
  variationId: 12,
  exerciseName: 'Планка',
  variationName: 'На предплечьях',
  description: 'Описание',
  instructions: 'Инструкция',
  target: ReviewTarget(value: 60, unit: 'SECOND'),
);
const hint = Observation(
  exerciseId: 2,
  variationId: 2,
  value: 28,
  unit: 'REP',
  technique: 'INCORRECT',
);

void main() {
  late Observation observed;
  final field = find.byKey(const Key('review-value'));

  // Rich clues are only fixtures. T002 limits real SUCCESS to a REP count.
  Future<void> start(
    WidgetTester tester, {
    ReviewTask? task,
    String? status = 'SUCCESS',
    Observation? ai = hint,
  }) async {
    final review = ReviewCase(
      caseId: 'case',
      version: 1,
      assetId: 'asset',
      task: task ?? pushUps(2, 30),
      aiStatus: status,
      ai: ai,
    );
    observed = ai ?? const Observation();
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: SingleChildScrollView(
            padding: const EdgeInsets.all(16),
            child: StatefulBuilder(
              builder: (_, update) => Column(
                children: [
                  ReviewEditor(
                    review: review,
                    catalog: catalog,
                    observed: observed,
                    onChanged: (value) => update(() => observed = value),
                  ),
                  ReviewChanges(
                    review: review,
                    catalog: catalog,
                    observed: observed,
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }

  Future<void> pick(WidgetTester tester, String id, String text) async {
    await tester.tap(find.byKey(Key('review-$id')));
    await tester.pumpAndSettle();
    await tester.tap(find.text(text).last);
    await tester.pumpAndSettle();
  }

  testWidgets('v2 compares three columns and resets all three corrections', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(320, 720);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await start(tester, task: pushUps(4, 30));
    final headers = [
      'Требуется',
      'Определил ИИ',
      'Модератор',
    ].map((text) => tester.getCenter(find.text(text))).toList();
    expect(headers[0].dx, lessThan(headers[1].dx));
    expect(headers[1].dx, lessThan(headers[2].dx));
    expect(headers[0].dy, closeTo(headers[2].dy, 1));
    expect(find.text('30 раз'), findsOneWidget);
    expect(find.text('28 раз'), findsOneWidget);
    expect(find.text('Оценка оставлена без изменений.'), findsOneWidget);
    await tester.tap(find.byKey(const Key('review-variation')));
    await tester.pumpAndSettle();
    for (final name in grips.values) {
      expect(find.text(name), findsWidgets);
    }
    await tester.tap(find.text('Узкий хват').last);
    await tester.pumpAndSettle();
    for (final label in ['Уменьшить', 'Увеличить', 'Увеличить', 'Увеличить']) {
      await tester.tap(find.byTooltip(label));
      await tester.pump();
    }
    await pick(tester, 'technique', 'Правильная');
    expect(observed.value, 30);
    expect(observed.unit, 'REP');
    expect(observed.variationId, 4);
    expect(observed.technique, 'CORRECT');
    expect(find.text('Исправлено полей — 3'), findsOneWidget);
    expect(find.text('Обычные → Узкий хват'), findsOneWidget);
    expect(find.text('28 раз → 30 раз'), findsOneWidget);
    expect(find.text('Нарушена → Правильная'), findsOneWidget);
    expect(find.text('28 раз'), findsOneWidget);
    await tester.tap(find.text('Сбросить'));
    await tester.pumpAndSettle();
    expect(observed, same(hint));
    expect(tester.widget<TextField>(field).controller!.text, '28');
    expect(find.text('Исправления'), findsNothing);
  });

  testWidgets('v2 corrects 55 seconds and can remove a measurement', (
    tester,
  ) async {
    await start(
      tester,
      task: plank,
      ai: const Observation(
        exerciseId: 6,
        variationId: 12,
        value: 55,
        unit: 'SECOND',
        technique: 'CORRECT',
      ),
    );
    await tester.enterText(field, '60');
    await tester.pump();
    expect(find.text('55 сек → 60 сек'), findsOneWidget);
    expect(observed.unit, 'SECOND');
    expect(observed.value, 60);
    await tester.enterText(field, '');
    await tester.pump();
    expect(find.text('55 сек → —'), findsOneWidget);
    expect(observed.value, isNull);
    expect(observed.unit, isNull);
    expect(observed.technique, 'CORRECT');
  });

  testWidgets('v2 keeps the original hints separate from the task', (
    tester,
  ) async {
    // Task, suggested variation, measured value and technique from the prototype.
    for (final (task, variant, value, technique) in [
      (pushUps(3, 15), 3, 15, 'CORRECT'),
      (pushUps(5, 20), 4, 20, 'CORRECT'),
      (pushUps(2, 30), 2, 28, 'CORRECT'),
      (pushUps(2, 30), 2, 30, 'INCORRECT'),
      (plank, 12, 47, 'CORRECT'),
    ]) {
      final ai = Observation(
        exerciseId: task.exerciseId,
        variationId: variant,
        value: value,
        unit: task.target.unit,
        technique: technique,
      );
      await start(tester, task: task, ai: ai);
      expect(find.text(task.variationName), findsWidgets);
      expect(find.text(task.target.label), findsWidgets);
      expect(
        find.text(variant == 12 ? 'На предплечьях' : grips[variant]!),
        findsWidgets,
      );
      expect(
        find.text(technique == 'CORRECT' ? 'Правильная' : 'Нарушена'),
        findsWidgets,
      );
      expect(tester.widget<TextField>(field).controller!.text, '$value');
      expect(find.text('Исправления'), findsNothing);
      expect(observed, same(ai));
    }
  });

  testWidgets(
    'exercise controls variations and measurement independently from snapshot',
    (tester) async {
      await start(tester);
      await pick(tester, 'exercise', 'Планка');
      expect(observed.exerciseId, 6);
      expect(observed.variationId, 12);
      expect(observed.technique, isNull);
      expect(observed.value, isNull);
      expect(observed.unit, isNull);
      expect(find.text('На предплечьях'), findsOneWidget);
      expect(find.text('30 раз'), findsOneWidget);
      expect(find.text('28 раз'), findsOneWidget);
      await tester.enterText(field, '987');
      await tester.pump();
      expect(observed.unit, 'SECOND');
      expect(observed.value, 987);
      expect(find.text('28 раз → 987 сек'), findsOneWidget);
      await pick(tester, 'exercise', 'Приседания');
      expect(observed.variationId, 1);
      expect(observed.value, isNull);
      await pick(tester, 'exercise', 'Отжимания');
      expect(observed.variationId, isNull);
      await pick(tester, 'variation', 'Ноги на возвышении');
      expect(observed.variationId, 3);
      await pick(tester, 'variation', 'Не определено');
      expect(observed.variationId, isNull);
    },
  );

  for (final (status, message) in [
    ('DISABLED', 'ИИ выключен'),
    ('NOT_RECOGNIZED', 'ИИ не распознал движение'),
    (null, 'Для этого задания анализ не предусмотрен'),
  ]) {
    testWidgets('$message allows manual assessment with no default zero', (
      tester,
    ) async {
      await start(
        tester,
        task: status == null
            ? pushUps(4, 30)
            : pushUps(2, status == 'DISABLED' ? 10 : 30),
        ai: null,
        status: status,
      );
      expect(find.text(message), findsOneWidget);
      expect(tester.widget<TextField>(field).controller!.text, isEmpty);
      expect(observed.value, isNull);
      expect(observed.exerciseId, isNull);
      await pick(tester, 'exercise', 'Отжимания');
      await pick(tester, 'variation', 'Обычные');
      await pick(tester, 'technique', 'Нарушена');
      await tester.enterText(field, '30');
      await tester.pump();
      expect(observed.exerciseId, 2);
      expect(observed.variationId, 2);
      expect(observed.technique, 'INCORRECT');
      expect(observed.unit, 'REP');
      expect(observed.value, 30);
      expect(find.text('— → 30 раз'), findsOneWidget);
      await tester.tap(find.text('Сбросить'));
      await tester.pump();
      expect(observed.value, isNull);
      expect(observed.exerciseId, isNull);
      expect(observed.unit, isNull);
    });
  }

  testWidgets('a real zero remains distinct from missing data', (tester) async {
    await start(tester, ai: const Observation(value: 0, unit: 'REP'));
    expect(find.text('0 раз'), findsOneWidget);
    expect(find.text('Выбрать'), findsNWidgets(3));
    expect(observed.exerciseId, isNull);
    expect(observed.variationId, isNull);
    expect(observed.technique, isNull);
    expect(tester.widget<TextField>(field).controller!.text, '0');
    await tester.tap(find.byTooltip('Уменьшить'));
    await tester.pump();
    expect(observed.value, 0);
    for (final input in ['-1', '1.1', '9223372036854775808']) {
      await tester.enterText(field, input);
      await tester.pump();
      expect(observed.value, 0);
    }
    await tester.enterText(field, '');
    await tester.pump();
    expect(observed.value, isNull);
    expect(observed.unit, isNull);
  });
}
