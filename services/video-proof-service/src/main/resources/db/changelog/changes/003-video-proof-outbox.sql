CREATE TABLE video_proof_outbox
(
    event_id       UUID         PRIMARY KEY,
    event_type     VARCHAR(128) NOT NULL,
    schema_version INTEGER      NOT NULL CHECK (schema_version > 0),
    aggregate_id   UUID         NOT NULL,
    payload        JSONB        NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL,
    published_at   TIMESTAMPTZ,
    submission_id  UUID,
    generation     INTEGER,
    CONSTRAINT video_proof_outbox_ready CHECK (
        event_type <> 'video.ready' OR (
            submission_id IS NOT NULL AND submission_id = aggregate_id
            AND generation IS NOT NULL AND generation > 0
            AND payload -> 'assetGeneration' IS NOT DISTINCT FROM to_jsonb(generation)
        )
    )
);

COMMENT ON TABLE video_proof_outbox IS 'Одна запись хранит событие для Challenge и факт подтверждения его доставки.';
COMMENT ON COLUMN video_proof_outbox.event_id IS 'Неизменяемый идентификатор события для всех повторов.';
COMMENT ON COLUMN video_proof_outbox.event_type IS 'Имя события без суффикса версии.';
COMMENT ON COLUMN video_proof_outbox.schema_version IS 'Версия контракта события.';
COMMENT ON COLUMN video_proof_outbox.aggregate_id IS 'Идентификатор отправки для связи событий.';
COMMENT ON COLUMN video_proof_outbox.payload IS 'Данные события без видео, ссылок и данных игрока.';
COMMENT ON COLUMN video_proof_outbox.created_at IS 'Время готовности видео или подтверждённого опоздания.';
COMMENT ON COLUMN video_proof_outbox.published_at IS 'Время подтверждения получателем. До подтверждения пусто.';
COMMENT ON COLUMN video_proof_outbox.submission_id IS 'Отправка для уникальности события готовности. Для остальных событий необязательно.';
COMMENT ON COLUMN video_proof_outbox.generation IS 'Поколение готового файла. Номер попытки сборки на него не влияет.';

CREATE UNIQUE INDEX video_proof_outbox_ready_uk ON video_proof_outbox (submission_id, generation)
    WHERE event_type = 'video.ready';
CREATE INDEX video_proof_outbox_pending_idx ON video_proof_outbox (created_at, event_id)
    WHERE published_at IS NULL;

INSERT INTO video_proof_outbox (event_id, event_type, schema_version, aggregate_id, payload, created_at)
SELECT gen_random_uuid(), 'video.upload_failed', 1, id,
       jsonb_build_object('submissionId', id, 'authorizationId', authorization_id,
                          'taskId', task_id, 'failureCode', failure_code),
       failed_at
FROM video_submissions
WHERE state = 'FAILED' AND failure_code = 'UPLOAD_DEADLINE_PASSED';
