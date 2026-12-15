package io.github.returnaction.fitness.videoproof.capture.repository;

import io.github.returnaction.fitness.videoproof.capture.entity.VideoCaptureAttemptEntity;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.CommitmentChainRow;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.CommitmentPartRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Читает цепочку и добавляет части под блокировкой родительской попытки. */
public interface CaptureCommitmentRepository extends Repository<VideoCaptureAttemptEntity, UUID> {

    /** Время первого приёма последней медиачасти. Служебная часть не подтверждает свежесть. */
    @Query(value = """
        select received_at from capture_commitments
         where attempt_id = :attemptId and part_number >= 0
         order by part_number desc limit 1
        """, nativeQuery = true)
    Optional<Instant> lastMediaReceivedAt(UUID attemptId);

    /** Полная последовательность от init для сверки с подписанным манифестом. */
    @Query(value = """
        select part_number as "partNumber", duration_ms as "durationMs",
               size_bytes as "sizeBytes", commitment_hash as "commitmentHash"
          from capture_commitments where attempt_id = :attemptId order by part_number
        """, nativeQuery = true)
    List<CommitmentPartRow> findParts(UUID attemptId);

    /** Одна строка и для пустой цепочки. PostgreSQL суммирует INTEGER в BIGINT. */
    @Query(value = """
        select accepted.received_at as "receivedAt", accepted.commitment_hash as "acceptedHash",
               coalesce(chain.last_number + 1, -1) as "expectedNumber", tail.commitment_hash as "lastHash",
               chain.duration as "durationMs",
               exists (select 1 from capture_prompts where attempt_id = :attemptId and phase = 'FINAL') as "finalIssued"
          from (select max(part_number) as last_number, coalesce(sum(duration_ms), 0) as duration
                  from capture_commitments where attempt_id = :attemptId) chain
          left join capture_commitments tail on tail.attempt_id = :attemptId and tail.part_number = chain.last_number
          left join capture_commitments accepted on accepted.attempt_id = :attemptId and accepted.part_number = :number
        """, nativeQuery = true)
    CommitmentChainRow readChain(UUID attemptId, int number);

    @Modifying
    @Query(value = """
        insert into capture_commitments (attempt_id, part_number, size_bytes, duration_ms, sha256,
                                         previous_commitment_hash, commitment_hash, signature, received_at)
        values (:attemptId, :number, :sizeBytes, :durationMs, :fileHash, :previousHash, :commitmentHash, :signature, :now)
        """, nativeQuery = true)
    void insert(UUID attemptId, int number, long sizeBytes, int durationMs, byte[] fileHash,
                byte[] previousHash, byte[] commitmentHash, byte[] signature, Instant now);

    @Modifying
    @Query(value = """
        update video_capture_attempts set last_activity_at = :now, updated_at = :now, version = version + 1
         where id = :attemptId
        """, nativeQuery = true)
    void markActivity(UUID attemptId, Instant now);
}
