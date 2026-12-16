import 'dart:async';
import 'dart:convert';

import 'package:dio/dio.dart';
import 'package:fitness_app/app/fitness_app.dart';
import 'package:fitness_app/core/network/identity_api_client.dart';
import 'package:fitness_app/core/network/identity_api_error.dart';
import 'package:fitness_app/core/security/token_storage.dart';
import 'package:fitness_app/features/auth/auth_controller.dart';
import 'package:fitness_app/features/auth/model/session_tokens.dart';
import 'package:fitness_app/features/challenges/catalog.dart';
import 'package:fitness_app/features/challenges/challenge_repository.dart';
import 'package:fitness_app/features/coins/daily_reward_controller.dart';
import 'package:fitness_app/features/home/wallet_repository.dart';
import 'package:fitness_app/features/moderation/review_models.dart';
import 'package:fitness_app/features/moderation/review_repository.dart';
import 'package:fitness_app/features/video_proof/upload_channel.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import 'challenge_creation_test.dart' show Disk, Wallet;
import 'home_screen_test.dart' show RewardApi;
import 'review_editor_test.dart' as fixture;
import 'review_player_test.dart' show installReviewVideoPlatform;

String token(Object? roles) {
  final claims = jsonEncode({
    'sub': 'test',
    'roles': roles,
    'email': 'moderator@example.invalid',
  });
  return 'header.${base64Url.encode(utf8.encode(claims))}.signature';
}

class _Identity extends IdentityApiClient {
  _Identity() : super(Dio());
  String access = token(['MODERATOR']);
  @override
  Future<Json> post(
    String path, {
    Object? data,
    Map<String, String>? headers,
  }) async {
    expect(path, '/api/v1/auth/refresh');
    return {'accessToken': access, 'refreshToken': 'rotated'};
  }
}

class _Catalog extends Fake implements ChallengeRepository {
  @override
  Future<ExerciseCatalog> catalog() async => fixture.catalog;
}

IdentityApiException denied(int code) =>
    IdentityApiException(statusCode: code, code: null, message: 'private');

class _Reviews extends Fake implements ReviewRepository {
  String? status = 'SUCCESS';
  ReviewTask task = fixture.pushUps(2, 30);
  Observation? ai = const Observation(value: 28, unit: 'REP');
  final pages = <String?>[];
  int details = 0, grants = 0;
  bool closed = false;
  final commands = <Decision>[];
  Exception? failure;
  Exception? listFailure;
  Completer<void>? detailsGate;
  String? next;
  @override
  Future<ReviewPage> list({String? cursor}) async {
    pages.add(cursor);
    if (listFailure case final error?) throw error;
    return ReviewPage(
      items: closed
          ? []
          : [
              ReviewItem(
                caseId: cursor ?? 'first',
                exerciseName: task.exerciseName,
                variationName: task.variationName,
                target: task.target,
                aiStatus: status,
              ),
            ],
      nextCursor: cursor == null ? next : null,
    );
  }

  @override
  Future<ReviewCase> detail(String caseId) async {
    details++;
    await detailsGate?.future;
    return ReviewCase(
      caseId: caseId,
      version: 3,
      assetId: 'asset',
      task: task,
      aiStatus: status,
      ai: ai,
    );
  }

  @override
  Future<Playback> playback(ReviewCase review) async {
    grants++;
    return Playback(
      Uri.https('media.example.invalid', '/preview'),
      DateTime.now().add(const Duration(minutes: 15)),
    );
  }

  @override
  Future<void> decide(Decision decision) async {
    commands.add(decision);
    if (failure case final error?) throw error;
    closed = true;
  }
}

