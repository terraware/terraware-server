package com.terraformation.backend.customer.api

import com.terraformation.backend.customer.model.AppMessageContent
import com.terraformation.backend.customer.model.AppMessageModel
import com.terraformation.backend.customer.model.AppMessagePlatformTarget
import com.terraformation.backend.customer.model.AppMessageTranslation
import com.terraformation.backend.db.default_schema.AppMessageActionType
import com.terraformation.backend.db.default_schema.AppMessageId
import com.terraformation.backend.db.default_schema.AppPlatform
import java.time.Instant
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
                    actionType = AppMessageActionType.UpdateApp,
                    translations =
                        mapOf(
                            Locale.ENGLISH to
                                AppMessageTranslation(
                                    "New version",
                                    "Update the app.",
                                    "Update now",
                                ),
                            Locale.FRENCH to
                                AppMessageTranslation(
                                    "Nouvelle version",
                                    "Mettez l’application à jour.",
                                    "Mettre à jour",
                                ),
                        ),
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
    assertFalse(json.has("title"), "Top-level title")
    assertFalse(json.has("body"), "Top-level body")
    assertFalse(json.has("actionText"), "Top-level action text")
    assertEquals(
        mapper.readTree(
            """
            {
              "en":{"title":"New version","body":"Update the app.","actionText":"Update now"},
              "fr":{"title":"Nouvelle version","body":"Mettez l’application à jour.","actionText":"Mettre à jour"}
            }
            """
                .trimIndent()
        ),
        json.get("translations"),
        "Translations",
    )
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
