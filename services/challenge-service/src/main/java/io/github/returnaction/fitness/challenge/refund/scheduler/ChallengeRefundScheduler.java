package io.github.returnaction.fitness.challenge.refund.scheduler;

import io.github.returnaction.fitness.challenge.program.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidCoinsResponseException;
import io.github.returnaction.fitness.challenge.refund.dto.RefundForProcessing;
import io.github.returnaction.fitness.challenge.refund.service.RefundClaimService;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Возвращает через Coins ставки участников отменённых турниров. Работает на каждом экземпляре Challenge. */
@Component
@RequiredArgsConstructor
@Slf4j
public class ChallengeRefundScheduler {
    private final RefundClaimService refundClaimService;
    private final ChallengeParticipantRepository challengeParticipantRepo;
    private final CoinReservationClient coinReservationClient;
    private final Clock clock;

    /** За один запуск обрабатывает одну порцию ставок. У каждой ставки свой срок повтора. */
    @Scheduled(cron = "${challenge.refunds.cron}")
    public void processRefunds() {
        for (RefundForProcessing refund : refundClaimService.takeRefundsForProcessing()) {
            try {
                refundStake(refund);
            } catch (RuntimeException failure) {
                log.error("Не удалось обработать возврат ставки. Операция={}, ошибка={}",
                    refund.refundOperationId(), failure.getClass().getSimpleName());
            }
        }
    }

    /** Просит Coins вернуть ставку и сохраняет подтверждение возврата. */
    private void refundStake(RefundForProcessing refund) {
        try {
            coinReservationClient.release(refund.refundOperationId(), refund.holdId(), refund.challengeId(), ReleaseReason.CHALLENGE_CANCELLED);
        } catch (InvalidCoinsResponseException invalid) {
            log.warn("Coins не подтвердил возврат ставки. Операция={}, причина=invalid_coins_response",
                refund.refundOperationId());
            return;
        } catch (StatusRuntimeException failure) {
            Status status = failure.getStatus();
            String reason = CoinReservationClient.permanentErrorCode(status);
            log.warn("Возврат ставки будет повторён. Операция={}, причина={}",
                refund.refundOperationId(), reason == null ? status.getCode().name() : reason);
            return;
        }
        challengeParticipantRepo.confirmRefund(refund.participantId(), refund.refundOperationId(), refund.version(), clock.instant());
    }
}
