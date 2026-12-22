ALTER TABLE tracking.observation_biomass_species
    ALTER COLUMN is_invasive DROP NOT NULL,
    ALTER COLUMN is_threatened DROP NOT NULL,
    DROP CONSTRAINT species_identifier,
    ADD CONSTRAINT species_identifier CHECK (species_id IS NULL OR scientific_name IS NULL);

CREATE UNIQUE INDEX observation_biomass_species_unknown_idx
    ON tracking.observation_biomass_species (observation_id)
    WHERE species_id IS NULL AND scientific_name IS NULL;

-- Growth forms: 1 = tree, 2 = shrub, 3 = stem. Plant origins: 1 = planted, 2 = pre-existing.
ALTER TABLE tracking.recorded_trees
    ADD FOREIGN KEY (observation_id, monitoring_plot_id)
        REFERENCES tracking.observation_plots (observation_id, monitoring_plot_id) ON DELETE CASCADE,
    ALTER COLUMN tree_growth_form_id DROP NOT NULL,
    DROP CONSTRAINT growth_form_specific_data,
    ADD CONSTRAINT growth_form_specific_data CHECK (
        CASE
            WHEN tree_growth_form_id IS NULL THEN
                gps_coordinates IS NOT NULL
                AND stem_number = 1
                AND plant_origin_id IS NOT NULL
                AND (plant_origin_id = 1 OR (plant_origin_id = 2 AND NOT is_dead))
                AND bole_height_m IS NULL
                AND diameter_at_breast_height_cm IS NULL
                AND point_of_measurement_m IS NULL
                AND height_m IS NULL
                AND shrub_diameter_cm IS NULL
                AND tree_crown_diameter_cm IS NULL
            WHEN tree_growth_form_id IN (1, 3) THEN
                diameter_at_breast_height_cm IS NOT NULL
                AND point_of_measurement_m IS NOT NULL
                AND shrub_diameter_cm IS NULL
                AND (tree_growth_form_id = 3 OR stem_number = 1)
            WHEN tree_growth_form_id = 2 THEN
                bole_height_m IS NULL
                AND diameter_at_breast_height_cm IS NULL
                AND point_of_measurement_m IS NULL
                AND height_m IS NULL
                AND shrub_diameter_cm IS NOT NULL
                AND stem_number = 1
            ELSE FALSE
        END
    );
