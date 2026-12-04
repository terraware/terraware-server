package com.terraformation.backend.accelerator.event

import com.terraformation.backend.accelerator.model.ReportingChange
import com.terraformation.backend.db.default_schema.ProjectId

data class PartnerReportSettingsUpdatedEvent(
    val actorName: String,
    val changes: List<ReportingChange>,
    val projectId: ProjectId,
)
