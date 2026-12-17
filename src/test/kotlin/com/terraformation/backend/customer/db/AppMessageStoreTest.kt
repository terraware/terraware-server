package com.terraformation.backend.customer.db

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.customer.model.AppMessageContent
import com.terraformation.backend.customer.model.AppMessageModel
import com.terraformation.backend.customer.model.AppMessagePlatformTarget
import com.terraformation.backend.customer.model.AppMessageTranslation
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.AppMessageNotFoundException
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.default_schema.AppMessageActionType
import com.terraformation.backend.db.default_schema.AppPlatform
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.default_schema.tables.records.AppMessageOrganizationsRecord
import com.terraformation.backend.db.default_schema.tables.records.AppMessagePlatformsRecord
import com.terraformation.backend.db.default_schema.tables.records.AppMessageTranslationsRecord
import com.terraformation.backend.db.default_schema.tables.records.AppMessagesRecord
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGES
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGE_ORGANIZATIONS
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGE_PLATFORMS
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGE_TRANSLATIONS
import java.net.URI
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class AppMessageStoreTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser

  private val store by lazy { AppMessageStore(dslContext, clock) }

  @BeforeEach
  fun setUp() {
    insertUserGlobalRole(role = GlobalRole.SuperAdmin)
  }

  @Test
  fun `updates the copy and removes cleared targets and translations`() {
    val organizationId = insertOrganization()
    val id = insertAppMessage(organizationId = organizationId, locale = Locale.FRENCH)
    insertAppMessagePlatform(id, AppPlatform.Android, maximumAppVersion = "2.3")
    val createdTime = clock.instant()
    clock.instant = createdTime.plusSeconds(3600)
    val content =
        AppMessageContent(
            title = "Welcome",
            body = "Welcome back.",
            actionType = AppMessageActionType.UpdateApp,
            actionText = "Update now",
            platforms =
                listOf(AppMessagePlatformTarget(AppPlatform.IOS, minimumAppVersion = "2.0")),
            isActive = true,
        )

    store.update(id, content)

    assertEquals(AppMessageModel(id, content, createdTime), store.fetchOne(id))
    assertTableEquals(
        AppMessagesRecord(
            actionText = "Update now",
            actionTypeId = AppMessageActionType.UpdateApp,
            body = content.body,
            createdBy = inserted.userId,
            createdTime = createdTime,
            id = id,
            isActive = true,
            modifiedBy = inserted.userId,
            modifiedTime = clock.instant(),
            title = content.title,
        )
    )
    assertTableEmpty(APP_MESSAGE_ORGANIZATIONS)
    assertTableEquals(
        AppMessagePlatformsRecord(
            messageId = id,
            minimumAppVersion = "2.0",
            platformId = AppPlatform.IOS,
        )
    )
    assertTableEmpty(APP_MESSAGE_TRANSLATIONS)
  }

  @Test
  fun `deletes only the selected message and its related records`() {
    val keepId = insertAppMessage()
    val organizationId = insertOrganization()
    val deleteId = insertAppMessage(organizationId = organizationId, locale = Locale.FRENCH)
    insertAppMessagePlatform(deleteId, AppPlatform.Android)

    store.delete(deleteId)

    assertThrows<AppMessageNotFoundException> { store.fetchOne(deleteId) }
    assertEquals(listOf(keepId), store.findAll().map { it.id })
    assertTableEmpty(APP_MESSAGE_ORGANIZATIONS)
    assertTableEmpty(APP_MESSAGE_PLATFORMS)
    assertTableEmpty(APP_MESSAGE_TRANSLATIONS)
  }

  @Test
  fun `fetches active messages for all of the current user's memberships and global messages`() {
    val globalMessage = insertMobileAppMessage(isActive = true)
    val firstOrganization = insertOrganization()
    insertOrganizationUser()
    clock.instant = clock.instant().plusSeconds(1)
    val firstMessage = insertMobileAppMessage(isActive = true, organizationId = firstOrganization)
    insertMobileAppMessage(organizationId = firstOrganization)

    val secondOrganization = insertOrganization()
    insertOrganizationUser()
    clock.instant = clock.instant().plusSeconds(1)
    val secondMessage =
        insertMobileAppMessage(
            isActive = true,
            organizationId = secondOrganization,
            locale = Locale.FRENCH,
        )
    val otherOrganization = insertOrganization()
    insertMobileAppMessage(isActive = true, organizationId = otherOrganization)

    val messages = store.findActiveForCurrentUser()

    assertEquals(listOf(secondMessage, firstMessage, globalMessage), messages.map { it.id })
    assertEquals(
        mapOf(Locale.FRENCH to MobileAppMessageTranslation("Localized title", "Localized body")),
        messages.first().content.translations,
    )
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

  @Test
  fun `creates a message with targets and translated action text`() {
    val organizationId = insertOrganization()
    val url = URI.create("https://apps.apple.com/")
    val content =
        AppMessageContent(
            title = "Update",
            body = "Update the app.",
            actionType = AppMessageActionType.OpenURL,
            actionText = "Update now",
            actionUrl = url,
            platforms =
                listOf(AppMessagePlatformTarget(AppPlatform.Android, maximumAppVersion = "2.4")),
            organizationIds = setOf(organizationId),
            translations = mapOf(Locale.FRENCH to AppMessageTranslation("Titre", "Corps")),
        )

    assertThrows<IllegalArgumentException> { store.create(content) }
    assertThrows<IllegalArgumentException> { store.create(content.copy(actionUrl = null)) }
    val id =
        store.create(
            content.copy(
                translations =
                    mapOf(
                        Locale.FRENCH to AppMessageTranslation("Titre", "Corps", "Mettre à jour")
                    ),
            )
        )

    assertTableEquals(
        AppMessagesRecord(
            actionText = "Update now",
            actionTypeId = AppMessageActionType.OpenURL,
            actionUrl = url,
            body = content.body,
            createdBy = inserted.userId,
            createdTime = clock.instant(),
            id = id,
            isActive = false,
            modifiedBy = inserted.userId,
            modifiedTime = clock.instant(),
            title = content.title,
        )
    )
    assertTableEquals(
        AppMessageOrganizationsRecord(messageId = id, organizationId = organizationId)
    )
    assertTableEquals(
        AppMessagePlatformsRecord(
            maximumAppVersion = "2.4",
            messageId = id,
            platformId = AppPlatform.Android,
        )
    )
    assertTableEquals(
        AppMessageTranslationsRecord(
            actionText = "Mettre à jour",
            body = "Corps",
            locale = Locale.FRENCH,
            messageId = id,
            title = "Titre",
        )
    )
  }

  @Test
  fun `creates an update app action with translated text and no URL`() {
    val content =
        AppMessageContent(
            title = "Update",
            body = "Update the app.",
            actionType = AppMessageActionType.UpdateApp,
            actionText = "Update now",
            translations = mapOf(Locale.FRENCH to AppMessageTranslation("Titre", "Corps")),
        )

    assertThrows<IllegalArgumentException> { store.create(content) }
    val translated =
        content.copy(
            translations =
                mapOf(Locale.FRENCH to AppMessageTranslation("Titre", "Corps", "Mettre à jour"))
        )
    assertThrows<IllegalArgumentException> {
      store.create(translated.copy(actionUrl = URI.create("https://example.com/")))
    }
    store.create(translated)
    assertEquals(translated, store.findAll().single().content)
  }
}
