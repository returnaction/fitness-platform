import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../auth/auth_controller.dart';
import '../video_proof/capture_controller.dart';
import '../video_proof/capture_recovery.dart';
import '../video_proof/capture_requests.dart';
import '../video_proof/registration_preparation.dart';
import '../video_proof/task_preparation.dart';
import '../video_proof/task_preview_screen.dart';
import '../video_proof/upload_summary.dart';
import 'challenge_detail_screen.dart';
import 'my_tasks_controller.dart';
import 'my_tasks_list.dart';

class MyTaskScreen extends ConsumerStatefulWidget {
  const MyTaskScreen({
    super.key,
    required this.controller,
    required this.taskId,
    required this.deadlineAt,
  });

  final MyTasksController controller;
  final String taskId;
  final DateTime deadlineAt;

  @override
  ConsumerState<MyTaskScreen> createState() => _MyTaskScreenState();
}

class _MyTaskScreenState extends ConsumerState<MyTaskScreen>
    with WidgetsBindingObserver {
  bool _preparing = false;
  bool _interrupted = false;
  bool _cameraPresented = false;
  TaskNotice? _notice;
  late final CaptureRecovery _recovery;
  late final int _generation;
  ({String title, String goal})? _uploadLabels;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    final auth = ref.read(authRepositoryProvider);
    _generation = auth.sessionGeneration;
    _rememberTask();
    widget.controller.addListener(_rememberTask);
    _recovery = ref.read(captureRecoveryProvider);
    _notice = _recovery.takeNotice(auth, widget.taskId);
    _recovery.addListener(_onRecovered);
  }

  // A list refresh can fail while delivery continues. Only a successful
  // refresh can establish that this task has disappeared.
  void _rememberTask() {
    final state = widget.controller.value;
    if (state.connectionState != ConnectionState.done || !state.hasData) return;
    final selected = state.requireData.findTask(widget.taskId);
    _uploadLabels = selected == null
        ? null
        : (
            title: selected.group.title,
            goal: '${selected.task.exercise} · ${selected.task.goal}',
          );
  }

  void _onRecovered() {
    // An in-flight Start already awaits the same recovery result.
    if (_preparing) return;
    final notice = _recovery.takeNotice(
      ref.read(authRepositoryProvider),
      widget.taskId,
    );
    if (notice != null) setState(() => _notice = notice);
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.hidden ||
        state == AppLifecycleState.paused) {
      _interrupted = true;
    }
  }

  @override
  void dispose() {
    widget.controller.removeListener(_rememberTask);
    _recovery.removeListener(_onRecovered);
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  Future<void> _start() async {
    if (_preparing || _notice?.blockStart == true) return;
    final auth = ref.read(authRepositoryProvider);
    final generation = auth.sessionGeneration;
    final route = ModalRoute.of(context);
    bool currentOwner() =>
        mounted &&
        route?.isCurrent == true &&
        generation == auth.sessionGeneration;
    bool active() => !_interrupted && currentOwner();

    setState(() {
      _preparing = true;
      _interrupted = false;
      _cameraPresented = false;
      _notice = const TaskNotice('Preparing task…');
    });
    TaskNotice? result;
    try {
      await _recovery.resume(widget.taskId);
      if (!active()) return;
      final client = ref.read(identityApiClientProvider);
      final account = await auth.profileAccountId();
      if (!active()) return;
      result = await _recovery.checkStoredAttempts(
        auth,
        client,
        account,
        taskId: widget.taskId,
      );
      if (!active() || result != null) return;
      final action = await readTaskPreparation(
        auth,
        ref.read(identityApiClientProvider),
        widget.taskId,
      );
      if (!active()) return;
      result = switch (action) {
        TaskPreview() => await _prepareDevice(active, action),
        TaskAction.waiting => const TaskNotice('Waiting for authorization.'),
        TaskAction() => UploadNotice(action, localQueue: false),
      };
      if (active() && result?.refreshTasks == true) {
        await widget.controller.refresh();
      }
    } catch (error) {
      if (!active()) return;
      result = preparationError(error);
      if (result.refreshTasks) await widget.controller.refresh();
    } finally {
      if (mounted) {
        setState(() {
          _preparing = false;
          // A pause cancels preparation, but it can also be the reason an
          // already opened recording ended. Show that result to its owner.
          _notice = currentOwner() && (!_interrupted || _cameraPresented)
              ? _recovery.resolveNotice(auth, widget.taskId, result)
              : null;
        });
      }
    }
  }

  Future<TaskNotice?> _prepareDevice(
    bool Function() active,
    TaskPreview preview,
  ) async {
    final tasks = widget.controller;
    final taskId = widget.taskId;
    bool available() =>
        active() &&
        tasks.value.connectionState == ConnectionState.done &&
        tasks.value.data?.findTask(taskId) != null;

    // The timer can refresh My Tasks during either the GET or the Android dialog.
    await tasks.refreshing;
    if (!available()) return null;
    final granted = await requestTaskPermissions();
    await tasks.refreshing;
    if (!available()) return null;
    if (!granted) return taskPermissionsRequired;
    final registration = ref.read(deviceRegistrationsProvider).current;
    final device = await registration.ensureRegistered();
    await tasks.refreshing;
    if (!mounted || !available()) return null;
    final api = CaptureRequests(
      ref.read(authRepositoryProvider),
      ref.read(identityApiClientProvider),
      taskId,
      device,
      registration: registration,
    );
    final restored = await _recovery.restore(api);
    if (restored != null) return restored;
    await tasks.refreshing;
    if (!mounted || !available()) return null;
    final selected = tasks.value.requireData.findTask(taskId)!;
    final capture = CaptureController(preview, api, _recovery);
    _cameraPresented = true;
    return Navigator.push<TaskNotice>(
      context,
      MaterialPageRoute(
        builder: (_) => TaskPreviewScreen(
          title: selected.group.title,
          goal: '${selected.task.exercise} · ${selected.task.goal}',
          capture: capture,
        ),
      ),
    );
  }

  Future<void> _openSettings() async {
    try {
      await openTaskSettings();
    } catch (_) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(
          content: Text('Open app permissions in Android settings.'),
        ),
      );
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Exercise')),
    body: SafeArea(
      child: ValueListenableBuilder(
        valueListenable: widget.controller,
        builder: (context, state, _) {
          final auth = ref.read(authRepositoryProvider);
          if (auth.sessionGeneration != _generation) {
            return const SizedBox.shrink();
          }
          if (_uploadLabels case final labels?) {
            if (_notice case UploadNotice notice) {
              return UploadSummary(
                taskId: widget.taskId,
                title: labels.title,
                goal: labels.goal,
                notice: notice,
              );
            }
            if (_recovery.uploadFailure(auth, widget.taskId) case final failure?
                when !state.hasData) {
              return Center(child: Text(failure.message));
            }
          }
          if (state.connectionState != ConnectionState.done) {
            return const Center(child: CircularProgressIndicator());
          }
          if (state.hasError) {
            return ListView(
              padding: const EdgeInsets.all(20),
              children: [
                TaskReadError(state.error!, widget.controller.refresh),
              ],
            );
          }
          final response = state.requireData;
          final selected = response.findTask(widget.taskId);
          if (selected == null) {
            final expired = !response.serverTime.isBefore(widget.deadlineAt);
            return Center(
              child: Padding(
                padding: const EdgeInsets.all(20),
                child: Text(
                  expired
                      ? 'This task has expired.'
                      : 'This task is no longer available.',
                ),
              ),
            );
          }

          final (:group, :task) = selected;
          final styles = Theme.of(context).textTheme;
          final due = taskDeadline(context, group.deadlineAt);
          return ListView(
            padding: const EdgeInsets.all(20),
            children: [
              Text(group.title, style: styles.titleLarge),
              Text('Day ${group.dayNumber} · $due'),
              const SizedBox(height: 20),
              Text(task.exercise, style: styles.headlineSmall),
              Text(task.variation),
              Text('Goal: ${task.goal}', style: styles.titleLarge),
              if (task.description.isNotEmpty) Text(task.description),
              const SizedBox(height: 16),
              Text('Instructions', style: styles.titleMedium),
              Text(task.instructions),
              const SizedBox(height: 24),
              if (_notice case final notice?) Text(notice.message),
              if (_notice?.showSettings == true)
                TextButton(
                  onPressed: _openSettings,
                  child: const Text('Open settings'),
                ),
              FilledButton(
                onPressed: _preparing || _notice?.blockStart == true
                    ? null
                    : _start,
                child: const Text('Start task'),
              ),
              OutlinedButton(
                onPressed: _preparing
                    ? null
                    : () => Navigator.push<void>(
                        context,
                        MaterialPageRoute<void>(
                          builder: (_) => ChallengeDetailScreen(
                            id: group.challengeId,
                            programOnly: true,
                            onUnavailable: widget.controller.refresh,
                          ),
                        ),
                      ),
                child: const Text('Full program'),
              ),
            ],
          );
        },
      ),
    ),
  );
}
