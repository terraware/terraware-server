package com.terraformation.backend.customer.model

import com.terraformation.backend.db.default_schema.MobileAppMessageActionType
import com.terraformation.backend.db.default_schema.MobileAppMessageId
import com.terraformation.backend.db.default_schema.MobilePlatform
import com.terraformation.backend.db.default_schema.OrganizationId
import java.net.URI
import java.time.Instant
import java.util.Locale

data class MobileAppMessageModel(
    val id: MobileAppMessageId,
    val content: MobileAppMessageContent,
    val createdTime: Instant,
)

data class MobileAppMessageContent(
    val title: String,
    val body: String,
    val actionType: MobileAppMessageActionType? = null,
    val actionText: String? = null,
    val actionUrl: URI? = null,
    val platform: MobilePlatform? = null,
    val minimumAppVersion: String? = null,
    val maximumAppVersion: String? = null,
    val startTime: Instant? = null,
    val endTime: Instant? = null,
    val isActive: Boolean = false,
    val organizationIds: Set<OrganizationId> = emptySet(),
    val translations: Map<Locale, MobileAppMessageTranslation> = emptyMap(),
)

data class MobileAppMessageTranslation(
    val title: String,
    val body: String,
    val actionText: String? = null,
)
