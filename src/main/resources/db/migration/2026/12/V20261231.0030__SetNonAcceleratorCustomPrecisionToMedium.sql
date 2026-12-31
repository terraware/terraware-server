DELETE FROM tracking.observation_stratum_variability variability
USING tracking.stratum_histories history
JOIN tracking.stratum_plot_selection_parameters parameters ON parameters.stratum_id = history.stratum_id
JOIN tracking.strata strata ON strata.id = parameters.stratum_id
JOIN tracking.planting_sites ps ON ps.id = strata.planting_site_id
LEFT JOIN projects p ON p.id = ps.project_id
WHERE variability.stratum_history_id = history.id
  AND parameters.observation_type_id = 1
  AND parameters.plot_selection_mode_id = 2
  AND p.phase_id IS NULL
  AND NOT EXISTS (
    SELECT 1
    FROM accelerator.project_accelerator_details pad
    WHERE pad.project_id = ps.project_id
  );

DELETE FROM event_log events
USING tracking.stratum_plot_selection_parameters parameters
JOIN tracking.observation_types types ON types.id = parameters.observation_type_id
JOIN tracking.strata strata ON strata.id = parameters.stratum_id
JOIN tracking.planting_sites ps ON ps.id = strata.planting_site_id
LEFT JOIN projects p ON p.id = ps.project_id
WHERE events.event_class = 'com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEventV1'
  AND events.payload ->> 'stratumId' IS NOT NULL
  AND (events.payload ->> 'stratumId')::BIGINT = parameters.stratum_id
  AND events.payload ->> 'observationType' = types.name
  AND parameters.plot_selection_mode_id = 2
  AND p.phase_id IS NULL
  AND NOT EXISTS (
    SELECT 1
    FROM accelerator.project_accelerator_details pad
    WHERE pad.project_id = ps.project_id
  );

WITH updated AS (
    UPDATE tracking.stratum_plot_selection_parameters parameters
    SET plot_selection_mode_id = 1,
        plot_precision_level_id = 3,
        students_t = 1.645,
        error_margin = 15,
        variance = 900,
        num_permanent_plots = CASE WHEN parameters.observation_type_id = 3 THEN 0 ELSE 8 END,
        num_temporary_plots = CASE WHEN parameters.observation_type_id = 3 THEN 11 ELSE 3 END
    FROM tracking.strata strata
    JOIN tracking.planting_sites ps ON ps.id = strata.planting_site_id
    LEFT JOIN projects p ON p.id = ps.project_id
    WHERE parameters.stratum_id = strata.id
      AND parameters.plot_selection_mode_id = 2
      AND p.phase_id IS NULL
      AND NOT EXISTS (
        SELECT 1
        FROM accelerator.project_accelerator_details pad
        WHERE pad.project_id = ps.project_id
      )
    RETURNING parameters.*, ps.organization_id, ps.id AS planting_site_id, strata.name AS stratum_name
), site_operations AS (
    SELECT planting_site_id, nextval('event_log_operation_id_seq') AS operation_id
    FROM (SELECT DISTINCT planting_site_id FROM updated) sites
)
INSERT INTO event_log (created_by, created_time, event_class, payload)
SELECT
    (SELECT id FROM users WHERE email = 'system'),
    CURRENT_TIMESTAMP,
    'com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEventV1',
    json_object(
        'organizationId' VALUE updated.organization_id,
        'plantingSiteId' VALUE updated.planting_site_id,
        'stratumId' VALUE updated.stratum_id,
        'stratumName' VALUE updated.stratum_name,
        'source' VALUE 'Terraformation',
        'operationId' VALUE site_operations.operation_id,
        'observationType' VALUE types.name,
        'changedFrom' VALUE '{}'::JSONB,
        'changedTo' VALUE json_object(
            'mode' VALUE modes.name,
            'plotPrecisionLevel' VALUE levels.name,
            'variance' VALUE updated.variance,
            'studentsT' VALUE updated.students_t,
            'errorMargin' VALUE updated.error_margin
        ),
        'numPermanentPlots' VALUE updated.num_permanent_plots,
        'numTemporaryPlots' VALUE updated.num_temporary_plots
    )::JSONB
FROM updated
JOIN site_operations USING (planting_site_id)
JOIN tracking.observation_types types ON types.id = updated.observation_type_id
JOIN tracking.plot_selection_modes modes ON modes.id = updated.plot_selection_mode_id
JOIN tracking.plot_precision_levels levels ON levels.id = updated.plot_precision_level_id;
