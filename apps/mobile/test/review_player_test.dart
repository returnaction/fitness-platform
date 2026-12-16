import 'dart:async';

import 'package:fitness_app/core/network/identity_api_error.dart';
import 'package:fitness_app/features/moderation/review_models.dart';
import 'package:fitness_app/features/moderation/review_player.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:video_player_platform_interface/video_player_platform_interface.dart';

ReviewVideoPlatform installReviewVideoPlatform() {
  final original = VideoPlayerPlatform.instance;
  final platform = ReviewVideoPlatform();
  VideoPlayerPlatform.instance = platform;
  addTearDown(() => VideoPlayerPlatform.instance = original);
  return platform;
}

class ReviewVideoPlatform extends VideoPlayerPlatform {
  final sources = <DataSource>[];
  final disposed = <int>[];
  final events = <StreamController<VideoEvent>>[];
  bool playing = false;
  double speed = 1;
  Duration position = Duration.zero;

  @override
  Future<void> init() async {}

  @override
  Future<int> createWithOptions(VideoCreationOptions options) async {
    sources.add(options.dataSource);
    position = Duration.zero;
    speed = 1;
    playing = false;
    // Keep cancellation in the widget test's FakeAsync zone. Without an
    // onCancel future Dart can use a shared future from the root zone.
    final stream = StreamController<VideoEvent>(onCancel: () async {});
    events.add(stream);
    stream.add(
      VideoEvent(
        eventType: VideoEventType.initialized,
        size: const Size(540, 960),
        duration: const Duration(seconds: 40),
      ),
    );
    return events.length - 1;
  }

  @override
  Stream<VideoEvent> videoEventsFor(int playerId) => events[playerId].stream;

  @override
  Widget buildViewWithOptions(VideoViewOptions options) =>
      const SizedBox.expand();

  @override
  Future<void> setVolume(int playerId, double volume) async {}
  @override
  Future<void> setLooping(int playerId, bool looping) async {}
  @override
  Future<void> play(int playerId) async => playing = true;
  @override
  Future<void> pause(int playerId) async => playing = false;
  @override
  Future<void> setPlaybackSpeed(int playerId, double speed) async =>
      this.speed = speed;
  @override
  Future<void> seekTo(int playerId, Duration position) async =>
      this.position = position;
  @override
  Future<Duration> getPosition(int playerId) async => position;
  @override
  Future<void> dispose(int playerId) async {
    disposed.add(playerId);
    events[playerId].close().ignore();
  }
}

