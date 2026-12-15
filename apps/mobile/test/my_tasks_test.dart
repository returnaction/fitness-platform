import 'dart:convert';
import 'dart:io';

import 'package:dio/dio.dart' show CancelToken;
import 'package:fitness_app/app/fitness_app.dart';
import 'package:fitness_app/features/auth/auth_controller.dart';
import 'package:fitness_app/features/challenges/catalog.dart';
import 'package:fitness_app/features/challenges/challenge_store.dart';
import 'package:fitness_app/features/challenges/challenges_screen.dart';
import 'package:fitness_app/features/coins/daily_reward_controller.dart';
import 'package:fitness_app/features/home/wallet_repository.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import 'challenge_creation_test.dart' show Disk, Session, Wallet;
import 'my_challenges_test.dart' show SwitchingAuth;
import 'challenge_discovery_test.dart' show DiscoveryApi, listPath;
import 'home_screen_test.dart' show RewardApi;

const path = '$listPath/me/tasks';
const empty = <String, dynamic>{
  'serverTime': '2026-12-11T16:00:00Z',
  'items': [],
};
Json fixture(String name) =>
    jsonDecode(File('test/fixtures/my_tasks_$name.json').readAsStringSync())
        as Json;

class _TasksApi extends DiscoveryApi {
  @override
  Future<({int? status, Json body})> getWithStatus(
    String path, {
    required Map<String, String> headers,
    CancelToken? cancelToken,
  }) async => (status: 200, body: await get(path, headers: headers));
}

