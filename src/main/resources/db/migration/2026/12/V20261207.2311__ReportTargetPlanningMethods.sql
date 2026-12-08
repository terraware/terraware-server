CREATE TABLE accelerator.report_target_planning_methods (
    id INTEGER PRIMARY KEY,
    name TEXT NOT NULL UNIQUE
);

INSERT INTO accelerator.report_target_planning_methods (id, name)
VALUES (1, 'End Date'),
       (2, 'Year by Year');

ALTER TABLE accelerator.project_report_configs
    ALTER COLUMN reporting_end_date DROP NOT NULL,
    ADD COLUMN target_planning_method_id INTEGER NOT NULL DEFAULT 1
        REFERENCES accelerator.report_target_planning_methods,
    ADD CHECK (target_planning_method_id <> 1 OR reporting_end_date IS NOT NULL);
