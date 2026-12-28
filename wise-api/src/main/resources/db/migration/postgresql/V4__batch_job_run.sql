-- The runs of the scheduled jobs, for the administrators.
CREATE TABLE batch_job_run (
  id              SERIAL NOT NULL PRIMARY KEY,
  job_id          VARCHAR(50)   NOT NULL,
  status          VARCHAR(20)   NOT NULL,
  started_by      VARCHAR(20)   NOT NULL,
  requested_at    TIMESTAMP NOT NULL,
  started_at      TIMESTAMP,
  duration_ms     BIGINT,
  items_processed INTEGER,
  items_changed   INTEGER,
  error_message   VARCHAR(1000)
);

CREATE INDEX idx_batch_job_run_job ON batch_job_run (job_id, id);
