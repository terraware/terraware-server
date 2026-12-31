package com.terraformation.backend.tracking

import com.terraformation.backend.RunsAsUser
import com.terraformation.backend.TestEventPublisher
import com.terraformation.backend.assertGeometryEquals
import com.terraformation.backend.customer.event.OrganizationDeletionStartedEvent
import com.terraformation.backend.customer.event.OrganizationVideoUploadedEvent
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.FileNotFoundException
import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.tables.records.OrganizationMediaFilesRecord
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATION_MEDIA_FILES
import com.terraformation.backend.file.FileService
import com.terraformation.backend.file.InMemoryFileStore
import com.terraformation.backend.file.SizedInputStream
import com.terraformation.backend.file.ThumbnailService
import com.terraformation.backend.file.event.FileReferenceDeletedEvent
import com.terraformation.backend.file.mux.MuxService
import com.terraformation.backend.file.mux.MuxStreamModel
import com.terraformation.backend.mockUser
import com.terraformation.backend.point
import io.mockk.every
import io.mockk.mockk
import jakarta.ws.rs.NotSupportedException
import java.io.ByteArrayInputStream
import java.net.URI
import org.jooq.exception.DataAccessException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.access.AccessDeniedException

internal class OrganizationMediaServiceTest : DatabaseTest(), RunsAsUser {
  override val user = mockUser()

  private val eventPublisher = TestEventPublisher()
  private val fileStore = InMemoryFileStore()
  private val fileService: FileService by lazy {
    FileService(dslContext, clock, eventPublisher, filesDao, fileStore)
  }
  private val muxService: MuxService = mockk()
  private val thumbnailService: ThumbnailService = mockk()

  private val service: OrganizationMediaService by lazy {
    OrganizationMediaService(dslContext, eventPublisher, fileService, muxService, thumbnailService)
  }

  private lateinit var organizationId: OrganizationId

  @BeforeEach
  fun setUp() {
    organizationId = insertOrganization()

    every { user.canReadOrganization(any()) } returns true
    every { user.canCreateOrganizationMedia(any()) } returns true
    every { user.canReadOrganizationMedia(any()) } returns true
    every { user.canUpdateOrganizationMedia(any()) } returns true
    every { user.canDeleteOrganizationMedia(any()) } returns true
  }

