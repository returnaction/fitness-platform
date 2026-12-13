CREATE TABLE trusted_capture_devices
(
  id               UUID        NOT NULL,
  user_id          UUID        NOT NULL,
  public_key       BYTEA       NOT NULL,
  key_fingerprint  BYTEA       NOT NULL,
  status           VARCHAR(20) NOT NULL,
  attestation_mode VARCHAR(16) NOT NULL,
  created_at       TIMESTAMPTZ NOT NULL,
  revoked_at       TIMESTAMPTZ,

  CONSTRAINT trusted_capture_devices_pk PRIMARY KEY (id),
  CONSTRAINT trusted_capture_devices_fingerprint_uk UNIQUE (key_fingerprint),
  CONSTRAINT trusted_capture_devices_attestation CHECK (attestation_mode IN ('LOCAL', 'STRICT')),
  CONSTRAINT trusted_capture_devices_status CHECK (
    (status = 'ACTIVE' AND revoked_at IS NULL)
    OR (status = 'REVOKED' AND revoked_at IS NOT NULL)
  )
);

COMMENT ON TABLE trusted_capture_devices IS 'Регистрация открытого ключа устройства для одного игрока.';
COMMENT ON COLUMN trusted_capture_devices.id IS 'Идентификатор регистрации, выданный сервером.';
COMMENT ON COLUMN trusted_capture_devices.user_id IS 'Идентификатор владельца ключа из проверенной сессии.';
COMMENT ON COLUMN trusted_capture_devices.public_key IS 'Открытый ключ для проверки подписей устройства.';
COMMENT ON COLUMN trusted_capture_devices.key_fingerprint IS 'Уникальный отпечаток открытого ключа, вычисленный сервером.';
COMMENT ON COLUMN trusted_capture_devices.status IS 'Состояние регистрации ключа, действующая или отозванная.';
COMMENT ON COLUMN trusted_capture_devices.attestation_mode IS 'Режим проверки ключа сервером при регистрации.';
COMMENT ON COLUMN trusted_capture_devices.created_at IS 'Время регистрации ключа по часам сервера.';
COMMENT ON COLUMN trusted_capture_devices.revoked_at IS 'Время отзыва ключа. Для действующего ключа равно NULL.';

CREATE TABLE device_registration_challenges
(
  id              UUID        NOT NULL,
  user_id         UUID        NOT NULL,
  idempotency_key UUID        NOT NULL,
  challenge       BYTEA       NOT NULL,
  created_at      TIMESTAMPTZ NOT NULL,
  expires_at      TIMESTAMPTZ NOT NULL,
  consumed_at     TIMESTAMPTZ,
  device_id       UUID,

  CONSTRAINT device_registration_challenges_pk PRIMARY KEY (id),
  CONSTRAINT device_registration_challenges_user_key_uk UNIQUE (user_id, idempotency_key),
  CONSTRAINT device_registration_challenges_device_fk FOREIGN KEY (device_id) REFERENCES trusted_capture_devices (id),
  CONSTRAINT device_registration_challenges_size CHECK (octet_length(challenge) = 32),
  CONSTRAINT device_registration_challenges_lifetime CHECK (expires_at > created_at),
  CONSTRAINT device_registration_challenges_result CHECK ((consumed_at IS NULL) = (device_id IS NULL))
);

COMMENT ON TABLE device_registration_challenges IS 'Одноразовое значение, выданное игроку для регистрации ключа устройства.';
COMMENT ON COLUMN device_registration_challenges.id IS 'Идентификатор выданного регистрационного значения.';
COMMENT ON COLUMN device_registration_challenges.user_id IS 'Идентификатор игрока из проверенной сессии.';
COMMENT ON COLUMN device_registration_challenges.idempotency_key IS 'Ключ повтора команды выдачи в пределах аккаунта.';
COMMENT ON COLUMN device_registration_challenges.challenge IS 'Случайные 32 байта, возвращаемые также при повторе команды.';
COMMENT ON COLUMN device_registration_challenges.created_at IS 'Время выдачи значения.';
COMMENT ON COLUMN device_registration_challenges.expires_at IS 'Момент, с которого значение уже недействительно.';
COMMENT ON COLUMN device_registration_challenges.consumed_at IS 'Время успешной регистрации. До погашения равно NULL.';
COMMENT ON COLUMN device_registration_challenges.device_id IS 'Регистрация ключа, полученная при погашении. До погашения равно NULL.';

