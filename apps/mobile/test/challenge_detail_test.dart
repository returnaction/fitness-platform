import 'package:fitness_app/core/network/identity_api_error.dart';
import 'package:fitness_app/features/challenges/catalog.dart';
import 'package:fitness_app/features/challenges/challenge_detail.dart';
import 'package:fitness_app/features/challenges/challenge_detail_screen.dart';
import 'package:fitness_app/features/challenges/challenge_repository.dart';
import 'package:fitness_app/features/challenges/challenge_store.dart';
import 'package:fitness_app/features/home/wallet_repository.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

import 'challenge_creation_test.dart' show Disk, Session, Wallet;
import 'challenge_discovery_test.dart' show DiscoveryApi, row, firstId;

Json detailJson() => {
  ...row(firstId, 'Morning duel', maximum: 200),
  'status': 'OPEN',
  'joined': 200,
  'description': 'Strength routine',
  'days': [
    for (int n = 1; n <= 2; n++)
      {
        'dayNumber': n,
        'tasks': [
          {
            'exerciseName': 'Plank',
            'variationName': 'Standard',
            'target': {'metric': 'DURATION', 'value': n * 30, 'unit': 'SECOND'},
          },
        ],
      },
  ],
  'participants': [
    for (int i = 1; i <= 200; i++)
      {'nickname': 'Player $i', 'isCreator': i == 2},
  ],
};

void main() {
  test('active takes priority over capacity', () {
    expect(
      ChallengeDetail.fromJson({...detailJson(), 'status': 'ACTIVE'})
          .closedReason,
      'Challenge already started',
    );
  });
  for (final code in ['challenge_not_found', 'profile_unavailable']) {
    testWidgets('detail handles $code', (tester) async {
      final api = DiscoveryApi();
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            challengeRepositoryProvider.overrideWithValue(
              ChallengeRepository(api, Session(), ChallengeStore(Disk())),
            ),
            walletRepositoryProvider.overrideWithValue(Wallet()),
          ],
          child: const MaterialApp(home: ChallengeDetailScreen(id: firstId)),
        ),
      );
      expect(api.requests, ['/api/v1/challenges/$firstId']);
      api.pages.single.completeError(
        IdentityApiException(
          statusCode: code == 'challenge_not_found' ? 404 : 503,
          code: code,
          message: '',
        ),
      );
      await tester.pumpAndSettle();
      if (code == 'challenge_not_found') {
        expect(find.text('Back to list'), findsOneWidget);
        return;
      }
      await tester.tap(find.text('Retry'));
      await tester.pump();
      api.pages.last.complete(detailJson());
      await tester.pumpAndSettle();
      expect(find.text('No places available'), findsOneWidget);
      await tester.tap(find.text('Day 2'));
      await tester.pumpAndSettle();
      expect(find.text('Standard · 60 seconds'), findsOneWidget);
      expect(find.widgetWithText(ListTile, 'Organizer'), findsOneWidget);
      expect(
        find.descendant(
          of: find.widgetWithText(ListTile, 'Organizer'),
          matching: find.text('Player 2'),
        ),
        findsOneWidget,
      );
      await tester.scrollUntilVisible(find.text('Player 200'), 1000);
      expect(api.requests.length, 2);
    });
  }
}
