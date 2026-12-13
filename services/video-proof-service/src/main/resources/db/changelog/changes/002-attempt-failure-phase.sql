-- Срок задания может истечь и до фиксации записи, и при запросе разрешения у Challenge.
ALTER TABLE video_capture_attempts
  DROP CONSTRAINT video_capture_attempts_failure_code,
  ADD CONSTRAINT video_capture_attempts_failure_code CHECK (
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
  );
