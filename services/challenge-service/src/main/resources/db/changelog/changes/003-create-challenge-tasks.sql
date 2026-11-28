CREATE TABLE challenge_tasks
(
  id                UUID PRIMARY KEY,
  challenge_day_id  UUID        NOT NULL REFERENCES challenge_days (id) ON DELETE RESTRICT,
  position          SMALLINT    NOT NULL,
  CHECK ( position BETWEEN 1 AND 10),
  exercise_id       SMALLINT    NOT NULL CHECK (exercise_id > 0),
  variation_id      SMALLiNT    NOT NULL CHECK (variation_id > 0),
  target_value      BIGINT      NOT NULL CHECK (target_value > 0),
  target_snapshot   JSONB       NOT NULL,
  exercise_snapshot JSONB       NOT NULL,
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),

  CONSTRAINT challenge_tasks_unique_position UNIQUE (challenge_day_id, position)
);

CREATE FUNCTION reject_challenge_task_mutation()
  RETURNS trigger
  LANGUAGE plpgsql
AS 'BEGIN RAISE EXCEPTION ''challenge_tasks is append-only''; END;';

CREATE TRIGGER challenge_tasks_append_only
  BEFORE UPDATE OR DELETE ON challenge_tasks
  FOR EACH ROW
EXECUTE FUNCTION reject_challenge_task_mutation();

COMMENT ON TABLE challenge_tasks IS 'Задания опубликованной программы. Одна строка хранит упражнение и цель одного задания на конкретный день.';
COMMENT ON COLUMN challenge_tasks.id IS 'Идентификатор задания, назначенный сервисом Challenge.';
COMMENT ON COLUMN challenge_tasks.challenge_day_id IS 'День программы, которому принадлежит задание. День с заданиями удалить нельзя.';
COMMENT ON COLUMN challenge_tasks.position IS 'Порядок задания внутри дня, от 1 до 10.';
COMMENT ON COLUMN challenge_tasks.exercise_id IS 'Идентификатор упражнения в Exercise Catalog.';
COMMENT ON COLUMN challenge_tasks.variation_id IS 'Идентификатор выбранного варианта этого упражнения в Exercise Catalog.';
COMMENT ON COLUMN challenge_tasks.target_value IS 'Цель задания в повторениях или секундах в зависимости от метрики упражнения.';
COMMENT ON COLUMN challenge_tasks.target_snapshot IS 'Метрика, значение цели и единица измерения на момент публикации, например REPETITIONS, 10, REP.';
COMMENT ON COLUMN challenge_tasks.exercise_snapshot IS 'ID и названия упражнения и варианта, описание и инструкция варианта на момент публикации.';
COMMENT ON COLUMN challenge_tasks.created_at IS 'Время создания записи задания при публикации программы.';
COMMENT ON COLUMN challenge_tasks.updated_at IS 'Заполняется при вставке. Триггер запрещает дальнейшие изменения строки.';
