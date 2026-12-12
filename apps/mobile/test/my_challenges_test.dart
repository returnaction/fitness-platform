import 'package:fitness_app/app/fitness_app.dart';
import 'package:fitness_app/core/network/identity_api_error.dart';
import 'package:fitness_app/features/auth/auth_controller.dart';
import 'package:fitness_app/features/challenges/catalog.dart';
import 'package:fitness_app/features/challenges/challenge_store.dart';
import 'package:fitness_app/features/challenges/challenges_screen.dart';
import 'package:fitness_app/features/coins/daily_reward_controller.dart';
import 'package:fitness_app/features/home/wallet_repository.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import 'challenge_creation_test.dart' show Disk, Session, Wallet;
import 'challenge_detail_test.dart' show detailJson;
import 'challenge_discovery_test.dart'
    show DiscoveryApi, row, firstId, secondId, listPath;
import 'home_screen_test.dart' show RewardApi, TestAuth;

const myPath = '$listPath/me';

Json mine(
  String id,
  String title, {
  bool eliminated = false,
  bool organizer = false,
}) => {
  ...row(id, title),
  'isCreator': organizer,
  'status': eliminated ? 'ACTIVE' : 'OPEN',
  'participationStatus': eliminated ? 'ELIMINATED' : 'JOINED',
};

class SwitchingAuth extends TestAuth {
  void show(AuthStatus value) => state = AsyncData(value);
}

