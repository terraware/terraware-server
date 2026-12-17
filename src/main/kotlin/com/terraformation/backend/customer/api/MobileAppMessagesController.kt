package com.terraformation.backend.customer.api

import com.terraformation.backend.api.CustomerEndpoint
import com.terraformation.backend.api.SuccessResponsePayload
import com.terraformation.backend.customer.db.MobileAppMessageStore
import com.terraformation.backend.customer.model.MobileAppMessageModel
import com.terraformation.backend.customer.model.MobileAppMessageTranslation
import com.terraformation.backend.db.default_schema.MobileAppMessageActionType
import com.terraformation.backend.db.default_schema.MobileAppMessageId
import com.terraformation.backend.db.default_schema.MobilePlatform
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import java.net.URI
import java.time.Instant
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@CustomerEndpoint
@RequestMapping("/api/v1/mobileAppMessages")
@RestController
class MobileAppMessagesController(private val store: MobileAppMessageStore) {
  @GetMapping
  @Operation(summary = "Get active mobile app messages applicable to the current user.")
  fun getMessages(): GetMobileAppMessagesResponsePayload {
    return GetMobileAppMessagesResponsePayload(
        store.findActiveForCurrentUser().map { MobileAppMessagePayload(it) }
    )
  }
}

data class GetMobileAppMessagesResponsePayload(
    @Schema(description = "Global and organization-targeted messages, newest first.")
    val messages: List<MobileAppMessagePayload>
) : SuccessResponsePayload

data class MobileAppMessagePayload(
    val id: MobileAppMessageId,
    val title: String,
    val body: String,
    val actionType: MobileAppMessageActionType?,
    val actionText: String?,
    val actionUrl: URI?,
    @Schema(description = "If unset, applies to all mobile platforms.")
    val platform: MobilePlatform?,
    @Schema(description = "Inclusive lower app version limit.") val minimumAppVersion: String?,
    @Schema(description = "Inclusive upper app version limit.") val maximumAppVersion: String?,
    @Schema(description = "Inclusive start of the display window.") val startTime: Instant?,
    @Schema(description = "Exclusive end of the display window.") val endTime: Instant?,
    val createdTime: Instant,
    @Schema(description = "Translated copy keyed by BCP 47 language tag. Base copy is English.")
    val translations: Map<String, MobileAppMessageTranslation>,
) {
  constructor(
      message: MobileAppMessageModel
  ) : this(
      id = message.id,
      title = message.content.title,
      body = message.content.body,
      actionType = message.content.actionType,
      actionText = message.content.actionText,
      actionUrl = message.content.actionUrl,
      platform = message.content.platform,
      minimumAppVersion = message.content.minimumAppVersion,
      maximumAppVersion = message.content.maximumAppVersion,
      startTime = message.content.startTime,
      endTime = message.content.endTime,
      createdTime = message.createdTime,
      translations = message.content.translations.mapKeys { (locale, _) -> locale.toLanguageTag() },
  )
}
