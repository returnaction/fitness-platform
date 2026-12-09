import 'package:fitness_app/features/auth/auth_controller.dart';
import 'package:fitness_app/features/challenges/catalog.dart';
import 'package:fitness_app/features/challenges/challenge_store.dart';
import 'package:fitness_app/features/challenges/challenges_screen.dart';
import 'package:fitness_app/features/home/wallet_balance.dart';
import 'package:fitness_app/features/home/wallet_repository.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import 'challenge_creation_test.dart' show Disk, Session, Wallet;
import 'challenge_join_test.dart' show JoinApi;
import 'challenge_detail_test.dart' show detailJson;
import 'challenge_discovery_test.dart' show row, firstId, listPath;

class ResultApi extends JoinApi {
  int listings = 0;
  final personalRequests = <String>[];
  @override
  Future<Json> get(String path, {required Map<String, String> headers}) async {
    if (path == listPath) {
      listings++;
      return {
        'items': keys.isEmpty ? [row(firstId, 'Morning duel', maximum: 2)] : [],
        'nextCursor': null,
      };
    }
    if (path == '$listPath/me') {
      personalRequests.add(path);
      return {
        'items': [
          {
            ...row(firstId, 'Morning duel', maximum: 2),
            'joined': 2,
            'status': 'OPEN',
            'participationStatus': 'JOINED',
            'isCreator': false,
          },
        ],
        'nextCursor': null,
      };
    }
    expect(path, '$listPath/$firstId');
    final json = detailJson();
    return {
      ...json,
      'maxParticipants': 2,
      'joined': 1,
      'participants': [json['participants'][0]],
    };
  }
}

class ResultWallet extends Wallet {
  ResultWallet(this.api);
  final ResultApi api;
  bool offlineAfterJoin = true;
  @override
  Future<WalletBalance> getOwnWalletBalance() async {
    if (api.keys.isEmpty) {
      return const WalletBalance(availableBalance: 30, lockedBalance: 5);
    }
    if (offlineAfterJoin) throw Exception('offline');
    return const WalletBalance(availableBalance: 20, lockedBalance: 15);
  }
}

void main() {
  testWidgets(
    'confirmed entry survives wallet failure; retry reads new totals and list',
    (tester) async {
      final api = ResultApi(), store = ChallengeStore(Disk());
      final wallet = ResultWallet(api);
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authRepositoryProvider.overrideWithValue(Session()),
            identityApiClientProvider.overrideWithValue(api),
            challengeStoreProvider.overrideWithValue(store),
            walletRepositoryProvider.overrideWithValue(wallet),
          ],
          child: const MaterialApp(home: ChallengesScreen()),
        ),
      );
      await tester.pumpAndSettle();
      for (final label in ['Morning duel', 'Join for 10 coins', 'Confirm']) {
        await tester.tap(find.text(label));
        await tester.pumpAndSettle();
      }
      expect(find.text('You have joined!'), findsOneWidget);
      expect(find.text('Could not update your balance.'), findsOneWidget);
      wallet.offlineAfterJoin = false;
      await tester.tap(find.text('Refresh balance'));
      await tester.pumpAndSettle();
      expect(find.text('Available: 20 · Locked: 15 coins'), findsOneWidget);
      expect(find.text('Stake reserved: 10 coins'), findsOneWidget);
      await tester.tap(find.text('My challenges'));
      await tester.pumpAndSettle();
      expect(find.text('Duel · 2 of 2 participants'), findsOneWidget);
      expect(api.personalRequests, ['$listPath/me']);
      expect(find.text('20 coins'), findsOneWidget);
      await tester.tap(find.text('Find'));
      await tester.pumpAndSettle();
      expect(find.text('No challenges available.'), findsOneWidget);
      expect(find.text('Morning duel'), findsNothing);
      expect(api.listings, 2);
      expect(api.keys.length, 1);
    },
  );
}
