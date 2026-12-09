-- Prevent report content from changing between the safety check and the deletion.
LOCK TABLE accelerator.reports,
    accelerator.report_achievements,
    accelerator.report_auto_calculated_indicators,
    accelerator.report_challenges,
    accelerator.report_common_indicators,
    accelerator.report_photos,
    accelerator.report_project_indicators,
    funder.published_reports
    IN SHARE ROW EXCLUSIVE MODE;

CREATE TEMP TABLE duplicate_quarterly_reports ON COMMIT DROP AS
SELECT id, keeper_id
FROM (
    SELECT id,
           first_value(id) OVER (
               PARTITION BY config_id, date_trunc('quarter', start_date::timestamp)
               ORDER BY CASE status_id
                            WHEN 3 THEN 1 -- Approved
                            WHEN 2 THEN 2 -- Submitted
                            WHEN 4 THEN 3 -- Needs Update
                            WHEN 1 THEN 4 -- Not Submitted
                            WHEN 5 THEN 6 -- Not Needed
                            ELSE 5
                        END,
                        modified_time DESC,
                        id DESC
           ) AS keeper_id
    FROM accelerator.reports
) ranked
WHERE id <> keeper_id;

DO $$
DECLARE
    duplicate record;
BEGIN
    SELECT candidate.id, candidate.keeper_id
    INTO duplicate
    FROM duplicate_quarterly_reports candidate
    JOIN accelerator.reports r ON r.id = candidate.id
    WHERE r.additional_comments IS NOT NULL
       OR r.feedback IS NOT NULL
       OR r.financial_summaries IS NOT NULL
       OR r.highlights IS NOT NULL
       OR r.internal_comment IS NOT NULL
       OR r.submitted_by IS NOT NULL
       OR r.submitted_time IS NOT NULL
       OR EXISTS (SELECT 1 FROM accelerator.report_achievements WHERE report_id = r.id)
       OR EXISTS (SELECT 1 FROM accelerator.report_auto_calculated_indicators WHERE report_id = r.id)
       OR EXISTS (SELECT 1 FROM accelerator.report_challenges WHERE report_id = r.id)
       OR EXISTS (SELECT 1 FROM accelerator.report_common_indicators WHERE report_id = r.id)
       OR EXISTS (SELECT 1 FROM accelerator.report_photos WHERE report_id = r.id)
       OR EXISTS (SELECT 1 FROM accelerator.report_project_indicators WHERE report_id = r.id)
       OR EXISTS (SELECT 1 FROM funder.published_reports WHERE report_id = r.id)
    ORDER BY candidate.id
    LIMIT 1;

    IF FOUND THEN
        RAISE EXCEPTION 'Cannot delete duplicate quarterly report % in favor of %: it has report data',
            duplicate.id, duplicate.keeper_id;
    END IF;
END;
$$;

DELETE FROM accelerator.reports r
USING duplicate_quarterly_reports candidate
WHERE r.id = candidate.id;

CREATE UNIQUE INDEX one_accelerator_report_per_config_quarter
    ON accelerator.reports (config_id, date_trunc('quarter', start_date::timestamp));
