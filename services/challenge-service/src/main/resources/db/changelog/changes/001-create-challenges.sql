CREATE TABLE challenges
(
  id                         UUID PRIMARY KEY,
  creator_user_id            UUID         NOT NULL,
  title                      VARCHAR(100) NOT NULL CHECK (title ~ '[^[:space:]]'),
  description                VARCHAR(200),
  mode                       VARCHAR(32)  NOT NULL CHECK (mode IN ('HEAD_TO_HEAD', 'GROUP')),
  status                     VARCHAR(32)  NOT NULL DEFAULT 'OPEN'
    CHECK (status IN ('OPEN', 'ACTIVE', 'AWAITING_RESULTS', 'FINISHED', 'CANCELLED')),
  cancellation_reason        VARCHAR(64)
    CHECK (cancellation_reason IS NULL OR (status = 'CANCELLED' AND cancellation_reason = 'INSUFFICIENT_PARTICIPANTS')),
  visibility                 VARCHAR(32)  NOT NULL DEFAULT 'PUBLIC' CHECK (visibility = 'PUBLIC'),
  stake_amount               BIGINT       NOT NULL CHECK (stake_amount > 0),
  min_participants           INTEGER      NOT NULL CHECK (min_participants >= 2),
  max_participants           INTEGER CHECK (max_participants >= min_participants),
  duration_days              SMALLINT     NOT NULL CHECK (duration_days between 1 and 30),
  start_mode                 VARCHAR(32)  NOT NULL CHECK (start_mode IN ('WHEN_FULL', 'AT_SCHEDULE')),
  scheduled_start_at         TIMESTAMPTZ,
  started_at                 TIMESTAMPTZ,
  extension_max_count        INTEGER      NOT NULL CHECK (extension_max_count = 0),
  extension_count            INTEGER      NOT NULL DEFAULT 0 CHECK (extension_count = 0),
  extension_interval_seconds BIGINT CHECK (extension_interval_seconds IS NULL),
  next_join_sequence         BIGINT       NOT NULL DEFAULT 1 CHECK (next_join_sequence > 0),
  version                    BIGINT       NOT NULL DEFAULT 0 CHECK (version >= 0),
  created_at                 timestamptz  NOT NULL DEFAULT now(),
  updated_at                 timestamptz  NOT NULL DEFAULT now(),

  CONSTRAINT challenges_duel_size CHECK (
    mode <> 'HEAD_TO_HEAD'
      OR (min_participants = 2 AND max_participants IS NOT NULL AND max_participants = 2)
    ),
  CONSTRAINT challenges_start_conditions CHECK (
    (start_mode = 'WHEN_FULL' AND max_participants IS NOT NULL AND scheduled_start_at IS NULL)
      OR
    (start_mode = 'AT_SCHEDULE' AND scheduled_start_at IS NOT NULL)
    )
);

COMMENT ON TABLE challenges IS 'Опубликованные челленджи. Каждая строка хранит условия и текущее состояние одного челленджа. Challenge создаёт строку после подтверждения резерва ставки автора в Coins.';
COMMENT ON COLUMN challenges.id IS 'Идентификатор челленджа. Сервер выделяет его при создании операции публикации.';
COMMENT ON COLUMN challenges.creator_user_id IS 'Идентификатор автора из проверенного контекста пользователя.';
COMMENT ON COLUMN challenges.title IS 'Название для участников. Должно содержать хотя бы один непробельный символ.';
COMMENT ON COLUMN challenges.description IS 'Необязательное описание программы для участников.';
COMMENT ON COLUMN challenges.mode IS 'Формат соревнования: дуэль (HEAD_TO_HEAD) или группа (GROUP).';
COMMENT ON COLUMN challenges.status IS 'Стадия жизненного цикла. Публикация открывает набор участников (OPEN). Далее возможны ACTIVE (идёт), AWAITING_RESULTS (ожидает результатов), FINISHED или CANCELLED.';
COMMENT ON COLUMN challenges.visibility IS 'Видимость опубликованного челленджа. В спецификации 021 доступна только публичная публикация.';
COMMENT ON COLUMN challenges.cancellation_reason IS 'Причина отмены. При недоборе указывается INSUFFICIENT_PARTICIPANTS. При неизвестной причине остаётся NULL.';
COMMENT ON COLUMN challenges.stake_amount IS 'Ставка одного участника в монетах. При публикации Coins резервирует эту сумму у автора.';
COMMENT ON COLUMN challenges.min_participants IS 'Минимальное число участников для старта, включая автора.';
COMMENT ON COLUMN challenges.max_participants IS 'Число мест, включая место автора. NULL означает отсутствие верхнего предела.';
COMMENT ON COLUMN challenges.duration_days IS 'Число последовательных дней в программе, от 1 до 30.';
COMMENT ON COLUMN challenges.start_mode IS 'Условие старта: заполнение всех мест (WHEN_FULL) или назначенное время (AT_SCHEDULE).';
COMMENT ON COLUMN challenges.scheduled_start_at IS 'Назначенное время старта по расписанию. При старте по заполнению остаётся NULL.';
COMMENT ON COLUMN challenges.started_at IS 'Фактическое время старта. При публикации челлендж ещё ожидает старта, поэтому значение NULL.';
COMMENT ON COLUMN challenges.extension_max_count IS 'Сколько переносов старта допускают условия челленджа. В спецификации 021 переносы отключены.';
COMMENT ON COLUMN challenges.extension_count IS 'Сколько раз старт уже переносили. Для челленджей по спецификации 021 всегда 0.';
COMMENT ON COLUMN challenges.extension_interval_seconds IS 'Длительность одного переноса в секундах. При отключённых переносах остаётся NULL.';
COMMENT ON COLUMN challenges.next_join_sequence IS 'Следующий порядковый номер для участника. Автор получает номер 1, после публикации счётчик равен 2.';
COMMENT ON COLUMN challenges.version IS 'Версия строки для проверки конкурентных изменений. Начальное значение — 0.';
COMMENT ON COLUMN challenges.created_at IS 'Время создания записи. PostgreSQL заполняет его при вставке.';
COMMENT ON COLUMN challenges.updated_at IS 'Время последнего изменения. При вставке его задаёт PostgreSQL, при обновлении — Challenge.';
