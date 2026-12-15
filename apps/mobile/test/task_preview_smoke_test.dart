import 'dart:convert';
import 'dart:io';

import 'package:fitness_app/core/network/identity_api_error.dart';
import 'package:fitness_app/features/challenges/my_tasks.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:uuid/uuid.dart';

import '../tool/task_preview_smoke.dart' show SmokeCaptureApi;
import 'registration_preparation_test.dart' show MemoryStore;

void main() {
  test(
    'T012 smoke server recovers ACKs and exact finish across restarts',
    () async {
      final tasks = MyTasksResponse.fromJson(
        jsonDecode(
          File('test/fixtures/my_tasks_boris.json').readAsStringSync(),
        ),
      );
      final disk = MemoryStore();
      SmokeCaptureApi restart() =>
          SmokeCaptureApi(tasks, disk, loseFirstFinish: true);
      final task = tasks.items.first.tasks.first.taskId;
      const root = '/api/v1/video-proof';
      const attempts = '$root/capture-attempts';
      const device = '00000000-0000-4000-8000-000000000002';
      const headers = {'X-Device-Id': device, 'X-Device-Signature': 'fixture'};
      const signed = {'signature': 'fixture'};
      final server = restart();
      await server.getWithStatus(
        '$root/tasks/$task/preparation',
        headers: headers,
      );
      final created = await server.postWithStatus(
        attempts,
        data: {'taskId': task, 'deviceId': device},
        headers: {'Idempotency-Key': const Uuid().v4()},
      );
      final id = created.body['attemptId'];
      final path = '$attempts/$id';
      final started = await server.postWithStatus('$path/start', data: signed);
      final prompt = started.body['prompt']['promptId'];
      await server.postWithStatus(
        '$path/prompts/$prompt/complete',
        data: signed,
      );
      final parts = <Map<String, dynamic>>[];
      for (final n in [-1, 0]) {
        final part = {
          ...signed,
          'partNumber': n,
          'sizeBytes': 10,
          'durationMs': n < 0 ? 0 : 1000,
          'sha256': 'fixture',
          'previousCommitmentHash': n < 0 ? null : 'init',
        };
        final receipt = await server.postWithStatus(
          '$path/commitments',
          data: part,
        );
        final replay = await restart().postWithStatus(
          '$path/commitments',
          data: part,
        );
        expect(replay.body['receivedAt'], receipt.body['receivedAt']);
        parts.add({
          'partNumber': n,
          'commitmentHash': n < 0 ? 'init' : 'media',
        });
      }
      final issued = await server.postWithStatus(
        '$path/final-prompt',
        data: signed,
      );
      final body = {
        ...signed,
        'manifest': {
          'attemptId': id,
          'deviceId': device,
          'finalPromptId': issued.body['prompt']['promptId'],
          'parts': parts,
          'totalBytes': 20,
          'totalDurationMs': 1000,
          'mediaPartCount': 1,
          'lastCommitmentHash': 'media',
        },
      };
      final key = {'Idempotency-Key': const Uuid().v4()};
      Future<Map> status() async =>
          (await restart().getWithStatus(path, headers: headers)).body;
      final before = await status();
      expect(before['state'], 'CAPTURING');
      expect(before['lastAcceptedPartNumber'], 0);
      expect(before['startedAt'], started.body['startedAt']);
      expect(before['taskDeadlineAt'], created.body['taskDeadlineAt']);
      Future<int?> finish(Map<String, String> headers) async =>
          (await restart().postWithStatus(
            '$path/finish',
            data: body,
            headers: headers,
          )).status;
      await expectLater(finish(key), throwsA(isA<IdentityNetworkException>()));
      expect((await status())['state'], 'CAPTURING');
      await expectLater(
        finish({'Idempotency-Key': const Uuid().v4()}),
        throwsStateError,
      );
      expect(await finish(key), 202);
      final sealed = await status();
      expect(sealed['state'], 'SEALED');
      expect(await finish(key), 202);
      expect((await status())['sealedAt'], sealed['sealedAt']);
    },
  );
}
