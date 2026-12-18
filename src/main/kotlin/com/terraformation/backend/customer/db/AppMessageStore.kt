package com.terraformation.backend.customer.db

import com.terraformation.backend.customer.model.AppMessageContent
import com.terraformation.backend.customer.model.AppMessageModel
import com.terraformation.backend.customer.model.AppMessagePlatformTarget
import com.terraformation.backend.customer.model.AppMessageTranslation
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGES
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGE_ORGANIZATIONS
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGE_PLATFORMS
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGE_TRANSLATIONS
import jakarta.inject.Named
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL

@Named
class AppMessageStore(private val dslContext: DSLContext) {
  fun findAll(): List<AppMessageModel> {
    requirePermissions { manageAppMessages() }
    return findByCondition(DSL.noCondition())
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
                        title = message.title!!,
                        body = message.body!!,
                        actionType = message.actionTypeId,
                        actionText = message.actionText,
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
