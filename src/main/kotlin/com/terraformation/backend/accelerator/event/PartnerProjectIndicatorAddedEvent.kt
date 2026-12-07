package com.terraformation.backend.accelerator.event

import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.UserId

data class PartnerProjectIndicatorAddedEvent(
    val actorName: String,
    val indicatorName: String,
    val projectId: ProjectId,
    val actorId: UserId,
)
