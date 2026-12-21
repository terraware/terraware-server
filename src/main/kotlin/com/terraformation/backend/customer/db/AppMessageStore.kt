package com.terraformation.backend.customer.db

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.model.AppMessageContent
import com.terraformation.backend.customer.model.AppMessageModel
import com.terraformation.backend.customer.model.AppMessagePlatformTarget
import com.terraformation.backend.customer.model.AppMessageTranslation
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.AppMessageNotFoundException
import com.terraformation.backend.db.default_schema.AppMessageActionType
import com.terraformation.backend.db.default_schema.AppMessageId
import com.terraformation.backend.db.default_schema.tables.records.AppMessagesRecord
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGES
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGE_ORGANIZATIONS
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGE_PLATFORMS
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGE_TRANSLATIONS
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATION_USERS
import jakarta.inject.Named
import java.time.Clock
import java.util.Locale
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL

@Named
class AppMessageStore(private val dslContext: DSLContext, private val clock: Clock) {
  companion object {
    val supportedLocales = listOf(Locale.ENGLISH, Locale.of("es"), Locale.FRENCH)
  }

  fun findAll(): List<AppMessageModel> {
    requirePermissions { manageAppMessages() }
    return findByCondition(DSL.noCondition())
  }

  fun findActiveForCurrentUser(): List<AppMessageModel> {
    val userId = currentUser().userId
    val memberships =
        with(ORGANIZATION_USERS) {
          DSL.select(ORGANIZATION_ID).from(this).where(USER_ID.eq(userId))
        }
    val audience =
        with(APP_MESSAGE_ORGANIZATIONS) {
          val targets = MESSAGE_ID.eq(APP_MESSAGES.ID)
          DSL.notExists(DSL.selectOne().from(this).where(targets))
              .or(
                  DSL.exists(
                      DSL.selectOne().from(this).where(targets, ORGANIZATION_ID.`in`(memberships))
                  )
              )
        }

    return findByCondition(APP_MESSAGES.IS_ACTIVE.isTrue.and(audience))
  }

  fun fetchOne(id: AppMessageId): AppMessageModel {
    requirePermissions { manageAppMessages() }
    return findByCondition(APP_MESSAGES.ID.eq(id)).singleOrNull()
        ?: throw AppMessageNotFoundException(id)
  }

  fun create(content: AppMessageContent): AppMessageId {
    requirePermissions { manageAppMessages() }
    validate(content)
    val now = clock.instant()
    val userId = currentUser().userId

    return dslContext.transactionResult { _ ->
      val message =
          dslContext.newRecord(APP_MESSAGES).apply {
            setContent(content)
            createdBy = userId
            createdTime = now
            modifiedBy = userId
            modifiedTime = now
            insert()
          }
      val id = message.id!!
      insertTargetsAndTranslations(id, content)
      id
    }
  }

  fun update(id: AppMessageId, content: AppMessageContent) {
    requirePermissions { manageAppMessages() }
    validate(content)

    dslContext.transaction { _ ->
      val message =
          dslContext.selectFrom(APP_MESSAGES).where(APP_MESSAGES.ID.eq(id)).forUpdate().fetchOne()
              ?: throw AppMessageNotFoundException(id)
      message.setContent(content)
      message.modifiedBy = currentUser().userId
      message.modifiedTime = clock.instant()
      message.update()

      with(APP_MESSAGE_ORGANIZATIONS) {
        dslContext.deleteFrom(this).where(MESSAGE_ID.eq(id)).execute()
      }
      with(APP_MESSAGE_PLATFORMS) {
        dslContext.deleteFrom(this).where(MESSAGE_ID.eq(id)).execute()
      }
      with(APP_MESSAGE_TRANSLATIONS) {
        dslContext.deleteFrom(this).where(MESSAGE_ID.eq(id)).execute()
      }
      insertTargetsAndTranslations(id, content)
    }
  }

  fun delete(id: AppMessageId) {
    requirePermissions { manageAppMessages() }
    val deleted = dslContext.deleteFrom(APP_MESSAGES).where(APP_MESSAGES.ID.eq(id)).execute()
    if (deleted == 0) {
      throw AppMessageNotFoundException(id)
    }
  }

  private fun AppMessagesRecord.setContent(content: AppMessageContent) {
    actionTypeId = content.actionType
    actionUrl = content.actionUrl
    startTime = content.startTime
    endTime = content.endTime
    isActive = content.isActive
  }

