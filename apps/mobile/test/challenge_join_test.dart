import 'dart:async' show Completer;

import 'package:fitness_app/core/network/identity_api_error.dart';
import 'package:fitness_app/features/auth/auth_repository.dart';
import 'package:fitness_app/features/auth/auth_controller.dart';
import 'package:fitness_app/features/challenges/catalog.dart';
import 'package:fitness_app/features/challenges/challenge_page.dart';
import 'package:fitness_app/features/challenges/challenge_store.dart';
import 'package:fitness_app/features/challenges/join_repository.dart';
import 'package:fitness_app/features/challenges/join_screen.dart';
import 'package:fitness_app/features/home/wallet_balance.dart';
import 'package:fitness_app/features/home/wallet_repository.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:uuid/uuid.dart';

import 'challenge_creation_test.dart' show Disk, Session, Api, Wallet;
import 'challenge_discovery_test.dart' show row, firstId, secondId;

final challenge = ChallengeSummary.fromJson(
  row(firstId, 'Morning duel', maximum: 2),
);
final joined = {'challengeId': firstId, 'participationStatus': 'JOINED'};
final pending = {
  'operationId': secondId,
  'status': 'PENDING',
  'statusUrl': '/api/v1/challenge-operations/$secondId',
};

class JoinApi extends Api {
  final keys = <String>[];
  Object answer = joined;
  @override
  Future<Json> get(String path, {required Map<String, String> headers}) async {
    expect(path, '/api/v1/challenge-operations/$secondId');
    expect(headers['Authorization'], 'Bearer test');
    gets.add(path);
    return readAnswer();
  }

  @override
  Future<Json> post(
    String path, {
    Object? data,
    Map<String, String>? headers,
  }) async {
    expect(path, '/api/v1/challenges/$firstId/joins');
    expect(data, isNull);
    expect(headers!['Authorization'], 'Bearer test');
    keys.add(headers['Idempotency-Key']!);
    return readAnswer();
  }

  Future<Json> readAnswer() async {
    final value = answer;
    if (value is Exception) throw value;
    if (value is Future<Json>) return value;
    return value as Json;
  }
}

class OfflineWallet extends Wallet {
  bool offline = true;
  @override
  Future<WalletBalance> getOwnWalletBalance() async {
    if (offline) throw Exception('offline');
    return super.getOwnWalletBalance();
  }
}

