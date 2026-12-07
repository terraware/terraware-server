package com.terraformation.backend.support

import com.terraformation.backend.TestEventPublisher
import com.terraformation.backend.assertIsEventListener
import com.terraformation.backend.auth.InMemoryKeycloakAdminClient
import com.terraformation.backend.config.TerrawareServerConfig
import com.terraformation.backend.customer.db.OrganizationStore
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.db.PermissionStore
import com.terraformation.backend.customer.db.UserStore
import com.terraformation.backend.customer.event.TerraformationContactMissingEvent
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.default_schema.UserType
import com.terraformation.backend.dummyKeycloakInfo
import com.terraformation.backend.email.EmailService
import com.terraformation.backend.email.model.SupportRequestSubmitted
import com.terraformation.backend.file.SizedInputStream
import com.terraformation.backend.i18n.Locales
import com.terraformation.backend.i18n.Messages
import com.terraformation.backend.i18n.use
import com.terraformation.backend.support.atlassian.AtlassianHttpClient
import com.terraformation.backend.support.atlassian.model.SupportRequestType
import com.terraformation.backend.support.atlassian.model.TemporaryAttachmentModel
import com.terraformation.backend.support.atlassian.request.AttachTemporaryFileResponse
import com.terraformation.backend.support.atlassian.request.PostServiceDeskRequestResponse
import io.mockk.Called
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import jakarta.ws.rs.NotSupportedException
import java.io.ByteArrayInputStream
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.http.MediaType

class SupportServiceTest : DatabaseTest() {
  private val config: TerrawareServerConfig = mockk(relaxed = true)
  private val atlassianHttpClient: AtlassianHttpClient = mockk()
  private val emailService: EmailService = mockk()
  private val messages = Messages()
  private val eventPublisher = TestEventPublisher()
  private val parentFetcher by lazy { ParentFetcher(dslContext) }
  private val organizationStore by lazy {
    OrganizationStore(clock, dslContext, organizationsDao, eventPublisher)
  }
  private val userStore by lazy {
    UserStore(
        clock,
        config,
        dslContext,
        mockk(),
        InMemoryKeycloakAdminClient(),
        dummyKeycloakInfo(),
        organizationStore,
        parentFetcher,
        PermissionStore(dslContext),
        eventPublisher,
        usersDao,
    )
  }
  private val service by lazy {
    SupportService(atlassianHttpClient, config, emailService, messages, userStore)
  }

  @BeforeEach
  fun setUp() {
    insertUser()
    insertOrganization(name = "Test Organization")
    every { config.atlassian.enabled } returns true
    every { atlassianHttpClient.createServiceDeskRequest(any(), any(), any(), any()) } returns
        PostServiceDeskRequestResponse("123", "SUP-123")
  }

  @Test
  fun `uploads the entire Ogg video after detecting its media type`() {
    val content = javaClass.getResourceAsStream("/file/videoTheora.ogv")!!.use { it.readAllBytes() }
    val attachments = listOf(TemporaryAttachmentModel("123", "video.ogv"))
    every { atlassianHttpClient.attachTemporaryFile("video.ogv", any()) } answers
        {
          assertArrayEquals(content, secondArg<SizedInputStream>().readAllBytes())
          AttachTemporaryFileResponse(attachments)
        }

    val result =
        service.attachTemporaryFile(
            filename = "video.ogv",
            sizedInputStream =
                SizedInputStream(
                    content.inputStream(),
                    content.size.toLong(),
                    MediaType.parseMediaType("video/ogg"),
                ),
        )

    assertEquals(attachments, result)
  }

  @Test
  fun `streams bytes beyond the detection prefix without reopening the input`() {
    val jpeg = javaClass.getResourceAsStream("/file/pixel.jpg")!!.use { it.readAllBytes() }
    val content = jpeg + ByteArray(128 * 1024) { it.toByte() }
    val stream =
        object : ByteArrayInputStream(content) {
          override fun markSupported() = false

          override fun reset() = error("Stream cannot be reset")
        }
    val attachments = listOf(TemporaryAttachmentModel("123", "photo.jpg"))
    every { atlassianHttpClient.attachTemporaryFile("photo.jpg", any()) } answers
        {
          val upload = secondArg<SizedInputStream>()
          assertTrue(stream.available() > 0)
          assertEquals(content.size.toLong(), upload.size)
          assertArrayEquals(content, upload.readAllBytes())
          AttachTemporaryFileResponse(attachments)
        }

    val result =
        service.attachTemporaryFile(
            filename = "photo.jpg",
            sizedInputStream =
                SizedInputStream(stream, content.size.toLong(), MediaType.IMAGE_JPEG),
        )

    assertEquals(attachments, result)
  }

