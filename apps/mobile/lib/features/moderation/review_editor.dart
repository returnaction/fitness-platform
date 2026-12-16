import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../challenges/catalog.dart';
import 'review_models.dart';

const _techniques = {'CORRECT': 'Правильная', 'INCORRECT': 'Нарушена'};
const _blue = Color(0xff344f9e);
const _green = Color(0xff147055);

String _unit(String unit) => unit == 'SECOND' ? 'сек' : 'раз';

String? _measurement(Observation value) =>
    value.value == null ? null : '${value.value} ${_unit(value.unit!)}';

CatalogExercise? _exercise(ExerciseCatalog catalog, int? id) =>
    id == null ? null : catalog.exercise(id);

String? _variationName(ExerciseCatalog catalog, Observation value) =>
    _exercise(catalog, value.exerciseId)?.variations
        .where((variation) => variation.id == value.variationId)
        .firstOrNull
        ?.name;

Map<String, String> _changes(
  ExerciseCatalog catalog,
  Observation ai,
  Observation observed,
) {
  String difference(String? from, String? to) =>
      '${from ?? '—'} → ${to ?? '—'}';
  return {
    if (ai.exerciseId != observed.exerciseId)
      'Упражнение': difference(
        _exercise(catalog, ai.exerciseId)?.name,
        _exercise(catalog, observed.exerciseId)?.name,
      ),
    if (ai.variationId != observed.variationId)
      'Вариант': difference(
        _variationName(catalog, ai),
        _variationName(catalog, observed),
      ),
    if (ai.value != observed.value || ai.unit != observed.unit)
      'Результат': difference(_measurement(ai), _measurement(observed)),
    if (ai.technique != observed.technique)
      'Техника': difference(
        _techniques[ai.technique],
        _techniques[observed.technique],
      ),
  };
}

class ReviewEditor extends StatelessWidget {
  const ReviewEditor({
    super.key,
    required this.review,
    required this.catalog,
    required this.observed,
    required this.onChanged,
  });

  final ReviewCase review;
  final ExerciseCatalog catalog;
  final Observation observed;
  final ValueChanged<Observation> onChanged;

  void _selectExercise(int? id) {
    if (observed.exerciseId == id) return;
    final variants = _exercise(catalog, id)?.variations;
    onChanged(
      Observation(
        exerciseId: id,
        variationId: variants?.length == 1 ? variants!.single.id : null,
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final task = review.task;
    final ai = review.ai ?? const Observation();
    final count = _changes(catalog, ai, observed).length;
    final status = aiMessage(review.aiStatus);
    final exercise = _exercise(catalog, observed.exerciseId);
    final unit = switch (exercise?.metric) {
      'DURATION' => 'SECOND',
      'REPETITIONS' => 'REP',
      _ => observed.unit ?? task.target.unit,
    };

    return Column(
      children: [
        Container(
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(16),
            border: Border.all(color: const Color(0xffdfe4f2)),
            color: Colors.white,
          ),
          clipBehavior: Clip.antiAlias,
          child: Table(
            defaultVerticalAlignment:
                TableCellVerticalAlignment.intrinsicHeight,
            columnWidths: const {
              0: FlexColumnWidth(30),
              1: FlexColumnWidth(29),
              2: FlexColumnWidth(41),
            },
            border: const TableBorder(
              horizontalInside: BorderSide(color: Color(0xffe8ebf3)),
              verticalInside: BorderSide(color: Color(0xffeef0f6)),
            ),
            children: [
              TableRow(
                children: [
                  _heading('Требуется'),
                  _heading('Определил ИИ'),
                  _heading('Модератор', editable: true),
                ],
              ),
              _row(
                'Упражнение',
                task.exerciseName,
                _exercise(catalog, ai.exerciseId)?.name,
                mismatch: ai.exerciseId != task.exerciseId,
                changed: observed.exerciseId != ai.exerciseId,
                input: _picker<int>(
                  'exercise',
                  'Упражнение',
                  observed.exerciseId,
                  {
                    for (final category in catalog.categories)
                      for (final option in category.exercises)
                        option.id: option.name,
                  },
                  _selectExercise,
                ),
              ),
              _row(
                'Вариант',
                task.variationName,
                _variationName(catalog, ai),
                mismatch: ai.variationId != task.variationId,
                changed: observed.variationId != ai.variationId,
                input: _picker<int>(
                  'variation',
                  'Вариант',
                  observed.variationId,
                  {
                    if (exercise != null)
                      for (final option in exercise.variations)
                        option.id: option.name,
                  },
                  (id) => onChanged(
                    Observation(
                      exerciseId: observed.exerciseId,
                      variationId: id,
                      value: observed.value,
                      unit: observed.unit,
                      technique: observed.technique,
                    ),
                  ),
                ),
              ),
              _row(
                task.target.unit == 'SECOND' ? 'Время' : 'Повторения',
                task.target.label,
                _measurement(ai),
                mismatch:
                    task.target.value != ai.value ||
                    task.target.unit != ai.unit,
                changed: ai.value != observed.value || ai.unit != observed.unit,
                input: _MeasurementInput(
                  value: observed.value,
                  unit: unit,
                  onChanged: (value) => onChanged(
                    Observation(
                      exerciseId: observed.exerciseId,
                      variationId: observed.variationId,
                      value: value,
                      unit: value == null ? null : unit,
                      technique: observed.technique,
                    ),
                  ),
                ),
              ),
              _row(
                'Техника',
                'Правильная',
                _techniques[ai.technique],
                mismatch: ai.technique != 'CORRECT',
                changed: observed.technique != ai.technique,
                input: _picker<String>(
                  'technique',
                  'Техника',
                  observed.technique,
                  _techniques,
                  (technique) => onChanged(
                    Observation(
                      exerciseId: observed.exerciseId,
                      variationId: observed.variationId,
                      value: observed.value,
                      unit: observed.unit,
                      technique: technique,
                    ),
                  ),
                ),
              ),
            ],
          ),
        ),
        Padding(
          padding: const EdgeInsets.symmetric(vertical: 6),
          child: Row(
            children: [
              const Icon(Icons.auto_awesome_outlined, size: 16, color: _blue),
              const SizedBox(width: 6),
              Expanded(
                child: DefaultTextStyle.merge(
                  style: TextStyle(
                    fontSize: 12,
                    color: count == 0 ? _blue : _green,
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      if (status != null) Text(status),
                      Text(
                        count > 0
                            ? 'Исправлено полей — $count'
                            : status != null
                            ? 'Можно ввести результат вручную.'
                            : 'Подсказку можно подтвердить или исправить.',
                      ),
                    ],
                  ),
                ),
              ),
              if (count > 0)
                TextButton(
                  onPressed: () => onChanged(ai),
                  child: const Text('Сбросить'),
                ),
            ],
          ),
        ),
      ],
    );
  }
}

