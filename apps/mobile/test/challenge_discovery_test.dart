import 'dart:async';

import 'package:fitness_app/features/app_shell/app_shell_screen.dart';
import 'package:fitness_app/features/auth/auth_controller.dart';
import 'package:fitness_app/features/challenges/catalog.dart';
import 'package:fitness_app/features/challenges/challenge_draft.dart';
import 'package:fitness_app/features/challenges/challenge_editor.dart';
import 'package:fitness_app/features/challenges/challenge_repository.dart';
import 'package:fitness_app/features/challenges/challenge_store.dart';
import 'package:fitness_app/features/coins/daily_reward_controller.dart';
import 'package:fitness_app/features/home/wallet_repository.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import 'challenge_creation_test.dart' show Api, Disk, Session, Wallet;
import 'home_screen_test.dart' show RewardApi, TestAuth;

const listPath = '/api/v1/challenges';
const firstId = '00000000-0000-4000-8000-000000000001';
const secondId = '00000000-0000-4000-8000-000000000002';

Json row(String id, String title, {int? maximum}) => {
  'challengeId': id,
  'title': title,
  'mode': maximum == 2 ? 'HEAD_TO_HEAD' : 'GROUP',
  'joined': 1,
  'maxParticipants': maximum,
  'stakeAmount': 10,
  'startMode': 'AT_SCHEDULE',
  'scheduledAt': '2035-05-01T10:00:00Z',
};

class DiscoveryApi extends Api {
  final requests = <String>[];
  final pages = <Completer<Json>>[];

  @override
  Future<Json> get(String path, {required Map<String, String> headers}) {
    if (path == '/api/v1/exercise-catalog') {
      return super.get(path, headers: headers);
    }
    expect(headers['Authorization'], 'Bearer test');
    requests.add(path);
    final page = Completer<Json>();
    pages.add(page);
    return page.future;
  }
}

void main() {
  testWidgets(
    'both entries open the list, retry keeps rows, refresh resets the cursor',
    (tester) async {
      final api = DiscoveryApi(),
          auth = Session(),
          store = ChallengeStore(Disk());
      await store.change('owner', (data) {
        data.draft = ChallengeDraft('old-draft')..title = 'My saved draft';
      });
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            authControllerProvider.overrideWith(() => TestAuth()),
            dailyRewardRepositoryProvider.overrideWithValue(RewardApi()),
            authRepositoryProvider.overrideWithValue(auth),
            walletRepositoryProvider.overrideWithValue(Wallet()),
            challengeStoreProvider.overrideWithValue(store),
            challengeRepositoryProvider.overrideWithValue(
              ChallengeRepository(api, auth, store),
            ),
          ],
          child: const MaterialApp(home: AppShellScreen()),
        ),
      );
      await tester.pumpAndSettle();

      await tester.tap(find.text('Find a challenge'));
      await tester.pump();
      expect(
        tester.widget<NavigationBar>(find.byType(NavigationBar)).selectedIndex,
        1,
      );
      expect(api.requests, [listPath]);
      expect(find.byType(LinearProgressIndicator), findsWidgets);
      api.pages.last.completeError(Exception('offline'));
      await tester.pumpAndSettle();
      expect(find.text('My saved draft'), findsOneWidget);
      await tester.tap(find.text('Continue'));
      await tester.pumpAndSettle();
      expect(find.byType(ChallengeEditor), findsOneWidget);
      await tester.pageBack();
      await tester.pumpAndSettle();
      await tester.tap(find.text('Retry'));
      await tester.pump();
      final duel = row(firstId, 'Morning duel', maximum: 2);
      api.pages.last.complete({
        'items': [duel],
        'nextCursor': firstId,
      });
      await tester.pumpAndSettle();
      expect(find.text('Duel · 1 of 2 participants'), findsOneWidget);
      expect(find.text('10 coins'), findsOneWidget);
      await tester.tap(find.text('Load more'));
      await tester.pump();
      api.pages.last.completeError(Exception('offline'));
      await tester.pumpAndSettle();
      expect(find.text('Morning duel'), findsOneWidget);
      await tester.tap(find.text('Retry'));
      await tester.pump();
      api.pages.last.complete({
        'items': [duel, row(secondId, 'Open group')],
        'nextCursor': null,
      });
      await tester.pumpAndSettle();
      expect(find.text('Morning duel'), findsOneWidget);
      expect(find.text('Open group'), findsOneWidget);
      expect(find.text('Group · 1 participant'), findsOneWidget);
      expect(find.text('Load more'), findsNothing);
      expect(api.requests, [
        listPath,
        listPath,
        '$listPath?cursor=$firstId',
        '$listPath?cursor=$firstId',
      ]);

      await tester.tap(find.byTooltip('Refresh challenges'));
      await tester.pump();
      expect(api.requests.last, listPath);
      api.pages.last.complete({'items': [], 'nextCursor': null});
      await tester.pumpAndSettle();
      expect(find.text('No challenges available.'), findsOneWidget);
      expect(find.text('Morning duel'), findsNothing);
      await tester.tap(find.text('Home').last);
      await tester.pumpAndSettle();
      await tester.tap(find.text('Challenges').last);
      await tester.pump();
      expect(api.requests.length, 6);
      api.pages.last.complete({'items': [], 'nextCursor': null});
      await tester.pumpAndSettle();
      expect(find.text('No challenges available.'), findsOneWidget);
      expect(find.text('Continue'), findsOneWidget);
    },
  );
}
