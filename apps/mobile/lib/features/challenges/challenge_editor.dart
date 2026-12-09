import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../auth/auth_controller.dart';
import '../home/wallet_repository.dart';
import 'catalog.dart';
import 'challenge_draft.dart';
import 'challenge_repository.dart';
import 'challenge_store.dart';
import 'challenge_terms.dart';
import 'task_picker.dart';

enum EditorStep { format, terms, program, review }

class ChallengeEditor extends ConsumerStatefulWidget {
  const ChallengeEditor({
    super.key,
    required this.owner,
    required this.draft,
    this.field,
  });
  final String owner;
  final ChallengeDraft draft;
  final String? field;
  @override
  ConsumerState<ChallengeEditor> createState() => _ChallengeEditorState();
}

class _ChallengeEditorState extends ConsumerState<ChallengeEditor> {
  ChallengeDraft get draft => widget.draft;
  late EditorStep step;
  ExerciseCatalog? catalog;
  Object? catalogError;
  String? error;
  String? fieldError;
  int dateValidationAttempt = 0;
  int? taskToCorrect;
  int day = 0, revision = 0;
  bool saveFailed = false, submitting = false;
  bool get catalogLoading => catalog == null && catalogError == null;

  @override
  void initState() {
    super.initState();
    step = draft.mode.isEmpty ? EditorStep.format : EditorStep.terms;
    final path = widget.field;
    if (path != null) {
      error = 'Review the value for $path.';
      fieldError = path;
      final match = RegExp(r'days\[(\d+)\]').firstMatch(path);
      if (match != null) {
        step = EditorStep.program;
        day = int.parse(match[1]!).clamp(0, draft.days.length - 1);
        final index = RegExp(r'tasks\[(\d+)\]').firstMatch(path)?[1];
        taskToCorrect = int.tryParse(index ?? '');
      }
    }
    loadCatalog();
  }

  Future<void> loadCatalog() async {
    setState(() {
      catalogError = null;
      catalog = null;
    });
    try {
      final data = await ref.read(challengeRepositoryProvider).catalog();
      if (!mounted) return;
      setState(() => catalog = data);
      final index = taskToCorrect;
      if (index != null &&
          index < draft.days[day].length &&
          step == EditorStep.program) {
        taskToCorrect = null;
        await chooseTask(index);
      }
    } catch (e) {
      if (mounted) setState(() => catalogError = e);
    }
  }

  Future<void> changed() async {
    final version = ++revision;
    setState(() {
      if (fieldError != ChallengeDraft.scheduledAtField ||
          !draft.needsFutureStart(DateTime.now())) {
        error = null;
        fieldError = null;
      }
    });
    try {
      await ref.read(challengeStoreProvider).save(widget.owner, draft);
      if (mounted && version == revision) setState(() => saveFailed = false);
    } catch (_) {
      if (mounted && version == revision) setState(() => saveFailed = true);
    }
  }

  Future<void> chooseTask([int? index]) async {
    final data = catalog;
    if (data == null || !data.categories.any((c) => c.exercises.isNotEmpty)) {
      return;
    }
    final task = await Navigator.push<ProgramTask>(
      context,
      MaterialPageRoute(
        builder: (_) => TaskPicker(
          catalog: data,
          existing: index == null ? null : draft.days[day][index],
        ),
      ),
    );
    if (task == null || !mounted) return;
    if (index == null) {
      draft.days[day].add(task);
    } else {
      draft.days[day][index] = task;
    }
    await changed();
  }

  bool validateProgram() {
    final data = catalog;
    for (final (i, tasks) in draft.days.indexed) {
      if (tasks.isEmpty ||
          data == null ||
          tasks.any((task) => !task.availableIn(data))) {
        setState(() {
          step = EditorStep.program;
          day = i;
          error = tasks.isEmpty
              ? 'Add an exercise to day ${i + 1}.'
              : data == null
              ? 'Load the catalog to check this program.'
              : 'Update the marked exercise.';
        });
        return false;
      }
    }
    return true;
  }

