package com.terraformation.backend.customer.api

import com.terraformation.backend.customer.model.AppMessageContent
import com.terraformation.backend.customer.model.AppMessageModel
import com.terraformation.backend.customer.model.AppMessagePlatformTarget
import com.terraformation.backend.db.default_schema.AppMessageActionType
import com.terraformation.backend.db.default_schema.AppMessageId
import com.terraformation.backend.db.default_schema.AppPlatform
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper

class AppMessagePayloadTest {
  @Test
  fun `serializes an Update App action and its per-platform version ranges`() {
    val message =
        AppMessageModel(
            id = AppMessageId(1),
            content =
                AppMessageContent(
                    title = "New version",
                    body = "Update the app.",
                    actionType = AppMessageActionType.UpdateApp,
                    actionText = "Update now",
                    platforms =
                        listOf(
                            AppMessagePlatformTarget(AppPlatform.IOS, maximumAppVersion = "2.3"),
                            AppMessagePlatformTarget(
                                AppPlatform.Android,
                                minimumAppVersion = "2.1",
                            ),
                        ),
                ),
            createdTime = Instant.EPOCH,
        )
    val mapper = jacksonObjectMapper()
    val json = mapper.valueToTree<JsonNode>(AppMessagePayload(message))

    assertEquals("Update App", json.get("actionType").stringValue(), "Action type")
    assertEquals("Update now", json.get("actionText").stringValue(), "Action text")
    assertTrue(json.get("actionUrl").isNull, "Action URL")
    assertEquals(
        mapper.readTree(
            """
            [
              {"platform":"iOS","minimumAppVersion":null,"maximumAppVersion":"2.3"},
              {"platform":"Android","minimumAppVersion":"2.1","maximumAppVersion":null}
            ]
            """
                .trimIndent()
        ),
        json.get("platforms"),
        "Platform targets",
    )
  }
}
