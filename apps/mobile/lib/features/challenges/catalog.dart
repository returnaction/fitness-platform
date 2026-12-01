typedef Json = Map<String, dynamic>;

class ExerciseCatalog {
  ExerciseCatalog(Json json)
    : categories = [
        for (final item in json['categories'] as List)
          CatalogCategory(item as Json),
      ];
  final List<CatalogCategory> categories;

  CatalogExercise? exercise(int id) {
    for (final category in categories) {
      for (final exercise in category.exercises) {
        if (exercise.id == id) return exercise;
      }
    }
    return null;
  }
}

class CatalogCategory {
  CatalogCategory(Json json)
    : name = json['name'] as String,
      exercises = [
        for (final item in json['exercises'] as List)
          CatalogExercise(item as Json),
      ];
  final String name;
  final List<CatalogExercise> exercises;
}

class CatalogExercise {
  CatalogExercise(Json json)
    : id = json['id'] as int,
      name = json['name'] as String,
      description = json['description'] as String,
      metric = json['metric'] as String,
      defaultId = json['defaultVariationId'] as int,
      variations = [
        for (final item in json['variations'] as List)
          CatalogVariation(item as Json),
      ];
  final int id, defaultId;
  final String name, description, metric;
  final List<CatalogVariation> variations;
  String get unit => metric == 'DURATION' ? 'seconds' : 'reps';
}

class CatalogVariation {
  CatalogVariation(Json json)
    : id = json['id'] as int,
      name = json['name'] as String,
      description = json['description'] as String,
      instructions = json['instructions'] as String,
      min = json['minTarget'] as int,
      max = json['maxTarget'] as int,
      step = json['targetStep'] as int;
  final int id, min, max, step;
  final String name, description, instructions;
  int get firstTarget => min + (step - min % step) % step;
  int get lastTarget => max - max % step;

  bool accepts(int value) =>
      value > 0 &&
      value >= min &&
      value <= max &&
      step > 0 &&
      value % step == 0;
}
