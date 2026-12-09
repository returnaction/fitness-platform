import 'dart:convert';
import 'dart:async' show Completer;

import 'package:dio/dio.dart';
import 'package:fitness_app/core/network/identity_api_client.dart';
import 'package:fitness_app/core/network/identity_api_error.dart';
import 'package:fitness_app/core/security/token_storage.dart';
import 'package:fitness_app/features/auth/auth_controller.dart';
import 'package:fitness_app/features/auth/auth_repository.dart';
import 'package:fitness_app/features/challenges/catalog.dart';
import 'package:fitness_app/features/challenges/challenge_draft.dart';
import 'package:fitness_app/features/challenges/challenge_editor.dart';
import 'package:fitness_app/features/challenges/challenge_repository.dart';
import 'package:fitness_app/features/challenges/challenge_store.dart';
import 'package:fitness_app/features/challenges/challenge_terms.dart';
import 'package:fitness_app/features/challenges/challenges_screen.dart';
import 'package:fitness_app/features/home/wallet_balance.dart';
import 'package:fitness_app/features/home/wallet_repository.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

class Disk implements SecureValueStore {
  final values = <String, String>{};
  bool fail = false;
  @override
  Future<String?> read(String key) async => values[key];
  @override
  Future<void> delete(String key) async {
    values.remove(key);
  }

  @override
  Future<void> write(String key, String value) async {
    if (fail) throw StateError('Full');
    values[key] = value;
  }
}

class Session extends Fake implements AuthRepository {
  String owner = 'owner';
  @override
  int sessionGeneration = 0;
  @override
  Future<String> profileAccountId() async => owner;
  @override
  Future<T> authenticatedRequest<T>(Future<T> Function(String) action) =>
      action('test');
}

class Wallet extends Fake implements WalletRepository {
  @override
  Future<WalletBalance> getOwnWalletBalance() async =>
      const WalletBalance(availableBalance: 100, lockedBalance: 0);
}

const operation = '00000000-0000-4000-8000-000000000022';
const success = {
  'challengeId': '00000000-0000-4000-8000-000000000023',
  'status': 'OPEN',
  'participationStatus': 'JOINED',
};
final catalog = {
  'categories': [
    {'name': 'Empty', 'exercises': []},
    {
      'name': 'Bodyweight',
      'exercises': [
        {
          'id': 6,
          'name': 'Plank',
          'metric': 'DURATION',
          'description': 'Hold steady.',
          'defaultVariationId': 12,
          'variations': [
            {
              'id': 12,
              'name': 'Standard',
              'description': 'Elbow plank',
              'instructions': 'Keep your back level.',
              'minTarget': 5,
              'maxTarget': 60,
              'targetStep': 5,
            },
          ],
        },
      ],
    },
  ],
};

class Api extends IdentityApiClient {
  Api() : super(Dio());
  final posts = <String>[], gets = <String>[];
  Object response = success;
  Object catalogResponse = catalog;
  Future<void>? waitForCatalog;
  @override
  Future<Json> get(String path, {required Map<String, String> headers}) async {
    gets.add(path);
    if (path == '/api/v1/challenges') return {'items': [], 'nextCursor': null};
    if (path == '/api/v1/exercise-catalog') {
      await waitForCatalog;
      if (catalogResponse is Exception) throw catalogResponse;
      return catalogResponse as Json;
    }
    expect(path, '/api/v1/challenge-operations/$operation');
    return reply();
  }

  @override
  Future<Json> post(
    String path, {
    Object? data,
    Map<String, String>? headers,
  }) async {
    expect(path, '/api/v1/challenges');
    posts.add(jsonEncode([headers!['Idempotency-Key'], data]));
    return reply();
  }

  Json reply() {
    if (response is Exception) throw response;
    return response as Json;
  }
}

ChallengeDraft sample(int days) => ChallengeDraft('draft')
  ..mode = 'GROUP'
  ..title = 'Training'
  ..scheduled = true
  ..min = '3'
  ..max = ''
  ..start = DateTime(2035, 5, 12, 10)
  ..days = List.generate(
    days,
    (_) => List.generate(
      10,
      (_) => ProgramTask(6, 12, 'DURATION', 30, 'Plank', 'Standard'),
    ),
  );

