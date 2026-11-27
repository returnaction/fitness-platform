-- Дни программы челленджа. При публикации Challenge создаёт по одной строке на каждый день программы.
CREATE TABLE challenge_days
(
  -- Идентификатор дня. Задания этого дня ссылаются на него.
  id           UUID PRIMARY KEY,
  -- Челлендж, которому принадлежит день. Пока у челленджа есть дни, удалить его нельзя.
  challenge_id UUID        NOT NULL REFERENCES challenges (id) ON DELETE RESTRICT,
  -- Порядковый номер дня внутри программы. Отсчёт начинается с 1, максимальный номер — 30.
  day_number   SMALLINT    NOT NULL CHECK (day_number BETWEEN 1 AND 30),
  -- Момент, с которого доступны задания дня. При публикации может оставаться NULL.
  opens_at     TIMESTAMPTZ NULL,
  -- Срок выполнения заданий дня. Остаётся NULL, пока срок не назначен.
  deadline_at  TIMESTAMPTZ NULL,
  -- Время создания записи о дне. PostgreSQL заполняет его при вставке.
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  -- Время последнего изменения записи. При вставке его задаёт PostgreSQL, при обновлении — Challenge.
  updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),

  -- Внутри одного челленджа номер дня уникален. В другом челлендже нумерация начинается заново.
  CONSTRAINT challenge_days_unique_day UNIQUE (challenge_id, day_number),
  -- Когда обе границы дня заданы, срок выполнения должен быть позже открытия дня.
  CONSTRAINT challenge_days_valid_interval CHECK (deadline_at > opens_at)
);

COMMENT ON TABLE challenge_days IS 'Дни программы челленджа. При публикации Challenge создаёт по одной строке на каждый день программы.';
COMMENT ON COLUMN challenge_days.id IS 'Идентификатор дня. Задания этого дня ссылаются на него.';
COMMENT ON COLUMN challenge_days.challenge_id IS 'Челлендж, которому принадлежит день. Пока у челленджа есть дни, удалить его нельзя.';
COMMENT ON COLUMN challenge_days.day_number IS 'Порядковый номер дня внутри программы. Отсчёт начинается с 1, максимальный номер — 30.';
COMMENT ON COLUMN challenge_days.opens_at IS 'Момент, с которого доступны задания дня. При публикации может оставаться NULL.';
COMMENT ON COLUMN challenge_days.deadline_at IS 'Срок выполнения заданий дня. Остаётся NULL, пока срок не назначен.';
COMMENT ON COLUMN challenge_days.created_at IS 'Время создания записи о дне. PostgreSQL заполняет его при вставке.';
COMMENT ON COLUMN challenge_days.updated_at IS 'Время последнего изменения записи. При вставке его задаёт PostgreSQL, при обновлении — Challenge.';
