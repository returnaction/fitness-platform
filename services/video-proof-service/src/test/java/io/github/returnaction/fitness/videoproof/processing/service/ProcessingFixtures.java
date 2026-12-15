package io.github.returnaction.fitness.videoproof.processing.service;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Снимок после подтверждения передачи. Медиаданные для тестов очереди не требуются. */
public final class ProcessingFixtures {
    private ProcessingFixtures() {
    }

    public static UUID pendingJob(JdbcTemplate jdbc) {
        UUID device = UUID.randomUUID();
        UUID submission = UUID.randomUUID();
        UUID job = UUID.randomUUID();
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
}
