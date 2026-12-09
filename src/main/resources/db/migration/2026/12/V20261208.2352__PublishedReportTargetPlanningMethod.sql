ALTER TABLE funder.published_reports
    ADD COLUMN target_planning_method_id INTEGER NOT NULL DEFAULT 1
        REFERENCES accelerator.report_target_planning_methods;

CREATE INDEX ON funder.published_reports (target_planning_method_id);
