-- Общий маршрут чтения операций различает публикацию и вступление по ID.
-- Публикация 021 выдаёт UUIDv4. UUID с меткой версии 8 отведены для вступления.
ALTER TABLE challenge_creation_operations
  ADD CONSTRAINT challenge_creation_operations_id_namespace
    CHECK (substr(id::text, 15, 1) <> '8');

CREATE TABLE challenge_join_operations
(
  id                   UUID        PRIMARY KEY DEFAULT overlay(gen_random_uuid()::text placing '8' from 15 for 1)::uuid,
  user_id              UUID        NOT NULL,
  challenge_id         UUID        NOT NULL REFERENCES challenges (id) ON DELETE RESTRICT,
  idempotency_key      UUID        NOT NULL,
  amount               BIGINT      NOT NULL CHECK (amount > 0),
  status               VARCHAR(32) NOT NULL DEFAULT 'PENDING_RESERVE'
    CHECK (status IN ('PENDING_RESERVE', 'RESERVED', 'CONFIRMED', 'RELEASING', 'FAILED')),
  hold_id              UUID        UNIQUE,
  release_operation_id UUID        UNIQUE,
  failure_code         VARCHAR,
  next_attempt_at      TIMESTAMPTZ,
  created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at           TIMESTAMPTZ NOT NULL DEFAULT now(),

  CONSTRAINT challenge_join_operations_id_namespace CHECK (substr(id::text, 15, 1) = '8'),
  CONSTRAINT challenge_join_operations_unique_player_key UNIQUE (user_id, idempotency_key),
  CONSTRAINT challenge_join_operations_hold
    CHECK (status = 'FAILED' OR (hold_id IS NOT NULL) = (status <> 'PENDING_RESERVE')),
  CONSTRAINT challenge_join_operations_release
    CHECK ((release_operation_id IS NOT NULL) =
           (status = 'RELEASING' OR (status = 'FAILED' AND hold_id IS NOT NULL))),
  CONSTRAINT challenge_join_operations_failure
    CHECK ((failure_code IS NOT NULL) = (status IN ('RELEASING', 'FAILED'))),
  CONSTRAINT challenge_join_operations_retry
    CHECK (status NOT IN ('CONFIRMED', 'FAILED') OR next_attempt_at IS NULL)
);

CREATE UNIQUE INDEX challenge_join_operations_one_pending_per_player
  ON challenge_join_operations (challenge_id, user_id)
  WHERE status IN ('PENDING_RESERVE', 'RESERVED', 'RELEASING');

COMMENT ON TABLE challenge_join_operations IS 'Одна строка хранит попытку игрока вступить в челлендж и её результат для повторного запроса.';
COMMENT ON COLUMN challenge_join_operations.id IS 'ID попытки вступления и команды резервирования в Coins. По умолчанию база выдаёт случайный UUID версии 8.';
COMMENT ON COLUMN challenge_join_operations.user_id IS 'Игрок, отправивший запрос на вступление.';
COMMENT ON COLUMN challenge_join_operations.challenge_id IS 'Челлендж, в который вступает игрок.';
COMMENT ON COLUMN challenge_join_operations.idempotency_key IS 'Ключ запроса игрока для повторного чтения исходной попытки.';
COMMENT ON COLUMN challenge_join_operations.amount IS 'Ставка в монетах по условиям челленджа на момент попытки.';
COMMENT ON COLUMN challenge_join_operations.status IS 'Фаза вступления. CONFIRMED означает подтверждённое участие, FAILED — окончательный отказ.';
COMMENT ON COLUMN challenge_join_operations.hold_id IS 'ID резерва ставки. До подтверждения от Coins пуст.';
COMMENT ON COLUMN challenge_join_operations.release_operation_id IS 'ID команды возврата резерва в Coins. При повторе возврата используется тот же ID.';
COMMENT ON COLUMN challenge_join_operations.failure_code IS 'Причина отказа во вступлении. При возврате ставки сохраняется до его завершения.';
COMMENT ON COLUMN challenge_join_operations.next_attempt_at IS 'Время следующей попытки обработки. Пусто, если повтор не назначен.';
COMMENT ON COLUMN challenge_join_operations.created_at IS 'Время создания попытки по часам базы.';
COMMENT ON COLUMN challenge_join_operations.updated_at IS 'Время последнего изменения попытки. При обновлении Challenge задаёт его по часам базы.';