void main() {
  late JoinApi api;
  late Disk disk;
  late ChallengeStore store;
  late JoinRepository repo;
  late Session auth;
  setUp(() {
    api = JoinApi();
    disk = Disk();
    store = ChallengeStore(disk);
    auth = Session();
    repo = JoinRepository(api, auth, store, const Uuid());
  });

  test('save before POST, concurrent resolution shares one command', () async {
    disk.fail = true;
    await expectLater(repo.prepare('owner', challenge), throwsStateError);
    expect(api.keys, isEmpty);
    disk.fail = false;
    final attempts = await Future.wait([
      repo.prepare('owner', challenge),
      repo.prepare('owner', challenge),
    ]);
    expect(attempts[0].key, attempts[1].key);
    final replies = await Future.wait(
      attempts.map((a) => repo.resolve('owner', a.key)),
    );
    expect(api.keys, [attempts.first.key]);
    expect(replies.last.status, 'SUCCEEDED');
  });
  for (final terminal in ['SUCCEEDED', 'FAILED']) {
    test('resume after lost reply and restart, pending to $terminal', () async {
      final a = await repo.prepare('owner', challenge);
      api.answer = const IdentityNetworkException();
      await expectLater(
        repo.resolve('owner', a.key),
        throwsA(isA<IdentityNetworkException>()),
      );
      final resumed = JoinRepository(
        api,
        auth,
        ChallengeStore(disk),
        const Uuid(),
      );
      api.answer = pending;
      expect((await resumed.resolve('owner', a.key)).operationId, secondId);
      expect(api.keys, [a.key, a.key]);
      final restarted = JoinRepository(
        api,
        auth,
        ChallengeStore(disk),
        const Uuid(),
      );
      api.answer = {'operationId': secondId, 'status': 'PENDING'};
      expect((await restarted.resolve('owner', a.key)).status, 'PENDING');
      api.answer = {
        'operationId': secondId,
        'status': terminal,
        if (terminal == 'SUCCEEDED')
          'result': joined
        else
          'error': {'code': 'challenge_full'},
      };
      final done = await restarted.resolve('owner', a.key);
      expect(done.status, terminal);
      expect(done.code, terminal == 'FAILED' ? 'challenge_full' : null);
      expect(api.gets.length, 2);
      expect(api.keys, [a.key, a.key]);
    });
  }
  test(
    'late reply after account switch cannot finalize or send as another player',
    () async {
      final a = await repo.prepare('owner', challenge);
      final reply = Completer<Json>();
      api.answer = reply.future;
      final request = repo.resolve('owner', a.key);
      while (api.keys.isEmpty) {
        await Future<void>.delayed(Duration.zero);
      }
      auth.owner = 'second';
      auth.sessionGeneration++;
      reply.complete(joined);
      await expectLater(request, throwsA(isA<SessionChangedException>()));
      await expectLater(
        repo.resolve('owner', a.key),
        throwsA(isA<SessionChangedException>()),
      );
      expect((await store.read('second')).joins, isEmpty);
      expect((await store.read('owner')).joins[a.key]!.status, 'SENDING');
      auth.owner = 'owner';
      auth.sessionGeneration++;
      api.answer = joined;
      expect((await repo.resolve('owner', a.key)).status, 'SUCCEEDED');
      expect(api.keys, [a.key, a.key]);
    },
  );
  test('pending response is recorded with its operation ID', () async {
    api.answer = pending;
    final a = await repo.prepare('owner', challenge);
    await repo.resolve('owner', a.key);
    final saved = (await store.read('owner')).joins[a.key]!;
    expect(saved.operationId, secondId);
    expect(saved.status, 'PENDING');
  });

  for (final (code, message) in [
    (null, 'You have joined!'),
    ('challenge_full', 'Another player took the last place'),
    ('recruitment_closed', 'Recruitment closed'),
  ]) {
    testWidgets('entry result shows "$message" in the app language', (
      tester,
    ) async {
      store = ChallengeStore(disk);
      repo = JoinRepository(api, auth, store, const Uuid());
      final a = await repo.prepare('owner', challenge);
      api.answer = code == 'recruitment_closed'
          ? IdentityApiException(statusCode: 409, code: code!, message: '')
          : pending;
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authRepositoryProvider.overrideWithValue(auth),
            joinRepositoryProvider.overrideWithValue(repo),
            walletRepositoryProvider.overrideWithValue(Wallet()),
          ],
          child: MaterialApp(
            home: JoinResultScreen(owner: 'owner', initial: a),
          ),
        ),
      );
      await tester.pumpAndSettle();
      if (code != 'recruitment_closed') {
        expect(find.text('Checking your entry…'), findsOneWidget);
        api.answer = {
          'operationId': secondId,
          if (code == null) ...{
            'status': 'SUCCEEDED',
            'result': joined,
          } else ...{
            'status': 'FAILED',
            'error': {'code': code},
          },
        };
        await tester.pump(const Duration(seconds: 3));
        await tester.pumpAndSettle();
      }
      expect(find.text(message), findsOneWidget);
      await tester.pump(const Duration(seconds: 10));
      expect(api.gets.length, code == 'recruitment_closed' ? 0 : 1);
      expect(api.keys, [a.key]);
    });
  }
  for (final code in [
    'already_joined',
    'challenge_full',
    'insufficient_coins',
    'recruitment_closed',
    'scheduled_start_passed',
    'stake_already_reserved',
    'join_in_progress',
  ]) {
    test('join refusal $code', () async {
      api.answer = IdentityApiException(
        statusCode: 409,
        code: code,
        message: '',
      );
      final a = await repo.prepare('owner', challenge);
      final result = await repo.resolve('owner', a.key);
      expect(result.code, code);
      expect(result.status, 'FAILED');
    });
  }
  testWidgets(
    'cancel sends nothing; missing balance requires retry; double tap confirms once',
    (tester) async {
      final wallet = OfflineWallet();
      store = ChallengeStore(disk);
      repo = JoinRepository(api, auth, store, const Uuid());
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authRepositoryProvider.overrideWithValue(auth),
            joinRepositoryProvider.overrideWithValue(repo),
            walletRepositoryProvider.overrideWithValue(wallet),
          ],
          child: MaterialApp(
            home: Builder(
              builder: (context) => Scaffold(
                body: TextButton(
                  onPressed: () => Navigator.push(
                    context,
                    MaterialPageRoute<void>(
                      builder: (_) => JoinConfirmation(challenge: challenge),
                    ),
                  ),
                  child: const Text('Open'),
                ),
              ),
            ),
          ),
        ),
      );
      await tester.tap(find.text('Open'));
      await tester.pumpAndSettle();
      expect(find.text('Confirm'), findsNothing);
      await tester.pageBack();
      await tester.pumpAndSettle();
      expect(api.keys, isEmpty);
      await tester.tap(find.text('Open'));
      await tester.pumpAndSettle();
      wallet.offline = false;
      await tester.tap(find.text('Refresh balance'));
      await tester.pumpAndSettle();
      expect(find.text('Expected balance: 90 coins'), findsOneWidget);
      await tester.tap(find.text('Confirm'));
      await tester.tap(find.text('Confirm'));
      await tester.pumpAndSettle();
      expect(api.keys.length, 1);
      expect(find.text('You have joined!'), findsOneWidget);
    },
  );
}
