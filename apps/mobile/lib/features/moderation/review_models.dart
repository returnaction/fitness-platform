import 'package:uuid/uuid.dart';

import '../video_proof/registration_challenge.dart' show parseVideoProofInstant;

const _aiMessages = {
  'DISABLED': 'ИИ выключен',
  'NOT_RECOGNIZED': 'ИИ не распознал движение',
  null: 'Для этого задания анализ не предусмотрен',
  'SUCCESS': null,
};

String? aiMessage(String? status) => _aiMessages[status];

class ReviewPage {
  const ReviewPage({required this.items, required this.nextCursor});

  final List<ReviewItem> items;
  final String? nextCursor;

  factory ReviewPage.fromJson(Map<String, dynamic> json) {
    if (json case {'items': List items, 'nextCursor': String? cursor}
        when json.length == 2 && items.length <= 100 && cursor != '') {
      return ReviewPage(
        items: List.unmodifiable(items.map(ReviewItem._fromJson)),
        nextCursor: cursor,
      );
    }
    throw const FormatException('Invalid review page.');
  }
}

class ReviewItem {
  const ReviewItem({
    required this.caseId,
    required this.exerciseName,
    required this.variationName,
    required this.target,
    required this.aiStatus,
  });

  final String caseId, exerciseName, variationName;
  final ReviewTarget target;
  final String? aiStatus;

  factory ReviewItem._fromJson(Object? json) {
    if (json is! Map<String, dynamic> ||
        json.length != 8 ||
        json['state'] != 'OPEN') {
      throw const FormatException('Invalid review item.');
    }
    _positive(json['version']);
    parseVideoProofInstant(_text(json['createdAt']));
    return ReviewItem(
      caseId: _uuid(json['caseId']),
      exerciseName: _text(json['exerciseName']),
      variationName: _text(json['variationName']),
      target: ReviewTarget._fromJson(json['target']),
      aiStatus: _aiStatus(json),
    );
  }
}

class ReviewTarget {
  const ReviewTarget({required this.value, required this.unit});

  final int value;
  final String unit;
  String get label => '$value ${unit == 'SECOND' ? 'сек' : 'раз'}';

  factory ReviewTarget._fromJson(Object? json) {
    if (json is Map<String, dynamic> && json.length == 3) {
      final unit = switch ((json['metric'], json['unit'])) {
        ('REPETITIONS', 'REP') => 'REP',
        ('DURATION', 'SECOND') => 'SECOND',
        _ => throw const FormatException('Invalid target unit.'),
      };
      return ReviewTarget(value: _positive(json['value']), unit: unit);
    }
    throw const FormatException('Invalid review target.');
  }
}

class ReviewTask {
  const ReviewTask({
    required this.exerciseId,
    required this.variationId,
    required this.exerciseName,
    required this.variationName,
    required this.description,
    required this.instructions,
    required this.target,
  });

  final int exerciseId, variationId;
  final String exerciseName, variationName, description, instructions;
  final ReviewTarget target;

  factory ReviewTask._fromJson(Object? json) {
    if (json is! Map<String, dynamic> ||
        json.length != 8 ||
        json['schemaVersion'] != 1) {
      throw const FormatException('Invalid task snapshot.');
    }
    return ReviewTask(
      exerciseId: _catalogId(json['exerciseId']),
      variationId: _catalogId(json['variationId']),
      exerciseName: _text(json['exerciseName']),
      variationName: _text(json['variationName']),
      description: _text(json['description']),
      instructions: _text(json['instructions']),
      target: ReviewTarget._fromJson(json['target']),
    );
  }
}

class ReviewCase {
  const ReviewCase({
    required this.caseId,
    required this.version,
    required this.assetId,
    required this.task,
    required this.aiStatus,
    required this.ai,
  });

  final String caseId, assetId;
  final int version;
  final ReviewTask task;
  final String? aiStatus;
  final Observation? ai;

