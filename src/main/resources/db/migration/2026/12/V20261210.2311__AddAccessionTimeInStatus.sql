CREATE TABLE seedbank.accession_status_details
(
    accession_id         BIGINT NOT NULL REFERENCES seedbank.accessions ON DELETE CASCADE,
    accession_state_id   INTEGER NOT NULL REFERENCES seedbank.accession_states ON DELETE CASCADE,
    total_seconds        BIGINT,
    visits               INTEGER,
    lower_bound_seconds  BIGINT,
    lower_bound_visits   INTEGER,
    time_in_status_as_of TIMESTAMP WITH TIME ZONE,

    PRIMARY KEY (accession_id, accession_state_id),
    CONSTRAINT accession_status_details_displayed_state CHECK (accession_state_id IN (5, 15, 20, 40, 60)),
    CONSTRAINT accession_status_details_available CHECK (
        num_nonnulls(total_seconds, visits, lower_bound_seconds, lower_bound_visits, time_in_status_as_of)
            IN (0, 5)
    ),
    CONSTRAINT accession_status_details_seconds CHECK (lower_bound_seconds BETWEEN 0 AND total_seconds),
    CONSTRAINT accession_status_details_visits CHECK (lower_bound_visits BETWEEN 0 AND visits)
);

CREATE INDEX ON seedbank.accession_status_details (accession_state_id);
