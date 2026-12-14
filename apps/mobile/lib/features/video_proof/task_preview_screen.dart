import 'dart:async';
import 'dart:math' show min;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'task_preparation.dart';

class TaskPreviewScreen extends StatefulWidget {
  const TaskPreviewScreen({
    super.key,
    required this.title,
    required this.goal,
    required this.maxDurationSeconds,
  });

  final String title;
  final String goal;
  final int maxDurationSeconds;

  @override
  State<TaskPreviewScreen> createState() => _TaskPreviewScreenState();
}

class _TaskPreviewScreenState extends State<TaskPreviewScreen>
    with WidgetsBindingObserver {
  static const _viewType = 'fitness/task_preview';
  MethodChannel? _channel;
  late final Timer _firstFrameTimeout;
  bool _ready = false;

  @override
  void initState() {
    super.initState();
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
      _close();
    }
  }

  @override
  void dispose() {
    _firstFrameTimeout.cancel();
    WidgetsBinding.instance.removeObserver(this);
    _channel?.setMethodCallHandler(null);
    super.dispose();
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
      if (call.method == 'paused') _close();
      if (call.method == 'failed') _close(_failure(call.arguments));
    });
    try {
      await channel.invokeMethod<void>('start');
      _firstFrameTimeout.cancel();
      if (mounted) setState(() => _ready = true);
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
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: Text(widget.title, overflow: TextOverflow.ellipsis)),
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
  );

  Widget _camera() => ColoredBox(
    color: Colors.black,
    child: Stack(
      fit: StackFit.expand,
      children: [
        AndroidView(
          viewType: _viewType,
          creationParamsCodec: const StandardMessageCodec(),
          creationParams: {'maxDurationSeconds': widget.maxDurationSeconds},
          onPlatformViewCreated: _startPreview,
        ),
        if (!_ready) const Center(child: CircularProgressIndicator()),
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
          if (_ready) ...[
            const SizedBox(height: 8),
            const Text(
              'Keep your whole body in the frame.',
              textAlign: TextAlign.center,
            ),
            const SizedBox(height: 8),
            const FilledButton(onPressed: null, child: Text('Start recording')),
          ],
        ],
      ),
    ),
  );
}
