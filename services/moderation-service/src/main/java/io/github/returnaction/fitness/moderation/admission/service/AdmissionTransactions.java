package io.github.returnaction.fitness.moderation.admission.service;

import com.google.protobuf.MessageLite;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewTaskSnapshot;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewTaskTarget;
import io.github.returnaction.fitness.moderation.admission.configuration.TrainingProperties;
import io.github.returnaction.fitness.moderation.admission.dto.Admission;
import io.github.returnaction.fitness.moderation.admission.dto.Analysis;
import io.github.returnaction.fitness.moderation.admission.repository.AdmissionRepository;
import io.github.returnaction.fitness.moderation.admission.repository.projection.AdmissionGuard;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Фиксирует версии допуска до анализа и отдельно применяет исход после сетевых вызовов. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdmissionTransactions implements SmartInitializingSingleton {

    private static final String CONSUMER = "moderation.admission";
    private static final int TIMEOUT_LIMIT = 3;

    private final AdmissionRepository admissionRepo;
    private final Optional<TrainingProperties> trainingProperties;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /** При перезапуске LOCAL применяет отзывы согласия до запуска входящего gRPC. */
    @Override
    @Transactional
    public void afterSingletonsInstantiated() {
        trainingProperties.ifPresent(settings ->
            admissionRepo.discardUnapprovedCandidates(settings.submissions().toArray(UUID[]::new)));
    }

    /** Возвращает допуск для обработки либо завершает доставку без вызова зависимостей. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<Admission> prepare(ReviewEvent event) {
        UUID eventId = UUID.fromString(event.getEventId());
        byte[] digest = digest(event);
        if (processed(eventId, digest)) {
            return Optional.empty();
        }
        Optional<Admission> parsed = Admission.read(event);
        if (parsed.isEmpty()) {
            reject(event, "INVALID_EVENT");
            return Optional.empty();
        }
        Admission admission = parsed.get();
        byte[] payload = digest(event.getData());
        admissionRepo.initialize(
            admission.submissionId(),
            admission.admissionId(),
            admission.version(),
            admission.state(),
            payload,
            clock.instant()
        );
        Optional<AdmissionGuard> locked = admissionRepo.lock(admission.submissionId(), payload);
        if (locked.isEmpty() || !locked.get().getAdmissionId().equals(admission.admissionId())) {
            reject(event, "BINDING_CONFLICT");
            return Optional.empty();
        }

        AdmissionGuard guard = locked.get();
        if (guard.getHighestVersion() < admission.version()) {
            Instant now = clock.instant();
            admissionRepo.advance(admission.submissionId(), admission.version(), admission.state(), payload, now);
            admissionRepo.discardCandidates(admission.submissionId());
            admissionRepo.cancel(admission.submissionId(), eventId, now);
        } else if (guard.getHighestVersion() == admission.version() && !guard.getSamePayload()) {
            reject(event, "VERSION_CONFLICT");
            return Optional.empty();
        } else if (finished(admission, guard)) {
            record(event);
            return Optional.empty();
        }
        if (admission.assetId() == null) {
            record(event);
            return Optional.empty();
        }
        return parsed;
    }

    /** Неактивность подтверждена источником. Событие больше не требует обработки. */
    @Transactional
    public void inactive(Admission admission) {
        record(admission.event());
    }

    /** Учитывает только подтверждённый таймаут запущенного анализа. После третьего доставка завершена. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean timedOut(Admission admission) {
        Optional<AdmissionGuard> current = currentGuard(admission);
        if (current.isEmpty()) {
            return true;
        }
        Instant now = clock.instant();
        admissionRepo.incrementTimeouts(admission.submissionId(), now);
        if (current.get().getAnalysisTimeouts() + 1 < TIMEOUT_LIMIT) {
            return false;
        }
        admissionRepo.audit(
            "ANALYSIS_TIMED_OUT",
            "ADMISSION",
            admission.admissionId(),
            UUID.fromString(admission.event().getEventId()),
            admission.version(),
            now
        );
        record(admission.event());
        return true;
    }

    /** Записывает результат вместе с Inbox и аудитом, если допуск не отозван во время анализа. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void open(Admission admission, Analysis analysis) {
        if (currentGuard(admission).isEmpty() || !record(admission.event())) {
            return;
        }
        UUID caseId = UUID.randomUUID();
        Instant now = clock.instant();
        admissionRepo.open(
            caseId,
            admission.submissionId(),
            admission.taskId(),
            admission.admissionId(),
            admission.version(),
            admission.assetId(),
            snapshot(admission.task()),
            now,
            analysis.status(),
            analysis.count(),
            analysis.counterVersion(),
            trainingCandidates(admission.submissionId(), analysis)
        );
        admissionRepo.audit("CASE_OPENED", "REVIEW_CASE", caseId, UUID.fromString(admission.event().getEventId()), 1, now);
    }

    /** Только разрешённый успешный анализ даёт три измерения. */
    private Integer[] trainingCandidates(UUID submissionId, Analysis analysis) {
        if (analysis.candidateCounts().isEmpty() || trainingProperties.isEmpty()
            || !trainingProperties.get().submissions().contains(submissionId)) {
            return null;
        }
        return analysis.candidateCounts().toArray(Integer[]::new);
    }

    /** Под той же блокировкой отличает уже завершённый повтор и опоздавший ответ от актуального. */
    private Optional<AdmissionGuard> currentGuard(Admission admission) {
        ReviewEvent event = admission.event();
        AdmissionGuard guard = admissionRepo.lock(admission.submissionId(), digest(event.getData())).orElseThrow();
        if (processed(UUID.fromString(event.getEventId()), digest(event))) {
            return Optional.empty();
        }
        if (finished(admission, guard)) {
            record(event);
            return Optional.empty();
        }
        return Optional.of(guard);
    }

    /** Guard не удаляется, номер растёт строго при смене состояния или данных допуска. */
    private boolean finished(Admission admission, AdmissionGuard guard) {
        return admission.version() < guard.getHighestVersion() || guard.getAnalysisTimeouts() >= TIMEOUT_LIMIT
            || admissionRepo.hasCase(admission.submissionId(), admission.version());
    }

    /** Хранит цель числом как в HTTP v1. Стандартная JSON-запись int64 Protobuf была бы строкой. */
    private String snapshot(ReviewTaskSnapshot task) {
        ReviewTaskTarget target = task.getTarget();
        return objectMapper.writeValueAsString(Map.of(
            "schemaVersion", task.getSchemaVersion(),
            "exerciseId", task.getExerciseId(),
            "variationId", task.getVariationId(),
            "exerciseName", task.getExerciseName(),
            "variationName", task.getVariationName(),
            "description", task.getDescription(),
            "instructions", task.getInstructions(),
            "target", Map.of("metric", target.getMetric().name(), "unit", target.getUnit().name(), "value", target.getValue())
        ));
    }

    /** Подтверждает новый конверт ровно один раз, при конкуренции сравнивает сохранённые данные. */
    private boolean record(ReviewEvent event) {
        UUID id = UUID.fromString(event.getEventId());
        byte[] digest = digest(event);
        if (admissionRepo.record(CONSUMER, id, digest, clock.instant()) == 1) {
            return true;
        }
        processed(id, digest);
        return false;
    }

    /** Сохраняет карантин для изменённого повтора, не затирая исходный Inbox. */
    private boolean processed(UUID eventId, byte[] digest) {
        Optional<Boolean> match = admissionRepo.matches(CONSUMER, eventId, digest);
        if (match.isPresent() && !match.get()) {
            quarantine(eventId, digest, "ID_CONFLICT");
        }
        return match.isPresent();
    }

    /** Событие с постоянной ошибкой подтверждается только после фиксации карантина. */
    private void reject(ReviewEvent event, String reason) {
        if (record(event)) {
            quarantine(UUID.fromString(event.getEventId()), digest(event), reason);
        }
    }

    /** Оповещает о новом конфликте без сохранения снимка или других полей непроверенного события. */
    private void quarantine(UUID eventId, byte[] digest, String reason) {
        String consumer = "quarantine:" + reason + ":" + HexFormat.of().formatHex(digest);
        if (admissionRepo.record(consumer, eventId, digest, clock.instant()) == 1) {
            log.error("Admission event quarantined, event_id={}, reason={}", eventId, reason);
        }
    }

    /** Для Inbox берёт весь конверт, для бизнес-ключа версии только данные без ID события. */
    private static byte[] digest(MessageLite message) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(message.toByteArray());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