CREATE TABLE video_capture_attempts
(
  id                          UUID        NOT NULL,
  user_id                     UUID        NOT NULL,
  challenge_id                UUID        NOT NULL,
  task_id                     UUID        NOT NULL,
  device_id                   UUID        NOT NULL,
  start_operation_id          UUID        NOT NULL,
  finish_operation_id         UUID,
  state                       VARCHAR(24) NOT NULL,
  max_duration_seconds        INTEGER     NOT NULL,
  fragment_duration_seconds   INTEGER     NOT NULL,
  capture_settings            JSONB       NOT NULL,
  task_deadline_at            TIMESTAMPTZ NOT NULL,
  started_at                  TIMESTAMPTZ,
  last_activity_at            TIMESTAMPTZ NOT NULL,
  sealed_at                   TIMESTAMPTZ,
  signed_manifest             BYTEA,
  finished_at                 TIMESTAMPTZ,
  failure_code                VARCHAR(64),
  pending_submission_id       UUID,
  begin_operation_id          UUID,
  authorization_block_reason  VARCHAR(64),
  next_authorization_retry_at TIMESTAMPTZ,
  version                     BIGINT      NOT NULL,
  created_at                  TIMESTAMPTZ NOT NULL,
  updated_at                  TIMESTAMPTZ NOT NULL,

  CONSTRAINT video_capture_attempts_pk PRIMARY KEY (id),
  CONSTRAINT video_capture_attempts_device_fk FOREIGN KEY (device_id) REFERENCES trusted_capture_devices (id),
  CONSTRAINT video_capture_attempts_user_start_uk UNIQUE (user_id, start_operation_id),
  CONSTRAINT video_capture_attempts_user_finish_uk UNIQUE (user_id, finish_operation_id),
  CONSTRAINT video_capture_attempts_pending_submission_uk UNIQUE (pending_submission_id),
  CONSTRAINT video_capture_attempts_begin_operation_uk UNIQUE (begin_operation_id),
  CONSTRAINT video_capture_attempts_max_duration CHECK (max_duration_seconds > 0),
  CONSTRAINT video_capture_attempts_fragment_duration CHECK (fragment_duration_seconds > 0),
  CONSTRAINT video_capture_attempts_version CHECK (version > 0),
  CONSTRAINT video_capture_attempts_state CHECK (
    state IN ('AUTHORIZED', 'CAPTURING', 'SEALED', 'UPLOAD_STARTED', 'COMPLETED', 'ABORTED', 'FAILED')
  ),
  CONSTRAINT video_capture_attempts_start CHECK (
    (state <> 'AUTHORIZED' OR started_at IS NULL)
    AND (state <> 'CAPTURING' OR started_at IS NOT NULL)
    AND (sealed_at IS NULL OR started_at IS NOT NULL)
  ),
  CONSTRAINT video_capture_attempts_seal_state CHECK (
    state = 'FAILED' OR (sealed_at IS NOT NULL) = (state IN ('SEALED', 'UPLOAD_STARTED', 'COMPLETED'))
  ),
  CONSTRAINT video_capture_attempts_seal_data CHECK (
    (finish_operation_id IS NULL) = (sealed_at IS NULL)
    AND (signed_manifest IS NULL) = (sealed_at IS NULL)
    AND (pending_submission_id IS NULL) = (sealed_at IS NULL)
    AND (begin_operation_id IS NULL) = (sealed_at IS NULL)
  ),
  CONSTRAINT video_capture_attempts_finish CHECK (
    (finished_at IS NOT NULL) = (state IN ('ABORTED', 'FAILED', 'COMPLETED'))
  ),
  CONSTRAINT video_capture_attempts_failure CHECK ((failure_code IS NOT NULL) = (state = 'FAILED')),
  -- Срок задания может истечь и до фиксации записи, и при запросе разрешения у Challenge.
  CONSTRAINT video_capture_attempts_failure_code CHECK (
    failure_code IS NULL
    OR failure_code = 'TASK_DEADLINE_PASSED'
    OR (sealed_at IS NULL AND failure_code IN (
      'CAMERA_START_FAILED', 'CAMERA_INTERRUPTED', 'MICROPHONE_INTERRUPTED', 'APP_BACKGROUNDED',
      'SCREEN_LOCKED', 'INSUFFICIENT_STORAGE', 'DEVICE_OVERHEATED', 'NETWORK_TIMEOUT', 'CAPTURE_TIMEOUT',
      'ACTIVITY_TIMEOUT', 'INITIAL_PROMPT_TIMEOUT', 'COMMITMENT_CONFLICT'
    ))
    OR (sealed_at IS NOT NULL AND failure_code IN (
      'TASK_NOT_FOUND', 'TASK_UNAVAILABLE', 'UPLOAD_DEADLINE_PASSED', 'INTEGRITY_CHECK_FAILED'
    ))
  ),
  CONSTRAINT video_capture_attempts_block_reason CHECK (
    authorization_block_reason IS NULL
    OR (state = 'SEALED' AND authorization_block_reason IN (
      'OPERATION_ID_CONFLICT', 'UPLOAD_ALREADY_STARTED', 'INVALID_AUTHORIZATION_RESPONSE',
      'INVALID_REQUEST', 'SERVICE_ACCESS_DENIED'
    ))
  ),
  CONSTRAINT video_capture_attempts_retry CHECK (
    next_authorization_retry_at IS NULL OR (state = 'SEALED' AND authorization_block_reason IS NULL)
  )
);

