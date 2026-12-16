package io.github.returnaction.fitness.moderation.admission.service;

import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsRequest;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryStatus;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import io.github.returnaction.fitness.moderation.admission.dto.Admission;
import io.github.returnaction.fitness.moderation.admission.dto.Analysis;
import io.github.returnaction.fitness.moderation.shared.grpc.ReviewClients;
import io.grpc.StatusRuntimeException;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** Координирует обработку одного события. Сеть не удерживает транзакцию или блокировку отправки. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdmissionService {

    private final AdmissionTransactions admissionTransactions;
    private final ReviewClients reviewClients;
    // В LOCAL один экземпляр. Новый канал с исправленными правами создаётся при перезапуске.
    private volatile boolean analysisPaused;

    /** Возвращает подтверждение только после фиксации результата, при сбое оставляет событие в Challenge. */
    public DeliveryStatus deliver(ReviewEvent event) {
        Optional<Admission> prepared = admissionTransactions.prepare(event);
        if (prepared.isEmpty()) {
            return DeliveryStatus.ACCEPTED;
        }
        Admission admission = prepared.get();
        Analysis analysis;
        if (Admission.supported(admission.task())) {
            if (analysisPaused) {
                return DeliveryStatus.RETRY;
            }
            // До чтения файла Video Proof сам сверяет допуск в Challenge.
            Optional<Analysis> result;
            try {
                result = Analysis.read(reviewClients.count(request(admission)));
            } catch (StatusRuntimeException failure) {
                return handleAnalysisFailure(admission, failure);
            }
            if (result.isEmpty()) {
                return DeliveryStatus.RETRY;
            }
            analysis = result.get();
        } else {
            analysis = new Analysis(null, List.of(), null);
        }

        // После долгого анализа подтверждаем актуальность версии перед созданием карточки.
        if (reviewClients.active(admission.admissionId(), admission.version(), admission.submissionId(), admission.taskId())) {
            admissionTransactions.open(admission, analysis);
        } else {
            admissionTransactions.inactive(admission);
        }
        return DeliveryStatus.ACCEPTED;
    }

    /** Только ABORTED от CountPushUps учитывается как истёкший лимит запущенного подсчёта. */
    private DeliveryStatus handleAnalysisFailure(Admission admission, StatusRuntimeException failure) {
        return switch (failure.getStatus().getCode()) {
            case FAILED_PRECONDITION -> {
                admissionTransactions.inactive(admission);
                yield DeliveryStatus.ACCEPTED;
            }
            case ABORTED -> admissionTransactions.timedOut(admission) ? DeliveryStatus.ACCEPTED : DeliveryStatus.RETRY;
            case PERMISSION_DENIED -> {
                analysisPaused = true;
                log.error("Analysis permission denied, restore access and restart Moderation, event_id={}",
                    admission.event().getEventId());
                yield DeliveryStatus.RETRY;
            }
            default -> DeliveryStatus.RETRY;
        };
    }

    /** Связывает запрос подсчёта с единственным поколением файла и версией допуска. */
    private static CountPushUpsRequest request(Admission admission) {
        return CountPushUpsRequest.newBuilder()
            .setSubmissionId(admission.submissionId().toString())
            .setAssetId(admission.assetId().toString())
            .setAssetGeneration(admission.event().getData().getProofReviewAdmitted().getAssetGeneration())
            .setAdmissionId(admission.admissionId().toString())
            .setAdmissionVersion(admission.version())
            .build();
    }
}