Widget _heading(String label, {bool editable = false}) => Container(
  padding: const EdgeInsets.symmetric(vertical: 8, horizontal: 2),
  color: editable ? const Color(0xffe2e9ff) : const Color(0xffeef1fa),
  alignment: Alignment.center,
  child: Text(
    label,
    textAlign: TextAlign.center,
    style: TextStyle(
      fontSize: 12,
      fontWeight: FontWeight.w700,
      color: editable ? _blue : const Color(0xff4d5876),
    ),
  ),
);

TableRow _row(
  String field,
  String target,
  String? ai, {
  required bool mismatch,
  required bool changed,
  required Widget input,
}) {
  final highlight = mismatch && ai != null;
  return TableRow(
    children: [
      Padding(
        padding: const EdgeInsets.all(3),
        child: Column(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            Text(
              field,
              textAlign: TextAlign.center,
              style: const TextStyle(fontSize: 11, color: Color(0xff697590)),
            ),
            Text(
              target,
              textAlign: TextAlign.center,
              style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w600),
            ),
          ],
        ),
      ),
      Container(
        alignment: Alignment.center,
        padding: const EdgeInsets.all(3),
        color: highlight ? const Color(0xfffff5e5) : null,
        child: Text(
          ai ?? '—',
          textAlign: TextAlign.center,
          style: TextStyle(
            fontSize: 13,
            fontWeight: FontWeight.w600,
            color: highlight
                ? const Color(0xffa25416)
                : const Color(0xff53617b),
          ),
        ),
      ),
      Container(
        alignment: Alignment.center,
        padding: const EdgeInsets.all(4),
        color: const Color(0xfff1f5ff),
        child: Container(
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(9),
            border: Border.all(
              color: changed
                  ? const Color(0xff6fae99)
                  : const Color(0xffd3ddf8),
            ),
            color: changed ? const Color(0xfff1fcf8) : Colors.white,
          ),
          child: DefaultTextStyle.merge(
            style: TextStyle(
              fontSize: 12,
              fontWeight: FontWeight.w600,
              color: changed ? _green : _blue,
            ),
            child: input,
          ),
        ),
      ),
    ],
  );
}

