-- Подтверждённые участники челленджей. Одна строка хранит участие одного пользователя в одном челлендже.
CREATE TABLE challenge_participants
(
  -- Идентификатор записи об участии.
  id                UUID        NOT NULL PRIMARY KEY,
  -- Челлендж, в который вступил пользователь.
  challenge_id      UUID        NOT NULL REFERENCES challenges (id) ON DELETE RESTRICT,
  -- Пользователь, которому принадлежит это участие.
  user_id           UUID        NOT NULL,
  -- Текущее состояние участника. При вступлении получает статус JOINED.
  status            VARCHAR(32) NOT NULL DEFAULT 'JOINED'
    CHECK (status IN ('JOINED', 'ACTIVE', 'AWAITING_DECISION', 'ELIMINATED', 'WINNER', 'COMPLETED')),
  -- Когда пользователь вступил в челлендж.
  joined_at         TIMESTAMPTZ NOT NULL,
  -- Порядковый номер участника в челлендже. Автор вступает первым и получает номер 1.
  join_sequence     BIGINT      NOT NULL CHECK (join_sequence > 0),
  -- День программы, в который участник выбыл. До выбытия поле пустое.
  eliminated_day_id UUID        NULL REFERENCES challenge_days (id) ON DELETE RESTRICT,
  -- Версия записи. Помогает обнаружить, что запись уже изменил другой запрос.
  version           BIGINT      NOT NULL DEFAULT 1 CHECK (version > 0),
  -- Когда в базе появилась запись об участии.
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  -- Когда запись меняли в последний раз. При вставке заполняется текущим временем.
  updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),

  -- Пользователь может занять только одно место в каждом челлендже.
  CONSTRAINT challenge_participants_unique_user UNIQUE (challenge_id, user_id),
  -- У двух участников одного челленджа должны быть разные порядковые номера.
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
COMMENT ON COLUMN challenge_participants.created_at IS 'Когда в базе появилась запись об участии.';
COMMENT ON COLUMN challenge_participants.updated_at IS 'Когда запись меняли в последний раз. При вставке заполняется текущим временем.';
