--liquibase formatted sql

--changeset fitness:001-moderation
CREATE TABLE moderation_review_cases (
    id UUID PRIMARY KEY,
    submission_id UUID NOT NULL,
    task_id UUID NOT NULL,
    admission_id UUID NOT NULL,
    admission_version BIGINT NOT NULL CHECK (admission_version > 0),
    asset_id UUID NOT NULL,
    asset_generation INTEGER NOT NULL CHECK (asset_generation > 0),
    task_snapshot JSONB NOT NULL,
    state VARCHAR(32) NOT NULL CHECK (state IN ('OPEN', 'DECIDED', 'CANCELLED')),
    version BIGINT NOT NULL CHECK (version > 0),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    ai_status VARCHAR(16),
    ai_count INTEGER CHECK (ai_count >= 0),
    counter_version TEXT,
    candidate_counts INTEGER[],
    UNIQUE (submission_id, admission_version),
    CHECK ((ai_status IS NOT NULL) = (task_snapshot @> '{"exerciseId":2,"variationId":2}')),
    CHECK (ai_status IN ('DISABLED', 'NOT_RECOGNIZED', 'SUCCESS')),
    CHECK ((ai_status IS NOT DISTINCT FROM 'SUCCESS') = (ai_count IS NOT NULL)),
    CHECK (CASE WHEN ai_status IN ('SUCCESS', 'NOT_RECOGNIZED')
                THEN counter_version IS NOT NULL AND btrim(counter_version) <> ''
                ELSE counter_version IS NULL END),
    CHECK (candidate_counts IS NULL OR (ai_count IS NOT NULL AND cardinality(candidate_counts) = 3
           AND array_position(candidate_counts, NULL) IS NULL AND 0 <= ALL(candidate_counts)))
);
COMMENT ON TABLE moderation_review_cases IS 'Карточка проверки одной версии допуска.';
COMMENT ON COLUMN moderation_review_cases.id IS 'Идентификатор карточки.';
COMMENT ON COLUMN moderation_review_cases.submission_id IS 'Отправка Video Proof.';
COMMENT ON COLUMN moderation_review_cases.task_id IS 'Задание Challenge.';
COMMENT ON COLUMN moderation_review_cases.admission_id IS 'Постоянный идентификатор допуска.';
COMMENT ON COLUMN moderation_review_cases.admission_version IS 'Версия допуска.';
COMMENT ON COLUMN moderation_review_cases.asset_id IS 'Идентификатор собранного файла.';
COMMENT ON COLUMN moderation_review_cases.asset_generation IS 'Поколение файла.';
COMMENT ON COLUMN moderation_review_cases.task_snapshot IS 'Условия задания при публикации.';
COMMENT ON COLUMN moderation_review_cases.state IS 'Состояние проверки.';
COMMENT ON COLUMN moderation_review_cases.version IS 'Версия для проверки команды модератора.';
COMMENT ON COLUMN moderation_review_cases.created_at IS 'Время открытия.';
COMMENT ON COLUMN moderation_review_cases.updated_at IS 'Последняя смена состояния.';
COMMENT ON COLUMN moderation_review_cases.ai_status IS 'Результат анализа, NULL для неподдерживаемой пары.';
COMMENT ON COLUMN moderation_review_cases.ai_count IS 'Исходный счёт в повторах только при успехе.';
COMMENT ON COLUMN moderation_review_cases.counter_version IS 'Версия счётчика для завершённого анализа.';
COMMENT ON COLUMN moderation_review_cases.candidate_counts IS 'Три результата только при разрешении на обучение.';

CREATE UNIQUE INDEX moderation_one_open ON moderation_review_cases (submission_id) WHERE state = 'OPEN';
CREATE INDEX moderation_queue ON moderation_review_cases (created_at, id) WHERE state = 'OPEN';