Widget _picker<T>(
  String id,
  String label,
  T? value,
  Map<T, String> choices,
  ValueChanged<T?> onSelected,
) => PopupMenuButton<MapEntry<T?, String>>(
  key: Key('review-$id'),
  tooltip: '$label · модератор',
  enabled: choices.isNotEmpty,
  itemBuilder: (_) => [
    for (final entry in {null: 'Не определено', ...choices}.entries)
      PopupMenuItem(value: entry, child: Text(entry.value)),
  ],
  onSelected: (entry) => onSelected(entry.key),
  child: Container(
    constraints: const BoxConstraints(minHeight: 36),
    padding: const EdgeInsets.fromLTRB(6, 4, 2, 4),
    child: Row(
      children: [
        Expanded(child: Text(choices[value] ?? 'Выбрать')),
        const Icon(Icons.expand_more, size: 16, color: _blue),
      ],
    ),
  ),
);

class _MeasurementInput extends StatefulWidget {
  const _MeasurementInput({
    required this.value,
    required this.unit,
    required this.onChanged,
  });
  final int? value;
  final String unit;
  final ValueChanged<int?> onChanged;

  @override
  State<_MeasurementInput> createState() => _MeasurementInputState();
}

class _MeasurementInputState extends State<_MeasurementInput> {
  late final _controller = TextEditingController(
    text: widget.value?.toString(),
  );

  @override
  void didUpdateWidget(_MeasurementInput oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.value != int.tryParse(_controller.text)) {
      _controller.text = widget.value?.toString() ?? '';
    }
  }

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final value = widget.value ?? 0;
    Widget step(IconData icon, String label, VoidCallback? action) =>
        IconButton(
          tooltip: label,
          icon: Icon(icon, size: 18),
          padding: EdgeInsets.zero,
          constraints: const BoxConstraints.tightFor(width: 28, height: 36),
          style: IconButton.styleFrom(
            tapTargetSize: MaterialTapTargetSize.shrinkWrap,
          ),
          color: _blue,
          onPressed: action,
        );
    return Row(
      children: [
        step(
          Icons.remove,
          'Уменьшить',
          value > 0 ? () => widget.onChanged(value - 1) : null,
        ),
        Expanded(
          child: Semantics(
            label: widget.unit == 'SECOND' ? 'Время в секундах' : 'Повторения',
            child: TextField(
              key: const Key('review-value'),
              controller: _controller,
              keyboardType: TextInputType.number,
              textAlign: TextAlign.center,
              style: const TextStyle(fontSize: 15, fontWeight: FontWeight.w600),
              decoration: const InputDecoration.collapsed(hintText: '—'),
              inputFormatters: [
                TextInputFormatter.withFunction(
                  (previous, next) =>
                      next.text.isEmpty ||
                          (RegExp(r'^\d+$').hasMatch(next.text) &&
                              int.tryParse(next.text) != null)
                      ? next
                      : previous,
                ),
              ],
              onChanged: (text) => widget.onChanged(int.tryParse(text)),
            ),
          ),
        ),
        Text(_unit(widget.unit), style: const TextStyle(fontSize: 10)),
        step(
          Icons.add,
          'Увеличить',
          value < 9223372036854775807
              ? () => widget.onChanged(value + 1)
              : null,
        ),
      ],
    );
  }
}

class ReviewObservation extends StatelessWidget {
  const ReviewObservation({
    super.key,
    required this.catalog,
    required this.observed,
  });

  final ExerciseCatalog catalog;
  final Observation observed;

  @override
  Widget build(BuildContext context) => Column(
    crossAxisAlignment: CrossAxisAlignment.start,
    children: [
      Text('Ваш вариант · ${_variationName(catalog, observed) ?? '—'}'),
      Text('Ваш результат · ${_measurement(observed) ?? '—'}'),
    ],
  );
}

class ReviewChanges extends StatelessWidget {
  const ReviewChanges({
    super.key,
    required this.review,
    required this.catalog,
    required this.observed,
  });

  final ReviewCase review;
  final ExerciseCatalog catalog;
  final Observation observed;

  @override
  Widget build(BuildContext context) {
    final changes = _changes(
      catalog,
      review.ai ?? const Observation(),
      observed,
    );
    if (changes.isEmpty) {
      return Text(
        review.ai == null
            ? 'Оценка не указана.'
            : 'Оценка оставлена без изменений.',
      );
    }
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Text('Исправления', style: Theme.of(context).textTheme.titleMedium),
        for (final entry in changes.entries)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 4),
            child: Row(
              children: [
                Expanded(child: Text(entry.key)),
                Expanded(
                  flex: 2,
                  child: Text(
                    entry.value,
                    textAlign: TextAlign.end,
                    style: const TextStyle(fontWeight: FontWeight.w600),
                  ),
                ),
              ],
            ),
          ),
      ],
    );
  }
}