  @Nested
  inner class Upload {
    @Test
    fun `inserts organization media file row with correct organization and caption`() {
      val multipartFile = MockMultipartFile("file", "photo.jpg", "image/jpeg", ByteArray(1024))

      val insertedFileId = service.upload(organizationId, multipartFile, "Test caption")

      assertTableEquals(
          OrganizationMediaFilesRecord(
              caption = "Test caption",
              fileId = insertedFileId,
              organizationId = organizationId,
          )
      )
    }

    @Test
    fun `throws AccessDeniedException when user cannot create organization media`() {
      every { user.canCreateOrganizationMedia(any()) } returns false

      val multipartFile = MockMultipartFile("file", "photo.jpg", "image/jpeg", ByteArray(0))

      assertThrows<AccessDeniedException> {
        service.upload(organizationId, multipartFile, "caption")
      }
    }

    @Test
    fun `publishes OrganizationVideoUploadedEvent when video is uploaded`() {
      val multipartFile = MockMultipartFile("file", "video.mp4", "video/mp4", ByteArray(1))

      val insertedFileId = service.upload(organizationId, multipartFile, "Test caption")

      eventPublisher.assertEventPublished(
          OrganizationVideoUploadedEvent(insertedFileId, organizationId)
      )
    }

    @Test
    fun `does not publish OrganizationVideoUploadedEvent when image is uploaded`() {
      val multipartFile = MockMultipartFile("file", "photo.jpg", "image/jpeg", ByteArray(1))

      service.upload(organizationId, multipartFile, "Test caption")

      eventPublisher.assertEventNotPublished<OrganizationVideoUploadedEvent>()
    }

    @Test
    fun `accepts JSON data files without publishing a video event`() {
      val multipartFile = MockMultipartFile("file", "data.json", "application/json", ByteArray(1))

      val insertedFileId = service.upload(organizationId, multipartFile, "Test caption")

      assertTableEquals(
          OrganizationMediaFilesRecord(
              caption = "Test caption",
              fileId = insertedFileId,
              organizationId = organizationId,
          )
      )
      eventPublisher.assertEventNotPublished<OrganizationVideoUploadedEvent>()
    }

    @Test
    fun `stores file batch ID on the file row and includes batch ID on the event`() {
      val fileBatchId = insertFileBatch()
      val multipartFile = MockMultipartFile("file", "video.mp4", "video/mp4", ByteArray(1024))

      val fileId = service.upload(organizationId, multipartFile, "caption", fileBatchId)

      assertEquals(fileBatchId, filesDao.fetchOneById(fileId)!!.fileBatchId, "File batch ID")
      eventPublisher.assertEventPublished(
          OrganizationVideoUploadedEvent(fileId, organizationId, fileBatchId)
      )
    }

    @Test
    fun `stores caller-supplied content type that is not an accepted upload type`() {
      val multipartFile = MockMultipartFile("file", "imu.jsonl", "application/json", ByteArray(1))

      val fileId =
          service.upload(
              organizationId,
              multipartFile,
              "caption",
              contentType = "application/json+imu",
          )

      assertEquals(
          "application/json+imu",
          filesDao.fetchOneById(fileId)!!.contentType,
          "Content type",
      )
    }

    @Test
    fun `publishes OrganizationVideoUploadedEvent when overridden content type is video`() {
      // any content type that starts with "video/" publishes this event.
      val multipartFile =
          MockMultipartFile("file", "clip.bin", "application/octet-stream", ByteArray(1))

      val fileId =
          service.upload(organizationId, multipartFile, "caption", contentType = "video/mp4")

      eventPublisher.assertEventPublished(OrganizationVideoUploadedEvent(fileId, organizationId))
    }

    @Test
    fun `does not publish OrganizationVideoUploadedEvent when content type is overridden to non-video`() {
      // The overridden content type takes precedence over the uploaded file's content type.
      val multipartFile = MockMultipartFile("file", "clip.bin", "video/mp4", ByteArray(1))

      service.upload(organizationId, multipartFile, "caption", contentType = "not-video/mp4")

      eventPublisher.assertEventNotPublished<OrganizationVideoUploadedEvent>()
    }

    @Test
    fun `rejects unsupported content type when caller does not supply one`() {
      val multipartFile =
          MockMultipartFile("file", "frames.jsonl", "application/octet-stream", ByteArray(1))

      assertThrows<NotSupportedException> {
        service.upload(organizationId, multipartFile, "caption")
      }
    }
  }

  @Nested
  inner class Read {
    @Test
    fun `returns file contents for a valid file in the organization`() {
      val storageUrl = URI("s3://x/y/organization-media-service-read.jpg")
      val fileId =
          insertOrganizationMediaFile(
              fileId = insertFile(storageUrl = storageUrl),
              organizationId = organizationId,
          )
      val content = ByteArray(10) { it.toByte() }
      val sizedInputStream = SizedInputStream(ByteArrayInputStream(content), content.size.toLong())

      fileStore.write(storageUrl, sizedInputStream)

      val result = service.read(organizationId, fileId)

      assertArrayEquals(content, result.readAllBytes())
    }

    @Test
    fun `throws FileNotFoundException when file does not belong to the organization`() {
      val otherOrgId = insertOrganization()
      val fileId = insertOrganizationMediaFile(fileId = insertFile(), organizationId = otherOrgId)

      assertThrows<FileNotFoundException> { service.read(organizationId, fileId) }
    }

    @Test
    fun `throws FileNotFoundException when file does not exist`() {
      val bogusFileId = FileId(99999)

      assertThrows<FileNotFoundException> { service.read(organizationId, bogusFileId) }
    }

    @Test
    fun `throws AccessDeniedException when user cannot read organization media`() {
      every { user.canReadOrganizationMedia(any()) } returns false

      val fileId =
          insertOrganizationMediaFile(
              fileId = insertFile(),
              organizationId = organizationId,
          )

      assertThrows<AccessDeniedException> { service.read(organizationId, fileId) }
    }
  }