void main() {
  for (final mode in ['HEAD_TO_HEAD', 'GROUP']) {
    testWidgets('$mode shows two start choices above the date picker', (
      tester,
    ) async {
      await tester.binding.setSurfaceSize(const Size(320, 900));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      final draft = ChallengeDraft('draft')..mode = mode;
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: ListView(
              padding: const EdgeInsets.all(20),
              children: [
                StatefulBuilder(
                  builder: (_, rebuild) => ChallengeTerms(
                    draft: draft,
                    onChange: () => rebuild(() {}),
                    balance: 10,
                    refreshBalance: () {},
                  ),
                ),
              ],
            ),
          ),
        ),
      );

      final full = find.widgetWithText(OutlinedButton, 'When full');
      final scheduled = find.widgetWithText(
        OutlinedButton,
        'At a scheduled time',
      );
      final date = find.text('Choose date and time');
      Finder checkIn(Finder button) =>
          find.descendant(of: button, matching: find.byIcon(Icons.check));
      expect(tester.getSize(full), tester.getSize(scheduled));
      expect(tester.getRect(full).top, tester.getRect(scheduled).top);
      expect(
        tester.getRect(full).right,
        lessThan(tester.getRect(scheduled).left),
      );
      expect(checkIn(full), findsOneWidget);
      expect(date, findsNothing);

      await tester.tap(scheduled);
      await tester.pumpAndSettle();
      expect(checkIn(scheduled), findsOneWidget);
      expect(checkIn(full), findsNothing);
      expect(ChallengeDraft.fromJson(draft.toJson()).scheduled, isTrue);
      final dateButton = find.widgetWithText(
        OutlinedButton,
        'Choose date and time',
      );
      expect(tester.getRect(dateButton).left, tester.getRect(full).left);
      expect(tester.getRect(dateButton).right, tester.getRect(scheduled).right);
      expect(
        tester.getRect(dateButton).top,
        greaterThan(tester.getRect(full).bottom),
      );
      await tester.tap(date);
      await tester.pumpAndSettle();
      expect(find.byType(DatePickerDialog), findsOneWidget);
      await tester.tap(find.text('Cancel'));
      await tester.pumpAndSettle();
      await tester.tap(full);
      await tester.pumpAndSettle();
      expect(date, findsNothing);
      expect(checkIn(full), findsOneWidget);
      expect(draft.payload()['start']['mode'], 'WHEN_FULL');
      expect(tester.takeException(), isNull);
    });
  }

  testWidgets('group places share one row and keep an optional maximum', (
    tester,
  ) async {
    await tester.binding.setSurfaceSize(const Size(320, 800));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    final draft = sample(1)..max = '4';
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: ListView(
            padding: const EdgeInsets.all(20),
            children: [
              StatefulBuilder(
                builder: (_, rebuild) => ChallengeTerms(
                  draft: draft,
                  onChange: () => rebuild(() {}),
                  balance: 10,
                  refreshBalance: () {},
                ),
              ),
            ],
          ),
        ),
      ),
    );
    Finder button(String name) =>
        find.byWidgetPredicate((w) => w is IconButton && w.tooltip == name);
    final lessMin = button('Decrease minimum places'),
        moreMin = button('Increase minimum places');
    final lessMax = button('Decrease maximum places'),
        moreMax = button('Increase maximum places');
    expect(tester.getCenter(lessMin).dy, tester.getCenter(moreMax).dy);
    expect(
      tester.getRect(moreMin).right,
      lessThan(tester.getRect(lessMax).left),
    );
    Future<void> tap(Finder f) async {
      await tester.tap(f);
      await tester.pump();
    }

    await tap(moreMin);
    expect(draft.min, '4');
    expect(tester.widget<IconButton>(moreMin).onPressed, isNull);
    expect(tester.widget<IconButton>(lessMax).onPressed, isNull);
    await tap(moreMax);
    expect(draft.max, '5');
    await tap(lessMax);
    await tap(lessMin);
    expect([draft.min, draft.max], ['3', '4']);
    Finder input(String label) => find.descendant(
      of: find.byWidgetPredicate(
        (w) => w is Semantics && w.properties.label == label,
      ),
      matching: find.byType(TextField),
    );
    await tester.enterText(input('Minimum places'), '2');
    await tester.enterText(input('Maximum places'), '');
    await tester.pump();
    expect(tester.widget<IconButton>(lessMin).onPressed, isNull);
    expect(draft.payload()['participants'], {'min': 2, 'max': null});
    expect(draft.termsError(DateTime(2035, 5, 1)), isNull);
    draft.scheduled = false;
    expect(draft.termsError(DateTime(2035, 5, 1))?.field, 'participants.max');
    await tap(moreMax);
    expect(draft.max, '2');
  });
  late Disk disk;
  late ChallengeStore store;
  late Api api;
  late Session auth;
  late ChallengeRepository repo;
  setUp(() {
    disk = Disk();
    store = ChallengeStore(disk);
    api = Api();
    auth = Session();
    repo = ChallengeRepository(api, auth, store);
  });

  for (final mode in ['HEAD_TO_HEAD', 'GROUP']) {
    testWidgets('$mode shows the missing title error only at Title', (
      tester,
    ) async {
      await tester.binding.setSurfaceSize(const Size(400, 1000));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            challengeRepositoryProvider.overrideWithValue(repo),
            challengeStoreProvider.overrideWithValue(store),
            walletRepositoryProvider.overrideWithValue(Wallet()),
          ],
          child: MaterialApp(
            home: ChallengeEditor(
              owner: 'owner',
              draft: ChallengeDraft('draft')..mode = mode,
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.text('Continue to program'));
      await tester.pumpAndSettle();
      final title = find.byKey(const ValueKey('Title'));
      final hint = find.text('Enter a title of 1–100 characters.');
      expect(hint, findsOneWidget);
      expect(find.descendant(of: title, matching: hint), findsOneWidget);
      await tester.enterText(title, 'Morning run');
      await tester.pumpAndSettle();
      expect(hint, findsNothing);
    });

    testWidgets(
      '$mode marks the date button until the scheduled time is fixed',
      (tester) async {
        final draft = ChallengeDraft('draft')
          ..title = 'Morning run'
          ..mode = mode
          ..scheduled = true;
        await tester.pumpWidget(
          ProviderScope(
            overrides: [
              challengeRepositoryProvider.overrideWithValue(repo),
              challengeStoreProvider.overrideWithValue(store),
              walletRepositoryProvider.overrideWithValue(Wallet()),
            ],
            child: MaterialApp(
              home: ChallengeEditor(owner: 'owner', draft: draft),
            ),
          ),
        );
        await tester.pumpAndSettle();
        final next = find.widgetWithText(FilledButton, 'Continue to program');
        final button = find.widgetWithText(
          OutlinedButton,
          'Choose date and time',
        );
        final hint = find.text('Choose a future start time.');
        for (var attempt = 0; attempt < 2; attempt++) {
          await tester.scrollUntilVisible(
            next,
            160,
            scrollable: find.byType(Scrollable).first,
          );
          await tester.pumpAndSettle();
          await tester.tap(next);
          await tester.pump();
          await tester.pump();
          final origin = tester.getCenter(button);
          await tester.pump(const Duration(milliseconds: 40));
          expect(tester.getCenter(button).dx, greaterThan(origin.dx));
          await tester.pumpAndSettle();
          expect(tester.getCenter(button), origin);
          expect(hint, findsOneWidget);
          expect(
            tester.getRect(hint).top - tester.getRect(button).bottom,
            closeTo(4, 0.1),
          );
          expect(
            tester
                .getRect(hint)
                .overlaps(tester.getRect(find.byType(ListView))),
            isTrue,
          );
          final color = Theme.of(tester.element(button)).colorScheme.error;
          expect(
            tester
                .widget<OutlinedButton>(button)
                .style
                ?.side
                ?.resolve({})
                ?.color,
            color,
          );
        }
        await tester.tap(button);
        await tester.pumpAndSettle();
        await tester.tap(find.text('Cancel'));
        await tester.pumpAndSettle();
        expect(hint, findsOneWidget);
        if (mode == 'GROUP') {
          await tester.tap(button);
          await tester.pumpAndSettle();
          await tester.tap(find.byTooltip('Next month'));
          await tester.pumpAndSettle();
          await tester.tap(find.text('15'));
          await tester.tap(find.text('OK'));
          await tester.pumpAndSettle();
          await tester.tap(find.text('OK'));
        } else {
          await tester.tap(find.text('When full'));
        }
        await tester.pumpAndSettle();
        expect(hint, findsNothing);
        await tester.scrollUntilVisible(
          next,
          160,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        await tester.tap(next);
        await tester.pumpAndSettle();
        expect(find.text('2 · Program'), findsOneWidget);
      },
    );
  }

  test(
    '30 × 10 survives storage; schedule, positions, units and stake match API',
    () async {
      final d = sample(30);
      expect(d.termsError(DateTime(2035, 5, 1)), isNull);
      await store.change('owner', (w) => w.draft = d);
      final restored = (await ChallengeStore(disk).read('owner')).draft!;
      expect(restored.days.expand((tasks) => tasks), hasLength(300));
      final body = restored.payload();
      expect(body['start']['scheduledAt'], d.start!.toUtc().toIso8601String());
      expect(body['participants'], {'min': 3, 'max': null});
      expect(body['days'][29]['tasks'][9], {
        'position': 10,
        'exerciseId': 6,
        'variationId': 12,
        'metric': 'DURATION',
        'targetValue': 30,
      });
      restored.scheduled = false;
      expect(restored.termsError(DateTime.now()), isNotNull);
      restored.mode = 'HEAD_TO_HEAD';
      expect(restored.payload()['participants'], {'min': 2, 'max': 2});
      final c = await repo.catalog();
      expect(c.categories.first.exercises, isEmpty);
      expect(c.exercise(6)!.variations.single.accepts(31), isFalse);
      expect(restored.days.first.first.availableIn(c), isTrue);
      expect(
        restored.days.first.first.availableIn(
          ExerciseCatalog({'categories': []}),
        ),
        isFalse,
      );
    },
  );

  test('disk failure preserves draft and sends no POST', () async {
    final d = sample(1);
    await store.change('owner', (w) => w.draft = d);
    disk.fail = true;
    await expectLater(store.submit('owner', d, 'key'), throwsStateError);
    expect((await store.read('owner')).draft?.id, d.id);
    expect(api.posts, isEmpty);
  });

  test('lost POST and concurrent retry reuse key and body; restart after 202 uses GET', () async {
    final d = sample(1);
    await store.change('owner', (w) => w.draft = d);
    await store.submit('owner', d, 'key');
    await expectLater(
      store.submit('owner', d, 'another-key'),
      throwsStateError,
    );
    api.response = const IdentityNetworkException();
    await expectLater(
      repo.resolve('owner', 'key'),
      throwsA(isA<IdentityNetworkException>()),
    );
    await store.change(
      'owner',
      (w) => w.draft = ChallengeDraft('second')..title = 'Second',
    );
    api.response = {
      'operationId': operation,
      'status': 'PENDING',
      'statusUrl': '/api/v1/challenge-operations/$operation',
    };
    await Future.wait([
      repo.resolve('owner', 'key'),
      repo.resolve('owner', 'key'),
    ]);
    expect(api.posts, hasLength(2));
    expect(api.posts[0], api.posts[1]);
    auth.owner = 'another';
    await expectLater(
      repo.resolve('owner', 'key'),
      throwsA(isA<SessionChangedException>()),
    );
    expect((await store.read('another')).attempts, isEmpty);
    auth.owner = 'owner';
    api.response = {
      'status': 'SUCCEEDED',
      'operationId': operation,
      'result': success,
    };
    final restarted = ChallengeRepository(api, auth, ChallengeStore(disk));
    expect((await restarted.resolve('owner', 'key')).succeeded, isTrue);
    expect(api.posts, hasLength(2));
    expect(api.gets, hasLength(1));
    expect((await store.read('owner')).draft?.title, 'Second');
  });

  test(
    'confirmed failures and conflicts retain source and request ID',
    () async {
      for (final (status, code) in [
        (422, 'validation_error'),
        (409, 'scheduled_start_passed'),
        (409, 'insufficient_coins'),
        (409, 'idempotency_key_conflict'),
      ]) {
        final d = sample(1);
        await store.change('owner', (w) => w.draft = d);
        await store.submit('owner', d, code);
        api.response = IdentityApiException(
          statusCode: status,
          code: code,
          message: 'error',
          requestId: 'trace',
          details: const [
            ApiFieldError(field: 'days[0].tasks[0].targetValue', code: 'range'),
          ],
        );
        final attempt = await repo.resolve('owner', code);
        expect(attempt.unknown, code == 'idempotency_key_conflict');
        expect(attempt.requestId, 'trace');
        expect(attempt.form['title'], 'Training');
        final count = api.posts.length;
        await repo.resolve('owner', code);
        expect(api.posts, hasLength(count));
      }
    },
  );

  test('catalog retry, empty response and session denials', () async {
    for (final (status, code) in [
      (401, 'invalid_access_token'),
      (403, 'access_denied'),
      (503, 'catalog_unavailable'),
    ]) {
      api.catalogResponse = IdentityApiException(
        statusCode: status,
        code: code,
        message: 'error',
      );
      await expectLater(
        repo.catalog(),
        throwsA(
          isA<IdentityApiException>().having(
            (e) => e.statusCode,
            'status',
            status,
          ),
        ),
      );
    }
    api.catalogResponse = {'categories': []};
    expect((await repo.catalog()).categories, isEmpty);
    api.catalogResponse = catalog;
    expect((await repo.catalog()).exercise(6)?.defaultId, 12);
  });

  test(
    '404 preserves pending record and explicit recovery uses the original body',
    () async {
      final draft = sample(1);
      await store.change('owner', (w) => w.draft = draft);
      await store.submit('owner', draft, 'first');
      api.response = {'operationId': operation, 'status': 'PENDING'};
      await repo.resolve('owner', 'first');
      api.response = const IdentityApiException(
        statusCode: 404,
        code: 'operation_not_found',
        message: 'Missing',
      );
      expect((await repo.resolve('owner', 'first')).unknown, isTrue);
      await repo.resolve('owner', 'first');
      expect(api.gets, hasLength(1));
      api.response = success;
      expect(
        (await repo.resolve('owner', 'first', recover: true)).succeeded,
        isTrue,
      );
      expect(api.posts, hasLength(2));
      expect(api.posts.first, api.posts.last);
    },
  );

  test(
    'service outage and reauthentication preserve the exact pending POST',
    () async {
      final draft = sample(1);
      await store.change('owner', (w) => w.draft = draft);
      await store.submit('owner', draft, 'same-key');
      for (final (status, code) in [
        (503, 'catalog_unavailable'),
        (401, 'unauthenticated'),
      ]) {
        api.response = IdentityApiException(
          statusCode: status,
          code: code,
          message: 'Unavailable',
        );
        await expectLater(
          repo.resolve('owner', 'same-key'),
          throwsA(isA<IdentityApiException>()),
        );
        expect(
          (await store.read('owner')).attempts['same-key']?.status,
          'SENDING',
        );
      }
      api.response = success;
      expect((await repo.resolve('owner', 'same-key')).succeeded, isTrue);
      expect(api.posts.toSet(), hasLength(1));
    },
  );

  test('confirmed failure after restart preserves another draft', () async {
    final first = sample(7);
    await store.change('owner', (w) => w.draft = first);
    await store.submit('owner', first, 'key');
    api.response = {'operationId': operation, 'status': 'PENDING'};
    await repo.resolve('owner', 'key');
    await store.change(
      'owner',
      (w) => w.draft = ChallengeDraft('second')..stake = '7',
    );
    api.response = {
      'operationId': operation,
      'status': 'FAILED',
      'error': {'code': 'scheduled_start_passed', 'requestId': 'trace'},
    };
    final result = await ChallengeRepository(
      api,
      auth,
      ChallengeStore(disk),
    ).resolve('owner', 'key');
    expect(result.failed, isTrue);
    expect(result.code, 'scheduled_start_passed');
    expect((await store.read('owner')).draft?.stake, '7');
  });

  testWidgets(
    '422 for day seven opens the rejected exercise and saves the corrected goal',
    (tester) async {
      final draft = sample(7);
      store = ChallengeStore(disk);
      repo = ChallengeRepository(api, auth, store);
      await store.change('owner', (w) => w.draft = draft);
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            challengeRepositoryProvider.overrideWithValue(repo),
            challengeStoreProvider.overrideWithValue(store),
            walletRepositoryProvider.overrideWithValue(Wallet()),
          ],
          child: MaterialApp(
            home: ChallengeEditor(
              owner: 'owner',
              draft: draft,
              field: 'days[6].tasks[0].targetValue',
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('Choose exercise'), findsOneWidget);
      final target = find.widgetWithText(TextField, 'Target (seconds)');
      await tester.enterText(target, '50');
      final save = find.text('Save exercise');
      await tester.ensureVisible(save);
      await tester.tap(save);
      await tester.pumpAndSettle();
      expect((await store.read('owner')).draft!.days[6].first.value, 50);
      expect((await store.read('owner')).draft!.days[0].first.value, 30);
    },
  );

  testWidgets(
    'slow catalog leaves terms editable; one catalog is reused across days',
    (tester) async {
      final gate = Completer<void>();
      api.waitForCatalog = gate.future;
      final draft = sample(1)
        ..mode = 'GROUP'
        ..stake = '7'
        ..days = [[], []];
      store = ChallengeStore(disk);
      repo = ChallengeRepository(api, auth, store);
      await store.change('owner', (w) => w.draft = draft);
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            challengeRepositoryProvider.overrideWithValue(repo),
            challengeStoreProvider.overrideWithValue(store),
            walletRepositoryProvider.overrideWithValue(Wallet()),
          ],
          child: MaterialApp(
            home: ChallengeEditor(owner: 'owner', draft: draft),
          ),
        ),
      );
      Future<void> tap(Finder f) async {
        await tester.ensureVisible(f);
        await tester.tap(f);
        await tester.pump();
      }

      final amount = find.widgetWithText(TextField, 'Stake');
      final minus = find.byWidgetPredicate(
        (w) => w is IconButton && w.tooltip == 'Decrease stake',
      );
      final plus = find.byWidgetPredicate(
        (w) => w is IconButton && w.tooltip == 'Increase stake',
      );
      await tap(plus);
      expect(draft.stake, '8');
      await tap(minus);
      expect(draft.stake, '7');
      await tester.enterText(amount, '1');
      await tester.pump();
      expect(tester.widget<IconButton>(minus).onPressed, isNull);
      await tester.enterText(amount, '25');
      await tester.pump();
      await tap(plus);
      expect(draft.stake, '26');
      await tap(find.text('Continue to program'));
      expect(find.byType(LinearProgressIndicator), findsOneWidget);
      expect(
        tester
            .widget<OutlinedButton>(
              find.widgetWithText(OutlinedButton, 'Add exercise'),
            )
            .onPressed,
        isNull,
      );
      gate.complete();
      await tester.pumpAndSettle();
      for (final i in [1, 2]) {
        await tap(find.text('Day $i'));
        await tap(find.text('Add exercise'));
        await tester.pumpAndSettle();
        await tap(find.text('Add to day'));
        await tester.pumpAndSettle();
      }
      expect(api.gets, ['/api/v1/exercise-catalog']);
      await tap(find.text('Review challenge'));
      await tester.pumpAndSettle();
      expect(find.text('Publish · 26 coins'), findsOneWidget);
    },
  );

  testWidgets(
    'day and exercise limits preserve order after moving and removing',
    (tester) async {
      await tester.binding.setSurfaceSize(const Size(1000, 2400));
      addTearDown(() => tester.binding.setSurfaceSize(null));
      store = ChallengeStore(disk);
      repo = ChallengeRepository(api, auth, store);
      final draft = sample(30);
      draft.days.first[0] = ProgramTask(
        6,
        12,
        'DURATION',
        5,
        'Plank',
        'Standard',
      );
      draft.days.first[1] = ProgramTask(
        6,
        12,
        'DURATION',
        10,
        'Plank',
        'Standard',
      );
      await store.change('owner', (w) => w.draft = draft);
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            challengeRepositoryProvider.overrideWithValue(repo),
            challengeStoreProvider.overrideWithValue(store),
            walletRepositoryProvider.overrideWithValue(Wallet()),
          ],
          child: MaterialApp(
            home: ChallengeEditor(
              owner: 'owner',
              draft: draft,
              field: 'days[0]',
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
      expect(find.text('+ Day'), findsNothing);
      final add = find.widgetWithText(OutlinedButton, 'Add exercise');
      expect(tester.widget<OutlinedButton>(add).onPressed, isNull);
      await tester.tap(find.byTooltip('Move down').first);
      await tester.pumpAndSettle();
      expect(draft.days.first.take(2).map((task) => task.value), [10, 5]);
      await tester.tap(find.byTooltip('Remove exercise').first);
      await tester.pumpAndSettle();
      expect(tester.widget<OutlinedButton>(add).onPressed, isNotNull);
      final saved = (await store.read('owner')).draft!;
      expect(saved.days.first.length, 9);
      expect(saved.payload()['days'][0]['tasks'][0]['targetValue'], 5);
      expect(saved.payload()['days'][0]['tasks'][0]['position'], 1);
      await tester.tap(find.text('Remove this day'));
      await tester.pumpAndSettle();
      expect(draft.days.length, 29);
      await tester.tap(find.text('+ Day'));
      await tester.pumpAndSettle();
      expect(draft.days.length, 30);
      expect(draft.days.last, isEmpty);
    },
  );

  testWidgets(
    'author creates duel using loaded catalog, changes stake and confirms reservation',
    (tester) async {
      store = ChallengeStore(disk);
      repo = ChallengeRepository(api, auth, store);
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authRepositoryProvider.overrideWithValue(auth),
            challengeStoreProvider.overrideWithValue(store),
            challengeRepositoryProvider.overrideWithValue(repo),
            walletRepositoryProvider.overrideWithValue(Wallet()),
          ],
          child: const MaterialApp(home: ChallengesScreen()),
        ),
      );
      await tester.pumpAndSettle();
      Future<void> tap(String text) async {
        final f = find.text(text).last;
        await tester.ensureVisible(f);
        await tester.tap(f);
        await tester.pumpAndSettle();
      }

      await tap('Create challenge');
      await tap('Duel');
      await tester.enterText(
        find.widgetWithText(TextFormField, 'Title'),
        'Morning duel',
      );
      final plus = find.byTooltip('Increase stake');
      final amount = find.widgetWithText(TextField, 'Stake');
      final minus = find.byWidgetPredicate(
        (w) => w is IconButton && w.tooltip == 'Decrease stake',
      );
      await tester.enterText(amount, '7');
      await tester.pump();
      await tester.ensureVisible(plus);
      await tester.tap(plus);
      await tester.pumpAndSettle();
      expect(tester.widget<TextField>(amount).controller!.text, '8');
      await tester.tap(minus);
      await tester.pumpAndSettle();
      expect(tester.widget<TextField>(amount).controller!.text, '7');
      await tester.enterText(amount, '1');
      await tester.pump();
      expect(tester.widget<IconButton>(minus).onPressed, isNull);
      await tester.enterText(amount, '25');
      await tester.pump();
      await tester.tap(plus);
      await tester.pumpAndSettle();
      await tap('Continue to program');
      await tap('Add exercise');
      final minusTarget = find.byWidgetPredicate(
        (w) => w is IconButton && w.tooltip == 'Decrease target',
      );
      final plusTarget = find.byWidgetPredicate(
        (w) => w is IconButton && w.tooltip == 'Increase target',
      );
      expect(tester.widget<IconButton>(minusTarget).onPressed, isNull);
      await tester.ensureVisible(plusTarget);
      await tester.tap(plusTarget);
      await tester.pump();
      final target = find.widgetWithText(TextField, 'Target (seconds)');
      expect(tester.widget<TextField>(target).controller!.text, '10');
      await tester.enterText(target, '60');
      await tester.pump();
      expect(tester.widget<IconButton>(plusTarget).onPressed, isNull);
      await tester.tap(minusTarget);
      await tester.pump();
      expect(tester.widget<TextField>(target).controller!.text, '55');
      await tap('Add to day');
      await tap('Review challenge');
      await tap('Publish · 26 coins');
      expect(find.text('Published · You have joined'), findsOneWidget);
      expect(api.posts, hasLength(1));
      expect(api.gets, ['/api/v1/challenges', '/api/v1/exercise-catalog']);
      await tap('Done');
      expect(find.text('Create challenge'), findsOneWidget);
    },
  );
}