CREATE UNIQUE INDEX video_capture_attempts_active_user_task
  ON video_capture_attempts (user_id, task_id)
  WHERE state IN ('AUTHORIZED', 'CAPTURING', 'SEALED', 'UPLOAD_STARTED');

COMMENT ON TABLE video_capture_attempts IS 'Одна попытка игрока записать выполнение задания, включая отменённые и неудачные попытки.';
COMMENT ON COLUMN video_capture_attempts.id IS 'Идентификатор попытки записи.';
COMMENT ON COLUMN video_capture_attempts.user_id IS 'Идентификатор игрока, получившего допуск.';
COMMENT ON COLUMN video_capture_attempts.challenge_id IS 'Идентификатор турнира из проверенного допуска.';
COMMENT ON COLUMN video_capture_attempts.task_id IS 'Идентификатор задания из проверенного допуска.';
COMMENT ON COLUMN video_capture_attempts.device_id IS 'Исходная регистрация ключа устройства, с которого начата попытка.';
COMMENT ON COLUMN video_capture_attempts.start_operation_id IS 'Ключ повтора команды создания попытки у игрока.';
COMMENT ON COLUMN video_capture_attempts.finish_operation_id IS 'Клиентский ключ повтора команды завершения записи. До фиксации равен NULL.';
COMMENT ON COLUMN video_capture_attempts.state IS 'Текущее состояние попытки от допуска до конечного результата.';
COMMENT ON COLUMN video_capture_attempts.max_duration_seconds IS 'Лимит записи в секундах при создании попытки.';
COMMENT ON COLUMN video_capture_attempts.fragment_duration_seconds IS 'Целевая длительность фрагмента в секундах при создании попытки.';
COMMENT ON COLUMN video_capture_attempts.capture_settings IS 'Снимок остальных параметров записи без двух отдельно сохранённых длительностей.';
COMMENT ON COLUMN video_capture_attempts.task_deadline_at IS 'Крайний срок выполнения задания по данным Challenge.';
COMMENT ON COLUMN video_capture_attempts.started_at IS 'Время подтверждения запуска записи сервером. До запуска равно NULL.';
COMMENT ON COLUMN video_capture_attempts.last_activity_at IS 'Время последней подтверждённой активности, изначально время создания.';
COMMENT ON COLUMN video_capture_attempts.sealed_at IS 'Время фиксации состава записи. До фиксации равно NULL, после отказа сохраняется.';
COMMENT ON COLUMN video_capture_attempts.signed_manifest IS 'Подписанный состав частей записи. До фиксации равен NULL.';
COMMENT ON COLUMN video_capture_attempts.finished_at IS 'Время перехода в конечное состояние. До завершения попытки равно NULL.';
COMMENT ON COLUMN video_capture_attempts.failure_code IS 'Причина сбоя попытки. Вне состояния FAILED равна NULL.';
COMMENT ON COLUMN video_capture_attempts.pending_submission_id IS 'Идентификатор будущей передачи, общий для повторов. До фиксации равен NULL.';
COMMENT ON COLUMN video_capture_attempts.begin_operation_id IS 'Идентификатор команды BeginProofUpload для повторов. До фиксации равен NULL.';
COMMENT ON COLUMN video_capture_attempts.authorization_block_reason IS 'Причина приостановки повторов запроса разрешения в SEALED. При отсутствии блокировки равна NULL.';
COMMENT ON COLUMN video_capture_attempts.next_authorization_retry_at IS 'Срок следующего запроса разрешения. В незаблокированном SEALED значение NULL допускает немедленный повтор.';
COMMENT ON COLUMN video_capture_attempts.version IS 'Версия состояния попытки для контроля конкурентных изменений.';
COMMENT ON COLUMN video_capture_attempts.created_at IS 'Время создания попытки.';
COMMENT ON COLUMN video_capture_attempts.updated_at IS 'Время последнего изменения состояния попытки.';

