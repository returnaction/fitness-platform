ALTER TABLE challenge_proof_authorizations
  ADD COLUMN asset_id UUID,
  ADD COLUMN admission_id UUID UNIQUE,
  ADD COLUMN admission_version BIGINT CHECK (admission_version > 0),
  ADD COLUMN admission_state VARCHAR(16) CHECK (admission_state IN ('WAITING', 'ADMITTED', 'REVOKED')),
  ADD COLUMN decision_id UUID UNIQUE,
  ADD COLUMN verdict VARCHAR(40),
  ADD COLUMN reason TEXT,
  ADD COLUMN decided_at TIMESTAMPTZ,
  ADD CONSTRAINT challenge_proof_admission_complete
    CHECK (num_nonnulls(asset_id, admission_id, admission_version, admission_state) IN (0, 4)),
  ADD CONSTRAINT challenge_proof_decision_complete CHECK (
    num_nonnulls(decision_id, verdict, reason, decided_at) = 0 OR
    (admission_id IS NOT NULL AND decision_id IS NOT NULL AND decided_at IS NOT NULL AND verdict IS NOT NULL
      AND ((verdict = 'APPROVE' AND reason IS NULL)
        OR (verdict IN ('DISAPPROVE_TECHNIQUE', 'DISAPPROVE_WRONG_EXERCISE_OR_REPS', 'REJECT_UNSUITABLE_CONTENT')
          AND reason IS NOT NULL AND reason ~ '[^[:space:]]'))));

COMMENT ON COLUMN challenge_proof_authorizations.asset_id IS 'Готовый файл Video Proof, до события готовности отсутствует.';
COMMENT ON COLUMN challenge_proof_authorizations.admission_id IS 'Постоянный идентификатор допуска отправки после готовности файла.';
COMMENT ON COLUMN challenge_proof_authorizations.admission_version IS 'Версия допуска с единицы, увеличивается при смене состояния.';
COMMENT ON COLUMN challenge_proof_authorizations.admission_state IS 'Ожидание, допуск или отзыв после получения файла.';
COMMENT ON COLUMN challenge_proof_authorizations.decision_id IS 'Применённое решение модератора, до решения отсутствует.';
COMMENT ON COLUMN challenge_proof_authorizations.verdict IS 'Вердикт применённого решения.';
COMMENT ON COLUMN challenge_proof_authorizations.reason IS 'Причина отрицательного вердикта, при успехе отсутствует.';
COMMENT ON COLUMN challenge_proof_authorizations.decided_at IS 'Момент принятия решения модератором.';

CREATE TABLE challenge_inbox (
  consumer VARCHAR(96) NOT NULL,
  event_id UUID NOT NULL,
  payload_digest BYTEA NOT NULL CHECK (octet_length(payload_digest) = 32),
  processed_at TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (consumer, event_id)
);
COMMENT ON TABLE challenge_inbox IS 'Одна обработка события или запись о его карантине в Challenge.';
COMMENT ON COLUMN challenge_inbox.consumer IS 'Обработчик события или признак разбора с причиной.';
COMMENT ON COLUMN challenge_inbox.event_id IS 'Постоянный идентификатор события отправителя.';
COMMENT ON COLUMN challenge_inbox.payload_digest IS 'Отпечаток SHA-256 события для обнаружения изменённых повторов.';
COMMENT ON COLUMN challenge_inbox.processed_at IS 'Момент обработки события.';

CREATE TABLE challenge_outbox (
  event_id UUID PRIMARY KEY,
  event_type VARCHAR(128) NOT NULL,
  schema_version INTEGER NOT NULL CHECK (schema_version > 0),
  aggregate_id UUID NOT NULL,
  payload JSONB NOT NULL,
  created_at TIMESTAMPTZ NOT NULL,
  published_at TIMESTAMPTZ
);
COMMENT ON TABLE challenge_outbox IS 'Одно событие Challenge для надёжной доставки получателю.';
COMMENT ON COLUMN challenge_outbox.event_id IS 'Идентификатор, сохраняемый при повторной доставке.';
COMMENT ON COLUMN challenge_outbox.event_type IS 'Имя события без версии.';
COMMENT ON COLUMN challenge_outbox.schema_version IS 'Версия схемы данных события.';
COMMENT ON COLUMN challenge_outbox.aggregate_id IS 'Идентификатор отправки видео.';
COMMENT ON COLUMN challenge_outbox.payload IS 'Данные события без конверта и ссылок на файл.';
COMMENT ON COLUMN challenge_outbox.created_at IS 'Момент создания события.';
COMMENT ON COLUMN challenge_outbox.published_at IS 'Момент подтверждения получателем, до подтверждения отсутствует.';
CREATE INDEX challenge_outbox_pending_idx ON challenge_outbox (created_at, event_id) WHERE published_at IS NULL;
