package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.catalog.*;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidProgramException;
import io.github.returnaction.fitness.challenge.publication.validation.ChallengeProgramValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
public class PublicationPreparationService {

    private final ChallengeProgramValidator validator;
    private final ExerciseCatalogClient catalogClient;
    private final TaskSnapshotFactory snapshotFactory;

    public PublicationPayload validateProgramAndCollectSnapshots(CreateChallengeRequest request, String token) {

        validator.validateNew(request);

        ExerciseCatalogResponse catalog = catalogClient.getCatalog(token);

        ArrayList<List<TaskSnapshot>> snapshots = new ArrayList<>();
        for (CreateChallengeRequest.Day day : request.days()) {
            ArrayList<TaskSnapshot> tasks = new ArrayList<>();
            for (CreateChallengeRequest.Task task : day.tasks()) {
                try {
                    TaskSnapshot taskSnapshot = snapshotFactory.create(catalog, task.exerciseId(), task.variationId(), task.metric(), task.targetValue());
                    tasks.add(taskSnapshot);
                } catch (InvalidTaskField exception) {
                    String path = "days[%d].tasks[%d].%s".formatted(snapshots.size(), tasks.size(), exception.getField());
                    throw new InvalidProgramException(path, exception.getCode());
                }
            }
            snapshots.add(tasks);
        }
        return new PublicationPayload(1, request, snapshots);
    }
}
