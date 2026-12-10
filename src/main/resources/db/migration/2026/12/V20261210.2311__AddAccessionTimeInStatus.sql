CREATE TABLE seedbank.accession_time_in_status_calculations
(
    accession_id    BIGINT PRIMARY KEY REFERENCES seedbank.accessions ON DELETE CASCADE,
    calculated_time TIMESTAMP WITH TIME ZONE NOT NULL,
    not_available   BOOLEAN                  NOT NULL
);

CREATE TABLE seedbank.accession_status_details
(
    accession_id                       BIGINT NOT NULL REFERENCES seedbank.accession_time_in_status_calculations ON DELETE CASCADE,
    accession_state_id                 INTEGER NOT NULL REFERENCES seedbank.accession_states ON DELETE CASCADE,
    closed_duration_microseconds       BIGINT NOT NULL DEFAULT 0,
    closed_periods                     INTEGER NOT NULL DEFAULT 0,
    lower_bound_duration_microseconds BIGINT NOT NULL DEFAULT 0,
    lower_bound_periods                INTEGER NOT NULL DEFAULT 0,
    current_stretch_start_time         TIMESTAMP WITH TIME ZONE,
    current_stretch_lower_bound        BOOLEAN NOT NULL DEFAULT FALSE,
    current_stretch_continues_period   BOOLEAN NOT NULL DEFAULT FALSE,

    PRIMARY KEY (accession_id, accession_state_id),
    CONSTRAINT accession_status_details_displayed_state CHECK (accession_state_id IN (5, 15, 20, 40, 60)),
    CONSTRAINT accession_status_details_duration CHECK (
        lower_bound_duration_microseconds BETWEEN 0 AND closed_duration_microseconds
    ),
    CONSTRAINT accession_status_details_periods CHECK (lower_bound_periods BETWEEN 0 AND closed_periods),
    CONSTRAINT accession_status_details_current_stretch CHECK (
        current_stretch_start_time IS NOT NULL OR
        (NOT current_stretch_lower_bound AND NOT current_stretch_continues_period)
    )
);

CREATE INDEX ON seedbank.accession_status_details (accession_state_id);
CREATE UNIQUE INDEX ON seedbank.accession_status_details (accession_id)
    WHERE current_stretch_start_time IS NOT NULL;