CREATE TABLE capture_prompts
(
  id           UUID        NOT NULL,
  attempt_id   UUID        NOT NULL,
  phase        VARCHAR(16) NOT NULL,
  action       VARCHAR(32) NOT NULL,
  issued_at    TIMESTAMPTZ NOT NULL,
  completed_at TIMESTAMPTZ,

  CONSTRAINT capture_prompts_pk PRIMARY KEY (id),
  CONSTRAINT capture_prompts_attempt_fk FOREIGN KEY (attempt_id) REFERENCES video_capture_attempts (id),
  CONSTRAINT capture_prompts_attempt_phase_uk UNIQUE (attempt_id, phase),
  CONSTRAINT capture_prompts_phase CHECK (phase IN ('INITIAL', 'FINAL')),
  CONSTRAINT capture_prompts_action CHECK (action IN ('TURN_HEAD_LEFT', 'TURN_HEAD_RIGHT', 'BLINK_TWICE', 'RAISE_OPEN_PALM')),
  CONSTRAINT capture_prompts_completion CHECK (completed_at IS NULL OR completed_at >= issued_at)
);

COMMENT ON TABLE capture_prompts IS 'Одна подсказка о случайном действии, выданная на этапе записи.';
COMMENT ON COLUMN capture_prompts.id IS 'Идентификатор подсказки, сохраняемый при повторной выдаче.';
COMMENT ON COLUMN capture_prompts.attempt_id IS 'Попытка, для которой выдана подсказка.';
COMMENT ON COLUMN capture_prompts.phase IS 'Этап выдачи подсказки в начале или конце записи.';
COMMENT ON COLUMN capture_prompts.action IS 'Код назначенного действия без локализованного текста.';
COMMENT ON COLUMN capture_prompts.issued_at IS 'Время первой выдачи подсказки сервером.';
COMMENT ON COLUMN capture_prompts.completed_at IS 'Время первого принятого подтверждения игрока. До подтверждения равно NULL.';

CREATE TABLE capture_commitments
(
  attempt_id               UUID        NOT NULL,
  part_number              INTEGER     NOT NULL,
  size_bytes               BIGINT      NOT NULL,
  duration_ms              INTEGER     NOT NULL,
  sha256                   BYTEA       NOT NULL,
  previous_commitment_hash BYTEA,
  commitment_hash          BYTEA       NOT NULL,
  signature                BYTEA       NOT NULL,
  received_at              TIMESTAMPTZ NOT NULL,

  CONSTRAINT capture_commitments_pk PRIMARY KEY (attempt_id, part_number),
  CONSTRAINT capture_commitments_attempt_fk FOREIGN KEY (attempt_id) REFERENCES video_capture_attempts (id),
  CONSTRAINT capture_commitments_size CHECK (size_bytes > 0),
  CONSTRAINT capture_commitments_duration CHECK (
    (part_number = -1 AND duration_ms = 0) OR (part_number >= 0 AND duration_ms > 0)
  ),
  CONSTRAINT capture_commitments_sha256 CHECK (octet_length(sha256) = 32),
  CONSTRAINT capture_commitments_hash CHECK (octet_length(commitment_hash) = 32),
  CONSTRAINT capture_commitments_previous_hash CHECK (
    (previous_commitment_hash IS NULL) = (part_number = -1)
    AND (previous_commitment_hash IS NULL OR octet_length(previous_commitment_hash) = 32)
  )
);

