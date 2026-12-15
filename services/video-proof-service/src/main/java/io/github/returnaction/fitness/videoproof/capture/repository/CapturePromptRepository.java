package io.github.returnaction.fitness.videoproof.capture.repository;

import io.github.returnaction.fitness.videoproof.capture.entity.CapturePromptEntity;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.PromptRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Читает подсказку после получения блокировки попытки, чтобы видеть завершённый параллельный start. */
public interface CapturePromptRepository extends Repository<CapturePromptEntity, UUID> {
    String SELECT_PROMPT = """
        select id as "promptId", phase, action, issued_at as "issuedAt", completed_at as "completedAt"
          from capture_prompts where attempt_id = :attemptId
        """;

    @Query(value = SELECT_PROMPT + " and phase = 'INITIAL'", nativeQuery = true)
    Optional<PromptRow> initial(UUID attemptId);

    /** Обе фазы одной попытки после блокировки её строки. */
    @Query(value = SELECT_PROMPT, nativeQuery = true)
    List<PromptRow> findPhases(UUID attemptId);

    @Query(value = SELECT_PROMPT + " and id = :promptId", nativeQuery = true)
    Optional<PromptRow> findPrompt(UUID attemptId, UUID promptId);

    @Modifying
    @Query(value = """
        insert into capture_prompts (id, attempt_id, phase, action, issued_at)
        values (:promptId, :attemptId, :phase, :action, :issuedAt)
        """, nativeQuery = true)
    void issue(UUID attemptId, UUID promptId, String phase, String action, Instant issuedAt);

    @Modifying
    @Query(value = """
        update capture_prompts set completed_at = :now
         where id = :promptId and attempt_id = :attemptId and phase = 'INITIAL' and completed_at is null
        """, nativeQuery = true)
    int complete(UUID attemptId, UUID promptId, Instant now);

    /** Только команда завершения вправе подтвердить FINAL одновременно с фиксацией манифеста. */
    @Modifying
    @Query(value = """
        update capture_prompts set completed_at = :now
         where id = :promptId and attempt_id = :attemptId and phase = 'FINAL' and completed_at is null
        """, nativeQuery = true)
    int completeFinal(UUID attemptId, UUID promptId, Instant now);
}
