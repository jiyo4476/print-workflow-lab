-- PRD-17: the Idempotency-Key a reprint was asked with, kept with the child job it made, so a
-- repeated request gets the same child. Deleting the job frees its key.

CREATE TABLE reprint_keys (
    idem_key     VARCHAR(255) PRIMARY KEY,
    request_hash VARCHAR(64)  NOT NULL,
    job_id       VARCHAR(64)  NOT NULL REFERENCES jobs (id) ON DELETE CASCADE
);
CREATE INDEX reprint_keys_job ON reprint_keys (job_id);
