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
    val id = insertAppMessage(organizationId = organizationId)
    insertAppMessageTranslation(id, Locale.FRENCH, "Localized title", "Localized body")
    insertAppMessagePlatform(id, AppPlatform.Android, maximumAppVersion = "2.3")
    val createdTime = clock.instant()
    clock.instant = createdTime.plusSeconds(3600)
    val content =
        AppMessageContent(
            translations =
                mapOf(
                    Locale.ENGLISH to
                        AppMessageTranslation("Welcome", "Welcome back.", "Update now")
                ),
            actionType = AppMessageActionType.UpdateApp,
            platforms =
                listOf(AppMessagePlatformTarget(AppPlatform.IOS, minimumAppVersion = "2.0")),
            isActive = true,
        )

    store.update(id, content)

    assertEquals(AppMessageModel(id, content, createdTime), store.fetchOne(id))
    assertTableEquals(
        AppMessagesRecord(
            actionTypeId = AppMessageActionType.UpdateApp,
            createdBy = inserted.userId,
            createdTime = createdTime,
            id = id,
            isActive = true,
            modifiedBy = inserted.userId,
            modifiedTime = clock.instant(),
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
    assertTableEquals(
        AppMessageTranslationsRecord(
            actionText = "Update now",
            body = "Welcome back.",
            locale = Locale.ENGLISH,
            messageId = id,
            title = "Welcome",
        )
    )
  }

  @Test
  fun `deletes only the selected message and its related records`() {
    val keepId = insertAppMessage()
    val organizationId = insertOrganization()
    val deleteId = insertAppMessage(organizationId = organizationId)
    insertAppMessageTranslation(deleteId, Locale.FRENCH, "Localized title", "Localized body")
    insertAppMessagePlatform(deleteId, AppPlatform.Android)

    store.delete(deleteId)

    assertThrows<AppMessageNotFoundException> { store.fetchOne(deleteId) }
    assertEquals(listOf(keepId), store.findAll().map { it.id })
    assertTableEmpty(APP_MESSAGE_ORGANIZATIONS)
    assertTableEmpty(APP_MESSAGE_PLATFORMS)
    assertTableEquals(
        AppMessageTranslationsRecord(
            body = "Update the app.",
            locale = Locale.ENGLISH,
            messageId = keepId,
            title = "Update",
        )
    )
  }

  @Test
  fun `fetches active messages for all of the current user's memberships and global messages`() {
    val globalMessage = insertAppMessage(isActive = true)
    val firstOrganization = insertOrganization()
    insertOrganizationUser()
    clock.instant = clock.instant().plusSeconds(1)
    val firstMessage = insertAppMessage(isActive = true, organizationId = firstOrganization)
    insertAppMessage(organizationId = firstOrganization)

    val secondOrganization = insertOrganization()
    insertOrganizationUser()
    clock.instant = clock.instant().plusSeconds(1)
    val secondMessage = insertAppMessage(isActive = true, organizationId = secondOrganization)
    insertAppMessageTranslation(secondMessage, Locale.FRENCH, "Localized title", "Localized body")
    val otherOrganization = insertOrganization()
    insertAppMessage(isActive = true, organizationId = otherOrganization)

    val messages = store.findActiveForCurrentUser()

    assertEquals(listOf(secondMessage, firstMessage, globalMessage), messages.map { it.id })
    assertEquals(
        mapOf(
            Locale.ENGLISH to AppMessageTranslation("Update", "Update the app."),
            Locale.FRENCH to AppMessageTranslation("Localized title", "Localized body"),
        ),
        messages.first().content.translations,
    )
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

  @Test
  fun `creates a message with targets and translated action text`() {
    val organizationId = insertOrganization()
    val url = URI.create("https://apps.apple.com/")
    val english = AppMessageTranslation("Update", "Update the app.", "Update now")
    val french = AppMessageTranslation("Titre", "Corps", "Mettre à jour")
    val content =
        AppMessageContent(
            actionType = AppMessageActionType.OpenURL,
            actionUrl = url,
            platforms =
                listOf(AppMessagePlatformTarget(AppPlatform.Android, maximumAppVersion = "2.4")),
            organizationIds = setOf(organizationId),
            translations =
                mapOf(Locale.ENGLISH to english, Locale.FRENCH to french.copy(actionText = null)),
        )

    assertThrows<IllegalArgumentException> { store.create(content) }
    assertEquals(
        "Open URL requires an action URL.",
        assertThrows<IllegalArgumentException> { store.create(content.copy(actionUrl = null)) }
            .message,
    )
    val id =
        store.create(content.copy(translations = content.translations + (Locale.FRENCH to french)))

    assertTableEquals(
        AppMessagesRecord(
            actionTypeId = AppMessageActionType.OpenURL,
            actionUrl = url,
            createdBy = inserted.userId,
            createdTime = clock.instant(),
            id = id,
            isActive = false,
            modifiedBy = inserted.userId,
            modifiedTime = clock.instant(),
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
        listOf(
            AppMessageTranslationsRecord(
                actionText = "Update now",
                body = "Update the app.",
                locale = Locale.ENGLISH,
                messageId = id,
                title = "Update",
            ),
            AppMessageTranslationsRecord(
                actionText = "Mettre à jour",
                body = "Corps",
                locale = Locale.FRENCH,
                messageId = id,
                title = "Titre",
            ),
        )
    )
  }

  @Test
  fun `creates an update app action with translated text and no URL`() {
    val english = AppMessageTranslation("Update", "Update the app.", "Update now")
    val french = AppMessageTranslation("Titre", "Corps", "Mettre à jour")
    val content =
        AppMessageContent(
            actionType = AppMessageActionType.UpdateApp,
            translations =
                mapOf(Locale.ENGLISH to english, Locale.FRENCH to french.copy(actionText = null)),
        )

    assertThrows<IllegalArgumentException> { store.create(content) }
    val translated = content.copy(translations = content.translations + (Locale.FRENCH to french))
    assertThrows<IllegalArgumentException> {
      store.create(translated.copy(actionUrl = URI.create("https://example.com/")))
    }
    store.create(translated)
    assertEquals(translated, store.findAll().single().content)
  }

  @Test
  fun `rejects messages without English text or with action text but no action`() {
    val french = AppMessageTranslation("Titre", "Corps")
    val english = AppMessageTranslation("Title", "Body", actionText = "")
    val content = AppMessageContent(translations = mapOf(Locale.FRENCH to french))

    assertEquals(
        "The English title and body are required.",
        assertThrows<IllegalArgumentException> { store.create(content) }.message,
    )
    val missingTitle =
        content.copy(translations = mapOf(Locale.ENGLISH to english.copy(title = "")))
    assertEquals(
        "A translation needs both a title and a body.",
        assertThrows<IllegalArgumentException> { store.create(missingTitle) }.message,
    )
    assertThrows<IllegalArgumentException> {
      store.create(content.copy(translations = content.translations + (Locale.ENGLISH to english)))
    }
    assertTableEmpty(APP_MESSAGES)
  }
}