  @Nested
  inner class ReadThumbnail {
    @Test
    fun `returns thumbnail data`() {
      val fileId =
          insertOrganizationMediaFile(fileId = insertFile(), organizationId = organizationId)
      val maxWidth = 40
      val maxHeight = 30
      val thumbnailContent = byteArrayOf(9, 8, 7)

      every { thumbnailService.readFile(fileId, maxWidth, maxHeight) } returns
          SizedInputStream(thumbnailContent.inputStream(), 3)

      val inputStream = service.readThumbnail(organizationId, fileId, maxWidth, maxHeight)
      assertArrayEquals(thumbnailContent, inputStream.readAllBytes())
    }

    @Test
    fun `throws FileNotFoundException when file does not belong to the organization`() {
      val otherOrgId = insertOrganization()
      val fileId = insertOrganizationMediaFile(fileId = insertFile(), organizationId = otherOrgId)

      assertThrows<FileNotFoundException> { service.readThumbnail(organizationId, fileId) }
    }

    @Test
    fun `throws FileNotFoundException when file does not exist`() {
      val bogusFileId = FileId(99999)

      assertThrows<FileNotFoundException> { service.readThumbnail(organizationId, bogusFileId) }
    }

    @Test
    fun `throws AccessDeniedException when user cannot read organization media`() {
      every { user.canReadOrganizationMedia(any()) } returns false

      val fileId =
          insertOrganizationMediaFile(
              fileId = insertFile(),
              organizationId = organizationId,
          )

      assertThrows<AccessDeniedException> { service.readThumbnail(organizationId, fileId) }
    }
  }

  @Nested
  inner class Update {
    @Test
    fun `updates caption`() {
      val fileId =
          insertOrganizationMediaFile(
              caption = "Original caption",
              fileId = insertFile(),
              organizationId = organizationId,
          )

      service.update(organizationId, fileId, caption = "Updated caption", gpsCoordinates = null)

      assertTableEquals(
          OrganizationMediaFilesRecord(
              caption = "Updated caption",
              fileId = fileId,
              organizationId = organizationId,
          )
      )
    }

    @Test
    fun `clears caption`() {
      val fileId =
          insertOrganizationMediaFile(
              caption = "Original caption",
              fileId = insertFile(),
              organizationId = organizationId,
          )

      service.update(organizationId, fileId, caption = null, gpsCoordinates = null)

      assertTableEquals(
          OrganizationMediaFilesRecord(
              fileId = fileId,
              organizationId = organizationId,
          )
      )
    }

    @Test
    fun `updates GPS coordinates in files table when provided`() {
      val fileId =
          insertOrganizationMediaFile(
              fileId = insertFile(),
              organizationId = organizationId,
          )
      val geolocation = point(-122.1, 37.7749)

      service.update(organizationId, fileId, caption = null, gpsCoordinates = geolocation)

      assertGeometryEquals(geolocation, filesDao.fetchOneById(fileId)?.geolocation)
    }

    @Test
    fun `rolls back the caption if the GPS coordinates cannot be transformed`() {
      val fileId =
          insertOrganizationMediaFile(
              caption = "Original caption",
              fileId = insertFile(),
              organizationId = organizationId,
          )
      val original = dslContext.fetch(ORGANIZATION_MEDIA_FILES)
      val unknownProjection = point(15, 20, srid = 0)

      assertThrows<DataAccessException> {
        service.update(organizationId, fileId, "Updated caption", unknownProjection)
      }

      assertTableEquals(original)
    }

    @Test
    fun `does not modify geolocation when gpsCoordinates is null`() {
      val geolocation = point(15, 20)
      val fileId =
          insertOrganizationMediaFile(
              fileId = insertFile(geolocation = geolocation),
              organizationId = organizationId,
          )

      service.update(organizationId, fileId, caption = "test", gpsCoordinates = null)

      assertGeometryEquals(geolocation, filesDao.fetchOneById(fileId)?.geolocation)
    }

    @Test
    fun `throws FileNotFoundException when file does not belong to the organization`() {
      val otherOrgId = insertOrganization()
      val fileId = insertOrganizationMediaFile(fileId = insertFile(), organizationId = otherOrgId)

      assertThrows<FileNotFoundException> {
        service.update(organizationId, fileId, caption = "test", gpsCoordinates = null)
      }
    }

    @Test
    fun `throws AccessDeniedException when user cannot update organization media`() {
      every { user.canUpdateOrganizationMedia(any()) } returns false

      val fileId =
          insertOrganizationMediaFile(
              fileId = insertFile(),
              organizationId = organizationId,
          )

      assertThrows<AccessDeniedException> {
        service.update(organizationId, fileId, caption = "test", gpsCoordinates = null)
      }
    }
  }

