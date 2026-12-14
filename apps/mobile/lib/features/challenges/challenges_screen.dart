import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../auth/auth_controller.dart';
import '../home/wallet_balance.dart';
import '../home/wallet_repository.dart';
import '../video_proof/capture_recovery.dart';
import 'challenge_list.dart';
import 'my_task_screen.dart';
import 'my_tasks_controller.dart';
import 'my_tasks_list.dart';
import 'challenge_page.dart';
import 'challenge_draft.dart';
import 'challenge_editor.dart';
import 'challenge_repository.dart';
import 'challenge_store.dart';
import 'publication_screen.dart';
import 'join_screen.dart';
import 'join_repository.dart';

class ChallengesScreen extends ConsumerWidget {
  const ChallengesScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final auth = ref.watch(authRepositoryProvider);
    return _SessionChallenges(key: ValueKey((auth, auth.sessionGeneration)));
  }
}

class _SessionChallenges extends ConsumerStatefulWidget {
  const _SessionChallenges({super.key});
  @override
  ConsumerState<_SessionChallenges> createState() => _ChallengesScreenState();
}

class _ChallengesScreenState extends ConsumerState<_SessionChallenges>
    with WidgetsBindingObserver {
  String? owner, error;
  ChallengeWorkspace? workspace;
  bool busy = false;
  ChallengeSection section = ChallengeSection.find;
  ChallengeSection listSection = ChallengeSection.find;
  int refreshVersion = 0;
  final scroll = ScrollController();

  late final MyTasksController tasks;
  bool _background = false;
  bool _taskPullStarted = false;

  @override
  void initState() {
    super.initState();
    final auth = ref.read(authRepositoryProvider);
    final generation = auth.sessionGeneration;
    tasks = MyTasksController(
      () => ref.read(challengeRepositoryProvider).getMyTasks(),
      () =>
          mounted &&
          !_background &&
          section == ChallengeSection.tasks &&
          auth.sessionGeneration == generation,
    );
    WidgetsBinding.instance.addObserver(this);
    load();
  }

  void resetTasks() {
    _taskPullStarted = false;
    tasks.reset();
  }

  bool trackTaskPull(ScrollNotification event) {
    if (_background ||
        section != ChallengeSection.tasks ||
        !defaultScrollNotificationPredicate(event)) {
      return false;
    }
    if (event is ScrollStartNotification && event.dragDetails != null) {
      _taskPullStarted = true;
    }
    return true;
  }

  Future<void> finishTaskPull() async {
    // The indicator animation can finish after the tab or app has been reopened.
    if (!_taskPullStarted) return;
    _taskPullStarted = false;
    await tasks.refresh();
  }

  void selectSection(ChallengeSection next) {
    if (next == section) return;
    if (section == ChallengeSection.tasks) resetTasks();
    setState(() {
      section = next;
      if (next != ChallengeSection.tasks) listSection = next;
    });
    if (next == ChallengeSection.tasks) tasks.refresh();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.hidden ||
        state == AppLifecycleState.paused) {
      if (!_background && section == ChallengeSection.tasks) resetTasks();
      _background = true;
    } else if (state == AppLifecycleState.resumed && _background) {
      _background = false;
      if (section == ChallengeSection.tasks) tasks.refresh();
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    tasks.dispose();
    scroll.dispose();
    super.dispose();
  }

  void showMyChallenges() {
    if (!mounted) return;
    if (scroll.hasClients) scroll.jumpTo(0);
    if (section == ChallengeSection.tasks) resetTasks();
    setState(() {
      section = listSection = ChallengeSection.mine;
      refreshVersion++;
    });
  }

  Future<void> load() async {
    try {
      final auth = ref.read(authRepositoryProvider);
      final generation = auth.sessionGeneration;
      final account = await auth.profileAccountId();
      if (!mounted || generation != auth.sessionGeneration) return;
      unawaited(
        ref
            .read(captureRecoveryProvider)
            .checkStoredAttempts(
              auth,
              ref.read(identityApiClientProvider),
              account,
            ),
      );
      final data = await ref.read(challengeStoreProvider).read(account);
      if (mounted) {
        setState(() {
          owner = account;
          workspace = data;
          error = null;
        });
      }
    } catch (_) {
      if (mounted) {
        setState(() => error = 'Could not load challenges for this account.');
      }
    }
  }

  Future<void> run(Future<void> Function() action) async {
    if (busy) return;
    setState(() {
      busy = true;
      error = null;
    });
    try {
      await action();
      if (mounted) await load();
    } catch (_) {
      if (mounted) {
        setState(() => error = 'Could not save your changes. Try again.');
      }
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> edit([Publication? failed]) async {
    final account = owner!;
    final id = ref.read(uuidProvider).v4();
    final draft = await ref.read(challengeStoreProvider).change(account, (
      data,
    ) {
      if (failed != null) {
        if (data.draft != null || data.attempts[failed.key]?.failed != true) {
          throw StateError('Draft is occupied.');
        }
        data.draft = ChallengeDraft.fromJson({...failed.form, 'id': id});
        data.attempts.remove(failed.key);
      }
      return data.draft ??= ChallengeDraft(id);
    });
    if (!mounted) return;
    final attempt = await Navigator.push<Publication>(
      context,
      MaterialPageRoute(
        builder: (_) =>
            ChallengeEditor(owner: account, draft: draft, field: failed?.field),
      ),
    );
    if (mounted && attempt != null) await showAttempt(attempt, send: true);
  }

  Future<void> showAttempt(Publication attempt, {bool send = false}) async {
    final account = owner!;
    final store = ref.read(challengeStoreProvider);
    final current = await store.read(account);
    if (!mounted) return;
    final action = await Navigator.push<PublicationAction>(
      context,
      MaterialPageRoute(
        builder: (_) => PublicationScreen(
          owner: account,
          attempt: attempt,
          send: send,
          canEdit: current.draft == null,
        ),
      ),
    );
    if (!mounted) return;
    if (action == PublicationAction.done) {
      await store.change(account, (data) => data.attempts.remove(attempt.key));
    } else if (action == PublicationAction.edit) {
      final latest = (await store.read(account)).attempts[attempt.key];
      if (mounted && latest != null) await edit(latest);
    }
  }

  Future<void> discard() async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Discard this draft?'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx, false),
            child: const Text('Keep editing'),
          ),
          TextButton(
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('Discard'),
          ),
        ],
      ),
    );
    if (confirmed == true && mounted) {
      await ref.read(challengeStoreProvider).change(owner!, (data) {
        data.draft = null;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final data = workspace;
    final draft = data?.draft;
    final history = ref.watch(joinHistoryProvider).asData?.value;
    final balance = ref.watch(walletProvider).asData?.value;
    final showingTasks = section == ChallengeSection.tasks;
    final content = CustomScrollView(
      physics: showingTasks ? const AlwaysScrollableScrollPhysics() : null,
      controller: scroll,
      slivers: [
        SliverPadding(
          padding: const EdgeInsets.fromLTRB(20, 20, 20, 0),
          sliver: SliverList.list(
            children: [
              if (error != null) ...[
                Text(error!),
                TextButton(
                  onPressed: busy ? null : load,
                  child: const Text('Reload'),
                ),
              ],
              if (data == null && error == null)
                const LinearProgressIndicator(),
              if (data != null) ...[
                if (draft != null)
                  ListTile(
                    title: Text(draft.title.isEmpty ? 'Untitled' : draft.title),
                    subtitle: Text('Draft · Days: ${draft.days.length}'),
                    trailing: IconButton(
                      tooltip: 'Discard draft',
                      onPressed: busy ? null : () => run(discard),
                      icon: const Icon(Icons.delete_outline),
                    ),
                  ),
                FilledButton.icon(
                  onPressed: busy ? null : () => run(edit),
                  icon: Icon(draft == null ? Icons.add : Icons.edit),
                  label: Text(draft == null ? 'Create challenge' : 'Continue'),
                ),
                for (final attempt in data.attempts.values.toList().reversed)
                  Card(
                    child: ListTile(
                      title: Text(attempt.title),
                      subtitle: Text(
                        '${attempt.body['stakeAmount']} coins · ${_action(attempt)}',
                      ),
                      trailing: const Icon(Icons.chevron_right),
                      onTap: busy
                          ? null
                          : () => run(() => showAttempt(attempt)),
                    ),
                  ),
                if (history != null && history.owner == owner)
                  for (final attempt in history.attempts)
                    ListTile(
                      title: Text(attempt.title),
                      subtitle: Text(
                        attempt.finished ? 'Entry result' : 'Check entry',
                      ),
                      onTap: () => Navigator.push(
                        context,
                        MaterialPageRoute<void>(
                          builder: (_) => JoinResultScreen(
                            owner: history.owner,
                            initial: attempt,
                            onMyChallenges: showMyChallenges,
                          ),
                        ),
                      ),
                    ),
              ],
              const SizedBox(height: 12),
              SegmentedButton<ChallengeSection>(
                showSelectedIcon: false,
                segments: const [
                  ButtonSegment(
                    value: ChallengeSection.find,
                    label: Text('Find'),
                  ),
                  ButtonSegment(
                    value: ChallengeSection.mine,
                    label: Text('My challenges'),
                  ),
                  ButtonSegment(
                    value: ChallengeSection.tasks,
                    label: Text('My Tasks'),
                  ),
                ],
                selected: {section},
                onSelectionChanged: (selection) =>
                    selectSection(selection.single),
              ),
            ],
          ),
        ),
        SliverOffstage(
          offstage: showingTasks,
          sliver: SliverPadding(
            padding: const EdgeInsets.all(20),
            sliver: ChallengeList(
              key: ObjectKey(ref.watch(challengeListRevisionProvider)),
              section: listSection,
              refreshVersion: refreshVersion,
              publicationRevision: ref.watch(
                publishedChallengesRevisionProvider,
              ),
              onFind: () => selectSection(ChallengeSection.find),
              onMyChallenges: showMyChallenges,
            ),
          ),
        ),
        if (showingTasks)
          SliverPadding(
            padding: const EdgeInsets.all(20),
            sliver: MyTasksList(
              controller: tasks,
              onOpen: (taskId, deadlineAt) {
                Navigator.push<void>(
                  context,
                  MaterialPageRoute<void>(
                    builder: (_) => MyTaskScreen(
                      controller: tasks,
                      taskId: taskId,
                      deadlineAt: deadlineAt,
                    ),
                  ),
                );
              },
            ),
          ),
      ],
    );
    return Scaffold(
      appBar: AppBar(
        title: const Text('Challenges'),
        actions: [
          if (balance != null)
            Text('${formatCoins(balance.availableBalance)} coins'),
          IconButton(
            tooltip: showingTasks ? 'Refresh tasks' : 'Refresh challenges',
            icon: const Icon(Icons.refresh),
            onPressed: showingTasks
                ? tasks.refresh
                : () => setState(() => refreshVersion++),
          ),
        ],
      ),
      body: RefreshIndicator(
        notificationPredicate: trackTaskPull,
        onRefresh: finishTaskPull,
        child: content,
      ),
    );
  }

  String _action(Publication attempt) {
    if (attempt.succeeded) return 'Published';
    if (attempt.failed) return 'Review result';
    if (attempt.unknown) return 'Publication status unknown';
    return attempt.operationId == null ? 'Resume publication' : 'Check status';
  }
}
