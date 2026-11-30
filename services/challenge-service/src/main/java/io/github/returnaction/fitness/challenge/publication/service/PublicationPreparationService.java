package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.catalog.*;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidProgramException;
import io.github.returnaction.fitness.challenge.publication.validation.ChallengeProgramValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PublicationPreparationService {
    private final ChallengeProgramValidator validator;
    private final ExerciseCatalogClient catalogClient;
    private final TaskSnapshotFactory snapshotFactory;
    private final PublicationRequestFingerprint fingerprint;
    private final PublicationTransactionService transactions;
    private final ObjectMapper mapper;

    public PublicationTransactionService.Prepared prepare(UUID creator, UUID key, CreateChallengeRequest request, String token) {
        validator.validateNew(request);
        var catalog = catalogClient.getCatalog(token);
        var snapshots = new ArrayList<List<TaskSnapshot>>();
        for (var day : request.days()) {
            var tasks = new ArrayList<TaskSnapshot>();
            for (var task : day.tasks()) {
                try {
                    tasks.add(snapshotFactory.create(catalog, task.exerciseId(), task.variationId(), task.metric(), task.targetValue()));
                } catch (InvalidTaskField exception) {
                    var path = "days[%d].tasks[%d].%s".formatted(snapshots.size(), tasks.size(), exception.getField());
                    throw new InvalidProgramException(path, exception.getCode());
                }
            }
            snapshots.add(tasks);
        }
        var payload = new PublicationPayload(1, request, snapshots);
        return transactions.prepare(creator, key, fingerprint.calculate(request), mapper.writeValueAsString(payload));
    }
}
