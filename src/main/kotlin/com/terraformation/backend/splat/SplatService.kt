package com.terraformation.backend.splat

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.config.TerrawareServerConfig
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.event.OrganizationVideoUploadedEvent
import com.terraformation.backend.customer.model.PermissionRequirements
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.FileBatchNotFoundException
import com.terraformation.backend.db.FileNotFoundException
import com.terraformation.backend.db.OrganizationNotFoundException
import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.default_schema.AssetStatus
import com.terraformation.backend.db.default_schema.FileBatchType
import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.tables.references.BIRDNET_RESULTS
import com.terraformation.backend.db.default_schema.tables.references.FILES
import com.terraformation.backend.db.default_schema.tables.references.FILE_BATCHES
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATION_MEDIA_FILES
import com.terraformation.backend.db.default_schema.tables.references.SPLATS
import com.terraformation.backend.db.default_schema.tables.references.SPLAT_ADDITIONAL_FILES
import com.terraformation.backend.db.default_schema.tables.references.SPLAT_ANNOTATIONS
import com.terraformation.backend.db.default_schema.tables.references.SPLAT_ANNOTATION_MEDIA
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_MEDIA_FILES
import com.terraformation.backend.file.S3FileStore
import com.terraformation.backend.file.SizedInputStream
import com.terraformation.backend.file.event.FileBatchFinishedUploadingEvent
import com.terraformation.backend.file.event.FileDeletionStartedEvent
import com.terraformation.backend.file.event.FileReferenceDeletedEvent
import com.terraformation.backend.log.perClassLogger
import com.terraformation.backend.splat.event.SplatDeletedEvent
import com.terraformation.backend.splat.event.SplatGenerationCompletedEvent
import com.terraformation.backend.splat.event.SplatGenerationFailedEvent
import com.terraformation.backend.splat.event.SplatMarkedNeedsAttentionEvent
import com.terraformation.backend.splat.sqs.SplatterRequestFileLocation
import com.terraformation.backend.splat.sqs.SplatterRequestMessage
import com.terraformation.backend.tracking.db.ObservationNotFoundException
import io.awspring.cloud.sqs.operations.SqsTemplate
import jakarta.inject.Named
import java.net.URI
import java.nio.file.NoSuchFileException
import java.time.InstantSource
import kotlin.io.path.Path
import kotlin.io.path.pathString
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.event.EventListener
import org.springframework.http.MediaType

