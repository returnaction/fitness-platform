package io.github.returnaction.fitness.videoproof.upload.repository;

import io.github.returnaction.fitness.videoproof.capture.entity.VideoCaptureAttemptEntity;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.UploadPartRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.UploadSubmissionRow;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Читает зарегистрированный ключ, разрешённую передачу и партию исходной попытки. */
public interface UploadUrlRepository extends Repository<VideoCaptureAttemptEntity, UUID> {

    /** Сначала блокирует только регистрацию, чтобы сериализовать выдачу ссылки с отзывом. */
    @Query(value = """
        select a.id as "attemptId", d.id as "deviceId", d.status as "deviceStatus",
               d.attestation_mode as "attestationMode", d.public_key as "publicKey"
          from video_submissions s
          join video_capture_attempts a on a.id = s.capture_attempt_id and a.user_id = s.user_id
                                      and a.pending_submission_id = s.id
          join trusted_capture_devices d on d.id = a.device_id and d.user_id = a.user_id
         where s.id = :submissionId and s.user_id = :userId
           for share of d
        """, nativeQuery = true)
    Optional<AttemptRow> lockDevice(UUID userId, UUID submissionId);

    /** Подтверждение частей и закрытие передачи требуют несовместимой блокировки на запись. */
    @Query(value = """
        select state, upload_deadline_at as "uploadDeadlineAt"
          from video_submissions
         where id = :submissionId and capture_attempt_id = :attemptId
           for share
        """, nativeQuery = true)
    Optional<UploadSubmissionRow> lockSubmission(UUID submissionId, UUID attemptId);

    /** Отдельная команда после ожидания видит подтверждения, зафиксированные до получения блокировки. */
    @Query(value = """
        select c.part_number as "partNumber", c.size_bytes as "sizeBytes", c.sha256,
               p.part_number is not null as confirmed
          from capture_commitments c
          left join video_parts p on p.submission_id = :submissionId and p.part_number = c.part_number
         where c.attempt_id = :attemptId and c.part_number in (:partNumbers)
         order by c.part_number
        """, nativeQuery = true)
    List<UploadPartRow> findParts(UUID submissionId, UUID attemptId, List<Integer> partNumbers);
}
