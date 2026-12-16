import 'dart:async';

import 'package:flutter/material.dart';
import 'package:video_player/video_player.dart';

import '../../core/network/identity_api_error.dart';
import 'review_models.dart';

class ReviewPlayer extends StatefulWidget {
  const ReviewPlayer({
    super.key,
    required this.load,
    required this.onUnavailable,
    required this.onReady,
  });

  final Future<Playback> Function() load;
  final VoidCallback onUnavailable;
  final ValueChanged<bool> onReady;

  @override
  State<ReviewPlayer> createState() => _ReviewPlayerState();
}

class _ReviewPlayerState extends State<ReviewPlayer>
    with WidgetsBindingObserver {
  final _fullscreen = OverlayPortalController();
  VideoPlayerController? _player;
  Timer? _expiry;
  Duration _position = Duration.zero;
  double _speed = 1;
  bool _resume = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _open();
  }

  Future<void> _open() async {
    final Playback playback;
    try {
      playback = await widget.load();
    } catch (error) {
      if (!mounted) return;
      if (error is IdentityApiException &&
          const {401, 403, 404, 409}.contains(error.statusCode)) {
        widget.onUnavailable();
      } else {
        _fail();
      }
      return;
    }
    // A popped route remains mounted throughout its reverse animation.
    if (!mounted) return;
    final route = ModalRoute.of(context);
    if (route?.isActive == false) return;
    final remaining = playback.expiresAt.difference(DateTime.now());
    if (remaining <= Duration.zero) {
      _expire();
      return;
    }
    _expiry = Timer(remaining, _expire);
    // The signed URL is the only credential sent to storage.
    final player = VideoPlayerController.networkUrl(playback.url);
    _player = player;
    try {
      await player.initialize();
      if (player == _player && _position > Duration.zero) {
        await player.seekTo(_position);
      }
      if (player == _player && _speed != 1) {
        await player.setPlaybackSpeed(_speed);
      }
      if (player == _player && _resume && route?.isCurrent == true) {
        await player.play();
      }
      _resume = false;
    } catch (_) {
      if (player == _player) _fail();
      return;
    }
    if (player != _player) return;
    if (player.value.hasError || !player.value.isInitialized) {
      _fail();
      return;
    }
    player.addListener(_checkPlayback);
    setState(() {});
    widget.onReady(true);
  }

  void _checkPlayback() {
    if (_player?.value.hasError == true) _fail();
  }

  void _expire() {
    final value = _player?.value;
    if (value != null && value.isInitialized) {
      _position = value.position;
      _speed = value.playbackSpeed;
      if (value.isPlaying && ModalRoute.of(context)?.isCurrent == true) {
        _resume = true;
        _release();
        setState(() {});
        widget.onReady(false);
        _open();
        return;
      }
    }
    _fail('Срок ссылки истёк. Откройте видео снова.');
  }

  void _fail([String message = 'Не удалось открыть видео.']) {
    _resume = false;
    _release();
    _fullscreen.hide();
    setState(() => _error = message);
    widget.onReady(false);
  }

  void _retry() {
    if (_error == null) return;
    setState(() => _error = null);
    _open();
  }

  void _release() {
    _expiry?.cancel();
    final player = _player;
    _player = null;
    if (player != null) {
      player.removeListener(_checkPlayback);
      player.dispose().ignore();
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _release();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    final player = _player;
    if (state == AppLifecycleState.resumed) return;
    _resume = false;
    if (player?.value.isPlaying == true) {
      _control(player!, player.pause);
    }
  }

  Future<void> _control(
    VideoPlayerController player,
    Future<void> Function() command,
  ) async {
    if (player != _player) return;
    try {
      await command();
    } catch (_) {
      if (player == _player) _fail();
    }
  }

  void _toggleFullscreen() {
    FocusScope.of(context).unfocus();
    setState(_fullscreen.toggle);
  }

  @override
  Widget build(BuildContext context) {
    final player = _player;
    final expanded = _fullscreen.isShowing;
    final Widget content;
    if (_error != null) {
      content = SingleChildScrollView(
        padding: const EdgeInsets.all(12),
        child: Column(
          children: [
            Text(
              _error!,
              textAlign: TextAlign.center,
              style: const TextStyle(color: Colors.white),
            ),
            FilledButton.tonal(
              onPressed: _retry,
              child: const Text('Повторить просмотр'),
            ),
          ],
        ),
      );
    } else if (player == null || !player.value.isInitialized) {
      content = const CircularProgressIndicator(color: Colors.white);
    } else {
      content = _video(player);
    }

    // Keep the enlarged video in the same card's lifetime, even on sign-out.
    return PopScope(
      canPop: !expanded,
      onPopInvokedWithResult: (popped, _) {
        if (!popped && _fullscreen.isShowing) _toggleFullscreen();
      },
      child: OverlayPortal(
        controller: _fullscreen,
        overlayChildBuilder: (_) => Positioned.fill(
          child: Material(
            color: Colors.black,
            child: SafeArea(child: content),
          ),
        ),
        child: AspectRatio(
          aspectRatio: 1.65,
          child: Material(
            color: const Color(0xff171c32),
            borderRadius: BorderRadius.circular(20),
            clipBehavior: Clip.antiAlias,
            child: Center(child: expanded ? null : content),
          ),
        ),
      ),
    );
  }

  Widget _video(VideoPlayerController player) {
    void toggle() =>
        _control(player, player.value.isPlaying ? player.pause : player.play);
    return Stack(
      fit: StackFit.expand,
      children: [
        GestureDetector(
          behavior: HitTestBehavior.opaque,
          excludeFromSemantics: true,
          onTap: toggle,
          child: Center(
            child: AspectRatio(
              aspectRatio: player.value.aspectRatio,
              child: VideoPlayer(player),
            ),
          ),
        ),
        Align(
          alignment: Alignment.bottomCenter,
          child: ValueListenableBuilder(
            valueListenable: player,
            builder: (_, value, _) => _Controls(
              value: value,
              toggle: toggle,
              seek: (time) => _control(player, () => player.seekTo(time)),
              speed: () => _control(
                player,
                () =>
                    player.setPlaybackSpeed(value.playbackSpeed == 1 ? 0.5 : 1),
              ),
              fullscreen: _toggleFullscreen,
              expanded: _fullscreen.isShowing,
            ),
          ),
        ),
      ],
    );
  }
}

