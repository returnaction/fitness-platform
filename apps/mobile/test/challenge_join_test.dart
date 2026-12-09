
import 'package:fitness_app/core/network/identity_api_error.dart';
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
  test('pending response is recorded with its operation ID', () async {
    api.answer = pending;
    final a = await repo.prepare('owner', challenge);
    await repo.resolve('owner', a.key);
    final saved = (await store.read('owner')).joins[a.key]!;
    expect(saved.operationId, secondId);
    expect(saved.status, 'PENDING');
  });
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