void main() {
  late _Reviews repo;
  late _Identity identity;
  late ProviderContainer container;
  setUp(() {
    repo = _Reviews();
    identity = _Identity();
    WidgetController.hitTestWarningShouldBeFatal = true;
  });
  tearDown(() => WidgetController.hitTestWarningShouldBeFatal = false);

  Future<void> tap(WidgetTester tester, String text) async {
    final finder = find.text(text);
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
    await tester.pumpAndSettle();
  }

  Future<void> start(WidgetTester tester, {bool openTab = true}) async {
    await tester.binding.setSurfaceSize(const Size(390, 820));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    installReviewVideoPlatform();
    final messenger = tester.binding.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(UploadChannel.parts, (call) async => []);
    addTearDown(
      () => messenger.setMockMethodCallHandler(UploadChannel.parts, null),
    );
    final storage = TokenStorage(Disk());
    await storage.write(
      const SessionTokens(accessToken: 'old', refreshToken: 'old-refresh'),
    );
    container = ProviderContainer(
      overrides: [
        tokenStorageProvider.overrideWithValue(storage),
        identityApiClientProvider.overrideWithValue(identity),
        walletRepositoryProvider.overrideWithValue(Wallet()),
        dailyRewardRepositoryProvider.overrideWithValue(RewardApi()),
        reviewRepositoryProvider.overrideWithValue(repo),
        challengeRepositoryProvider.overrideWithValue(_Catalog()),
      ],
    );
    addTearDown(container.dispose);
    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: const FitnessApp(),
      ),
    );
    await tester.pumpAndSettle();
    expect(repo.pages, isEmpty);
    if (openTab) await tap(tester, 'Moderation');
  }

  test(
    'malformed tokens, wrong role shape and partial matches hide moderation',
    () {
      for (final access in [
        'a.%x.b',
        'invalid',
        token(null),
        token('MODERATOR'),
        token(['ROLE_MODERATOR']),
        token([null, 'MODERATOR']),
      ]) {
        expect(
          SessionTokens(accessToken: access, refreshToken: 'r').isModerator,
          isFalse,
        );
      }
      expect(
        SessionTokens(
          accessToken: token(['USER', 'MODERATOR']),
          refreshToken: 'r',
        ).isModerator,
        isTrue,
      );
    },
  );

  testWidgets(
    'only JWT roles expose the fourth tab; refresh removes player and route',
    (tester) async {
      identity.access = token(['USER']);
      await start(tester, openTab: false);
      expect(find.byType(NavigationDestination), findsNWidgets(3));
      expect(find.text('Moderation'), findsNothing);
      final auth = container.read(authRepositoryProvider);
      identity.access = token(['MODERATOR']);
      await auth.restore();
      await tester.pumpAndSettle();
      expect(find.byType(NavigationDestination), findsNWidgets(4));
      await tap(tester, 'Moderation');
      await tap(tester, 'Открыть видео');
      await tester.tap(find.byTooltip('Развернуть видео'));
      await tester.pumpAndSettle();
      identity.access = token(['USER']);
      await auth.restore();
      await tester.pumpAndSettle();
      expect(find.text('Moderation'), findsNothing);
      expect(find.byTooltip('Свернуть видео'), findsNothing);
      expect(find.text('Your fitness journey'), findsOneWidget);
      expect(repo.commands, isEmpty);
    },
  );

  testWidgets(
    'cursor page has no detail or playback fanout; late detail ignored after back',
    (tester) async {
      repo.next = 'next';
      await start(tester);
      await tap(tester, 'Показать ещё');
      expect(repo.pages, [null, 'next']);
      expect(repo.details, 0);
      repo.detailsGate = Completer();
      await tester.tap(find.byKey(const ValueKey('next')));
      await tester.pump(const Duration(milliseconds: 500));
      await tester.binding.handlePopRoute();
      await tester.pumpAndSettle();
      repo.detailsGate!.complete();
      await tester.pumpAndSettle();
      expect(repo.details, 1);
      expect(repo.grants, 0);
      expect(repo.commands, isEmpty);
    },
  );

  for (final entry in {
    'DISABLED': 'ИИ выключен',
    'NOT_RECOGNIZED': 'ИИ не распознал движение',
    null: 'Для этого задания анализ не предусмотрен',
  }.entries) {
    testWidgets('${entry.value} in queue and card, back without a decision', (
      tester,
    ) async {
      repo.status = entry.key;
      repo.ai = null;
      if (entry.key == null) repo.task = fixture.plank;
      await start(tester);
      expect(find.text(entry.value), findsOneWidget);
      expect(
        find.text('${repo.task.exerciseName} · ${repo.task.target.label}'),
        findsOneWidget,
      );
      expect(find.text(repo.task.variationName), findsOneWidget);
      await tap(tester, 'Открыть видео');
      expect(find.text(entry.value), findsOneWidget);
      expect(
        tester.widget<TextField>(find.byType(TextField)).controller!.text,
        isEmpty,
      );
      await tester.binding.handlePopRoute();
      await tester.pumpAndSettle();
      expect(find.text('Открыть видео'), findsOneWidget);
      expect(repo.pages, [null, null]);
      expect(repo.commands, isEmpty);
    });
  }

  testWidgets('expiring playback does not discard an explicit refusal', (
    tester,
  ) async {
    await start(tester);
    await tap(tester, 'Открыть видео');
    await tap(tester, 'Не выполнено');
    await tap(tester, 'Мало повторений');
    await tester.pump(const Duration(minutes: 16));
    expect(repo.commands, isEmpty);
    await tap(tester, 'Подтвердить отказ');
    expect(repo.commands.single.reason, 'Мало повторений');
    expect(repo.commands.single.verdict, 'DISAPPROVE_WRONG_EXERCISE_OR_REPS');
    expect(find.text('Решение сохранено'), findsOneWidget);
  });

  const choices = {
    'Засчитать': ('APPROVE', null),
    'Не выполнено': ('DISAPPROVE_WRONG_EXERCISE_OR_REPS', 'Другой вариант'),
    'Нарушена техника': ('DISAPPROVE_TECHNIQUE', 'Нарушена техника'),
    'Reject': ('REJECT_UNSUITABLE_CONTENT', 'Неподходящее видео'),
  };
  void expectAllActions(WidgetTester tester) {
    for (final name in choices.keys) {
      expect(
        tester
            .widget<FilledButton>(find.widgetWithText(FilledButton, name))
            .onPressed,
        isNotNull,
      );
    }
  }

  for (final status in ['DISABLED', 'NOT_RECOGNIZED']) {
    testWidgets('$status allows every verdict and sends manual observations', (
      tester,
    ) async {
      repo.status = status;
      repo.ai = null;
      await start(tester);
      await tap(tester, 'Открыть видео');
      expectAllActions(tester);
      await tap(tester, 'Не выполнено');
      await tap(tester, 'Мало повторений');
      await tap(tester, 'Отмена');
      expect(repo.commands, isEmpty);
      for (final (field, label) in [
        ('exercise', 'Отжимания'),
        ('variation', 'Обычные'),
        ('technique', 'Правильная'),
      ]) {
        final button = find.byKey(Key('review-$field'));
        await tester.ensureVisible(button);
        await tester.pumpAndSettle();
        await tester.tap(button);
        await tester.pumpAndSettle();
        await tester.tap(find.text(label).last);
        await tester.pumpAndSettle();
      }
      await tester.enterText(find.byType(TextField), '30');
      await tester.pump();
      await tap(tester, 'Засчитать');
      expect(repo.commands.single.toJson()['observed'], {
        'exerciseId': 2,
        'variationId': 2,
        'value': 30,
        'unit': 'REP',
        'technique': 'CORRECT',
      });
      expect(find.text('— → 30 раз'), findsOneWidget);
    });
  }

  testWidgets(
    'Reject without any hint or observation needs no video completion',
    (tester) async {
      repo.status = 'DISABLED';
      repo.ai = null;
      await start(tester);
      await tap(tester, 'Открыть видео');
      await tap(tester, 'Reject');
      expect(repo.commands.single.verdict, 'REJECT_UNSUITABLE_CONTENT');
      expect(repo.commands.single.toJson()['observed'], isNull);
      expect(find.textContaining('Ваш результат'), findsNothing);
    },
  );

  for (final choice in choices.entries) {
    testWidgets(
      'all four actions enabled, only ${choice.key} determines verdict',
      (tester) async {
        for (final scenario in [
          (false, null),
          (false, 28),
          (false, 30),
          (true, 55),
          (true, 60),
          (true, 90),
        ]) {
          final (seconds, value) = scenario;
          repo.closed = false;
          repo.task = seconds ? fixture.plank : fixture.pushUps(2, 30);
          repo.ai = seconds
              ? const Observation(value: 55, unit: 'SECOND')
              : const Observation(value: 28, unit: 'REP');
          if (repo.pages.isEmpty) {
            await start(tester);
          } else {
            await tester.tap(find.byTooltip('Обновить'));
            await tester.pumpAndSettle();
          }
          await tap(tester, 'Открыть видео');
          expect(find.text('0:00 / 0:40'), findsOneWidget);
          await tester.enterText(
            find.byType(TextField),
            value?.toString() ?? '',
          );
          await tester.pump();
          expectAllActions(tester);
          await tap(tester, choice.key);
          var reason = choice.value.$2;
          if (choice.key == 'Не выполнено') {
            expect(repo.commands, isEmpty);
            reason = switch (value) {
              null => 'Другое упражнение',
              28 => 'Мало повторений',
              55 => 'Не выдержано время',
              _ => 'Другой вариант',
            };
            await tap(tester, reason);
            expect(repo.commands, isEmpty);
            await tap(tester, 'Подтвердить отказ');
          }
          final command = repo.commands.single;
          expect(command.verdict, choice.value.$1);
          expect(command.reason, reason);
          expect(command.caseVersion, 3);
          if (choice.key == 'Reject' || value == null) {
            expect(command.toJson()['observed'], isNull);
          } else {
            expect(command.observed!.value, value);
            expect(command.observed!.unit, seconds ? 'SECOND' : 'REP');
            expect(
              find.text('Цель · ${repo.task.target.label}'),
              findsOneWidget,
            );
            expect(
              find.text('Ваш результат · $value ${seconds ? 'сек' : 'раз'}'),
              findsOneWidget,
            );
            if (value == 30 || value == 60) {
              expect(
                find.text(seconds ? '55 сек → 60 сек' : '28 раз → 30 раз'),
                findsOneWidget,
              );
            }
          }
          expect(find.text('Решение сохранено'), findsOneWidget);
          expect(
            find.textContaining('24 часов'),
            choice.key == 'Нарушена техника' ? findsOneWidget : findsNothing,
          );
          repo.commands.clear();
          await tap(tester, 'К очереди');
          expect(find.text('Все видео проверены.'), findsOneWidget);
        }
      },
    );
  }

  testWidgets(
    'lost receipt can be recovered after leaving a closed card with identical command',
    (tester) async {
      repo.failure = const IdentityNetworkException();
      await start(tester);
      await tap(tester, 'Открыть видео');
      await tap(tester, 'Засчитать');
      expect(find.text('Повторить отправку'), findsOneWidget);
      repo.closed = true;
      repo.failure = null;
      repo.listFailure = denied(403);
      await tap(tester, 'К очереди');
      expect(find.text('Нет доступа к очереди.'), findsOneWidget);
      expect(find.text('Решение не подтверждено'), findsNothing);
      expect(find.text('Отжимания'), findsNothing);
      repo.listFailure = denied(503);
      await tap(tester, 'Повторить');
      expect(find.text('Решение не подтверждено'), findsNothing);
      expect(repo.commands, hasLength(1));
      repo.listFailure = null;
      await tap(tester, 'Повторить');
      await tap(tester, 'Решение не подтверждено');
      await tap(tester, 'Повторить отправку');
      expect(repo.commands.last, same(repo.commands.first));
      expect(repo.commands, hasLength(2));
      expect(repo.grants, 1);
      expect(find.text('Решение сохранено'), findsOneWidget);
    },
  );

  testWidgets(
    'pending command cannot survive losing the role while on another tab',
    (tester) async {
      repo.failure = const IdentityNetworkException();
      await start(tester);
      await tap(tester, 'Открыть видео');
      await tap(tester, 'Засчитать');
      await tap(tester, 'К очереди');
      expect(find.text('Решение не подтверждено'), findsOneWidget);
      await tap(tester, 'Home');
      final auth = container.read(authRepositoryProvider);
      identity.access = token(['USER']);
      await auth.restore();
      await tester.pumpAndSettle();
      identity.access = token(['MODERATOR']);
      await auth.restore();
      await tester.pumpAndSettle();
      await tap(tester, 'Moderation');
      expect(find.text('Решение не подтверждено'), findsNothing);
      expect(find.text('Открыть видео'), findsOneWidget);
    },
  );

  testWidgets(
    'validation keeps corrections; stale version returns to refreshed queue',
    (tester) async {
      await start(tester);
      await tap(tester, 'Открыть видео');
      await tester.enterText(find.byType(TextField), '31');
      repo.failure = denied(422);
      await tap(tester, 'Засчитать');
      expect(find.textContaining('Проверьте поля'), findsOneWidget);
      expect(
        tester.widget<TextField>(find.byType(TextField)).controller!.text,
        '31',
      );
      repo.failure = denied(409);
      repo.closed = true;
      await tap(tester, 'Нарушена техника');
      expect(repo.commands, hasLength(2));
      expect(repo.commands.last.key, isNot(repo.commands.first.key));
      await tap(tester, 'Обновить очередь');
      expect(find.text('Все видео проверены.'), findsOneWidget);
    },
  );
}
