package io.github.returnaction.fitness.challenge.publication.client.catalog;

import io.github.returnaction.fitness.challenge.publication.exception.CatalogForbiddenException;
import io.github.returnaction.fitness.challenge.publication.exception.CatalogUnauthenticatedException;
import io.github.returnaction.fitness.challenge.publication.exception.CatalogUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Получает каталог упражнений из Exercise Catalog.
 */
@Component
public class ExerciseCatalogClient {

    private final RestClient restClient;

    /**
     * Настраивает HTTP-клиент для адреса Catalog из конфигурации Challenge.
     */
    public ExerciseCatalogClient(@Value("${challenge.catalog.base-url}") String baseUrl) {
        this.restClient = RestClient.builder()
            .baseUrl(baseUrl).build();
    }

    /**
     * Загружает упражнения для всей программы одним запросом.
     *
     * <ol>
     *   <li>Посылает GET в Catalog с токеном автора.</li>
     *   <li>Читает категории, упражнения и варианты из ответа. Пустой ответ считает недоступностью
     *       каталога.</li>
     *   <li>Передаёт отказ в авторизации, запрет доступа и временную недоступность как отдельные
     *       ошибки.</li>
     * </ol>
     */
    public ExerciseCatalogResponse getCatalog(String accessToken) {

        try {
            ExerciseCatalogResponse response = restClient.get()
                .uri("/api/v1/exercise-catalog")
                .headers(headers -> headers.setBearerAuth(accessToken))
                .retrieve()
                .body(ExerciseCatalogResponse.class);

            if (response == null) {
                throw new CatalogUnavailableException();
            }

            return response;
        } catch (HttpClientErrorException.Unauthorized exception) {
            throw new CatalogUnauthenticatedException();
        } catch (HttpClientErrorException.Forbidden exception) {
            throw new CatalogForbiddenException();
        } catch (ResourceAccessException | HttpServerErrorException exception) {
            throw new CatalogUnavailableException();
        }

    }
}
