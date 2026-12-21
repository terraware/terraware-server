package com.terraformation.backend.customer.db

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.customer.model.AppMessageContent
import com.terraformation.backend.customer.model.AppMessageModel
import com.terraformation.backend.customer.model.AppMessagePlatformTarget
import com.terraformation.backend.customer.model.AppMessageTranslation
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.default_schema.AppMessageActionType
import com.terraformation.backend.db.default_schema.AppPlatform
import com.terraformation.backend.db.default_schema.GlobalRole
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class AppMessageStoreTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser

  private val store by lazy { AppMessageStore(dslContext) }

  @BeforeEach
  fun setUp() {
    insertUserGlobalRole(role = GlobalRole.SuperAdmin)
  }

  @Test
  fun `fetches inactive messages with platform and organization targets and translations`() {
    val organizationId = insertOrganization()
    val id = insertAppMessage(organizationId = organizationId, updateActionText = "Update now")
    insertAppMessageTranslation(
        id,
        Locale.FRENCH,
        "Localized title",
        "Localized body",
        "Localized action text",
    )
    insertAppMessagePlatform(id, AppPlatform.IOS, maximumAppVersion = "2.3")
    insertAppMessagePlatform(id, AppPlatform.Android, minimumAppVersion = "2.0")

    assertEquals(
        listOf(
            AppMessageModel(
                id = id,
                content =
                    AppMessageContent(
                        actionType = AppMessageActionType.UpdateApp,
                        platforms =
                            listOf(
                                AppMessagePlatformTarget(
                                    AppPlatform.IOS,
                                    maximumAppVersion = "2.3",
                                ),
                                AppMessagePlatformTarget(
                                    AppPlatform.Android,
                                    minimumAppVersion = "2.0",
                                ),
                            ),
                        organizationIds = setOf(organizationId),
                        translations =
                            mapOf(
                                Locale.ENGLISH to
                                    AppMessageTranslation(
                                        "Update",
                                        "Update the app.",
                                        "Update now",
                                    ),
                                Locale.FRENCH to
                                    AppMessageTranslation(
                                        "Localized title",
                                        "Localized body",
                                        "Localized action text",
                                    ),
                            ),
                    ),
                createdTime = clock.instant(),
            )
        ),
        store.findAll(),
    )
  }
}
