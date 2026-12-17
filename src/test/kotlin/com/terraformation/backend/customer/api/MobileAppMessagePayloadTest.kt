package com.terraformation.backend.customer.api

import com.terraformation.backend.customer.model.MobileAppMessageContent
import com.terraformation.backend.customer.model.MobileAppMessageModel
import com.terraformation.backend.db.default_schema.MobileAppMessageActionType
import com.terraformation.backend.db.default_schema.MobileAppMessageId
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper

class MobileAppMessagePayloadTest {
  @Test
  fun `serializes an Update App action without a URL`() {
    val message =
        MobileAppMessageModel(
            id = MobileAppMessageId(1),
            content =
                MobileAppMessageContent(
                    title = "New version",
                    body = "Update the app.",
                    actionType = MobileAppMessageActionType.UpdateApp,
                    actionText = "Update now",
                ),
            createdTime = Instant.EPOCH,
        )
    val json = jacksonObjectMapper().valueToTree<JsonNode>(MobileAppMessagePayload(message))

    assertEquals("Update App", json.get("actionType").stringValue(), "Action type")
    assertEquals("Update now", json.get("actionText").stringValue(), "Action text")
    assertTrue(json.get("actionUrl").isNull, "Action URL")
  }
}
