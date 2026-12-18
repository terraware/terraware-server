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
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGES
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
    val id = insertAppMessage(organizationId = organizationId, locale = Locale.FRENCH)
    insertAppMessagePlatform(id, AppPlatform.IOS, maximumAppVersion = "2.3")
    insertAppMessagePlatform(id, AppPlatform.Android, minimumAppVersion = "2.0")
    with(APP_MESSAGES) {
      dslContext
          .update(this)
          .set(ACTION_TYPE_ID, AppMessageActionType.UpdateApp)
          .set(ACTION_TEXT, "Update now")
          .where(ID.eq(id))
          .execute()
    }

    assertEquals(
        listOf(
            AppMessageModel(
                id = id,
                content =
                    AppMessageContent(
                        title = "Update",
                        body = "Update the app.",
                        actionType = AppMessageActionType.UpdateApp,
                        actionText = "Update now",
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
                                Locale.FRENCH to
                                    AppMessageTranslation("Localized title", "Localized body")
                            ),
                    ),
                createdTime = clock.instant(),
            )
        ),
        store.findAll(),
    )
  }
}
