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

  @GetMapping
  fun getMessages(model: Model): String {
    model.addAttribute("messages", store.findAll())
    model.addAttribute("organizations", listOrganizations())
    return "/admin/appMessages"
  }

  @GetMapping("/new")
  fun getCreate(model: Model): String {
    addFormAttributes(model, AppMessageContent(title = "", body = ""))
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
    model.addAttribute("organizations", listOrganizations())
    model.addAttribute("platforms", AppPlatform.entries)
    model.addAttribute("platformTargets", content.platforms.associateBy { it.platform })
    model.addAttribute("actionTypes", AppMessageActionType.entries)
    model.addAttribute("translationLocales", AppMessageStore.translationLocales)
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
      "redirect:/admin/appMessages"
    } catch (e: Exception) {
      log.error("Failed to create app message", e)
      redirectAttributes.failureMessage = "Create failed: ${e.message}"
      "redirect:/admin/appMessages/new"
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
      "redirect:/admin/appMessages"
    } catch (e: Exception) {
      log.error("Failed to update app message $id", e)
      redirectAttributes.failureMessage = "Update failed: ${e.message}"
      "redirect:/admin/appMessages/$id/edit"
    }
  }

  @PostMapping("/{id}/delete")
  fun delete(@PathVariable id: AppMessageId, redirectAttributes: RedirectAttributes): String {
    try {
      store.delete(id)
      redirectAttributes.successMessage = "Mobile app message deleted."
    } catch (e: Exception) {
      log.error("Failed to delete mobile app message $id", e)
      redirectAttributes.failureMessage = "Delete failed: ${e.message}"
    }
    return "redirect:/admin/appMessages"
  }

  private fun parseContent(form: MultiValueMap<String, String>): AppMessageContent {
    fun value(name: String) = form.getFirst(name)?.trim()?.takeIf { it.isNotEmpty() }

    val translations =
        AppMessageStore.translationLocales
            .mapNotNull { locale ->
              val tag = locale.toLanguageTag()
              val title = value("$tag-title")
              val body = value("$tag-body")
              val actionText = value("$tag-actionText")
              if (title == null && body == null && actionText == null) {
                null
              } else {
                locale to AppMessageTranslation(title.orEmpty(), body.orEmpty(), actionText)
              }
            }
            .toMap()

    return AppMessageContent(
        title = value("title").orEmpty(),
        body = value("body").orEmpty(),
        actionType = value("actionType")?.let(AppMessageActionType::forJsonValue),
        actionText = value("actionText"),
        actionUrl = value("actionUrl")?.let(URI::create),
        platforms =
            AppPlatform.entries
                .filter { value("${it.name}-enabled") == "true" }
                .map {
                  AppMessagePlatformTarget(
                      it,
                      minimumAppVersion = value("${it.name}-minimumAppVersion"),
                      maximumAppVersion = value("${it.name}-maximumAppVersion"),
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
