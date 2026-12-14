package io.github.returnaction.fitness.exercisecatalog.catalog.service;

import io.github.returnaction.fitness.exercisecatalog.catalog.dto.ExerciseCatalogResponse;
import io.github.returnaction.fitness.exercisecatalog.catalog.dto.ExerciseCatalogResponse.Category;
import io.github.returnaction.fitness.exercisecatalog.catalog.dto.ExerciseCatalogResponse.Exercise;
import io.github.returnaction.fitness.exercisecatalog.catalog.dto.ExerciseCatalogResponse.Variation;
import io.github.returnaction.fitness.exercisecatalog.catalog.entity.CatalogCategoryEntity;
import io.github.returnaction.fitness.exercisecatalog.catalog.entity.CatalogExerciseEntity;
import io.github.returnaction.fitness.exercisecatalog.catalog.entity.CatalogVariationEntity;
import io.github.returnaction.fitness.exercisecatalog.catalog.mapper.ExerciseCatalogMapper;
import io.github.returnaction.fitness.exercisecatalog.catalog.repository.CatalogCategoryRepository;
import io.github.returnaction.fitness.exercisecatalog.catalog.repository.CatalogExerciseRepository;
import io.github.returnaction.fitness.exercisecatalog.catalog.repository.CatalogVariationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** Собирает доступные упражнения и их варианты по категориям. */
@Service
@RequiredArgsConstructor
public class ExerciseCatalogService {

    private final CatalogCategoryRepository catalogCategoryRepo;
    private final CatalogExerciseRepository catalogExerciseRepo;
    private final CatalogVariationRepository catalogVariationRepo;
    private final ExerciseCatalogMapper exerciseCatalogMapper;

    /** Читает три уровня каталога из одного снимка БД и сохраняет категории без упражнений. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ExerciseCatalogResponse getExercises() {
        List<CatalogCategoryEntity> categories = catalogCategoryRepo.findAllByActiveTrueOrderBySortOrderAscIdAsc();
        List<CatalogExerciseEntity> exercises = catalogExerciseRepo.findAllByActiveTrueOrderBySortOrderAscIdAsc();
        List<CatalogVariationEntity> variations = catalogVariationRepo.findAllByActiveTrueOrderBySortOrderAscIdAsc();

        Map<Short, List<CatalogVariationEntity>> variationsByExercise = groupVariationsByExercise(variations);
        Map<Short, List<Exercise>> exercisesByCategory = groupExercisesByCategory(exercises, variationsByExercise);

        List<Category> responseCategories = categories.stream()
            .map(category -> exerciseCatalogMapper.toCategory(
                category, exercisesByCategory.getOrDefault(category.getId(), List.of())))
            .toList();
        return new ExerciseCatalogResponse(responseCategories);
    }

    /** Группирует активные варианты в порядке, заданном в каталоге. */
    private Map<Short, List<CatalogVariationEntity>> groupVariationsByExercise(List<CatalogVariationEntity> variations) {
        return variations.stream()
            .collect(Collectors.groupingBy(variation -> variation.getExercise().getId()));
    }

    /** Включает в категорию только упражнения с активным вариантом STANDARD. */
    private Map<Short, List<Exercise>> groupExercisesByCategory(
        List<CatalogExerciseEntity> exercises,
        Map<Short, List<CatalogVariationEntity>> variationsByExercise
    ) {
        Map<Short, List<Exercise>> exercisesByCategory = new HashMap<>();
        for (CatalogExerciseEntity exercise : exercises) {
            List<CatalogVariationEntity> variations = variationsByExercise.getOrDefault(exercise.getId(), List.of());
            Optional<Short> defaultVariationId = variations.stream()
                .filter(variation -> "STANDARD".equals(variation.getCode()))
                .map(CatalogVariationEntity::getId)
                .findFirst();
            if (defaultVariationId.isEmpty()) {
                continue;
            }

            List<Variation> options = variations.stream().map(exerciseCatalogMapper::toVariation).toList();
            Exercise response = exerciseCatalogMapper.toExercise(exercise, defaultVariationId.get(), options);
            exercisesByCategory.computeIfAbsent(exercise.getCategory().getId(), id -> new ArrayList<>())
                .add(response);
        }
        return exercisesByCategory;
    }
}
