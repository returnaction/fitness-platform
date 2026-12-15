CREATE TABLE video_processing_jobs
(
  id               UUID         NOT NULL,
  submission_id    UUID         NOT NULL,
  state            VARCHAR(24)  NOT NULL DEFAULT 'PENDING',
  attempt_count    INTEGER      NOT NULL DEFAULT 0,
  next_dispatch_at TIMESTAMPTZ,
  next_attempt_at  TIMESTAMPTZ,
  lease_until      TIMESTAMPTZ,
  last_error_code  VARCHAR(100),
  created_at       TIMESTAMPTZ  NOT NULL,
  updated_at       TIMESTAMPTZ  NOT NULL,

  CONSTRAINT video_processing_jobs_pk PRIMARY KEY (id),
  CONSTRAINT video_processing_jobs_submission_fk FOREIGN KEY (submission_id) REFERENCES video_submissions (id) ON DELETE RESTRICT,
  CONSTRAINT video_processing_jobs_submission_uk UNIQUE (submission_id),
  CONSTRAINT video_processing_jobs_state_attempt CHECK (
    (state = 'PENDING' AND attempt_count = 0)
    OR (state IN ('RUNNING', 'SUCCEEDED', 'BLOCKED') AND attempt_count BETWEEN 1 AND 5)
    OR (state = 'RETRY_WAIT' AND attempt_count BETWEEN 1 AND 4)
    OR (state = 'RECONCILING' AND attempt_count = 5)
  ),
  CONSTRAINT video_processing_jobs_lease CHECK ((lease_until IS NOT NULL) = (state = 'RUNNING')),
  CONSTRAINT video_processing_jobs_dispatch CHECK (
    (next_dispatch_at IS NOT NULL) = (state IN ('PENDING', 'RETRY_WAIT', 'RECONCILING'))
  ),
  CONSTRAINT video_processing_jobs_retry CHECK (
    (next_attempt_at IS NOT NULL) = (state IN ('RETRY_WAIT', 'RECONCILING'))
    AND (next_attempt_at IS NULL OR next_dispatch_at >= next_attempt_at)
  ),
  CONSTRAINT video_processing_jobs_error CHECK (
    (last_error_code IS NOT NULL) = (state IN ('RETRY_WAIT', 'RECONCILING', 'BLOCKED'))
    AND (last_error_code IS NULL OR last_error_code ~ '[^[:space:]]')
  )
);

COMMENT ON TABLE video_processing_jobs IS 'Единственная задача сборки видео для подтверждённой передачи.';
COMMENT ON COLUMN video_processing_jobs.id IS 'Постоянный идентификатор задачи в сообщениях RabbitMQ.';
COMMENT ON COLUMN video_processing_jobs.submission_id IS 'Передача, все части которой подтверждены сервером.';
COMMENT ON COLUMN video_processing_jobs.state IS 'Состояние сборки или последней сверки сохранённых результатов.';
COMMENT ON COLUMN video_processing_jobs.attempt_count IS 'Число начатых запусков и номер владельца текущей попытки.';
COMMENT ON COLUMN video_processing_jobs.next_dispatch_at IS 'Ближайшее время отправки задачи в очередь.';
COMMENT ON COLUMN video_processing_jobs.next_attempt_at IS 'Время, с которого разрешены повтор сборки или последняя сверка.';
COMMENT ON COLUMN video_processing_jobs.lease_until IS 'Предельный срок текущего запуска. Заполнен только во время сборки.';
COMMENT ON COLUMN video_processing_jobs.last_error_code IS 'Причина ожидания повтора, последней сверки или блокировки.';
COMMENT ON COLUMN video_processing_jobs.created_at IS 'Время создания задачи сборки.';
COMMENT ON COLUMN video_processing_jobs.updated_at IS 'Время последнего изменения задачи.';

CREATE TABLE video_assets
(
  id             UUID        NOT NULL,
  submission_id  UUID        NOT NULL,
  object_key     TEXT        NOT NULL,
  object_version TEXT        NOT NULL,
  size_bytes     BIGINT      NOT NULL,
  sha256         BYTEA       NOT NULL,
  duration_ms    BIGINT      NOT NULL,
  created_at     TIMESTAMPTZ NOT NULL,

  CONSTRAINT video_assets_pk PRIMARY KEY (id),
  CONSTRAINT video_assets_submission_fk FOREIGN KEY (submission_id) REFERENCES video_submissions (id) ON DELETE RESTRICT,
  CONSTRAINT video_assets_submission_uk UNIQUE (submission_id),
  CONSTRAINT video_assets_object_key CHECK (object_key ~ '[^[:space:]]'),
  CONSTRAINT video_assets_object_version CHECK (object_version !~ '^[[:space:]]*(null)?[[:space:]]*$'),
  CONSTRAINT video_assets_size CHECK (size_bytes > 0),
  CONSTRAINT video_assets_sha256 CHECK (octet_length(sha256) = 32),
  CONSTRAINT video_assets_duration CHECK (duration_ms > 0)
);

COMMENT ON TABLE video_assets IS 'Принятая проверенная версия готового MP4 для одной передачи.';
COMMENT ON COLUMN video_assets.id IS 'Идентификатор принятого видео.';
COMMENT ON COLUMN video_assets.submission_id IS 'Передача, из частей которой собран MP4.';
COMMENT ON COLUMN video_assets.object_key IS 'Путь проверенного MP4 в закрытом бакете.';
COMMENT ON COLUMN video_assets.object_version IS 'Точная версия проверенного MP4 в хранилище.';
COMMENT ON COLUMN video_assets.size_bytes IS 'Размер проверенного MP4 в байтах.';
COMMENT ON COLUMN video_assets.sha256 IS 'Контрольная сумма SHA-256 проверенного MP4.';
COMMENT ON COLUMN video_assets.duration_ms IS 'Длительность MP4 по FFprobe, округлённая до миллисекунд.';
COMMENT ON COLUMN video_assets.created_at IS 'Время первой фиксации готовности MP4 в базе данных.';