void main() {
  late DiscoveryApi api;
  late Session session;
  late SwitchingAuth auth;
  setUp(() {
    api = DiscoveryApi();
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
    api.pages.last.complete({
      'items': [row(firstId, 'Discovery only')],
      'nextCursor': null,
    });
    await tester.pumpAndSettle();
    await tester.tap(find.text('My challenges'));
    await tester.pump();
    expect(api.requests.last, myPath);
  }

  Future<void> page(
    WidgetTester tester,
    List<Json> items, {
    String? cursor,
  }) async {
    api.pages.last.complete({'items': items, 'nextCursor': cursor});
    await tester.pumpAndSettle();
  }

  testWidgets(
    'personal pages keep their own cursor and retry; refresh ignores a stale page',
    (tester) async {
      await start(tester);
      final first = mine(firstId, 'My duel', organizer: true);
      await page(tester, [first], cursor: firstId);
      expect(find.text('Organizer'), findsOneWidget);
      expect(find.text('Awaiting start'), findsOneWidget);
      await tester.tap(find.text('Find'));
      await tester.pumpAndSettle();
      expect(find.text('Discovery only'), findsOneWidget);
      await tester.tap(find.text('My challenges'));
      await tester.pumpAndSettle();
      expect(api.requests, [listPath, myPath]);
      await tester.tap(find.text('Load more'));
      await tester.pump();
      api.pages.last.completeError(Exception('offline'));
      await tester.pumpAndSettle();
      expect(find.text('My duel'), findsOneWidget);
      await tester.tap(find.text('Retry'));
      await tester.pump();
      expect(api.requests.sublist(2), [
        '$myPath?cursor=$firstId',
        '$myPath?cursor=$firstId',
      ]);
      await page(tester, [
        first,
        mine(secondId, 'Next group'),
      ], cursor: secondId);
      expect(find.text('My duel'), findsOneWidget);
      await tester.ensureVisible(find.text('Load more'));
      await tester.tap(find.text('Load more'));
      await tester.pump();
      final stale = api.pages.last;
      await tester.tap(find.byTooltip('Refresh challenges'));
      await tester.pump();
      expect(api.requests.last, myPath);
      api.pages.last.complete({'items': [], 'nextCursor': null});
      stale.complete({
        'items': [first],
        'nextCursor': firstId,
      });
      await tester.pumpAndSettle();
      expect(find.text('No current challenges.'), findsOneWidget);
      expect(find.text('My duel'), findsNothing);
      await tester.tap(find.text('Find a challenge'));
      await tester.pumpAndSettle();
      expect(find.text('Discovery only'), findsOneWidget);
    },
  );

  for (final eliminated in [false, true]) {
    testWidgets(
      'personal detail, eliminated=$eliminated, keeps position and cannot join',
      (tester) async {
        await start(tester);
        final items = [
          for (var i = 0; i < 14; i++)
            {
              ...mine(
                i == 13
                    ? firstId
                    : '00000000-0000-4000-8000-${(i + 10).toString().padLeft(12, "0")}',
                'Tournament $i',
                eliminated: eliminated,
              ),
              'status': 'ACTIVE',
              'participationStatus': eliminated ? 'ELIMINATED' : 'ACTIVE',
            },
        ];
        await page(tester, items);
        await tester.scrollUntilVisible(find.text('Tournament 13'), 200);
        await tester.pumpAndSettle();
        expect(find.text('In progress'), findsWidgets);
        expect(
          find.text('You were eliminated'),
          eliminated ? findsWidgets : findsNothing,
        );
        final position = tester.getTopLeft(find.text('Tournament 13'));
        await tester.tap(find.text('Tournament 13'));
        await tester.pump();
        expect(api.requests.last, '$listPath/$firstId');
        api.pages.last.completeError(
          const IdentityApiException(
            statusCode: 503,
            code: 'profile_unavailable',
            message: '',
          ),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('Retry'));
        await tester.pump();
        final detail = detailJson();
        api.pages.last.complete({
          ...detail,
          'maxParticipants': eliminated ? 200 : null,
          'status': 'ACTIVE',
        });
        await tester.pumpAndSettle();
        expect(
          find.text(eliminated ? 'You were eliminated' : 'You participate'),
          findsOneWidget,
        );
        expect(find.textContaining('Join for'), findsNothing);
        expect(find.text('Day 1'), findsOneWidget);
        expect(find.textContaining('In progress'), findsOneWidget);
        expect(find.textContaining('Started:'), findsNothing);
        expect(find.textContaining('Deadline:'), findsNothing);
        await tester.pageBack();
        await tester.pumpAndSettle();
        expect(tester.getTopLeft(find.text('Tournament 13')), position);
        expect(api.requests, [
          listPath,
          myPath,
          '$listPath/$firstId',
          '$listPath/$firstId',
        ]);
        expect(api.posts, isEmpty);
        await tester.tap(find.byTooltip('Refresh challenges'));
        await tester.pump();
        await page(tester, []);
        expect(find.text('Tournament 13'), findsNothing);
        expect(find.text('No current challenges.'), findsOneWidget);
      },
    );
  }

  testWidgets(
    'open challenges show the start condition until the server starts them',
    (tester) async {
      await start(tester);
      await page(tester, [
        {
          ...mine(firstId, 'Evening group'),
          'scheduledAt': '2020-05-01T10:00:00Z',
        },
        {
          ...mine(secondId, 'Duel'),
          'mode': 'HEAD_TO_HEAD',
          'maxParticipants': 2,
          'startMode': 'WHEN_FULL',
          'scheduledAt': null,
        },
      ]);
      expect(find.text('Awaiting start'), findsNWidgets(2));
      expect(find.textContaining('Scheduled start:'), findsOneWidget);
      expect(find.text('Starts when full'), findsOneWidget);
    },
  );

  for (final firstRefund in ['PENDING', 'REFUNDED']) {
    testWidgets(
      'cancelled group stays accessible from first read with $firstRefund and after sign-in',
      (tester) async {
        await start(tester, fullApp: true);
        final group = {
          ...row(firstId, 'Evening group'),
          'status': 'CANCELLED',
          'insufficientParticipantsAtStart': true,
          'joined': 2,
          'maxParticipants': 10,
          'stakeAmount': 100,
        };
        Json personal(String refund, {required bool creator}) => {
          ...group,
          'isCreator': creator,
          'participationStatus': 'JOINED',
          'myRefundStatus': refund,
        };
        final card = {
          ...detailJson(),
          ...group,
          'minParticipants': 3,
          'participants': [
            {'nickname': 'Anna', 'isCreator': true},
            {'nickname': 'Boris', 'isCreator': false},
          ],
        };
        await page(tester, [personal(firstRefund, creator: true)]);
        expect(find.text('Cancelled. Not enough participants'), findsOneWidget);
        expect(
          find.text(
            firstRefund == 'PENDING'
                ? 'Returning your stake: 100 coins'
                : 'Your stake was returned: 100 coins',
          ),
          findsOneWidget,
        );

        Future<void> checkCard(String refund, String label) async {
          await tester.tap(find.text('Evening group'));
          await tester.pump();
          expect(api.requests.last, '$listPath/$firstId');
          api.pages.last.complete({...card, 'myRefundStatus': refund});
          await tester.pumpAndSettle();
          expect(
            find.textContaining('Cancelled. Not enough participants'),
            findsOneWidget,
          );
          expect(find.text('2 joined. 3 needed to start.'), findsOneWidget);
          expect(find.text(label), findsOneWidget);
          expect(find.text('You participate'), findsNothing);
          expect(find.textContaining('Join for'), findsNothing);
          await tester.pageBack();
          await tester.pumpAndSettle();
          expect(find.text('Evening group'), findsOneWidget);
        }

        if (firstRefund == 'PENDING') {
          await checkCard('PENDING', 'Returning your stake: 100 coins');
        }
        await checkCard('REFUNDED', 'Your stake was returned: 100 coins');

        session.sessionGeneration++;
        auth.show(AuthStatus.guest);
        await tester.pumpAndSettle();
        final switchAccount = firstRefund == 'REFUNDED';
        if (switchAccount) session.owner = 'boris';
        auth.show(AuthStatus.authenticated);
        await tester.pumpAndSettle();
        await tester.tap(find.text('Find a challenge'));
        await tester.pump();
        await page(tester, []);
        await tester.tap(find.text('My challenges'));
        await tester.pump();
        final nextRefund = switchAccount ? 'PENDING' : 'REFUNDED';
        final nextLabel = switchAccount
            ? 'Returning your stake: 100 coins'
            : 'Your stake was returned: 100 coins';
        await page(tester, [personal(nextRefund, creator: !switchAccount)]);
        expect(find.text(nextLabel), findsOneWidget);
        await checkCard(nextRefund, nextLabel);
      },
    );
  }

  for (final failure in [
    (404, 'challenge_not_found'),
    (409, 'recruitment_closed'),
  ]) {
    testWidgets(
      'return after ${failure.$1} rereads My challenges from page one',
      (tester) async {
        await start(tester);
        await page(tester, [mine(firstId, 'Old tournament')], cursor: firstId);
        await tester.tap(find.text('Old tournament'));
        await tester.pump();
        api.pages.last.completeError(
          IdentityApiException(
            statusCode: failure.$1,
            code: failure.$2,
            message: '',
          ),
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('Back to list'));
        await tester.pump();
        expect(api.requests.last, myPath);
        await page(tester, []);
        expect(find.text('Old tournament'), findsNothing);
        expect(find.text('No current challenges.'), findsOneWidget);
      },
    );
  }

  testWidgets('new account cannot see old rows, detail or a late page', (
    tester,
  ) async {
    await start(tester, fullApp: true);
    await page(tester, [mine(firstId, 'Previous player')], cursor: firstId);
    await tester.tap(find.text('Load more'));
    await tester.pump();
    final oldPage = api.pages.last;
    await tester.tap(find.text('Previous player'));
    await tester.pump();
    final oldDetail = api.pages.last;
    session.sessionGeneration++;
    auth.show(AuthStatus.guest);
    await tester.pumpAndSettle();
    session.owner = 'new-player';
    auth.show(AuthStatus.authenticated);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Find a challenge'));
    await tester.pump();
    await page(tester, []);
    await tester.tap(find.text('My challenges'));
    await tester.pump();
    oldPage.complete({
      'items': [mine(secondId, 'Old late page')],
      'nextCursor': null,
    });
    oldDetail.complete(detailJson());
    await page(tester, [mine(secondId, 'New player')]);
    expect(find.text('New player'), findsOneWidget);
    expect(find.text('Previous player'), findsNothing);
    expect(find.text('Old late page'), findsNothing);
    expect(find.text('Program'), findsNothing);
  });
}