COMMENT ON TABLE capture_commitments IS 'Подписанное описание одной ожидаемой части записи конкретной попытки.';
COMMENT ON COLUMN capture_commitments.attempt_id IS 'Попытка записи, в которой сформирована часть.';
COMMENT ON COLUMN capture_commitments.part_number IS 'Номер части, минус один для инициализации и от нуля для медиафрагментов.';
COMMENT ON COLUMN capture_commitments.size_bytes IS 'Размер исходной части в байтах до локального шифрования.';
COMMENT ON COLUMN capture_commitments.duration_ms IS 'Длительность части в миллисекундах, ноль для инициализации.';
COMMENT ON COLUMN capture_commitments.sha256 IS 'Контрольная сумма SHA-256 исходных байтов части.';
COMMENT ON COLUMN capture_commitments.previous_commitment_hash IS 'Хеш предыдущего описания в цепочке. Только у части инициализации равен NULL.';
COMMENT ON COLUMN capture_commitments.commitment_hash IS 'Хеш подписываемого описания текущей части.';
COMMENT ON COLUMN capture_commitments.signature IS 'Подпись описания ключом устройства.';
COMMENT ON COLUMN capture_commitments.received_at IS 'Время первого принятия описания сервером.';

CREATE TABLE video_submissions
(
  id                    UUID        NOT NULL,
  capture_attempt_id    UUID        NOT NULL,
  authorization_id      UUID        NOT NULL,
  user_id               UUID        NOT NULL,
  challenge_id          UUID        NOT NULL,
  participant_id        UUID        NOT NULL,
  task_id               UUID        NOT NULL,
  task_snapshot         JSONB       NOT NULL,
  task_snapshot_version INTEGER     NOT NULL,
  state                 VARCHAR(24) NOT NULL,
  task_deadline_at      TIMESTAMPTZ NOT NULL,
  upload_started_at     TIMESTAMPTZ NOT NULL,
  upload_deadline_at    TIMESTAMPTZ NOT NULL,
  next_verification_at  TIMESTAMPTZ,
  uploaded_at           TIMESTAMPTZ,
  failed_at             TIMESTAMPTZ,
  failure_code          VARCHAR(64),
  version               BIGINT      NOT NULL,
  created_at            TIMESTAMPTZ NOT NULL,
  updated_at            TIMESTAMPTZ NOT NULL,

  CONSTRAINT video_submissions_pk PRIMARY KEY (id),
  CONSTRAINT video_submissions_attempt_fk FOREIGN KEY (capture_attempt_id) REFERENCES video_capture_attempts (id),
  CONSTRAINT video_submissions_attempt_uk UNIQUE (capture_attempt_id),
  CONSTRAINT video_submissions_authorization_uk UNIQUE (authorization_id),
  CONSTRAINT video_submissions_user_task_uk UNIQUE (user_id, task_id),
  CONSTRAINT video_submissions_version CHECK (version > 0),
  CONSTRAINT video_submissions_state CHECK (state IN ('UPLOADING', 'VERIFYING', 'UPLOADED', 'FAILED')),
  CONSTRAINT video_submissions_deadlines CHECK (
    upload_started_at < task_deadline_at AND task_deadline_at < upload_deadline_at
  ),
  CONSTRAINT video_submissions_verification CHECK (next_verification_at IS NULL OR state = 'VERIFYING'),
  CONSTRAINT video_submissions_uploaded CHECK ((uploaded_at IS NOT NULL) = (state = 'UPLOADED')),
  CONSTRAINT video_submissions_failure CHECK (
    (failed_at IS NOT NULL) = (state = 'FAILED')
    AND (failure_code IS NOT NULL) = (state = 'FAILED')
  ),
  CONSTRAINT video_submissions_failure_code CHECK (
    failure_code IS NULL OR failure_code IN ('UPLOAD_DEADLINE_PASSED', 'INTEGRITY_CHECK_FAILED')
  )
);

