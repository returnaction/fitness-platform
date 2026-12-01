package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.catalog.ExerciseCatalogClient;
import io.github.returnaction.fitness.challenge.publication.catalog.ExerciseCatalogResponse;
import io.github.returnaction.fitness.challenge.publication.catalog.InvalidTaskField;
import io.github.returnaction.fitness.challenge.publication.catalog.TaskSnapshot;
import io.github.returnaction.fitness.challenge.publication.catalog.TaskSnapshotFactory;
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

        List<List<TaskSnapshot>> snapshots = new ArrayList<>();
        for (int dayIndex = 0; dayIndex < request.days().size(); dayIndex++) {
            snapshots.add(collectDaySnapshots(catalog, request.days().get(dayIndex), dayIndex));
        }
        return new PublicationPayload(1, request, snapshots);
    }

    private List<TaskSnapshot> collectDaySnapshots(ExerciseCatalogResponse catalog, CreateChallengeRequest.Day day,
                                                   int dayIndex) {
        List<TaskSnapshot> snapshots = new ArrayList<>();
        for (int taskIndex = 0; taskIndex < day.tasks().size(); taskIndex++) {
            CreateChallengeRequest.Task task = day.tasks().get(taskIndex);
            try {
                snapshots.add(snapshotFactory.create(catalog, task.exerciseId(), task.variationId(),
                    task.metric(), task.targetValue()));
            } catch (InvalidTaskField exception) {
                String path = "days[%d].tasks[%d].%s".formatted(dayIndex, taskIndex, exception.getField());
                throw new InvalidProgramException(path, exception.getCode());
            }
        }
        return snapshots;
    }
}
