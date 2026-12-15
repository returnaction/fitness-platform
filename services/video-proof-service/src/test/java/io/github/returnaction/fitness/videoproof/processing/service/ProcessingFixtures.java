package io.github.returnaction.fitness.videoproof.processing.service;

import io.github.returnaction.fitness.videoproof.capture.dto.CaptureManifest;
import io.github.returnaction.fitness.videoproof.capture.dto.FinishCaptureRequest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Снимок после подтверждения передачи. Медиаданные для тестов очереди не требуются. */
public final class ProcessingFixtures {
    private ProcessingFixtures() {
    }

    public static UUID pendingJob(JdbcTemplate jdbc) {
        return pendingJob(jdbc, UUID.randomUUID(), UUID.randomUUID());
    }

    /** Использует идентификаторы заранее подготовленного комплекта в тестовом хранилище. */
    public static UUID pendingJob(JdbcTemplate jdbc, UUID job, UUID submission) {
        UUID device = UUID.randomUUID();
        jdbc.update("""
            insert into trusted_capture_devices(id, user_id, public_key, key_fingerprint, status, attestation_mode, created_at)
            values (?, gen_random_uuid(), uuid_send(?), sha256(uuid_send(?)), 'ACTIVE', 'LOCAL', now())
            """, device, device, device);
        jdbc.update("""
            insert into video_capture_attempts(id, user_id, challenge_id, task_id, device_id, start_operation_id,
                finish_operation_id, state, max_duration_seconds, fragment_duration_seconds, capture_settings,
                task_deadline_at, started_at, last_activity_at, sealed_at, signed_manifest, pending_submission_id,
                begin_operation_id, finished_at, version, created_at, updated_at)
            select gen_random_uuid(), user_id, gen_random_uuid(), gen_random_uuid(), id, gen_random_uuid(),
                   gen_random_uuid(), 'COMPLETED', 600, 10, '{}', now() + interval '1 hour', now(), now(), now(),
                   'manifest', ?, gen_random_uuid(), now(), 3, now(), now()
              from trusted_capture_devices where id = ?
            """, submission, device);
        jdbc.update("""
            insert into video_submissions(id, capture_attempt_id, authorization_id, user_id, challenge_id,
                participant_id, task_id, task_snapshot, task_snapshot_version, state, task_deadline_at,
                upload_started_at, upload_deadline_at, uploaded_at, version, created_at, updated_at)
            select pending_submission_id, id, gen_random_uuid(), user_id, challenge_id, gen_random_uuid(), task_id,
                   '{}', 1, 'UPLOADED', task_deadline_at, sealed_at, task_deadline_at + interval '1 hour',
                   finished_at, 2, sealed_at, finished_at
              from video_capture_attempts where pending_submission_id = ?
            """, submission);
        jdbc.update("""
            insert into video_processing_jobs(id, submission_id, next_dispatch_at, created_at, updated_at)
            values (?, ?, now(), now(), now())
            """, job, submission);
        return job;
    }

    /** Идентификатор для создания тестовых ключей частей без обращения к брокеру. */
    public static UUID submissionId(JdbcTemplate jdbc, UUID jobId) {
        return jdbc.queryForObject("select submission_id from video_processing_jobs where id = ?", UUID.class, jobId);
    }

    /** Добавляет к задаче тестовые подтверждения для бакета профиля test. */
    public static void confirmParts(JdbcTemplate jdbc, UUID jobId, ProcessingSource source) {
        confirmParts(jdbc, jobId, source, "fitness-video");
    }

    /** Синтетический снимок уже принятого манифеста. Подпись и хеши описаний здесь условные. */
    public static void confirmParts(JdbcTemplate jdbc, UUID jobId, ProcessingSource source, String bucket) {
        UUID submission = submissionId(jdbc, jobId);
        UUID attempt = jdbc.queryForObject("select capture_attempt_id from video_submissions where id = ?",
            UUID.class, submission);
        UUID device = jdbc.queryForObject("select device_id from video_capture_attempts where id = ?", UUID.class, attempt);
        List<CaptureManifest.Part> parts = new ArrayList<>();
        int count = source.parts().size() - 1;
        long totalBytes = 0;
        byte[] previous = null;
        for (int i = 0; i <= count; i++) {
            ProcessingSource.Part part = source.parts().get(i);
            totalBytes += part.sizeBytes();
            int duration = i == 0 ? 0 : (int) (source.durationMs() / count
                + (i == count ? source.durationMs() % count : 0));
            byte[] hash = HexFormat.of().parseHex(part.sha256());
            jdbc.update("""
                insert into capture_commitments(attempt_id, part_number, size_bytes, duration_ms, sha256,
                       previous_commitment_hash, commitment_hash, signature, received_at)
                values (?, ?, ?, ?, ?, ?, ?, 'test', now())
                """, attempt, i - 1, part.sizeBytes(), duration, hash, previous, hash);
            jdbc.update("""
                insert into video_parts(submission_id, part_number, bucket, object_key, object_version, size_bytes,
                       sha256, storage_completed_from, storage_completed_to, confirmed_at)
                values (?, ?, ?, ?, ?, ?, ?, now(), now(), now())
                """, submission, i - 1, bucket, part.objectKey(), part.objectVersion(), part.sizeBytes(), hash);
            previous = hash;
            parts.add(new CaptureManifest.Part(i - 1, Base64.getUrlEncoder().withoutPadding().encodeToString(hash)));
        }
        CaptureManifest manifest = new CaptureManifest(attempt, device, UUID.randomUUID(), count,
            source.durationMs(), totalBytes, parts.getLast().commitmentHash(), parts);
        byte[] signed = JsonMapper.builder().build().writeValueAsBytes(new FinishCaptureRequest(manifest, "test"));
        jdbc.update("update video_capture_attempts set signed_manifest = ? where id = ?", signed, attempt);
    }
}