void main() {
  late DiscoveryApi api;
  late Session session;
  late SwitchingAuth auth;
  setUp(() {
    api = _TasksApi();
    session = Session();
    auth = SwitchingAuth();
  });

  Future<void> start(WidgetTester tester, {bool fullApp = false}) async {
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          identityApiClientProvider.overrideWithValue(api),
          challengeStoreProvider.overrideWithValue(ChallengeStore(Disk())),
          authRepositoryProvider.overrideWithValue(session),
          walletRepositoryProvider.overrideWithValue(Wallet()),
          authControllerProvider.overrideWith(() => auth),
          dailyRewardRepositoryProvider.overrideWithValue(RewardApi()),
        ],
        child: fullApp
            ? const FitnessApp()
            : const MaterialApp(home: ChallengesScreen()),
      ),
    );
    if (fullApp) {
      await tester.pumpAndSettle();
      await tester.tap(find.text('Find a challenge'));
      await tester.pump();
    }
    api.pages.last.complete({'items': [], 'nextCursor': null});
    await tester.pumpAndSettle();
    await tester.tap(find.text('My Tasks'));
    await tester.pump();
    expect(api.requests, [listPath, path]);
  }

  Future<void> answer(WidgetTester tester, Json body) async {
    api.pages.last.complete(body);
    await tester.pumpAndSettle();
  }

  Future<void> open(WidgetTester tester, String label) async {
    final row = find.textContaining(label);
    await tester.scrollUntilVisible(row.hitTestable(), 100);
    await tester.pumpAndSettle();
    await tester.tap(row);
    await tester.pumpAndSettle();
  }

  testWidgets(
    'T016 an offline My Tasks refresh cannot hide progress or completion',
    (tester) async {
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      const channel = MethodChannel('fitness/capture_parts');
      final messenger = tester.binding.defaultBinaryMessenger;
      var online = true;
      messenger.setMockMethodCallHandler(channel, (call) async {
        if (call.method == 'hasUploadNetwork') return online;
        if (call.method == 'storedAttempts') return [];
        throw StateError(call.method);
      });
      addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
      await start(tester, fullApp: true);
      final boris = fixture('boris');
      await answer(tester, boris);
      final taskId =
          boris['items'][0]['currentDay']['tasks'][0]['taskId'] as String;
      final row = find.byKey(ValueKey(taskId));
      await tester.ensureVisible(row);
      await tester.tap(row);
      await tester.pumpAndSettle();
      Future<void> worker(String status, int bytes) async {
        final event = channel.codec.encodeMethodCall(
          MethodCall('uploadProgress', {
            'accountId': session.owner,
            'taskId': taskId,
            'attemptId': 'a',
            'status': status,
            'totalParts': 3,
            'confirmedParts': bytes == 100 ? 3 : 2,
            'confirmedBytes': bytes,
            'totalBytes': 100,
          }),
        );
        await messenger.handlePlatformMessage(channel.name, event, (_) {});
        await tester.pumpAndSettle();
      }

      await worker('UPLOADING', 75);
      expect(find.text('75%'), findsOneWidget);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
      await tester.pump();
      online = false;
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      await tester.pump();
      expect(api.requests.last, path);
      api.pages.last.completeError(Exception('offline'));
      await tester.pumpAndSettle();
      await tester.pump(const Duration(seconds: 4));
      expect(find.text('Ожидаем подключения к интернету'), findsOneWidget);
      expect(find.text('75%'), findsOneWidget);
      expect(find.text('Start task'), findsNothing);
      online = true;
      await worker('UPLOADED', 100);
      expect(find.text('Фрагменты загружены'), findsOneWidget);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
      await tester.pump();
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      await tester.pump();
      await answer(tester, fixture('next_day'));
      expect(find.text('Фрагменты загружены'), findsNothing);
      expect(find.text('This task has expired.'), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets('returning from tasks preserves the previous list and cursor', (
    tester,
  ) async {
    await start(tester);
    await answer(tester, empty);
    await tester.tap(find.text('Find'));
    await tester.pumpAndSettle();
    expect(api.requests, [listPath, path]);
    await tester.tap(find.text('My Tasks'));
    await tester.pump();
    expect(api.requests, [listPath, path, path]);
    await answer(tester, empty);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('empty tab waits for pull or refresh', (tester) async {
    await start(tester);
    await answer(tester, empty);
    await tester.pump(const Duration(minutes: 5));
    expect(
      find.text('No tasks right now. Pull down to refresh.'),
      findsOneWidget,
    );
    expect(api.requests, [listPath, path]);
    await tester.drag(find.byType(CustomScrollView), const Offset(0, 420));
    await tester.pump();
    await tester.pump(const Duration(seconds: 1));
    expect(api.requests, [listPath, path, path]);
    await answer(tester, fixture('vera'));
    await tester.tap(find.byTooltip('Refresh tasks'));
    await tester.pump();
    await answer(tester, fixture('vera'));
    expect(api.requests, [listPath, path, path, path]);
    expect(find.textContaining('10 reps'), findsOneWidget);
    expect(find.textContaining('60 seconds'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('pull released just before pause waits for resume', (
    tester,
  ) async {
    await start(tester);
    await answer(tester, empty);
    await tester.drag(find.byType(CustomScrollView), const Offset(0, 420));
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
    await tester.pump();
    await tester.pump(const Duration(seconds: 1));
    expect(api.requests, [listPath, path]);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pump();
    expect(api.requests, [listPath, path, path]);
    await answer(tester, fixture('vera'));
    await tester.pumpWidget(const SizedBox());
  });

  for (final fail in [true, false]) {
    testWidgets(
      'refresh before start cannot replace later success, failure=$fail',
      (tester) async {
        await start(tester);
        await answer(tester, empty);
        await tester.tap(find.byTooltip('Refresh tasks'));
        await tester.pump();
        final stale = api.pages.last;
        await tester.tap(find.byTooltip('Refresh tasks'));
        await tester.pump();
        await answer(tester, fixture('vera'));
        if (fail) {
          stale.completeError(Exception('offline'));
        } else {
          stale.complete(empty);
        }
        await tester.pumpAndSettle();
        expect(find.textContaining('10 reps'), findsOneWidget);
        expect(find.textContaining('60 seconds'), findsOneWidget);
        expect(find.text('Retry'), findsNothing);
        await tester.pump(const Duration(days: 1));
        expect(api.requests, [listPath, path, path, path, path]);
        await answer(tester, fixture('next_day'));
        await tester.pumpWidget(const SizedBox());
      },
    );
  }

  testWidgets(
    'opens each task by id, reads the full program once and restores scroll',
    (tester) async {
      const parts = MethodChannel('fitness/capture_parts');
      final messenger = tester.binding.defaultBinaryMessenger;
      messenger.setMockMethodCallHandler(parts, (call) async {
        expect(call.method, 'storedAttempts');
        return [];
      });
      addTearDown(() => messenger.setMockMethodCallHandler(parts, null));
      tester.view.devicePixelRatio = 1;
      tester.view.physicalSize = const Size(360, 480);
      addTearDown(tester.view.resetDevicePixelRatio);
      addTearDown(tester.view.resetPhysicalSize);
      await start(tester);
      final boris = fixture('boris');
      await answer(tester, boris);
      for (final group in boris['items'] as List) {
        for (final task in group['currentDay']['tasks'] as List) {
          final goal = task['target']['value'] == 60
              ? '60 seconds'
              : "${task['target']['value']} reps";
          final row = find.byKey(ValueKey(task['taskId'] as String));
          await tester.scrollUntilVisible(row, 100);
          await tester.ensureVisible(row);
          await tester.pumpAndSettle();
          final position = tester.getTopLeft(row);
          final scroll = tester
              .state<ScrollableState>(find.byType(Scrollable).first)
              .position
              .pixels;
          final before = api.requests.length;
          await tester.tap(row);
          await tester.pumpAndSettle();
          expect(find.text(group['title']), findsOneWidget);
          expect(find.text('Goal: $goal'), findsOneWidget);
          expect(find.text(task['instructions']), findsOneWidget);
          if (goal == '60 seconds') {
            expect(scroll, greaterThan(0));
            await tester.scrollUntilVisible(
              find.text('Full program').hitTestable(),
              100,
            );
            await tester.pumpAndSettle();
            await tester.tap(find.text('Full program'));
            await tester.pump();
            expect(api.requests.skip(before), [
              '$listPath/${group['challengeId']}',
            ]);
            await answer(tester, fixture('program'));
            await tester.scrollUntilVisible(find.text('Day 2'), 100);
            await tester.tap(find.text('Day 2'));
            await tester.pumpAndSettle();
            await tester.scrollUntilVisible(
              find.textContaining('15 reps'),
              100,
            );
            expect(find.textContaining('Join for'), findsNothing);
            expect(find.text('Start task'), findsNothing);
            await tester.pageBack();
            await tester.pumpAndSettle();
            expect(find.text('Goal: $goal'), findsOneWidget);
          }
          final beforeStart = api.requests.length;
          await tester.scrollUntilVisible(
            find.text('Start task').hitTestable(),
            100,
          );
          await tester.pumpAndSettle();
          await tester.tap(find.text('Start task'));
          await tester.pump();
          expect(api.requests.skip(beforeStart), [
            '/api/v1/video-proof/tasks/${task['taskId']}/preparation',
          ]);
          await answer(tester, {
            'taskId': task['taskId'],
            'nextAction': 'UPLOADED',
            'serverTime': boris['serverTime'],
            'deadlineAt': group['currentDay']['deadlineAt'],
          });
          expect(find.text('Фрагменты загружены'), findsOneWidget);
          expect(api.requests.length, beforeStart + 1);
          expect(api.posts, isEmpty);
          expect(api.gets, isEmpty);
          await tester.pump(const Duration(seconds: 5));
          await tester.pumpAndSettle();
          expect(find.text('Start task'), findsNothing);
          expect(find.text('К моим заданиям'), findsOneWidget);
          await tester.pageBack();
          await tester.pumpAndSettle();
          expect(tester.getTopLeft(row), position);
        }
      }
      await tester.pumpWidget(const SizedBox());
    },
  );

  for (final fails in [false, true]) {
    testWidgets('one deadline refresh replaces open task, retry=$fails', (
      tester,
    ) async {
      await start(tester);
      await answer(tester, {
        ...fixture('boris'),
        'serverTime': '2026-12-12T16:04:00Z',
      });
      await open(tester, '10 reps');
      expect(find.text('Start task'), findsOneWidget);
      await tester.pump(const Duration(minutes: 1));
      await tester.pump();
      expect(api.requests, [listPath, path, path]);
      expect(find.text('Start task'), findsNothing);
      if (fails) {
        api.pages.last.completeError(Exception('offline'));
        await tester.pumpAndSettle();
        expect(find.text('This task has expired.'), findsNothing);
        expect(find.text('Start task'), findsNothing);
        await tester.tap(find.text('Retry'));
        await tester.pump();
        expect(api.requests, [listPath, path, path, path]);
      }
      await answer(tester, fixture('next_day'));
      expect(find.text('This task has expired.'), findsOneWidget);
      await tester.pageBack();
      await tester.pumpAndSettle();
      expect(find.textContaining('15 reps'), findsOneWidget);
      expect(find.textContaining('20 reps'), findsNothing);
      await tester.pumpWidget(const SizedBox());
    });
  }

  testWidgets('paused tasks refresh once on resume, including an empty tab', (
    tester,
  ) async {
    await start(tester);
    await answer(tester, empty);
    final binding = tester.binding;
    Future<void> pauseResume() async {
      binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
      await tester.pump(const Duration(days: 1));
      binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      await tester.pump();
    }

    await pauseResume();
    expect(api.requests, [listPath, path, path]);
    await answer(tester, fixture('boris'));
    await open(tester, '10 reps');
    await pauseResume();
    expect(api.requests, [listPath, path, path, path]);
    expect(find.text('Start task'), findsNothing);
    await answer(tester, fixture('next_day'));
    expect(find.text('This task has expired.'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  for (final details in [true, false]) {
    testWidgets(
      'session loss discards a late personal response, details=$details',
      (tester) async {
        await start(tester, fullApp: true);
        await answer(tester, {
          ...fixture('boris'),
          'serverTime': '2026-12-12T16:04:00Z',
        });
        if (details) {
          await open(tester, '20 reps');
          expect(find.text('Goal: 20 reps'), findsOneWidget);
        }
        await tester.pump(const Duration(minutes: 1));
        expect(api.requests, [listPath, path, path]);
        final stale = api.pages.last;
        session.sessionGeneration++;
        auth.show(AuthStatus.guest);
        await tester.pumpAndSettle();
        expect(find.text('Exercise'), findsNothing);
        session.owner = 'vera';
        auth.show(AuthStatus.authenticated);
        await tester.pumpAndSettle();
        await tester.tap(find.text('Find a challenge'));
        await tester.pump();
        await answer(tester, {'items': [], 'nextCursor': null});
        await tester.tap(find.text('My Tasks'));
        await tester.pump();
        await answer(tester, fixture('vera'));
        stale.complete(fixture('boris'));
        await tester.pumpAndSettle();
        expect(find.textContaining('20 reps'), findsNothing);
        expect(find.textContaining('10 reps'), findsOneWidget);
        final before = api.requests.length;
        await tester.tap(find.text('Home'));
        await tester.pumpAndSettle();
        await tester.pump(const Duration(days: 2));
        expect(api.requests.length, before);
      },
    );
  }
}