void main() {
  late ReviewVideoPlatform platform;
  late List<bool> ready;
  late bool unavailable;
  setUp(() {
    platform = installReviewVideoPlatform();
    ready = [];
    unavailable = false;
  });

  Playback link({int seconds = 300, int version = 1}) => Playback(
    Uri.https('media.example.invalid', '/video-$version'),
    DateTime.now().add(Duration(seconds: seconds)),
  );

  Future<void> open(
    WidgetTester tester,
    Future<Playback> Function() load,
  ) async {
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: SizedBox(
            width: 290,
            child: ReviewPlayer(
              load: load,
              onReady: ready.add,
              onUnavailable: () => unavailable = true,
            ),
          ),
        ),
      ),
    );
    await tester.pump();
  }

  testWidgets(
    'network MP4 without Gateway headers, controls and background pause',
    (tester) async {
      await open(tester, () async => link());
      expect(platform.sources.single.sourceType, DataSourceType.network);
      expect(platform.sources.single.httpHeaders, isEmpty);
      expect(ready, [true]);
      expect(find.text('0:00 / 0:40'), findsOneWidget);
      await tester.tap(find.byTooltip('Воспроизвести'));
      await tester.pump();
      expect(platform.playing, isTrue);
      await tester.tap(find.text('1×'));
      await tester.pump();
      expect(platform.speed, 0.5);
      expect(find.text('0,5×'), findsOneWidget);
      await tester.tap(find.byTooltip('Пауза'));
      await tester.pump();
      expect(platform.playing, isFalse);
      await tester.tap(find.byType(Slider));
      await tester.pump();
      expect(platform.position.inSeconds, closeTo(20, 1));
      await tester.tap(find.byTooltip('Воспроизвести'));
      await tester.pump();
      expect(platform.playing, isTrue);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
      expect(platform.playing, isFalse);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      await tester.pump();
      expect(platform.playing, isFalse);
      await tester.pumpWidget(const SizedBox.shrink());
      expect(platform.disposed, [0]);
    },
  );

  testWidgets('full screen uses one player and cannot outlive its card', (
    tester,
  ) async {
    await open(tester, () async => link());
    await tester.tap(find.byTooltip('Развернуть видео'));
    await tester.pumpAndSettle();
    expect(find.byTooltip('Свернуть видео'), findsOneWidget);
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(find.byTooltip('Развернуть видео'), findsOneWidget);
    await tester.tap(find.byTooltip('Развернуть видео'));
    await tester.pumpAndSettle();
    expect(platform.sources, hasLength(1));
    await tester.pumpWidget(const SizedBox.shrink());
    expect(platform.disposed, [0]);
  });

  testWidgets(
    'temporary failure, platform error and expiry each require a new grant',
    (tester) async {
      var attempts = 0;
      await open(tester, () async {
        if (++attempts == 1) {
          throw const IdentityApiException(
            statusCode: 503,
            code: 'dependency_unavailable',
            message: 'private',
          );
        }
        return link(seconds: 5, version: attempts);
      });
      expect(ready, [false]);
      expect(platform.sources, isEmpty);
      final retry = find.text('Повторить просмотр');
      await tester.tap(retry);
      await tester.tap(retry);
      await tester.pumpAndSettle();
      expect(attempts, 2);
      expect(ready, [false, true]);
      platform.events.single.addError(
        PlatformException(code: 'VideoError', message: 'private'),
      );
      await tester.pumpAndSettle();
      expect(find.textContaining('private'), findsNothing);
      expect(platform.disposed, [0]);
      await tester.tap(retry);
      await tester.pumpAndSettle();
      expect(platform.sources.last.uri, link(version: 3).url.toString());
      await tester.pump(const Duration(seconds: 6));
      expect(find.textContaining('Срок ссылки истёк'), findsOneWidget);
      expect(platform.disposed, [0, 1]);
      expect(ready, [false, true, false, true, false]);
      expect(unavailable, isFalse);
    },
  );

  testWidgets('a fresh grant resumes slow playback at the same position', (
    tester,
  ) async {
    var grants = 0;
    await open(tester, () async => link(seconds: 900, version: ++grants));
    await tester.tap(find.byType(Slider));
    await tester.pump();
    await tester.tap(find.text('1×'));
    await tester.tap(find.byTooltip('Воспроизвести'));
    await tester.pump();
    final offset = platform.position;
    expect(offset.inSeconds, closeTo(20, 1));
    await tester.pump(const Duration(minutes: 15));
    await tester.pump();
    expect(grants, 2);
    expect(platform.disposed, [0]);
    expect(platform.position, offset);
    expect(platform.speed, 0.5);
    expect(platform.playing, isTrue);
    await tester.pumpWidget(const SizedBox.shrink());
  });

  testWidgets('a paused video stays paused after manual renewal', (
    tester,
  ) async {
    var grants = 0;
    await open(tester, () async => link(seconds: 5, version: ++grants));
    await tester.tap(find.byType(Slider));
    await tester.pump();
    final offset = platform.position;
    await tester.pump(const Duration(seconds: 6));
    expect(grants, 1);
    await tester.tap(find.text('Повторить просмотр'));
    await tester.pumpAndSettle();
    expect(grants, 2);
    expect(platform.position, offset);
    expect(platform.playing, isFalse);
  });

  testWidgets('renewal after revocation never reopens the old video', (
    tester,
  ) async {
    var grants = 0;
    await open(tester, () async {
      if (++grants == 1) return link(seconds: 5);
      throw const IdentityApiException(
        statusCode: 404,
        code: 'not_found',
        message: 'private',
      );
    });
    await tester.tap(find.byTooltip('Воспроизвести'));
    await tester.pump(const Duration(seconds: 6));
    expect(grants, 2);
    expect(unavailable, isTrue);
    expect(ready, [true, false]);
    expect(platform.disposed, [0]);
    expect(platform.sources, hasLength(1));
  });

  testWidgets('going into background during renewal prevents autoplay', (
    tester,
  ) async {
    final renewal = Completer<Playback>();
    var grants = 0;
    await open(tester, () async {
      if (++grants == 1) return link(seconds: 5);
      return renewal.future;
    });
    await tester.tap(find.byTooltip('Воспроизвести'));
    await tester.pump(const Duration(seconds: 6));
    expect(grants, 2);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
    renewal.complete(link(version: 2));
    await tester.pump();
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pump();
    expect(platform.sources, hasLength(2));
    expect(platform.playing, isFalse);
  });

  for (final status in [401, 403, 404, 409]) {
    testWidgets('playback denied ($status) returns to queue without retry', (
      tester,
    ) async {
      await open(
        tester,
        () async => throw IdentityApiException(
          statusCode: status,
          code: null,
          message: 'private',
        ),
      );
      expect(unavailable, isTrue);
      expect(platform.sources, isEmpty);
      expect(find.text('Повторить просмотр'), findsNothing);
    });
  }

  testWidgets('expired URL never reaches native playback', (tester) async {
    await open(tester, () async => link(seconds: -1));
    expect(platform.sources, isEmpty);
    expect(ready, [false]);
  });

  testWidgets('grant arriving during reverse animation cannot start a player', (
    tester,
  ) async {
    final lateLink = Completer<Playback>();
    await tester.pumpWidget(const MaterialApp(home: Scaffold()));
    final navigator = tester.state<NavigatorState>(find.byType(Navigator));
    navigator.push<void>(
      MaterialPageRoute(
        builder: (_) => Scaffold(
          body: ReviewPlayer(
            load: () => lateLink.future,
            onReady: ready.add,
            onUnavailable: () => unavailable = true,
          ),
        ),
      ),
    );
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));
    navigator.pop();
    lateLink.complete(link());
    await tester.pump();
    expect(find.byType(ReviewPlayer, skipOffstage: false), findsOneWidget);
    expect(platform.sources, isEmpty);
    await tester.pumpAndSettle();
  });

  testWidgets('late link after leaving card cannot start playback', (
    tester,
  ) async {
    final lateLink = Completer<Playback>();
    await open(tester, () => lateLink.future);
    await tester.pumpWidget(const SizedBox.shrink());
    lateLink.complete(link());
    await tester.pump();
    expect(platform.sources, isEmpty);
    expect(ready, isEmpty);
  });
}
