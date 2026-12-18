-- Constraints using this function rely on the referenced rows never changing organizations.
CREATE FUNCTION organization_id_of(table_name REGCLASS, id BIGINT)
    RETURNS BIGINT AS $$
DECLARE
    result BIGINT;
BEGIN
    EXECUTE format('SELECT organization_id FROM %s WHERE id = $1', table_name) INTO result USING id;
    RETURN result;
END;
$$ LANGUAGE plpgsql STABLE;

-- Keep the constraint NOT VALID so pg_dump restores it after loading the referenced tables.
ALTER TABLE seedbank.accessions
    ADD CONSTRAINT accession_species_matches_facility
        CHECK (
            species_id IS NULL OR
            (organization_id_of('species', species_id) =
             organization_id_of('facilities', facility_id)) IS TRUE
        )
        NOT VALID;
