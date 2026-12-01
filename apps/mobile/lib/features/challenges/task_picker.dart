import 'package:flutter/material.dart';

import 'catalog.dart';
import 'challenge_draft.dart';
import 'quantity_field.dart';

class TaskPicker extends StatefulWidget {
  const TaskPicker({super.key, required this.catalog, this.existing});
  final ExerciseCatalog catalog;
  final ProgramTask? existing;
  @override
  State<TaskPicker> createState() => _TaskPickerState();
}

class _TaskPickerState extends State<TaskPicker> {
  late final categories = widget.catalog.categories
      .where((c) => c.exercises.isNotEmpty)
      .toList();
  late CatalogCategory category;
  late CatalogExercise exercise;
  late CatalogVariation variation;
  final target = TextEditingController();
  String? error;

  @override
  void initState() {
    super.initState();
    final old = widget.existing;
    category = categories.firstWhere(
      (c) => c.exercises.any((e) => e.id == old?.exerciseId),
      orElse: () => categories.first,
    );
    selectExercise(
      category.exercises.firstWhere(
        (e) => e.id == old?.exerciseId,
        orElse: () => category.exercises.first,
      ),
    );
    if (old != null && old.exerciseId == exercise.id) {
      variation = exercise.variations.firstWhere(
        (v) => v.id == old.variationId,
        orElse: () => variation,
      );
      target.text = old.value.toString();
    }
  }

  void selectExercise(CatalogExercise next) {
    exercise = next;
    selectVariation(next.variations.firstWhere((v) => v.id == next.defaultId));
  }

  void selectVariation(CatalogVariation next) {
    variation = next;
    target.text = variation.firstTarget.toString();
    error = null;
  }

  @override
  void dispose() {
    target.dispose();
    super.dispose();
  }

  Widget choose<T>(
    String label,
    T selected,
    List<T> options,
    String Function(T) name,
    ValueChanged<T> change,
  ) => InputDecorator(
    decoration: InputDecoration(labelText: label),
    child: DropdownButtonHideUnderline(
      child: DropdownButton<T>(
        value: selected,
        isExpanded: true,
        items: [
          for (final v in options)
            DropdownMenuItem(
              value: v,
              child: Text(name(v), overflow: TextOverflow.ellipsis),
            ),
        ],
        onChanged: (v) => setState(() => change(v as T)),
      ),
    ),
  );

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Choose exercise')),
    body: ListView(
      padding: const EdgeInsets.all(20),
      children: [
        choose('Category', category, categories, (v) => v.name, (v) {
          category = v;
          selectExercise(v.exercises.first);
        }),
        choose(
          'Exercise',
          exercise,
          category.exercises,
          (v) => v.name,
          selectExercise,
        ),
        Text(exercise.description),
        choose(
          'Variation',
          variation,
          exercise.variations,
          (v) => v.name,
          selectVariation,
        ),
        Text(variation.description),
        const SizedBox(height: 8),
        Text(variation.instructions),
        QuantityField(
          controller: target,
          label: 'Target (${exercise.unit})',
          quantity: 'target',
          first: variation.firstTarget,
          last: variation.lastTarget,
          step: variation.step,
          error: error,
          hint: '${variation.min}–${variation.max}, step ${variation.step}',
          onChanged: (_) => setState(() => error = null),
        ),
        FilledButton(
          onPressed: () {
            final value = int.tryParse(target.text);
            if (value == null || !variation.accepts(value)) {
              setState(
                () => error = 'Enter a target within the range and step.',
              );
              return;
            }
            Navigator.pop(
              context,
              ProgramTask(
                exercise.id,
                variation.id,
                exercise.metric,
                value,
                exercise.name,
                variation.name,
              ),
            );
          },
          child: Text(widget.existing == null ? 'Add to day' : 'Save exercise'),
        ),
      ],
    ),
  );
}
