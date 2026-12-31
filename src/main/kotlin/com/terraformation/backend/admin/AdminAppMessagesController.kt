package com.terraformation.backend.admin

import com.terraformation.backend.api.RequireGlobalRole
import com.terraformation.backend.customer.db.AppMessageStore
import com.terraformation.backend.customer.model.AppMessageContent
import com.terraformation.backend.customer.model.AppMessagePlatformTarget
import com.terraformation.backend.customer.model.AppMessageTranslation
import com.terraformation.backend.db.default_schema.AppMessageActionType
import com.terraformation.backend.db.default_schema.AppMessageId
import com.terraformation.backend.db.default_schema.AppPlatform
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.tables.daos.OrganizationsDao
import com.terraformation.backend.log.perClassLogger
import java.net.URI
import java.time.Instant
import java.util.Locale
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.util.MultiValueMap
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.mvc.support.RedirectAttributes

@Controller
@RequestMapping("/admin/appMessages")
@RequireGlobalRole([GlobalRole.SuperAdmin])
class AdminAppMessagesController(
    private val store: AppMessageStore,
    private val organizationsDao: OrganizationsDao,
) {
  private val log = perClassLogger()
  private val optionalTranslationLocales = AppMessageStore.supportedLocales - Locale.ENGLISH

  @GetMapping
  fun getMessages(model: Model): String {
    model.addAttribute("messages", store.findAll())
    model.addAttribute("englishLocale", Locale.ENGLISH)
    model.addAttribute("organizations", listOrganizations())
    return "/admin/appMessages"
  }

  @GetMapping("/new")
  fun getCreate(model: Model): String {
    addFormAttributes(model, AppMessageContent(translations = emptyMap()))
    return "/admin/appMessageForm"
  }

  @GetMapping("/{id}/edit")
  fun getEdit(@PathVariable id: AppMessageId, model: Model): String {
    val message = store.fetchOne(id)
    model.addAttribute("messageId", message.id)
    addFormAttributes(model, message.content)
    return "/admin/editAppMessage"
  }

  private fun addFormAttributes(model: Model, content: AppMessageContent) {
    model.addAttribute("content", content)
    model.addAttribute("english", content.translations[Locale.ENGLISH])
    model.addAttribute("organizations", listOrganizations())
    model.addAttribute("platforms", AppPlatform.entries)
    model.addAttribute("platformTargets", content.platforms.associateBy { it.platform })
    model.addAttribute("actionTypes", AppMessageActionType.entries)
    model.addAttribute("translationLocales", optionalTranslationLocales)
  }

  private fun listOrganizations() = organizationsDao.findAll().sortedBy { it.name }

  @PostMapping("/create")
  fun create(
      @RequestParam form: MultiValueMap<String, String>,
      redirectAttributes: RedirectAttributes,
  ): String {
    return try {
      store.create(parseContent(form))
      redirectAttributes.successMessage = "App message created."
      redirectToAppMessages()
    } catch (e: Exception) {
      log.error("Failed to create app message", e)
      redirectAttributes.failureMessage = "Create failed: ${e.message}"
      redirectToCreate()
    }
  }

  @PostMapping("/{id}/update")
  fun update(
      @PathVariable id: AppMessageId,
      @RequestParam form: MultiValueMap<String, String>,
      redirectAttributes: RedirectAttributes,
  ): String {
    return try {
      store.update(id, parseContent(form))
      redirectAttributes.successMessage = "App message updated."
      redirectToAppMessages()
    } catch (e: Exception) {
      log.error("Failed to update app message $id", e)
      redirectAttributes.failureMessage = "Update failed: ${e.message}"
      redirectToEditMessage(id)
    }
  }

  @PostMapping("/{id}/delete")
  fun delete(@PathVariable id: AppMessageId, redirectAttributes: RedirectAttributes): String {
    try {
      store.delete(id)
      redirectAttributes.successMessage = "App message deleted."
    } catch (e: Exception) {
      log.error("Failed to delete app message $id", e)
      redirectAttributes.failureMessage = "Delete failed: ${e.message}"
    }
    return redirectToAppMessages()
  }

  private fun redirectToAppMessages() = "redirect:/admin/appMessages"

  private fun redirectToCreate() = "redirect:/admin/appMessages/new"

  private fun redirectToEditMessage(id: AppMessageId) = "redirect:/admin/appMessages/$id/edit"

  private fun parseContent(form: MultiValueMap<String, String>): AppMessageContent {
    fun value(name: String) = form.getFirst(name)?.trim()?.takeIf { it.isNotEmpty() }

    val translations = buildMap {
      put(
          Locale.ENGLISH,
          AppMessageTranslation(
              value("title").orEmpty(),
              value("body").orEmpty(),
              value("actionText"),
          ),
      )
      optionalTranslationLocales.forEach { locale ->
        val tag = locale.toLanguageTag()
        if (value("$tag-enabled") == "true") {
          put(
              locale,
              AppMessageTranslation(
                  value("$tag-title").orEmpty(),
                  value("$tag-body").orEmpty(),
                  value("$tag-actionText"),
              ),
          )
        }
      }
    }

    return AppMessageContent(
        actionType = value("actionType")?.let(AppMessageActionType::forJsonValue),
        actionUrl = value("actionUrl")?.let(URI::create),
        platforms =
            AppPlatform.entries
                .filter { value("${it.name}-enabled") == "true" }
                .map { platform ->
                  AppMessagePlatformTarget(
                      platform,
                      minimumAppVersion = value("${platform.name}-minimumAppVersion"),
                      maximumAppVersion = value("${platform.name}-maximumAppVersion"),
                  )
                },
        startTime = value("startTime")?.let(Instant::parse),
        endTime = value("endTime")?.let(Instant::parse),
        isActive = value("isActive") == "true",
        organizationIds =
            form["organizationIds"].orEmpty().map { OrganizationId(it.toLong()) }.toSet(),
        translations = translations,
    )
  }
}