  @Nested
  inner class Delete {
    @Test
    fun `deletes database row and fires event`() {
      val fileId =
          insertOrganizationMediaFile(
              fileId = insertFile(),
              organizationId = organizationId,
          )

      service.delete(organizationId, fileId)

      assertTableEmpty(ORGANIZATION_MEDIA_FILES)

      eventPublisher.assertEventPublished(FileReferenceDeletedEvent(fileId))
    }

    @Test
    fun `throws FileNotFoundException when file does not belong to the organization`() {
      val otherOrgId = insertOrganization()
      val fileId =
          insertOrganizationMediaFile(
              fileId = insertFile(),
              organizationId = otherOrgId,
          )

      assertThrows<FileNotFoundException> { service.delete(organizationId, fileId) }
    }

    @Test
    fun `throws AccessDeniedException when user cannot delete organization media`() {
      every { user.canDeleteOrganizationMedia(any()) } returns false

      val fileId =
          insertOrganizationMediaFile(
              fileId = insertFile(),
              organizationId = organizationId,
          )

      assertThrows<AccessDeniedException> { service.delete(organizationId, fileId) }
    }
  }

  @Nested
  inner class GetStream {
    @Test
    fun `returns stream model from Mux`() {
      val fileId =
          insertOrganizationMediaFile(
              fileId = insertFile(),
              organizationId = organizationId,
          )
      val expectedStream = MuxStreamModel(fileId, "playback-123", "token-abc")

      every { muxService.getMuxStream(fileId) } returns expectedStream

      val result = service.getStream(organizationId, fileId)

      assertEquals(expectedStream, result, "Should return the MuxStreamModel from MuxService")
    }

    @Test
    fun `throws FileNotFoundException when file does not belong to the organization`() {
      val otherOrgId = insertOrganization()
      val fileId =
          insertOrganizationMediaFile(
              fileId = insertFile(),
              organizationId = otherOrgId,
          )

      assertThrows<FileNotFoundException> { service.getStream(organizationId, fileId) }
    }

    @Test
    fun `throws AccessDeniedException when user cannot read organization media`() {
      every { user.canReadOrganizationMedia(any()) } returns false

      val fileId =
          insertOrganizationMediaFile(
              fileId = insertFile(),
              organizationId = organizationId,
          )

      assertThrows<AccessDeniedException> { service.getStream(organizationId, fileId) }
    }
  }

  @Nested
  inner class OnOrganizationDeletionStartedEvent {
    @Test
    fun `deletes all organization media files`() {
      val otherOrgId = insertOrganization()
      insertOrganizationMediaFile(fileId = insertFile(), organizationId = otherOrgId)

      val expected = dslContext.fetch(ORGANIZATION_MEDIA_FILES)

      val fileId1 =
          insertOrganizationMediaFile(fileId = insertFile(), organizationId = organizationId)
      val fileId2 =
          insertOrganizationMediaFile(fileId = insertFile(), organizationId = organizationId)

      service.on(OrganizationDeletionStartedEvent(organizationId))

      assertTableEquals(expected)

      eventPublisher.assertEventsPublished(
          setOf(FileReferenceDeletedEvent(fileId1), FileReferenceDeletedEvent(fileId2))
      )
    }
  }
}
