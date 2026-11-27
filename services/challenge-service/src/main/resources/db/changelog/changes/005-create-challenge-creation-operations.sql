-- Одна строка хранит одну попытку публикации челленджа. После перезапуска сервис продолжает с сохранённого шага.
CREATE TABLE challenge_creation_operations
(
  -- ID операции. С этим же ID сервис просит Coins зарезервировать ставку автора.
  id                   UUID        NOT NULL PRIMARY KEY,
  -- Пользователь, который публикует челлендж.
  creator_user_id      UUID        NOT NULL,
  -- Ключ из запроса автора. При повторной отправке клиент передаёт тот же ключ.
  idempotency_key      UUID        NOT NULL,
  -- Отпечаток содержимого запроса. Помогает заметить, что под тем же ключом прислали другую программу или условия.
  request_fingerprint  BYTEA       NOT NULL,
  -- ID будущего челленджа. Сервис назначает его до резервирования ставки.
  challenge_id         UUID        NOT NULL UNIQUE,
  -- Копия условий, дней и заданий. По ней сервис может закончить публикацию после перезапуска.
  publication_payload  JSONB       NOT NULL,
  -- Текущий шаг публикации. Сначала сервис ждёт подтверждения резерва ставки.
  state                VARCHAR(32) NOT NULL DEFAULT 'PENDING_RESERVE'
    CHECK (state in ('PENDING_RESERVE', 'RESERVED', 'RELEASING', 'SUCCEEDED', 'FAILED')),
  -- ID резерва ставки. Его возвращает Coins, когда монеты зарезервированы.
  hold_id              UUID        NULL UNIQUE,
  -- ID команды возврата ставки. При повторе возврата сервис передаёт в Coins тот же ID.
  release_operation_id UUID        NULL UNIQUE,
  -- Когда сервис может снова попробовать выполнить текущий шаг.
  next_attempt_at      TIMESTAMPTZ NULL,
  -- Сколько раз сервис уже начинал этот шаг. При переходе к следующему шагу счётчик обнуляется.
  attempt_count        INTEGER     NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
  -- Почему операцию нужно проверить вручную, например если Coins сообщил о другом резерве.
  review_reason        VARCHAR(64) NULL,
  -- Почему публикация не удалась, например если назначенное время старта уже прошло.
  failure_code         VARCHAR     NULL,
  -- Когда сервис создал запись об операции.
  created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
  -- Когда сервис в последний раз изменил запись.
  updated_at           TIMESTAMPTZ NOT NULL DEFAULT now(),

  -- У одного автора ключ соответствует одной операции. У разных авторов ключи могут совпадать.
  CONSTRAINT challenge_creation_operations_unique_author_key
    UNIQUE (creator_user_id, idempotency_key),
  -- Чтобы подтвердить резерв, вернуть ставку или завершить публикацию успешно, нужен ID резерва.
  CONSTRAINT challenge_creation_operations_hold_required
    CHECK (state NOT IN ('RESERVED', 'RELEASING', 'SUCCEEDED') OR hold_id IS NOT NULL),
  -- Перед возвратом ставки сервис должен записать ID команды возврата.
  CONSTRAINT challenge_creation_operations_release_id_required
    CHECK (state <> 'RELEASING' OR release_operation_id IS NOT NULL),
  -- При возврате ставки или окончательном отказе должна быть указана причина.
  CONSTRAINT challenge_creation_operations_failure_code_required
    CHECK (state NOT IN ('RELEASING', 'FAILED') OR failure_code IS NOT NULL),
  -- Для автоматического продолжения нужно время следующей попытки. При ручной проверке и после завершения поле пустое.
  CONSTRAINT challenge_creation_operations_next_attempt
    CHECK ((next_attempt_at IS NOT NULL) =
           (state IN ('PENDING_RESERVE', 'RESERVED', 'RELEASING') AND review_reason IS NULL))
);

COMMENT ON TABLE challenge_creation_operations IS 'Одна строка хранит одну попытку публикации челленджа. После перезапуска сервис продолжает с сохранённого шага.';
COMMENT ON COLUMN challenge_creation_operations.id IS 'ID операции. С этим же ID сервис просит Coins зарезервировать ставку автора.';
COMMENT ON COLUMN challenge_creation_operations.creator_user_id IS 'Пользователь, который публикует челлендж.';
COMMENT ON COLUMN challenge_creation_operations.idempotency_key IS 'Ключ из запроса автора. При повторной отправке клиент передаёт тот же ключ.';
COMMENT ON COLUMN challenge_creation_operations.request_fingerprint IS 'Отпечаток содержимого запроса. Помогает заметить, что под тем же ключом прислали другую программу или условия.';
COMMENT ON COLUMN challenge_creation_operations.challenge_id IS 'ID будущего челленджа. Сервис назначает его до резервирования ставки.';
COMMENT ON COLUMN challenge_creation_operations.publication_payload IS 'Копия условий, дней и заданий. По ней сервис может закончить публикацию после перезапуска.';
COMMENT ON COLUMN challenge_creation_operations.state IS 'Текущий шаг публикации. Сначала сервис ждёт подтверждения резерва ставки.';
COMMENT ON COLUMN challenge_creation_operations.hold_id IS 'ID резерва ставки. Его возвращает Coins, когда монеты зарезервированы.';
COMMENT ON COLUMN challenge_creation_operations.release_operation_id IS 'ID команды возврата ставки. При повторе возврата сервис передаёт в Coins тот же ID.';
COMMENT ON COLUMN challenge_creation_operations.next_attempt_at IS 'Когда сервис может снова попробовать выполнить текущий шаг.';
COMMENT ON COLUMN challenge_creation_operations.attempt_count IS 'Сколько раз сервис уже начинал этот шаг. При переходе к следующему шагу счётчик обнуляется.';
COMMENT ON COLUMN challenge_creation_operations.review_reason IS 'Почему операцию нужно проверить вручную, например если Coins сообщил о другом резерве.';
COMMENT ON COLUMN challenge_creation_operations.failure_code IS 'Почему публикация не удалась, например если назначенное время старта уже прошло.';
COMMENT ON COLUMN challenge_creation_operations.created_at IS 'Когда сервис создал запись об операции.';
COMMENT ON COLUMN challenge_creation_operations.updated_at IS 'Когда сервис в последний раз изменил запись.';
