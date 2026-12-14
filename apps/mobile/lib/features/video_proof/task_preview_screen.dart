import 'dart:async';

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
      if (call.method == 'failed') _close(_failure(call.arguments));
    });
    try {
      await channel.invokeMethod<void>('start');
      _firstFrameTimeout.cancel();
      if (mounted) setState(() => _ready = true);
    } on PlatformException catch (error) {
      _close(_failure(error.code));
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
      child: Column(
        children: [
          Text(
            widget.goal,
            style: Theme.of(context).textTheme.titleMedium,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          ),
          Expanded(
            child: Stack(
              fit: StackFit.expand,
              children: [
                AndroidView(
                  viewType: _viewType,
                  creationParamsCodec: const StandardMessageCodec(),
                  creationParams: {
                    'maxDurationSeconds': widget.maxDurationSeconds,
                  },
                  onPlatformViewCreated: _startPreview,
                ),
                if (!_ready) const Center(child: CircularProgressIndicator()),
              ],
            ),
          ),
          if (_ready)
            const Padding(
              padding: EdgeInsets.all(12),
              child: Column(
                children: [
                  Text(
                    'Keep your whole body in the frame.',
                    textAlign: TextAlign.center,
                  ),
                  FilledButton(onPressed: null, child: Text('Start recording')),
                ],
              ),
            ),
        ],
      ),
    ),
  );
}
