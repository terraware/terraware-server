package com.terraformation.backend.eventlog.api

import com.terraformation.backend.db.default_schema.EventLogId
import com.terraformation.backend.db.default_schema.UserId
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant

data class EventLogEntryPayload(
    val action: EventActionPayload,
    @Schema(description = "ID shared by all actions from the same event.") //
    val eventId: EventLogId,
    val subject: EventSubjectPayload,
    val timestamp: Instant,
    val userId: UserId,
    val userName: String,
)
