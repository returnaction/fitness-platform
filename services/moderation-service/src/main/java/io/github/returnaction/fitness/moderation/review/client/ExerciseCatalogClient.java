package io.github.returnaction.fitness.moderation.review.client;

import io.github.returnaction.fitness.moderation.review.dto.Assessment;
import io.github.returnaction.fitness.moderation.review.exception.ReviewException;
import io.github.returnaction.fitness.moderation.shared.grpc.ReviewProperties;
import java.net.http.HttpClient;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/** Сверяет справочные ID наблюдения с текущим каталогом за один запрос. */
@Component
public class ExerciseCatalogClient {
    private final RestClient restClient;

    /** Ограничивает ожидание соединения и ответа. */
    public ExerciseCatalogClient(ReviewProperties reviewProperties) {
        ReviewProperties.Catalog catalog = reviewProperties.catalog();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
            HttpClient.newBuilder().connectTimeout(catalog.timeout()).build());
        factory.setReadTimeout(catalog.timeout());
        restClient = RestClient.builder().baseUrl(catalog.baseUrl()).requestFactory(factory).build();
    }

    /** Указанный вариант должен принадлежать упражнению, единица — его метрике. */
    public void validate(Assessment assessment, String authorization) {
        JsonNode catalog;
        try {
            catalog = restClient.get().uri("/api/v1/exercise-catalog")
                .header(HttpHeaders.AUTHORIZATION, authorization).retrieve().body(JsonNode.class);
        } catch (HttpClientErrorException.Unauthorized denied) {
            throw new BadCredentialsException("Catalog authentication failed");
        } catch (HttpClientErrorException.Forbidden denied) {
            throw new AccessDeniedException("Catalog access denied");
        } catch (RestClientException unavailable) {
            throw new ReviewException("dependency_unavailable");
        }
        if (catalog == null || !catalog.path("categories").isArray()) {
            throw new ReviewException("dependency_unavailable");
        }
        for (JsonNode category : catalog.get("categories")) {
            for (JsonNode exercise : category.path("exercises")) {
                if (exercise.path("id").asInt() == assessment.exerciseId()) {
                    validateExercise(assessment, exercise);
                    return;
                }
            }
        }
        throw new ReviewException("validation_error");
    }

    /** Целевая величина и диапазон задания не ограничивают наблюдение модератора. */
    private static void validateExercise(Assessment observation, JsonNode exercise) {
        String unit = switch (exercise.path("metric").asString()) {
            case "REPETITIONS" -> "REP";
            case "DURATION" -> "SECOND";
            default -> throw new ReviewException("dependency_unavailable");
        };
        if (observation.unit() != null && !unit.equals(observation.unit())) {
            throw new ReviewException("validation_error");
        }
        if (observation.variationId() != null && exercise.path("variations").values().stream()
                .noneMatch(variation -> variation.path("id").asInt() == observation.variationId())) {
            throw new ReviewException("validation_error");
        }
    }
}
