CREATE TABLE seedbank.accession_stalled_limits
(
    organization_id    BIGINT NOT NULL REFERENCES organizations ON DELETE CASCADE,
    accession_state_id INTEGER NOT NULL REFERENCES seedbank.accession_states,
    days               INTEGER NOT NULL CHECK (days BETWEEN 1 AND 365),

    PRIMARY KEY (organization_id, accession_state_id),
    CONSTRAINT accession_stalled_limits_pre_storage_state CHECK (accession_state_id IN (5, 15, 20, 40))
);
