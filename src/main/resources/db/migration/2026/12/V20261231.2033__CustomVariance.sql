ALTER TABLE tracking.stratum_plot_selection_parameters
    ADD COLUMN custom_variance NUMERIC;

UPDATE tracking.stratum_plot_selection_parameters
SET custom_variance = variance
WHERE plot_selection_mode_id = 2;

ALTER TABLE tracking.stratum_plot_selection_parameters
    ADD CHECK ((plot_selection_mode_id = 2) = (custom_variance IS NOT NULL));