@ConditionalOnProperty("terraware.splatter.enabled")
@Named
class SplatService(
    private val clock: InstantSource,
    config: TerrawareServerConfig,
    private val dslContext: DSLContext,
    private val eventPublisher: ApplicationEventPublisher,
    private val fileStore: S3FileStore,
    private val parentFetcher: ParentFetcher,
    private val sqsTemplate: SqsTemplate,
) {
  private val log = perClassLogger()

  private val splatFileExtension = ".sog"
  private val splatMimeType = MediaType.APPLICATION_OCTET_STREAM_VALUE

  private val requestQueueUrl = requireNotNull(config.splatter.requestQueueUrl).toString()
  private val responseQueueUrl = requireNotNull(config.splatter.responseQueueUrl)
  private val s3BucketName = requireNotNull(config.s3BucketName)

  fun listObservationSplats(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId? = null,
      fileId: FileId? = null,
  ): List<ObservationSplatModel> {
    requirePermissions { readObservation(observationId) }

    val conditions =
        with(OBSERVATION_MEDIA_FILES) {
          listOfNotNull(
              OBSERVATION_ID.eq(observationId),
              monitoringPlotId?.let { MONITORING_PLOT_ID.eq(monitoringPlotId) },
              fileId?.let { FILE_ID.eq(fileId) },
          )
        }

    return dslContext
        .select(
            OBSERVATION_MEDIA_FILES.MONITORING_PLOT_ID,
            OBSERVATION_MEDIA_FILES.OBSERVATION_ID,
            SPLATS.ASSET_STATUS_ID,
            SPLATS.FILE_ID,
        )
        .from(OBSERVATION_MEDIA_FILES)
        .join(SPLATS)
        .on(OBSERVATION_MEDIA_FILES.FILE_ID.eq(SPLATS.FILE_ID))
        .where(conditions)
        .orderBy(OBSERVATION_MEDIA_FILES.MONITORING_PLOT_ID, OBSERVATION_MEDIA_FILES.FILE_ID)
        .fetch { ObservationSplatModel.of(it) }
  }

  fun listObservationBirdnetResults(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId? = null,
      fileId: FileId? = null,
  ): List<ObservationBirdnetResultModel> {
    requirePermissions { readObservation(observationId) }

    val conditions =
        with(OBSERVATION_MEDIA_FILES) {
          listOfNotNull(
              OBSERVATION_ID.eq(observationId),
              monitoringPlotId?.let { MONITORING_PLOT_ID.eq(monitoringPlotId) },
              fileId?.let { FILE_ID.eq(fileId) },
          )
        }

    return dslContext
        .select(
            OBSERVATION_MEDIA_FILES.MONITORING_PLOT_ID,
            OBSERVATION_MEDIA_FILES.OBSERVATION_ID,
            BIRDNET_RESULTS.ASSET_STATUS_ID,
            BIRDNET_RESULTS.FILE_ID,
            BIRDNET_RESULTS.RESULTS_STORAGE_URL,
        )
        .from(OBSERVATION_MEDIA_FILES)
        .join(BIRDNET_RESULTS)
        .on(OBSERVATION_MEDIA_FILES.FILE_ID.eq(BIRDNET_RESULTS.FILE_ID))
        .where(conditions)
        .orderBy(OBSERVATION_MEDIA_FILES.MONITORING_PLOT_ID, OBSERVATION_MEDIA_FILES.FILE_ID)
        .fetch { ObservationBirdnetResultModel.of(it) }
  }

  fun readSplat(fileId: FileId): SizedInputStream {
    requireReadPermission(fileId, resolveSplatFile(fileId))
    return readSplatContent(fileId)
  }

  fun generateSplat(
      fileId: FileId,
      force: Boolean = false,
      params: SplatGenerationParams = SplatGenerationParams(),
      runBirdnet: Boolean = true,
  ) {
    val context = resolveSplatFile(fileId)
    requireReadPermission(fileId, context)
    generateSplat(context.organizationId, fileId, force, params, runBirdnet)
  }

  fun getSplatInfo(fileId: FileId): SplatInfoModel {
    requireReadPermission(fileId, resolveSplatFile(fileId))
    return getSplatInfoForFile(fileId)
  }

  fun setSplatAnnotations(fileId: FileId, annotations: List<SplatAnnotationModel<*>>) {
    requireReadPermission(fileId, resolveSplatFile(fileId))
    ensureSplat(fileId)
    setSplatAnnotationsForFile(fileId, annotations)
  }

  fun setSplatNeedsAttention(fileId: FileId, needsAttention: Boolean) {
    val context = resolveSplatFile(fileId)
    requireUpdatePermission(fileId, context)
    ensureSplat(fileId)
    setSplatNeedsAttention(context.organizationId, fileId, needsAttention)
  }

  fun deleteSplat(fileId: FileId) {
    val context = resolveSplatFile(fileId)
    requireUpdatePermission(fileId, context)
    ensureSplat(fileId)
    deleteSplatRows(fileId, context.organizationId)
  }

  fun readObservationSplat(observationId: ObservationId, fileId: FileId): SizedInputStream {
    ensureObservationFile(observationId, fileId)

    return readSplatContent(fileId)
  }

  fun generateObservationSplat(
      observationId: ObservationId,
      fileId: FileId,
      force: Boolean = false,
      params: SplatGenerationParams = SplatGenerationParams(),
      runBirdnet: Boolean = true,
  ) {
    ensureObservationFile(observationId, fileId)

    val organizationId =
        parentFetcher.getOrganizationId(observationId)
            ?: throw ObservationNotFoundException(observationId)

    generateSplat(organizationId, fileId, force, params, runBirdnet)
  }

  fun generateOrganizationMediaSplat(
      organizationId: OrganizationId,
      fileId: FileId,
      force: Boolean = false,
      params: SplatGenerationParams = SplatGenerationParams(),
      runBirdnet: Boolean = true,
      additionalFiles: Map<FileId, SplatAdditionalFileType> = emptyMap(),
  ) {
    ensureOrganizationMediaFile(organizationId, fileId)

    generateSplat(organizationId, fileId, force, params, runBirdnet, additionalFiles)
  }

  fun readOrganizationSplat(organizationId: OrganizationId, fileId: FileId): SizedInputStream {
    ensureOrganizationMediaFile(organizationId, fileId)

    return readSplatContent(fileId)
  }

  fun getOrganizationSplatInfo(
      organizationId: OrganizationId,
      fileId: FileId,
  ): SplatInfoModel {
    ensureOrganizationMediaFile(organizationId, fileId)

    return getSplatInfoForFile(fileId)
  }

  fun setOrganizationSplatAnnotations(
      organizationId: OrganizationId,
      fileId: FileId,
      annotations: List<SplatAnnotationModel<*>>,
  ) {
    ensureOrganizationMediaFile(organizationId, fileId)
    ensureSplat(fileId)

    setSplatAnnotationsForFile(fileId, annotations)
  }

  fun setObservationSplatNeedsAttention(
      observationId: ObservationId,
      fileId: FileId,
      needsAttention: Boolean,
  ) {
    requirePermissions { updateObservation(observationId) }
    ensureObservationFile(observationId, fileId)
    ensureSplat(fileId)

    val organizationId =
        parentFetcher.getOrganizationId(observationId)
            ?: throw ObservationNotFoundException(observationId)

    setSplatNeedsAttention(organizationId, fileId, needsAttention)
  }

  fun setOrganizationSplatNeedsAttention(
      organizationId: OrganizationId,
      fileId: FileId,
      needsAttention: Boolean,
  ) {
    requirePermissions { updateOrganizationMedia(organizationId) }
    ensureOrganizationMediaFile(organizationId, fileId)
    ensureSplat(fileId)

    setSplatNeedsAttention(organizationId, fileId, needsAttention)
  }

  fun deleteObservationSplat(observationId: ObservationId, fileId: FileId) {
    requirePermissions { updateObservation(observationId) }
    ensureObservationFile(observationId, fileId)
    ensureSplat(fileId)

    val organizationId =
        parentFetcher.getOrganizationId(observationId)
            ?: throw ObservationNotFoundException(observationId)

    deleteSplatRows(fileId, organizationId)
  }

  fun deleteOrganizationSplat(organizationId: OrganizationId, fileId: FileId) {
    requirePermissions { updateOrganizationMedia(organizationId) }
    ensureOrganizationMediaFile(organizationId, fileId)
    ensureSplat(fileId)

    deleteSplatRows(fileId, organizationId)
  }

  private fun deleteSplatRows(fileId: FileId, organizationId: OrganizationId) {
    val splatRecord = dslContext.fetchSingle(SPLATS, SPLATS.FILE_ID.eq(fileId))

    val additionalFileIds = dslContext.transactionResult { _ ->
      val unreferencedFileIds = deleteAdditionalFiles(fileId)
      dslContext.deleteFrom(SPLAT_ANNOTATIONS).where(SPLAT_ANNOTATIONS.FILE_ID.eq(fileId)).execute()
      dslContext.deleteFrom(BIRDNET_RESULTS).where(BIRDNET_RESULTS.FILE_ID.eq(fileId)).execute()
      dslContext.deleteFrom(SPLATS).where(SPLATS.FILE_ID.eq(fileId)).execute()

      unreferencedFileIds
    }

    publishAdditionalFilesDeleted(additionalFileIds)

    eventPublisher.publishEvent(
        SplatDeletedEvent(
            deletedByUserId = currentUser().userId,
            fileId = fileId,
            organizationId = organizationId,
            uploadedByUserId = splatRecord.createdBy!!,
            videoUploadedTime = splatRecord.createdTime!!,
        )
    )
  }

  fun recordSplatError(fileId: FileId, errorMessage: String) {
    log.error("Splat generation failed for file $fileId: $errorMessage")

    val splatRecord = dslContext.fetchOne(SPLATS, SPLATS.FILE_ID.eq(fileId))
    if (splatRecord == null) {
      log.warn(
          "No splats row found for file $fileId; might have been deleted before processing was done"
      )
      return
    }

    splatRecord.assetStatusId = AssetStatus.Errored
    splatRecord.completedTime = clock.instant()
    splatRecord.errorMessage = errorMessage
    splatRecord.update()

    eventPublisher.publishEvent(
        SplatGenerationFailedEvent(
            fileId = fileId,
            organizationId = splatRecord.organizationId!!,
            uploadedByUserId = splatRecord.createdBy!!,
            videoUploadedTime = splatRecord.createdTime!!,
        )
    )
  }

  fun recordSplatSuccess(fileId: FileId, modelMetadata: ModelMetadataModel? = null) {
    log.info("Splat generation completed for file $fileId")

    val splatRecord = dslContext.fetchOne(SPLATS, SPLATS.FILE_ID.eq(fileId))
    if (splatRecord == null) {
      log.warn(
          "No splats row found for file $fileId; might have been deleted before processing was done"
      )
      return
    }

    with(SPLATS) {
      val skyColor =
          modelMetadata?.skyColor?.let { color ->
            if (isValidHexColor(color)) {
              color
            } else {
              log.warn("Invalid sky color $color for file $fileId")
              null
            }
          }

      val groundColor =
          modelMetadata?.groundColor?.let { color ->
            if (isValidHexColor(color)) {
              color
            } else {
              log.warn("Invalid ground color $color for file $fileId")
              null
            }
          }

      dslContext
          .update(SPLATS)
          .set(ASSET_STATUS_ID, AssetStatus.Ready)
          .set(COMPLETED_TIME, clock.instant())
          .let { step ->
            if (modelMetadata != null) {
              step
                  .set(AVERAGE_CAMERA_HEIGHT, modelMetadata.averageCameraHeight)
                  .set(SKY_COLOR, skyColor)
                  .set(GROUND_COLOR, groundColor)
            } else {
              step
            }
          }
          .let { step ->
            if (modelMetadata?.sceneBounds != null) {
              step.set(SCENE_BOUNDS, modelMetadata.sceneBounds.toPointField())
            } else {
              step
            }
          }
          .let { step ->
            if (modelMetadata?.groundPlane != null) {
              step.set(GROUND_PLANE, modelMetadata.groundPlane.toMultiPointField())
            } else {
              step
            }
          }
          .where(FILE_ID.eq(fileId))
          .execute()
    }

    eventPublisher.publishEvent(
        SplatGenerationCompletedEvent(
            fileId = fileId,
            organizationId = splatRecord.organizationId!!,
            uploadedByUserId = splatRecord.createdBy!!,
            videoUploadedTime = splatRecord.createdTime!!,
        )
    )
  }

  private fun isValidHexColor(color: String?): Boolean =
      color == null || color.matches(Regex("^#([A-Fa-f0-9]{6}|[A-Fa-f0-9]{3})$"))

  fun getObservationSplatInfo(
      observationId: ObservationId,
      fileId: FileId,
  ): SplatInfoModel {
    ensureObservationFile(observationId, fileId)

    return getSplatInfoForFile(fileId)
  }

  fun recordBirdnetError(fileId: FileId, errorMessage: String) {
    log.error("BirdNet generation failed for file $fileId: $errorMessage")

    with(BIRDNET_RESULTS) {
      dslContext
          .update(BIRDNET_RESULTS)
          .set(ASSET_STATUS_ID, AssetStatus.Errored)
          .set(COMPLETED_TIME, clock.instant())
          .set(ERROR_MESSAGE, errorMessage)
          .where(FILE_ID.eq(fileId))
          .execute()
    }
  }

  fun recordBirdnetSuccess(fileId: FileId) {
    log.info("BirdNet generation completed for file $fileId")

    with(BIRDNET_RESULTS) {
      dslContext
          .update(BIRDNET_RESULTS)
          .set(ASSET_STATUS_ID, AssetStatus.Ready)
          .set(COMPLETED_TIME, clock.instant())
          .where(FILE_ID.eq(fileId))
          .execute()
    }
  }

  fun setObservationSplatAnnotations(
      observationId: ObservationId,
      fileId: FileId,
      annotations: List<SplatAnnotationModel<*>>,
  ) {
    ensureObservationFile(observationId, fileId)
    ensureSplat(fileId)

    setSplatAnnotationsForFile(fileId, annotations)
  }

  private fun generateSplat(
      organizationId: OrganizationId,
      fileId: FileId,
      force: Boolean = false,
      params: SplatGenerationParams,
      runBirdnet: Boolean = false,
      additionalFiles: Map<FileId, SplatAdditionalFileType> = emptyMap(),
  ) {
    val videoUrl =
        dslContext.fetchValue(FILES.STORAGE_URL, FILES.ID.eq(fileId))
            ?: throw FileNotFoundException(fileId)
    val outputPathPrefix = fileStore.getPath(videoUrl).pathString.substringBeforeLast('.')
    val splatUrl = fileStore.getUrl(Path(outputPathPrefix + splatFileExtension))
    val birdnetUrl =
        if (runBirdnet) {
          fileStore.getUrl(Path(outputPathPrefix + "_birdnet.json"))
        } else {
          null
        }

    dslContext.transaction { _ ->
      val splatIsNew = insertOrRestartSplat(fileId, organizationId, splatUrl, force)

      // Concurrent generation requests for the same file all contend for the same splats row, so by
      // the time this runs, a competing request has either committed its additional files or rolled
      // them back; checking any earlier could let two requests each add a disjoint set of files.
      if (additionalFiles.isNotEmpty() && hasAdditionalFiles(fileId)) {
        throw SplatAdditionalFilesExistException(fileId)
      }

      if (birdnetUrl != null) {
        insertOrRestartBirdnetResult(fileId, birdnetUrl, force)
      }

      if (!splatIsNew && !force) {
        log.info(
            "Splat record already exists for file $fileId; ignoring additional generation request"
        )

        return@transaction
      }

      insertAdditionalFiles(fileId, additionalFiles)

      sqsTemplate.send(
          requestQueueUrl,
          SplatterRequestMessage(
              abortAfter = params.abortAfter,
              additionalFiles = listAdditionalFileLocations(fileId),
              birdnetOutput = birdnetUrl?.let { fileLocation(it) },
              input = fileLocation(videoUrl),
              jobId = fileId.toString(),
              output = fileLocation(splatUrl),
              responseQueueUrl = responseQueueUrl,
              restartAt = params.restartAt,
              restoreJob = params.restartAt != null,
              stepArgs = params.stepArgs,
          ),
      )

      log.info(
          "Requested splat generation for file $fileId${if (runBirdnet) " with BirdNet" else ""}"
      )
    }
  }

  /**
   * Inserts a splat row, or moves an existing one back to [AssetStatus.Preparing] if [force] is
   * true.
   *
   * @return True if there was no splat row for the file yet.
   */
  private fun insertOrRestartSplat(
      fileId: FileId,
      organizationId: OrganizationId,
      splatUrl: URI,
      force: Boolean,
  ): Boolean {
    val rowsInserted =
        with(SPLATS) {
          dslContext
              .insertInto(SPLATS)
              .set(ASSET_STATUS_ID, AssetStatus.Preparing)
              .set(CREATED_BY, currentUser().userId)
              .set(CREATED_TIME, clock.instant())
              .set(FILE_ID, fileId)
              .set(NEEDS_ATTENTION, false)
              .set(ORGANIZATION_ID, organizationId)
              .set(SPLAT_STORAGE_URL, splatUrl)
              .onConflictDoNothing()
              .execute()
        }

    if (rowsInserted == 0 && force) {
      with(SPLATS) {
        dslContext
            .update(SPLATS)
            .set(ASSET_STATUS_ID, AssetStatus.Preparing)
            .where(FILE_ID.eq(fileId))
            .execute()
      }
    }

    return rowsInserted == 1
  }

  /**
   * Inserts a BirdNet result row, or moves an existing one back to [AssetStatus.Preparing] if
   * [force] is true.
   */
  private fun insertOrRestartBirdnetResult(fileId: FileId, birdnetUrl: URI, force: Boolean) {
    val rowsInserted =
        with(BIRDNET_RESULTS) {
          dslContext
              .insertInto(BIRDNET_RESULTS)
              .set(ASSET_STATUS_ID, AssetStatus.Preparing)
              .set(CREATED_BY, currentUser().userId)
              .set(CREATED_TIME, clock.instant())
              .set(FILE_ID, fileId)
              .set(RESULTS_STORAGE_URL, birdnetUrl)
              .onConflictDoNothing()
              .execute()
        }

    if (rowsInserted == 0 && force) {
      with(BIRDNET_RESULTS) {
        dslContext
            .update(BIRDNET_RESULTS)
            .set(ASSET_STATUS_ID, AssetStatus.Preparing)
            .where(FILE_ID.eq(fileId))
            .execute()
      }
    }
  }

  private fun hasAdditionalFiles(splatFileId: FileId): Boolean =
      dslContext.fetchExists(
          SPLAT_ADDITIONAL_FILES,
          SPLAT_ADDITIONAL_FILES.SPLAT_FILE_ID.eq(splatFileId),
      )

  /** Attaches [additionalFiles] to a splat. These are immutable for the splat's lifetime. */
  private fun insertAdditionalFiles(
      splatFileId: FileId,
      additionalFiles: Map<FileId, SplatAdditionalFileType>,
  ) {
    with(SPLAT_ADDITIONAL_FILES) {
      additionalFiles.forEach { (additionalFileId, type) ->
        dslContext
            .insertInto(SPLAT_ADDITIONAL_FILES)
            .set(FILE_ID, additionalFileId)
            .set(SPLAT_FILE_ID, splatFileId)
            .set(TYPE, type)
            .execute()
      }
    }
  }

  private fun fileLocation(url: URI, type: SplatAdditionalFileType? = null) =
      SplatterRequestFileLocation(s3BucketName, url.path.trimStart('/'), type)

  /**
   * Returns the additional file type from a content type's structured syntax suffix, or an empty
   * string if it doesn't have one. For example, `application/json+sessionMeta` becomes
   * `session-meta`.
   *
   * Suffixes may be camel case; the regexes convert them to hyphen-delimited lowercase. Note that
   * multiple sequential uppercase letters are kept together intentionally.
   */
  private fun splatAdditionalFileType(fileContentType: String): SplatAdditionalFileType =
      fileContentType
          .substringBefore(';')
          .trim()
          .substringAfterLast('+', missingDelimiterValue = "")
          .replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1-$2")
          .replace(Regex("([a-z0-9])([A-Z])"), "$1-$2")
          .lowercase()

  /**
   * Announces that additional files are no longer referenced, which causes them to be deleted from
   * the file store. Must be called after the database changes that dropped the references have
   * committed, since deleting a file from the file store can't be rolled back.
   *
   * Each file is announced independently: the references are already gone, so a file store failure
   * for one of them must not stop the others from being cleaned up.
   */
  private fun publishAdditionalFilesDeleted(fileIds: Collection<FileId>) {
    fileIds.forEach { fileId ->
      try {
        eventPublisher.publishEvent(FileReferenceDeletedEvent(fileId))
      } catch (e: Exception) {
        log.error("Unable to delete splat additional file $fileId", e)
      }
    }
  }

  /**
   * Removes a splat's additional files from the database. Additional files are uploaded as
   * organization media, so their organization media rows are deleted too.
   *
   * @return The files that nothing refers to any more. The caller must publish
   *   [FileReferenceDeletedEvent] for each of them, but only once its transaction has committed:
   *   the handler deletes the files from the file store, which a rollback can't undo.
   */
  private fun deleteAdditionalFiles(splatFileId: FileId): List<FileId> {
    val deletedFileIds =
        with(SPLAT_ADDITIONAL_FILES) {
          dslContext
              .deleteFrom(SPLAT_ADDITIONAL_FILES)
              .where(SPLAT_FILE_ID.eq(splatFileId))
              .returning(FILE_ID)
              .fetch(FILE_ID.asNonNullable())
        }

    if (deletedFileIds.isNotEmpty()) {
      dslContext
          .deleteFrom(ORGANIZATION_MEDIA_FILES)
          .where(ORGANIZATION_MEDIA_FILES.FILE_ID.`in`(deletedFileIds))
          .execute()
    }

    return deletedFileIds
  }

  private fun listAdditionalFileLocations(fileId: FileId): List<SplatterRequestFileLocation> {
    return with(SPLAT_ADDITIONAL_FILES) {
      dslContext
          .select(FILES.STORAGE_URL, TYPE)
          .from(SPLAT_ADDITIONAL_FILES)
          .join(FILES)
          .on(FILE_ID.eq(FILES.ID))
          .where(SPLAT_FILE_ID.eq(fileId))
          .orderBy(FILE_ID)
          .fetch { record -> fileLocation(record[FILES.STORAGE_URL]!!, record[TYPE]!!) }
    }
  }

  @EventListener
  fun on(event: FileDeletionStartedEvent) {
    try {
      val splatsRecord = dslContext.fetchOne(SPLATS, SPLATS.FILE_ID.eq(event.fileId)) ?: return

      splatsRecord.splatStorageUrl?.let { splatStorageUrl ->
        try {
          fileStore.delete(splatStorageUrl)
        } catch (_: NoSuchFileException) {
          log.warn("Splats table referred to $splatStorageUrl which does not exist")
        }

        try {
          fileStore.delete(URI("$splatStorageUrl$JOB_ARCHIVE_SUFFIX"))
        } catch (_: NoSuchFileException) {
          // Not an error if there wasn't a job archive for the splat.
        }

        val additionalFileIds = deleteAdditionalFiles(event.fileId)
        splatsRecord.delete()

        publishAdditionalFilesDeleted(additionalFileIds)
      }
    } catch (e: Exception) {
      log.error("Unable to delete splat for file ${event.fileId}", e)
    }
  }

  @EventListener
  fun on(event: FileBatchFinishedUploadingEvent) {
    val batchType =
        dslContext.fetchValue(FILE_BATCHES.BATCH_TYPE_ID, FILE_BATCHES.ID.eq(event.fileBatchId))
            ?: throw FileBatchNotFoundException(event.fileBatchId)
    if (batchType != FileBatchType.Splat) {
      // only generate splat for Splats batch types that finish uploading
      return
    }

    val batchFiles =
        dslContext
            .select(FILES.ID, FILES.CONTENT_TYPE, FILES.FILE_NAME)
            .from(FILES)
            .where(FILES.FILE_BATCH_ID.eq(event.fileBatchId))
            .fetch()

    val videoFileId =
        batchFiles.firstOrNull { it[FILES.CONTENT_TYPE]?.startsWith("video/") == true }?.value1()

    if (videoFileId == null) {
      log.warn(
          "File batch ${event.fileBatchId} does not contain a video file; not generating splat"
      )
      return
    }

    val organizationId =
        dslContext
            .select(ORGANIZATION_MEDIA_FILES.ORGANIZATION_ID)
            .from(ORGANIZATION_MEDIA_FILES)
            .where(ORGANIZATION_MEDIA_FILES.FILE_ID.eq(videoFileId))
            .fetchOne(ORGANIZATION_MEDIA_FILES.ORGANIZATION_ID) ?: return

    val additionalFiles =
        batchFiles
            .filter { it[FILES.ID] != videoFileId }
            .mapNotNull { record ->
              val fileName = record[FILES.FILE_NAME]!!
              val fileContentType = record[FILES.CONTENT_TYPE]!!
              val type = splatAdditionalFileType(fileContentType)
              if (type == "") {
                log.warn(
                    "File batch ${event.fileBatchId} contains file $fileName of content type " +
                        "$fileContentType with no recognized splat additional file type; ignoring"
                )
                null
              } else {
                record[FILES.ID]!! to type
              }
            }
            .groupBy({ it.second }, { it.first })
            .mapNotNull { (type, fileIds) ->
              if (fileIds.size > 1) {
                log.warn(
                    "File batch ${event.fileBatchId} contains ${fileIds.size} files of splat " +
                        "additional file type ${type}; ignoring all of them"
                )
                null
              } else {
                fileIds.first() to type
              }
            }
            .toMap()

    try {
      generateOrganizationMediaSplat(organizationId, videoFileId, additionalFiles = additionalFiles)
    } catch (e: Exception) {
      log.error(
          "Failed to auto-generate splat for file $videoFileId in batch ${event.fileBatchId}",
          e,
      )
    }
  }

  @EventListener
  fun on(event: OrganizationVideoUploadedEvent) {
    if (event.fileBatchId != null) {
      if (dslContext.fetchExists(FILE_BATCHES, FILE_BATCHES.ID.eq(event.fileBatchId))) {
        // Video was part of a batch; don't auto-generate splat
        return
      } else {
        throw FileBatchNotFoundException(event.fileBatchId)
      }
    }

    try {
      generateOrganizationMediaSplat(event.organizationId, event.fileId)
    } catch (e: Exception) {
      log.error("Failed to auto-generate splat for file ${event.fileId}", e)
    }
  }

  private fun readSplatContent(fileId: FileId): SizedInputStream {
    val splatsRecord =
        dslContext.fetchOne(SPLATS, SPLATS.FILE_ID.eq(fileId))
            ?: throw FileNotFoundException(fileId)

    return when (splatsRecord.assetStatusId!!) {
      AssetStatus.Errored -> throw SplatGenerationFailedException(fileId)
      AssetStatus.Preparing -> throw SplatNotReadyException(fileId)
      AssetStatus.Ready ->
          fileStore.read(splatsRecord.splatStorageUrl!!).withContentType(splatMimeType)
    }
  }

  private fun getSplatInfoForFile(fileId: FileId): SplatInfoModel {
    ensureSplat(fileId)

    val annotations = listSplatAnnotations(fileId)

    with(SPLATS) {
      val record =
          dslContext
              .select(
                  AVERAGE_CAMERA_HEIGHT,
                  CAMERA_POSITION,
                  GROUND_COLOR,
                  GROUND_PLANE,
                  ORIGIN_POSITION,
                  SCENE_BOUNDS,
                  SKY_COLOR,
              )
              .from(SPLATS)
              .where(FILE_ID.eq(fileId))
              .fetchOne()!!

      val cameraPosition = CoordinateModel.of(record, CAMERA_POSITION)
      val originPosition = CoordinateModel.of(record, ORIGIN_POSITION)
      val sceneBounds = CoordinateModel.of(record, SCENE_BOUNDS)
      val groundPlane = CoordinateModel.ofList(record, GROUND_PLANE)
      val skyColor = record[SKY_COLOR]
      val groundColor = record[GROUND_COLOR]
      val averageCameraHeight = record[AVERAGE_CAMERA_HEIGHT]

      return SplatInfoModel(
          annotations = annotations,
          averageCameraHeight = averageCameraHeight,
          cameraPosition = cameraPosition,
          groundColor = groundColor,
          groundPlane = groundPlane,
          originPosition = originPosition,
          sceneBounds = sceneBounds,
          skyColor = skyColor,
      )
    }
  }

  private val splatAnnotationMediaMultiset: Field<List<SplatAnnotationMediaModel>> =
      with(SPLAT_ANNOTATION_MEDIA) {
        DSL.multiset(
                DSL.select(FILE_ID, POSITION, FILES.CONTENT_TYPE)
                    .from(SPLAT_ANNOTATION_MEDIA)
                    .join(FILES)
                    .on(FILE_ID.eq(FILES.ID))
                    .where(SPLAT_ANNOTATION_ID.eq(SPLAT_ANNOTATIONS.ID))
                    .orderBy(POSITION)
            )
            .convertFrom { result ->
              result.map { record ->
                SplatAnnotationMediaModel(
                    fileId = record[FILE_ID]!!,
                    contentType = record[FILES.CONTENT_TYPE]!!,
                    position = record[POSITION]!!,
                )
              }
            }
      }

  private fun listSplatAnnotations(
      fileId: FileId,
  ): List<ExistingSplatAnnotationModel> {
    return with(SPLAT_ANNOTATIONS) {
      dslContext
          .select(
              ID,
              FILE_ID,
              TITLE,
              BODY_TEXT,
              LABEL,
              POSITION,
              CAMERA_POSITION,
              splatAnnotationMediaMultiset,
          )
          .from(SPLAT_ANNOTATIONS)
          .where(FILE_ID.eq(fileId))
          .fetch { record -> SplatAnnotationModel.of(record, splatAnnotationMediaMultiset) }
    }
  }

  private fun setSplatAnnotationsForFile(
      fileId: FileId,
      annotations: List<SplatAnnotationModel<*>>,
  ) {
    dslContext.transaction { _ ->
      val now = clock.instant()
      val userId = currentUser().userId

      val annotationsWithIds = annotations.mapNotNull { annotation ->
        annotation.id?.let { it to annotation }
      }
      val annotationsWithoutIds = annotations.filter { it.id == null }
      val requestedIds = annotationsWithIds.map { it.first }.toSet()

      annotationsWithIds.forEach { (id, annotation) ->
        with(SPLAT_ANNOTATIONS) {
          dslContext
              .update(SPLAT_ANNOTATIONS)
              .set(MODIFIED_BY, userId)
              .set(MODIFIED_TIME, now)
              .set(TITLE, annotation.title)
              .set(BODY_TEXT, annotation.bodyText)
              .set(LABEL, annotation.label)
              .set(POSITION, annotation.position.toPointField())
              .set(CAMERA_POSITION, annotation.cameraPosition.toPointField())
              .where(ID.eq(id).and(FILE_ID.eq(fileId)))
              .execute()
        }
      }

      with(SPLAT_ANNOTATIONS) {
        val deleteCondition =
            if (requestedIds.isEmpty()) {
              FILE_ID.eq(fileId)
            } else {
              FILE_ID.eq(fileId).and(ID.notIn(requestedIds))
            }
        dslContext.deleteFrom(SPLAT_ANNOTATIONS).where(deleteCondition).execute()
      }

      annotationsWithoutIds.forEach { annotation ->
        with(SPLAT_ANNOTATIONS) {
          dslContext
              .insertInto(SPLAT_ANNOTATIONS)
              .set(FILE_ID, fileId)
              .set(CREATED_BY, userId)
              .set(CREATED_TIME, now)
              .set(MODIFIED_BY, userId)
              .set(MODIFIED_TIME, now)
              .set(TITLE, annotation.title)
              .set(BODY_TEXT, annotation.bodyText)
              .set(LABEL, annotation.label)
              .set(POSITION, annotation.position.toPointField())
              .set(CAMERA_POSITION, annotation.cameraPosition.toPointField())
              .execute()
        }
      }
    }
  }

  private fun setSplatNeedsAttention(
      organizationId: OrganizationId,
      fileId: FileId,
      needsAttention: Boolean,
  ) {
    val rowsUpdated =
        dslContext
            .update(SPLATS)
            .set(SPLATS.NEEDS_ATTENTION, needsAttention)
            .where(SPLATS.FILE_ID.eq(fileId))
            .and(SPLATS.NEEDS_ATTENTION.ne(needsAttention))
            .execute()

    if (needsAttention && rowsUpdated > 0) {
      val splatRecord = dslContext.fetchSingle(SPLATS, SPLATS.FILE_ID.eq(fileId))
      eventPublisher.publishEvent(
          SplatMarkedNeedsAttentionEvent(
              fileId = fileId,
              markedByUserId = currentUser().userId,
              organizationId = organizationId,
              uploadedByUserId = splatRecord.createdBy!!,
              videoUploadedTime = splatRecord.createdTime!!,
          )
      )
    }
  }

  private sealed interface SplatFileContext {
    val organizationId: OrganizationId

    data class Observation(
        val observationId: ObservationId,
        override val organizationId: OrganizationId,
    ) : SplatFileContext

    data class Organization(override val organizationId: OrganizationId) : SplatFileContext
  }

  private fun resolveSplatFile(fileId: FileId): SplatFileContext {
    val observationId =
        dslContext.fetchValue(
            OBSERVATION_MEDIA_FILES.OBSERVATION_ID,
            OBSERVATION_MEDIA_FILES.FILE_ID.eq(fileId),
        )
    if (observationId != null) {
      val organizationId =
          parentFetcher.getOrganizationId(observationId) ?: throw FileNotFoundException(fileId)
      return SplatFileContext.Observation(observationId, organizationId)
    }

    val organizationId =
        dslContext.fetchValue(
            ORGANIZATION_MEDIA_FILES.ORGANIZATION_ID,
            ORGANIZATION_MEDIA_FILES.FILE_ID.eq(fileId),
        ) ?: throw FileNotFoundException(fileId)
    return SplatFileContext.Organization(organizationId)
  }

  private fun requireReadPermission(fileId: FileId, context: SplatFileContext) {
    requireSplatFilePermissions(fileId) {
      when (context) {
        is SplatFileContext.Observation -> readObservation(context.observationId)
        is SplatFileContext.Organization -> readOrganizationMedia(context.organizationId)
      }
    }
  }

  private fun requireUpdatePermission(fileId: FileId, context: SplatFileContext) {
    requireSplatFilePermissions(fileId) {
      when (context) {
        is SplatFileContext.Observation -> updateObservation(context.observationId)
        is SplatFileContext.Organization -> updateOrganizationMedia(context.organizationId)
      }
    }
    requireReadPermission(fileId, context)
  }

  private fun requireSplatFilePermissions(
      fileId: FileId,
      func: PermissionRequirements.() -> Unit,
  ) {
    try {
      requirePermissions(func = func)
    } catch (_: ObservationNotFoundException) {
      throw FileNotFoundException(fileId)
    } catch (_: OrganizationNotFoundException) {
      throw FileNotFoundException(fileId)
    }
  }

  private fun ensureSplat(fileId: FileId) {
    val splatExists = dslContext.fetchExists(SPLATS, SPLATS.FILE_ID.eq(fileId))

    if (!splatExists) {
      throw FileNotFoundException(fileId)
    }
  }

  private fun ensureObservationFile(observationId: ObservationId, fileId: FileId) {
    requirePermissions { readObservation(observationId) }

    val associationExists =
        dslContext.fetchExists(
            OBSERVATION_MEDIA_FILES,
            OBSERVATION_MEDIA_FILES.OBSERVATION_ID.eq(observationId)
                .and(OBSERVATION_MEDIA_FILES.FILE_ID.eq(fileId)),
        )

    if (!associationExists) {
      throw FileNotFoundException(fileId)
    }
  }

  private fun ensureOrganizationMediaFile(organizationId: OrganizationId, fileId: FileId) {
    requirePermissions { readOrganizationMedia(organizationId) }

    val associationExists =
        dslContext.fetchExists(
            ORGANIZATION_MEDIA_FILES,
            ORGANIZATION_MEDIA_FILES.ORGANIZATION_ID.eq(organizationId)
                .and(ORGANIZATION_MEDIA_FILES.FILE_ID.eq(fileId)),
        )

    if (!associationExists) {
      throw FileNotFoundException(fileId)
    }
  }

  companion object {
    const val JOB_ARCHIVE_SUFFIX = "-job.tar.gz"
  }
}