  factory ReviewCase.fromJson(Map<String, dynamic> json) {
    final asset = json['asset'];
    if (json.length != 7 ||
        json['state'] != 'OPEN' ||
        !json.containsKey('ai') ||
        asset is! Map<String, dynamic> ||
        asset.length != 2 ||
        asset['generation'] != 1) {
      throw const FormatException('Invalid review details.');
    }
    final task = ReviewTask._fromJson(json['task']);
    final status = _aiStatus(json);
    final supported = task.exerciseId == 2 && task.variationId == 2;
    if (supported != (status != null) ||
        (supported && task.target.unit != 'REP')) {
      throw const FormatException('Unexpected analysis for this task.');
    }
    return ReviewCase(
      caseId: _uuid(json['caseId']),
      version: _positive(json['version']),
      assetId: _uuid(asset['id']),
      task: task,
      aiStatus: status,
      ai: _readHint(status, json['ai']),
    );
  }
}

// v1 reports a count only. Never infer the exercise or technique from the task.
Observation? _readHint(String? status, Object? ai) {
  if (status != 'SUCCESS' && ai == null) return null;
  if (status != 'SUCCESS' || ai is! Map<String, dynamic> || ai.length != 5) {
    throw const FormatException('Unexpected review hint.');
  }
  if (ai
      case {
        'exerciseId': null,
        'variationId': null,
        'value': int count,
        'unit': 'REP',
        'technique': null,
      }
      when count >= 0 && count <= 0x7fffffff) {
    return Observation(value: count, unit: 'REP');
  }
  throw const FormatException('Invalid review hint.');
}

class Observation {
  const Observation({
    this.exerciseId,
    this.variationId,
    this.value,
    this.unit,
    this.technique,
  });

  final int? exerciseId, variationId, value;
  final String? unit, technique;

  Map<String, dynamic>? _toJson() {
    if (exerciseId == null && value == null && technique == null) return null;
    return {
      'exerciseId': exerciseId,
      'variationId': variationId,
      'value': value,
      'unit': value == null ? null : unit,
      'technique': technique,
    };
  }
}

class Decision {
  const Decision({
    required this.key,
    required this.caseId,
    required this.caseVersion,
    required this.verdict,
    required this.reason,
    required this.observed,
  });

  final String key, caseId, verdict;
  final int caseVersion;
  final String? reason;
  final Observation? observed;

  Map<String, dynamic> toJson() => {
    'caseVersion': caseVersion,
    'verdict': verdict,
    'reason': reason,
    'observed': verdict == 'REJECT_UNSUITABLE_CONTENT'
        ? null
        : observed?._toJson(),
  };

  void checkReceipt(Map<String, dynamic> json) {
    if (json.length != 5 ||
        json['caseId'] != caseId ||
        json['verdict'] != verdict ||
        json['caseState'] != 'DECIDED' ||
        json['decisionStatus'] != 'RECORDED') {
      throw const FormatException('Unexpected review receipt.');
    }
    _uuid(json['decisionId']);
  }
}

class Playback {
  const Playback(this.url, this.expiresAt);

  final Uri url;
  final DateTime expiresAt;

  factory Playback.fromJson(Map<String, dynamic> json) {
    // LOCAL may use HTTP. Do not expose a signed URL in parse errors.
    final url = Uri.tryParse(_text(json['url']));
    if (json.length != 2 ||
        url == null ||
        (url.scheme != 'https' && url.scheme != 'http') ||
        url.host.isEmpty ||
        url.userInfo.isNotEmpty ||
        url.hasFragment) {
      throw const FormatException('Invalid playback URL.');
    }
    return Playback(url, parseVideoProofInstant(_text(json['expiresAt'])));
  }
}

String? _aiStatus(Map<String, dynamic> json) {
  if (json case {'aiStatus': String? status}
      when _aiMessages.containsKey(status)) {
    return status;
  }
  throw const FormatException('Invalid analysis status.');
}

String _text(Object? value) {
  if (value is String && value.isNotEmpty) return value;
  throw const FormatException('Invalid review text.');
}

String _uuid(Object? value) {
  if (value is String && Uuid.isValidUUID(fromString: value)) return value;
  throw const FormatException('Invalid review identifier.');
}

int _positive(Object? value) {
  if (value is int && value > 0) return value;
  throw const FormatException('Expected positive integer.');
}

int _catalogId(Object? value) {
  final id = _positive(value);
  if (id > 32767) throw const FormatException('Invalid catalog identifier.');
  return id;
}