  Future<void> publish() async {
    if (submitting || saveFailed) return;
    final problem = draft.termsError(DateTime.now());
    if (problem != null) {
      setState(() {
        step = EditorStep.terms;
        fieldError = problem.field;
        error = problem.message;
      });
      return;
    }
    if (!validateProgram()) return;
    setState(() => submitting = true);
    try {
      final record = await ref
          .read(challengeStoreProvider)
          .submit(widget.owner, draft, ref.read(uuidProvider).v4());
      if (mounted) Navigator.pop(context, record);
    } catch (_) {
      if (mounted) {
        setState(() {
          submitting = false;
          saveFailed = true;
        });
      }
    }
  }

  void back() {
    if (step == EditorStep.format) {
      Navigator.pop(context);
      return;
    }
    setState(() {
      step = EditorStep.values[step.index - 1];
      error = null;
    });
  }

  @override
  Widget build(BuildContext context) {
    final balance = ref.watch(walletProvider).asData?.value.availableBalance;
    return PopScope(
      canPop: !submitting && step == EditorStep.format,
      onPopInvokedWithResult: (popped, result) {
        if (!popped && !submitting) back();
      },
      child: Scaffold(
        appBar: AppBar(
          leading: BackButton(onPressed: submitting ? null : back),
          title: Text(switch (step) {
            EditorStep.format => 'Choose format',
            EditorStep.terms => '1 · Terms',
            EditorStep.program => '2 · Program',
            EditorStep.review => '3 · Review',
          }),
          actions: [
            IconButton(
              tooltip: 'Close editor',
              icon: const Icon(Icons.close),
              onPressed: submitting ? null : () => Navigator.pop(context),
            ),
          ],
        ),
        body: ListView(
          padding: const EdgeInsets.all(20),
          children: [
            if (saveFailed)
              ListTile(
                title: const Text('Could not save your changes.'),
                trailing: TextButton(
                  onPressed: changed,
                  child: const Text('Retry'),
                ),
              ),
            if (error != null &&
                !(step == EditorStep.terms &&
                    (fieldError == 'title' ||
                        (draft.scheduled &&
                            fieldError == ChallengeDraft.scheduledAtField))))
              Text(
                error!,
                style: TextStyle(color: Theme.of(context).colorScheme.error),
              ),
            ...switch (step) {
              EditorStep.format => [
                for (final (value, title, subtitle) in [
                  ('HEAD_TO_HEAD', 'Duel', 'You and one opponent'),
                  ('GROUP', 'Group', 'Set the number of participants'),
                ])
                  Card(
                    child: ListTile(
                      title: Text(title),
                      subtitle: Text(subtitle),
                      onTap: () {
                        draft.mode = value;
                        step = EditorStep.terms;
                        changed();
                      },
                    ),
                  ),
              ],
              EditorStep.terms => [
                ChallengeTerms(
                  draft: draft,
                  fieldError: fieldError,
                  dateValidationAttempt: dateValidationAttempt,
                  message: error,
                  balance: balance,
                  onChange: changed,
                  refreshBalance: () => ref.invalidate(walletProvider),
                ),
                FilledButton(
                  onPressed: () {
                    final problem = draft.termsError(DateTime.now());
                    setState(() {
                      error = problem?.message;
                      fieldError = problem?.field;
                      if (fieldError == ChallengeDraft.scheduledAtField) {
                        dateValidationAttempt++;
                      }
                      if (problem == null) step = EditorStep.program;
                    });
                  },
                  child: const Text('Continue to program'),
                ),
              ],
              EditorStep.program => program(),
              EditorStep.review => [
                Text(
                  draft.title,
                  style: Theme.of(context).textTheme.headlineSmall,
                ),
                if (draft.description.isNotEmpty) Text(draft.description),
                Text('Public · ${draft.format} · ${draft.places}'),
                Text(
                  draft.scheduled
                      ? localStart(draft.start!)
                      : 'Starts when full',
                ),
                TextButton(
                  onPressed: submitting
                      ? null
                      : () => setState(() => step = EditorStep.terms),
                  child: const Text('Edit terms'),
                ),
                for (final (i, tasks) in draft.days.indexed) ...[
                  Text(
                    'Day ${i + 1}',
                    style: Theme.of(context).textTheme.titleMedium,
                  ),
                  for (final t in tasks)
                    Text('${t.exerciseName} · ${t.summary}'),
                ],
                TextButton(
                  onPressed: submitting
                      ? null
                      : () => setState(() => step = EditorStep.program),
                  child: const Text('Edit program'),
                ),
                Text('Your stake to reserve: ${draft.stake} coins'),
                FilledButton(
                  onPressed: submitting || saveFailed ? null : publish,
                  child: Text('Publish · ${draft.stake} coins'),
                ),
              ],
            },
          ],
        ),
      ),
    );
  }

