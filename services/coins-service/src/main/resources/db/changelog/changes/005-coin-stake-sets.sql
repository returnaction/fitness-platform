CREATE TABLE coin_stake_sets
(
  challenge_id    UUID        NOT NULL PRIMARY KEY,
  state           VARCHAR(32) NOT NULL CHECK (state IN ('OPEN', 'SEALED', 'CANCEL_DRAINING', 'SETTLED', 'CANCELLED')),
  cancellation_id UUID        NULL,
  set_version     BIGINT      NULL,
  digest          BYTEA       NULL CHECK (octet_length(digest) = 32),
  created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),

  CONSTRAINT coin_stake_sets_version_digest_pair CHECK ((set_version IS NULL) = (digest IS NULL)),
  CONSTRAINT coin_stake_sets_open_without_version CHECK (state <> 'OPEN' OR set_version IS NULL),
  CONSTRAINT coin_stake_sets_sealed_or_settled_requires_version
    CHECK (state NOT IN ('SEALED', 'SETTLED') OR set_version IS NOT NULL),
  CONSTRAINT coin_stake_sets_cancellation_requires_id
    CHECK (state NOT IN ('CANCEL_DRAINING', 'CANCELLED') OR cancellation_id IS NOT NULL)
);

COMMENT ON TABLE coin_stake_sets IS 'Состояние набора ставок по каждому челленджу. Пока набор открыт, Coins может принимать ставки.';
COMMENT ON COLUMN coin_stake_sets.challenge_id IS 'Идентификатор челленджа, которому принадлежит набор ставок.';
COMMENT ON COLUMN coin_stake_sets.state IS 'Текущее состояние набора ставок. При первом успешном резерве Coins открывает набор (OPEN).';
COMMENT ON COLUMN coin_stake_sets.cancellation_id IS 'Идентификатор операции отмены челленджа. Обязателен во время отмены и после её завершения.';
COMMENT ON COLUMN coin_stake_sets.set_version IS 'Версия зафиксированного набора ставок. Пока набор открыт, поле пустое.';
COMMENT ON COLUMN coin_stake_sets.digest IS 'Контрольная сумма зафиксированного состава ставок. Заполняется вместе с версией набора и занимает 32 байта.';
COMMENT ON COLUMN coin_stake_sets.created_at IS 'Когда Coins создал набор ставок для челленджа.';
COMMENT ON COLUMN coin_stake_sets.updated_at IS 'Когда Coins в последний раз изменил запись о наборе ставок.';
