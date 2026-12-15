CREATE TEMPORARY TABLE obsolete_accession_states (
    old_id   INTEGER PRIMARY KEY,
    old_name TEXT NOT NULL,
    new_id   INTEGER NOT NULL,
    new_name TEXT NOT NULL
);

INSERT INTO obsolete_accession_states (old_id, old_name, new_id, new_name)
VALUES (10, 'Pending', 15, 'Awaiting Processing'),
       (30, 'Processed', 40, 'Drying'),
       (50, 'Dried', 60, 'In Storage'),
       (70, 'Withdrawn', 75, 'Used Up'),
       (80, 'Nursery', 75, 'Used Up');

DELETE FROM seedbank.accession_state_history h
WHERE (h.old_state_id IN (SELECT old_id FROM obsolete_accession_states)
    OR h.new_state_id IN (SELECT old_id FROM obsolete_accession_states))
  AND COALESCE((SELECT new_id FROM obsolete_accession_states WHERE old_id = h.old_state_id), h.old_state_id)
    = COALESCE((SELECT new_id FROM obsolete_accession_states WHERE old_id = h.new_state_id), h.new_state_id);

DELETE FROM event_log e
WHERE e.event_class = 'com.terraformation.backend.seedbank.event.AccessionStateChangedEventV1'
  AND (e.payload -> 'changedFrom' ->> 'state' IN (SELECT old_name FROM obsolete_accession_states)
    OR e.payload -> 'changedTo' ->> 'state' IN (SELECT old_name FROM obsolete_accession_states))
  AND COALESCE((SELECT new_name FROM obsolete_accession_states WHERE old_name = e.payload -> 'changedFrom' ->> 'state'),
               e.payload -> 'changedFrom' ->> 'state')
    = COALESCE((SELECT new_name FROM obsolete_accession_states WHERE old_name = e.payload -> 'changedTo' ->> 'state'),
               e.payload -> 'changedTo' ->> 'state');

UPDATE seedbank.accessions a
SET state_id = s.new_id
FROM obsolete_accession_states s
WHERE a.state_id = s.old_id;

UPDATE seedbank.accession_state_history h
SET old_state_id = s.new_id
FROM obsolete_accession_states s
WHERE h.old_state_id = s.old_id;

UPDATE seedbank.accession_state_history h
SET new_state_id = s.new_id
FROM obsolete_accession_states s
WHERE h.new_state_id = s.old_id;

UPDATE event_log e
SET payload = jsonb_set(e.payload, '{changedFrom,state}', to_jsonb(s.new_name))
FROM obsolete_accession_states s
WHERE e.event_class = 'com.terraformation.backend.seedbank.event.AccessionStateChangedEventV1'
  AND e.payload -> 'changedFrom' ->> 'state' = s.old_name;

UPDATE event_log e
SET payload = jsonb_set(e.payload, '{changedTo,state}', to_jsonb(s.new_name))
FROM obsolete_accession_states s
WHERE e.event_class = 'com.terraformation.backend.seedbank.event.AccessionStateChangedEventV1'
  AND e.payload -> 'changedTo' ->> 'state' = s.old_name;

DELETE FROM seedbank.accession_states
WHERE id IN (SELECT old_id FROM obsolete_accession_states);

DROP TABLE obsolete_accession_states;
