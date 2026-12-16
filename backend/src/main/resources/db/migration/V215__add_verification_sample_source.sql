-- #1331: a pipeline may push verification samples of its own (canary steps, smoke tests) while a
-- post-deployment verification window is open. `source` tells them apart from the scheduled job's
-- samples; `step_key` is the pipeline-supplied idempotency key, unique per deployment request.
-- A pushed sample has no check kind, so check_kind becomes nullable.

CREATE TYPE verification_sample_source AS ENUM ('JOB', 'PIPELINE');

ALTER TABLE deployment_verifications
    ADD COLUMN source   verification_sample_source NOT NULL DEFAULT 'JOB',
    ADD COLUMN step_key VARCHAR(128),
    ALTER COLUMN check_kind DROP NOT NULL;

ALTER TABLE deployment_verifications
    ADD CONSTRAINT chk_deployment_verifications_source CHECK (
        (source = 'JOB' AND check_kind IS NOT NULL AND step_key IS NULL)
        OR (source = 'PIPELINE' AND check_kind IS NULL AND step_key IS NOT NULL)
    );

CREATE UNIQUE INDEX uq_deployment_verifications_step_key
    ON deployment_verifications (deployment_request_id, step_key)
    WHERE step_key IS NOT NULL;
