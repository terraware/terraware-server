package com.terraformation.backend.customer.db

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.customer.model.MobileAppMessageContent
import com.terraformation.backend.customer.model.MobileAppMessageModel
import com.terraformation.backend.customer.model.MobileAppMessageTranslation
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.default_schema.GlobalRole
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class MobileAppMessageStoreTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser

  private val store by lazy { MobileAppMessageStore(dslContext) }

  @BeforeEach
  fun setUp() {
    insertUserGlobalRole(role = GlobalRole.SuperAdmin)
  }

  @Test
  fun `fetches inactive messages with organization targets and translations`() {
    val organizationId = insertOrganization()
    val id = insertMobileAppMessage(organizationId = organizationId, locale = Locale.FRENCH)

    assertEquals(
        listOf(
            MobileAppMessageModel(
                id = id,
                content =
                    MobileAppMessageContent(
                        title = "Update",
                        body = "Update the app.",
                        organizationIds = setOf(organizationId),
                        translations =
                            mapOf(
                                Locale.FRENCH to
                                    MobileAppMessageTranslation("Localized title", "Localized body")
                            ),
                    ),
                createdTime = clock.instant(),
            )
        ),
        store.findAll(),
    )
  }
}
