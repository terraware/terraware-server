package com.terraformation.backend.splat

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.TestEventPublisher
import com.terraformation.backend.config.TerrawareServerConfig
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.event.OrganizationVideoUploadedEvent
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.FileNotFoundException
import com.terraformation.backend.db.OrganizationNotFoundException
import com.terraformation.backend.db.default_schema.AssetStatus
import com.terraformation.backend.db.default_schema.FileBatchType
import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.default_schema.tables.records.BirdnetResultsRecord
import com.terraformation.backend.db.default_schema.tables.records.OrganizationMediaFilesRecord
import com.terraformation.backend.db.default_schema.tables.records.SplatAdditionalFilesRecord
import com.terraformation.backend.db.default_schema.tables.records.SplatAnnotationsRecord
import com.terraformation.backend.db.default_schema.tables.records.SplatsRecord
import com.terraformation.backend.db.default_schema.tables.references.BIRDNET_RESULTS
import com.terraformation.backend.db.default_schema.tables.references.FILES
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATION_MEDIA_FILES
import com.terraformation.backend.db.default_schema.tables.references.SPLATS
import com.terraformation.backend.db.default_schema.tables.references.SPLAT_ADDITIONAL_FILES
import com.terraformation.backend.db.default_schema.tables.references.SPLAT_ANNOTATIONS
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.file.FileService
import com.terraformation.backend.file.S3FileStore
import com.terraformation.backend.file.SizedInputStream
import com.terraformation.backend.file.event.FileBatchFinishedUploadingEvent
import com.terraformation.backend.file.event.FileDeletionStartedEvent
import com.terraformation.backend.file.event.FileReferenceDeletedEvent
import com.terraformation.backend.point
import com.terraformation.backend.splat.event.SplatDeletedEvent
import com.terraformation.backend.splat.event.SplatGenerationCompletedEvent
import com.terraformation.backend.splat.event.SplatGenerationFailedEvent
import com.terraformation.backend.splat.event.SplatMarkedNeedsAttentionEvent
import com.terraformation.backend.splat.sqs.SplatterRequestFileLocation
import com.terraformation.backend.splat.sqs.SplatterRequestMessage
import com.terraformation.backend.splat.sqs.SplatterResponseOutputPayload
import com.terraformation.backend.tracking.db.ObservationNotFoundException
import io.awspring.cloud.sqs.operations.SqsTemplate
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.net.URI
import java.nio.file.NoSuchFileException
import java.time.Instant
import kotlin.io.path.Path
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class SplatServiceTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser

  private val config: TerrawareServerConfig = mockk()
  private val eventPublisher = TestEventPublisher()
  private val fileStore: S3FileStore = mockk()
  private val sqsTemplate: SqsTemplate = mockk()

  private val service: SplatService by lazy {
    SplatService(
        clock,
        config,
        dslContext,
        eventPublisher,
        fileStore,
        ParentFetcher(dslContext),
        sqsTemplate,
    )
  }

  private lateinit var observationId: ObservationId
  private lateinit var organizationId: OrganizationId
  private lateinit var fileId: FileId

  @BeforeEach
  fun setUp() {
    val splatterConfig =
        TerrawareServerConfig.SplatterConfig(
            enabled = true,
            requestQueueUrl = URI("https://example"),
            responseQueueUrl = URI("https://example"),
        )
    every { config.splatter } returns splatterConfig
    every { config.s3BucketName } returns "bucket"

    organizationId = insertOrganization()
    insertOrganizationUser(role = Role.Admin)
    insertPlantingSite(gridOrigin = point(1))
    insertMonitoringPlot()
    observationId = insertObservation(state = ObservationState.InProgress)
    fileId = insertFile()
    insertObservationPlot()
    insertObservationMediaFile()
  }

  @Nested
  inner class ListObservationBirdnetResults {
    private lateinit var fileId1: FileId
    private lateinit var fileId2: FileId

    @BeforeEach
    fun setUp() {
      fileId1 = insertFile()
      fileId2 = insertFile()
      insertObservationMediaFile(fileId = fileId1)
      insertObservationMediaFile(fileId = fileId2)
      insertBirdnetResult(fileId = fileId1, assetStatus = AssetStatus.Ready)
      insertBirdnetResult(fileId = fileId2, assetStatus = AssetStatus.Preparing)
    }

    @Test
    fun `returns BirdNet results for an observation`() {
      val expected =
          listOf(
              ObservationBirdnetResultModel(
                  assetStatus = AssetStatus.Ready,
                  fileId = fileId1,
                  monitoringPlotId = inserted.monitoringPlotId,
                  observationId = observationId,
                  resultsStorageUrl = null,
              ),
              ObservationBirdnetResultModel(
                  assetStatus = AssetStatus.Preparing,
                  fileId = fileId2,
                  monitoringPlotId = inserted.monitoringPlotId,
                  observationId = observationId,
                  resultsStorageUrl = null,
              ),
          )

      assertEquals(expected, service.listObservationBirdnetResults(observationId))
    }

    @Test
    fun `filters results by file ID`() {
      val expected =
          listOf(
              ObservationBirdnetResultModel(
                  assetStatus = AssetStatus.Ready,
                  fileId = fileId1,
                  monitoringPlotId = inserted.monitoringPlotId,
                  observationId = observationId,
                  resultsStorageUrl = null,
              ),
          )

      assertEquals(expected, service.listObservationBirdnetResults(observationId, fileId = fileId1))
    }

    @Test
    fun `returns empty list when no BirdNet results exist`() {
      val otherObservationId = insertObservation(state = ObservationState.InProgress)

      assertEquals(
          emptyList<ObservationBirdnetResultModel>(),
          service.listObservationBirdnetResults(otherObservationId),
      )
    }

    @Test
    fun `throws exception if user does not have permission to read observation`() {
      val otherOrganizationId = insertOrganization()
      val otherPlantingSiteId = insertPlantingSite(organizationId = otherOrganizationId)
      val otherObservationId = insertObservation(plantingSiteId = otherPlantingSiteId)

      assertThrows<ObservationNotFoundException> {
        service.listObservationBirdnetResults(otherObservationId)
      }
    }
  }

  @Nested
  inner class SetObservationSplatAnnotations {
    @BeforeEach
    fun setUp() {
      insertSplat()
    }

    @Test
    fun `creates new annotations when none exist`() {
      val position1 = CoordinateModel(1.0, 2.0, 3.0)
      val cameraPosition1 = CoordinateModel(4.0, 5.0, 6.0)
      val position2 = CoordinateModel(7.0, 8.0, 9.0)

      val annotations =
          listOf(
              NewSplatAnnotationModel(
                  id = null,
                  title = "New Annotation 1",
                  bodyText = "Description 1",
                  label = "Label 1",
                  position = position1,
                  cameraPosition = cameraPosition1,
                  fileId = fileId,
              ),
              NewSplatAnnotationModel(
                  id = null,
                  title = "New Annotation 2",
                  position = position2,
                  fileId = fileId,
              ),
          )

      service.setObservationSplatAnnotations(observationId, fileId, annotations)

      assertTableEquals(
          listOf(
              SplatAnnotationsRecord(
                  fileId = fileId,
                  createdBy = user.userId,
                  createdTime = clock.instant(),
                  modifiedBy = user.userId,
                  modifiedTime = clock.instant(),
                  title = "New Annotation 1",
                  bodyText = "Description 1",
                  label = "Label 1",
                  position = position1.toPoint(),
                  cameraPosition = cameraPosition1.toPoint(),
              ),
              SplatAnnotationsRecord(
                  fileId = fileId,
                  createdBy = user.userId,
                  createdTime = clock.instant(),
                  modifiedBy = user.userId,
                  modifiedTime = clock.instant(),
                  title = "New Annotation 2",
                  position = position2.toPoint(),
              ),
          )
      )
    }

    @Test
    fun `updates existing annotations with IDs`() {
      val position1 = CoordinateModel(1.0, 2.0, 3.0)
      val id1 =
          insertSplatAnnotation(
              title = "Original Title",
              bodyText = "Original Text",
              position = position1,
          )

      val updatedPosition = CoordinateModel(10.0, 20.0, 30.0)
      val updatedCameraPosition = CoordinateModel(40.0, 50.0, 60.0)
      val annotations =
          listOf(
              ExistingSplatAnnotationModel(
                  id = id1,
                  title = "Updated Title",
                  bodyText = "Updated Text",
                  label = "Updated Label",
                  position = updatedPosition,
                  cameraPosition = updatedCameraPosition,
                  fileId = fileId,
              ),
          )

      service.setObservationSplatAnnotations(observationId, fileId, annotations)

      assertTableEquals(
          SplatAnnotationsRecord(
              id = id1,
              fileId = fileId,
              createdBy = user.userId,
              createdTime = clock.instant(),
              modifiedBy = user.userId,
              modifiedTime = clock.instant(),
              title = "Updated Title",
              bodyText = "Updated Text",
              label = "Updated Label",
              position = updatedPosition.toPoint(),
              cameraPosition = updatedCameraPosition.toPoint(),
          )
      )
    }

    @Test
    fun `deletes annotations not in the request list`() {
      val position1 = CoordinateModel(1.0, 2.0, 3.0)
      val position2 = CoordinateModel(4.0, 5.0, 6.0)
      val position3 = CoordinateModel(7.0, 8.0, 9.0)

      val id1 = insertSplatAnnotation(title = "Annotation 1", position = position1)
      val id2 = insertSplatAnnotation(title = "Annotation 2", position = position2)
      insertSplatAnnotation(title = "Annotation 3", position = position3)

      val annotations =
          listOf(
              ExistingSplatAnnotationModel(
                  id = id1,
                  title = "Annotation 1",
                  position = position1,
                  fileId = fileId,
              ),
              ExistingSplatAnnotationModel(
                  id = id2,
                  title = "Annotation 2",
                  position = position2,
                  fileId = fileId,
              ),
          )

      service.setObservationSplatAnnotations(observationId, fileId, annotations)

      assertTableEquals(
          listOf(
              SplatAnnotationsRecord(
                  id = id1,
                  fileId = fileId,
                  createdBy = user.userId,
                  createdTime = clock.instant(),
                  modifiedBy = user.userId,
                  modifiedTime = clock.instant(),
                  title = "Annotation 1",
                  position = position1.toPoint(),
              ),
              SplatAnnotationsRecord(
                  id = id2,
                  fileId = fileId,
                  createdBy = user.userId,
                  createdTime = clock.instant(),
                  modifiedBy = user.userId,
                  modifiedTime = clock.instant(),
                  title = "Annotation 2",
                  position = position2.toPoint(),
              ),
          )
      )
    }

    @Test
    fun `handles mixed update, insert, and delete operations`() {
      val position1 = CoordinateModel(1.0, 2.0, 3.0)
      val position2 = CoordinateModel(4.0, 5.0, 6.0)
      val position3 = CoordinateModel(7.0, 8.0, 9.0)

      val id1 = insertSplatAnnotation(title = "Keep and Update", position = position1)
      insertSplatAnnotation(title = "Delete Me", position = position2)

      val annotations =
          listOf(
              ExistingSplatAnnotationModel(
                  id = id1,
                  title = "Updated Title",
                  position = position1,
                  fileId = fileId,
              ),
              NewSplatAnnotationModel(
                  id = null,
                  title = "New Annotation",
                  position = position3,
                  fileId = fileId,
              ),
          )

      service.setObservationSplatAnnotations(observationId, fileId, annotations)

      assertTableEquals(
          listOf(
              SplatAnnotationsRecord(
                  fileId = fileId,
                  createdBy = user.userId,
                  createdTime = clock.instant(),
                  modifiedBy = user.userId,
                  modifiedTime = clock.instant(),
                  title = "Updated Title",
                  position = position1.toPoint(),
              ),
              SplatAnnotationsRecord(
                  fileId = fileId,
                  createdBy = user.userId,
                  createdTime = clock.instant(),
                  modifiedBy = user.userId,
                  modifiedTime = clock.instant(),
                  title = "New Annotation",
                  position = position3.toPoint(),
              ),
          )
      )
    }

    @Test
    fun `deletes all annotations when empty list provided`() {
      val position1 = CoordinateModel(1.0, 2.0, 3.0)
      val position2 = CoordinateModel(4.0, 5.0, 6.0)

      insertSplatAnnotation(title = "Annotation 1", position = position1)
      insertSplatAnnotation(title = "Annotation 2", position = position2)

      service.setObservationSplatAnnotations(observationId, fileId, emptyList())

      assertTableEmpty(SPLAT_ANNOTATIONS)
    }

    @Test
    fun `only modifies annotations for the given file`() {
      val position1 = CoordinateModel(1.0, 2.0, 3.0)
      val position2 = CoordinateModel(4.0, 5.0, 6.0)

      val id1 = insertSplatAnnotation(title = "Annotation 1", position = position1)

      val otherFileId = insertFile()
      insertObservationMediaFile(fileId = otherFileId)
      insertSplat()
      val id2 = insertSplatAnnotation(title = "Annotation 2", position = position2)

      val annotations =
          listOf(
              ExistingSplatAnnotationModel(
                  id = id1,
                  title = "Updated Annotation 1",
                  position = position1,
                  fileId = fileId,
              ),
              ExistingSplatAnnotationModel(
                  id = id2,
                  title = "Updated Annotation 2",
                  position = position2,
                  fileId = otherFileId,
              ),
          )

      service.setObservationSplatAnnotations(observationId, fileId, annotations)

      assertTableEquals(
          listOf(
              SplatAnnotationsRecord(
                  id = id1,
                  fileId = fileId,
                  createdBy = user.userId,
                  createdTime = clock.instant(),
                  modifiedBy = user.userId,
                  modifiedTime = clock.instant(),
                  title = "Updated Annotation 1",
                  position = position1.toPoint(),
              ),
              SplatAnnotationsRecord(
                  id = id2,
                  fileId = otherFileId,
                  createdBy = user.userId,
                  createdTime = clock.instant(),
                  modifiedBy = user.userId,
                  modifiedTime = clock.instant(),
                  title = "Annotation 2", // not updated
                  position = position2.toPoint(),
              ),
          )
      )
    }

    @Test
    fun `throws exception if file is not associated with observation`() {
      val otherFileId = insertFile()

      assertThrows<FileNotFoundException> {
        service.setObservationSplatAnnotations(observationId, otherFileId, emptyList())
      }
    }

    @Test
    fun `throws exception if splat does not exist for file`() {
      val fileWithoutSplat = insertFile()
      insertObservationMediaFile(fileId = fileWithoutSplat)

      assertThrows<FileNotFoundException> {
        service.setObservationSplatAnnotations(observationId, fileWithoutSplat, emptyList())
      }
    }
  }

  @Nested
  inner class DeleteObservationSplat {
    @BeforeEach
    fun setUp() {
      insertSplat()
      insertBirdnetResult()
      insertSplatAnnotation()
    }

    @Test
    fun `removes splat, birdnet result, and annotations from database`() {
      service.deleteObservationSplat(observationId, fileId)

      assertTableEmpty(SPLATS)
      assertTableEmpty(BIRDNET_RESULTS)
      assertTableEmpty(SPLAT_ANNOTATIONS)

      verify(exactly = 0) { fileStore.delete(any()) }

      eventPublisher.assertEventPublished(
          SplatDeletedEvent(
              deletedByUserId = user.userId,
              fileId = fileId,
              organizationId = organizationId,
              uploadedByUserId = user.userId,
              videoUploadedTime = Instant.EPOCH,
          )
      )
    }

    @Test
    fun `removes additional files from database and file store`() {
      val additionalFileId = insertOrganizationMediaFile(fileId = insertFile())
      insertSplatAdditionalFile(splatFileId = fileId, fileId = additionalFileId, type = "imu")

      service.deleteObservationSplat(observationId, fileId)

      assertTableEmpty(SPLAT_ADDITIONAL_FILES)
      assertTableEmpty(ORGANIZATION_MEDIA_FILES)

      eventPublisher.assertEventPublished(FileReferenceDeletedEvent(additionalFileId))
    }

    @Test
    fun `throws exception if splat does not exist for file`() {
      val fileWithoutSplat = insertFile()
      insertObservationMediaFile(fileId = fileWithoutSplat)

      assertThrows<FileNotFoundException> {
        service.deleteObservationSplat(observationId, fileWithoutSplat)
      }
    }

    @Test
    fun `throws exception if file is not associated with observation`() {
      val otherFileId = insertFile()
      insertSplat(fileId = otherFileId)

      assertThrows<FileNotFoundException> {
        service.deleteObservationSplat(observationId, otherFileId)
      }
    }

    @Test
    fun `throws exception if user does not have permission to update observation`() {
      deleteOrganizationUser()

      assertThrows<ObservationNotFoundException> {
        service.deleteObservationSplat(observationId, fileId)
      }
    }
  }

  @Nested
  inner class DeleteOrganizationSplat {
    private lateinit var orgFileId: FileId

    @BeforeEach
    fun setUp() {
      orgFileId = insertOrganizationMediaFile()
      insertSplat(fileId = orgFileId)
      insertBirdnetResult(fileId = orgFileId)
      insertSplatAnnotation(fileId = orgFileId)
    }

    @Test
    fun `removes splat, birdnet result, and annotations from database`() {
      service.deleteOrganizationSplat(organizationId, orgFileId)

      assertTableEmpty(SPLATS)
      assertTableEmpty(BIRDNET_RESULTS)
      assertTableEmpty(SPLAT_ANNOTATIONS)

      verify(exactly = 0) { fileStore.delete(any()) }

      eventPublisher.assertEventPublished(
          SplatDeletedEvent(
              deletedByUserId = user.userId,
              fileId = orgFileId,
              organizationId = organizationId,
              uploadedByUserId = user.userId,
              videoUploadedTime = Instant.EPOCH,
          )
      )
    }

    @Test
    fun `deletes confirmed BirdNet audio when its result row is removed`() {
      val audioUrl = URI("s3://bucket/video_birdnet.wav")
      dslContext
          .update(BIRDNET_RESULTS)
          .set(BIRDNET_RESULTS.AUDIO_STORAGE_URL, audioUrl)
          .where(BIRDNET_RESULTS.FILE_ID.eq(orgFileId))
          .execute()
      every { fileStore.delete(audioUrl) } throws NoSuchFileException(audioUrl.toString())

      service.deleteOrganizationSplat(organizationId, orgFileId)

      verify(exactly = 1) { fileStore.delete(audioUrl) }
      assertTableEmpty(BIRDNET_RESULTS)
    }

    @Test
    fun `removes additional files from database and file store`() {
      val additionalFileId = insertOrganizationMediaFile(fileId = insertFile())
      insertSplatAdditionalFile(splatFileId = orgFileId, fileId = additionalFileId, type = "imu")

      service.deleteOrganizationSplat(organizationId, orgFileId)

      assertTableEmpty(SPLAT_ADDITIONAL_FILES)
      assertTableEquals(
          OrganizationMediaFilesRecord(fileId = orgFileId, organizationId = organizationId)
      )

      eventPublisher.assertEventPublished(FileReferenceDeletedEvent(additionalFileId))
    }

    @Test
    fun `keeps deleting additional files after one of them fails`() {
      val imuFileId = insertOrganizationMediaFile(fileId = insertFile())
      insertSplatAdditionalFile(splatFileId = orgFileId, fileId = imuFileId, type = "imu")
      val framesFileId = insertOrganizationMediaFile(fileId = insertFile())
      insertSplatAdditionalFile(splatFileId = orgFileId, fileId = framesFileId, type = "frames")

      val attemptedFileIds = mutableListOf<FileId>()
      eventPublisher.register<FileReferenceDeletedEvent> { event ->
        attemptedFileIds.add(event.fileId)
        throw RuntimeException("File store unavailable")
      }

      service.deleteOrganizationSplat(organizationId, orgFileId)

      assertEquals(
          setOf(imuFileId, framesFileId),
          attemptedFileIds.toSet(),
          "Files whose deletion was attempted",
      )

      eventPublisher.assertEventPublished(
          SplatDeletedEvent(
              deletedByUserId = user.userId,
              fileId = orgFileId,
              organizationId = organizationId,
              uploadedByUserId = user.userId,
              videoUploadedTime = Instant.EPOCH,
          )
      )
    }

    @Test
    fun `throws exception if file does not belong to organization`() {
      val unassociatedFileId = insertFile()
      insertSplat(fileId = unassociatedFileId)

      assertThrows<FileNotFoundException> {
        service.deleteOrganizationSplat(organizationId, unassociatedFileId)
      }
    }

    @Test
    fun `throws exception if splat does not exist`() {
      val fileWithoutSplat = insertOrganizationMediaFile(fileId = insertFile())

      assertThrows<FileNotFoundException> {
        service.deleteOrganizationSplat(organizationId, fileWithoutSplat)
      }
    }

    @Test
    fun `throws exception if user does not have permission`() {
      val otherOrgId = insertOrganization()
      val otherFileId = insertFile()
      insertOrganizationMediaFile(fileId = otherFileId, organizationId = otherOrgId)
      insertSplat(fileId = otherFileId, organizationId = otherOrgId)

      assertThrows<OrganizationNotFoundException> {
        service.deleteOrganizationSplat(otherOrgId, otherFileId)
      }
    }
  }

  @Nested
  inner class GetObservationSplatInfo {
    @Test
    fun `returns origin position when it exists`() {
      val originPosition = CoordinateModel(10.0, 20.0, 30.0)
      insertSplat(originPosition = originPosition)

      val position1 = CoordinateModel(1.0, 2.0, 3.0)
      val id1 = insertSplatAnnotation(title = "Annotation 1", position = position1)

      val expected =
          SplatInfoModel(
              annotations =
                  listOf(
                      ExistingSplatAnnotationModel(
                          id = id1,
                          title = "Annotation 1",
                          position = position1,
                          fileId = fileId,
                      ),
                  ),
              cameraPosition = null,
              groundColor = null,
              originPosition = originPosition,
              skyColor = null,
          )

      assertEquals(expected, service.getObservationSplatInfo(observationId, fileId))
    }

    @Test
    fun `returns null origin position when record does not exist`() {
      insertSplat()
      val position1 = CoordinateModel(1.0, 2.0, 3.0)
      val id1 = insertSplatAnnotation(title = "Annotation 1", position = position1)

      val expected =
          SplatInfoModel(
              annotations =
                  listOf(
                      ExistingSplatAnnotationModel(
                          id = id1,
                          title = "Annotation 1",
                          position = position1,
                          fileId = fileId,
                      ),
                  ),
              cameraPosition = null,
              groundColor = null,
              originPosition = null,
              skyColor = null,
          )

      assertEquals(expected, service.getObservationSplatInfo(observationId, fileId))
    }

    @Test
    fun `returns null origin position when all coordinates are null`() {
      insertSplat(originPosition = null)

      val position1 = CoordinateModel(1.0, 2.0, 3.0)
      val id1 = insertSplatAnnotation(title = "Annotation 1", position = position1)

      val expected =
          SplatInfoModel(
              annotations =
                  listOf(
                      ExistingSplatAnnotationModel(
                          id = id1,
                          title = "Annotation 1",
                          position = position1,
                          fileId = fileId,
                      ),
                  ),
              cameraPosition = null,
              groundColor = null,
              originPosition = null,
              skyColor = null,
          )

      assertEquals(expected, service.getObservationSplatInfo(observationId, fileId))
    }

    @Test
    fun `returns all annotations with origin position`() {
      val originPosition = CoordinateModel(5.0, 10.0, 15.0)
      insertSplat(originPosition = originPosition)

      val position1 = CoordinateModel(1.0, 2.0, 3.0)
      val cameraPosition1 = CoordinateModel(4.0, 5.0, 6.0)
      val id1 =
          insertSplatAnnotation(
              title = "Test Annotation 1",
              bodyText = "Description 1",
              label = "Label 1",
              position = position1,
              cameraPosition = cameraPosition1,
          )

      val position2 = CoordinateModel(7.0, 8.0, 9.0)
      val id2 = insertSplatAnnotation(title = "Test Annotation 2", position = position2)

      val expected =
          SplatInfoModel(
              annotations =
                  listOf(
                      ExistingSplatAnnotationModel(
                          id = id1,
                          title = "Test Annotation 1",
                          bodyText = "Description 1",
                          label = "Label 1",
                          position = position1,
                          cameraPosition = cameraPosition1,
                          fileId = fileId,
                      ),
                      ExistingSplatAnnotationModel(
                          id = id2,
                          title = "Test Annotation 2",
                          position = position2,
                          fileId = fileId,
                      ),
                  ),
              cameraPosition = null,
              groundColor = null,
              originPosition = originPosition,
              skyColor = null,
          )

      assertEquals(expected, service.getObservationSplatInfo(observationId, fileId))
    }

    @Test
    fun `returns empty annotations list when none exist`() {
      val originPosition = CoordinateModel(10.0, 20.0, 30.0)
      insertSplat(originPosition = originPosition)

      val expected =
          SplatInfoModel(
              annotations = emptyList(),
              cameraPosition = null,
              groundColor = null,
              originPosition = originPosition,
              skyColor = null,
          )

      assertEquals(expected, service.getObservationSplatInfo(observationId, fileId))
    }

    @Test
    fun `returns camera position when it exists`() {
      val cameraPosition = CoordinateModel(40.0, 50.0, 60.0)
      insertSplat(cameraPosition = cameraPosition)

      val expected =
          SplatInfoModel(
              annotations = emptyList(),
              cameraPosition = cameraPosition,
              groundColor = null,
              originPosition = null,
              skyColor = null,
          )

      assertEquals(expected, service.getObservationSplatInfo(observationId, fileId))
    }

    @Test
    fun `returns both origin and camera positions when they exist`() {
      val originPosition = CoordinateModel(10.0, 20.0, 30.0)
      val cameraPosition = CoordinateModel(40.0, 50.0, 60.0)
      insertSplat(originPosition = originPosition, cameraPosition = cameraPosition)

      val expected =
          SplatInfoModel(
              annotations = emptyList(),
              cameraPosition = cameraPosition,
              groundColor = null,
              originPosition = originPosition,
              skyColor = null,
          )

      assertEquals(expected, service.getObservationSplatInfo(observationId, fileId))
    }

    @Test
    fun `returns both sky and ground colors when they exist`() {
      insertSplat(groundColor = "#FF0000", skyColor = "#00FF00")

      val expected =
          SplatInfoModel(
              annotations = emptyList(),
              cameraPosition = null,
              groundColor = "#FF0000",
              originPosition = null,
              skyColor = "#00FF00",
          )

      assertEquals(expected, service.getObservationSplatInfo(observationId, fileId))
    }

    @Test
    fun `returns scene bounds when present`() {
      val sceneBounds = CoordinateModel(1.0, 2.0, 3.0, 4.0)
      insertSplat(sceneBounds = sceneBounds)

      val expected =
          SplatInfoModel(
              annotations = emptyList(),
              cameraPosition = null,
              groundColor = null,
              originPosition = null,
              sceneBounds = sceneBounds,
              skyColor = null,
          )

      assertEquals(expected, service.getObservationSplatInfo(observationId, fileId))
    }

    @Test
    fun `returns ground plane when present`() {
      val groundPlane =
          listOf(
              CoordinateModel(1.0, 2.0, 3.0),
              CoordinateModel(4.0, 5.0, 6.0),
              CoordinateModel(7.0, 8.0, 9.0),
          )
      insertSplat(groundPlane = groundPlane)

      val expected =
          SplatInfoModel(
              annotations = emptyList(),
              cameraPosition = null,
              groundColor = null,
              groundPlane = groundPlane,
              originPosition = null,
              skyColor = null,
          )
      assertEquals(expected, service.getObservationSplatInfo(observationId, fileId))
    }

    @Test
    fun `returns average camera height when present`() {
      insertSplat(averageCameraHeight = BigDecimal("7.25"))

      val expected =
          SplatInfoModel(
              annotations = emptyList(),
              averageCameraHeight = BigDecimal("7.25"),
              cameraPosition = null,
              groundColor = null,
              originPosition = null,
              skyColor = null,
          )

      assertEquals(expected, service.getObservationSplatInfo(observationId, fileId))
    }

    @Test
    fun `throws exception if file is not associated with observation`() {
      val otherFileId = insertFile()

      assertThrows<FileNotFoundException> {
        service.getObservationSplatInfo(observationId, otherFileId)
      }
    }

    @Test
    fun `throws exception if user does not have permission to read observation`() {
      insertSplat()
      deleteOrganizationUser()

      assertThrows<ObservationNotFoundException> {
        service.getObservationSplatInfo(observationId, fileId)
      }
    }

    @Test
    fun `throws exception if splat does not exist for file`() {
      insertSplat()
      val fileWithoutSplat = insertFile()
      insertObservationMediaFile(fileId = fileWithoutSplat)

      assertThrows<FileNotFoundException> {
        service.getObservationSplatInfo(observationId, fileWithoutSplat)
      }
    }
  }

  @Nested
  inner class RecordBirdnetSuccess {
    private lateinit var fileId: FileId
    private val videoUrl = URI("s3://bucket/prefix/videos/video.mp4")
    private val audioUrl = URI("s3://bucket/prefix/videos/video_birdnet.wav")

    @BeforeEach
    fun setUp() {
      fileId = insertFile(storageUrl = videoUrl)
      insertBirdnetResult(fileId = fileId, assetStatus = AssetStatus.Preparing)
      every { fileStore.getPath(videoUrl) } returns Path("videos/video.mp4")
      every { fileStore.getUrl(Path("videos/video_birdnet.wav")) } returns audioUrl
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `updates status to Ready and records completed time and confirmed audio`(
        withAudio: Boolean
    ) {
      val audioOutput =
          if (withAudio) SplatterResponseOutputPayload("bucket", "prefix/videos/video_birdnet.wav")
          else null

      service.recordBirdnetSuccess(fileId, audioOutput)

      assertTableEquals(
          BirdnetResultsRecord(
              assetStatusId = AssetStatus.Ready,
              audioStorageUrl = audioUrl.takeIf { withAudio },
              completedTime = clock.instant(),
              createdBy = user.userId,
              createdTime = clock.instant(),
              fileId = fileId,
          )
      )
    }
  }

  @Nested
  inner class RecordBirdnetError {
    private lateinit var fileId: FileId

    @BeforeEach
    fun setUp() {
      fileId = insertFile()
      insertBirdnetResult(fileId = fileId, assetStatus = AssetStatus.Preparing)
    }

    @Test
    fun `updates status to Errored and sets error message and completed time`() {
      val errorMessage = "Test error message"

      service.recordBirdnetError(fileId, errorMessage)

      assertTableEquals(
          BirdnetResultsRecord(
              fileId = fileId,
              createdBy = user.userId,
              createdTime = clock.instant(),
              assetStatusId = AssetStatus.Errored,
              completedTime = clock.instant(),
              errorMessage = errorMessage,
          )
      )
    }
  }

  @Nested
  inner class RecordSplatSuccess {
    private lateinit var fileId: FileId

    @BeforeEach
    fun setUp() {
      fileId = insertFile()
      insertSplat(fileId = fileId, assetStatus = AssetStatus.Preparing)
    }

    @Test
    fun `publishes SplatGenerationCompletedEvent`() {
      service.recordSplatSuccess(fileId)

      eventPublisher.assertEventPublished(
          SplatGenerationCompletedEvent(
              fileId = fileId,
              organizationId = organizationId,
              uploadedByUserId = user.userId,
              videoUploadedTime = clock.instant(),
          )
      )
    }

    @Test
    fun `updates status to Ready and sets completed time`() {
      service.recordSplatSuccess(fileId)

      assertTableEquals(
          SplatsRecord(
              fileId = fileId,
              createdBy = user.userId,
              createdTime = clock.instant(),
              assetStatusId = AssetStatus.Ready,
              completedTime = clock.instant(),
              organizationId = organizationId,
              needsAttention = false,
              splatStorageUrl = URI("s3://bucket/splat"),
          )
      )
    }

    @Test
    fun `saves sky and ground color when model metadata is provided`() {
      service.recordSplatSuccess(
          fileId,
          ModelMetadataModel(skyColor = "#87CEEB", groundColor = "#8B4513"),
      )

      assertTableEquals(
          SplatsRecord(
              fileId = fileId,
              createdBy = user.userId,
              createdTime = clock.instant(),
              assetStatusId = AssetStatus.Ready,
              completedTime = clock.instant(),
              organizationId = organizationId,
              needsAttention = false,
              splatStorageUrl = URI("s3://bucket/splat"),
              skyColor = "#87CEEB",
              groundColor = "#8B4513",
          )
      )
    }

    @Test
    fun `saves average camera height when model metadata is provided`() {
      service.recordSplatSuccess(
          fileId,
          ModelMetadataModel(averageCameraHeight = BigDecimal("5.75")),
      )

      assertTableEquals(
          SplatsRecord(
              fileId = fileId,
              createdBy = user.userId,
              createdTime = clock.instant(),
              assetStatusId = AssetStatus.Ready,
              completedTime = clock.instant(),
              organizationId = organizationId,
              needsAttention = false,
              splatStorageUrl = URI("s3://bucket/splat"),
              averageCameraHeight = BigDecimal("5.75"),
          )
      )
    }

    @Test
    fun `does not overwrite average camera height when modelMetadata is null`() {
      dslContext.deleteFrom(SPLATS).where(SPLATS.FILE_ID.eq(fileId)).execute()
      insertSplat(
          fileId = fileId,
          assetStatus = AssetStatus.Preparing,
          averageCameraHeight = BigDecimal("3.0"),
      )

      service.recordSplatSuccess(fileId, null)

      assertTableEquals(
          SplatsRecord(
              fileId = fileId,
              createdBy = user.userId,
              createdTime = clock.instant(),
              assetStatusId = AssetStatus.Ready,
              completedTime = clock.instant(),
              organizationId = organizationId,
              needsAttention = false,
              splatStorageUrl = URI("s3://bucket/splat"),
              averageCameraHeight = BigDecimal("3.0"),
          )
      )
    }

    @Test
    fun `invalid sky and ground colors are set to null`() {
      dslContext.deleteFrom(SPLATS).where(SPLATS.FILE_ID.eq(fileId)).execute()
      insertSplat(
          fileId = fileId,
          assetStatus = AssetStatus.Preparing,
          skyColor = "#87CEEB",
          groundColor = "#8B4513",
      )
      service.recordSplatSuccess(
          fileId,
          ModelMetadataModel(skyColor = "#FFFFFFFF", groundColor = "#0000"),
      )

      assertTableEquals(
          SplatsRecord(
              fileId = fileId,
              createdBy = user.userId,
              createdTime = clock.instant(),
              assetStatusId = AssetStatus.Ready,
              completedTime = clock.instant(),
              organizationId = organizationId,
              needsAttention = false,
              splatStorageUrl = URI("s3://bucket/splat"),
              skyColor = null,
              groundColor = null,
          )
      )
    }

    @Test
    fun `does not save sky and ground color when model metadata is null`() {
      service.recordSplatSuccess(fileId, null)

      assertTableEquals(
          SplatsRecord(
              fileId = fileId,
              createdBy = user.userId,
              createdTime = clock.instant(),
              assetStatusId = AssetStatus.Ready,
              completedTime = clock.instant(),
              organizationId = organizationId,
              needsAttention = false,
              splatStorageUrl = URI("s3://bucket/splat"),
              skyColor = null,
              groundColor = null,
          )
      )
    }

    @Test
    fun `saves scene bounds when model metadata includes them`() {
      service.recordSplatSuccess(
          fileId,
          ModelMetadataModel(
              sceneBounds = CoordinateModel(1.0, 2.0, 3.0, 4.0),
          ),
      )

      val geoJson =
          dslContext
              .select(DSL.field("ST_AsGeoJSON(scene_bounds)", String::class.java))
              .from(SPLATS)
              .where(SPLATS.FILE_ID.eq(fileId))
              .fetchOne()!!
              .value1()
      assertEquals("{\"type\":\"Point\",\"coordinates\":[1,2,3]}", geoJson)
    }

    @Test
    fun `saves ground plane when model metadata includes it`() {
      service.recordSplatSuccess(
          fileId,
          ModelMetadataModel(
              groundPlane =
                  listOf(
                      CoordinateModel(1.0, 2.0, 3.0),
                      CoordinateModel(4.0, 5.0, 6.0),
                      CoordinateModel(7.0, 8.0, 9.0),
                  ),
          ),
      )

      val geoJson =
          dslContext
              .select(DSL.field("ST_AsGeoJSON(ground_plane)", String::class.java))
              .from(SPLATS)
              .where(SPLATS.FILE_ID.eq(fileId))
              .fetchOne()!!
              .value1()
      assertEquals("""{"type":"MultiPoint","coordinates":[[1,2,3],[4,5,6],[7,8,9]]}""", geoJson)
    }
  }

  @Nested
  inner class RecordSplatError {
    private lateinit var fileId: FileId

    @BeforeEach
    fun setUp() {
      fileId = insertFile()
      insertSplat(fileId = fileId, assetStatus = AssetStatus.Preparing)
    }

    @Test
    fun `publishes SplatGenerationFailedEvent`() {
      service.recordSplatError(fileId, "test error")

      eventPublisher.assertEventPublished(
          SplatGenerationFailedEvent(
              fileId = fileId,
              organizationId = organizationId,
              uploadedByUserId = user.userId,
              videoUploadedTime = clock.instant(),
          )
      )
    }
  }

  @Nested
  inner class GenerateObservationSplat {
    @BeforeEach
    fun setUp() {
      every { fileStore.getPath(any()) } answers { java.nio.file.Paths.get("/path/to/video.mp4") }
      every { fileStore.getUrl(any()) } answers
          {
            val path = firstArg<java.nio.file.Path>()
            URI("s3://bucket/${path.fileName}")
          }
      every { sqsTemplate.send(any<String>(), any<SplatterRequestMessage>()) } returns
          mockk(relaxed = true)
    }

    @Test
    fun `associates splat with organization that owns observation`() {
      insertOrganization()

      service.generateObservationSplat(
          observationId = observationId,
          fileId = fileId,
          runBirdnet = false,
      )

      assertTableEquals(
          SplatsRecord(
              fileId = fileId,
              createdBy = user.userId,
              createdTime = clock.instant(),
              assetStatusId = AssetStatus.Preparing,
              splatStorageUrl = URI("s3://bucket/video.sog"),
              organizationId = organizationId,
              needsAttention = false,
          )
      )
    }

    @Test
    fun `creates BirdNet result record when runBirdnet is true`() {
      val messageSlot = slot<SplatterRequestMessage>()
      every { sqsTemplate.send(any<String>(), capture(messageSlot)) } returns mockk(relaxed = true)

      service.generateObservationSplat(
          observationId = observationId,
          fileId = fileId,
          runBirdnet = true,
      )

      assertTableEquals(
          BirdnetResultsRecord(
              fileId = fileId,
              createdBy = user.userId,
              createdTime = clock.instant(),
              assetStatusId = AssetStatus.Preparing,
              resultsStorageUrl = URI("s3://bucket/video_birdnet.json"),
          )
      )
      assertEquals(
          SplatterRequestFileLocation("bucket", "video_birdnet.wav"),
          messageSlot.captured.birdnetAudioOutput,
          "BirdNET audio output",
      )
    }

    @Test
    fun `does not create BirdNet result record when runBirdnet is false`() {
      val messageSlot = slot<SplatterRequestMessage>()
      every { sqsTemplate.send(any<String>(), capture(messageSlot)) } returns mockk(relaxed = true)

      service.generateObservationSplat(
          observationId = observationId,
          fileId = fileId,
          runBirdnet = false,
      )

      assertTableEmpty(BIRDNET_RESULTS)
      assertNull(messageSlot.captured.birdnetAudioOutput, "BirdNET audio output")
    }

    @Test
    fun `updates existing BirdNet result when force is true`() {
      insertBirdnetResult(
          assetStatus = AssetStatus.Ready,
          audioStorageUrl = URI("s3://bucket/video_birdnet.wav"),
          fileId = fileId,
      )

      service.generateObservationSplat(
          observationId = observationId,
          fileId = fileId,
          force = true,
          runBirdnet = true,
      )

      assertTableEquals(
          BirdnetResultsRecord(
              fileId = fileId,
              createdBy = user.userId,
              createdTime = Instant.EPOCH,
              assetStatusId = AssetStatus.Preparing,
          )
      )
    }
  }

  @Nested
  inner class OnFileDeletionStartedEvent {
    @Test
    fun `deletes splat and BirdNet audio when the source file loses its last reference`() {
      val url = URI("s3://bucket/file.sog")
      val jobArchiveUrl = URI("s3://bucket/file.sog-job.tar.gz")
      val audioUrl = URI("s3://bucket/file_birdnet.wav")
      val sourceUrl = URI("s3://bucket/file.mov")
      val sourceFileId = insertFile(contentType = "video/quicktime", storageUrl = sourceUrl)

      every { fileStore.delete(audioUrl) } just Runs
      every { fileStore.delete(sourceUrl) } just Runs
      every { fileStore.delete(url) } just Runs
      every { fileStore.delete(jobArchiveUrl) } throws NoSuchFileException("Missing!")

      insertSplat(fileId = sourceFileId, splatStorageUrl = url)
      insertBirdnetResult(audioStorageUrl = audioUrl, fileId = sourceFileId)
      eventPublisher.register<FileDeletionStartedEvent>(service::on)
      val fileService = FileService(dslContext, clock, eventPublisher, filesDao, fileStore)

      fileService.on(FileReferenceDeletedEvent(sourceFileId))

      verify(exactly = 1) { fileStore.delete(audioUrl) }
      verify(exactly = 1) { fileStore.delete(sourceUrl) }
      verify(exactly = 1) { fileStore.delete(url) }
      verify(exactly = 1) { fileStore.delete(jobArchiveUrl) }

      assertTableEmpty(BIRDNET_RESULTS)
      assertTableEmpty(SPLATS)
      assertNull(dslContext.fetchOne(FILES, FILES.ID.eq(sourceFileId)), "Source file")
    }

    @Test
    fun `deletes additional files when media file is deleted`() {
      val url = URI("s3://bucket/file.sog")

      every { fileStore.delete(any()) } just Runs

      insertSplat(splatStorageUrl = url)
      val additionalFileId = insertOrganizationMediaFile(fileId = insertFile())
      insertSplatAdditionalFile(splatFileId = fileId, fileId = additionalFileId, type = "imu")

      service.on(FileDeletionStartedEvent(fileId, "video/quicktime"))

      assertTableEmpty(SPLATS)
      assertTableEmpty(SPLAT_ADDITIONAL_FILES)
      assertTableEmpty(ORGANIZATION_MEDIA_FILES)

      eventPublisher.assertEventPublished(FileReferenceDeletedEvent(additionalFileId))
    }
  }

  @Nested
  inner class GenerateOrganizationMediaSplat {
    private lateinit var orgFileId: FileId

    @BeforeEach
    fun setUp() {
      orgFileId = insertOrganizationMediaFile()

      every { fileStore.getPath(any()) } answers { java.nio.file.Paths.get("/path/to/video.mp4") }
      every { fileStore.getUrl(any()) } answers
          {
            val path = firstArg<java.nio.file.Path>()
            URI("s3://bucket/${path.fileName}")
          }
      every { sqsTemplate.send(any<String>(), any<SplatterRequestMessage>()) } returns
          mockk(relaxed = true)
    }

    @Test
    fun `creates splat record and sends SQS message`() {
      service.generateOrganizationMediaSplat(
          organizationId = organizationId,
          fileId = orgFileId,
          runBirdnet = false,
      )

      assertTableEquals(
          SplatsRecord(
              fileId = orgFileId,
              createdBy = user.userId,
              createdTime = clock.instant(),
              assetStatusId = AssetStatus.Preparing,
              splatStorageUrl = URI("s3://bucket/video.sog"),
              organizationId = organizationId,
              needsAttention = false,
          )
      )

      verify(exactly = 1) { sqsTemplate.send(any<String>(), any<SplatterRequestMessage>()) }
    }

    @Test
    fun `creates BirdNet result record when runBirdnet is true`() {
      service.generateOrganizationMediaSplat(
          organizationId = organizationId,
          fileId = orgFileId,
          runBirdnet = true,
      )

      assertTableEquals(
          BirdnetResultsRecord(
              fileId = orgFileId,
              createdBy = user.userId,
              createdTime = clock.instant(),
              assetStatusId = AssetStatus.Preparing,
              resultsStorageUrl = URI("s3://bucket/video_birdnet.json"),
          )
      )
    }

    @Test
    fun `does not create BirdNet result when runBirdnet is false`() {
      service.generateOrganizationMediaSplat(
          organizationId = organizationId,
          fileId = orgFileId,
          runBirdnet = false,
      )

      assertTableEmpty(BIRDNET_RESULTS)
    }

    @Test
    fun `throws FileNotFoundException when file does not belong to organization`() {
      val unassociatedFileId = insertFile()

      assertThrows<FileNotFoundException> {
        service.generateOrganizationMediaSplat(
            organizationId = organizationId,
            fileId = unassociatedFileId,
        )
      }
    }

    @Test
    fun `throws FileNotFoundException when file belongs to different organization`() {
      val otherOrgId = insertOrganization()
      insertOrganizationUser(organizationId = otherOrgId, role = Role.Admin)
      val otherOrgFileId =
          insertOrganizationMediaFile(fileId = insertFile(), organizationId = otherOrgId)

      assertThrows<FileNotFoundException> {
        service.generateOrganizationMediaSplat(
            organizationId = organizationId,
            fileId = otherOrgFileId,
        )
      }
    }

    @Test
    fun `does not send SQS message when splat already exists and force is false`() {
      insertSplat(fileId = orgFileId, assetStatus = AssetStatus.Ready)

      service.generateOrganizationMediaSplat(
          organizationId = organizationId,
          fileId = orgFileId,
          force = false,
          runBirdnet = false,
      )

      verify(exactly = 0) { sqsTemplate.send(any<String>(), any<SplatterRequestMessage>()) }
    }

    @Test
    fun `sends SQS message when splat already exists and force is true`() {
      insertSplat(fileId = orgFileId, assetStatus = AssetStatus.Ready)

      service.generateOrganizationMediaSplat(
          organizationId = organizationId,
          fileId = orgFileId,
          force = true,
          runBirdnet = false,
      )

      verify(exactly = 1) { sqsTemplate.send(any<String>(), any<SplatterRequestMessage>()) }

      assertTableEquals(
          SplatsRecord(
              fileId = orgFileId,
              createdBy = user.userId,
              createdTime = Instant.EPOCH,
              assetStatusId = AssetStatus.Preparing,
              splatStorageUrl = URI("s3://bucket/splat"),
              organizationId = organizationId,
              needsAttention = false,
          )
      )
    }

    @Test
    fun `includes additional files and their types in SQS message`() {
      insertSplat(fileId = orgFileId, assetStatus = AssetStatus.Ready)
      insertSplatAdditionalFile(
          splatFileId = orgFileId,
          fileId = insertFile(storageUrl = "s3://bucket/frames.zip"),
          type = "frames",
      )
      insertSplatAdditionalFile(
          splatFileId = orgFileId,
          fileId = insertFile(storageUrl = "s3://bucket/imu.json"),
          type = "imu",
      )

      val messageSlot = slot<SplatterRequestMessage>()
      every { sqsTemplate.send(any<String>(), capture(messageSlot)) } returns mockk(relaxed = true)

      service.generateOrganizationMediaSplat(
          organizationId = organizationId,
          fileId = orgFileId,
          force = true,
          runBirdnet = false,
      )

      assertEquals(
          listOf(
              SplatterRequestFileLocation("bucket", "frames.zip", "frames"),
              SplatterRequestFileLocation("bucket", "imu.json", "imu"),
          ),
          messageSlot.captured.additionalFiles,
          "Request additional files",
      )
    }

    @Test
    fun `throws exception when splat already has additional files`() {
      insertSplat(fileId = orgFileId, assetStatus = AssetStatus.Ready)
      val oldImuFileId = insertFile(fileName = "imu.json", storageUrl = "s3://bucket/old-imu.json")
      insertOrganizationMediaFile(fileId = oldImuFileId)
      insertSplatAdditionalFile(splatFileId = orgFileId, fileId = oldImuFileId, type = "imu")
      val newImuFileId = insertFile(fileName = "imu.json", storageUrl = "s3://bucket/new-imu.json")
      insertOrganizationMediaFile(fileId = newImuFileId)

      assertThrows<SplatAdditionalFilesExistException> {
        service.generateOrganizationMediaSplat(
            organizationId = organizationId,
            fileId = orgFileId,
            force = true,
            runBirdnet = false,
            additionalFiles = mapOf(newImuFileId to "imu"),
        )
      }

      assertTableEquals(
          SplatAdditionalFilesRecord(
              fileId = oldImuFileId,
              splatFileId = orgFileId,
              type = "imu",
          ),
          "Existing additional files",
      )

      assertTableEquals(
          listOf(
              OrganizationMediaFilesRecord(fileId = orgFileId, organizationId = organizationId),
              OrganizationMediaFilesRecord(fileId = oldImuFileId, organizationId = organizationId),
              OrganizationMediaFilesRecord(fileId = newImuFileId, organizationId = organizationId),
          )
      )

      eventPublisher.assertEventNotPublished(FileReferenceDeletedEvent(oldImuFileId))
      verify(exactly = 0) { sqsTemplate.send(any<String>(), any<SplatterRequestMessage>()) }
    }

    @Test
    fun `adds additional files to an existing splat that has none`() {
      insertSplat(fileId = orgFileId, assetStatus = AssetStatus.Ready)
      val imuFileId = insertFile(fileName = "imu.json", storageUrl = "s3://bucket/imu.json")
      insertOrganizationMediaFile(fileId = imuFileId)

      val messageSlot = slot<SplatterRequestMessage>()
      every { sqsTemplate.send(any<String>(), capture(messageSlot)) } returns mockk(relaxed = true)

      service.generateOrganizationMediaSplat(
          organizationId = organizationId,
          fileId = orgFileId,
          force = true,
          runBirdnet = false,
          additionalFiles = mapOf(imuFileId to "imu"),
      )

      assertTableEquals(
          SplatAdditionalFilesRecord(
              fileId = imuFileId,
              splatFileId = orgFileId,
              type = "imu",
          )
      )

      assertEquals(
          listOf(SplatterRequestFileLocation("bucket", "imu.json", "imu")),
          messageSlot.captured.additionalFiles,
          "Request additional files",
      )
    }

    @Test
    fun `does not add additional files if the generation request fails`() {
      insertSplat(fileId = orgFileId, assetStatus = AssetStatus.Ready)
      val imuFileId = insertFile(fileName = "imu.json", storageUrl = "s3://bucket/imu.json")
      insertOrganizationMediaFile(fileId = imuFileId)

      every { sqsTemplate.send(any<String>(), any<SplatterRequestMessage>()) } throws
          RuntimeException("Request queue unavailable")

      assertThrows<RuntimeException> {
        service.generateOrganizationMediaSplat(
            organizationId = organizationId,
            fileId = orgFileId,
            force = true,
            runBirdnet = false,
            additionalFiles = mapOf(imuFileId to "imu"),
        )
      }

      assertTableEmpty(SPLAT_ADDITIONAL_FILES)
    }

    @Test
    fun `sends no additional files when splat has none`() {
      val messageSlot = slot<SplatterRequestMessage>()
      every { sqsTemplate.send(any<String>(), capture(messageSlot)) } returns mockk(relaxed = true)

      service.generateOrganizationMediaSplat(
          organizationId = organizationId,
          fileId = orgFileId,
          runBirdnet = false,
      )

      assertEquals(
          emptyList<SplatterRequestFileLocation>(),
          messageSlot.captured.additionalFiles,
          "Request additional files",
      )
    }

    @Test
    fun `throws exception when user is not a member of the organization`() {
      deleteOrganizationUser()

      assertThrows<OrganizationNotFoundException> {
        service.generateOrganizationMediaSplat(
            organizationId = organizationId,
            fileId = orgFileId,
        )
      }
    }
  }

  @Nested
  inner class ReadOrganizationSplat {
    private lateinit var orgFileId: FileId

    @BeforeEach
    fun setUp() {
      orgFileId = insertOrganizationMediaFile()
    }

    @Test
    fun `returns splat data for a valid ready file`() {
      val splatUrl = URI("s3://bucket/splat.sog")
      insertSplat(fileId = orgFileId, assetStatus = AssetStatus.Ready, splatStorageUrl = splatUrl)

      val expectedStream = SizedInputStream(ByteArrayInputStream(ByteArray(10)), 10)
      every { fileStore.read(splatUrl) } returns expectedStream

      val result = service.readOrganizationSplat(organizationId, orgFileId)

      assertEquals(10L, result.size, "Stream size")
    }

    @Test
    fun `throws FileNotFoundException when file does not belong to organization`() {
      val unassociatedFileId = insertFile()
      insertSplat(fileId = unassociatedFileId)

      assertThrows<FileNotFoundException> {
        service.readOrganizationSplat(organizationId, unassociatedFileId)
      }
    }

    @Test
    fun `throws SplatNotReadyException when splat status is Preparing`() {
      insertSplat(fileId = orgFileId, assetStatus = AssetStatus.Preparing)

      assertThrows<SplatNotReadyException> {
        service.readOrganizationSplat(organizationId, orgFileId)
      }
    }

    @Test
    fun `throws SplatGenerationFailedException when splat status is Errored`() {
      insertSplat(fileId = orgFileId, assetStatus = AssetStatus.Errored)

      assertThrows<SplatGenerationFailedException> {
        service.readOrganizationSplat(organizationId, orgFileId)
      }
    }

    @Test
    fun `throws FileNotFoundException when no splat record exists for file`() {
      assertThrows<FileNotFoundException> {
        service.readOrganizationSplat(organizationId, orgFileId)
      }
    }

    @Test
    fun `throws exception when user is not a member of the organization`() {
      insertSplat(fileId = orgFileId)
      deleteOrganizationUser()

      assertThrows<OrganizationNotFoundException> {
        service.readOrganizationSplat(organizationId, orgFileId)
      }
    }
  }

  @Nested
  inner class GetOrganizationSplatInfo {
    private lateinit var orgFileId: FileId

    @BeforeEach
    fun setUp() {
      orgFileId = insertOrganizationMediaFile()
    }

    @Test
    fun `returns annotations and positions`() {
      val originPosition = CoordinateModel(10.0, 20.0, 30.0)
      val cameraPosition = CoordinateModel(40.0, 50.0, 60.0)
      insertSplat(
          fileId = orgFileId,
          originPosition = originPosition,
          cameraPosition = cameraPosition,
      )

      val annotationPosition = CoordinateModel(1.0, 2.0, 3.0)
      val annotationId =
          insertSplatAnnotation(
              fileId = orgFileId,
              title = "Test Annotation",
              bodyText = "Description",
              label = "Label",
              position = annotationPosition,
          )

      val result = service.getOrganizationSplatInfo(organizationId, orgFileId)

      val expected =
          SplatInfoModel(
              annotations =
                  listOf(
                      ExistingSplatAnnotationModel(
                          id = annotationId,
                          title = "Test Annotation",
                          bodyText = "Description",
                          label = "Label",
                          position = annotationPosition,
                          fileId = orgFileId,
                      ),
                  ),
              cameraPosition = cameraPosition,
              groundColor = null,
              originPosition = originPosition,
              skyColor = null,
          )

      assertEquals(expected, result)
    }

    @Test
    fun `returns empty annotations and null positions when none set`() {
      insertSplat(fileId = orgFileId)

      val result = service.getOrganizationSplatInfo(organizationId, orgFileId)

      assertEquals(
          SplatInfoModel(
              annotations = emptyList(),
              cameraPosition = null,
              groundColor = null,
              originPosition = null,
              skyColor = null,
          ),
          result,
      )
    }

    @Test
    fun `throws FileNotFoundException when file does not belong to organization`() {
      val unassociatedFileId = insertFile()
      insertSplat(fileId = unassociatedFileId)

      assertThrows<FileNotFoundException> {
        service.getOrganizationSplatInfo(organizationId, unassociatedFileId)
      }
    }

    @Test
    fun `throws FileNotFoundException when splat does not exist for file`() {
      assertThrows<FileNotFoundException> {
        service.getOrganizationSplatInfo(organizationId, orgFileId)
      }
    }

    @Test
    fun `throws exception when user is not a member of the organization`() {
      insertSplat(fileId = orgFileId)
      deleteOrganizationUser()

      assertThrows<OrganizationNotFoundException> {
        service.getOrganizationSplatInfo(organizationId, orgFileId)
      }
    }
  }

  @Nested
  inner class SetOrganizationSplatAnnotations {
    private lateinit var orgFileId: FileId

    @BeforeEach
    fun setUp() {
      orgFileId = insertOrganizationMediaFile()
      insertSplat(fileId = orgFileId)
    }

    @Test
    fun `creates new annotations`() {
      val position = CoordinateModel(1.0, 2.0, 3.0)
      val cameraPos = CoordinateModel(4.0, 5.0, 6.0)

      val annotations =
          listOf(
              NewSplatAnnotationModel(
                  id = null,
                  title = "Annotation 1",
                  bodyText = "Body",
                  label = "Label",
                  position = position,
                  cameraPosition = cameraPos,
                  fileId = orgFileId,
              ),
          )

      service.setOrganizationSplatAnnotations(organizationId, orgFileId, annotations)

      assertTableEquals(
          listOf(
              SplatAnnotationsRecord(
                  fileId = orgFileId,
                  createdBy = user.userId,
                  createdTime = clock.instant(),
                  modifiedBy = user.userId,
                  modifiedTime = clock.instant(),
                  title = "Annotation 1",
                  bodyText = "Body",
                  label = "Label",
                  position = position.toPoint(),
                  cameraPosition = cameraPos.toPoint(),
              )
          )
      )
    }

    @Test
    fun `deletes all annotations when empty list provided`() {
      val position = CoordinateModel(1.0, 2.0, 3.0)
      insertSplatAnnotation(fileId = orgFileId, title = "Delete Me", position = position)

      service.setOrganizationSplatAnnotations(organizationId, orgFileId, emptyList())

      assertTableEmpty(SPLAT_ANNOTATIONS)
    }

    @Test
    fun `throws FileNotFoundException when file does not belong to organization`() {
      val unassociatedFileId = insertFile()
      insertSplat(fileId = unassociatedFileId)

      assertThrows<FileNotFoundException> {
        service.setOrganizationSplatAnnotations(organizationId, unassociatedFileId, emptyList())
      }
    }

    @Test
    fun `throws FileNotFoundException when splat does not exist for file`() {
      val fileWithoutSplat = insertOrganizationMediaFile(fileId = insertFile())

      assertThrows<FileNotFoundException> {
        service.setOrganizationSplatAnnotations(organizationId, fileWithoutSplat, emptyList())
      }
    }

    @Test
    fun `throws exception when user is not a member of the organization`() {
      deleteOrganizationUser()

      assertThrows<OrganizationNotFoundException> {
        service.setOrganizationSplatAnnotations(organizationId, orgFileId, emptyList())
      }
    }
  }

  @Nested
  inner class SetObservationSplatNeedsAttention {
    @BeforeEach
    fun setUp() {
      insertSplat(fileId = fileId)
    }

    @Test
    fun `sets needs attention on splat`() {
      service.setObservationSplatNeedsAttention(observationId, fileId, true)

      val record = dslContext.fetchOne(SPLATS, SPLATS.FILE_ID.eq(fileId))!!
      assertEquals(true, record.needsAttention)
    }

    @Test
    fun `throws exception if file does not belong to organization`() {
      val unassociatedFileId = insertFile()
      insertSplat(fileId = unassociatedFileId)

      assertThrows<FileNotFoundException> {
        service.setObservationSplatNeedsAttention(observationId, unassociatedFileId, true)
      }
    }

    @Test
    fun `throws exception if splat does not exist`() {
      val fileWithoutSplat = insertFile()
      insertObservationMediaFile(fileId = fileWithoutSplat)

      assertThrows<FileNotFoundException> {
        service.setObservationSplatNeedsAttention(observationId, fileWithoutSplat, true)
      }
    }

    @Test
    fun `throws exception if user does not have permission`() {
      insertOrganization()
      insertPlantingSite()
      insertStratum()
      insertSubstratum()
      insertMonitoringPlot()
      val otherObservationId = insertObservation()
      insertObservationPlot()
      val otherFileId = insertFile()
      insertObservationMediaFile(fileId = otherFileId)
      insertSplat(fileId = otherFileId)

      assertThrows<ObservationNotFoundException> {
        service.setObservationSplatNeedsAttention(otherObservationId, otherFileId, true)
      }
    }

    @Test
    fun `publishes event when needs attention is set to true`() {
      service.setObservationSplatNeedsAttention(observationId, fileId, true)

      eventPublisher.assertEventPublished(
          SplatMarkedNeedsAttentionEvent(
              fileId = fileId,
              markedByUserId = user.userId,
              organizationId = organizationId,
              uploadedByUserId = user.userId,
              videoUploadedTime = Instant.EPOCH,
          )
      )
    }

    @Test
    fun `does not publish event when needs attention is set to false`() {
      service.setObservationSplatNeedsAttention(observationId, fileId, false)

      eventPublisher.assertEventNotPublished<SplatMarkedNeedsAttentionEvent>()
    }

    @Test
    fun `does not publish redundant event when needs attention was already true`() {
      service.setObservationSplatNeedsAttention(observationId, fileId, true)
      eventPublisher.clear()

      service.setObservationSplatNeedsAttention(observationId, fileId, true)
      eventPublisher.assertEventNotPublished<SplatMarkedNeedsAttentionEvent>()
    }
  }

  @Nested
  inner class SetOrganizationSplatNeedsAttention {
    private lateinit var orgFileId: FileId

    @BeforeEach
    fun setUp() {
      orgFileId = insertOrganizationMediaFile()
      insertSplat(fileId = orgFileId)
    }

    @Test
    fun `sets needs attention on splat`() {
      service.setOrganizationSplatNeedsAttention(organizationId, orgFileId, true)

      val record = dslContext.fetchOne(SPLATS, SPLATS.FILE_ID.eq(orgFileId))!!
      assertEquals(true, record.needsAttention)
    }

    @Test
    fun `clears needs attention when false is passed`() {
      service.setOrganizationSplatNeedsAttention(organizationId, orgFileId, true)
      service.setOrganizationSplatNeedsAttention(organizationId, orgFileId, false)

      val record = dslContext.fetchOne(SPLATS, SPLATS.FILE_ID.eq(orgFileId))!!
      assertEquals(false, record.needsAttention)
    }

    @Test
    fun `throws exception if file does not belong to organization`() {
      val unassociatedFileId = insertFile()
      insertSplat(fileId = unassociatedFileId)

      assertThrows<FileNotFoundException> {
        service.setOrganizationSplatNeedsAttention(organizationId, unassociatedFileId, true)
      }
    }

    @Test
    fun `throws exception if splat does not exist`() {
      val fileWithoutSplat = insertOrganizationMediaFile(fileId = insertFile())

      assertThrows<FileNotFoundException> {
        service.setOrganizationSplatNeedsAttention(organizationId, fileWithoutSplat, true)
      }
    }

    @Test
    fun `throws exception if user does not have permission`() {
      val otherOrgId = insertOrganization()
      val otherFileId = insertFile()
      insertOrganizationMediaFile(fileId = otherFileId, organizationId = otherOrgId)
      insertSplat(fileId = otherFileId, organizationId = otherOrgId)

      assertThrows<OrganizationNotFoundException> {
        service.setOrganizationSplatNeedsAttention(otherOrgId, otherFileId, true)
      }
    }

    @Test
    fun `publishes event when needs attention is set to true`() {
      service.setOrganizationSplatNeedsAttention(organizationId, orgFileId, true)

      eventPublisher.assertEventPublished(
          SplatMarkedNeedsAttentionEvent(
              fileId = orgFileId,
              markedByUserId = user.userId,
              organizationId = organizationId,
              uploadedByUserId = user.userId,
              videoUploadedTime = Instant.EPOCH,
          )
      )
    }

    @Test
    fun `does not publish event when needs attention is set to false`() {
      service.setOrganizationSplatNeedsAttention(organizationId, orgFileId, false)

      eventPublisher.assertEventNotPublished<SplatMarkedNeedsAttentionEvent>()
    }

    @Test
    fun `does not publish redundant event when needs attention was already true`() {
      service.setOrganizationSplatNeedsAttention(organizationId, orgFileId, true)
      eventPublisher.clear()

      service.setOrganizationSplatNeedsAttention(organizationId, orgFileId, true)

      eventPublisher.assertEventNotPublished<SplatMarkedNeedsAttentionEvent>()
    }
  }

  @Nested
  inner class OnOrganizationVideoUploadedEvent {
    private lateinit var orgFileId: FileId

    @BeforeEach
    fun setUp() {
      orgFileId = insertOrganizationMediaFile()

      every { fileStore.getPath(any()) } returns Path("/1.sog")
      every { fileStore.getUrl(any()) } returns URI("s3://bucket/1.sog")
      every { sqsTemplate.send(any(), any<SplatterRequestMessage>()) } returns mockk(relaxed = true)
    }

    @Test
    fun `triggers splat generation on video upload`() {
      service.on(OrganizationVideoUploadedEvent(orgFileId, organizationId))

      assertTableEquals(
          SplatsRecord(
              assetStatusId = AssetStatus.Preparing,
              createdBy = user.userId,
              createdTime = clock.instant(),
              fileId = orgFileId,
              needsAttention = false,
              organizationId = organizationId,
              splatStorageUrl = URI("s3://bucket/1.sog"),
          )
      )

      verify(exactly = 1) { sqsTemplate.send(any<String>(), any<SplatterRequestMessage>()) }
    }

    @Test
    fun `does not propagate exceptions from splat generation`() {
      every { fileStore.getPath(any()) } throws RuntimeException("Simulated failure")

      service.on(OrganizationVideoUploadedEvent(orgFileId, organizationId))

      assertTableEmpty(SPLATS)
    }

    @Test
    fun `does not generate splat when upload is part of a file batch`() {
      val fileBatchId = insertFileBatch(batchType = FileBatchType.Splat)
      service.on(OrganizationVideoUploadedEvent(orgFileId, organizationId, fileBatchId))

      assertTableEmpty(SPLATS)
      verify(exactly = 0) { sqsTemplate.send(any<String>(), any<SplatterRequestMessage>()) }
    }
  }

  @Nested
  inner class OnFileBatchFinishedUploadingEvent {
    @BeforeEach
    fun setUp() {
      every { fileStore.getPath(any()) } answers { java.nio.file.Paths.get("/path/to/video.mp4") }
      every { fileStore.getUrl(any()) } answers
          {
            val path = firstArg<java.nio.file.Path>()
            URI("s3://bucket/${path.fileName}")
          }
      every { sqsTemplate.send(any<String>(), any<SplatterRequestMessage>()) } returns
          mockk(relaxed = true)
    }

    @Test
    fun `generates splat with the additional files in a batch`() {
      val fileBatchId = insertFileBatch()
      val videoFileId =
          insertFile(
              contentType = "video/mp4",
              fileBatchId = fileBatchId,
              fileName = "video.mp4",
              storageUrl = "s3://bucket/video.mp4",
          )
      insertOrganizationMediaFile(fileId = videoFileId)
      val framesFileId =
          insertFile(
              contentType = "application/json+frames",
              fileBatchId = fileBatchId,
              fileName = "frames.jsonl",
              storageUrl = "s3://bucket/frames.jsonl",
          )
      val imuFileId =
          insertFile(
              contentType = "application/json+imu",
              fileBatchId = fileBatchId,
              fileName = "imu.json",
              storageUrl = "s3://bucket/imu.json",
          )
      val sessionMetaFileId =
          insertFile(
              contentType = "application/json+sessionMeta",
              fileBatchId = fileBatchId,
              fileName = "capture-3.json",
              storageUrl = "s3://bucket/capture-3.json",
          )

      val messageSlot = slot<SplatterRequestMessage>()
      every { sqsTemplate.send(any<String>(), capture(messageSlot)) } returns mockk(relaxed = true)

      service.on(FileBatchFinishedUploadingEvent(fileBatchId))

      assertTableEquals(
          SplatsRecord(
              assetStatusId = AssetStatus.Preparing,
              createdBy = user.userId,
              createdTime = clock.instant(),
              fileId = videoFileId,
              needsAttention = false,
              organizationId = organizationId,
              splatStorageUrl = URI("s3://bucket/video.sog"),
          )
      )

      assertTableEquals(
          listOf(
              SplatAdditionalFilesRecord(
                  fileId = framesFileId,
                  splatFileId = videoFileId,
                  type = "frames",
              ),
              SplatAdditionalFilesRecord(
                  fileId = imuFileId,
                  splatFileId = videoFileId,
                  type = "imu",
              ),
              SplatAdditionalFilesRecord(
                  fileId = sessionMetaFileId,
                  splatFileId = videoFileId,
                  type = "session-meta",
              ),
          )
      )
      assertEquals(
          SplatterRequestFileLocation("bucket", "video.mp4"),
          messageSlot.captured.input,
          "Request input file location",
      )
      assertEquals(
          listOf(
              SplatterRequestFileLocation(
                  "bucket",
                  "frames.jsonl",
                  "frames",
              ),
              SplatterRequestFileLocation("bucket", "imu.json", "imu"),
              SplatterRequestFileLocation(
                  "bucket",
                  "capture-3.json",
                  "session-meta",
              ),
          ),
          messageSlot.captured.additionalFiles,
          "Request additional files",
      )
    }

    @Test
    fun `ignores batch files whose content types have no additional file type suffix`() {
      val fileBatchId = insertFileBatch()
      val videoFileId =
          insertFile(
              contentType = "video/mp4",
              fileBatchId = fileBatchId,
              fileName = "video.mp4",
              storageUrl = "s3://bucket/video.mp4",
          )
      insertOrganizationMediaFile(fileId = videoFileId)
      insertFile(contentType = "text/plain", fileBatchId = fileBatchId, fileName = "notes.txt")
      insertFile(
          contentType = "application/json+",
          fileBatchId = fileBatchId,
          fileName = "imu.json",
      )
      insertFile(
          contentType = "text/plain; charset=utf-8",
          fileBatchId = fileBatchId,
          fileName = "readme.txt",
      )

      val messageSlot = slot<SplatterRequestMessage>()
      every { sqsTemplate.send(any<String>(), capture(messageSlot)) } returns mockk(relaxed = true)

      service.on(FileBatchFinishedUploadingEvent(fileBatchId))

      dslContext.fetchSingle(SPLATS, SPLATS.FILE_ID.eq(videoFileId))
      assertTableEmpty(SPLAT_ADDITIONAL_FILES)
      assertEquals(
          emptyList<SplatterRequestFileLocation>(),
          messageSlot.captured.additionalFiles,
          "Request additional files",
      )
    }

    @Test
    fun `ignores batch files whose types are ambiguous`() {
      val fileBatchId = insertFileBatch()
      val videoFileId =
          insertFile(
              contentType = "video/mp4",
              fileBatchId = fileBatchId,
              fileName = "video.mp4",
              storageUrl = "s3://bucket/video.mp4",
          )
      insertOrganizationMediaFile(fileId = videoFileId)
      insertFile(
          contentType = "application/json+unknown",
          fileBatchId = fileBatchId,
          fileName = "imu.json",
          storageUrl = "s3://bucket/imu.json",
      )
      insertFile(
          contentType = "text/csv+unknown",
          fileBatchId = fileBatchId,
          fileName = "imu.csv",
          storageUrl = "s3://bucket/imu.csv",
      )
      val framesFileId =
          insertFile(
              contentType = "application/json+frames",
              fileBatchId = fileBatchId,
              fileName = "frames.jsonl",
              storageUrl = "s3://bucket/frames.jsonl",
          )

      val messageSlot = slot<SplatterRequestMessage>()
      every { sqsTemplate.send(any<String>(), capture(messageSlot)) } returns mockk(relaxed = true)

      service.on(FileBatchFinishedUploadingEvent(fileBatchId))

      dslContext.fetchSingle(SPLATS, SPLATS.FILE_ID.eq(videoFileId))
      assertTableEquals(
          SplatAdditionalFilesRecord(
              fileId = framesFileId,
              splatFileId = videoFileId,
              type = "frames",
          )
      )
      assertEquals(
          listOf(
              SplatterRequestFileLocation(
                  "bucket",
                  "frames.jsonl",
                  "frames",
              )
          ),
          messageSlot.captured.additionalFiles,
          "Request additional files",
      )
    }

    @CsvSource(
        "application/json+imu,imu",
        "application/json+sessionMeta,session-meta",
        "application/json+IMUData,imu-data",
        "application/json+cameraIMU,camera-imu",
        "application/json+GPS,gps",
        "application/json+already-kebab,already-kebab",
        "application/vnd.custom+json+imu,imu",
        "application/json+imu; charset=utf-8,imu",
        "application/json+sessionMeta ;charset=utf-8,session-meta",
    )
    @ParameterizedTest(name = "{0} -> {1}")
    fun `derives additional file type from content type suffix`(
        contentType: String,
        expectedType: String,
    ) {
      val fileBatchId = insertFileBatch()
      val videoFileId =
          insertFile(
              contentType = "video/mp4",
              fileBatchId = fileBatchId,
              fileName = "video.mp4",
              storageUrl = "s3://bucket/video.mp4",
          )
      insertOrganizationMediaFile(fileId = videoFileId)
      val additionalFileId =
          insertFile(
              contentType = contentType,
              fileBatchId = fileBatchId,
              fileName = "additional.json",
              storageUrl = "s3://bucket/additional.json",
          )

      val messageSlot = slot<SplatterRequestMessage>()
      every { sqsTemplate.send(any<String>(), capture(messageSlot)) } returns mockk(relaxed = true)

      service.on(FileBatchFinishedUploadingEvent(fileBatchId))

      assertTableEquals(
          SplatAdditionalFilesRecord(
              fileId = additionalFileId,
              splatFileId = videoFileId,
              type = expectedType,
          )
      )
      assertEquals(
          listOf(SplatterRequestFileLocation("bucket", "additional.json", expectedType)),
          messageSlot.captured.additionalFiles,
          "Request additional files",
      )
    }

    @Test
    fun `ignores batch files whose content types normalize to the same type`() {
      val fileBatchId = insertFileBatch()
      val videoFileId =
          insertFile(
              contentType = "video/mp4",
              fileBatchId = fileBatchId,
              fileName = "video.mp4",
              storageUrl = "s3://bucket/video.mp4",
          )
      insertOrganizationMediaFile(fileId = videoFileId)
      insertFile(
          contentType = "application/json+sessionMeta",
          fileBatchId = fileBatchId,
          fileName = "sessionMeta.json",
          storageUrl = "s3://bucket/sessionMeta.json",
      )
      insertFile(
          contentType = "application/json+session-meta",
          fileBatchId = fileBatchId,
          fileName = "session-meta.json",
          storageUrl = "s3://bucket/session-meta.json",
      )

      val messageSlot = slot<SplatterRequestMessage>()
      every { sqsTemplate.send(any<String>(), capture(messageSlot)) } returns mockk(relaxed = true)

      service.on(FileBatchFinishedUploadingEvent(fileBatchId))

      dslContext.fetchSingle(SPLATS, SPLATS.FILE_ID.eq(videoFileId))
      assertTableEmpty(SPLAT_ADDITIONAL_FILES)
      assertEquals(
          emptyList<SplatterRequestFileLocation>(),
          messageSlot.captured.additionalFiles,
          "Request additional files",
      )
    }

    @Test
    fun `does nothing when batch has no organization video`() {
      val fileBatchId = insertFileBatch()
      insertFile(contentType = "application/json", fileBatchId = fileBatchId)
      insertFile(contentType = "image/jpeg", fileBatchId = fileBatchId)

      service.on(FileBatchFinishedUploadingEvent(fileBatchId))

      assertTableEmpty(SPLATS)
      verify(exactly = 0) { sqsTemplate.send(any<String>(), any<SplatterRequestMessage>()) }
    }

    @Test
    fun `does not generate splat when video is not organization media`() {
      val fileBatchId = insertFileBatch()
      insertFile(contentType = "video/mp4", fileBatchId = fileBatchId)
      insertFile(contentType = "application/json", fileBatchId = fileBatchId)

      service.on(FileBatchFinishedUploadingEvent(fileBatchId))

      assertTableEmpty(SPLATS)
      verify(exactly = 0) { sqsTemplate.send(any<String>(), any<SplatterRequestMessage>()) }
    }
  }

  @Nested
  inner class GetSplatInfoMedia {
    @BeforeEach
    fun setUp() {
      insertOrganizationMediaFile(fileId = fileId)
      insertSplat()
    }

    @Test
    fun `returns media ordered by position and grouped per annotation`() {
      val annotation1 = insertSplatAnnotation(title = "Annotation 1")
      val annotation2 = insertSplatAnnotation(title = "Annotation 2")
      val video = insertFile(contentType = "video/mp4")
      val photo = insertFile(contentType = "image/jpeg")

      insertSplatAnnotationMedia(splatAnnotationId = annotation1, fileId = video, position = 1)
      insertSplatAnnotationMedia(splatAnnotationId = annotation1, fileId = photo, position = 0)

      val info = service.getOrganizationSplatInfo(organizationId, fileId)

      val media1 = info.annotations.first { it.id == annotation1 }.media
      val media2 = info.annotations.first { it.id == annotation2 }.media

      assertEquals(
          listOf(
              SplatAnnotationMediaModel(photo, "image/jpeg", 0),
              SplatAnnotationMediaModel(video, "video/mp4", 1),
          ),
          media1,
      )
      assertEquals(emptyList<SplatAnnotationMediaModel>(), media2)
    }

    @Test
    fun `returns media ordered by position and grouped per annotation via observation`() {
      val annotation1 = insertSplatAnnotation(title = "Annotation 1")
      val annotation2 = insertSplatAnnotation(title = "Annotation 2")
      val video = insertFile(contentType = "video/mp4")
      val photo = insertFile(contentType = "image/jpeg")

      insertSplatAnnotationMedia(splatAnnotationId = annotation1, fileId = video, position = 1)
      insertSplatAnnotationMedia(splatAnnotationId = annotation1, fileId = photo, position = 0)

      val info = service.getObservationSplatInfo(observationId, fileId)

      val media1 = info.annotations.first { it.id == annotation1 }.media
      val media2 = info.annotations.first { it.id == annotation2 }.media

      assertEquals(
          listOf(
              SplatAnnotationMediaModel(photo, "image/jpeg", 0),
              SplatAnnotationMediaModel(video, "video/mp4", 1),
          ),
          media1,
      )
      assertEquals(emptyList<SplatAnnotationMediaModel>(), media2)
    }
  }
}
