CREATE TABLE shedlock
(
  name       VARCHAR(64)  PRIMARY KEY,
  lock_until TIMESTAMP    NOT NULL,
  locked_at  TIMESTAMP    NOT NULL,
  locked_by  VARCHAR(255) NOT NULL
);

COMMENT ON TABLE shedlock IS 'Блокировки плановых заданий Challenge. Одна строка на имя задания.';
COMMENT ON COLUMN shedlock.name IS 'Имя планового задания.';
COMMENT ON COLUMN shedlock.lock_until IS 'До какого момента по часам БД удерживается блокировка (UTC).';
COMMENT ON COLUMN shedlock.locked_at IS 'Когда экземпляр получил блокировку по часам БД (UTC).';
COMMENT ON COLUMN shedlock.locked_by IS 'Идентификатор экземпляра, получившего блокировку.';
