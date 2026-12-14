import 'dart:async';
import 'dart:math' show min;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'capture_controller.dart';
import 'task_preparation.dart';

class TaskPreviewScreen extends StatefulWidget {
  const TaskPreviewScreen({
    super.key,
    required this.title,
    required this.goal,
    required this.capture,
    this.finalPromptEnabled = false,
  });

  final String title;
  final String goal;
  final CaptureController capture;
  final bool finalPromptEnabled;

  @override
  State<TaskPreviewScreen> createState() => _TaskPreviewScreenState();
}

class _TaskPreviewScreenState extends State<TaskPreviewScreen>
    with WidgetsBindingObserver {
  static const _viewType = 'fitness/task_preview';
  MethodChannel? _channel;
  late final Timer _firstFrameTimeout;
  bool _ready = false;
  bool _confirmStop = false;
  CaptureController get capture => widget.capture;

  @override
  void initState() {
    super.initState();
    capture.addListener(_changed);
    WidgetsBinding.instance.addObserver(this);
    // Camera2 can configure a session without delivering a frame or an error.
    _firstFrameTimeout = Timer(
      const Duration(seconds: 10),
      () => _close(_failure('CAMERA_UNAVAILABLE')),
    );
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.hidden ||
        state == AppLifecycleState.paused) {
      _leave();
    }
  }

  @override
  void dispose() {
    capture.removeListener(_changed);
    capture.dispose();
    _firstFrameTimeout.cancel();
    WidgetsBinding.instance.removeObserver(this);
    _channel?.setMethodCallHandler(null);
    super.dispose();
  }

  void _changed() {
    if (capture.stopped) {
      _close(capture.notice);
    } else {
      setState(() {});
    }
  }

  void _leave() {
    if (capture.busy) {
      capture.interrupt('APP_BACKGROUNDED');
    } else {
      _close();
    }
  }

  void _close([TaskNotice? notice]) {
    if (mounted && ModalRoute.isCurrentOf(context) == true) {
      Navigator.pop(context, notice);
    }
  }

  Future<void> _startPreview(int id) async {
    if (!mounted || ModalRoute.isCurrentOf(context) != true) return;
    final channel = MethodChannel('$_viewType/$id');
    _channel = channel;
    channel.setMethodCallHandler((call) async {
      if (call.method == 'paused') _leave();
      if (call.method == 'partReady') capture.partReady();
      if (call.method == 'connectionLost') capture.connectionLost();
      if (call.method == 'connectionRestored') {
        await capture.connectionRestored();
      }
      if (call.method == 'interrupted') {
        capture.interrupt(call.arguments as String);
      }
      if (call.method == 'failed') {
        if (capture.busy) {
          capture.interrupt('CAMERA_INTERRUPTED');
        } else {
          _close(_failure(call.arguments));
        }
      }
    });
    try {
      await channel.invokeMethod<void>('start');
      _firstFrameTimeout.cancel();
      if (mounted && ModalRoute.isCurrentOf(context) == true) {
        _ready = true;
        capture.ready(channel);
      }
    } on PlatformException catch (error) {
      _close(error.code == 'PREVIEW_PAUSED' ? null : _failure(error.code));
    } on MissingPluginException {
      _close(_failure('CAMERA_UNAVAILABLE'));
    }
  }

  TaskNotice _failure(Object? code) => switch (code) {
    'INSUFFICIENT_STORAGE' => const TaskNotice(
      'Free up storage and try again.',
    ),
    'LOW_BATTERY' => const TaskNotice('Connect your charger and try again.'),
    'DEVICE_OVERHEATED' => const TaskNotice(
      'Let your phone cool down and try again.',
    ),
    'MICROPHONE_UNAVAILABLE' => const TaskNotice(
      'Check your microphone and try again.',
    ),
    'PERMISSION_DENIED' => taskPermissionsRequired,
    _ => const TaskNotice('The 720p front camera is unavailable. Try again.'),
  };

  @override
  Widget build(BuildContext context) => PopScope<TaskNotice>(
    canPop: !capture.busy,
    onPopInvokedWithResult: (didPop, _) {
      if (!didPop && capture.busy) setState(() => _confirmStop = !_confirmStop);
    },
    child: Scaffold(
      appBar: AppBar(
        title: Text(widget.title, overflow: TextOverflow.ellipsis),
      ),
      body: SafeArea(
        child: LayoutBuilder(
          builder: (context, bounds) {
            final wide = bounds.maxWidth > bounds.maxHeight;
            // Keep the same AndroidView when the window changes shape.
            return Flex(
              direction: wide ? Axis.horizontal : Axis.vertical,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Expanded(child: _camera()),
                SizedBox(
                  width: wide ? min(bounds.maxWidth / 3, 320.0) : null,
                  height: wide ? null : min(bounds.maxHeight / 3, 180.0),
                  child: _controls(context),
                ),
              ],
            );
          },
        ),
      ),
    ),
  );

  Widget _camera() => ColoredBox(
    color: Colors.black,
    child: Stack(
      fit: StackFit.expand,
      children: [
        AndroidView(
          viewType: _viewType,
          creationParamsCodec: const StandardMessageCodec(),
          creationParams: {
            'maxDurationSeconds': capture.preview.maxDurationSeconds,
          },
          onPlatformViewCreated: _startPreview,
        ),
        if (!_ready) const Center(child: CircularProgressIndicator()),
        if (capture.recording)
          Align(
            alignment: Alignment.topCenter,
            child: ColoredBox(
              color: Colors.black87,
              child: Padding(
                padding: const EdgeInsets.all(6),
                child: Text(
                  'Recording · ${_time(capture.remaining)}',
                  style: const TextStyle(color: Colors.white),
                ),
              ),
            ),
          ),
        if (capture.stage == CaptureStage.countdown)
          Center(
            child: Text(
              '${capture.countdown}',
              style: const TextStyle(
                fontSize: 64,
                color: Colors.white,
                backgroundColor: Colors.black87,
              ),
            ),
          ),
      ],
    ),
  );

  Widget _controls(BuildContext context) => Center(
    child: SingleChildScrollView(
      padding: const EdgeInsets.all(12),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Text(
            widget.goal,
            style: Theme.of(context).textTheme.titleMedium,
            textAlign: TextAlign.center,
          ),
          if (_ready) ..._actions(context),
        ],
      ),
    ),
  );

  List<Widget> _actions(BuildContext context) {
    if (_confirmStop) {
      return [
        const Text('Stop recording? This recording will be lost.'),
        TextButton(
          onPressed: () => setState(() => _confirmStop = false),
          child: const Text('Continue recording'),
        ),
        FilledButton(
          onPressed: () => capture.stop('USER_CANCELLED'),
          child: const Text('Stop recording'),
        ),
      ];
    }
    return switch (capture.stage) {
      CaptureStage.preview => [
        const SizedBox(height: 8),
        Text(
          capture.previewWarning ?? 'Keep your whole body in the frame.',
          textAlign: TextAlign.center,
        ),
        const SizedBox(height: 8),
        FilledButton(
          onPressed: capture.canStart ? capture.start : null,
          child: const Text('Start recording'),
        ),
      ],
      CaptureStage.authorizing => [const Text('Checking task access…')],
      CaptureStage.retryAuthorization => [
        const Text('Connection lost. Retry the same recording request.'),
        FilledButton(
          onPressed: capture.start,
          child: const Text('Retry start'),
        ),
        TextButton(
          onPressed: () => capture.stop('USER_CANCELLED'),
          child: const Text('Cancel'),
        ),
      ],
      CaptureStage.opening => [const Text('Starting camera and microphone…')],
      CaptureStage.waiting => [const Text('Getting the first action…')],
      CaptureStage.initial || CaptureStage.confirming => [
        Text(
          capture.prompt!.action.label(
            View.of(context).platformDispatcher.locale.languageCode,
          ),
          style: Theme.of(context).textTheme.titleLarge,
          textAlign: TextAlign.center,
        ),
        FilledButton(
          onPressed: capture.stage == CaptureStage.initial
              ? capture.confirm
              : null,
          child: const Text('Done'),
        ),
      ],
      CaptureStage.countdown => [const Text('Get ready')],
      CaptureStage.exercise => [
        const Text('Exercise in progress'),
        if (widget.finalPromptEnabled)
          FilledButton(
            onPressed: capture.finishExercise,
            child: const Text('Finish exercise'),
          ),
      ],
      CaptureStage.waitingFinal => [
        const Text('Waiting for a fresh video update…'),
      ],
      CaptureStage.finalAction => [
        Text(
          capture.prompt!.action.label(
            View.of(context).platformDispatcher.locale.languageCode,
          ),
        ),
      ],
      CaptureStage.stopped => [],
    };
  }

  String _time(int seconds) =>
      '${(seconds ~/ 60).toString().padLeft(2, '0')}:${(seconds % 60).toString().padLeft(2, '0')}';
}
