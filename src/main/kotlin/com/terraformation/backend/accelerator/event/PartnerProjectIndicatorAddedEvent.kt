package com.terraformation.backend.accelerator.event

import com.terraformation.backend.db.default_schema.ProjectId

data class PartnerProjectIndicatorAddedEvent(
    val actorName: String,
    val indicatorName: String,
    val projectId: ProjectId,
)
