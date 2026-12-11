CREATE TABLE challenge_participants
(
  id                UUID        NOT NULL PRIMARY KEY,
  challenge_id      UUID        NOT NULL REFERENCES challenges (id) ON DELETE RESTRICT,
  user_id           UUID        NOT NULL,
  status            VARCHAR(32) NOT NULL DEFAULT 'JOINED'
    CHECK (status IN ('JOINED', 'ACTIVE', 'AWAITING_DECISION', 'ELIMINATED', 'WINNER', 'COMPLETED')),
  joined_at         TIMESTAMPTZ NOT NULL,
  join_sequence     BIGINT      NOT NULL CHECK (join_sequence > 0),
  eliminated_day_id UUID        NULL REFERENCES challenge_days (id) ON DELETE RESTRICT,
  refund_status          VARCHAR(16),
  refund_operation_id    UUID,
  refund_next_attempt_at TIMESTAMPTZ,
  version           BIGINT      NOT NULL DEFAULT 0 CHECK (version >= 0),
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),

  CONSTRAINT challenge_participants_unique_user UNIQUE (challenge_id, user_id),
  CONSTRAINT challenge_participants_refund_state CHECK (
    (refund_status IS NULL AND refund_operation_id IS NULL AND refund_next_attempt_at IS NULL)
    OR (refund_status IS NOT NULL AND refund_operation_id IS NOT NULL AND (
      (refund_status = 'PENDING' AND refund_next_attempt_at IS NOT NULL)
      OR (refund_status IN ('REFUNDED', 'REVIEW') AND refund_next_attempt_at IS NULL)
    ))
  ),
  CONSTRAINT challenge_participants_unique_join_sequence UNIQUE (challenge_id, join_sequence)
);

COMMENT ON TABLE challenge_participants IS 'Подтверждённые участники челленджей. Одна строка хранит участие одного пользователя в одном челлендже.';
COMMENT ON COLUMN challenge_participants.id IS 'Идентификатор записи об участии.';
COMMENT ON COLUMN challenge_participants.challenge_id IS 'Челлендж, в который вступил пользователь.';
COMMENT ON COLUMN challenge_participants.user_id IS 'Пользователь, которому принадлежит это участие.';
COMMENT ON COLUMN challenge_participants.status IS 'Текущее состояние участника. При вступлении получает статус JOINED.';
COMMENT ON COLUMN challenge_participants.joined_at IS 'Когда пользователь вступил в челлендж.';
COMMENT ON COLUMN challenge_participants.join_sequence IS 'Порядковый номер участника в челлендже. Автор вступает первым и получает номер 1.';
COMMENT ON COLUMN challenge_participants.eliminated_day_id IS 'День программы, в который участник выбыл. До выбытия поле пустое.';
COMMENT ON COLUMN challenge_participants.version IS 'Версия записи. Помогает обнаружить, что запись уже изменил другой запрос.';
COMMENT ON COLUMN challenge_participants.refund_status IS 'Возврат ставки при недоборе. NULL до назначения, PENDING в ожидании, REFUNDED после подтверждения Coins, REVIEW при необходимости сверки.';
COMMENT ON COLUMN challenge_participants.refund_operation_id IS 'UUID команды возврата этой ставки. Сохраняется для повторов и сверки с Coins.';
COMMENT ON COLUMN challenge_participants.refund_next_attempt_at IS 'Когда обработчик может взять ожидающий возврат. Заполняется только для PENDING.';
COMMENT ON COLUMN challenge_participants.created_at IS 'Когда в базе появилась запись об участии.';
COMMENT ON COLUMN challenge_participants.updated_at IS 'Когда запись меняли в последний раз. При вставке заполняется текущим временем.';
