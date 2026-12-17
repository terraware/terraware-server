package com.terraformation.backend.admin

import com.terraformation.backend.api.RequireGlobalRole
import com.terraformation.backend.customer.db.MobileAppMessageStore
import com.terraformation.backend.customer.model.MobileAppMessageContent
import com.terraformation.backend.customer.model.MobileAppMessageTranslation
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.default_schema.MobileAppMessageActionType
import com.terraformation.backend.db.default_schema.MobilePlatform
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.tables.daos.OrganizationsDao
import com.terraformation.backend.log.perClassLogger
import java.net.URI
import java.time.Instant
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.util.MultiValueMap
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.mvc.support.RedirectAttributes

@Controller
@RequestMapping("/admin/mobileAppMessages")
@RequireGlobalRole([GlobalRole.SuperAdmin])
class AdminMobileAppMessagesController(
    private val store: MobileAppMessageStore,
    private val organizationsDao: OrganizationsDao,
) {
  private val log = perClassLogger()

  @GetMapping
  fun getMessages(model: Model): String {
    model.addAttribute("messages", store.findAll())
    model.addAttribute("content", MobileAppMessageContent(title = "", body = ""))
    model.addAttribute("organizations", organizationsDao.findAll().sortedBy { it.name })
    model.addAttribute("platforms", MobilePlatform.entries)
    model.addAttribute("actionTypes", MobileAppMessageActionType.entries)
    model.addAttribute("translationLocales", MobileAppMessageStore.translationLocales)
    return "/admin/mobileAppMessages"
  }

  @PostMapping("/create")
  fun create(
      @RequestParam form: MultiValueMap<String, String>,
      redirectAttributes: RedirectAttributes,
  ): String {
    try {
      store.create(parseContent(form))
      redirectAttributes.successMessage = "Mobile app message created."
    } catch (e: Exception) {
      log.error("Failed to create mobile app message", e)
      redirectAttributes.failureMessage = "Create failed: ${e.message}"
    }
    return "redirect:/admin/mobileAppMessages"
  }

  private fun parseContent(form: MultiValueMap<String, String>): MobileAppMessageContent {
    fun value(name: String) = form.getFirst(name)?.trim()?.takeIf { it.isNotEmpty() }

    val translations =
        MobileAppMessageStore.translationLocales
            .mapNotNull { locale ->
              val tag = locale.toLanguageTag()
              val title = value("$tag-title")
              val body = value("$tag-body")
              val actionText = value("$tag-actionText")
              if (title == null && body == null && actionText == null) {
                null
              } else {
                locale to MobileAppMessageTranslation(title.orEmpty(), body.orEmpty(), actionText)
              }
            }
            .toMap()

    return MobileAppMessageContent(
        title = value("title").orEmpty(),
        body = value("body").orEmpty(),
        actionType = value("actionType")?.let(MobileAppMessageActionType::forJsonValue),
        actionText = value("actionText"),
        actionUrl = value("actionUrl")?.let(URI::create),
        platform = value("platform")?.let(MobilePlatform::forJsonValue),
        minimumAppVersion = value("minimumAppVersion"),
        maximumAppVersion = value("maximumAppVersion"),
        startTime = value("startTime")?.let(Instant::parse),
        endTime = value("endTime")?.let(Instant::parse),
        isActive = value("isActive") == "true",
        organizationIds =
            form["organizationIds"].orEmpty().map { OrganizationId(it.toLong()) }.toSet(),
        translations = translations,
    )
  }
}
