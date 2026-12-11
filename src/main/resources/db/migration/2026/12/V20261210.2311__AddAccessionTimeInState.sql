CREATE TABLE seedbank.accession_state_details
(
    accession_id              BIGINT NOT NULL REFERENCES seedbank.accessions ON DELETE CASCADE,
    accession_state_id        INTEGER NOT NULL REFERENCES seedbank.accession_states ON DELETE CASCADE,
    total_seconds             BIGINT,
    visits                    INTEGER,
    lower_bound_seconds       BIGINT,
    lower_bound_visits        INTEGER,
    time_in_state_as_of       TIMESTAMP WITH TIME ZONE,
    current_visit_lower_bound BOOLEAN,

    PRIMARY KEY (accession_id, accession_state_id),
    CONSTRAINT accession_state_details_displayed_state CHECK (accession_state_id IN (5, 15, 20, 40, 60)),
    CONSTRAINT accession_state_details_available CHECK (
        num_nonnulls(
            total_seconds, visits, lower_bound_seconds, lower_bound_visits, time_in_state_as_of, current_visit_lower_bound
        ) IN (0, 6)
    ),
    CONSTRAINT accession_state_details_seconds CHECK (lower_bound_seconds BETWEEN 0 AND total_seconds),
    CONSTRAINT accession_state_details_visits CHECK (lower_bound_visits BETWEEN 0 AND visits)
);