CREATE TABLE moderation_review_decisions (
    id UUID PRIMARY KEY,
    case_id UUID NOT NULL UNIQUE REFERENCES moderation_review_cases(id) ON DELETE RESTRICT,
    moderator_user_id UUID NOT NULL,
    admission_id UUID NOT NULL,
    admission_version BIGINT NOT NULL CHECK (admission_version > 0),
    verdict VARCHAR(40) NOT NULL,
    reason TEXT,
    observed JSONB,
    created_at TIMESTAMPTZ NOT NULL,
    CHECK (verdict IN ('APPROVE', 'DISAPPROVE_WRONG_EXERCISE_OR_REPS',
                       'DISAPPROVE_TECHNIQUE', 'REJECT_UNSUITABLE_CONTENT')),
    CHECK ((verdict = 'APPROVE') = (reason IS NULL)),
    CHECK (verdict <> 'REJECT_UNSUITABLE_CONTENT' OR observed IS NULL)
);
COMMENT ON TABLE moderation_review_decisions IS 'Неизменяемое решение по карточке.';
COMMENT ON COLUMN moderation_review_decisions.id IS 'Идентификатор решения.';
COMMENT ON COLUMN moderation_review_decisions.case_id IS 'Проверенная карточка.';
COMMENT ON COLUMN moderation_review_decisions.moderator_user_id IS 'Автор решения.';
COMMENT ON COLUMN moderation_review_decisions.admission_id IS 'Допуск из карточки.';
COMMENT ON COLUMN moderation_review_decisions.admission_version IS 'Версия допуска на момент решения.';
COMMENT ON COLUMN moderation_review_decisions.verdict IS 'Выбранный модератором вердикт.';
COMMENT ON COLUMN moderation_review_decisions.reason IS 'Причина отказа, NULL для зачёта.';
COMMENT ON COLUMN moderation_review_decisions.observed IS 'Необязательное наблюдение человека без изменения подсказки.';
COMMENT ON COLUMN moderation_review_decisions.created_at IS 'Момент решения и начало возможного срока апелляции.';

CREATE TABLE moderation_admission_guards (
    submission_id UUID PRIMARY KEY,
    admission_id UUID NOT NULL UNIQUE,
    highest_version BIGINT NOT NULL CHECK (highest_version > 0),
    state VARCHAR(16) NOT NULL CHECK (state IN ('ADMITTED', 'REVOKED')),
    payload_digest BYTEA NOT NULL CHECK (octet_length(payload_digest) = 32),
    updated_at TIMESTAMPTZ NOT NULL,
    analysis_timeouts SMALLINT NOT NULL DEFAULT 0 CHECK (analysis_timeouts BETWEEN 0 AND 3)
);
COMMENT ON TABLE moderation_admission_guards IS 'Последняя известная версия допуска отправки.';
COMMENT ON COLUMN moderation_admission_guards.submission_id IS 'Отправка Video Proof.';
COMMENT ON COLUMN moderation_admission_guards.admission_id IS 'Допуск Challenge.';
COMMENT ON COLUMN moderation_admission_guards.highest_version IS 'Старшая полученная версия.';
COMMENT ON COLUMN moderation_admission_guards.state IS 'Допуск либо отзыв.';
COMMENT ON COLUMN moderation_admission_guards.payload_digest IS 'SHA-256 данных версии допуска.';
COMMENT ON COLUMN moderation_admission_guards.updated_at IS 'Последнее изменение.';
COMMENT ON COLUMN moderation_admission_guards.analysis_timeouts IS 'Число подтверждённых таймаутов этой версии.';

CREATE TABLE moderation_idempotency_requests (
    id UUID PRIMARY KEY,
    actor_user_id UUID NOT NULL,
    operation VARCHAR(96) NOT NULL,
    key_digest BYTEA NOT NULL CHECK (octet_length(key_digest) = 32),
    request_fingerprint BYTEA NOT NULL CHECK (octet_length(request_fingerprint) = 32),
    state VARCHAR(16) NOT NULL CHECK (state IN ('PENDING','COMPLETED')),
    response_status INTEGER,
    response_body JSONB,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (actor_user_id, operation, key_digest),
    CHECK ((state = 'COMPLETED') = (response_body IS NOT NULL)),
    CHECK ((state = 'COMPLETED') = (response_status IS NOT NULL))
);
COMMENT ON TABLE moderation_idempotency_requests IS 'Команда модератора и воспроизводимый ответ.';
COMMENT ON COLUMN moderation_idempotency_requests.id IS 'Идентификатор запроса.';
COMMENT ON COLUMN moderation_idempotency_requests.actor_user_id IS 'Автор.';
COMMENT ON COLUMN moderation_idempotency_requests.operation IS 'Операция API.';
COMMENT ON COLUMN moderation_idempotency_requests.key_digest IS 'SHA-256 ключа повтора.';
COMMENT ON COLUMN moderation_idempotency_requests.request_fingerprint IS 'SHA-256 цели и команды.';
COMMENT ON COLUMN moderation_idempotency_requests.state IS 'Состояние записи ответа.';
COMMENT ON COLUMN moderation_idempotency_requests.response_status IS 'HTTP-статус завершённой команды.';
COMMENT ON COLUMN moderation_idempotency_requests.response_body IS 'Ответ завершённой команды.';
COMMENT ON COLUMN moderation_idempotency_requests.created_at IS 'Время регистрации.';
COMMENT ON COLUMN moderation_idempotency_requests.updated_at IS 'Последнее изменение.';

