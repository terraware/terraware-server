package com.terraformation.backend.tracking

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.model.SystemUser
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.EntityLocker
import com.terraformation.backend.db.FileNotFoundException
import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.default_schema.FileBatchId
import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservableCondition
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationMediaType
import com.terraformation.backend.db.tracking.ObservationPlotPosition
import com.terraformation.backend.db.tracking.ObservationPlotStatus
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.tables.daos.MonitoringPlotsDao
import com.terraformation.backend.db.tracking.tables.daos.ObservationMediaFilesDao
import com.terraformation.backend.db.tracking.tables.pojos.ObservationMediaFilesRow
import com.terraformation.backend.db.tracking.tables.pojos.RecordedPlantsRow
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_MEDIA_FILES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.file.FileService
import com.terraformation.backend.file.SizedInputStream
import com.terraformation.backend.file.ThumbnailService
import com.terraformation.backend.file.event.FileReferenceDeletedEvent
import com.terraformation.backend.file.model.NewFileMetadata
import com.terraformation.backend.file.mux.MuxService
import com.terraformation.backend.file.mux.MuxStreamModel
import com.terraformation.backend.log.perClassLogger
import com.terraformation.backend.log.withMDC
import com.terraformation.backend.ratelimit.RateLimitedEventPublisher
import com.terraformation.backend.tracking.db.BiomassStore
import com.terraformation.backend.tracking.db.InvalidObservationEndDateException
import com.terraformation.backend.tracking.db.InvalidObservationStartDateException
import com.terraformation.backend.tracking.db.ObservationAlreadyStartedException
import com.terraformation.backend.tracking.db.ObservationMergeNotAllowedException
import com.terraformation.backend.tracking.db.ObservationNotFoundException
import com.terraformation.backend.tracking.db.ObservationNotStartedException
import com.terraformation.backend.tracking.db.ObservationPlotNotFoundException
import com.terraformation.backend.tracking.db.ObservationPlotStore
import com.terraformation.backend.tracking.db.ObservationPlotsUnavailableException
import com.terraformation.backend.tracking.db.ObservationRescheduleStateException
import com.terraformation.backend.tracking.db.ObservationResultsInvalidator
import com.terraformation.backend.tracking.db.ObservationStore
import com.terraformation.backend.tracking.db.PlantingSiteNotDetailedException
import com.terraformation.backend.tracking.db.PlantingSiteNotificationStore
import com.terraformation.backend.tracking.db.PlantingSiteStore
import com.terraformation.backend.tracking.db.PlotAlreadyCompletedException
import com.terraformation.backend.tracking.db.PlotNotCompletedException
import com.terraformation.backend.tracking.db.PlotNotFoundException
import com.terraformation.backend.tracking.db.PlotNotInObservationException
import com.terraformation.backend.tracking.db.PlotSizeNotReplaceableException
import com.terraformation.backend.tracking.db.ScheduleObservationWithoutPlantsException
import com.terraformation.backend.tracking.db.SpeciesInWrongOrganizationException
import com.terraformation.backend.tracking.db.UpcomingObservationAlreadyExistsException
import com.terraformation.backend.tracking.edit.StratumEdit
import com.terraformation.backend.tracking.event.MonitoringSpeciesTotalsEditedEvent
import com.terraformation.backend.tracking.event.ObservationMediaFileDeletedEvent
import com.terraformation.backend.tracking.event.ObservationMediaFileEditedEvent
import com.terraformation.backend.tracking.event.ObservationMediaFileEditedEventValues
import com.terraformation.backend.tracking.event.ObservationMediaFileUploadedEvent
import com.terraformation.backend.tracking.event.ObservationNotStartedEvent
import com.terraformation.backend.tracking.event.ObservationPlotReplacedEvent
import com.terraformation.backend.tracking.event.ObservationPlotsReassignedEvent
import com.terraformation.backend.tracking.event.ObservationPlotsUnderallocatedEvent
import com.terraformation.backend.tracking.event.ObservationRescheduledEvent
import com.terraformation.backend.tracking.event.ObservationScheduledEvent
import com.terraformation.backend.tracking.event.ObservationStartedEvent
import com.terraformation.backend.tracking.event.PlantingSiteDeletionStartedEvent
import com.terraformation.backend.tracking.event.PlantingSiteMapEditedEvent
import com.terraformation.backend.tracking.event.PlantingSitePlotCountsUpdatedEvent
import com.terraformation.backend.tracking.event.RateLimitedMonitoringSpeciesTotalsEditedEvent
import com.terraformation.backend.tracking.event.StratumPlotCountsUpdatedEvent
import com.terraformation.backend.tracking.model.AffectedStrata
import com.terraformation.backend.tracking.model.AffectedUpcomingObservation
import com.terraformation.backend.tracking.model.AffectedUpcomingObservationOutcome
import com.terraformation.backend.tracking.model.AssignedPlotDetails
import com.terraformation.backend.tracking.model.ExistingObservationModel
import com.terraformation.backend.tracking.model.MONITORING_PLOT_SIZE_INT
import com.terraformation.backend.tracking.model.NewBiomassDetailsModel
import com.terraformation.backend.tracking.model.NewObservationModel
import com.terraformation.backend.tracking.model.NotificationCriteria
import com.terraformation.backend.tracking.model.PlantingSiteDepth
import com.terraformation.backend.tracking.model.ReplacementDuration
import com.terraformation.backend.tracking.model.ReplacementPreview
import com.terraformation.backend.tracking.model.ReplacementResult
import com.terraformation.backend.tracking.model.StratumFullException
import com.terraformation.backend.tracking.model.StratumPlotAllocator
import jakarta.inject.Named
import java.io.InputStream
import java.time.Instant
import java.time.InstantSource
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.locationtech.jts.geom.Point
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.event.EventListener
import org.springframework.security.access.AccessDeniedException

/** Number of seconds of tolerance when checking if observation time is before server clock time */
const val CLOCK_TOLERANCE_SECONDS: Long = 3600

