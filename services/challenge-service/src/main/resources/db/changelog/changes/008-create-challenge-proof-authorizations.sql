CREATE TABLE challenge_proof_authorizations
(
  id                 UUID        NOT NULL,
  operation_id       UUID        NOT NULL,
  submission_id      UUID        NOT NULL,
  participant_id     UUID        NOT NULL,
  task_id            UUID        NOT NULL,
  upload_started_at  TIMESTAMPTZ NOT NULL,
  task_deadline_at   TIMESTAMPTZ NOT NULL,
  upload_deadline_at TIMESTAMPTZ NOT NULL,
  CONSTRAINT challenge_proof_authorizations_pk PRIMARY KEY (id),
  CONSTRAINT challenge_proof_authorizations_unique_operation UNIQUE (operation_id),
  CONSTRAINT challenge_proof_authorizations_unique_submission UNIQUE (submission_id),
  CONSTRAINT challenge_proof_authorizations_unique_participant_task UNIQUE (participant_id, task_id),
  CONSTRAINT challenge_proof_authorizations_participant_fk FOREIGN KEY (participant_id) REFERENCES challenge_participants (id),
  CONSTRAINT challenge_proof_authorizations_task_fk FOREIGN KEY (task_id) REFERENCES challenge_tasks (id),
  CONSTRAINT challenge_proof_authorizations_timely_start CHECK (upload_started_at < task_deadline_at),
  CONSTRAINT challenge_proof_authorizations_upload_window CHECK (upload_deadline_at > task_deadline_at)
);

COMMENT ON TABLE challenge_proof_authorizations IS 'Разрешения на передачу видеодоказательств, по одному на задание участника.';
COMMENT ON COLUMN challenge_proof_authorizations.id IS 'Идентификатор разрешения, выданного Challenge.';
COMMENT ON COLUMN challenge_proof_authorizations.operation_id IS 'Ключ повтора команды BeginProofUpload от Video Proof.';
COMMENT ON COLUMN challenge_proof_authorizations.submission_id IS 'Идентификатор будущей передачи в Video Proof.';
COMMENT ON COLUMN challenge_proof_authorizations.participant_id IS 'Участие игрока в турнире задания.';
COMMENT ON COLUMN challenge_proof_authorizations.task_id IS 'Опубликованное задание с условиями для первой выдачи и повторов.';
COMMENT ON COLUMN challenge_proof_authorizations.upload_started_at IS 'Серверное время проверки допуска перед выдачей разрешения.';
COMMENT ON COLUMN challenge_proof_authorizations.task_deadline_at IS 'Срок выполнения задания на момент выдачи.';
COMMENT ON COLUMN challenge_proof_authorizations.upload_deadline_at IS 'Срок передачи видео, на час позже срока выполнения задания.';