  private fun insertTargetsAndTranslations(id: AppMessageId, content: AppMessageContent) {
    with(APP_MESSAGE_PLATFORMS) {
      content.platforms.forEach { target ->
        dslContext
            .insertInto(this, MESSAGE_ID, PLATFORM_ID, MINIMUM_APP_VERSION, MAXIMUM_APP_VERSION)
            .values(id, target.platform, target.minimumAppVersion, target.maximumAppVersion)
            .execute()
      }
    }
    with(APP_MESSAGE_ORGANIZATIONS) {
      content.organizationIds.forEach {
        dslContext.insertInto(this, MESSAGE_ID, ORGANIZATION_ID).values(id, it).execute()
      }
    }
    with(APP_MESSAGE_TRANSLATIONS) {
      content.translations.forEach { (locale, translation) ->
        dslContext
            .insertInto(this, MESSAGE_ID, LOCALE, TITLE, BODY, ACTION_TEXT)
            .values(id, locale, translation.title, translation.body, translation.actionText)
            .execute()
      }
    }
  }

  private fun validate(content: AppMessageContent) {
    require(Locale.ENGLISH in content.translations) { "The English title and body are required." }
    val hasAction = content.actionType != null
    if (content.actionType == AppMessageActionType.OpenURL && content.actionUrl == null) {
      throw IllegalArgumentException("Open URL requires an action URL.")
    }
    if (content.actionType != AppMessageActionType.OpenURL && content.actionUrl != null) {
      throw IllegalArgumentException("Only Open URL accepts an action URL.")
    }
    if (
        content.startTime != null && content.endTime != null && content.startTime >= content.endTime
    ) {
      throw IllegalArgumentException("The end time must be after the start time.")
    }
    content.translations.forEach { (locale, translation) ->
      if (locale !in supportedLocales) {
        throw IllegalArgumentException("Unsupported translation locale: ${locale.toLanguageTag()}")
      }
      if (translation.title.isBlank() || translation.body.isBlank()) {
        throw IllegalArgumentException("A translation needs both a title and a body.")
      }
      if (hasAction && translation.actionText.isNullOrBlank()) {
        throw IllegalArgumentException(
            "Action text is required in every translation when an action is selected."
        )
      }
      if (!hasAction && translation.actionText != null) {
        throw IllegalArgumentException("Select an action type to supply action text.")
      }
    }
  }

  private fun findByCondition(condition: Condition): List<AppMessageModel> {
    val platforms =
        with(APP_MESSAGE_PLATFORMS) {
          DSL.multiset(
                  DSL.select(PLATFORM_ID, MINIMUM_APP_VERSION, MAXIMUM_APP_VERSION)
                      .from(this)
                      .where(MESSAGE_ID.eq(APP_MESSAGES.ID))
                      .orderBy(PLATFORM_ID)
              )
              .convertFrom { rows ->
                rows.map { (platform, minimum, maximum) ->
                  AppMessagePlatformTarget(platform!!, minimum, maximum)
                }
              }
        }
    val organizations =
        with(APP_MESSAGE_ORGANIZATIONS) {
          DSL.multiset(DSL.select(ORGANIZATION_ID).from(this).where(MESSAGE_ID.eq(APP_MESSAGES.ID)))
              .convertFrom { rows -> rows.map { it.value1()!! }.toSet() }
        }
    val translations =
        with(APP_MESSAGE_TRANSLATIONS) {
          DSL.multiset(
                  DSL.select(LOCALE, TITLE, BODY, ACTION_TEXT)
                      .from(this)
                      .where(MESSAGE_ID.eq(APP_MESSAGES.ID))
              )
              .convertFrom { rows ->
                rows.associate { (locale, title, body, actionText) ->
                  locale!! to AppMessageTranslation(title!!, body!!, actionText)
                }
              }
        }

    return with(APP_MESSAGES) {
      dslContext
          .select(this, platforms, organizations, translations)
          .from(this)
          .where(condition)
          .orderBy(CREATED_TIME.desc(), ID.desc())
          .fetch { (message, platformTargets, organizationIds, localizedContent) ->
            AppMessageModel(
                id = message.id!!,
                content =
                    AppMessageContent(
                        actionType = message.actionTypeId,
                        actionUrl = message.actionUrl,
                        platforms = platformTargets,
                        startTime = message.startTime,
                        endTime = message.endTime,
                        isActive = message.isActive!!,
                        organizationIds = organizationIds,
                        translations = localizedContent,
                    ),
                createdTime = message.createdTime!!,
            )
          }
    }
  }
}
