CREATE TABLE participant_task_states
(
  participant_id UUID        NOT NULL REFERENCES challenge_participants (id) ON DELETE RESTRICT,
  task_id        UUID        NOT NULL REFERENCES challenge_tasks (id) ON DELETE RESTRICT,
  status         VARCHAR(24) NOT NULL DEFAULT 'NOT_STARTED'
    CHECK (status IN ('NOT_STARTED', 'UNDER_REVIEW', 'COMPLETED', 'AWAITING_APPEAL', 'FAILED')),
  PRIMARY KEY (participant_id, task_id)
);

COMMENT ON TABLE participant_task_states IS 'Состояние выполнения одного задания участником турнира.';
COMMENT ON COLUMN participant_task_states.participant_id IS 'Участие игрока в турнире задания.';
COMMENT ON COLUMN participant_task_states.task_id IS 'Задание опубликованной программы того же турнира.';
COMMENT ON COLUMN participant_task_states.status IS 'Текущий результат задания с учётом срока и проверки видео.';

INSERT INTO participant_task_states (participant_id, task_id, status)
SELECT p.id, t.id,
       CASE
         WHEN a.id IS NOT NULL THEN 'UNDER_REVIEW'
         WHEN d.deadline_at <= now() THEN 'FAILED'
         ELSE 'NOT_STARTED'
       END
FROM challenges c
JOIN challenge_participants p ON p.challenge_id = c.id
JOIN challenge_days d ON d.challenge_id = c.id
JOIN challenge_tasks t ON t.challenge_day_id = d.id
LEFT JOIN challenge_proof_authorizations a ON a.participant_id = p.id AND a.task_id = t.id
WHERE c.status IN ('ACTIVE', 'AWAITING_RESULTS', 'FINISHED')
ON CONFLICT (participant_id, task_id) DO NOTHING;

WITH first_failure AS (
  SELECT DISTINCT ON (s.participant_id) s.participant_id, d.id AS day_id
  FROM participant_task_states s
  JOIN challenge_tasks t ON t.id = s.task_id
  JOIN challenge_days d ON d.id = t.challenge_day_id
  WHERE s.status = 'FAILED'
  ORDER BY s.participant_id, d.day_number
)
UPDATE challenge_participants p
SET status = 'ELIMINATED', eliminated_day_id = f.day_id, updated_at = now(), version = version + 1
FROM first_failure f
WHERE p.id = f.participant_id AND p.status IN ('ACTIVE', 'AWAITING_DECISION');
