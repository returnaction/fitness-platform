CREATE TABLE coin_holds
(
  id                UUID        NOT NULL PRIMARY KEY,
  user_id           UUID        NOT NULL REFERENCES coin_wallets (user_id) ON DELETE RESTRICT,
  challenge_id      UUID        NOT NULL,
  join_operation_id UUID        NOT NULL UNIQUE,
  amount            BIGINT      NOT NULL CHECK (amount > 0),
  status            VARCHAR(16) NOT NULL CHECK (status IN ('ACTIVE', 'RELEASED', 'SETTLED')),
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

COMMENT ON TABLE coin_holds IS 'Ставки участников челленджей. Каждая запись хранит резерв монет из одного кошелька и его текущее состояние.';
COMMENT ON COLUMN coin_holds.id IS 'Идентификатор резерва, который Coins возвращает в ответ на команду резервирования.';
COMMENT ON COLUMN coin_holds.user_id IS 'Владелец кошелька, из которого зарезервированы монеты.';
COMMENT ON COLUMN coin_holds.challenge_id IS 'Челлендж, для участия в котором зарезервирована ставка.';
COMMENT ON COLUMN coin_holds.join_operation_id IS 'Идентификатор команды резервирования. Повтор той же команды относится к тому же резерву.';
COMMENT ON COLUMN coin_holds.amount IS 'Количество монет, зарезервированных из кошелька участника.';
COMMENT ON COLUMN coin_holds.status IS 'Состояние ставки: ACTIVE — монеты в резерве, RELEASED — возвращены в доступный баланс, SETTLED — учтены при окончательном расчёте.';
COMMENT ON COLUMN coin_holds.created_at IS 'Когда Coins создал резерв.';
COMMENT ON COLUMN coin_holds.updated_at IS 'Когда запись о резерве меняли в последний раз.';
