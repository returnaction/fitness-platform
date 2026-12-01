package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogClient;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogResponse;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidProgramException;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidTaskField;
import io.github.returnaction.fitness.challenge.publication.validation.ChallengeProgramValidator;
import io.github.returnaction.fitness.challenge.publication.snapshot.TaskSnapshot;
import io.github.returnaction.fitness.challenge.publication.snapshot.TaskSnapshotFactory;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Готовит программу к сохранению: проверяет заявку автора и дополняет каждое задание данными из Catalog.
 */
@Service
@RequiredArgsConstructor
public class PublicationPreparationService {

    private final ChallengeProgramValidator validator;
    private final ExerciseCatalogClient catalogClient;
    private final TaskSnapshotFactory snapshotFactory;

    /**
     * Готовит данные для первой записи заявки.
     *
     * <ol>
     *   <li>Проверяет правила новой программы, включая время старта.</li>
     *   <li>Один раз читает Catalog от имени автора и по этому ответу собирает снимки заданий всех
     *       дней.</li>
     *   <li>Возвращает программу со снимками. Их сохранит вызывающий сервис перед обращением к
     *       Coins.</li>
     * </ol>
     */
    public PublicationPayload validateProgramAndCollectSnapshots(CreateChallengeRequest request, String token) {
        validator.validateNew(request);
        ExerciseCatalogResponse catalog = catalogClient.getCatalog(token);

        List<List<TaskSnapshot>> snapshots = new ArrayList<>();
        for (int dayIndex = 0; dayIndex < request.days().size(); dayIndex++) {
            snapshots.add(collectDaySnapshots(catalog, request.days().get(dayIndex), dayIndex));
        }
        return new PublicationPayload(1, request, snapshots);
    }

    /**
     * Собирает снимки заданий одного дня в исходном порядке. При ошибке указывает точное поле, например
     * {@code days[0].tasks[1].metric}.
     */
    private List<TaskSnapshot> collectDaySnapshots(ExerciseCatalogResponse catalog,
                                                   CreateChallengeRequest.Day day,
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
