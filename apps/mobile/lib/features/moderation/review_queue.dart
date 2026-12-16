import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/network/identity_api_error.dart';
import '../auth/auth_controller.dart';
import 'review_models.dart';
import 'review_repository.dart';
import 'review_screen.dart';

class ReviewQueue extends ConsumerStatefulWidget {
  const ReviewQueue({super.key});

  @override
  ConsumerState<ReviewQueue> createState() => _ReviewQueueState();
}

class _ReviewQueueState extends ConsumerState<ReviewQueue> {
  final _items = <ReviewItem>[];
  String? _cursor;
  String? _error;
  bool _busy = false;
  bool _opening = false;
  bool _hasAccess = false;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load({bool more = false}) async {
    if (_busy || _opening) return;
    setState(() {
      _busy = true;
      _error = null;
      if (!more) {
        _hasAccess = false;
        _items.clear();
        _cursor = null;
      }
    });
    try {
      final page = await ref
          .read(reviewRepositoryProvider)
          .list(cursor: _cursor);
      if (!mounted || !ref.read(moderatorAccessProvider)) return;
      _hasAccess = true;
      _items.addAll(page.items);
      _cursor = page.nextCursor;
    } catch (error) {
      if (!mounted) return;
      if (error is IdentityApiException && error.statusCode == 400 && more) {
        _cursor = null;
        _error = 'Обновите очередь, чтобы продолжить.';
      } else if (error is IdentityApiException &&
          const {401, 403}.contains(error.statusCode)) {
        _hasAccess = false;
        _cursor = null;
        _items.clear();
        _error = 'Нет доступа к очереди.';
      } else {
        _error = 'Не удалось загрузить очередь.';
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _open(String caseId) async {
    if (_opening ||
        _busy ||
        !_hasAccess ||
        !ref.read(moderatorAccessProvider)) {
      return;
    }
    _opening = true;
    await Navigator.of(context).push<void>(
      MaterialPageRoute(builder: (_) => ReviewScreen(caseId: caseId)),
    );
    _opening = false;
    if (mounted && ref.read(moderatorAccessProvider)) await _load();
  }

  @override
  Widget build(BuildContext context) {
    final pending = ref.watch(pendingReviewsProvider);
    final items = _items
        .where((item) => !pending.containsKey(item.caseId))
        .toList();
    return Scaffold(
      appBar: AppBar(
        title: const Text('Очередь проверки'),
        actions: [
          IconButton(
            onPressed: _busy ? null : _load,
            tooltip: 'Обновить',
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: RefreshIndicator(
        onRefresh: _load,
        child: ListView.builder(
          physics: const AlwaysScrollableScrollPhysics(),
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
          itemCount: items.length + 2,
          itemBuilder: (context, index) {
            if (index == 0) {
              return Column(
                children: [
                  if (_hasAccess)
                    for (final entry in pending.entries)
                      ListTile(
                        leading: const Icon(Icons.sync_problem),
                        title: Text(entry.value.review.task.exerciseName),
                        subtitle: const Text('Решение не подтверждено'),
                        trailing: const Icon(Icons.chevron_right),
                        onTap: _busy ? null : () => _open(entry.key),
                      ),
                ],
              );
            }
            if (index > items.length) {
              return Center(
                child: Column(
                  children: [
                    if (_busy)
                      const LinearProgressIndicator()
                    else if (_error != null) ...[
                      Text(_error!),
                      TextButton(
                        onPressed: () => _load(more: _cursor != null),
                        child: const Text('Повторить'),
                      ),
                    ] else if (_cursor != null)
                      TextButton(
                        onPressed: () => _load(more: true),
                        child: const Text('Показать ещё'),
                      )
                    else if (items.isEmpty && pending.isEmpty)
                      const Padding(
                        padding: EdgeInsets.all(24),
                        child: Text('Все видео проверены.'),
                      ),
                  ],
                ),
              );
            }
            final item = items[index - 1];
            return ListTile(
              key: ValueKey(item.caseId),
              contentPadding: const EdgeInsets.symmetric(vertical: 5),
              leading: Container(
                alignment: Alignment.center,
                height: 44,
                width: 44,
                decoration: BoxDecoration(
                  color: const Color(0xffe7ecff),
                  borderRadius: BorderRadius.circular(15),
                ),
                child: Text(
                  '$index',
                  style: const TextStyle(
                    color: Color(0xff45589e),
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
              title: Text(
                '${item.exerciseName} · ${item.target.label}',
                style: const TextStyle(fontWeight: FontWeight.w600),
              ),
              subtitle: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(item.variationName),
                  if (aiMessage(item.aiStatus) case final message?)
                    Text(message),
                  const Text(
                    'Открыть видео',
                    style: TextStyle(
                      color: Color(0xff4058a7),
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                ],
              ),
              trailing: const Icon(Icons.chevron_right),
              shape: const Border(bottom: BorderSide(color: Color(0xffe2e5f1))),
              onTap: _busy ? null : () => _open(item.caseId),
            );
          },
        ),
      ),
    );
  }
}
