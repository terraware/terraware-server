package com.terraformation.backend.accelerator.event

import com.terraformation.backend.accelerator.model.ReportingChange
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.UserId

data class PartnerProjectIndicatorUpdatedEvent(
    val actorName: String,
    val changes: List<ReportingChange>,
    val indicatorName: String,
    val projectId: ProjectId,
    val actorId: UserId,
)
