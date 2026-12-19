package com.terraformation.backend.customer.api

import com.terraformation.backend.api.CustomerEndpoint
import com.terraformation.backend.api.SuccessResponsePayload
import com.terraformation.backend.customer.db.AppMessageStore
import com.terraformation.backend.customer.model.AppMessageModel
import com.terraformation.backend.customer.model.AppMessageTranslation
import com.terraformation.backend.db.default_schema.AppMessageActionType
import com.terraformation.backend.db.default_schema.AppMessageId
import com.terraformation.backend.db.default_schema.AppPlatform
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import java.net.URI
import java.time.Instant
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@CustomerEndpoint
@RequestMapping("/api/v1/appMessages")
@RestController
class AppMessagesController(private val store: AppMessageStore) {
  @GetMapping
  @Operation(summary = "Get active app messages applicable to the current user.")
  fun getMessages(): GetAppMessagesResponsePayload {
    return GetAppMessagesResponsePayload(
        store.findActiveForCurrentUser().map { AppMessagePayload(it) }
    )
  }
}

data class GetAppMessagesResponsePayload(
    @Schema(description = "Global and organization-targeted messages, newest first.")
    val messages: List<AppMessagePayload>
) : SuccessResponsePayload

data class AppMessagePayload(
    val id: AppMessageId,
    val title: String,
    val body: String,
    val actionType: AppMessageActionType?,
    val actionText: String?,
    val actionUrl: URI?,
    @Schema(
        description =
            "Per-platform version ranges. An empty list targets all platforms and versions."
    )
    val platforms: List<AppMessagePlatformPayload>,
    @Schema(description = "Inclusive start of the display window.") val startTime: Instant?,
    @Schema(description = "Exclusive end of the display window.") val endTime: Instant?,
    val createdTime: Instant,
    @Schema(description = "Translated copy keyed by BCP 47 language tag. Base copy is English.")
    val translations: Map<String, AppMessageTranslation>,
) {
  constructor(
      message: AppMessageModel
  ) : this(
      id = message.id,
      title = message.content.title,
      body = message.content.body,
      actionType = message.content.actionType,
      actionText = message.content.actionText,
      actionUrl = message.content.actionUrl,
      platforms =
          message.content.platforms.map {
            AppMessagePlatformPayload(it.platform, it.minimumAppVersion, it.maximumAppVersion)
          },
      startTime = message.content.startTime,
      endTime = message.content.endTime,
      createdTime = message.createdTime,
      translations = message.content.translations.mapKeys { (locale, _) -> locale.toLanguageTag() },
  )
}

data class AppMessagePlatformPayload(
    val platform: AppPlatform,
    @Schema(description = "Inclusive lower app version limit. Null means no lower limit.")
    val minimumAppVersion: String?,
    @Schema(description = "Inclusive upper app version limit. Null means no upper limit.")
    val maximumAppVersion: String?,
)
