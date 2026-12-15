package io.github.returnaction.fitness.videoproof.capture.service;

import io.github.returnaction.fitness.videoproof.capture.dto.CompletePromptResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.FinalPromptResponse;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Проверяет подпись конкретной подсказки до получения блокировок. */
@Service
@RequiredArgsConstructor
public class CapturePromptService {
    private final CaptureAccess access;
    private final CapturePromptTransactions transactions;

    public CompletePromptResponse completeInitialPrompt(UUID userId, UUID attemptId, UUID promptId, String signature) {
        AttemptRow verified = access.verifyComplete(userId, attemptId, promptId, signature);
        return transactions.complete(userId, verified, promptId);
    }

    /** Выдаёт финальное действие только по подписанному запросу игрока. */
    public FinalPromptResponse issueFinalPrompt(UUID userId, UUID attemptId, String signature) {
        AttemptRow verified = access.verifyFinalPrompt(userId, attemptId, signature);
        return transactions.issueFinal(userId, verified);
    }
}
