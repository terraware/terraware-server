CREATE TABLE seedbank.accession_stalled_limits
(
    organization_id          BIGINT PRIMARY KEY REFERENCES organizations ON DELETE CASCADE,
    awaiting_check_in_days   INTEGER,
    awaiting_processing_days INTEGER,
    drying_days              INTEGER,
    processing_days          INTEGER,

    CONSTRAINT accession_stalled_limits_awaiting_check_in CHECK (awaiting_check_in_days BETWEEN 1 AND 365),
    CONSTRAINT accession_stalled_limits_awaiting_processing CHECK (awaiting_processing_days BETWEEN 1 AND 365),
    CONSTRAINT accession_stalled_limits_drying CHECK (drying_days BETWEEN 1 AND 365),
    CONSTRAINT accession_stalled_limits_processing CHECK (processing_days BETWEEN 1 AND 365)
);