  List<Widget> program() {
    final tasks = draft.days[day];
    final data = catalog;
    final available =
        data != null && data.categories.any((c) => c.exercises.isNotEmpty);
    return [
      Wrap(
        spacing: 6,
        children: [
          for (var i = 0; i < draft.days.length; i++)
            ChoiceChip(
              label: Text('Day ${i + 1}'),
              selected: i == day,
              onSelected: (_) => setState(() => day = i),
            ),
          if (draft.days.length < 30)
            ActionChip(
              label: const Text('+ Day'),
              onPressed: () {
                draft.days.add([]);
                day = draft.days.length - 1;
                changed();
              },
            ),
        ],
      ),
      if (catalogLoading) const LinearProgressIndicator(),
      if (catalogError != null) Text(challengeError(catalogError!)),
      if (data != null && !available) const Text('No exercises available.'),
      if (!catalogLoading && !available)
        TextButton(onPressed: loadCatalog, child: const Text('Reload catalog')),
      for (final (i, t) in tasks.indexed)
        Card(
          child: Column(
            children: [
              ListTile(
                title: Text(t.exerciseName),
                subtitle: Text(
                  '${t.summary}'
                  '${data != null && !t.availableIn(data) ? ' · Update required' : ''}',
                ),
                onTap: available ? () => chooseTask(i) : null,
              ),
              Row(
                mainAxisAlignment: MainAxisAlignment.end,
                children: [
                  if (i > 0)
                    IconButton(
                      tooltip: 'Move up',
                      onPressed: () {
                        tasks.insert(i - 1, tasks.removeAt(i));
                        changed();
                      },
                      icon: const Icon(Icons.arrow_upward),
                    ),
                  if (i + 1 < tasks.length)
                    IconButton(
                      tooltip: 'Move down',
                      onPressed: () {
                        tasks.insert(i + 1, tasks.removeAt(i));
                        changed();
                      },
                      icon: const Icon(Icons.arrow_downward),
                    ),
                  IconButton(
                    tooltip: 'Remove exercise',
                    onPressed: () {
                      tasks.removeAt(i);
                      changed();
                    },
                    icon: const Icon(Icons.delete_outline),
                  ),
                ],
              ),
            ],
          ),
        ),
      OutlinedButton(
        onPressed: available && tasks.length < 10 ? () => chooseTask() : null,
        child: const Text('Add exercise'),
      ),
      if (draft.days.length > 1)
        TextButton(
          onPressed: () {
            draft.days.removeAt(day);
            day = day.clamp(0, draft.days.length - 1);
            changed();
          },
          child: const Text('Remove this day'),
        ),
      FilledButton(
        onPressed: () {
          if (validateProgram()) {
            setState(() {
              error = null;
              step = EditorStep.review;
            });
          }
        },
        child: const Text('Review challenge'),
      ),
    ];
  }
}