@Named
class ObservationService(
    private val biomassStore: BiomassStore,
    private val clock: InstantSource,
    private val dslContext: DSLContext,
    private val entityLocker: EntityLocker,
    private val eventPublisher: ApplicationEventPublisher,
    private val fileService: FileService,
    private val monitoringPlotsDao: MonitoringPlotsDao,
    private val muxService: MuxService,
    private val observationMediaFilesDao: ObservationMediaFilesDao,
    private val observationPlotStore: ObservationPlotStore,
    private val observationResultsInvalidator: ObservationResultsInvalidator,
    private val observationStore: ObservationStore,
    private val plantingSiteNotificationStore: PlantingSiteNotificationStore,
    private val plantingSiteStore: PlantingSiteStore,
    private val parentFetcher: ParentFetcher,
    private val rateLimitedEventPublisher: RateLimitedEventPublisher,
    private val systemUser: SystemUser,
    private val thumbnailService: ThumbnailService,
) {
  private val log = perClassLogger()

  sealed interface PlotAssignmentResult {
    data class Assigned(val shortfalls: List<ObservationPlotsUnderallocatedEvent.Shortfall>) :
        PlotAssignmentResult

    data object Unstartable : PlotAssignmentResult
  }

  fun startObservation(observationId: ObservationId) {
    requirePermissions { manageObservation(observationId) }

    log.withMDC("observationId" to observationId) {
      entityLocker.withLockedPlantingSiteAndObservation(observationId) { observation ->
        if (observation.state != ObservationState.Upcoming) {
          throw ObservationAlreadyStartedException(observationId)
        }

        // Plots are usually assigned when the observation is scheduled. Observations that were
        // scheduled without plots get them now.
        val result =
            if (observationPlotStore.hasPlots(observationId)) {
              log.info("Starting observation with previously-assigned plots")
              PlotAssignmentResult.Assigned(emptyList())
            } else {
              assignPlots(observation)
            }

        when (result) {
          is PlotAssignmentResult.Unstartable -> abandonUnstartableObservation(observation)
          is PlotAssignmentResult.Assigned -> {
            val startedObservation = observationStore.recordObservationStart(observationId)

            eventPublisher.publishEvent(ObservationStartedEvent(startedObservation))

            publishEventIfUnderallocated(observation, result)
          }
        }
      }
    }
  }

  /**
   * Allocates plots to an observation for the strata in [stratumIds] (all strata if null) that
   * contain a requested substratum. This does not abandon the observation, publish events, or
   * change its state.
   *
   * The caller must hold the planting site lock and then the observation lock, acquired in that
   * order (see [EntityLocker.withLockedPlantingSiteAndObservation]). Allocation locks the planting
   * site to create plots, and planting site edits lock the site before updating observations, so
   * taking the observation lock first can deadlock.
   */
  internal fun assignPlots(
      observation: ExistingObservationModel,
      stratumIds: Set<StratumId>? = null,
  ): PlotAssignmentResult {
    val observationId = observation.id

    if (observation.requestedSubstratumIds.isEmpty()) {
      log.info("Unable to assign plots because none of the requested substrata exist")
      return PlotAssignmentResult.Unstartable
    }

    plantingSiteStore.ensurePermanentPlotsExist(
        observation.plantingSiteId,
        observation.observationType,
    )

    val plantingSite =
        plantingSiteStore.fetchSiteById(observation.plantingSiteId, PlantingSiteDepth.Plot)
    val observableStrata =
        plantingSite.strata
            .filter { stratum ->
              stratum.substrata.any { it.id in observation.requestedSubstratumIds }
            }
            .filter { stratum ->
              val plotCounts = stratum.plotCounts(observation.observationType)
              if (plotCounts.numPermanentPlots + plotCounts.numTemporaryPlots == 0) {
                log.info("Skipping stratum ${stratum.id} because its plot count is zero")
                false
              } else {
                true
              }
            }

    if (observableStrata.isEmpty()) {
      log.info("Unable to assign plots because no plots are configured")
      return PlotAssignmentResult.Unstartable
    }

    val strataToObserve = observableStrata.filter { stratumIds == null || it.id in stratumIds }

    val gridOrigin =
        plantingSite.gridOrigin ?: throw IllegalStateException("Planting site has no grid origin")

    log.info("Assigning plots")

    try {
      val observedPermanentPlotIds =
          observationPlotStore.fetchObservedPermanentPlotIds(
              observation.plantingSiteId,
              excludeObservationId = observationId,
          )
      val shortfalls = mutableListOf<ObservationPlotsUnderallocatedEvent.Shortfall>()

      strataToObserve.forEach { stratum ->
        log.withMDC("stratumId" to stratum.id) {
          val allocation =
              StratumPlotAllocator(
                      stratum,
                      observation.observationType,
                      gridOrigin,
                      plantingSite.exclusion,
                      observedPermanentPlotIds,
                  )
                  .allocate(observation.requestedSubstratumIds)

          if (
              allocation.permanentPlotIds.isEmpty() && allocation.temporaryPlotBoundaries.isEmpty()
          ) {
            throw StratumFullException(stratum.id)
          }

          val temporaryPlotIds =
              allocation.temporaryPlotBoundaries.map { plotBoundary ->
                plantingSiteStore.createTemporaryPlot(
                    plantingSite.id,
                    stratum.id,
                    plotBoundary,
                )
              }

          observationPlotStore.addPlotsToObservation(
              observationId,
              allocation.permanentPlotIds,
              isPermanent = true,
          )
          observationPlotStore.addPlotsToObservation(
              observationId,
              temporaryPlotIds,
              isPermanent = false,
          )

          if (allocation.isShortfall) {
            shortfalls.add(
                ObservationPlotsUnderallocatedEvent.Shortfall(
                    numAllocated = allocation.numAllocated,
                    numConfigured = allocation.numConfigured,
                    stratumId = stratum.id,
                    stratumName = stratum.name,
                )
            )
          }

          log.info(
              "Added ${allocation.permanentPlotIds.size} permanent and " +
                  "${temporaryPlotIds.size} temporary plots"
          )
        }
      }

      return PlotAssignmentResult.Assigned(shortfalls)
    } catch (e: StratumFullException) {
      log.info("Unable to assign plots to observation $observationId", e)
      return PlotAssignmentResult.Unstartable
    }
  }

  enum class NewObservationAssignment {
    Assigned,
    Failed,
    Skipped,
  }

  /**
   * Assigns plots to a newly-created observation that was inserted without going through
   * [scheduleObservation]. If plots can't be assigned, leaves the observation without plots; they
   * will be assigned (or the observation abandoned) when it starts.
   *
   * If the observation has already started or been given plots, for example because the scheduler
   * started it after it was created, it is skipped. This is checked with the observation locked, so
   * it's safe for callers that looked up the observation ID without holding the lock.
   *
   * The caller needs permission to create observations on the planting site. Allocation itself runs
   * as the system user, since it touches the planting site's plots in ways that require
   * organization-level permissions a super admin might not have.
   */
  fun assignPlotsToNewObservation(observationId: ObservationId): NewObservationAssignment {
    val plantingSiteId =
        parentFetcher.getPlantingSiteId(observationId)
            ?: throw ObservationNotFoundException(observationId)
    requirePermissions { createObservation(plantingSiteId) }

    return log.withMDC("observationId" to observationId) {
      try {
        systemUser.run {
          entityLocker.withLockedPlantingSiteAndObservation(observationId) { observation ->
            if (
                observation.state != ObservationState.Upcoming ||
                    observationPlotStore.hasPlots(observationId)
            ) {
              log.info("Observation already started or has plots; not assigning plots")
              return@withLockedPlantingSiteAndObservation NewObservationAssignment.Skipped
            }

            when (val result = assignPlots(observation)) {
              is PlotAssignmentResult.Unstartable ->
                  // Roll back any plots that were created before allocation failed.
                  throw ObservationPlotsUnavailableException(observation.plantingSiteId)
              is PlotAssignmentResult.Assigned -> publishEventIfUnderallocated(observation, result)
            }

            NewObservationAssignment.Assigned
          }
        }
      } catch (e: ObservationPlotsUnavailableException) {
        log.info("No room to assign plots to new observation; leaving it without plots")
        NewObservationAssignment.Failed
      } catch (e: Exception) {
        log.error("Unable to assign plots to new observation; leaving it without plots", e)
        NewObservationAssignment.Failed
      }
    }
  }

  data class BackfillResult(
      val assigned: Int,
      val skipped: Int,
      val failed: List<ObservationId>,
  )

  /**
   * Assigns plots to upcoming observations that the current user can manage. Skips any that have
   * started or gained plots since their IDs were fetched.
   */
  fun assignPlotsToUpcomingObservations(): BackfillResult {
    val outcomes =
        observationStore
            .fetchUpcomingObservationIdsWithoutPlots()
            .filter { currentUser().canManageObservation(it) }
            .associateWith { assignPlotsToNewObservation(it) }

    return BackfillResult(
        assigned = outcomes.values.count { it == NewObservationAssignment.Assigned },
        skipped = outcomes.values.count { it == NewObservationAssignment.Skipped },
        failed = outcomes.filterValues { it == NewObservationAssignment.Failed }.keys.toList(),
    )
  }

  fun readMediaFile(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      fileId: FileId,
  ): SizedInputStream {
    requirePermissions { readObservation(observationId) }

    ensureMediaFileExists(observationId, monitoringPlotId, fileId)

    return fileService.readFile(fileId)
  }

  fun readPhoto(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      fileId: FileId,
      maxWidth: Int? = null,
      maxHeight: Int? = null,
  ): SizedInputStream {
    requirePermissions { readObservation(observationId) }

    ensureMediaFileExists(observationId, monitoringPlotId, fileId)

    return thumbnailService.readFile(fileId, maxWidth, maxHeight)
  }

  fun getMuxStreamInfo(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      fileId: FileId,
  ): MuxStreamModel {
    requirePermissions { readObservation(observationId) }

    ensureMediaFileExists(observationId, monitoringPlotId, fileId)

    return muxService.getMuxStream(fileId)
  }

  fun storeMediaFile(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      position: ObservationPlotPosition?,
      data: InputStream,
      metadata: NewFileMetadata,
      caption: String?,
      isOriginal: Boolean,
      type: ObservationMediaType = ObservationMediaType.Plot,
      fileBatchId: FileBatchId? = null,
  ): FileId {
    requirePermissions { updateObservation(observationId) }

    observationPlotStore.requireObservationStarted(observationId)

    val plantingSiteId =
        parentFetcher.getPlantingSiteId(observationId)
            ?: throw ObservationNotFoundException(observationId)
    val organizationId =
        parentFetcher.getOrganizationId(plantingSiteId)
            ?: throw ObservationNotFoundException(observationId)

    if (type == ObservationMediaType.Explanation) {
      if (caption.isNullOrBlank()) {
        throw IllegalArgumentException("Caption is required for explanation media file")
      }
      if (position == null) {
        throw IllegalArgumentException("Position is required for explanation media file")
      }
    }
    if (type == ObservationMediaType.Quadrat && position == null) {
      throw IllegalArgumentException("Position is required for quadrat media file")
    }
    if (type == ObservationMediaType.Soil && position != null) {
      throw IllegalArgumentException("Position must be null for a soil media file")
    }

    val fileId =
        fileService.storeFile("observation", data, metadata, fileBatchId = fileBatchId) {
            (fileId, fullMetadata) ->
          observationMediaFilesDao.insert(
              ObservationMediaFilesRow(
                  caption = caption,
                  fileId = fileId,
                  isOriginal = isOriginal,
                  monitoringPlotId = monitoringPlotId,
                  observationId = observationId,
                  positionId = position,
                  typeId = type,
              )
          )

          eventPublisher.publishEvent(
              ObservationMediaFileUploadedEvent(
                  caption = caption,
                  contentType = fullMetadata.contentType,
                  geolocation = fullMetadata.geolocation,
                  fileId = fileId,
                  isOriginal = isOriginal,
                  observationId = observationId,
                  organizationId = organizationId,
                  plantingSiteId = plantingSiteId,
                  position = position,
                  monitoringPlotId = monitoringPlotId,
                  type = type,
              )
          )
        }

    log.info(
        "Stored media file $fileId of type $type for observation $observationId of plot $monitoringPlotId"
    )

    return fileId
  }

  fun updateMediaFile(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      fileId: FileId,
      updateFunc: (ObservationMediaFilesRow) -> ObservationMediaFilesRow,
  ) {
    requirePermissions { updateObservation(observationId) }

    val plantingSiteId =
        parentFetcher.getPlantingSiteId(observationId)
            ?: throw ObservationNotFoundException(observationId)
    val organizationId =
        parentFetcher.getOrganizationId(plantingSiteId)
            ?: throw ObservationNotFoundException(observationId)

    val initialRow = fetchMediaFilesRow(observationId, monitoringPlotId, fileId)
    val updatedRow = updateFunc(initialRow)

    if (
        initialRow.typeId == ObservationMediaType.Explanation && updatedRow.caption.isNullOrBlank()
    ) {
      throw IllegalArgumentException("Cannot remove caption from Explanation photo")
    }

    if (initialRow != updatedRow) {
      observationMediaFilesDao.update(initialRow.copy(caption = updatedRow.caption))
      fileService.touchFile(fileId)
      eventPublisher.publishEvent(
          ObservationMediaFileEditedEvent(
              changedFrom = ObservationMediaFileEditedEventValues(initialRow.caption),
              changedTo = ObservationMediaFileEditedEventValues(updatedRow.caption),
              fileId = fileId,
              monitoringPlotId = monitoringPlotId,
              observationId = observationId,
              organizationId = organizationId,
              plantingSiteId = plantingSiteId,
          )
      )
    }
  }

  fun deleteMediaFile(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      fileId: FileId,
  ) {
    requirePermissions { updateObservation(observationId) }

    val row = fetchMediaFilesRow(observationId, monitoringPlotId, fileId)

    if (row.isOriginal == true) {
      throw AccessDeniedException("Cannot delete media from the original observation")
    }

    deleteMediaWhere(OBSERVATION_MEDIA_FILES.FILE_ID.eq(fileId))
  }

  private fun ensureMediaFileExists(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      fileId: FileId,
  ) {
    fetchMediaFilesRow(observationId, monitoringPlotId, fileId)
  }

  private fun fetchMediaFilesRow(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      fileId: FileId,
  ): ObservationMediaFilesRow {
    val row =
        observationMediaFilesDao.fetchOneByFileId(fileId) ?: throw FileNotFoundException(fileId)
    if (row.observationId != observationId || row.monitoringPlotId != monitoringPlotId) {
      throw FileNotFoundException(fileId)
    }

    return row
  }

  /**
   * Schedules a new observation.
   *
   * @param assignPlots If true, assign monitoring plots now instead of when the observation starts.
   * @param skipValidation If true, don't require the observation to be in the future and don't
   *   require its substrata to have plantings. This is used by the admin UI to allow admins to
   *   override the default restrictions.
   */
  fun scheduleObservation(
      observation: NewObservationModel,
      assignPlots: Boolean = false,
      skipValidation: Boolean = false,
  ): ObservationId {
    requirePermissions { scheduleObservation(observation.plantingSiteId) }

    val observationType = observation.observationType
    val checkForConflict = !observation.isAdHoc && observationType != ObservationType.BaselineSurvey

    if (!skipValidation) {
      validateSchedule(observation.plantingSiteId, observation.startDate, observation.endDate)

      if (
          observationType != ObservationType.BaselineSurvey &&
              !plantingSiteStore.hasSubstratumPlantings(observation.plantingSiteId)
      ) {
        throw ScheduleObservationWithoutPlantsException(observation.plantingSiteId)
      }
    }

    val (observationId, assignmentResult) =
        dslContext.transactionResult { _ ->
          if (assignPlots || checkForConflict) {
            // Plot allocation locks the planting site. Creating the observation first would take a
            // weaker lock on the site via the foreign key, and two concurrent schedulings on the
            // same site could then deadlock trying to upgrade it. Take the site lock up front
            // instead; it is held until this transaction ends.
            systemUser.run {
              entityLocker.withLockedPlantingSite(observation.plantingSiteId) {
                if (
                    checkForConflict &&
                        observationStore.hasUpcomingScheduledObservation(
                            observation.plantingSiteId,
                            observationType,
                        )
                ) {
                  throw UpcomingObservationAlreadyExistsException(
                      observation.plantingSiteId,
                      observationType,
                  )
                }
              }
            }
          }

          val observationId = observationStore.createObservation(observation)

          val assignmentResult =
              if (assignPlots) {
                // The caller's permission to schedule the observation was checked above. Allocation
                // requires organization-level permissions a super admin might not have.
                log.withMDC("observationId" to observationId) {
                  systemUser.run {
                    entityLocker.withLockedPlantingSiteAndObservation(observationId) { locked ->
                      when (val result = assignPlots(locked)) {
                        is PlotAssignmentResult.Unstartable ->
                            throw ObservationPlotsUnavailableException(observation.plantingSiteId)
                        is PlotAssignmentResult.Assigned -> result
                      }
                    }
                  }
                }
              } else {
                null
              }

          observationId to assignmentResult
        }

    // Published after the transaction commits so that notifications aren't sent about an
    // observation that ends up being rolled back.
    val createdObservation = observationStore.fetchObservationById(observationId)

    eventPublisher.publishEvent(ObservationScheduledEvent(createdObservation))

    if (assignmentResult != null) {
      publishEventIfUnderallocated(createdObservation, assignmentResult)
    }

    return observationId
  }

  fun rescheduleObservation(
      observationId: ObservationId,
      startDate: LocalDate,
      endDate: LocalDate,
  ) {
    requirePermissions { rescheduleObservation(observationId) }

    val observation = observationStore.fetchObservationById(observationId)

    validateSchedule(observation.plantingSiteId, startDate, endDate)

    if (observation.state == ObservationState.Completed) {
      throw ObservationRescheduleStateException(observationId)
    }

    if (observation.state != ObservationState.Upcoming) {
      val plotCounts = observationPlotStore.countPlots(observationId)
      // check for no observed plots
      if (plotCounts.totalPlots != plotCounts.totalIncomplete) {
        throw ObservationRescheduleStateException(observationId)
      }
    }

    observationStore.rescheduleObservation(observationId, startDate, endDate)
    eventPublisher.publishEvent(
        ObservationRescheduledEvent(
            observation,
            observationStore.fetchObservationById(observation.id),
        )
    )
  }

  /** Fetch sites satisfying the input criteria */
  fun fetchNonNotifiedSitesToNotifySchedulingObservations(
      criteria: NotificationCriteria.ObservationScheduling
  ): Collection<PlantingSiteId> {
    requirePermissions { manageNotifications() }

    return fetchNonNotifiedSitesForThresholds(
        criteria.completedTimeElapsedWeeks,
        criteria.firstPlantingElapsedWeeks,
        plantingSiteStore.fetchSitesWithSubstratumPlantings(
            criteria.notificationNotCompletedCondition(requirePrevious = true)
        ),
    )
  }

  /** Mark notification to schedule observations as complete */
  fun markSchedulingObservationsNotificationComplete(
      plantingSiteId: PlantingSiteId,
      criteria: NotificationCriteria.ObservationScheduling,
  ) {
    requirePermissions {
      readPlantingSite(plantingSiteId)
      manageNotifications()
    }

    plantingSiteNotificationStore.markNotificationComplete(
        plantingSiteId,
        criteria.notificationType,
        criteria.notificationNumber,
    )
  }

  /**
   * Merges observation data for a species with a user-entered name into the data for one of the
   * organization's species. This causes the observation to appear as if the users in the field had
   * recorded seeing the target species instead of selecting "Other" and entering a species name
   * manually.
   */
  fun mergeOtherSpecies(
      observationId: ObservationId,
      otherSpeciesName: String,
      speciesId: SpeciesId,
  ) {
    requirePermissions {
      updateSpecies(speciesId)
      updateObservation(observationId)
    }

    if (
        parentFetcher.getOrganizationId(observationId) != parentFetcher.getOrganizationId(speciesId)
    ) {
      throw SpeciesInWrongOrganizationException(speciesId)
    }

    entityLocker.withLockedObservation(observationId) { observation ->
      @Suppress("DEPRECATION")
      when (observation.observationType) {
        ObservationType.BaselineSurvey,
        ObservationType.BiomassMeasurements ->
            biomassStore.mergeOtherSpecies(observationId, otherSpeciesName, speciesId)
        ObservationType.Monitoring ->
            observationStore.mergeOtherSpeciesForMonitoring(
                observationId,
                observation.plantingSiteId,
                otherSpeciesName,
                speciesId,
            )
      }
    }
  }

  /**
   * Populates the `observation_*_results` tables for every observation that has at least one
   * completed plot and that the current user can manage, processing them in order of completion
   * time so survival-rate calculations honor inter-observation dependencies. Safe to re-run; the
   * underlying populate logic is idempotent.
   */
  fun backfillObservationResults(): Int {
    val observationIds =
        dslContext
            .select(OBSERVATIONS.ID.asNonNullable())
            .from(OBSERVATIONS)
            .where(
                DSL.exists(
                    DSL.selectOne()
                        .from(OBSERVATION_PLOTS)
                        .where(OBSERVATION_PLOTS.OBSERVATION_ID.eq(OBSERVATIONS.ID))
                        .and(OBSERVATION_PLOTS.STATUS_ID.eq(ObservationPlotStatus.Completed))
                )
            )
            .orderBy(OBSERVATIONS.COMPLETED_TIME.asc().nullsLast(), OBSERVATIONS.ID)
            .fetch { it.value1() }
            .filter { currentUser().canManageObservation(it) }

    observationIds.forEach { observationStore.populateObservationResults(it) }

    return observationIds.size
  }

  /** Replaces a monitoring plot in an observation with a different one if possible. */
  fun replaceMonitoringPlot(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      justification: String,
      duration: ReplacementDuration,
      allowCompleted: Boolean = false,
  ): ReplacementResult {
    requirePermissions { replaceObservationPlot(observationId) }

    // Replacements can create temporary plots, which locks the planting site.
    return entityLocker.withLockedPlantingSiteAndObservation(observationId) { observation ->
      if (observation.isAdHoc) {
        throw IllegalStateException("Ad-hoc observation plot cannot be replaced.")
      }
      val addedPlotIds = mutableSetOf<MonitoringPlotId>()
      val removedPlotIds = mutableSetOf(monitoringPlotId)
      val plantingSite =
          plantingSiteStore.fetchSiteById(observation.plantingSiteId, PlantingSiteDepth.Plot)
      val gridOrigin =
          plantingSite.gridOrigin
              ?: throw IllegalStateException("Planting site ${plantingSite.id} has no grid origin")
      val stratum = plantingSite.findStratumWithMonitoringPlot(monitoringPlotId)
      val substratum =
          stratum?.findSubstratumWithMonitoringPlot(monitoringPlotId)
              ?: throw PlotNotFoundException(monitoringPlotId)
      val observationPlots = observationPlotStore.fetchObservationPlotDetails(observationId)
      val observationPlotIds = observationPlots.map { it.model.monitoringPlotId }.toSet()
      val observationPlot =
          requireReplaceablePlot(observationId, monitoringPlotId, observationPlots, allowCompleted)

      log.info("Replacing monitoring plot $monitoringPlotId in observation $observationId")

      if (observationPlot.model.isPermanent) {
        when (duration) {
          ReplacementDuration.LongTerm -> {
            log.info(
                "Permanent plot being replaced long-term; assigning a new permanent plot and " +
                    "removing the original from the available pool."
            )

            // replacePermanentIndex must be called before removing the plot from the observation
            // so that it still appears as "previously used" in the DB query that selects an
            // unused permanent index.
            val replacementResult =
                plantingSiteStore.replacePermanentIndex(monitoringPlotId, observationId)

            observationPlotStore.removePlotsFromObservation(observationId, listOf(monitoringPlotId))

            plantingSiteStore.makePlotUnavailable(monitoringPlotId)

            val plantingSiteWithReplacedPlot =
                plantingSiteStore.fetchSiteById(observation.plantingSiteId, PlantingSiteDepth.Plot)
            val stratumWithReplacedPlot =
                plantingSiteWithReplacedPlot.strata.first { it.id == stratum.id }

            if (replacementResult.addedMonitoringPlotIds.isNotEmpty()) {
              val substrata =
                  stratumWithReplacedPlot.substrata.filter { substratum ->
                    substratum.monitoringPlots.any {
                      it.id in replacementResult.addedMonitoringPlotIds
                    }
                  }
              if (substrata.all { it.id in observation.requestedSubstratumIds }) {
                log.info(
                    "Replacement permanent plot is in a requested substratum; " +
                        "including it in this observation."
                )
                observationPlotStore.addPlotsToObservation(
                    observationId,
                    replacementResult.addedMonitoringPlotIds,
                    isPermanent = true,
                )
                addedPlotIds.addAll(replacementResult.addedMonitoringPlotIds)
              } else {
                log.info(
                    "Replacement permanent plot is not in a requested substratum; " +
                        "not including it in this observation."
                )
              }
            }
          }
          ReplacementDuration.Temporary -> {
            log.info(
                "Permanent plot being replaced temporarily; assigning a temporary substitute " +
                    "for this observation. The permanent plot remains available for future observations."
            )
            observationPlotStore.removePlotsFromObservation(observationId, listOf(monitoringPlotId))

            val replacementPlotBoundary =
                stratum
                    .findUnusedSquares(
                        count = 1,
                        excludePlotIds = observationPlotIds,
                        exclusion = plantingSite.exclusion,
                        gridOrigin = gridOrigin,
                        searchBoundary = substratum.boundary,
                    )
                    .firstOrNull()

            if (replacementPlotBoundary != null) {
              val replacementPlotId =
                  plantingSiteStore.createTemporaryPlot(
                      plantingSite.id,
                      stratum.id,
                      replacementPlotBoundary,
                  )
              log.info("Adding temporary replacement plot $replacementPlotId")
              addedPlotIds.add(replacementPlotId)
              observationPlotStore.addPlotsToObservation(
                  observationId,
                  listOf(replacementPlotId),
                  isPermanent = false,
              )
            } else {
              log.info("No temporary plots available in substratum for replacement")
            }
          }
        }
      } else {
        observationPlotStore.removePlotsFromObservation(observationId, listOf(monitoringPlotId))

        if (duration == ReplacementDuration.LongTerm) {
          plantingSiteStore.makePlotUnavailable(monitoringPlotId)
        }

        val replacementPlotBoundary =
            stratum
                .findUnusedSquares(
                    count = 1,
                    excludePlotIds = observationPlotIds,
                    exclusion = plantingSite.exclusion,
                    gridOrigin = gridOrigin,
                    searchBoundary = substratum.boundary,
                )
                .firstOrNull()

        if (replacementPlotBoundary != null) {
          val replacementPlotId =
              plantingSiteStore.createTemporaryPlot(
                  plantingSite.id,
                  stratum.id,
                  replacementPlotBoundary,
              )
          log.info("Adding replacement plot $replacementPlotId")
          addedPlotIds.add(replacementPlotId)
          observationPlotStore.addPlotsToObservation(
              observationId,
              listOf(replacementPlotId),
              isPermanent = false,
          )
        } else {
          log.info("No other temporary plots available in substratum")
        }
      }

      val upcomingOutcomes =
          if (duration == ReplacementDuration.LongTerm) {
            reassignUpcomingObservationsWithPlot(observationId, monitoringPlotId, stratum.id)
          } else {
            emptyMap()
          }

      eventPublisher.publishEvent(
          ObservationPlotReplacedEvent(duration, justification, observation, monitoringPlotId)
      )

      // If no replacement could be found for the last plot of an in-progress observation, the
      // observation can no longer be conducted. It has no completed plots, so this deletes it. An
      // upcoming observation without plots is left alone; it gets plots when it starts, possibly
      // from other requested substrata. If the plot was the last incomplete one, the observation
      // is done.
      val isObservationDeleted =
          observation.state != ObservationState.Upcoming &&
              !observationPlotStore.hasPlots(observationId)
      val isObservationCompleted =
          if (isObservationDeleted) {
            log.info("Replacement left the observation without any plots")
            abandonUnstartableObservation(observation)
            false
          } else {
            observationStore.completeObservationIfAllPlotsCompleted(observationId).also {
              if (it) {
                log.info("Replacement left only completed plots; completed the observation")
              }
            }
          }

      ReplacementResult(
          addedPlotIds,
          removedPlotIds,
          reassignedObservationIds =
              upcomingOutcomes.filterValues { it == ReassignmentOutcome.Reassigned }.keys,
          deletedObservationIds =
              upcomingOutcomes.filterValues { it == ReassignmentOutcome.Abandoned }.keys,
          isObservationDeleted = isObservationDeleted,
          isObservationCompleted = isObservationCompleted,
      )
    }
  }

  /**
   * Returns the upcoming observations that would be affected if a plot in an observation were
   * replaced, and what would happen to each of them, along with whether the replacement might
   * delete the observation itself. Only long-term replacements affect other observations.
   *
   * The outcomes are predicted by running the plot allocator against the stratum as it would look
   * once the plot was unavailable, without changing anything. This is an approximation that doesn't
   * account for the replacement permanent plot the replacement itself may create or reuse. In rare
   * cases, e.g., if an existing never-used permanent plot would take over the replaced plot's
   * permanent index, or the replacement plot could be placed somewhere the allocator wouldn't place
   * a new plot, an observation predicted to be deleted would get new plots instead.
   */
  fun previewReplaceMonitoringPlot(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      duration: ReplacementDuration,
  ): ReplacementPreview {
    requirePermissions { replaceObservationPlot(observationId) }

    val observation = observationStore.fetchObservationById(observationId)
    if (observation.isAdHoc) {
      throw IllegalStateException("Ad-hoc observation plot cannot be replaced.")
    }

    // Do the same validation as replaceMonitoringPlot before returning any predictions, so the
    // preview doesn't succeed for a replacement that would fail.
    val plantingSite =
        plantingSiteStore.fetchSiteById(observation.plantingSiteId, PlantingSiteDepth.Plot)
    val gridOrigin =
        plantingSite.gridOrigin
            ?: throw IllegalStateException("Planting site ${plantingSite.id} has no grid origin")
    val stratum = plantingSite.findStratumWithMonitoringPlot(monitoringPlotId)
    if (stratum?.findSubstratumWithMonitoringPlot(monitoringPlotId) == null) {
      throw PlotNotFoundException(monitoringPlotId)
    }
    val observationPlots = observationPlotStore.fetchObservationPlotDetails(observationId)
    requireReplaceablePlot(
        observationId,
        monitoringPlotId,
        observationPlots,
        allowCompleted = false,
    )

    // A started observation is deleted if replacing its only plot leaves it without any plots.
    // The plot can't be completed, so if it's the only plot, there are no completed plots.
    val mayDeleteObservation =
        observation.state != ObservationState.Upcoming && observationPlots.size == 1

    if (duration != ReplacementDuration.LongTerm) {
      return ReplacementPreview(emptyList(), mayDeleteObservation)
    }

    val upcomingObservationIds =
        observationPlotStore.fetchUpcomingObservationIdsWithPlot(monitoringPlotId, observationId)
    if (upcomingObservationIds.isEmpty()) {
      return ReplacementPreview(emptyList(), mayDeleteObservation)
    }

    val stratumAfterReplacement =
        stratum.copy(
            substrata =
                stratum.substrata.map { substratum ->
                  substratum.copy(
                      monitoringPlots =
                          substratum.monitoringPlots.map { plot ->
                            if (plot.id == monitoringPlotId) {
                              plot.copy(isAvailable = false, permanentIndex = null)
                            } else {
                              plot
                            }
                          }
                  )
                }
        )

    val affectedObservations = upcomingObservationIds.map { upcomingObservationId ->
      val upcomingObservation = observationStore.fetchObservationById(upcomingObservationId)

      // Reassignment fails, and the observation is deleted, if the allocator can't find any plots
      // for it in the stratum. See assignPlots.
      val allocation =
          try {
            StratumPlotAllocator(
                    stratumAfterReplacement,
                    upcomingObservation.observationType,
                    gridOrigin,
                    plantingSite.exclusion,
                    observationPlotStore.fetchObservedPermanentPlotIds(
                        plantingSite.id,
                        excludeObservationId = upcomingObservationId,
                    ),
                )
                .allocate(upcomingObservation.requestedSubstratumIds)
          } catch (e: StratumFullException) {
            null
          }
      val canReassign =
          allocation != null &&
              (allocation.permanentPlotIds.isNotEmpty() ||
                  allocation.temporaryPlotBoundaries.isNotEmpty())

      AffectedUpcomingObservation(
          observationId = upcomingObservationId,
          observationType = upcomingObservation.observationType,
          startDate = upcomingObservation.startDate,
          outcome =
              if (canReassign) {
                AffectedUpcomingObservationOutcome.PlotsReassigned
              } else {
                AffectedUpcomingObservationOutcome.ObservationDeleted
              },
      )
    }

    return ReplacementPreview(affectedObservations, mayDeleteObservation)
  }

  /**
   * Returns the details of a plot in an observation if the plot can be replaced, or throws an
   * exception if it can't.
   */
  private fun requireReplaceablePlot(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      observationPlots: List<AssignedPlotDetails>,
      allowCompleted: Boolean,
  ): AssignedPlotDetails {
    val observationPlot =
        observationPlots.firstOrNull { it.model.monitoringPlotId == monitoringPlotId }
            ?: throw PlotNotInObservationException(observationId, monitoringPlotId)
    val monitoringPlotsRow = monitoringPlotsDao.fetchOneById(monitoringPlotId)

    if (monitoringPlotsRow?.sizeMeters != MONITORING_PLOT_SIZE_INT) {
      throw PlotSizeNotReplaceableException(observationId, monitoringPlotId)
    }

    if (!allowCompleted && observationPlot.model.completedTime != null) {
      throw PlotAlreadyCompletedException(monitoringPlotId)
    }

    return observationPlot
  }

  /**
   * Gives new plots, in the stratum of a plot that was just replaced long-term, to the upcoming
   * observations other than [observationId] that include the plot. The plot is no longer available,
   * so they can't use it. Observations that can't be given new plots are deleted. In-progress
   * observations aren't affected.
   *
   * This runs as the system user because reassignment updates the planting site, which the user may
   * not have permission to do; the caller's permission to replace the plot was already checked.
   */
  private fun reassignUpcomingObservationsWithPlot(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      stratumId: StratumId,
  ): Map<ObservationId, ReassignmentOutcome> {
    return systemUser.run {
      observationPlotStore
          .fetchUpcomingObservationIdsWithPlot(monitoringPlotId, observationId)
          .associateWith { upcomingObservationId ->
            log.info(
                "Reassigning plots in upcoming observation $upcomingObservationId because plot " +
                    "$monitoringPlotId was replaced long-term"
            )
            reassignPlots(
                upcomingObservationId,
                AffectedStrata(setOf(stratumId)),
                keepPlotsIfUnstartable = false,
            )
          }
    }
  }

  /** Records the results of a completed plot in a scheduled observation. */
  fun completePlot(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      biomassDetails: NewBiomassDetailsModel? = null,
      conditions: Set<ObservableCondition>,
      notes: String?,
      observedTime: Instant,
      plants: Collection<RecordedPlantsRow>? = null,
  ) {
    requirePermissions { updateObservation(observationId) }

    // Completing a plot locks the planting site to update its totals. Lock it before the
    // observation so the lock order matches plot reassignment and replacement; otherwise a plot
    // completion and a replacement in the same observation could deadlock.
    entityLocker.withLockedPlantingSiteAndObservation(observationId) { observation ->
      if (!observation.isAdHoc && observation.state == ObservationState.Upcoming) {
        throw ObservationNotStartedException(observationId)
      }

      validateObservationData(observation.observationType, biomassDetails, plants)

      val plotStatus =
          dslContext.fetchValue(
              OBSERVATION_PLOTS.STATUS_ID,
              OBSERVATION_PLOTS.OBSERVATION_ID.eq(observationId)
                  .and(OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(monitoringPlotId)),
          ) ?: throw PlotNotInObservationException(observationId, monitoringPlotId)

      if (
          plotStatus == ObservationPlotStatus.Completed ||
              plotStatus == ObservationPlotStatus.NotObserved
      ) {
        throw PlotAlreadyCompletedException(monitoringPlotId)
      }

      biomassDetails?.let { biomassStore.insertBiomassDetails(observationId, monitoringPlotId, it) }

      observationStore.completePlot(
          observationId,
          monitoringPlotId,
          conditions,
          notes,
          observedTime,
          plants.orEmpty(),
      )
    }
  }

  /**
   * Records an ad-hoc observation. This creates an ad-hoc observation, creates an ad-hoc monitoring
   * plot, adds the plot to the observation, and completes the observation.
   */
  fun completeAdHocObservation(
      biomassDetails: NewBiomassDetailsModel? = null,
      conditions: Set<ObservableCondition> = emptySet(),
      notes: String? = null,
      observedTime: Instant,
      observationType: ObservationType,
      plantingSiteId: PlantingSiteId,
      plants: Collection<RecordedPlantsRow> = emptySet(),
      swCorner: Point,
  ): Pair<ObservationId, MonitoringPlotId> {
    requirePermissions { scheduleAdHocObservation(plantingSiteId) }

    if (observationType == ObservationType.BaselineSurvey) {
      throw IllegalArgumentException("Baseline surveys cannot be ad hoc")
    }

    if (observedTime.isAfter(clock.instant().plusSeconds(CLOCK_TOLERANCE_SECONDS))) {
      throw IllegalArgumentException("Observed time is in the future")
    }

    if (!plantingSiteStore.isDetailed(plantingSiteId)) {
      throw PlantingSiteNotDetailedException(plantingSiteId)
    }

    validateObservationData(observationType, biomassDetails, plants)

    val effectiveTimeZone = parentFetcher.getEffectiveTimeZone(plantingSiteId)
    val date = LocalDate.ofInstant(observedTime, effectiveTimeZone)

    return dslContext.transactionResult { _ ->
      val observationId =
          observationStore.createObservation(
              NewObservationModel(
                  endDate = date,
                  id = null,
                  isAdHoc = true,
                  observationType = observationType,
                  plantingSiteId = plantingSiteId,
                  requestedSubstratumIds = emptySet(),
                  startDate = date,
                  state = ObservationState.Upcoming,
              )
          )

      val plotId = plantingSiteStore.createAdHocMonitoringPlot(plantingSiteId, swCorner)
      observationPlotStore.addAdHocPlotToObservation(observationId, plotId)

      systemUser.run { observationStore.recordObservationStart(observationId) }

      observationPlotStore.claimPlot(observationId, plotId)

      biomassDetails?.let { biomassStore.insertBiomassDetails(observationId, plotId, it) }

      observationStore.completePlot(
          observationId,
          plotId,
          conditions,
          notes,
          observedTime,
          plants,
      )

      observationId to plotId
    }
  }

  private fun validateObservationData(
      observationType: ObservationType,
      biomassDetails: NewBiomassDetailsModel?,
      plants: Collection<RecordedPlantsRow>?,
  ) {
    if (!plants.isNullOrEmpty() && observationType != ObservationType.Monitoring) {
      throw IllegalArgumentException("Only Monitoring observations may contain recorded plants")
    }

    when (observationType) {
      ObservationType.BaselineSurvey,
      ObservationType.BiomassMeasurements -> {
        if (biomassDetails == null) {
          throw IllegalArgumentException("Biomass observations must contain biomass details")
        }
      }
      ObservationType.Monitoring -> {
        if (biomassDetails != null) {
          throw IllegalArgumentException("Monitoring observations must not contain biomass details")
        }
        if (plants == null) {
          throw IllegalArgumentException("Monitoring observations must contain plants")
        }
      }
    }
  }

  /**
   * Performs update operations on a completed monitoring plot in an observation. The actual updates
   * are done by [func]; this is a wrapper that checks permissions and observation status and runs
   * the updates in a transaction with the observation locked to avoid problems with concurrent
   * updates.
   */
  fun <T> updateCompletedPlot(
      observationId: ObservationId,
      monitoringPlotId: MonitoringPlotId,
      includesQuantityUpdates: Boolean = false,
      func: () -> T,
  ): T {
    requirePermissions {
      if (includesQuantityUpdates) {
        updateObservationQuantities(observationId)
      }
      updateObservation(observationId)
    }

    val plotStatus =
        dslContext.fetchValue(
            OBSERVATION_PLOTS.STATUS_ID,
            OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(monitoringPlotId)
                .and(OBSERVATION_PLOTS.OBSERVATION_ID.eq(observationId)),
        ) ?: throw ObservationPlotNotFoundException(observationId, monitoringPlotId)

    if (plotStatus != ObservationPlotStatus.Completed) {
      throw PlotNotCompletedException(monitoringPlotId)
    }

    return entityLocker.withLockedObservation(observationId) { _ -> func() }
  }

  fun deleteObservation(observationId: ObservationId) {
    requirePermissions { manageObservation(observationId) }

    systemUser.run {
      val observation = observationStore.fetchObservationById(observationId)

      deleteMediaWhere(OBSERVATION_MEDIA_FILES.OBSERVATION_ID.eq(observationId))

      dslContext.transaction { _ ->
        observationStore.deleteObservation(observationId)
        observationResultsInvalidator.invalidateSite(observation.plantingSiteId)
      }
    }
  }

  fun mergeObservations(sourceObservationId: ObservationId, targetObservationId: ObservationId) {
    requirePermissions {
      manageObservation(sourceObservationId)
      manageObservation(targetObservationId)
    }

    if (sourceObservationId == targetObservationId) {
      throw ObservationMergeNotAllowedException("Cannot merge an observation into itself")
    }

    val source = observationStore.fetchObservationById(sourceObservationId)
    val target = observationStore.fetchObservationById(targetObservationId)

    if (source.plantingSiteId != target.plantingSiteId) {
      throw ObservationMergeNotAllowedException("Observations belong to different planting sites")
    }
    if (source.isAdHoc || target.isAdHoc) {
      throw ObservationMergeNotAllowedException("Cannot merge ad-hoc observations")
    }
    if (
        source.observationType != ObservationType.Monitoring ||
            target.observationType != ObservationType.Monitoring
    ) {
      throw ObservationMergeNotAllowedException("Can only merge monitoring observations")
    }
    if (source.plantingSiteHistoryId == null || target.plantingSiteHistoryId == null) {
      throw ObservationMergeNotAllowedException(
          "Cannot merge observations that have not been started"
      )
    }

    systemUser.run {
      // Delete the target's media for any plot that an incoming completed source plot overwrites.
      deleteMediaWhere(
          OBSERVATION_MEDIA_FILES.OBSERVATION_ID.eq(targetObservationId)
              .and(
                  OBSERVATION_MEDIA_FILES.MONITORING_PLOT_ID.`in`(
                      DSL.select(OBSERVATION_PLOTS.MONITORING_PLOT_ID)
                          .from(OBSERVATION_PLOTS)
                          .where(OBSERVATION_PLOTS.OBSERVATION_ID.eq(sourceObservationId))
                          .and(OBSERVATION_PLOTS.STATUS_ID.eq(ObservationPlotStatus.Completed))
                  )
              )
      )

      dslContext.transaction { _ ->
        observationStore.mergeObservationData(sourceObservationId, targetObservationId)
        observationStore.recalculateObservationTotals(targetObservationId)
        observationResultsInvalidator.invalidateSite(source.plantingSiteId)
      }
    }
  }

  @EventListener
  fun on(event: PlantingSiteDeletionStartedEvent) {
    deleteMediaWhere(
        OBSERVATION_MEDIA_FILES.monitoringPlots.PLANTING_SITE_ID.eq(event.plantingSiteId)
    )
  }

  /**
   * Updates observations, if any, when a site's map is edited. Runs in the edit's transaction, so
   * if observations can't be updated, the edit is rolled back.
   *
   * An edit can move an existing substratum into a newly created stratum, so observations may need
   * plots in the new strata as well as in the existing ones the edit changed.
   */
  @EventListener
  fun on(event: PlantingSiteMapEditedEvent) {
    val createdStableIds =
        event.plantingSiteEdit.stratumEdits
            .filterIsInstance<StratumEdit.Create>()
            .map { it.desiredModel.stableId }
            .toSet()
    val createdStratumIds =
        event.edited.strata.filter { it.stableId in createdStableIds }.map { it.id }.toSet()

    updateObservationsForChangedStrata(
        event.edited.id,
        event.plantingSiteEdit.affectedStrata.copy(createdStratumIds = createdStratumIds),
        isPlotCountChange = false,
    )
  }

  /**
   * Updates observations, if any, when a stratum's plot counts change. Runs in the transaction that
   * changed the counts, so if observations can't be updated, the change is rolled back.
   *
   * Unlike map edits, plot count changes never abandon observations: observations with completed
   * plots are left alone, and observations that can't be given new plots keep their existing ones.
   */
  @EventListener
  fun on(event: PlantingSitePlotCountsUpdatedEvent) {
    ObservationType.entries.forEach { type ->
      val strata = event.observationTypesByStratum.filterValues { types -> type in types }.keys
      updateObservationsForChangedStrata(
          event.plantingSiteId,
          AffectedStrata(strata),
          isPlotCountChange = true,
          observationTypes = setOf(type),
          upcomingOnly = true,
      )
    }
  }

  @EventListener
  fun on(event: StratumPlotCountsUpdatedEvent) {
    updateObservationsForChangedStrata(
        event.plantingSiteId,
        AffectedStrata(setOf(event.stratumId)),
        isPlotCountChange = true,
        event.observationTypes,
        upcomingOnly = event.upcomingOnly,
    )
  }

  @EventListener
  fun on(event: MonitoringSpeciesTotalsEditedEvent) {
    RateLimitedMonitoringSpeciesTotalsEditedEvent.of(event)?.let {
      rateLimitedEventPublisher.publishEvent(it)
    }
  }

  /**
   * Updates active observations that have incomplete plots in strata whose maps or plot counts have
   * changed. For map edits, observations that already have completed plots are abandoned; for plot
   * count changes, they are left alone. The others get new plots in the changed strata; their plots
   * in other strata are kept. For plot count changes, observations that request substrata in the
   * changed strata but have no plots there are updated too, since they may now need plots there.
   *
   * This runs as the system user because the change may have been made by a super admin who isn't a
   * member of the organization; the caller's permission to make the change was already checked.
   */
  private fun updateObservationsForChangedStrata(
      plantingSiteId: PlantingSiteId,
      strata: AffectedStrata,
      isPlotCountChange: Boolean,
      observationTypes: Set<ObservationType>? = null,
      upcomingOnly: Boolean = false,
  ) {
    if (strata.isEmpty()) {
      return
    }

    systemUser.run {
      dslContext.transaction { _ ->
        val affected =
            observationStore.classifyAffectedObservations(
                plantingSiteId,
                strata,
                observationTypes,
                includeRequestedStrata = isPlotCountChange,
            )

        if (isPlotCountChange) {
          if (affected.toAbandon.isNotEmpty()) {
            log.info(
                "Not updating observations ${affected.toAbandon} for plot count change because " +
                    "they have completed plots"
            )
          }
        } else {
          affected.toAbandon.forEach { observationId ->
            log.info("Abandoning observation $observationId because its strata have changed")
            observationStore.abandonObservation(observationId)
          }
        }

        affected.toReassign.forEach { observationId ->
          reassignPlots(
              observationId,
              strata,
              keepPlotsIfUnstartable = isPlotCountChange,
              upcomingOnly = upcomingOnly,
          )
        }
      }
    }
  }

  /**
   * Replaces an observation's incomplete plots in specific strata with newly-allocated ones. If the
   * observation has already started, its site and plot history IDs are refreshed so the new plots
   * show up in its results.
   *
   * If the observation can't be given plots, then if [keepPlotsIfUnstartable] is true, the
   * reassignment is rolled back so the observation keeps its existing plots. Otherwise the
   * observation is abandoned (and, since it has no completed plots, deleted).
   *
   * The observation may have changed between when it was classified and when its lock was acquired;
   * if it has ended, it is left alone, and if it now has completed plots, it is abandoned (or, if
   * [keepPlotsIfUnstartable] is true, left alone).
   */
  private fun reassignPlots(
      observationId: ObservationId,
      strata: AffectedStrata,
      keepPlotsIfUnstartable: Boolean,
      upcomingOnly: Boolean = false,
  ): ReassignmentOutcome {
    return log.withMDC("observationId" to observationId) {
      try {
        reassignPlotsWithLocks(observationId, strata, keepPlotsIfUnstartable, upcomingOnly)
      } catch (e: ReassignmentRolledBackException) {
        log.warn(
            "Unable to reassign plots in strata ${strata.stratumIds}; observation keeps its " +
                "existing plots"
        )
        ReassignmentOutcome.Unchanged
      }
    }
  }

  private enum class ReassignmentOutcome {
    /** The observation was given new plots. */
    Reassigned,
    /** The observation was abandoned, or deleted if it had no completed plots. */
    Abandoned,
    /** The observation was left as it was. */
    Unchanged,
  }

  /** Thrown to roll back the nested transaction of a reassignment that couldn't assign plots. */
  private class ReassignmentRolledBackException : RuntimeException()

  private fun reassignPlotsWithLocks(
      observationId: ObservationId,
      strata: AffectedStrata,
      keepPlotsIfUnstartable: Boolean,
      upcomingOnly: Boolean,
  ): ReassignmentOutcome {
    // This runs in a nested transaction, so throwing an exception rolls back only this
    // observation's changes.
    return entityLocker.withLockedPlantingSiteAndObservation(observationId) { observation ->
      if (upcomingOnly && observation.state != ObservationState.Upcoming) {
        return@withLockedPlantingSiteAndObservation ReassignmentOutcome.Unchanged
      }

      if (
          observation.state == ObservationState.Completed ||
              observation.state == ObservationState.Abandoned
      ) {
        log.info("Observation has ended; not reassigning plots")
        return@withLockedPlantingSiteAndObservation ReassignmentOutcome.Unchanged
      }

      if (observationPlotStore.hasCompletedPlots(observationId)) {
        if (keepPlotsIfUnstartable) {
          log.info("Not reassigning plots because a plot was completed before it was updated")
          return@withLockedPlantingSiteAndObservation ReassignmentOutcome.Unchanged
        } else {
          log.info("Abandoning observation because a plot was completed before it was updated")
          observationStore.abandonObservation(observationId)
          return@withLockedPlantingSiteAndObservation ReassignmentOutcome.Abandoned
        }
      }

      val strataToReassign = if (upcomingOnly) reassignableStrata(observation, strata) else strata
      if (strataToReassign.isEmpty()) {
        return@withLockedPlantingSiteAndObservation ReassignmentOutcome.Unchanged
      }

      log.info("Reassigning plots in strata ${strataToReassign.stratumIds}")

      observationPlotStore.removeUnobservedPlots(observationId, strataToReassign)

      val assignmentResult = assignPlots(observation, strataToReassign.allocationStratumIds)

      // Allocation only covers the changed strata, so it can succeed without assigning anything,
      // e.g., if a changed stratum's plot count is now zero. If that removed the observation's last
      // plots, it can no longer be conducted.
      val result =
          if (
              assignmentResult is PlotAssignmentResult.Assigned &&
                  !observationPlotStore.hasPlots(observationId)
          ) {
            log.info("Reassignment left the observation without any plots")
            PlotAssignmentResult.Unstartable
          } else {
            assignmentResult
          }

      when (result) {
        is PlotAssignmentResult.Unstartable ->
            if (keepPlotsIfUnstartable) {
              throw ReassignmentRolledBackException()
            } else {
              abandonUnstartableObservation(observation)
              ReassignmentOutcome.Abandoned
            }
        is PlotAssignmentResult.Assigned -> {
          if (observation.state != ObservationState.Upcoming) {
            observationStore.refreshHistoryIds(observationId)
          }

          eventPublisher.publishEvent(
              ObservationPlotsReassignedEvent(
                  observation.id,
                  observation.observationType,
                  observation.plantingSiteId,
              )
          )

          publishEventIfUnderallocated(observation, result)

          ReassignmentOutcome.Reassigned
        }
      }
    }
  }

  private fun reassignableStrata(
      observation: ExistingObservationModel,
      strata: AffectedStrata,
  ): AffectedStrata {
    plantingSiteStore.ensurePermanentPlotsExist(
        observation.plantingSiteId,
        observation.observationType,
    )
    val site = plantingSiteStore.fetchSiteById(observation.plantingSiteId, PlantingSiteDepth.Plot)
    val gridOrigin =
        site.gridOrigin ?: throw IllegalStateException("Planting site has no grid origin")
    val observedPermanentPlotIds =
        observationPlotStore.fetchObservedPermanentPlotIds(
            observation.plantingSiteId,
            excludeObservationId = observation.id,
        )
    val assignedPlotIds = observationPlotStore.fetchUnobservedPlotIds(observation.id).toSet()
    val reassignableStratumIds =
        site.strata
            .filter { it.id in strata.allocationStratumIds }
            .filter { stratum ->
              val counts = stratum.plotCounts(observation.observationType)
              if (
                  counts.numPermanentPlots + counts.numTemporaryPlots == 0 ||
                      stratum.substrata.none { it.id in observation.requestedSubstratumIds }
              ) {
                stratum.substrata.any { substratum ->
                  substratum.monitoringPlots.any { it.id in assignedPlotIds }
                }
              } else {
                try {
                  val allocation =
                      StratumPlotAllocator(
                              stratum,
                              observation.observationType,
                              gridOrigin,
                              site.exclusion,
                              observedPermanentPlotIds,
                          )
                          .allocate(observation.requestedSubstratumIds)
                  allocation.permanentPlotIds.isNotEmpty() ||
                      allocation.temporaryPlotBoundaries.isNotEmpty()
                } catch (_: StratumFullException) {
                  false
                }
              }
            }
            .map { it.id }
            .toSet()
    return strata.copy(
        stratumIds = strata.stratumIds.intersect(reassignableStratumIds),
        createdStratumIds = strata.createdStratumIds.intersect(reassignableStratumIds),
    )
  }

  private fun publishEventIfUnderallocated(
      observation: ExistingObservationModel,
      result: PlotAssignmentResult.Assigned,
  ) {
    if (result.shortfalls.isNotEmpty()) {
      eventPublisher.publishEvent(
          ObservationPlotsUnderallocatedEvent(
              observation.id,
              observation.observationType,
              observation.plantingSiteId,
              result.shortfalls,
          )
      )
    }
  }

  /**
   * Abandons an observation that couldn't be given plots. Since such an observation has no
   * completed plots, this deletes it. Any temporary plots it was using that no other observation
   * uses are deleted too, including ones created by a partially-successful allocation.
   *
   * If the observation hasn't started yet, publishes [ObservationNotStartedEvent]. Observations
   * that have already started (which can happen if a map edit leaves no room for their plots) are
   * abandoned without that notification, since it would incorrectly say they weren't started.
   */
  private fun abandonUnstartableObservation(observation: ExistingObservationModel) {
    if (observation.state == ObservationState.Upcoming) {
      eventPublisher.publishEvent(
          ObservationNotStartedEvent(
              observation.id,
              observation.observationType,
              observation.plantingSiteId,
          )
      )
    }

    val plotIds = observationPlotStore.fetchUnobservedPlotIds(observation.id)

    observationStore.abandonObservation(observation.id)

    systemUser.run { observationPlotStore.deleteOrphanedTemporaryPlots(plotIds) }
  }

  /**
   * Validation rules:
   * 1. start date can be up to one year from today and not earlier than today.
   * 2. end date should be after the start date but no more than 2 months from the start date.
   */
  private fun validateSchedule(
      plantingSiteId: PlantingSiteId,
      startDate: LocalDate,
      endDate: LocalDate,
  ) {
    val today =
        LocalDate.ofInstant(clock.instant(), parentFetcher.getEffectiveTimeZone(plantingSiteId))

    if (startDate.isBefore(today) || startDate.isAfter(today.plusYears(1))) {
      throw InvalidObservationStartDateException(startDate)
    }

    if (endDate.isBefore(startDate.plusDays(1)) || endDate.isAfter(startDate.plusMonths(2))) {
      throw InvalidObservationEndDateException(startDate, endDate)
    }
  }

  private fun elapsedWeeks(source: Instant, weeks: Long): Boolean =
      source.isBefore(clock.instant().minus(weeks * 7, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS))

  private fun earliestPlantingElapsedWeeks(plantingSiteId: PlantingSiteId, weeks: Long): Boolean =
      !observationStore.hasPlantMonitoringObservations(plantingSiteId) &&
          (plantingSiteStore.fetchOldestPlantingTime(plantingSiteId)?.let {
            elapsedWeeks(it, weeks)
          } ?: false)

  private fun fetchNonNotifiedSitesForThresholds(
      completedTimeElapsedWeeks: Long,
      firstPlantingElapsedWeeks: Long,
      siteIds: List<PlantingSiteId>,
  ): Collection<PlantingSiteId> {
    val observationCompletedTimes = siteIds.associateWith {
      observationStore.fetchLastCompletedObservationTime(it)
    }

    return siteIds.filter { plantingSiteId ->
      observationCompletedTimes[plantingSiteId]?.let { elapsedWeeks(it, completedTimeElapsedWeeks) }
          ?: earliestPlantingElapsedWeeks(plantingSiteId, firstPlantingElapsedWeeks)
    }
  }

  private fun deleteMediaWhere(condition: Condition) {
    with(OBSERVATION_MEDIA_FILES) {
      dslContext
          .select(
              FILE_ID.asNonNullable(),
              MONITORING_PLOT_ID.asNonNullable(),
              OBSERVATION_ID.asNonNullable(),
              observations.plantingSites.ORGANIZATION_ID.asNonNullable(),
              observations.plantingSites.ID.asNonNullable(),
          )
          .from(OBSERVATION_MEDIA_FILES)
          .where(condition)
          .fetch()
          .forEach { (fileId, monitoringPlotId, observationId, organizationId, plantingSiteId) ->
            observationMediaFilesDao.deleteById(fileId)
            eventPublisher.publishEvent(
                ObservationMediaFileDeletedEvent(
                    fileId,
                    monitoringPlotId,
                    observationId,
                    organizationId,
                    plantingSiteId,
                )
            )
            eventPublisher.publishEvent(FileReferenceDeletedEvent(fileId))
          }
    }
  }
}
