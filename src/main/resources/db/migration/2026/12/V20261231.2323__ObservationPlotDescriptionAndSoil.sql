ALTER TABLE tracking.observation_plots
    ADD COLUMN description VARCHAR(50),
    ADD COLUMN soil_assessment TEXT,
    ADD COLUMN soil_type_id INTEGER REFERENCES tracking.soil_types;

UPDATE tracking.observation_plots op
SET description = obd.description,
    soil_assessment = obd.soil_assessment,
    soil_type_id = obd.soil_type_id
FROM tracking.observation_biomass_details obd
WHERE op.observation_id = obd.observation_id
  AND op.monitoring_plot_id = obd.monitoring_plot_id;

CREATE INDEX ON tracking.observation_plots (soil_type_id);

ALTER TABLE tracking.observation_biomass_details
    DROP COLUMN description,
    DROP COLUMN soil_assessment,
    DROP COLUMN soil_type_id;
