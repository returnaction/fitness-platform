CREATE TABLE coin_stake_operations
(
  kind         VARCHAR(32) NOT NULL CHECK (kind IN ('RESERVE', 'RELEASE')),
  id           UUID        NOT NULL,
  PRIMARY KEY (kind, id),
  challenge_id UUID        NOT NULL,
  request_hash BYTEA       NOT NULL CHECK (OCTET_LENGTH(request_hash) = 32),
  result       JSONB       NOT NULL,
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

COMMENT ON TABLE coin_stake_operations IS 'Сохранённые результаты команд резервирования и возврата ставок. При повторе команды Coins возвращает результат из этой таблицы.';
COMMENT ON COLUMN coin_stake_operations.kind IS 'Вид команды: RESERVE — зарезервировать ставку, RELEASE — вернуть ставку.';
COMMENT ON COLUMN coin_stake_operations.id IS 'Идентификатор команды из запроса. Вместе с видом команды определяет одну запись результата.';
COMMENT ON COLUMN coin_stake_operations.challenge_id IS 'Идентификатор челленджа, для которого выполнена команда.';
COMMENT ON COLUMN coin_stake_operations.request_hash IS 'Отпечаток параметров запроса. По нему Coins проверяет, совпадают ли параметры при повторе команды.';
COMMENT ON COLUMN coin_stake_operations.result IS 'Окончательный ответ Coins на команду, включая отказ, например при нехватке монет.';
COMMENT ON COLUMN coin_stake_operations.created_at IS 'Когда Coins сохранил результат команды.';