class _Controls extends StatefulWidget {
  const _Controls({
    required this.value,
    required this.toggle,
    required this.seek,
    required this.speed,
    required this.fullscreen,
    required this.expanded,
  });

  final VideoPlayerValue value;
  final VoidCallback toggle, speed, fullscreen;
  final ValueChanged<Duration> seek;
  final bool expanded;

  @override
  State<_Controls> createState() => _ControlsState();
}

class _ControlsState extends State<_Controls> {
  double? _drag;

  String _time(Duration time) =>
      '${time.inMinutes}:${time.inSeconds.remainder(60).toString().padLeft(2, '0')}';

  @override
  Widget build(BuildContext context) {
    final value = widget.value;
    final end = value.duration.inMilliseconds.toDouble();
    final position = _drag ?? value.position.inMilliseconds.clamp(0, end);
    return DecoratedBox(
      decoration: const BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [Colors.transparent, Color(0xdd0e142d)],
        ),
      ),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Semantics(
            label: 'Перемотка',
            child: Slider(
              activeColor: Colors.white,
              inactiveColor: Colors.white38,
              max: end,
              value: position.toDouble(),
              onChanged: (time) => setState(() => _drag = time),
              onChangeEnd: (time) {
                setState(() => _drag = null);
                widget.seek(Duration(milliseconds: time.round()));
              },
            ),
          ),
          Row(
            children: [
              IconButton(
                color: Colors.white,
                tooltip: value.isPlaying ? 'Пауза' : 'Воспроизвести',
                onPressed: widget.toggle,
                icon: Icon(value.isPlaying ? Icons.pause : Icons.play_arrow),
              ),
              Expanded(
                child: FittedBox(
                  fit: BoxFit.scaleDown,
                  alignment: Alignment.centerLeft,
                  child: Text(
                    '${_time(Duration(milliseconds: position.round()))} / ${_time(value.duration)}',
                    style: const TextStyle(color: Colors.white, fontSize: 13),
                  ),
                ),
              ),
              Tooltip(
                message: 'Скорость воспроизведения',
                child: TextButton(
                  style: TextButton.styleFrom(foregroundColor: Colors.white),
                  onPressed: widget.speed,
                  child: Text(value.playbackSpeed == 1 ? '1×' : '0,5×'),
                ),
              ),
              IconButton(
                color: Colors.white,
                tooltip: widget.expanded
                    ? 'Свернуть видео'
                    : 'Развернуть видео',
                onPressed: widget.fullscreen,
                icon: Icon(
                  widget.expanded ? Icons.fullscreen_exit : Icons.fullscreen,
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }
}
