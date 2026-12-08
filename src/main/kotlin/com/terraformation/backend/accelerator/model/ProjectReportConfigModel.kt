package com.terraformation.backend.accelerator.model

import com.terraformation.backend.db.accelerator.ProjectReportConfigId
import com.terraformation.backend.db.accelerator.ReportTargetPlanningMethod
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_ACCELERATOR_DETAILS
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_REPORT_CONFIGS
import com.terraformation.backend.db.default_schema.ProjectId
import java.net.URI
import java.time.LocalDate
import org.jooq.Record

data class ExistingProjectReportConfigModel(
    val id: ProjectReportConfigId,
    val projectId: ProjectId,
    val reportingStartDate: LocalDate,
    val reportingEndDate: LocalDate?,
    val logframeUrl: URI?,
    val targetPlanningMethod: ReportTargetPlanningMethod,
) {
  companion object {
    fun of(record: Record): ExistingProjectReportConfigModel =
        with(PROJECT_REPORT_CONFIGS) {
          ExistingProjectReportConfigModel(
              id = record[ID]!!,
              projectId = record[PROJECT_ID]!!,
              reportingStartDate = record[REPORTING_START_DATE]!!,
              reportingEndDate = record[REPORTING_END_DATE],
              logframeUrl = record[PROJECT_ACCELERATOR_DETAILS.LOGFRAME_URL],
              targetPlanningMethod = record[TARGET_PLANNING_METHOD_ID]!!,
          )
        }
  }
}