COMMENT ON TABLE video_submissions IS 'Разрешённая передача частей одной зафиксированной попытки записи.';
COMMENT ON COLUMN video_submissions.id IS 'Идентификатор передачи, сохранённый в попытке при фиксации записи.';
COMMENT ON COLUMN video_submissions.capture_attempt_id IS 'Зафиксированная попытка записи, для которой разрешена передача.';
COMMENT ON COLUMN video_submissions.authorization_id IS 'Идентификатор разрешения на передачу, полученного от Challenge.';
COMMENT ON COLUMN video_submissions.user_id IS 'Идентификатор игрока, которому разрешена передача.';
COMMENT ON COLUMN video_submissions.challenge_id IS 'Идентификатор турнира из разрешения.';
COMMENT ON COLUMN video_submissions.participant_id IS 'Идентификатор участия игрока в турнире из разрешения.';
COMMENT ON COLUMN video_submissions.task_id IS 'Идентификатор задания, для которого разрешена передача.';
COMMENT ON COLUMN video_submissions.task_snapshot IS 'Снимок опубликованного задания на момент выдачи разрешения.';
COMMENT ON COLUMN video_submissions.task_snapshot_version IS 'Версия формата снимка задания из разрешения.';
COMMENT ON COLUMN video_submissions.state IS 'Состояние доставки и проверки частей записи.';
COMMENT ON COLUMN video_submissions.task_deadline_at IS 'Крайний срок выполнения задания по данным Challenge.';
COMMENT ON COLUMN video_submissions.upload_started_at IS 'Время выдачи разрешения на передачу сервисом Challenge.';
COMMENT ON COLUMN video_submissions.upload_deadline_at IS 'Крайний срок доставки всех частей по данным Challenge.';
COMMENT ON COLUMN video_submissions.next_verification_at IS 'Время следующей фоновой сверки. В VERIFYING значение NULL допускает немедленную сверку.';
COMMENT ON COLUMN video_submissions.uploaded_at IS 'Время подтверждения полного комплекта сервером. Вне состояния UPLOADED равно NULL.';
COMMENT ON COLUMN video_submissions.failed_at IS 'Время окончательного отказа в доставке. Вне состояния FAILED равно NULL.';
COMMENT ON COLUMN video_submissions.failure_code IS 'Причина окончательного отказа. Вне состояния FAILED равна NULL.';
COMMENT ON COLUMN video_submissions.version IS 'Версия состояния передачи для контроля конкурентных изменений.';
COMMENT ON COLUMN video_submissions.created_at IS 'Время создания передачи в Video Proof.';
COMMENT ON COLUMN video_submissions.updated_at IS 'Время последнего изменения передачи.';

CREATE TABLE video_parts
(
  submission_id          UUID         NOT NULL,
  part_number            INTEGER      NOT NULL,
  bucket                 VARCHAR(128) NOT NULL,
  object_key             TEXT         NOT NULL,
  object_version         TEXT         NOT NULL,
  size_bytes             BIGINT       NOT NULL,
  sha256                 BYTEA        NOT NULL,
  storage_completed_from TIMESTAMPTZ  NOT NULL,
  storage_completed_to   TIMESTAMPTZ  NOT NULL,
  confirmed_at           TIMESTAMPTZ  NOT NULL,

  CONSTRAINT video_parts_pk PRIMARY KEY (submission_id, part_number),
  CONSTRAINT video_parts_submission_fk FOREIGN KEY (submission_id) REFERENCES video_submissions (id),
  CONSTRAINT video_parts_object_uk UNIQUE (bucket, object_key),
  CONSTRAINT video_parts_number CHECK (part_number >= -1),
  CONSTRAINT video_parts_object_version CHECK (object_version !~ '^[[:space:]]*(null)?[[:space:]]*$'),
  CONSTRAINT video_parts_size CHECK (size_bytes > 0),
  CONSTRAINT video_parts_sha256 CHECK (octet_length(sha256) = 32),
  CONSTRAINT video_parts_storage_interval CHECK (storage_completed_from <= storage_completed_to)
);

COMMENT ON TABLE video_parts IS 'Одна проверенная версия объекта хранилища для доставленной части записи.';
COMMENT ON COLUMN video_parts.submission_id IS 'Передача, в составе которой подтверждена часть.';
COMMENT ON COLUMN video_parts.part_number IS 'Номер части по манифесту, минус один для инициализации и от нуля для медиафрагментов.';
COMMENT ON COLUMN video_parts.bucket IS 'Имя контейнера объектов, назначенного сервером.';
COMMENT ON COLUMN video_parts.object_key IS 'Путь объекта внутри контейнера, назначенный сервером.';
COMMENT ON COLUMN video_parts.object_version IS 'Идентификатор конкретной проверенной версии объекта в хранилище.';
COMMENT ON COLUMN video_parts.size_bytes IS 'Проверенный размер исходной части в байтах.';
COMMENT ON COLUMN video_parts.sha256 IS 'Проверенная контрольная сумма SHA-256 исходных байтов части.';
COMMENT ON COLUMN video_parts.storage_completed_from IS 'Нижняя граница времени завершения PUT с учётом погрешности.';
COMMENT ON COLUMN video_parts.storage_completed_to IS 'Верхняя граница времени завершения PUT с учётом погрешности.';
COMMENT ON COLUMN video_parts.confirmed_at IS 'Время подтверждения версии сервером, которое может быть позже срока доставки.';