  @Test
  fun `rejects unsupported detected content before uploading`() {
    val content = "This is not a video".toByteArray()

    assertThrows<NotSupportedException> {
      service.attachTemporaryFile(
          filename = "video.mp4",
          sizedInputStream =
              SizedInputStream(
                  content.inputStream(),
                  content.size.toLong(),
                  MediaType.parseMediaType("video/mp4"),
              ),
      )
    }
    verify { atlassianHttpClient wasNot Called }
  }

  @ParameterizedTest
  @EnumSource(names = ["Individual", "Funder"])
  fun `individual and funder users can submit support requests`(userType: UserType) {
    every { emailService.sendUserNotification(any(), any(), any()) } just runs
    val userId = insertUser(email = "user@example.com", type = userType)

    val issueKey =
        service.submitServiceRequest(
            requestType = SupportRequestType.BugReport,
            summary = "Summary",
            description = "Description",
            userId = userId,
        )

    assertEquals("SUP-123", issueKey, "Issue key")
    verify(exactly = 1) {
      atlassianHttpClient.createServiceDeskRequest(
          "Description",
          "Summary",
          SupportRequestType.BugReport,
          "user@example.com",
      )
    }
    verify(exactly = 1) {
      emailService.sendUserNotification(
          match { it.userId == userId },
          any<SupportRequestSubmitted>(),
          false,
      )
    }
  }

  enum class MissingContactFailure {
    AtlassianDisabled,
    SenderNotConfigured,
    JiraRejectedRequest,
  }

  @ParameterizedTest
  @EnumSource(MissingContactFailure::class)
  fun `missing contact event handles inability to create a ticket`(failure: MissingContactFailure) {
    every { config.atlassian.enabled } returns (failure != MissingContactFailure.AtlassianDisabled)
    every { config.email.senderAddress } returns
        if (failure == MissingContactFailure.SenderNotConfigured) null else "sender@example.com"
    every { atlassianHttpClient.createServiceDeskRequest(any(), any(), any(), any()) } throws
        IllegalStateException("Jira rejected the request")

    service.on(
        TerraformationContactMissingEvent(
            inserted.organizationId,
            "Test Organization",
            "Original notification subject",
            "Original notification body",
        )
    )

    if (failure == MissingContactFailure.JiraRejectedRequest) {
      verify(exactly = 1) {
        atlassianHttpClient.createServiceDeskRequest(
            any(),
            any(),
            SupportRequestType.MissingContact,
            "sender@example.com",
        )
      }
    } else {
      verify { atlassianHttpClient wasNot Called }
    }
    verify { emailService wasNot Called }
  }

  @ParameterizedTest
  @ValueSource(ints = [-1, 0, 1])
  fun `missing contact event creates English ticket as email sender within Jira field limits`(
      lengthOffset: Int
  ) {
    every { config.email.senderAddress } returns "Terraware <no-reply@terraware.io>"

    val organizationName =
        "x".repeat(255 + lengthOffset - "Organization  has no primary project contact".length)
    val missingContact = messages.missingContact(organizationName, inserted.organizationId)
    val subject = "Original notification subject"
    val descriptionPrefix = "${missingContact.body}\n\n$subject\n\n"
    val body = "x".repeat(32767 + lengthOffset - descriptionPrefix.length)
    val description = descriptionPrefix + body

    Locales.GIBBERISH.use {
      service.on(
          TerraformationContactMissingEvent(
              inserted.organizationId,
              organizationName,
              subject,
              body,
          )
      )
    }

    val expectedSummary =
        if (lengthOffset > 0) missingContact.title.take(252) + "..." else missingContact.title
    val expectedDescription = if (lengthOffset > 0) description.take(32764) + "..." else description
    verify(exactly = 1) {
      atlassianHttpClient.createServiceDeskRequest(
          expectedDescription,
          expectedSummary,
          SupportRequestType.MissingContact,
          "no-reply@terraware.io",
      )
    }
    verify { emailService wasNot Called }
    assertIsEventListener<TerraformationContactMissingEvent>(service)
  }
}
