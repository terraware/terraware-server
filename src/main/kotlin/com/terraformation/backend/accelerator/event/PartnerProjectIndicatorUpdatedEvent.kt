package com.terraformation.backend.accelerator.event

import com.terraformation.backend.accelerator.model.ReportingChange
import com.terraformation.backend.db.default_schema.ProjectId

data class PartnerProjectIndicatorUpdatedEvent(
    val actorName: String,
    val changes: List<ReportingChange>,
    val indicatorName: String,
    val projectId: ProjectId,
)
