package io.github.returnaction.fitness.exercisecatalog.catalog.controller;

import io.github.returnaction.fitness.exercisecatalog.catalog.dto.ExerciseCatalogResponse;
import io.github.returnaction.fitness.exercisecatalog.catalog.service.ExerciseCatalogService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/exercise-catalog")
@RequiredArgsConstructor
public class ExerciseCatalogController {

    private final ExerciseCatalogService exerciseCatalogService;

    /** Возвращает активный каталог с упражнениями и вариантами выполнения. */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ExerciseCatalogResponse getExerciseCatalog() {
        return exerciseCatalogService.getExercises();
    }
}
