import 'dart:async';

import 'package:flutter/widgets.dart';

import 'my_tasks.dart';

class MyTasksController extends ValueNotifier<AsyncSnapshot<MyTasksResponse>> {
  MyTasksController(this._read, this._isActive)
    : super(const AsyncSnapshot.nothing());

  final Future<MyTasksResponse> Function() _read;
  final bool Function() _isActive;
  Timer? _timer;
  int _request = 0;
  bool _disposed = false;

  Future<void> refresh() async {
    if (_disposed || !_isActive()) return;
    final request = ++_request;
    _timer?.cancel();
    value = value.inState(ConnectionState.waiting);

    try {
      final response = await _read();
      if (!_accept(request)) return;

      // Сервер уже отсортировал группы по ближайшему сроку.
      if (response.items.isNotEmpty) {
        final deadline = response.items.first.deadlineAt;
        final delay = deadline.difference(response.serverTime);
        if (delay <= Duration.zero) {
          throw const FormatException('Invalid task deadline.');
        }
        _timer = Timer(delay, refresh);
      }
      value = AsyncSnapshot.withData(ConnectionState.done, response);
    } catch (error, stack) {
      if (_accept(request)) {
        value = AsyncSnapshot.withError(ConnectionState.done, error, stack);
      }
    }
  }

  bool _accept(int request) => !_disposed && request == _request && _isActive();

  void reset() {
    _request++;
    _timer?.cancel();
    value = const AsyncSnapshot.nothing();
  }

  @override
  void dispose() {
    _disposed = true;
    _timer?.cancel();
    super.dispose();
  }
}