CREATE TABLE moderation_inbox (
    consumer VARCHAR(96) NOT NULL,
    event_id UUID NOT NULL,
    payload_digest BYTEA NOT NULL CHECK (octet_length(payload_digest) = 32),
    processed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (consumer, event_id)
);
COMMENT ON TABLE moderation_inbox IS 'Обработанное входящее событие.';
COMMENT ON COLUMN moderation_inbox.consumer IS 'Получатель.';
COMMENT ON COLUMN moderation_inbox.event_id IS 'Идентификатор события Challenge.';
COMMENT ON COLUMN moderation_inbox.payload_digest IS 'SHA-256 для проверки повтора.';
COMMENT ON COLUMN moderation_inbox.processed_at IS 'Время обработки.';

CREATE TABLE moderation_outbox (
    event_id UUID PRIMARY KEY,
    event_type VARCHAR(128) NOT NULL,
    schema_version INTEGER NOT NULL CHECK (schema_version > 0),
    aggregate_id UUID NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ
);
COMMENT ON TABLE moderation_outbox IS 'Событие решения для доставки в Challenge.';
COMMENT ON COLUMN moderation_outbox.event_id IS 'Стабильный идентификатор события.';
COMMENT ON COLUMN moderation_outbox.event_type IS 'Имя события без версии.';
COMMENT ON COLUMN moderation_outbox.schema_version IS 'Версия контракта.';
COMMENT ON COLUMN moderation_outbox.aggregate_id IS 'Отправка Video Proof.';
COMMENT ON COLUMN moderation_outbox.payload IS 'Решение без личных данных и оценок.';
COMMENT ON COLUMN moderation_outbox.created_at IS 'Время создания.';
COMMENT ON COLUMN moderation_outbox.published_at IS 'Время подтверждения, NULL до доставки.';

CREATE INDEX moderation_delivery ON moderation_outbox (created_at, event_id) WHERE published_at IS NULL;

CREATE TABLE moderation_audit (
    id UUID PRIMARY KEY,
    actor_user_id UUID,
    actor_type VARCHAR(24) NOT NULL,
    action VARCHAR(96) NOT NULL,
    object_type VARCHAR(64) NOT NULL,
    object_id UUID NOT NULL,
    request_id UUID NOT NULL,
    details JSONB NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL
);
COMMENT ON TABLE moderation_audit IS 'Одно действие над карточкой или допуском.';
COMMENT ON COLUMN moderation_audit.id IS 'Идентификатор действия.';
COMMENT ON COLUMN moderation_audit.actor_user_id IS 'Автор, NULL для системного действия.';
COMMENT ON COLUMN moderation_audit.actor_type IS 'Тип исполнителя.';
COMMENT ON COLUMN moderation_audit.action IS 'Код действия.';
COMMENT ON COLUMN moderation_audit.object_type IS 'Тип объекта.';
COMMENT ON COLUMN moderation_audit.object_id IS 'Идентификатор объекта.';
COMMENT ON COLUMN moderation_audit.request_id IS 'Идентификатор запроса или события.';
COMMENT ON COLUMN moderation_audit.details IS 'Смена состояния и версия.';
COMMENT ON COLUMN moderation_audit.occurred_at IS 'Время действия.';

CREATE INDEX moderation_history ON moderation_audit (object_type, object_id, occurred_at);
