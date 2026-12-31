package com.terraformation.backend.support

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.config.TerrawareServerConfig
import com.terraformation.backend.customer.db.UserStore
import com.terraformation.backend.customer.event.TerraformationContactMissingEvent
import com.terraformation.backend.customer.model.DeviceManagerUser
import com.terraformation.backend.db.default_schema.UserId
import com.terraformation.backend.email.EmailService
import com.terraformation.backend.email.model.SupportRequestSubmitted
import com.terraformation.backend.file.SizedInputStream
import com.terraformation.backend.i18n.Messages
import com.terraformation.backend.i18n.use
import com.terraformation.backend.log.perClassLogger
import com.terraformation.backend.support.atlassian.AtlassianHttpClient
import com.terraformation.backend.support.atlassian.MAX_JIRA_DESCRIPTION_LENGTH
import com.terraformation.backend.support.atlassian.MAX_JIRA_SUMMARY_LENGTH
import com.terraformation.backend.support.atlassian.model.SupportRequestType
import com.terraformation.backend.support.atlassian.model.TemporaryAttachmentModel
import jakarta.inject.Named
import jakarta.mail.internet.InternetAddress
import jakarta.ws.rs.NotSupportedException
import java.io.SequenceInputStream
import java.util.Locale
import org.apache.tika.Tika
import org.apache.tika.mime.MimeTypes
import org.springframework.context.event.EventListener
import org.springframework.http.MediaType
import org.springframework.security.access.AccessDeniedException

@Named
class SupportService(
    private val atlassianHttpClient: AtlassianHttpClient,
    private val config: TerrawareServerConfig,
    private val emailService: EmailService,
    private val messages: Messages,
    private val userStore: UserStore,
) {
  private val log = perClassLogger()

  @EventListener
  fun on(event: TerraformationContactMissingEvent) {
    fileMissingContactRequest(event)
  }

  fun fileMissingContactRequest(event: TerraformationContactMissingEvent): String? {
    if (!config.atlassian.enabled) {
      log.info("Atlassian integration disabled; not filing missing-contact support request")
      return null
    }

    val senderAddress = config.email.senderAddress
    if (senderAddress == null) {
      log.error(
          "Unable to file missing-contact support request for organization " +
              "${event.organizationId}: email sender address is not configured"
      )
      return null
    }

    return try {
      Locale.ENGLISH.use {
        val missingContact = messages.missingContact(event.organizationName, event.organizationId)
        atlassianHttpClient
            .createServiceDeskRequest(
                requestType = SupportRequestType.MissingContact,
                summary = missingContact.title.truncateForJira(MAX_JIRA_SUMMARY_LENGTH),
                description =
                    "${missingContact.body}\n\n${event.subject}\n\n${event.body}"
                        .truncateForJira(MAX_JIRA_DESCRIPTION_LENGTH),
                reporter = InternetAddress(senderAddress).address,
            )
            .issueKey
      }
    } catch (e: Exception) {
      log.error(
          "Unable to file missing-contact support request for organization ${event.organizationId}",
          e,
      )
      null
    }
  }

  private fun String.truncateForJira(maxLength: Int): String =
      if (length <= maxLength) {
        this
      } else {
        take(maxLength - 3).trimEnd { it.isHighSurrogate() } + "..."
      }

  fun submitServiceRequest(
      requestType: SupportRequestType,
      summary: String,
      description: String,
      attachmentIds: List<String> = emptyList(),
      attachmentComment: String? = null,
      skipReceiptEmail: Boolean = false,
      userId: UserId = currentUser().userId,
  ): String {
    val user = userStore.fetchOneById(userId)
    if (user is DeviceManagerUser) {
      throw AccessDeniedException("Device manager users may not submit support requests")
    }
    val response =
        atlassianHttpClient.createServiceDeskRequest(description, summary, requestType, user.email)

    if (attachmentIds.isNotEmpty()) {
      atlassianHttpClient.createAttachments(response.issueId, attachmentIds, attachmentComment)
    }

    if (!skipReceiptEmail) {
      emailService.sendUserNotification(
          user,
          SupportRequestSubmitted(
              config,
              messages.supportRequestTypeName(requestType),
              response.issueKey,
              summary,
              description,
          ),
          false,
      )
    }

    return response.issueKey
  }

  fun listSupportRequestTypes(): List<SupportRequestType> {
    return atlassianHttpClient.requestTypeIds.keys.filter { !it.isInternal }
  }

  fun attachTemporaryFile(
      filename: String,
      sizedInputStream: SizedInputStream,
  ): List<TemporaryAttachmentModel> = sizedInputStream.use { stream ->
    stream.contentType?.let { contentType ->
      if (!isContentTypeSupported(contentType)) {
        throw NotSupportedException(
            "$contentType is not a supported content type. Must be one of $SUPPORTED_CONTENT_TYPES_STRING"
        )
      }
    }

    val prefix = stream.readNBytes(MimeTypes.getDefaultMimeTypes().minLength)
    val tikaContentType = MediaType.parseMediaType(Tika().detect(prefix))
    if (!isContentTypeSupported(tikaContentType)) {
      throw NotSupportedException(
          "File detected to be $tikaContentType, which is not supported. Must be one of $SUPPORTED_CONTENT_TYPES_STRING"
      )
    }

    val uploadStream = SequenceInputStream(prefix.inputStream(), stream)
    atlassianHttpClient
        .attachTemporaryFile(
            filename,
            SizedInputStream(uploadStream, stream.size, stream.contentType),
        )
        .temporaryAttachments
  }
}
