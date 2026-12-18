package com.terraformation.backend.customer.model

import com.terraformation.backend.db.default_schema.AppMessageActionType
import com.terraformation.backend.db.default_schema.AppMessageId
import com.terraformation.backend.db.default_schema.AppPlatform
import com.terraformation.backend.db.default_schema.OrganizationId
import java.net.URI
import java.time.Instant
import java.util.Locale

data class AppMessageModel(
    val id: AppMessageId,
    val content: AppMessageContent,
    val createdTime: Instant,
)

data class AppMessageContent(
    val title: String,
    val body: String,
    val actionType: AppMessageActionType? = null,
    val actionText: String? = null,
    val actionUrl: URI? = null,
    val platforms: List<AppMessagePlatformTarget> = emptyList(),
    val startTime: Instant? = null,
    val endTime: Instant? = null,
    val isActive: Boolean = false,
    val organizationIds: Set<OrganizationId> = emptySet(),
    val translations: Map<Locale, AppMessageTranslation> = emptyMap(),
)

data class AppMessagePlatformTarget(
    val platform: AppPlatform,
    val minimumAppVersion: String? = null,
    val maximumAppVersion: String? = null,
)

data class AppMessageTranslation(
    val title: String,
    val body: String,
    val actionText: String? = null,
)
