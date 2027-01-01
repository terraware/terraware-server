package com.terraformation.backend.tracking

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.TestEventPublisher
import com.terraformation.backend.TestSingletons
import com.terraformation.backend.assertGeometryEquals
import com.terraformation.backend.assertSetEquals
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.db.SimpleUserStore
import com.terraformation.backend.customer.model.SystemUser
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.daily.ObservationScheduler
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.EntityLocker
import com.terraformation.backend.db.EntityNotFoundException
import com.terraformation.backend.db.FileNotFoundException
import com.terraformation.backend.db.IdentifierGenerator
import com.terraformation.backend.db.LockService
import com.terraformation.backend.db.SpeciesNotFoundException
import com.terraformation.backend.db.accelerator.AcceleratorPhase
import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.default_schema.FacilityType
import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.default_schema.NotificationType
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.default_schema.UserType
import com.terraformation.backend.db.default_schema.tables.references.FILES
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATION_USERS
import com.terraformation.backend.db.tracking.BiomassForestType
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationMediaType
import com.terraformation.backend.db.tracking.ObservationPlotPosition
import com.terraformation.backend.db.tracking.ObservationPlotStatus
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantingSiteHistoryId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.PlotPrecisionLevel
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty.Known
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty.Other
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty.Unknown
import com.terraformation.backend.db.tracking.SoilType
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.db.tracking.embeddables.pojos.ObservationPlotId
import com.terraformation.backend.db.tracking.tables.pojos.MonitoringPlotsRow
import com.terraformation.backend.db.tracking.tables.pojos.ObservationPlotsRow
import com.terraformation.backend.db.tracking.tables.pojos.ObservationsRow
import com.terraformation.backend.db.tracking.tables.pojos.ObservedPlotSpeciesTotalsRow
import com.terraformation.backend.db.tracking.tables.records.MonitoringPlotsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationBiomassDetailsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationMediaFilesRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationPlotResultsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationPlotsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationSiteResultsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationStratumResultsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservedSiteSpeciesTotalsRecord
import com.terraformation.backend.db.tracking.tables.records.RecordedPlantsRecord
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOT_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_DETAILS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_SPECIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_DEPENDENT_SUBSTRATA
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_MEDIA_FILES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_SITE_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_PLOT_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITES
import com.terraformation.backend.db.tracking.tables.references.RECORDED_PLANTS
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.db.tracking.tables.references.STRATA
import com.terraformation.backend.db.tracking.tables.references.STRATUM_PLOT_SELECTION_PARAMETERS
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATA
import com.terraformation.backend.eventlog.EventLogPayloadTransformer
import com.terraformation.backend.eventlog.PersistentEvent
import com.terraformation.backend.eventlog.db.EventLogStore
import com.terraformation.backend.file.FileService
import com.terraformation.backend.file.InMemoryFileStore
import com.terraformation.backend.file.SizedInputStream
import com.terraformation.backend.file.ThumbnailService
import com.terraformation.backend.file.event.FileReferenceDeletedEvent
import com.terraformation.backend.file.model.FileMetadata
import com.terraformation.backend.file.mux.MuxService
import com.terraformation.backend.file.mux.MuxStreamModel
import com.terraformation.backend.i18n.Messages
import com.terraformation.backend.i18n.TimeZones
import com.terraformation.backend.onePixelPng
import com.terraformation.backend.point
import com.terraformation.backend.rectangle
import com.terraformation.backend.tracking.db.BiomassSpeciesNotFoundException
import com.terraformation.backend.tracking.db.BiomassStore
import com.terraformation.backend.tracking.db.InvalidObservationEndDateException
import com.terraformation.backend.tracking.db.InvalidObservationStartDateException
import com.terraformation.backend.tracking.db.ObservationAlreadyStartedException
import com.terraformation.backend.tracking.db.ObservationNotFoundException
import com.terraformation.backend.tracking.db.ObservationNotStartedException
import com.terraformation.backend.tracking.db.ObservationPlotNotFoundException
import com.terraformation.backend.tracking.db.ObservationPlotStore
import com.terraformation.backend.tracking.db.ObservationPlotsUnavailableException
import com.terraformation.backend.tracking.db.ObservationRecalculationStore
import com.terraformation.backend.tracking.db.ObservationRescheduleStateException
import com.terraformation.backend.tracking.db.ObservationResultsInvalidator
import com.terraformation.backend.tracking.db.ObservationResultsStoreV2
import com.terraformation.backend.tracking.db.ObservationSpeciesResolver
import com.terraformation.backend.tracking.db.ObservationStore
import com.terraformation.backend.tracking.db.ObservationTestHelper
import com.terraformation.backend.tracking.db.PlantingSiteNotDetailedException
import com.terraformation.backend.tracking.db.PlantingSiteNotFoundException
import com.terraformation.backend.tracking.db.PlantingSiteNotificationStore
import com.terraformation.backend.tracking.db.PlantingSiteStore
import com.terraformation.backend.tracking.db.PlotAlreadyCompletedException
import com.terraformation.backend.tracking.db.PlotNotCompletedException
import com.terraformation.backend.tracking.db.PlotNotFoundException
import com.terraformation.backend.tracking.db.PlotNotInObservationException
import com.terraformation.backend.tracking.db.PlotSizeNotReplaceableException
import com.terraformation.backend.tracking.db.RecordedTreeBackfiller
import com.terraformation.backend.tracking.db.RecordedTreeNotFoundException
import com.terraformation.backend.tracking.db.ScheduleObservationWithoutPlantsException
import com.terraformation.backend.tracking.db.SpeciesInWrongOrganizationException
import com.terraformation.backend.tracking.edit.PlantingSiteEdit
import com.terraformation.backend.tracking.edit.StratumEdit
import com.terraformation.backend.tracking.event.MonitoringSpeciesTotalsEditedEvent
import com.terraformation.backend.tracking.event.MonitoringSpeciesTotalsEditedEventValues
import com.terraformation.backend.tracking.event.ObservationCompletedEvent
import com.terraformation.backend.tracking.event.ObservationMediaFileDeletedEvent
import com.terraformation.backend.tracking.event.ObservationMediaFileEditedEvent
import com.terraformation.backend.tracking.event.ObservationMediaFileEditedEventValues
import com.terraformation.backend.tracking.event.ObservationMediaFileUploadedEvent
import com.terraformation.backend.tracking.event.ObservationNotStartedEvent
import com.terraformation.backend.tracking.event.ObservationPlotCreatedEvent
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
import com.terraformation.backend.tracking.model.AffectedUpcomingObservation
import com.terraformation.backend.tracking.model.AffectedUpcomingObservationOutcome
import com.terraformation.backend.tracking.model.BiomassSpeciesModel
import com.terraformation.backend.tracking.model.ExistingObservationModel
import com.terraformation.backend.tracking.model.ExistingPlantingSiteModel
import com.terraformation.backend.tracking.model.MONITORING_PLOT_SIZE
import com.terraformation.backend.tracking.model.MONITORING_PLOT_SIZE_INT
import com.terraformation.backend.tracking.model.NewBiomassDetailsModel
import com.terraformation.backend.tracking.model.NewObservationModel
import com.terraformation.backend.tracking.model.NewRecordedTreeModel
import com.terraformation.backend.tracking.model.NotificationCriteria
import com.terraformation.backend.tracking.model.PlantingSiteDepth
import com.terraformation.backend.tracking.model.ReplacementDuration
import com.terraformation.backend.tracking.model.ReplacementPreview
import com.terraformation.backend.tracking.model.ReplacementResult
import com.terraformation.backend.tracking.model.newRecordedPlant
import com.terraformation.backend.util.GeometrySimplifier
import com.terraformation.backend.util.Turtle
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import io.mockk.verifyOrder
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.assertj.core.api.Assertions.assertThat
import org.jobrunr.scheduling.JobScheduler
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.fail
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.http.MediaType
import org.springframework.security.access.AccessDeniedException
import org.springframework.transaction.TransactionDefinition
import tools.jackson.module.kotlin.jacksonObjectMapper

class ObservationServiceTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser

  private val entityLocker: EntityLocker by lazy { EntityLocker(dslContext) }
  private val eventPublisher = TestEventPublisher()
  private val plantingSiteEventPublisher = TestEventPublisher()
  private val mockGeometrySimplifier = mockk<GeometrySimplifier>()
  private val fileStore = InMemoryFileStore()
  private val muxService: MuxService = mockk()
  private val parentFetcher: ParentFetcher by lazy { ParentFetcher(dslContext) }
  private val fileService: FileService by lazy {
    FileService(dslContext, clock, eventPublisher, filesDao, fileStore)
  }
  private val thumbnailService: ThumbnailService = mockk()
  private val biomassStore: BiomassStore by lazy {
    BiomassStore(
        dslContext,
        entityLocker,
        eventPublisher,
        observationResultsInvalidator,
        ObservationSpeciesResolver(dslContext),
        parentFetcher,
    )
  }
  private val jobScheduler: JobScheduler = mockk()
  private val systemUser: SystemUser by lazy { SystemUser(usersDao) }
  private val observationResultsInvalidator: ObservationResultsInvalidator by lazy {
    spyk(ObservationResultsInvalidator(dslContext))
  }
  private val observationPlotStore: ObservationPlotStore by lazy {
    ObservationPlotStore(clock, dslContext, entityLocker, eventPublisher, parentFetcher)
  }
  private val recordedTreeBackfiller: RecordedTreeBackfiller by lazy {
    RecordedTreeBackfiller(
        dslContext,
        entityLocker,
        ObservationSpeciesResolver(dslContext),
    )
  }
  private val observationStore: ObservationStore by lazy {
    spyk(
        ObservationStore(
            clock,
            dslContext,
            entityLocker,
            eventPublisher,
            observationResultsInvalidator,
            observationsDao,
            observationPlotConditionsDao,
            observationPlotsDao,
            observationRequestedSubstrataDao,
            ObservationSpeciesResolver(dslContext),
            parentFetcher,
            recordedTreeBackfiller,
        )
    )
  }
  private val plantingSiteStore: PlantingSiteStore by lazy {
    PlantingSiteStore(
        clock,
        TestSingletons.countryDetector,
        dslContext,
        entityLocker,
        plantingSiteEventPublisher,
        mockGeometrySimplifier,
        IdentifierGenerator(clock, dslContext),
        monitoringPlotsDao,
        parentFetcher,
        plantingSitesDao,
        eventPublisher,
        strataDao,
        substrataDao,
    )
  }

  private val service: ObservationService by lazy {
    ObservationService(
        biomassStore,
        clock,
        dslContext,
        entityLocker,
        eventPublisher,
        fileService,
        monitoringPlotsDao,
        muxService,
        observationMediaFilesDao,
        observationPlotStore,
        observationResultsInvalidator,
        observationStore,
        PlantingSiteNotificationStore(clock, dslContext),
        plantingSiteStore,
        parentFetcher,
        eventPublisher,
        SystemUser(usersDao),
        thumbnailService,
    )
  }
  private val helper: ObservationTestHelper by lazy {
    ObservationTestHelper(this, observationStore, user.userId)
  }

  private lateinit var organizationId: OrganizationId
  private lateinit var plantingSiteId: PlantingSiteId

  @BeforeEach
  fun setUp() {
    every { mockGeometrySimplifier.simplify(any(), any()) } answers { firstArg() }

    organizationId = insertOrganization()
    insertOrganizationUser(role = Role.Admin)
    plantingSiteId = insertPlantingSite(width = 11, gridOrigin = point(1))
  }

  @Test
  fun `manager cannot edit plot selection settings`() {
    insertOrganizationUser(role = Role.Manager)
    assertThrows<AccessDeniedException> {
      plantingSiteStore.updatePlotSelectionSettings(
          plantingSiteId,
          PlotPrecisionLevel.High,
          emptyMap(),
      )
    }
  }

  @Nested
  inner class ReassignPlotsForUpcomingNonAcceleratorObservations {
    @Test
    fun `returns zero counts when there are no eligible observations`() {
      assertEquals(
          ObservationService.BackfillResult(assigned = 0, skipped = 0, failed = emptyList()),
          service.reassignPlotsForUpcomingNonAcceleratorObservations(),
      )
    }

    @Test
    fun `reassigns eligible observations and leaves other observations untouched`() {
      val linkedSiteId = insertPlantingSite(gridOrigin = point(1), projectId = insertProject())
      val unlinkedId = insertUpcomingObservationWithPlots(plantingSiteId)
      val linkedId = insertUpcomingObservationWithPlots(linkedSiteId)
      val phaseProjectId = insertProject(phase = AcceleratorPhase.Phase0DueDiligence)
      val phaseSiteId = insertPlantingSite(gridOrigin = point(1), projectId = phaseProjectId)
      val detailsProjectId = insertProject()
      insertProjectAcceleratorDetails(projectId = detailsProjectId)
      val detailsSiteId = insertPlantingSite(gridOrigin = point(1), projectId = detailsProjectId)
      val excludedIds =
          listOf(
              insertUpcomingObservationWithPlots(phaseSiteId),
              insertUpcomingObservationWithPlots(detailsSiteId),
              insertObservation(
                  plantingSiteId = plantingSiteId,
                  state = ObservationState.InProgress,
              ),
              insertObservation(
                  isAdHoc = true,
                  plantingSiteId = plantingSiteId,
                  state = ObservationState.Upcoming,
              ),
          )
      val excludedAssignments = excludedIds.associateWith(observationPlotsDao::fetchByObservationId)
      eventPublisher.clear()

      val result = service.reassignPlotsForUpcomingNonAcceleratorObservations()

      assertEquals(
          ObservationService.BackfillResult(assigned = 2, skipped = 0, failed = emptyList()),
          result,
      )
      assertEquals(
          2,
          observationPlotsDao.fetchByObservationId(unlinkedId).size,
          "Unlinked site plots",
      )
      assertEquals(2, observationPlotsDao.fetchByObservationId(linkedId).size, "Linked site plots")
      assertEquals(
          excludedAssignments,
          excludedIds.associateWith(observationPlotsDao::fetchByObservationId),
      )
      eventPublisher.assertEventPublished(
          ObservationPlotsReassignedEvent(
              unlinkedId,
              ObservationType.BaselineSurvey,
              plantingSiteId,
          )
      )
      eventPublisher.assertEventPublished(
          ObservationPlotsReassignedEvent(linkedId, ObservationType.BaselineSurvey, linkedSiteId)
      )
    }

    @Test
    fun `continues after a reassignment failure and skips completed plots`() {
      val invalidSiteId = insertPlantingSite()
      val failedId = insertUpcomingObservationWithPlots(invalidSiteId)
      val failedAssignments = observationPlotsDao.fetchByObservationId(failedId)
      val successfulId = insertUpcomingObservationWithPlots(plantingSiteId)
      val skippedId = insertUpcomingObservationWithPlots(plantingSiteId, completed = true)
      val skippedAssignments = observationPlotsDao.fetchByObservationId(skippedId)

      val result = service.reassignPlotsForUpcomingNonAcceleratorObservations()

      assertEquals(
          ObservationService.BackfillResult(assigned = 1, skipped = 1, failed = listOf(failedId)),
          result,
      )
      assertEquals(failedAssignments, observationPlotsDao.fetchByObservationId(failedId))
      assertEquals(skippedAssignments, observationPlotsDao.fetchByObservationId(skippedId))
      assertEquals(
          2,
          observationPlotsDao.fetchByObservationId(successfulId).size,
          "Reassigned plots",
      )
    }

    private fun insertUpcomingObservationWithPlots(
        siteId: PlantingSiteId,
        completed: Boolean = false,
    ): ObservationId {
      insertStratum(plantingSiteId = siteId, baselineNumTemporaryPlots = 2)
      insertSubstratum(plantingSiteId = siteId)
      insertMonitoringPlot(plantingSiteId = siteId)
      val observationId =
          insertObservation(
              observationType = ObservationType.BaselineSurvey,
              plantingSiteId = siteId,
              state = ObservationState.Upcoming,
          )
      insertObservationRequestedSubstratum()
      insertObservationPlot(completedBy = if (completed) user.userId else null)
      return observationId
    }
  }

  @Nested
  inner class StartObservation {
    @BeforeEach
    fun setUp() {
      insertUserGlobalRole(role = GlobalRole.SuperAdmin)
    }

    @ParameterizedTest
    @CsvSource(
        "InProgress,0,3",
        "Overdue,1,3",
        "InProgress,2,3",
        "InProgress,3,3",
        "InProgress,2,0",
    )
    fun `settings edit reassigns upcoming plots and preserves started observations`(
        activeState: ObservationState,
        unavailableStrata: Int,
        firstStratumPlotCount: Int,
    ) {
      plantingSiteEventPublisher.register<PlantingSitePlotCountsUpdatedEvent> { service.on(it) }
      val stratumId = insertStratum(width = 8, height = 1, baselineNumTemporaryPlots = 1)
      val substratumId = insertSubstratum(width = 8, height = 1)
      val secondStratumId =
          insertStratum(x = 8, width = 8, height = 1, baselineNumTemporaryPlots = 1)
      val secondSubstratumId = insertSubstratum(x = 8, width = 8, height = 1)
      val unrequestedStratumId =
          insertStratum(x = 16, width = 8, height = 1, baselineNumTemporaryPlots = 1)
      insertSubstratum(x = 16, width = 8, height = 1)
      val activeId =
          insertObservation(
              observationType = ObservationType.BaselineSurvey,
              state = ObservationState.Upcoming,
          )
      insertObservationRequestedSubstratum(substratumId = substratumId)
      insertObservationRequestedSubstratum(substratumId = secondSubstratumId)
      service.startObservation(activeId)
      if (activeState == ObservationState.Overdue) {
        observationStore.updateObservationState(activeId, activeState)
      }
      val activePlots =
          dslContext.fetch(OBSERVATION_PLOTS, OBSERVATION_PLOTS.OBSERVATION_ID.eq(activeId))
      assertEquals(2, activePlots.size, "Initial assigned plots across both strata")
      assertFalse(observationPlotStore.hasCompletedPlots(activeId), "No completed plots")
      val upcomingId =
          insertObservation(
              observationType = ObservationType.BaselineSurvey,
              state = ObservationState.Upcoming,
          )
      insertObservationRequestedSubstratum(substratumId = substratumId)
      insertObservationRequestedSubstratum(substratumId = secondSubstratumId)
      service.assignPlotsToNewObservation(upcomingId)
      val upcomingPlots =
          dslContext.fetch(OBSERVATION_PLOTS, OBSERVATION_PLOTS.OBSERVATION_ID.eq(upcomingId))
      assertEquals(2, upcomingPlots.size, "Upcoming observation is preassigned in both strata")

      eventPublisher.clear()
      plantingSiteStore.updatePlotSelectionSettings(
          plantingSiteId,
          PlotPrecisionLevel.High,
          mapOf(
              stratumId to
                  mapOf(ObservationType.BaselineSurvey to { it.copy(variance = BigDecimal("75")) })
          ),
      )
      assertTableEquals(
          upcomingPlots,
          "An edit with unchanged counts preserves upcoming assignments",
          where = OBSERVATION_PLOTS.OBSERVATION_ID.eq(upcomingId),
      )
      plantingSiteEventPublisher.assertEventNotPublished<PlantingSitePlotCountsUpdatedEvent>()
      eventPublisher.assertEventNotPublished<ObservationPlotsReassignedEvent>()

      val unavailableStratumIds =
          when (unavailableStrata) {
            1 -> setOf(stratumId)
            2 -> setOf(secondStratumId)
            3 -> setOf(stratumId, secondStratumId)
            else -> emptySet()
          }
      val keptPlotIds =
          fetchPlotIdsByStratum(upcomingId)
              .filterKeys { it in unavailableStratumIds }
              .values
              .flatten()
      val keptPlots =
          dslContext.fetch(
              OBSERVATION_PLOTS,
              OBSERVATION_PLOTS.OBSERVATION_ID.eq(upcomingId)
                  .and(OBSERVATION_PLOTS.MONITORING_PLOT_ID.`in`(keptPlotIds)),
          )
      if (unavailableStratumIds.isNotEmpty()) {
        dslContext
            .update(PLANTING_SITES)
            .set(
                PLANTING_SITES.EXCLUSION,
                boundaryInPlotUnits(
                    width = if (unavailableStrata == 3) 16 else 8,
                    height = 1,
                    x = if (unavailableStrata == 2) 8 else 0,
                ),
            )
            .where(PLANTING_SITES.ID.eq(plantingSiteId))
            .execute()
      }

      val observationsBefore = dslContext.fetch(OBSERVATIONS)
      val observationPlotsBefore = dslContext.fetch(OBSERVATION_PLOTS)
      val monitoringPlotsBefore = dslContext.fetch(MONITORING_PLOTS)
      plantingSiteStore.updatePlotSelectionSettings(
          plantingSiteId,
          PlotPrecisionLevel.High,
          mapOf(
              stratumId to
                  mapOf(
                      ObservationType.BaselineSurvey to
                          {
                            it.copy(
                                numPermanentPlots = 0,
                                numTemporaryPlots = firstStratumPlotCount,
                            )
                          }
                  ),
              secondStratumId to
                  mapOf(ObservationType.BaselineSurvey to { it.copy(numTemporaryPlots = 2) }),
              unrequestedStratumId to
                  mapOf(ObservationType.BaselineSurvey to { it.copy(numTemporaryPlots = 2) }),
          ),
      )

      assertTableEquals(
          activePlots,
          "Started observation assignments are unchanged after editing counts",
          where = OBSERVATION_PLOTS.OBSERVATION_ID.eq(activeId),
      )
      val expectedCount =
          (if (stratumId in unavailableStratumIds) 1 else firstStratumPlotCount) +
              (if (secondStratumId in unavailableStratumIds) 1 else 2)
      assertEquals(
          expectedCount,
          observationPlotsDao.fetchByObservationId(upcomingId).size,
          "Preassigned upcoming observation gets new counts before starting",
      )
      if (keptPlots.isNotEmpty()) {
        assertTableEquals(
            keptPlots,
            "Unavailable strata keep their assigned plots while eligible strata are updated",
            where =
                OBSERVATION_PLOTS.OBSERVATION_ID.eq(upcomingId)
                    .and(OBSERVATION_PLOTS.MONITORING_PLOT_ID.`in`(keptPlotIds)),
        )
      }
      plantingSiteEventPublisher.assertEventsPublished(
          listOf(
              PlantingSitePlotCountsUpdatedEvent(
                  plantingSiteId,
                  mapOf(
                      stratumId to setOf(ObservationType.BaselineSurvey),
                      secondStratumId to setOf(ObservationType.BaselineSurvey),
                      unrequestedStratumId to setOf(ObservationType.BaselineSurvey),
                  ),
              )
          )
      )
      if (unavailableStrata == 3) {
        assertTableEquals(observationsBefore, "Skipped reassignment preserves observations")
        assertTableEquals(observationPlotsBefore, "Skipped reassignment preserves plot assignments")
        assertTableEquals(monitoringPlotsBefore, "Skipped reassignment preserves monitoring plots")
        eventPublisher.assertEventNotPublished<ObservationPlotsReassignedEvent>()
      } else {
        eventPublisher.assertEventsPublished(
            listOf(
                ObservationPlotsReassignedEvent(
                    upcomingId,
                    ObservationType.BaselineSurvey,
                    plantingSiteId,
                )
            )
        )
      }
      service.startObservation(upcomingId)
      assertEquals(
          expectedCount,
          observationPlotsDao.fetchByObservationId(upcomingId).size,
          "New assigned plots",
      )
      assertTableEquals(
          activePlots,
          "Started observation assignments remain unchanged after starting the upcoming observation",
          where = OBSERVATION_PLOTS.OBSERVATION_ID.eq(activeId),
      )
    }

    @ParameterizedTest
    @CsvSource("2,2,false", "10,3,false", "2,2,true")
    fun `baseline assigns only temporary plots without plantings and skips zero count strata`(
        configured: Int,
        expected: Int,
        scheduledStart: Boolean,
    ) {
      val northStratumId =
          insertStratum(width = 4, height = 1, baselineNumTemporaryPlots = configured)
      val northSubstratumId = insertSubstratum(width = 4, height = 1)
      val permanentId = insertPermanentPlot(1)
      val permanentBoundary = boundaryInPlotUnits(width = 1, height = 1)
      insertStratum(x = 4, width = 4, height = 1, baselineNumTemporaryPlots = 0)
      val southSubstratumId = insertSubstratum(x = 4, width = 4, height = 1)
      val observationId =
          insertObservation(
              observationType = ObservationType.BaselineSurvey,
              state = ObservationState.Upcoming,
              startDate = LocalDate.EPOCH,
              endDate = LocalDate.EPOCH.plusDays(1),
          )
      insertObservationRequestedSubstratum(substratumId = northSubstratumId)
      insertObservationRequestedSubstratum(substratumId = southSubstratumId)

      if (scheduledStart) {
        ObservationScheduler(
                mockk(),
                eventPublisher,
                service,
                observationStore,
                plantingSiteStore,
                systemUser,
            )
            .transitionObservations()
      } else {
        service.startObservation(observationId)
      }

      val plots = observationPlotsDao.findAll()
      assertEquals(expected, plots.size, "Assigned plots")
      assertEquals(0, plots.count { it.isPermanent == true }, "Permanent assignments")
      assertEquals(
          listOf(permanentId),
          monitoringPlotsDao.findAll().filter { it.permanentIndex != null }.map { it.id },
          "Existing permanent plots unchanged",
      )
      plots.forEach { assignment ->
        assertEquals(observationId, assignment.observationId, "Assigned observation")
        val plot = monitoringPlotsDao.fetchOneById(assignment.monitoringPlotId!!)!!
        assertEquals(northSubstratumId, plot.substratumId, "Non-zero stratum's substratum")
        assertNull(plot.permanentIndex, "Temporary plot index")
        val boundary = plot.boundary!!
        assertEquals(0.0, permanentBoundary.intersection(boundary).area, 1e-12, "Permanent overlap")
      }
      assertSetEquals(
          plots.map { it.monitoringPlotId }.toSet() + permanentId,
          monitoringPlotsDao.findAll().map { it.id }.toSet(),
          "All new plots belong to the observation",
      )
      val started = observationStore.fetchObservationById(observationId)
      assertEquals(ObservationState.InProgress, started.state, "Observation state")
      eventPublisher.assertEventPublished(ObservationStartedEvent(started))
      eventPublisher.assertEventNotPublished<ObservationNotStartedEvent>()
      if (expected < configured) {
        eventPublisher.assertEventPublished(
            ObservationPlotsUnderallocatedEvent(
                observationId,
                ObservationType.BaselineSurvey,
                plantingSiteId,
                listOf(
                    ObservationPlotsUnderallocatedEvent.Shortfall(
                        numAllocated = expected,
                        numConfigured = configured,
                        stratumId = northStratumId,
                        stratumName = strataDao.fetchOneById(northStratumId)!!.name!!,
                    )
                ),
            )
        )
      }
    }

    @Test
    fun `abandons baseline observation when all requested strata have zero plot counts`() {
      insertStratum(baselineNumTemporaryPlots = 0)
      val firstSubstratumId = insertSubstratum()
      insertStratum(x = 4, baselineNumTemporaryPlots = 0)
      val secondSubstratumId = insertSubstratum(x = 4)
      val observationId =
          insertObservation(
              observationType = ObservationType.BaselineSurvey,
              state = ObservationState.Upcoming,
          )
      insertObservationRequestedSubstratum(substratumId = firstSubstratumId)
      insertObservationRequestedSubstratum(substratumId = secondSubstratumId)

      service.startObservation(observationId)

      assertTableEmpty(OBSERVATIONS)
      assertTableEmpty(OBSERVATION_PLOTS)
      assertTableEmpty(MONITORING_PLOTS, "No temporary plots created")
      eventPublisher.assertEventPublished(
          ObservationNotStartedEvent(observationId, ObservationType.BaselineSurvey, plantingSiteId)
      )
      eventPublisher.assertEventNotPublished<ObservationStartedEvent>()
    }

    @Test
    fun `skips biomass strata with zero plot counts`() {
      insertStratum(
          width = 4,
          height = 1,
          biomassNumPermanentPlots = 1,
          biomassNumTemporaryPlots = 1,
      )
      val nonZeroSubstratumId = insertSubstratum(width = 4, height = 1)
      insertStratum(
          x = 4,
          width = 4,
          height = 1,
          biomassNumPermanentPlots = 0,
          biomassNumTemporaryPlots = 0,
      )
      val zeroSubstratumId = insertSubstratum(x = 4, width = 4, height = 1)
      val observationId =
          insertObservation(
              observationType = ObservationType.BiomassMeasurements,
              state = ObservationState.Upcoming,
          )
      insertObservationRequestedSubstratum(substratumId = nonZeroSubstratumId)
      insertObservationRequestedSubstratum(substratumId = zeroSubstratumId)

      service.startObservation(observationId)

      val plots = observationPlotsDao.findAll()
      assertEquals(2, plots.size, "Assigned plots")
      plots.forEach {
        val plot = monitoringPlotsDao.fetchOneById(it.monitoringPlotId!!)!!
        assertEquals(nonZeroSubstratumId, plot.substratumId, "Non-zero stratum's substratum")
      }
      assertEquals(
          ObservationState.InProgress,
          observationStore.fetchObservationById(observationId).state,
          "Observation state",
      )
      eventPublisher.assertEventNotPublished<ObservationNotStartedEvent>()
      eventPublisher.assertEventNotPublished<ObservationPlotsUnderallocatedEvent>()
    }

    @Test
    fun `abandons biomass observation when all requested strata have zero plot counts`() {
      insertStratum(biomassNumPermanentPlots = 0, biomassNumTemporaryPlots = 0)
      val firstSubstratumId = insertSubstratum()
      insertStratum(x = 4, biomassNumPermanentPlots = 0, biomassNumTemporaryPlots = 0)
      val secondSubstratumId = insertSubstratum(x = 4)
      val observationId =
          insertObservation(
              observationType = ObservationType.BiomassMeasurements,
              state = ObservationState.Upcoming,
          )
      insertObservationRequestedSubstratum(substratumId = firstSubstratumId)
      insertObservationRequestedSubstratum(substratumId = secondSubstratumId)

      service.startObservation(observationId)

      assertTableEmpty(OBSERVATIONS)
      assertTableEmpty(OBSERVATION_PLOTS)
      eventPublisher.assertEventPublished(
          ObservationNotStartedEvent(
              observationId,
              ObservationType.BiomassMeasurements,
              plantingSiteId,
          )
      )
      eventPublisher.assertEventNotPublished<ObservationStartedEvent>()
    }

    @Test
    fun `assigns correct plots to strata`() {
      // Given a planting site with this structure:
      //
      // Stratum 1 (2 permanent, 3 temporary)
      //   Substratum 1
      //     Plot A - permanent index 1
      //     Plot B - permanent index 3
      //     Plot C
      //     Plot D
      //   Substratum 2
      //     Plot E - permanent index 2
      //     Plot F
      //     Plot G
      // Stratum 2 (2 permanent, 2 temporary)
      //   Substratum 3
      //     Plot H - permanent 1
      //
      // When we start an observation with substratum 1 requested, we should get:
      // - One permanent plot in substratum 1.
      // - Two temporary plots in substratum 1. The stratum is configured for 3 temporary plots. 2
      //   of them are spread evenly across the 2 substrata, and the remaining one is placed in the
      //   substratum with the fewest permanent plots that could potentially be included in the
      //   observation.
      //   Since permanent indexes 1 and 2 are spread evenly across substrata, preference is given
      //   to requested substrata, meaning substratum 1 is picked.
      // - Nothing from stratum 2 because it was not requested.

      insertFacility(type = FacilityType.Nursery)

      insertStratum(
          x = 0,
          width = 4,
          height = 1,
          plantNumPermanentPlots = 2,
          plantNumTemporaryPlots = 3,
      )
      val substratum1Boundary =
          rectangle(width = 4 * MONITORING_PLOT_SIZE, height = MONITORING_PLOT_SIZE)
      val substratumId1 = insertSubstratum(boundary = substratum1Boundary)
      insertPermanentPlot(1)
      insertPermanentPlot(3, x = 1, y = 0)
      insertMonitoringPlot(x = 2, y = 0)
      insertMonitoringPlot(x = 3, y = 0)

      insertSubstratum(x = 4, width = 3, height = 1)
      insertPermanentPlot(2, x = 4, y = 0)
      insertMonitoringPlot(x = 5, y = 0)
      insertMonitoringPlot(x = 6, y = 0)

      insertStratum(
          x = 7,
          width = 3,
          height = 1,
          plantNumPermanentPlots = 2,
          plantNumTemporaryPlots = 2,
      )
      insertSubstratum(x = 7, width = 3, height = 1)
      insertPermanentPlot(1, x = 7, y = 0)

      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum(substratumId = substratumId1)

      service.startObservation(observationId)

      val observationPlots = observationPlotsDao.findAll()
      val monitoringPlots = monitoringPlotsDao.findAll().associateBy { it.id }

      assertEquals(1, observationPlots.count { it.isPermanent!! }, "Number of permanent plots")
      assertEquals(2, observationPlots.count { !it.isPermanent!! }, "Number of temporary plots")

      observationPlots.forEach { observationPlot ->
        val plotBoundary = monitoringPlots[observationPlot.monitoringPlotId]!!.boundary!!
        if (plotBoundary.intersection(substratum1Boundary).area < plotBoundary.area * 0.99999) {
          fail(
              "Plot boundary $plotBoundary does not fall within substratum boundary $substratum1Boundary"
          )
        }
      }

      assertEquals(
          ObservationState.InProgress,
          observationsDao.fetchOneById(observationId)!!.stateId,
          "Observation state",
      )

      eventPublisher.assertEventPublished(
          ObservationStartedEvent(observationStore.fetchObservationById(observationId))
      )
    }

    @Test
    fun `creates new plots in correct strata`() {
      // Given a planting site with this structure:
      //
      // Stratum 1 (2 permanent, 3 temporary)
      //   Substratum 1
      //   Substratum 2
      // Stratum 2 (2 permanent, 2 temporary)
      //   Substratum 3
      //
      // An observation is started with substratum 1 requested.
      //
      // In stratum 1, the service should create two permanent plots. The plots might both end up in
      // substratum 1 or substratum 2, or there might be one plot in each substratum, depending on
      // the random number generator.
      //
      // The placement of the permanent plots will also determine how many temporary plots are
      // created and included in the observation.
      //
      // If both permanent plots are in substratum 1:
      // - They should both be included in the observation.
      // - We should get one temporary plot in substratum 1. The stratum is configured for 3
      //   temporary plots. 2 of them are spread evenly across the 2 substrata, and the remaining
      //   one is placed in the substratum with the fewest permanent plots, which is substratum 2,
      //   but substratum 2's plots are excluded because it wasn't requested.
      // If one permanent plot is in substratum 1 and the other in substratum 2:
      // - The plot in substratum 1 should be included in the observation, but not the one in
      //   substratum 2, because we only include permanent plots in requested substrata.
      // - We should get two temporary plots in substratum 1. Two of stratum 1's temporary plots are
      //   spread evenly across the two substrata, and the remaining plot is placed in the
      //   substratum with the fewest permanent plots, but in this case the substrata have the same
      //   number. As a tiebreaker, requested substrata are preferred over unrequested ones, which
      //   means we should choose substratum 1.
      // If both permanent plots are in substratum 2:
      // - Neither permanent plot should be included in the observation.
      // - We should get two temporary plots in substratum 1. Two of stratum 1's temporary plots are
      //   spread evenly across the two substrata, and the remaining plot is placed in the
      //   substratum with the fewest temporary plots, which is substratum 1 in this case.
      //
      // In stratum 2, the service should create two permanent plots, but neither of them should be
      // included in the observation since they all lie in an unrequested substratum.

      plantingSiteId = insertPlantingSite(width = 14, gridOrigin = point(1))
      insertFacility(type = FacilityType.Nursery)
      insertSpecies()

      insertStratum(
          x = 0,
          width = 6,
          height = 2,
          plantNumPermanentPlots = 2,
          plantNumTemporaryPlots = 3,
      )
      val substratum1Boundary =
          rectangle(width = 3 * MONITORING_PLOT_SIZE, height = 2 * MONITORING_PLOT_SIZE)
      val substratum1Id = insertSubstratum(boundary = substratum1Boundary)

      val substratum2Id = insertSubstratum(x = 3, width = 3, height = 2)

      insertStratum(
          x = 6,
          width = 8,
          height = 2,
          plantNumPermanentPlots = 2,
          plantNumTemporaryPlots = 2,
      )
      insertSubstratum(x = 6, width = 8, height = 2)

      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum(substratumId = substratum1Id)

      // Make sure we actually get all the possible plot configurations.
      var got0PermanentPlotsInSubstratum1 = false
      var got1PermanentPlotInSubstratum1 = false
      var got2PermanentPlotsInSubstratum1 = false
      val maxTestRuns = 100
      var testRuns = 0

      while (
          testRuns++ < maxTestRuns &&
              !(got0PermanentPlotsInSubstratum1 &&
                  got1PermanentPlotInSubstratum1 &&
                  got2PermanentPlotsInSubstratum1)
      ) {
        dslContext.savepoint("start").execute()

        service.startObservation(observationId)

        val observationPlots = observationPlotsDao.findAll()
        val monitoringPlots = monitoringPlotsDao.findAll()
        val monitoringPlotsById = monitoringPlots.associateBy { it.id }

        // All selected plots should be in substratum 1; make sure their boundaries agree with their
        // substratum numbers.
        observationPlots.forEach { observationPlot ->
          val plot = monitoringPlotsById[observationPlot.monitoringPlotId]!!
          val plotBoundary = plot.boundary!!

          assertEquals(
              substratum1Id,
              plot.substratumId,
              "Substratum ID for plot ${plot.id}",
          )

          if (plotBoundary.intersection(substratum1Boundary).area < plotBoundary.area * 0.99999) {
            fail(
                "Plot boundary $plotBoundary does not fall within substratum boundary $substratum1Boundary"
            )
          }
        }

        val numPermanentPlotsBySubstratum: Map<SubstratumId, Int> =
            monitoringPlots
                .filter { it.permanentIndex != null }
                .groupBy { it.substratumId!! }
                .mapValues { it.value.size }
        val numPermanentPlotsInSubstratum1 = numPermanentPlotsBySubstratum[substratum1Id] ?: 0
        val numPermanentPlotsInSubstratum2 = numPermanentPlotsBySubstratum[substratum2Id] ?: 0

        assertEquals(
            4,
            monitoringPlots.count { it.permanentIndex != null },
            "Total number of permanent plots created",
        )
        assertEquals(
            2,
            numPermanentPlotsInSubstratum1 + numPermanentPlotsInSubstratum2,
            "Number of permanent plots created in stratum 1",
        )

        val expectedTemporaryPlots =
            when (numPermanentPlotsInSubstratum1) {
              2 -> 1
              1 -> 2
              0 -> 2
              else ->
                  fail(
                      "Expected 0, 1, or 2 permanent plots in substratum $substratum1Id, but " +
                          "got $numPermanentPlotsInSubstratum1"
                  )
            }

        assertEquals(
            expectedTemporaryPlots,
            observationPlots.count { !it.isPermanent!! },
            "Number of temporary plots in observation",
        )

        assertEquals(
            ObservationState.InProgress,
            observationsDao.fetchOneById(observationId)!!.stateId,
            "Observation state",
        )

        eventPublisher.assertEventPublished(
            ObservationStartedEvent(observationStore.fetchObservationById(observationId))
        )

        when (numPermanentPlotsInSubstratum1) {
          0 -> got0PermanentPlotsInSubstratum1 = true
          1 -> got1PermanentPlotInSubstratum1 = true
          2 -> got2PermanentPlotsInSubstratum1 = true
        }

        eventPublisher.clear()
        dslContext.rollback().toSavepoint("start").execute()
      }

      assertNotEquals(
          maxTestRuns,
          testRuns,
          "Number of test runs without seeing all possible permanent plot counts",
      )
    }

    @Test
    fun `only includes plots in requested substrata`() {
      // Given a planting site with this structure:
      //
      // +------------------------------------------------------------------------------------+
      // |                                      Stratum 1                                     |
      // +----------------+----------------+----------------+----------------+----------------+
      // |  Substratum 1  |  Substratum 2  |  Substratum 3  |  Substratum 4  |  Substratum 5  |
      // +----------------+----------------+----------------+----------------+----------------+
      //
      // Stratum 1: 8 permanent plots, 6 temporary plots
      //   Substratum 2: 2 permanent plots
      //   Substratum 3: 2 permanent plots
      //   Substratum 5: 4 permanent plots
      //
      // When the observation is requested for substrata 1 and 2, the observation should include
      // two temporary plots in substratum 1 and one temporary plot in substratum 2:
      //
      // - Five temporary plots are allocated evenly across the substrata
      // - The remaining temporary plot is placed in the substratum with the fewest number of
      //   permanent plots (this is substrata 1 and 4, with 0 each) with priority to requested
      //   substrata (which means substratum 1 gets it, for a total of two plots including the one
      //   from the "evenly allocated across substrata" step).
      // - Substrata that are not requested are not included in the observation, meaning we only
      //   include the plots in substrata 1 and 2.

      plantingSiteId = insertPlantingSite(width = 15, gridOrigin = point(1))
      insertFacility(type = FacilityType.Nursery)
      insertSpecies()

      insertStratum(
          x = 0,
          width = 15,
          height = 2,
          plantNumPermanentPlots = 8,
          plantNumTemporaryPlots = 6,
      )
      val substratumIds =
          listOf(SubstratumId(0)) +
              (0..4).map { index -> insertSubstratum(x = 3 * index, width = 3) }

      // Pre-existing permanent plots in substrata 2, 3, and 5
      listOf(5 to 0, 5 to 1, 7 to 0, 7 to 1, 13 to 0, 13 to 1, 14 to 0, 14 to 1).forEachIndexed {
          index,
          (x, y) ->
        insertMonitoringPlot(
            x = x,
            y = y,
            substratumId = substratumIds[x / 3 + 1],
            permanentIndex = index + 1,
        )
      }

      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum(substratumId = substratumIds[1])
      insertObservationRequestedSubstratum(substratumId = substratumIds[2])

      service.startObservation(observationId)

      val substratumIdsByMonitoringPlot =
          monitoringPlotsDao.findAll().associate { it.id to it.substratumId }
      val observationPlots = observationPlotsDao.findAll()

      val numTemporaryPlotsBySubstratum =
          observationPlots
              .filter { !it.isPermanent!! }
              .groupBy { substratumIdsByMonitoringPlot[it.monitoringPlotId] }
              .mapValues { it.value.size }
      assertEquals(
          mapOf(substratumIds[1] to 2, substratumIds[2] to 1),
          numTemporaryPlotsBySubstratum,
          "Number of temporary plots by substratum",
      )

      val numPermanentPlotsBySubstratum =
          observationPlots
              .filter { it.isPermanent!! }
              .groupBy { substratumIdsByMonitoringPlot[it.monitoringPlotId] }
              .mapValues { it.value.size }
      assertEquals(
          mapOf(substratumIds[2] to 2),
          numPermanentPlotsBySubstratum,
          "Number of permanent plots by substratum",
      )
    }

    @Test
    fun `sets planting site history ID`() {
      val boundary = rectangle(width = 4 * MONITORING_PLOT_SIZE, height = MONITORING_PLOT_SIZE)

      insertStratum(boundary = boundary, plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
      insertSubstratum(boundary = boundary)

      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum()

      val updatedSiteHistoryId = insertPlantingSiteHistory()
      insertStratumHistory()
      insertSubstratumHistory()

      service.startObservation(observationId)

      assertEquals(
          updatedSiteHistoryId,
          observationsDao.fetchOneById(observationId)?.plantingSiteHistoryId,
          "Planting site history ID",
      )
    }

    @Test
    fun `creates permanent and temporary plots for the selected monitoring type`() {
      val boundary = rectangle(width = 4 * MONITORING_PLOT_SIZE, height = MONITORING_PLOT_SIZE)

      insertStratum(
          boundary = boundary,
          plantNumPermanentPlots = 1,
          plantNumTemporaryPlots = 1,
          biomassNumPermanentPlots = 2,
          biomassNumTemporaryPlots = 2,
      )
      insertSubstratum(boundary = boundary)

      val observationId =
          insertObservation(
              observationType = ObservationType.BiomassMeasurements,
              state = ObservationState.Upcoming,
          )
      insertObservationRequestedSubstratum()

      service.startObservation(observationId)

      val observationPlots = observationPlotsDao.findAll()

      assertEquals(
          2,
          monitoringPlotsDao.findAll().count { it.permanentIndex != null },
          "Number of permanent monitoring plots created",
      )
      assertEquals(2, observationPlots.count { it.isPermanent!! }, "Permanent plots in observation")
      assertEquals(
          2,
          observationPlots.count { !it.isPermanent!! },
          "Temporary plots in observation",
      )
    }

    @Test
    fun `starts observation with fewer plots if planting site is too small for all of them`() {
      val boundary = rectangle(MONITORING_PLOT_SIZE)

      insertStratum(boundary = boundary, plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
      insertSubstratum(boundary = boundary)

      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum()

      service.startObservation(observationId)

      val observationPlots = observationPlotsDao.findAll()

      assertEquals(
          listOf(true),
          observationPlots.map { it.isPermanent },
          "Should have only the one permanent plot; no room for a temporary plot",
      )

      assertEquals(
          ObservationState.InProgress,
          observationsDao.fetchOneById(observationId)!!.stateId,
          "Observation state",
      )

      eventPublisher.assertEventPublished(
          ObservationStartedEvent(observationStore.fetchObservationById(observationId))
      )
    }

    @Test
    fun `does not start observation if only unrequested substrata have capacity`() {
      val requestedBoundary = rectangle(MONITORING_PLOT_SIZE)
      plantingSiteId =
          insertPlantingSite(
              width = 4,
              height = 1,
              gridOrigin = point(1),
              exclusion = rectangle(width = 10, height = 10, x = 10, y = 10),
          )
      insertStratum(
          width = 4,
          height = 1,
          plantNumPermanentPlots = 1,
          plantNumTemporaryPlots = 1,
      )
      val requestedSubstratumId = insertSubstratum(boundary = requestedBoundary)
      insertSubstratum(x = 1, width = 3, height = 1)
      insertPermanentPlot(1, x = 1, y = 0)

      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum(substratumId = requestedSubstratumId)

      service.startObservation(observationId)

      eventPublisher.assertEventPublished(
          ObservationNotStartedEvent(observationId, ObservationType.Monitoring, plantingSiteId)
      )
      eventPublisher.assertEventNotPublished<ObservationStartedEvent>()
      eventPublisher.assertEventNotPublished<ObservationPlotsUnderallocatedEvent>()

      assertTableEmpty(OBSERVATIONS, "Observation should have been deleted")
    }

    @Test
    fun `throws exception if observation already started`() {
      insertStratum()
      insertSubstratum()
      insertMonitoringPlot()
      val observationId = insertObservation(state = ObservationState.InProgress)

      assertThrows<ObservationAlreadyStartedException> { service.startObservation(observationId) }
    }

    @Test
    fun `starts observation with preassigned plots without reallocating`() {
      // Configured for 2 plots but only has room for 1, so reallocating would come up short.
      val boundary = rectangle(MONITORING_PLOT_SIZE)
      insertStratum(boundary = boundary, plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
      insertSubstratum(boundary = boundary)
      insertMonitoringPlot(permanentIndex = 1)
      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum()
      insertObservationPlot(isPermanent = true)
      val plotsBeforeStart = observationPlotsDao.fetchByObservationId(observationId)

      service.startObservation(observationId)

      assertSetEquals(
          plotsBeforeStart.map { it.monitoringPlotId to it.isPermanent }.toSet(),
          observationPlotsDao
              .fetchByObservationId(observationId)
              .map { it.monitoringPlotId to it.isPermanent }
              .toSet(),
          "Plots after start",
      )
      assertEquals(
          ObservationState.InProgress,
          observationsDao.fetchOneById(observationId)!!.stateId,
          "Observation state",
      )
      eventPublisher.assertEventPublished(
          ObservationStartedEvent(observationStore.fetchObservationById(observationId))
      )
      eventPublisher.assertEventNotPublished<ObservationPlotsUnderallocatedEvent>()
    }

    @Test
    fun `refreshes plot history ids at start`() {
      insertStratum(width = 4, height = 1)
      insertSubstratum(width = 4, height = 1)
      val permanentPlotId = insertMonitoringPlot(permanentIndex = 1, x = 0)
      val temporaryPlotId = insertMonitoringPlot(x = 1)
      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum()
      insertObservationPlot(monitoringPlotId = permanentPlotId, isPermanent = true)
      insertObservationPlot(monitoringPlotId = temporaryPlotId)

      // Simulate a map edit: it creates a new site history and new histories for every monitoring
      // plot in the site.
      val newSiteHistoryId = insertPlantingSiteHistory()
      insertStratumHistory()
      insertSubstratumHistory()
      insertMonitoringPlotHistory(monitoringPlotId = permanentPlotId)
      insertMonitoringPlotHistory(monitoringPlotId = temporaryPlotId)

      service.startObservation(observationId)

      val latestHistoryIds =
          dslContext
              .select(
                  MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID,
                  DSL.max(MONITORING_PLOT_HISTORIES.ID),
              )
              .from(MONITORING_PLOT_HISTORIES)
              .groupBy(MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID)
              .fetchMap(
                  MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID,
                  DSL.max(MONITORING_PLOT_HISTORIES.ID),
              )
      val observationPlots = observationPlotsDao.fetchByObservationId(observationId)

      assertNotEquals(emptyList<ObservationPlotsRow>(), observationPlots, "Observation plots")
      assertEquals(
          observationPlots.associate {
            it.monitoringPlotId to latestHistoryIds[it.monitoringPlotId]
          },
          observationPlots.associate { it.monitoringPlotId to it.monitoringPlotHistoryId },
          "Monitoring plot history IDs",
      )
      assertEquals(
          newSiteHistoryId,
          observationsDao.fetchOneById(observationId)!!.plantingSiteHistoryId,
          "Planting site history ID should be the latest one",
      )
    }

    @Test
    fun `abandons observation if all its requested substrata have been deleted`() {
      val observationId = insertObservation(state = ObservationState.Upcoming)

      service.startObservation(observationId)

      eventPublisher.assertEventPublished(
          ObservationNotStartedEvent(observationId, ObservationType.Monitoring, plantingSiteId)
      )
      eventPublisher.assertEventNotPublished<ObservationStartedEvent>()

      assertTableEmpty(OBSERVATIONS, "Observation should have been deleted")
    }

    @Test
    fun `throws exception if no permission to manage observation`() {
      val observationId = insertObservation(state = ObservationState.Upcoming)

      deleteUserGlobalRole(role = GlobalRole.SuperAdmin)

      assertThrows<AccessDeniedException> { service.startObservation(observationId) }
    }
  }

  @Nested
  inner class MediaFiles {
    private lateinit var observationId: ObservationId
    private lateinit var plotId: MonitoringPlotId

    private val metadata = FileMetadata.of(MediaType.IMAGE_JPEG_VALUE, "filename", 1L, point(1))

    @BeforeEach
    fun setUp() {
      insertStratum()
      insertSubstratum()
      plotId = insertMonitoringPlot()
      observationId = insertObservation()
      insertObservationPlot()
    }

    @Nested
    inner class ReadMediaFile {
      private val content = byteArrayOf(1, 2, 3, 4)

      private lateinit var fileId: FileId

      @BeforeEach
      fun setUp() {
        fileId =
            service.storeMediaFile(
                observationId = observationId,
                monitoringPlotId = plotId,
                position = ObservationPlotPosition.NortheastCorner,
                data = content.inputStream(),
                metadata = metadata,
                caption = null,
                isOriginal = true,
            )
      }

      @Test
      fun `returns original data`() {
        val inputStream = service.readMediaFile(observationId, plotId, fileId)
        assertArrayEquals(content, inputStream.readAllBytes())
      }

      @Test
      fun `throws exception if file is from wrong observation`() {
        val otherObservationId = insertObservation()
        insertObservationPlot()

        assertThrows<FileNotFoundException> {
          service.readMediaFile(otherObservationId, plotId, fileId)
        }
      }

      @Test
      fun `throws exception if file is from wrong monitoring plot`() {
        val otherPlotId = insertMonitoringPlot()
        insertObservationPlot()

        assertThrows<FileNotFoundException> {
          service.readMediaFile(observationId, otherPlotId, fileId)
        }
      }

      @Test
      fun `throws exception if no permission to read observation`() {
        deleteOrganizationUser()

        assertThrows<ObservationNotFoundException> {
          service.readMediaFile(observationId, plotId, fileId)
        }
      }
    }

    @Nested
    inner class ReadPhoto {
      private val content = byteArrayOf(1, 2, 3, 4)

      private lateinit var fileId: FileId

      @BeforeEach
      fun setUp() {
        fileId =
            service.storeMediaFile(
                observationId = observationId,
                monitoringPlotId = plotId,
                position = ObservationPlotPosition.NortheastCorner,
                data = content.inputStream(),
                metadata = metadata,
                caption = null,
                isOriginal = true,
            )
      }

      @Test
      fun `returns photo data`() {
        every { thumbnailService.readFile(fileId) } returns
            SizedInputStream(content.inputStream(), content.size.toLong())

        val inputStream = service.readPhoto(observationId, plotId, fileId)
        assertArrayEquals(content, inputStream.readAllBytes())
      }

      @Test
      fun `returns thumbnail data`() {
        val maxWidth = 40
        val maxHeight = 30
        val thumbnailContent = byteArrayOf(9, 8, 7)

        every { thumbnailService.readFile(fileId, maxWidth, maxHeight) } returns
            SizedInputStream(thumbnailContent.inputStream(), 3)

        val inputStream = service.readPhoto(observationId, plotId, fileId, maxWidth, maxHeight)
        assertArrayEquals(thumbnailContent, inputStream.readAllBytes())
      }

      @Test
      fun `throws exception if photo is from wrong observation`() {
        val otherObservationId = insertObservation()
        insertObservationPlot()

        assertThrows<FileNotFoundException> {
          service.readPhoto(otherObservationId, plotId, fileId)
        }
      }

      @Test
      fun `throws exception if photo is from wrong monitoring plot`() {
        val otherPlotId = insertMonitoringPlot()
        insertObservationPlot()

        assertThrows<FileNotFoundException> {
          service.readPhoto(observationId, otherPlotId, fileId)
        }
      }

      @Test
      fun `throws exception if no permission to read observation`() {
        deleteOrganizationUser()

        assertThrows<ObservationNotFoundException> {
          service.readPhoto(observationId, plotId, fileId)
        }
      }
    }

    @Nested
    inner class GetMuxStreamInfo {
      @Test
      fun `returns stream info`() {
        val fileId = insertFile()
        insertObservationMediaFile()

        val streamModel = MuxStreamModel(fileId, "playback", "token")
        every { muxService.getMuxStream(fileId) } returns streamModel

        assertEquals(streamModel, service.getMuxStreamInfo(observationId, plotId, fileId))
      }

      @Test
      fun `throws exception if file does not exist on observation`() {
        val fileId = insertFile()
        insertObservationMediaFile()
        val otherObservationId = insertObservation()

        assertThrows<FileNotFoundException> {
          service.getMuxStreamInfo(otherObservationId, plotId, fileId)
        }
      }

      @Test
      fun `throws exception if no permission to read observation`() {
        val fileId = insertFile()
        insertObservationMediaFile()

        deleteOrganizationUser()

        assertThrows<ObservationNotFoundException> {
          service.getMuxStreamInfo(observationId, plotId, fileId)
        }
      }
    }

    @Nested
    inner class StoreMediaFile {
      @Test
      fun `associates media with observation and plot`() {
        val fileId1 =
            service.storeMediaFile(
                observationId = observationId,
                monitoringPlotId = plotId,
                position = ObservationPlotPosition.NortheastCorner,
                data = byteArrayOf(1).inputStream(),
                metadata = metadata,
                caption = "caption",
                isOriginal = true,
            )

        val fileId2 =
            service.storeMediaFile(
                observationId = observationId,
                monitoringPlotId = plotId,
                position = null,
                data = byteArrayOf(1).inputStream(),
                metadata = metadata.copy(geolocation = null),
                caption = null,
                isOriginal = false,
                type = ObservationMediaType.Soil,
            )

        fileStore.assertFileExists(filesDao.fetchOneById(fileId1)!!.storageUrl!!)
        fileStore.assertFileExists(filesDao.fetchOneById(fileId2)!!.storageUrl!!)

        assertTableEquals(
            listOf(
                ObservationMediaFilesRecord(
                    fileId = fileId1,
                    observationId = observationId,
                    monitoringPlotId = plotId,
                    positionId = ObservationPlotPosition.NortheastCorner,
                    typeId = ObservationMediaType.Plot,
                    caption = "caption",
                    isOriginal = true,
                ),
                ObservationMediaFilesRecord(
                    fileId = fileId2,
                    observationId = observationId,
                    monitoringPlotId = plotId,
                    typeId = ObservationMediaType.Soil,
                    isOriginal = false,
                ),
            )
        )

        val filesRecords = dslContext.fetch(FILES)
        assertGeometryEquals(
            point(1),
            filesRecords.single { it.id == fileId1 }.geolocation,
            "File 1",
        )
        assertNull(filesRecords.single { it.id == fileId2 }.geolocation, "File 2 geolocation")
      }

      @Test
      fun `publishes upload event`() {
        val fileId =
            service.storeMediaFile(
                caption = "caption",
                data = byteArrayOf(1).inputStream(),
                isOriginal = true,
                metadata = metadata,
                monitoringPlotId = plotId,
                observationId = observationId,
                position = ObservationPlotPosition.NortheastCorner,
            )

        eventPublisher.assertEventPublished(
            ObservationMediaFileUploadedEvent(
                caption = "caption",
                contentType = metadata.contentType,
                geolocation = metadata.geolocation,
                fileId = fileId,
                isOriginal = true,
                observationId = observationId,
                organizationId = organizationId,
                plantingSiteId = plantingSiteId,
                position = ObservationPlotPosition.NortheastCorner,
                monitoringPlotId = plotId,
                type = ObservationMediaType.Plot,
            )
        )
      }

      @Test
      fun `throws exception for missing caption for Explanation photos`() {
        assertThrows<IllegalArgumentException> {
          service.storeMediaFile(
              observationId = observationId,
              monitoringPlotId = plotId,
              position = ObservationPlotPosition.SouthwestCorner,
              data = byteArrayOf(1).inputStream(),
              metadata = metadata,
              caption = "",
              isOriginal = true,
              type = ObservationMediaType.Explanation,
          )
        }
      }

      @Test
      fun `throws exception for missing photo position for Explanation photos`() {
        assertThrows<IllegalArgumentException> {
          service.storeMediaFile(
              observationId = observationId,
              monitoringPlotId = plotId,
              position = null,
              data = byteArrayOf(1).inputStream(),
              metadata = metadata,
              caption = "Explanation",
              isOriginal = true,
              type = ObservationMediaType.Explanation,
          )
        }
      }

      @Test
      fun `stores file batch ID on the file row`() {
        val fileBatchId = insertFileBatch()

        val fileId =
            service.storeMediaFile(
                observationId = observationId,
                monitoringPlotId = plotId,
                position = null,
                data = byteArrayOf(1).inputStream(),
                metadata = metadata,
                caption = "caption",
                isOriginal = false,
                fileBatchId = fileBatchId,
            )

        assertEquals(fileBatchId, filesDao.fetchOneById(fileId)!!.fileBatchId, "File Batch ID")
      }

      @Test
      fun `throws exception for missing photo position for Quadrat photos`() {
        assertThrows<IllegalArgumentException> {
          service.storeMediaFile(
              observationId = observationId,
              monitoringPlotId = plotId,
              position = null,
              data = byteArrayOf(1).inputStream(),
              metadata = metadata,
              caption = null,
              isOriginal = true,
              type = ObservationMediaType.Quadrat,
          )
        }
      }

      @Test
      fun `throws exception for providing photo position for Soil photos`() {
        assertThrows<IllegalArgumentException> {
          service.storeMediaFile(
              observationId = observationId,
              monitoringPlotId = plotId,
              position = ObservationPlotPosition.SoutheastCorner,
              data = byteArrayOf(1).inputStream(),
              metadata = metadata,
              caption = null,
              isOriginal = true,
              type = ObservationMediaType.Soil,
          )
        }
      }

      @Test
      fun `throws exception storing media for upcoming observation`() {
        val upcomingObservationId = insertObservation(state = ObservationState.Upcoming)
        insertObservationPlot()

        assertThrows<ObservationNotStartedException> {
          service.storeMediaFile(
              observationId = upcomingObservationId,
              monitoringPlotId = plotId,
              position = ObservationPlotPosition.NortheastCorner,
              data = byteArrayOf(1).inputStream(),
              metadata = metadata,
              caption = null,
              isOriginal = true,
          )
        }

        assertTableEmpty(OBSERVATION_MEDIA_FILES)
      }

      @Test
      fun `allows super admin who is not an organization member to store media`() {
        deleteOrganizationUser()
        insertUserGlobalRole(role = GlobalRole.SuperAdmin)

        val fileId =
            service.storeMediaFile(
                observationId = observationId,
                monitoringPlotId = plotId,
                position = ObservationPlotPosition.NortheastCorner,
                data = byteArrayOf(1).inputStream(),
                metadata = metadata,
                caption = null,
                isOriginal = true,
            )

        assertEquals(
            fileId,
            observationMediaFilesDao.findAll().single().fileId,
            "Stored media file ID",
        )
      }

      @Test
      fun `throws not-started exception for super admin who is not an organization member`() {
        deleteOrganizationUser()
        insertUserGlobalRole(role = GlobalRole.SuperAdmin)
        val upcomingObservationId = insertObservation(state = ObservationState.Upcoming)
        insertObservationPlot()

        assertThrows<ObservationNotStartedException> {
          service.storeMediaFile(
              observationId = upcomingObservationId,
              monitoringPlotId = plotId,
              position = ObservationPlotPosition.NortheastCorner,
              data = byteArrayOf(1).inputStream(),
              metadata = metadata,
              caption = null,
              isOriginal = true,
          )
        }
      }

      @Test
      fun `throws exception if no permission to update observation`() {
        deleteOrganizationUser()

        assertThrows<ObservationNotFoundException> {
          service.storeMediaFile(
              observationId = observationId,
              monitoringPlotId = plotId,
              position = ObservationPlotPosition.NortheastCorner,
              data = byteArrayOf(1).inputStream(),
              metadata = metadata,
              caption = null,
              isOriginal = true,
          )
        }
      }
    }

    @Nested
    inner class DeleteMediaFile {
      @Test
      fun `deletes non-original photo`() {
        val fileId = storeMedia(ObservationMediaType.Soil, isOriginal = false)

        service.deleteMediaFile(observationId, plotId, fileId)

        assertTableEmpty(OBSERVATION_MEDIA_FILES)
        eventPublisher.assertEventsPublished(
            setOf(
                ObservationMediaFileDeletedEvent(
                    fileId,
                    plotId,
                    observationId,
                    organizationId,
                    plantingSiteId,
                ),
                FileReferenceDeletedEvent(fileId),
            )
        )
      }

      @Test
      fun `throws exception if deleting original photo`() {
        val fileId =
            storeMedia(
                ObservationMediaType.Plot,
                ObservationPlotPosition.NorthwestCorner,
                isOriginal = true,
            )

        assertThrows<AccessDeniedException> {
          service.deleteMediaFile(observationId, plotId, fileId)
        }
      }

      @Test
      fun `throws exception if no permission to update observation`() {
        val fileId = storeMedia(ObservationMediaType.Plot)

        deleteOrganizationUser()

        assertThrows<ObservationNotFoundException> {
          service.deleteMediaFile(observationId, plotId, fileId)
        }
      }

      private fun storeMedia(
          type: ObservationMediaType,
          position: ObservationPlotPosition? = null,
          isOriginal: Boolean = false,
      ): FileId {
        return service.storeMediaFile(
            observationId = observationId,
            monitoringPlotId = plotId,
            position = position,
            data = byteArrayOf(1).inputStream(),
            metadata = metadata,
            caption = "caption",
            isOriginal = isOriginal,
            type = type,
        )
      }
    }

    @Nested
    inner class UpdateMediaFile {
      @Test
      fun `updates editable properties`() {
        val fileId =
            service.storeMediaFile(
                observationId = observationId,
                monitoringPlotId = plotId,
                position = ObservationPlotPosition.NortheastCorner,
                data = byteArrayOf(1).inputStream(),
                metadata = metadata,
                caption = "old caption",
                isOriginal = true,
                type = ObservationMediaType.Quadrat,
            )

        clock.instant = Instant.ofEpochSecond(30)

        val expectedFilesRecord = dslContext.fetchSingle(FILES)
        expectedFilesRecord.modifiedTime = clock.instant

        service.updateMediaFile(observationId, plotId, fileId) {
          it.copy(
              caption = "new caption",
              positionId = ObservationPlotPosition.SouthwestCorner,
              typeId = ObservationMediaType.Plot,
          )
        }

        assertTableEquals(
            ObservationMediaFilesRecord(
                fileId,
                observationId,
                plotId,
                ObservationPlotPosition.NortheastCorner,
                ObservationMediaType.Quadrat,
                "new caption",
                true,
            )
        )

        assertTableEquals(expectedFilesRecord)

        eventPublisher.assertEventPublished(
            ObservationMediaFileEditedEvent(
                changedFrom = ObservationMediaFileEditedEventValues("old caption"),
                changedTo = ObservationMediaFileEditedEventValues("new caption"),
                fileId = fileId,
                monitoringPlotId = plotId,
                observationId = observationId,
                organizationId = organizationId,
                plantingSiteId = plantingSiteId,
            )
        )
      }

      @Test
      fun `throws exception if removing caption from Explanation photo`() {
        val fileId =
            service.storeMediaFile(
                observationId = observationId,
                monitoringPlotId = plotId,
                position = ObservationPlotPosition.NortheastCorner,
                data = byteArrayOf(1).inputStream(),
                metadata = metadata,
                caption = "caption",
                isOriginal = true,
                type = ObservationMediaType.Explanation,
            )

        assertThrows<IllegalArgumentException> {
          service.updateMediaFile(observationId, plotId, fileId) { it.copy(caption = null) }
        }
      }

      @Test
      fun `throws exception if no permission to update observation`() {
        val fileId =
            service.storeMediaFile(
                observationId = observationId,
                monitoringPlotId = plotId,
                position = ObservationPlotPosition.NortheastCorner,
                data = byteArrayOf(1).inputStream(),
                metadata = metadata,
                caption = "caption",
                isOriginal = true,
                type = ObservationMediaType.Quadrat,
            )

        deleteOrganizationUser()

        assertThrows<ObservationNotFoundException> {
          service.updateMediaFile(observationId, plotId, fileId) { it }
        }
      }
    }

    @Nested
    inner class OnPlantingSiteDeletion {
      @Test
      fun `only deletes media for planting site that is being deleted`() {
        val fileId =
            service.storeMediaFile(
                observationId = observationId,
                monitoringPlotId = plotId,
                position = ObservationPlotPosition.NortheastCorner,
                data = onePixelPng.inputStream(),
                metadata = metadata,
                caption = null,
                isOriginal = true,
            )

        insertPlantingSite()
        insertStratum()
        insertSubstratum()
        insertMonitoringPlot()
        insertObservation()
        insertObservationPlot()

        val otherSiteFileId =
            service.storeMediaFile(
                observationId = inserted.observationId,
                monitoringPlotId = inserted.monitoringPlotId,
                position = ObservationPlotPosition.SouthwestCorner,
                data = onePixelPng.inputStream(),
                metadata = metadata,
                caption = null,
                isOriginal = true,
            )

        eventPublisher.clear()

        service.on(PlantingSiteDeletionStartedEvent(plantingSiteId))

        eventPublisher.assertExactEventsPublished(
            setOf(
                FileReferenceDeletedEvent(fileId),
                ObservationMediaFileDeletedEvent(
                    fileId,
                    plotId,
                    observationId,
                    organizationId,
                    plantingSiteId,
                ),
            )
        )

        assertEquals(
            listOf(otherSiteFileId),
            observationMediaFilesDao.findAll().map { it.fileId },
            "Observation media table should only have file from other observation",
        )
      }

      @Test
      fun `deletes media for plots that are not in any substratum`() {
        val adHocPlotId = insertMonitoringPlot(isAdHoc = true, substratumId = null)
        val adHocObservationId = insertObservation(isAdHoc = true)
        insertObservationPlot()

        service.storeMediaFile(
            observationId = adHocObservationId,
            monitoringPlotId = adHocPlotId,
            position = ObservationPlotPosition.NortheastCorner,
            data = onePixelPng.inputStream(),
            metadata = metadata,
            caption = null,
            isOriginal = true,
        )

        service.on(PlantingSiteDeletionStartedEvent(plantingSiteId))

        assertTableEmpty(OBSERVATION_MEDIA_FILES)
      }
    }
  }

  @Nested
  inner class DeleteObservation {
    private lateinit var observationId: ObservationId
    private lateinit var plotId: MonitoringPlotId

    @BeforeEach
    fun setUp() {
      insertUserGlobalRole(role = GlobalRole.SuperAdmin)
      insertStratum()
      insertSubstratum()
      plotId = insertMonitoringPlot()
      observationId = insertObservation()
      insertObservationPlot(
          observationId = observationId,
          monitoringPlotId = plotId,
          statusId = ObservationPlotStatus.Completed,
      )
    }

    @Test
    fun `deletes the observation, its media, and recalculates survival rates`() {
      val fileId = insertFile()
      insertObservationMediaFile(
          fileId = fileId,
          observationId = observationId,
          monitoringPlotId = plotId,
          isOriginal = true,
      )

      service.deleteObservation(observationId)

      assertTableEmpty(OBSERVATIONS)
      assertTableEmpty(OBSERVATION_MEDIA_FILES)

      eventPublisher.assertEventPublished(FileReferenceDeletedEvent(fileId))
      eventPublisher.assertEventPublished(
          ObservationMediaFileDeletedEvent(
              fileId,
              plotId,
              observationId,
              organizationId,
              plantingSiteId,
          )
      )

      verify { observationResultsInvalidator.invalidateSite(plantingSiteId) }
    }

    @Test
    fun `throws exception when the observation does not exist`() {
      assertThrows<ObservationNotFoundException> { service.deleteObservation(ObservationId(-1)) }
    }
  }

  @Nested
  inner class MergeOtherSpecies {
    // Tests for the monitoring and biomass logic are in the ObservationStore and BiomassStore test
    // suites.

    @Test
    fun `throws exception if not in organization`() {
      val observationId = insertObservation()
      val speciesId = insertSpecies()

      deleteOrganizationUser()

      assertThrows<SpeciesNotFoundException> {
        service.mergeOtherSpecies(observationId, "Other", speciesId)
      }
    }

    @Test
    fun `throws exception if no permission to update species`() {
      val observationId = insertObservation()
      val speciesId = insertSpecies()

      dslContext
          .update(ORGANIZATION_USERS)
          .set(ORGANIZATION_USERS.ROLE_ID, Role.Contributor)
          .where(ORGANIZATION_USERS.USER_ID.eq(user.userId))
          .execute()

      assertThrows<AccessDeniedException> {
        service.mergeOtherSpecies(observationId, "Other", speciesId)
      }
    }

    @Test
    fun `throws exception if species is from a different organization`() {
      val observationId = insertObservation()
      insertOrganization()
      insertOrganizationUser(role = Role.Admin)
      val speciesId = insertSpecies()

      assertThrows<SpeciesInWrongOrganizationException> {
        service.mergeOtherSpecies(observationId, "Other", speciesId)
      }
    }
  }

  @Nested
  inner class ScheduleObservation {
    @Test
    fun `schedules baseline despite existing baseline observations`() {
      insertStratum(baselineNumTemporaryPlots = 1)
      insertSubstratum()
      listOf(ObservationState.Upcoming, ObservationState.InProgress, ObservationState.Completed)
          .forEach { state ->
            insertObservation(
                completedTime = if (state == ObservationState.Completed) clock.instant() else null,
                endDate = LocalDate.EPOCH.plusDays(1),
                observationType = ObservationType.BaselineSurvey,
                startDate = LocalDate.EPOCH,
                state = state,
            )
            insertObservationRequestedSubstratum()
          }

      val observationId =
          service.scheduleObservation(
              newObservationModel(
                      plantingSiteId = inserted.plantingSiteId,
                      requestedSubstratumIds = setOf(inserted.substratumId),
                  )
                  .copy(observationType = ObservationType.BaselineSurvey)
          )

      assertEquals(4, observationsDao.findAll().size, "Existing and new observations persisted")
      val created = observationStore.fetchObservationById(observationId)
      assertEquals(ObservationState.Upcoming, created.state, "Scheduled state")
      eventPublisher.assertEventPublished(ObservationScheduledEvent(created))
    }

    @Test
    fun `throws access denied exception scheduling an observation if no permission to schedule observation`() {
      insertOrganizationUser(role = Role.Manager)

      assertThrows<AccessDeniedException> {
        service.scheduleObservation(newObservationModel(plantingSiteId = plantingSiteId))
      }
    }

    @Test
    fun `throws planting site not found exception scheduling an observation if no permission to schedule observation or read the planting site`() {
      deleteOrganizationUser()

      assertThrows<PlantingSiteNotFoundException> {
        service.scheduleObservation(newObservationModel(plantingSiteId = plantingSiteId))
      }
    }

    @Test
    fun `throws exception scheduling an observation if start date is in the past`() {
      clock.instant = Instant.EPOCH.plus(1, ChronoUnit.DAYS)

      val startDate = LocalDate.EPOCH
      val endDate = startDate.plusDays(1)

      assertThrows<InvalidObservationStartDateException> {
        service.scheduleObservation(
            newObservationModel(
                plantingSiteId = plantingSiteId,
                startDate = startDate,
                endDate = endDate,
            )
        )
      }
    }

    @Test
    fun `throws exception scheduling an observation if start date is more than a year in the future`() {
      val startDate = LocalDate.EPOCH.plusYears(1).plusDays(1)
      val endDate = startDate.plusDays(1)

      assertThrows<InvalidObservationStartDateException> {
        service.scheduleObservation(
            newObservationModel(
                plantingSiteId = plantingSiteId,
                startDate = startDate,
                endDate = endDate,
            )
        )
      }
    }

    @Test
    fun `throws exception scheduling an observation if end date is on or before the start date`() {
      val startDate = LocalDate.EPOCH.plusDays(5)
      val endDate = startDate.minusDays(2)

      assertThrows<InvalidObservationEndDateException> {
        service.scheduleObservation(
            newObservationModel(
                plantingSiteId = plantingSiteId,
                startDate = startDate,
                endDate = endDate,
            )
        )
      }
    }

    @Test
    fun `throws exception scheduling an observation if end date is more than 2 months after the start date`() {
      val startDate = LocalDate.EPOCH
      val endDate = startDate.plusMonths(2).plusDays(1)

      assertThrows<InvalidObservationEndDateException> {
        service.scheduleObservation(
            newObservationModel(
                plantingSiteId = plantingSiteId,
                startDate = startDate,
                endDate = endDate,
            )
        )
      }
    }

    @Test
    fun `throws exception scheduling an observation on a site with no plants in substrata`() {
      val startDate = LocalDate.EPOCH
      val endDate = startDate.plusDays(1)

      assertThrows<ScheduleObservationWithoutPlantsException> {
        service.scheduleObservation(
            newObservationModel(
                plantingSiteId = plantingSiteId,
                startDate = startDate,
                endDate = endDate,
            )
        )
      }
    }

    @ParameterizedTest
    @CsvSource("Monitoring,false", "BaselineSurvey,false", "BaselineSurvey,true")
    fun `schedules a new observation with plantings unless it is a baseline survey`(
        observationType: ObservationType,
        skipValidation: Boolean,
    ) {
      val startDate = LocalDate.EPOCH
      val endDate = startDate.plusDays(1)

      if (observationType == ObservationType.BaselineSurvey) {
        insertStratum(baselineNumTemporaryPlots = 1)
        insertSubstratum()
      } else {
        helper.insertPlantedSite(plantNumPermanentPlots = 2, plantNumTemporaryPlots = 3)
      }

      val observationId =
          service.scheduleObservation(
              newObservationModel(
                      plantingSiteId = inserted.plantingSiteId,
                      startDate = startDate,
                      endDate = endDate,
                      requestedSubstratumIds = setOf(inserted.substratumId),
                  )
                  .copy(observationType = observationType),
              skipValidation = skipValidation,
          )

      assertNotNull(observationId)

      val createdObservation = observationStore.fetchObservationById(observationId)

      assertEquals(observationType, createdObservation.observationType, "Observation type")
      assertEquals(
          setOf(inserted.substratumId),
          createdObservation.requestedSubstratumIds,
          "Requested substrata",
      )

      assertEquals(
          ObservationState.Upcoming,
          createdObservation.state,
          "State should show as Upcoming",
      )
      assertEquals(
          startDate,
          createdObservation.startDate,
          "Start date should match schedule input",
      )
      assertEquals(endDate, createdObservation.endDate, "End date should match schedule input")
      val expectedPlotCount = if (observationType == ObservationType.BaselineSurvey) 1 else 5
      assertEquals(
          expectedPlotCount,
          observationPlotsDao.fetchByObservationId(observationId).size,
          "Number of plots assigned at scheduling",
      )

      eventPublisher.assertEventPublished(ObservationScheduledEvent(createdObservation))
    }

    @Test
    fun `assigns plots even if user cannot update planting site`() {
      helper.insertPlantedSite(plantNumPermanentPlots = 2, plantNumTemporaryPlots = 3)
      // Can schedule observations because of the global role, but can't update the planting site.
      deleteOrganizationUser()
      insertOrganizationUser(role = Role.Contributor)
      insertUserGlobalRole(role = GlobalRole.SuperAdmin)

      var hadPlotsWhenEventPublished: Boolean? = null
      eventPublisher.register<ObservationScheduledEvent> { event ->
        hadPlotsWhenEventPublished = observationPlotStore.hasPlots(event.observation.id)
      }

      val observationId =
          service.scheduleObservation(
              newObservationModel(
                  plantingSiteId = inserted.plantingSiteId,
                  requestedSubstratumIds = setOf(inserted.substratumId),
              ),
          )

      val observationPlots = observationPlotsDao.fetchByObservationId(observationId)
      assertEquals(2, observationPlots.count { it.isPermanent!! }, "Number of permanent plots")
      assertEquals(3, observationPlots.count { !it.isPermanent!! }, "Number of temporary plots")
      assertEquals(
          ObservationState.Upcoming,
          observationsDao.fetchOneById(observationId)!!.stateId,
          "Observation state",
      )
      assertEquals(true, hadPlotsWhenEventPublished, "Observation had plots when event published")
      eventPublisher.assertEventPublished(
          ObservationScheduledEvent(observationStore.fetchObservationById(observationId))
      )
    }

    @Test
    fun `throws exception and creates nothing if no room for plots`() {
      plantingSiteId =
          insertPlantingSite(
              width = 4,
              height = 1,
              gridOrigin = point(1),
              exclusion = rectangle(width = 10, height = 10, x = 10, y = 10),
          )
      insertStratum(
          width = 4,
          height = 1,
          plantNumPermanentPlots = 1,
          plantNumTemporaryPlots = 1,
      )
      val requestedSubstratumId = insertSubstratum(boundary = rectangle(MONITORING_PLOT_SIZE))
      insertSubstratumPlanting()
      insertSubstratum(x = 1, width = 3, height = 1)
      insertMonitoringPlot(permanentIndex = 1, x = 1, y = 0)

      assertThrows<ObservationPlotsUnavailableException> {
        service.scheduleObservation(
            newObservationModel(requestedSubstratumIds = setOf(requestedSubstratumId)),
        )
      }

      assertTableEmpty(OBSERVATIONS)
      assertTableEmpty(OBSERVATION_PLOTS)
      eventPublisher.assertEventNotPublished<ObservationScheduledEvent>()
    }

    @Test
    fun `publishes underallocated event at scheduling`() {
      val boundary = rectangle(MONITORING_PLOT_SIZE)
      val stratumId =
          insertStratum(boundary = boundary, plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
      insertSubstratum(boundary = boundary)
      insertSubstratumPlanting()

      val observationId =
          service.scheduleObservation(
              newObservationModel(requestedSubstratumIds = setOf(inserted.substratumId)),
          )

      eventPublisher.assertEventPublished(
          ObservationPlotsUnderallocatedEvent(
              observationId,
              ObservationType.Monitoring,
              plantingSiteId,
              listOf(
                  ObservationPlotsUnderallocatedEvent.Shortfall(
                      numAllocated = 1,
                      numConfigured = 2,
                      stratumId = stratumId,
                      stratumName = strataDao.fetchOneById(stratumId)!!.name!!,
                  )
              ),
          )
      )
      assertEquals(
          ObservationState.Upcoming,
          observationsDao.fetchOneById(observationId)!!.stateId,
          "Observation state",
      )
    }

    @Test
    fun `second upcoming observation uses updated settings and keeps the first observation's permanent plots`() {
      val boundary = rectangle(width = 7 * MONITORING_PLOT_SIZE, height = MONITORING_PLOT_SIZE)
      val stratumId =
          insertStratum(boundary = boundary, plantNumPermanentPlots = 6, plantNumTemporaryPlots = 0)
      val substratumId = insertSubstratum(boundary = boundary)
      insertSubstratumPlanting()

      val firstObservationId =
          service.scheduleObservation(
              newObservationModel(requestedSubstratumIds = setOf(substratumId)),
          )

      val firstObservationPlots = observationPlotsDao.fetchByObservationId(firstObservationId)
      val firstPermanentPlotIds =
          firstObservationPlots.filter { it.isPermanent!! }.map { it.monitoringPlotId }.toSet()
      assertEquals(6, firstPermanentPlotIds.size, "Permanent plots in first observation")
      assertEquals(
          0,
          firstObservationPlots.count { !it.isPermanent!! },
          "Temporary plots in first observation",
      )

      // The stratum has seven spaces. With six permanent and four temporary plots configured,
      // the 75% shortfall ratio would allow only five permanent plots without prior assignments.
      dslContext
          .update(STRATUM_PLOT_SELECTION_PARAMETERS)
          .set(STRATUM_PLOT_SELECTION_PARAMETERS.NUM_TEMPORARY_PLOTS, 4)
          .where(STRATUM_PLOT_SELECTION_PARAMETERS.STRATUM_ID.eq(stratumId))
          .and(STRATUM_PLOT_SELECTION_PARAMETERS.OBSERVATION_TYPE_ID.eq(ObservationType.Monitoring))
          .execute()

      val secondObservationId =
          service.scheduleObservation(
              newObservationModel(requestedSubstratumIds = setOf(substratumId)),
          )

      val secondObservationPlots = observationPlotsDao.fetchByObservationId(secondObservationId)

      assertSetEquals(
          firstPermanentPlotIds,
          secondObservationPlots.filter { it.isPermanent!! }.map { it.monitoringPlotId }.toSet(),
          "Permanent plots in second observation",
      )
      assertEquals(
          1,
          secondObservationPlots.count { !it.isPermanent!! },
          "Temporary plots in second observation",
      )
    }
  }

  @Nested
  inner class AssignPlotsToNewObservation {
    @Test
    fun `assigns plots for super admin who is not an organization member`() {
      val boundary = rectangle(width = 4 * MONITORING_PLOT_SIZE, height = MONITORING_PLOT_SIZE)
      insertStratum(boundary = boundary, plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
      insertSubstratum(boundary = boundary)
      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum()

      deleteOrganizationUser()
      insertUserGlobalRole(role = GlobalRole.SuperAdmin)

      val observationsBefore = dslContext.fetch(OBSERVATIONS)

      assertEquals(
          ObservationService.NewObservationAssignment.Assigned,
          service.assignPlotsToNewObservation(observationId),
          "Plots assigned",
      )

      assertEquals(
          mapOf(true to 1, false to 1),
          observationPlotsDao.findAll().groupingBy { it.isPermanent }.eachCount(),
          "Number of plots by isPermanent",
      )
      assertTableEquals(observationsBefore, "Observations should not be modified")
    }

    @Test
    fun `returns false and leaves no plots if a stratum is full`() {
      plantingSiteId =
          insertPlantingSite(
              width = 9,
              height = 1,
              gridOrigin = point(1),
              // Blocks the only square in the second stratum's requested substratum.
              exclusion =
                  rectangle(width = 10, height = 10, x = 5 * MONITORING_PLOT_SIZE + 10, y = 10),
          )

      // First stratum has room, so plots get created there before allocation fails.
      insertStratum(width = 4, height = 1, plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
      val roomySubstratumId = insertSubstratum(width = 4, height = 1)

      // Second stratum has no room in its requested substratum.
      insertStratum(
          x = 5,
          width = 4,
          height = 1,
          plantNumPermanentPlots = 1,
          plantNumTemporaryPlots = 1,
      )
      val fullSubstratumId =
          insertSubstratum(boundary = rectangle(MONITORING_PLOT_SIZE, x = 5 * MONITORING_PLOT_SIZE))
      insertSubstratum(x = 6, width = 3, height = 1)
      insertMonitoringPlot(permanentIndex = 1, x = 6, y = 0)

      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum(substratumId = roomySubstratumId)
      insertObservationRequestedSubstratum(substratumId = fullSubstratumId)

      val monitoringPlotsBefore = dslContext.fetch(MONITORING_PLOTS)
      val observationsBefore = dslContext.fetch(OBSERVATIONS)

      assertEquals(
          ObservationService.NewObservationAssignment.Failed,
          service.assignPlotsToNewObservation(observationId),
          "Plots assigned",
      )

      assertTableEmpty(OBSERVATION_PLOTS)
      assertTableEquals(
          monitoringPlotsBefore,
          "Monitoring plots created during allocation should be rolled back",
      )
      assertTableEquals(observationsBefore, "Observations should not be modified")
      eventPublisher.assertEventNotPublished<ObservationPlotsUnderallocatedEvent>()
    }
  }

  @Nested
  inner class AssignPlotsToUpcomingObservations {
    @BeforeEach
    fun setUp() {
      insertUserGlobalRole(role = GlobalRole.SuperAdmin)
    }

    @Test
    fun `assigns plots to upcoming observations without plots`() {
      val boundary = rectangle(width = 4 * MONITORING_PLOT_SIZE, height = MONITORING_PLOT_SIZE)
      insertStratum(boundary = boundary, plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
      insertSubstratum(boundary = boundary)
      insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum()

      val result = service.assignPlotsToUpcomingObservations()

      assertEquals(
          ObservationService.BackfillResult(assigned = 1, skipped = 0, failed = emptyList()),
          result,
      )
      assertEquals(
          mapOf(true to 1, false to 1),
          observationPlotsDao.findAll().groupingBy { it.isPermanent }.eachCount(),
          "Number of plots by isPermanent",
      )
    }

    @Test
    fun `reports observations that could not be assigned`() {
      val boundary = rectangle(width = 4 * MONITORING_PLOT_SIZE, height = MONITORING_PLOT_SIZE)
      insertStratum(boundary = boundary, plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
      val okSubstratumId = insertSubstratum(boundary = boundary)
      val okObservationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum(substratumId = okSubstratumId)

      // Second site whose only stratum has no room for plots.
      val fullSiteId =
          insertPlantingSite(
              width = 1,
              height = 1,
              gridOrigin = point(1),
              exclusion = rectangle(width = 10, height = 10, x = 10, y = 10),
          )
      insertStratum(width = 1, height = 1, plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
      val fullSubstratumId = insertSubstratum(width = 1, height = 1)
      val failedObservationId =
          insertObservation(plantingSiteId = fullSiteId, state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum(substratumId = fullSubstratumId)

      val result = service.assignPlotsToUpcomingObservations()

      assertEquals(
          ObservationService.BackfillResult(
              assigned = 1,
              skipped = 0,
              failed = listOf(failedObservationId),
          ),
          result,
      )
      assertEquals(
          mapOf(okObservationId to 2),
          observationPlotsDao.findAll().groupingBy { it.observationId }.eachCount(),
          "Number of plots per observation",
      )
    }

    @Test
    fun `skips observations that gained plots or started after their IDs were fetched`() {
      val boundary = rectangle(width = 4 * MONITORING_PLOT_SIZE, height = MONITORING_PLOT_SIZE)
      insertStratum(boundary = boundary, plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
      insertSubstratum(boundary = boundary)
      insertMonitoringPlot(permanentIndex = 1)

      val gainedPlotsObservationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum()
      insertObservationPlot(isPermanent = true)

      val startedObservationId = insertObservation(state = ObservationState.InProgress)
      insertObservationRequestedSubstratum()

      val unassignedObservationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum()

      // Simulate the IDs having been fetched before the first two observations changed.
      every { observationStore.fetchUpcomingObservationIdsWithoutPlots() } returns
          listOf(gainedPlotsObservationId, startedObservationId, unassignedObservationId)

      val result = service.assignPlotsToUpcomingObservations()

      assertEquals(
          ObservationService.BackfillResult(assigned = 1, skipped = 2, failed = emptyList()),
          result,
      )
      assertEquals(
          mapOf(gainedPlotsObservationId to 1, unassignedObservationId to 2),
          observationPlotsDao.findAll().groupingBy { it.observationId }.eachCount(),
          "Number of plots per observation",
      )
    }
  }

  @Nested
  inner class RescheduleObservation {
    private lateinit var observationId: ObservationId

    @BeforeEach
    fun setUp() {
      observationId = insertObservation()
    }

    @Test
    fun `throws access denied exception rescheduling an observation if no permission to reschedule observation`() {
      insertOrganizationUser(role = Role.Manager)

      val startDate = LocalDate.EPOCH
      val endDate = startDate.plusDays(1)

      assertThrows<AccessDeniedException> {
        service.rescheduleObservation(observationId, startDate, endDate)
      }
    }

    @Test
    fun `throws observation not found exception rescheduling an observation if no permission to reschedule or read observation`() {
      deleteOrganizationUser()

      val startDate = LocalDate.EPOCH
      val endDate = startDate.plusDays(1)

      assertThrows<ObservationNotFoundException> {
        service.rescheduleObservation(observationId, startDate, endDate)
      }
    }

    @Test
    fun `throws exception rescheduling an observation if start date is in the past`() {
      clock.instant = Instant.EPOCH.plus(1, ChronoUnit.DAYS)

      val startDate = LocalDate.EPOCH
      val endDate = startDate.plusDays(1)

      assertThrows<InvalidObservationStartDateException> {
        service.rescheduleObservation(observationId, startDate, endDate)
      }
    }

    @Test
    fun `throws exception rescheduling an observation if start date is more than a year in the future`() {
      val startDate = LocalDate.EPOCH.plusYears(1).plusDays(1)
      val endDate = startDate.plusDays(1)

      assertThrows<InvalidObservationStartDateException> {
        service.rescheduleObservation(observationId, startDate, endDate)
      }
    }

    @Test
    fun `throws exception rescheduling an observation if end date is on or before the start date`() {
      val startDate = LocalDate.EPOCH.plusDays(5)
      val endDate = startDate.minusDays(2)

      assertThrows<InvalidObservationEndDateException> {
        service.rescheduleObservation(observationId, startDate, endDate)
      }
    }

    @Test
    fun `throws exception rescheduling an observation if end date is more than 2 months after the start date`() {
      val startDate = LocalDate.EPOCH
      val endDate = startDate.plusMonths(2).plusDays(1)

      assertThrows<InvalidObservationEndDateException> {
        service.rescheduleObservation(observationId, startDate, endDate)
      }
    }

    @Test
    fun `throws exception rescheduling an observation if the observation is Completed`() {
      val observationId =
          insertObservation(state = ObservationState.Completed, completedTime = Instant.EPOCH)

      val startDate = LocalDate.EPOCH
      val endDate = startDate.plusDays(1)

      assertThrows<ObservationRescheduleStateException> {
        service.rescheduleObservation(observationId, startDate, endDate)
      }
    }

    @ParameterizedTest
    @ValueSource(
        strings =
            [
                "InProgress",
                "Overdue",
            ]
    )
    fun `throws exception rescheduling an In-Progress or Overdue observation if there are observed plots`(
        stateName: String
    ) {
      insertPlantingSite()
      insertStratum(plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
      insertSubstratum()
      insertMonitoringPlot()

      val observationId = insertObservation(state = ObservationState.valueOf(stateName))
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)

      val startDate = LocalDate.EPOCH
      val endDate = startDate.plusDays(1)

      assertThrows<ObservationRescheduleStateException> {
        service.rescheduleObservation(observationId, startDate, endDate)
      }
    }

    @ParameterizedTest
    @CsvSource(
        "InProgress,Monitoring",
        "Overdue,Monitoring",
        "InProgress,BiomassMeasurements",
        "Overdue,BiomassMeasurements",
        "InProgress,BaselineSurvey",
        "Overdue,BaselineSurvey",
    )
    fun `moves an In-Progress or Overdue observation with no observed plots to Upcoming`(
        state: ObservationState,
        observationType: ObservationType,
    ) {
      insertPlantingSite(x = 0)
      insertStratum(plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
      insertSubstratum()
      insertMonitoringPlot()

      val observationId =
          insertObservation(
              endDate = LocalDate.EPOCH.plusDays(if (state == ObservationState.Overdue) -1 else 1),
              observationType = observationType,
              startDate = LocalDate.EPOCH.minusDays(10),
              state = state,
          )
      insertObservationPlot()
      val originalObservation = observationStore.fetchObservationById(observationId)

      val startDate = LocalDate.EPOCH.plusDays(7)
      val endDate = startDate.plusDays(1)

      service.rescheduleObservation(observationId, startDate, endDate)

      val updatedObservation = observationStore.fetchObservationById(observationId)
      assertEquals(
          originalObservation.copy(
              endDate = endDate,
              plantingSiteHistoryId = null,
              startDate = startDate,
              state = ObservationState.Upcoming,
          ),
          updatedObservation,
          "Rescheduled observation",
      )

      eventPublisher.assertEventPublished(
          ObservationRescheduledEvent(originalObservation, updatedObservation)
      )
    }

    @ParameterizedTest
    @EnumSource(ObservationType::class)
    fun `reschedules an upcoming observation`(observationType: ObservationType) {
      val observationId =
          insertObservation(observationType = observationType, state = ObservationState.Upcoming)
      val originalObservation = observationStore.fetchObservationById(observationId)

      val startDate = LocalDate.EPOCH
      val endDate = startDate.plusDays(1)

      service.rescheduleObservation(observationId, startDate, endDate)

      val updatedObservation = observationStore.fetchObservationById(observationId)
      assertEquals(
          originalObservation.copy(startDate = startDate, endDate = endDate),
          updatedObservation,
          "Rescheduled observation",
      )

      eventPublisher.assertEventPublished(
          ObservationRescheduledEvent(originalObservation, updatedObservation)
      )
    }

    @Test
    fun `keeps unobserved plots on in-progress observation`() {
      insertStratum(plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
      insertSubstratum()
      val plotId1 = insertMonitoringPlot(x = 0)
      val plotId2 = insertMonitoringPlot(x = 1)

      val observationId = insertObservation(state = ObservationState.InProgress)
      insertObservationPlot(monitoringPlotId = plotId1, isPermanent = true)
      insertObservationPlot(
          monitoringPlotId = plotId2,
          isPermanent = false,
          claimedBy = user.userId,
      )
      val plotsBefore = observationPlotsDao.fetchByObservationId(observationId)

      service.rescheduleObservation(observationId, LocalDate.EPOCH, LocalDate.EPOCH.plusDays(1))

      assertSetEquals(
          plotsBefore
              .map {
                it.copy(
                    claimedBy = null,
                    claimedTime = null,
                    statusId = ObservationPlotStatus.Unclaimed,
                )
              }
              .toSet(),
          observationPlotsDao.fetchByObservationId(observationId).toSet(),
          "Plots after reschedule should be kept and unclaimed",
      )
    }
  }

  @Nested
  inner class SitesToNotifySchedulingObservations {
    private val criteria = NotificationCriteria.ScheduleObservations

    @BeforeEach
    fun setUp() {
      switchToUser(insertUser(type = UserType.System))
    }

    @Test
    fun `throws exception when no permission to manage notifications`() {
      switchToUser(insertUser())
      insertUserGlobalRole(role = GlobalRole.SuperAdmin)

      assertThrows<AccessDeniedException> {
        service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria)
      }
    }

    @Test
    fun `returns site with substratum plantings and no completed observations`() {
      helper.insertPlantedSite()

      assertEquals(
          listOf(inserted.plantingSiteId),
          service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria),
      )
    }

    @Test
    fun `returns only eligible sites to notify scheduling new observations`() {
      assert(service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria).isEmpty())

      // Site with an observation completed more recently than two weeks
      helper.insertPlantedSite()
      insertObservation(completedTime = Instant.EPOCH)

      // Site with an observation completed earlier than two weeks but with another observation
      // already scheduled
      helper.insertPlantedSite()
      insertObservation(state = ObservationState.Upcoming)
      insertObservation(completedTime = Instant.EPOCH.minus(2 * 7, ChronoUnit.DAYS))

      // Eligible site with an observation completed earlier than two weeks
      val eligibleSiteId = helper.insertPlantedSite()
      insertObservation(completedTime = Instant.EPOCH.minus(2 * 7, ChronoUnit.DAYS))

      assertEquals(
          setOf(eligibleSiteId),
          service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria).toSet(),
          "Eligible sites",
      )
    }

    @Test
    fun `ignores biomass and ad hoc observations`() {
      val siteWithOnlyIgnoredObservations = helper.insertPlantedSite()
      insertObservation(
          completedTime = Instant.EPOCH,
          observationType = ObservationType.BiomassMeasurements,
      )
      insertObservation(completedTime = Instant.EPOCH, isAdHoc = true)

      val siteWithOldPlantMonitoringObservation = helper.insertPlantedSite()
      insertObservation(completedTime = Instant.EPOCH.minus(2 * 7, ChronoUnit.DAYS))
      insertObservation(
          completedTime = Instant.EPOCH,
          observationType = ObservationType.BiomassMeasurements,
      )
      insertObservation(completedTime = Instant.EPOCH, isAdHoc = true)
      insertObservation(
          observationType = ObservationType.BiomassMeasurements,
          state = ObservationState.Upcoming,
      )

      assertEquals(
          setOf(siteWithOnlyIgnoredObservations, siteWithOldPlantMonitoringObservation),
          service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria).toSet(),
      )
    }

    @Test
    fun `returns sites with observations completed earlier than two weeks or have substratum plantings`() {
      val plantingSiteIdWithCompletedObservation = helper.insertPlantedSite()

      insertObservation(completedTime = Instant.EPOCH.minus(2 * 7, ChronoUnit.DAYS))

      val anotherPlantingSiteIdWithCompletedObservation = helper.insertPlantedSite()

      insertObservation(completedTime = Instant.EPOCH.minus(2 * 7, ChronoUnit.DAYS))

      // planting site with a more recent completion
      helper.insertPlantedSite()
      insertObservation(completedTime = Instant.EPOCH)

      val plantingSiteIdWithPlantings = helper.insertPlantedSite()

      assertSetEquals(
          setOf(
              plantingSiteIdWithCompletedObservation,
              anotherPlantingSiteIdWithCompletedObservation,
              plantingSiteIdWithPlantings,
          ),
          service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria).toSet(),
      )
    }
  }

  @Nested
  inner class SitesToNotifyRemindingSchedulingObservations {
    private val criteria = NotificationCriteria.RemindSchedulingObservations

    @BeforeEach
    fun setUp() {
      switchToUser(insertUser(type = UserType.System))
    }

    @Test
    fun `returns site with substratum plantings planted earlier than 4 weeks and no completed observations`() {
      helper.insertPlantedSite(plantingCreatedTime = Instant.EPOCH.minus(7 * 4, ChronoUnit.DAYS))
      insertPlantingSiteNotification(type = NotificationType.ScheduleObservation)

      assertEquals(
          listOf(inserted.plantingSiteId),
          service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria),
      )
    }

    @Test
    fun `returns only eligible sites to remind`() {
      // Site did not have a ScheduleObservation notification sent
      helper.insertPlantedSite(plantingCreatedTime = Instant.EPOCH.minus(7 * 4, ChronoUnit.DAYS))

      // Site with an observation completed more recently than six weeks
      helper.insertPlantedSite()
      insertPlantingSiteNotification(type = NotificationType.ScheduleObservation)
      insertObservation(completedTime = Instant.EPOCH)

      // Site with an observation completed earlier than six weeks but with another observation
      // already scheduled
      helper.insertPlantedSite()
      insertPlantingSiteNotification(type = NotificationType.ScheduleObservation)
      insertObservation(state = ObservationState.Upcoming)
      insertObservation(completedTime = Instant.EPOCH.minus(6 * 7, ChronoUnit.DAYS))

      // Eligible site with the notification sent and an old completed observation
      val eligibleSiteId = helper.insertPlantedSite()
      insertPlantingSiteNotification(type = NotificationType.ScheduleObservation)
      insertObservation(completedTime = Instant.EPOCH.minus(6 * 7, ChronoUnit.DAYS))

      assertEquals(
          setOf(eligibleSiteId),
          service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria).toSet(),
          "Eligible sites",
      )
    }

    @Test
    fun `returns sites with observations completed earlier than six weeks or have substratum plantings`() {
      val plantingSiteIdWithCompletedObservation = helper.insertPlantedSite()
      insertPlantingSiteNotification(type = NotificationType.ScheduleObservation)

      insertObservation(completedTime = Instant.EPOCH.minus(6 * 7, ChronoUnit.DAYS))

      val anotherPlantingSiteIdWithCompletedObservation = helper.insertPlantedSite()
      insertPlantingSiteNotification(type = NotificationType.ScheduleObservation)

      insertObservation(completedTime = Instant.EPOCH.minus(6 * 7, ChronoUnit.DAYS))

      // planting site with a more recent completion
      helper.insertPlantedSite()
      insertPlantingSiteNotification(type = NotificationType.ScheduleObservation)

      insertObservation(completedTime = Instant.EPOCH)

      val plantingSiteIdWithPlantings =
          helper.insertPlantedSite(
              plantingCreatedTime = Instant.EPOCH.minus(4 * 7, ChronoUnit.DAYS)
          )
      insertPlantingSiteNotification(type = NotificationType.ScheduleObservation)

      assertSetEquals(
          setOf(
              plantingSiteIdWithCompletedObservation,
              anotherPlantingSiteIdWithCompletedObservation,
              plantingSiteIdWithPlantings,
          ),
          service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria).toSet(),
      )
    }
  }

  @Nested
  inner class SitesToNotifyObservationNotScheduledFirstNotification {
    private val criteria = NotificationCriteria.ObservationNotScheduledFirstNotification

    @BeforeEach
    fun setUp() {
      switchToUser(insertUser(type = UserType.System))
    }

    @Test
    fun `returns site with substratum plantings planted earlier than 6 weeks and no completed observations`() {
      helper.insertPlantedSite(plantingCreatedTime = Instant.EPOCH.minus(7 * 6, ChronoUnit.DAYS))

      assertEquals(
          listOf(inserted.plantingSiteId),
          service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria),
      )
    }

    @Test
    fun `returns only eligible sites for first notification`() {
      // Site with an observation completed more recently than eight weeks
      helper.insertPlantedSite()
      insertObservation(completedTime = Instant.EPOCH)

      // Site with an observation completed earlier than eight weeks but with another observation
      // already scheduled
      helper.insertPlantedSite()
      insertObservation(state = ObservationState.Upcoming)
      insertObservation(completedTime = Instant.EPOCH.minus(8 * 7, ChronoUnit.DAYS))

      // Site where the notification was already sent
      helper.insertPlantedSite()
      insertPlantingSiteNotification(type = NotificationType.ObservationNotScheduledSupport)
      insertObservation(completedTime = Instant.EPOCH.minus(8 * 7, ChronoUnit.DAYS))

      // Eligible site with an observation completed earlier than eight weeks
      val eligibleSiteId = helper.insertPlantedSite()
      insertObservation(completedTime = Instant.EPOCH.minus(8 * 7, ChronoUnit.DAYS))

      assertEquals(
          setOf(eligibleSiteId),
          service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria).toSet(),
          "Eligible sites",
      )
    }

    @Test
    fun `returns sites with observations completed earlier than eight weeks or have substratum plantings`() {
      insertFacility(type = FacilityType.Nursery)
      insertSpecies()

      val plantingSiteIdWithCompletedObservation = helper.insertPlantedSite()

      insertObservation(completedTime = Instant.EPOCH.minus(8 * 7, ChronoUnit.DAYS))

      val anotherPlantingSiteIdWithCompletedObservation = helper.insertPlantedSite()

      insertObservation(completedTime = Instant.EPOCH.minus(8 * 7, ChronoUnit.DAYS))

      // planting site with a more recent completion
      helper.insertPlantedSite()

      insertObservation(completedTime = Instant.EPOCH)

      val plantingSiteIdWithPlantings =
          helper.insertPlantedSite(
              plantingCreatedTime = Instant.EPOCH.minus(6 * 7, ChronoUnit.DAYS)
          )

      assertSetEquals(
          setOf(
              plantingSiteIdWithCompletedObservation,
              anotherPlantingSiteIdWithCompletedObservation,
              plantingSiteIdWithPlantings,
          ),
          service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria).toSet(),
      )
    }
  }

  @Nested
  inner class SitesToNotifyObservationNotScheduledSecondNotification {
    private val criteria = NotificationCriteria.ObservationNotScheduledSecondNotification

    @BeforeEach
    fun setUp() {
      switchToUser(insertUser(type = UserType.System))
    }

    @Test
    fun `returns site with substratum plantings planted earlier than 14 weeks and no completed observations`() {
      helper.insertPlantedSite(plantingCreatedTime = Instant.EPOCH.minus(7 * 14, ChronoUnit.DAYS))
      insertPlantingSiteNotification(type = NotificationType.ObservationNotScheduledSupport)

      assertEquals(
          listOf(inserted.plantingSiteId),
          service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria),
      )
    }

    @Test
    fun `returns only eligible sites for second notification`() {
      // Site did not have the first ObservationNotScheduledSupport notification sent
      helper.insertPlantedSite(plantingCreatedTime = Instant.EPOCH.minus(7 * 14, ChronoUnit.DAYS))

      // Site with an observation completed more recently than sixteen weeks
      helper.insertPlantedSite()
      insertPlantingSiteNotification(type = NotificationType.ObservationNotScheduledSupport)
      insertObservation(completedTime = Instant.EPOCH)

      // Site with an observation completed earlier than sixteen weeks but with another observation
      // already scheduled
      helper.insertPlantedSite()
      insertPlantingSiteNotification(type = NotificationType.ObservationNotScheduledSupport)
      insertObservation(state = ObservationState.Upcoming)
      insertObservation(completedTime = Instant.EPOCH.minus(16 * 7, ChronoUnit.DAYS))

      // Site where the second notification was already sent
      helper.insertPlantedSite()
      insertPlantingSiteNotification(
          type = NotificationType.ObservationNotScheduledSupport,
          number = 2,
      )
      insertObservation(completedTime = Instant.EPOCH.minus(16 * 7, ChronoUnit.DAYS))

      // Eligible site with the first notification sent and an old completed observation
      val eligibleSiteId = helper.insertPlantedSite()
      insertPlantingSiteNotification(type = NotificationType.ObservationNotScheduledSupport)
      insertObservation(completedTime = Instant.EPOCH.minus(16 * 7, ChronoUnit.DAYS))

      assertEquals(
          setOf(eligibleSiteId),
          service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria).toSet(),
          "Eligible sites",
      )
    }

    @Test
    fun `returns sites with observations completed earlier than sixteen weeks or have substratum plantings`() {
      val plantingSiteIdWithCompletedObservation = helper.insertPlantedSite()
      insertPlantingSiteNotification(type = NotificationType.ObservationNotScheduledSupport)

      insertObservation(completedTime = Instant.EPOCH.minus(16 * 7, ChronoUnit.DAYS))

      val anotherPlantingSiteIdWithCompletedObservation = helper.insertPlantedSite()
      insertPlantingSiteNotification(type = NotificationType.ObservationNotScheduledSupport)

      insertObservation(completedTime = Instant.EPOCH.minus(16 * 7, ChronoUnit.DAYS))

      // planting site with a more recent completion
      helper.insertPlantedSite()
      insertPlantingSiteNotification(type = NotificationType.ObservationNotScheduledSupport)

      insertObservation(completedTime = Instant.EPOCH)

      val plantingSiteIdWithPlantings =
          helper.insertPlantedSite(
              plantingCreatedTime = Instant.EPOCH.minus(16 * 7, ChronoUnit.DAYS)
          )
      insertPlantingSiteNotification(type = NotificationType.ObservationNotScheduledSupport)

      assertSetEquals(
          setOf(
              plantingSiteIdWithCompletedObservation,
              anotherPlantingSiteIdWithCompletedObservation,
              plantingSiteIdWithPlantings,
          ),
          service.fetchNonNotifiedSitesToNotifySchedulingObservations(criteria).toSet(),
      )
    }
  }

  @Nested
  inner class ReplaceMonitoringPlot {
    private lateinit var observationId: ObservationId

    @BeforeEach
    fun setUp() {
      helper.insertPlantedSite(width = 2, height = 7, substratumCompletedTime = Instant.EPOCH)
      observationId = insertObservation()
      insertObservationRequestedSubstratum()
    }

    @Test
    fun `marks temporary plot as unavailable and clears its permanent index if duration is long-term`() {
      val plotId1 = insertPermanentPlot(1)
      insertPermanentPlot(2)
      insertPermanentPlot(3)
      insertObservationPlot(monitoringPlotId = plotId1)

      service.replaceMonitoringPlot(
          observationId,
          plotId1,
          "Meteor strike",
          ReplacementDuration.LongTerm,
      )

      val plots = monitoringPlotsDao.findAll().associateBy { it.id!! }

      assertNull(plots[plotId1]!!.permanentIndex, "Permanent index of plot that was replaced")

      assertFalse(plots[plotId1]!!.isAvailable!!, "Replaced plot is available")

      plots.values
          .filter { it.id != plotId1 }
          .forEach { plot -> assertTrue(plot.isAvailable!!, "Plot ${plot.id} is available") }
    }

    @Test
    fun `does not mark temporary plot as unavailable if duration is temporary`() {
      val monitoringPlotId = insertMonitoringPlot()
      insertObservationPlot()

      service.replaceMonitoringPlot(
          observationId,
          monitoringPlotId,
          "Mudslide",
          ReplacementDuration.Temporary,
      )

      assertTrue(
          monitoringPlotsDao.fetchOneById(monitoringPlotId)!!.isAvailable!!,
          "Plot is available",
      )
    }

    @Test
    fun `can use previously-created plot as replacement`() {
      insertSubstratum(width = 2, height = 1, plantingCompletedTime = Instant.EPOCH)
      val monitoringPlotId = insertMonitoringPlot(x = 0)
      insertObservationPlot()
      val otherPlotId = insertMonitoringPlot(x = 1)

      val result =
          service.replaceMonitoringPlot(
              observationId,
              monitoringPlotId,
              "Mudslide",
              ReplacementDuration.Temporary,
          )

      assertEquals(ReplacementResult(setOf(otherPlotId), setOf(monitoringPlotId)), result)

      assertEquals(
          listOf(otherPlotId),
          observationPlotsDao.findAll().map { it.monitoringPlotId },
          "Observation should only have replacement plot",
      )
    }

    @EnumSource(names = ["InProgress", "Overdue"])
    @ParameterizedTest
    fun `completes observation if no replacement is available for its last incomplete plot`(
        state: ObservationState
    ) {
      observationsDao.update(observationsDao.fetchOneById(observationId)!!.copy(stateId = state))
      insertSubstratum(width = 2, height = 1, plantingCompletedTime = Instant.EPOCH)
      insertMonitoringPlot(x = 0)
      insertObservationPlot(completedBy = user.userId)
      val monitoringPlotId = insertMonitoringPlot(x = 1)
      insertObservationPlot()

      val result =
          service.replaceMonitoringPlot(
              observationId,
              monitoringPlotId,
              "Mudslide",
              ReplacementDuration.Temporary,
          )

      assertEquals(
          ReplacementResult(emptySet(), setOf(monitoringPlotId), isObservationCompleted = true),
          result,
      )
      assertEquals(
          ObservationState.Completed,
          observationsDao.fetchOneById(observationId)!!.stateId,
          "Observation state",
      )
      eventPublisher.assertEventPublished(ObservationCompletedEvent(observationId))
    }

    @Test
    fun `deletes observation if no replacement is available for its only plot`() {
      insertSubstratum(width = 2, height = 1, plantingCompletedTime = Instant.EPOCH)
      val monitoringPlotId = insertMonitoringPlot(x = 0)
      insertObservationPlot()
      insertMonitoringPlot(x = 1, isAvailable = false)

      val result =
          service.replaceMonitoringPlot(
              observationId,
              monitoringPlotId,
              "Mudslide",
              ReplacementDuration.Temporary,
          )

      assertEquals(
          ReplacementResult(emptySet(), setOf(monitoringPlotId), isObservationDeleted = true),
          result,
      )

      assertTableEmpty(OBSERVATION_PLOTS, "Observation should not have any plots")
      assertTableEmpty(OBSERVATIONS, "Observation should have been deleted")
      assertTrue(
          monitoringPlotsDao.fetchOneById(monitoringPlotId)!!.isAvailable!!,
          "Plot replaced temporarily should still be available",
      )
    }

    @Test
    fun `does not delete upcoming observation if no replacement is available for its only plot`() {
      val upcomingObservationId = insertObservation(state = ObservationState.Upcoming)
      insertSubstratum(width = 2, height = 1, plantingCompletedTime = Instant.EPOCH)
      insertObservationRequestedSubstratum()
      val monitoringPlotId = insertMonitoringPlot(x = 0)
      insertObservationPlot()
      insertMonitoringPlot(x = 1, isAvailable = false)

      val result =
          service.replaceMonitoringPlot(
              upcomingObservationId,
              monitoringPlotId,
              "Mudslide",
              ReplacementDuration.LongTerm,
          )

      assertEquals(
          ReplacementResult(emptySet(), setOf(monitoringPlotId)),
          result,
          "Replacement result should not report the observation as deleted",
      )
      assertEquals(
          ObservationState.Upcoming,
          observationsDao.fetchOneById(upcomingObservationId)?.stateId,
          "Observation should still be upcoming so it can be given plots when it starts",
      )
    }

    @Test
    fun `creates new temporary plot if needed`() {
      insertSubstratum(width = 2, height = 1, plantingCompletedTime = Instant.EPOCH)
      val monitoringPlotId = insertMonitoringPlot(x = 0)
      insertObservationPlot()

      val result =
          service.replaceMonitoringPlot(
              observationId,
              monitoringPlotId,
              "Mudslide",
              ReplacementDuration.Temporary,
          )

      val plots = monitoringPlotsDao.findAll()

      assertEquals(2, plots.size, "Number of monitoring plots after replacement")

      val otherPlotId = plots.first { it.id != monitoringPlotId }.id!!

      assertEquals(ReplacementResult(setOf(otherPlotId), setOf(monitoringPlotId)), result)

      assertEquals(
          listOf(otherPlotId),
          observationPlotsDao.findAll().map { it.monitoringPlotId },
          "Observation should only have replacement plot",
      )
    }

    @Test
    fun `can reuse existing temporary plot as replacement permanent plot`() {
      insertStratum(plantNumPermanentPlots = 1, width = 2, height = 4)
      insertSubstratum(width = 2, height = 4)
      insertObservationRequestedSubstratum()
      val plotId1 = insertPermanentPlot(1, isPermanent = true)
      val plotId2 = insertPermanentPlot(2)

      val result =
          service.replaceMonitoringPlot(
              observationId,
              plotId1,
              "why not",
              ReplacementDuration.LongTerm,
          )

      assertEquals(
          ReplacementResult(
              addedMonitoringPlotIds = setOf(plotId2),
              removedMonitoringPlotIds = setOf(plotId1),
          ),
          result,
      )

      val plot1Row = monitoringPlotsDao.fetchOneById(plotId1)!!

      assertNull(plot1Row.permanentIndex, "Plot $plotId1 index")
      assertFalse(plot1Row.isAvailable!!, "Plot $plotId1 available")

      assertEquals(
          1,
          monitoringPlotsDao.fetchOneById(plotId2)!!.permanentIndex,
          "Should have moved second permanent plot to first place",
      )
    }

    @Test
    fun `does not choose a temporary plot in the same observation as a long-term permanent replacement`() {
      insertStratum(plantNumPermanentPlots = 1, width = 2, height = 4)
      insertSubstratum(width = 2, height = 4)
      insertObservationRequestedSubstratum()
      val plotId1 = insertPermanentPlot(1, isPermanent = true)
      val plotId2 = insertPermanentPlot(2)
      insertObservationPlot(monitoringPlotId = plotId2, isPermanent = false)

      val result =
          service.replaceMonitoringPlot(
              observationId,
              plotId1,
              "why not",
              ReplacementDuration.LongTerm,
          )

      assertSetEquals(setOf(plotId1), result.removedMonitoringPlotIds, "Removed plot IDs")
      assertEquals(1, result.addedMonitoringPlotIds.size, "Number of plot IDs added")

      val replacementId = result.addedMonitoringPlotIds.first()
      assertNotEquals(plotId2, replacementId, "Should not reuse the in-observation temporary plot")

      val replacementPlotRow = monitoringPlotsDao.fetchOneById(replacementId)!!
      assertEquals(1, replacementPlotRow.permanentIndex, "Permanent index of replacement plot")

      val plot2Row = monitoringPlotsDao.fetchOneById(plotId2)!!
      assertEquals(2, plot2Row.permanentIndex, "Temporary plot's permanent index should not change")

      val observationPlots = observationPlotsDao.findAll().associateBy { it.monitoringPlotId }
      assertFalse(
          observationPlots[plotId2]!!.isPermanent!!,
          "Plot $plotId2 should still be non-permanent in the observation",
      )
      assertTrue(
          observationPlots[replacementId]!!.isPermanent!!,
          "Replacement plot should be permanent in the observation",
      )
    }

    @Test
    fun `removes permanent index if replacement plot is in an unrequested substratum`() {
      insertStratum(plantNumPermanentPlots = 1, width = 1, height = 2)
      insertSubstratum(width = 1, height = 1)
      insertObservationRequestedSubstratum()
      val plotId1 = insertPermanentPlot(1, isPermanent = true)

      insertSubstratum(y = 1, width = 1, height = 1)
      val plotId2 = insertPermanentPlot(2)

      val result =
          service.replaceMonitoringPlot(
              observationId,
              plotId1,
              "why not",
              ReplacementDuration.LongTerm,
          )

      assertEquals(
          ReplacementResult(
              addedMonitoringPlotIds = emptySet(),
              removedMonitoringPlotIds = setOf(plotId1),
              isObservationDeleted = true,
          ),
          result,
      )

      assertEquals(
          1,
          monitoringPlotsDao.fetchOneById(plotId2)!!.permanentIndex,
          "Should have moved second permanent plot to first place",
      )
      assertNotEquals(
          1,
          monitoringPlotsDao.fetchOneById(plotId1)!!.permanentIndex,
          "Plot $plotId1 index",
      )
    }

    @Test
    fun `does not include newly-created plot in observation if it is in an unrequested substratum`() {
      insertStratum(plantNumPermanentPlots = 2, width = 1, height = 2)
      insertSubstratum(width = 1, height = 1)
      insertObservationRequestedSubstratum()
      val plotId1 = insertPermanentPlot(1, isPermanent = true)
      val plotId2 = insertPermanentPlot(2, isPermanent = true)

      insertSubstratum(y = 1, width = 1, height = 1)

      val result =
          service.replaceMonitoringPlot(
              observationId,
              plotId1,
              "why not",
              ReplacementDuration.LongTerm,
          )

      assertEquals(
          ReplacementResult(
              addedMonitoringPlotIds = emptySet(),
              removedMonitoringPlotIds = setOf(plotId1),
          ),
          result,
      )

      assertEquals(1, observationPlotsDao.findAll().size, "Number of plots in observation")
      assertEquals(
          2,
          monitoringPlotsDao.fetchOneById(plotId2)!!.permanentIndex,
          "Plot $plotId2 index should not have changed",
      )
    }

    @Test
    fun `creates a new plot to replace permanent plot if duration is long-term`() {
      val plotId1 = insertPermanentPlot(1, isPermanent = true)

      val result =
          service.replaceMonitoringPlot(
              observationId,
              plotId1,
              "why not",
              ReplacementDuration.LongTerm,
          )

      assertSetEquals(setOf(plotId1), result.removedMonitoringPlotIds, "Removed plot IDs")
      assertEquals(1, result.addedMonitoringPlotIds.size, "Number of plot IDs added")

      val plots = monitoringPlotsDao.findAll().associateBy { it.id!! }

      assertNull(plots[plotId1]!!.permanentIndex, "Permanent index of plot that was replaced")

      assertEquals(
          1,
          plots.values.count { it.permanentIndex == 1 },
          "Number of plots with permanent index 1",
      )

      assertFalse(plots[plotId1]!!.isAvailable!!, "Replaced plot is available")

      plots.values
          .filter { it.id != plotId1 }
          .forEach { plot -> assertTrue(plot.isAvailable!!, "Plot ${plot.id} is available") }
    }

    @Test
    fun `assigns temporary replacement for permanent plot if duration is temporary`() {
      observationsDao.update(
          observationsDao
              .fetchOneById(inserted.observationId)!!
              .copy(completedTime = Instant.EPOCH, stateId = ObservationState.Completed)
      )

      val newObservationId = insertObservation()
      insertObservationRequestedSubstratum()

      val plotId1 = insertPermanentPlot(1, isPermanent = true)

      val result =
          service.replaceMonitoringPlot(
              newObservationId,
              plotId1,
              "forest fire",
              ReplacementDuration.Temporary,
          )

      assertSetEquals(setOf(plotId1), result.removedMonitoringPlotIds, "Removed plot IDs")
      assertEquals(1, result.addedMonitoringPlotIds.size, "Number of replacement plot IDs added")

      val plotId1Row = monitoringPlotsDao.fetchOneById(plotId1)!!
      assertEquals(true, plotId1Row.isAvailable, "Original permanent plot should remain available")
      assertEquals(1, plotId1Row.permanentIndex, "Permanent index should be unchanged")

      val replacementId = result.addedMonitoringPlotIds.first()
      assertNull(
          monitoringPlotsDao.fetchOneById(replacementId)!!.permanentIndex,
          "Replacement plot should not have a permanent index",
      )

      val allObsPlots = observationPlotsDao.findAll().associateBy { it.monitoringPlotId }
      assertFalse(plotId1 in allObsPlots, "Original plot should not be in observation")
      assertFalse(
          allObsPlots[replacementId]!!.isPermanent!!,
          "Replacement observation plot should not be marked as permanent",
      )
    }

    @Test
    fun `publishes event`() {
      val monitoringPlotId = insertMonitoringPlot()
      insertObservationPlot()

      service.replaceMonitoringPlot(
          observationId,
          monitoringPlotId,
          "justification",
          ReplacementDuration.Temporary,
      )

      // Default values from insertObservation()
      val observation =
          ExistingObservationModel(
              endDate = LocalDate.of(2023, 1, 31),
              id = observationId,
              isAdHoc = false,
              observationType = ObservationType.Monitoring,
              plantingSiteHistoryId = inserted.plantingSiteHistoryId,
              plantingSiteId = inserted.plantingSiteId,
              requestedSubstratumIds = setOf(inserted.substratumId),
              startDate = LocalDate.of(2023, 1, 1),
              state = ObservationState.InProgress,
          )

      eventPublisher.assertEventPublished(
          ObservationPlotReplacedEvent(
              duration = ReplacementDuration.Temporary,
              justification = "justification",
              observation = observation,
              monitoringPlotId = monitoringPlotId,
          )
      )
    }

    @Test
    fun `throws exception if plot is already completed`() {
      val monitoringPlotId = insertMonitoringPlot()
      insertObservationPlot(
          claimedBy = user.userId,
          claimedTime = Instant.EPOCH,
          completedBy = user.userId,
          completedTime = Instant.EPOCH,
      )

      assertThrows<PlotAlreadyCompletedException> {
        service.replaceMonitoringPlot(
            observationId,
            monitoringPlotId,
            "justification",
            ReplacementDuration.LongTerm,
        )
      }
    }

    @Test
    fun `throws exception if monitoring plot not in observation`() {
      val otherPlotId = insertMonitoringPlot()

      assertThrows<PlotNotInObservationException> {
        service.replaceMonitoringPlot(
            observationId,
            otherPlotId,
            "justification",
            ReplacementDuration.LongTerm,
        )
      }
    }

    @Test
    fun `throws exception if plot size is different from the size of newly-created plots`() {
      val monitoringPlotId = insertMonitoringPlot(sizeMeters = MONITORING_PLOT_SIZE_INT - 1)
      insertObservationPlot()

      assertThrows<PlotSizeNotReplaceableException> {
        service.replaceMonitoringPlot(
            observationId,
            monitoringPlotId,
            "justification",
            ReplacementDuration.LongTerm,
        )
      }
    }

    @Test
    fun `throws illegal state exception if replacing ad-hoc observation plot`() {
      val observationId = insertObservation(isAdHoc = true)
      val monitoringPlotId = insertMonitoringPlot()

      assertThrows<IllegalStateException> {
        service.replaceMonitoringPlot(
            observationId,
            monitoringPlotId,
            "justification",
            ReplacementDuration.LongTerm,
        )
      }
    }

    @Test
    fun `throws access denied exception if no permission to replace plot`() {
      val monitoringPlotId = insertMonitoringPlot()
      insertObservationPlot()

      insertOrganizationUser(role = Role.Manager)

      assertThrows<AccessDeniedException> {
        service.replaceMonitoringPlot(
            observationId,
            monitoringPlotId,
            "justification",
            ReplacementDuration.LongTerm,
        )
      }
    }
  }

  @Nested
  inner class BackfillObservationResults {
    @BeforeEach
    fun setUp() {
      insertUserGlobalRole(role = GlobalRole.SuperAdmin)
    }

    @Test
    fun `processes observations with at least one completed plot in completed-time then id order`() {
      // Two Completed observations sharing completion time — id is the tie-breaker.
      val completedFirstId =
          insertObservation(
              plantingSiteId = plantingSiteId,
              state = ObservationState.Completed,
              completedTime = Instant.ofEpochSecond(100),
          )
      insertMonitoringPlot()
      insertObservationPlot(completedTime = Instant.ofEpochSecond(100))

      val completedSecondId =
          insertObservation(
              plantingSiteId = plantingSiteId,
              state = ObservationState.Completed,
              completedTime = Instant.ofEpochSecond(100),
          )
      insertMonitoringPlot()
      insertObservationPlot(completedTime = Instant.ofEpochSecond(100))

      // Abandoned observation with a completed plot, later completion time.
      val abandonedId =
          insertObservation(
              plantingSiteId = plantingSiteId,
              state = ObservationState.Abandoned,
              completedTime = Instant.ofEpochSecond(200),
          )
      insertMonitoringPlot()
      insertObservationPlot(completedTime = Instant.ofEpochSecond(200))

      // Two InProgress observations with a completed plot each — null completed_time, so id is
      // the tie-breaker and both sort after the rows with non-null completed_time.
      val inProgressFirstId =
          insertObservation(plantingSiteId = plantingSiteId, state = ObservationState.InProgress)
      insertMonitoringPlot()
      insertObservationPlot(completedTime = Instant.ofEpochSecond(300))
      insertMonitoringPlot()
      insertObservationPlot()

      val inProgressSecondId =
          insertObservation(plantingSiteId = plantingSiteId, state = ObservationState.InProgress)
      insertMonitoringPlot()
      insertObservationPlot(completedTime = Instant.ofEpochSecond(400))

      // InProgress observation with only an unclaimed plot — skipped.
      insertObservation(plantingSiteId = plantingSiteId, state = ObservationState.InProgress)
      insertMonitoringPlot()
      insertObservationPlot()

      // Upcoming observation with no plots — skipped.
      insertObservation(plantingSiteId = plantingSiteId, state = ObservationState.Upcoming)

      val spyStore = spyk(observationStore)
      every { spyStore.populateObservationResults(any()) } answers { /* tracked via verify */ }

      val spyService =
          ObservationService(
              biomassStore,
              clock,
              dslContext,
              entityLocker,
              eventPublisher,
              fileService,
              monitoringPlotsDao,
              muxService,
              observationMediaFilesDao,
              observationPlotStore,
              observationResultsInvalidator,
              spyStore,
              PlantingSiteNotificationStore(clock, dslContext),
              plantingSiteStore,
              parentFetcher,
              eventPublisher,
              SystemUser(usersDao),
              thumbnailService,
          )

      val count = spyService.backfillObservationResults()

      assertEquals(5, count, "Number of observations processed")

      // Order by completed_time asc nulls last, then id asc:
      // (100, completedFirstId) → (100, completedSecondId) → (200, abandonedId) →
      // (null, inProgressFirstId) → (null, inProgressSecondId).
      verifyOrder {
        spyStore.populateObservationResults(completedFirstId)
        spyStore.populateObservationResults(completedSecondId)
        spyStore.populateObservationResults(abandonedId)
        spyStore.populateObservationResults(inProgressFirstId)
        spyStore.populateObservationResults(inProgressSecondId)
      }

      confirmVerified(spyStore)
    }
  }

  @Nested
  inner class CompletePlot {
    @BeforeEach
    fun setUp() {
      insertStratum()
      insertSubstratum()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `completes baseline plots with biomass details`(includeSpecies: Boolean) {
      val (observationId, plotIds) = insertObservationWithPlots(ObservationType.BaselineSurvey)
      val plotId = plotIds.single()
      val siteResultsBefore = dslContext.fetch(OBSERVATION_SITE_RESULTS)
      val details =
          biomassDetails().let {
            if (includeSpecies) it else it.copy(species = emptySet(), trees = emptyList())
          }

      service.completePlot(
          observationId = observationId,
          monitoringPlotId = plotId,
          biomassDetails = details,
          conditions = emptySet(),
          notes = null,
          observedTime = clock.instant,
      )

      assertTableEquals(
          ObservationBiomassDetailsRecord(
              observationId = observationId,
              monitoringPlotId = plotId,
              forestTypeId = BiomassForestType.Terrestrial,
              herbaceousCoverPercent = 0,
              smallTreesCountLow = 0,
              smallTreesCountHigh = 0,
              soilAssessment = "Soil",
              nextTreeNumber = if (includeSpecies) 2 else 1,
          )
      )
      assertEquals(if (includeSpecies) 1 else 0, recordedTreesDao.count(), "Recorded trees")
      assertEquals(
          ObservationPlotStatus.Completed,
          observationPlotsDao
              .fetchByObservationPlotId(ObservationPlotId(observationId, plotId))
              .single()
              .statusId,
          "Plot status",
      )
      assertTableEmpty(RECORDED_PLANTS)
      eventPublisher.assertEventPublished(ObservationCompletedEvent(observationId))
      assertTableEquals(
          ObservationPlotResultsRecord(
              monitoringPlotHistoryId = inserted.monitoringPlotHistoryId,
              monitoringPlotId = plotId,
              needsRecalculation = true,
              observationId = observationId,
              permanentLive = 0,
              totalDead = 0,
              totalExisting = 0,
              totalLive = 0,
          )
      )
      assertTableEquals(
          ObservationStratumResultsRecord(
              needsRecalculation = true,
              observationId = observationId,
              permanentLive = 0,
              stratumHistoryId = inserted.stratumHistoryId,
              stratumId = inserted.stratumId,
              totalDead = 0,
              totalExisting = 0,
              totalLive = 0,
          )
      )
      assertTableEquals(OBSERVATION_SITE_RESULTS, siteResultsBefore)
    }

    @Test
    fun `rejects baseline plots without biomass details`() {
      val (observationId, plotIds) = insertObservationWithPlots(ObservationType.BaselineSurvey)

      assertThrows<IllegalArgumentException> {
        service.completePlot(
            observationId = observationId,
            monitoringPlotId = plotIds.single(),
            conditions = emptySet(),
            notes = null,
            observedTime = clock.instant,
        )
      }

      assertTableEmpty(OBSERVATION_BIOMASS_DETAILS)
      eventPublisher.assertEventNotPublished<ObservationCompletedEvent>()
    }

    @ParameterizedTest
    @EnumSource(ObservationType::class, names = ["Monitoring"], mode = EnumSource.Mode.EXCLUDE)
    fun `rejects plants for non-monitoring plots with biomass details`(type: ObservationType) {
      val (observationId, plotIds) = insertObservationWithPlots(type)

      assertThrows<IllegalArgumentException> {
        service.completePlot(
            observationId = observationId,
            monitoringPlotId = plotIds.single(),
            biomassDetails = biomassDetails(),
            conditions = emptySet(),
            notes = null,
            observedTime = clock.instant,
            plants =
                listOf(
                    newRecordedPlant(
                        certainty = Other,
                        gpsCoordinates = point(1),
                        speciesName = "Other",
                        status = RecordedPlantStatus.Live,
                        treeNumber = 1,
                    )
                ),
        )
      }

      assertTableEmpty(OBSERVATION_BIOMASS_DETAILS)
      assertTableEmpty(RECORDED_PLANTS)
      eventPublisher.assertEventNotPublished<ObservationCompletedEvent>()
    }

    @Test
    fun `completes biomass plots with shared species and deferred totals`() {
      val (observationId, plotIds) =
          insertObservationWithPlots(ObservationType.BiomassMeasurements, plotCount = 2)
      val details = biomassDetails()

      plotIds.forEach { plotId ->
        service.completePlot(
            observationId = observationId,
            monitoringPlotId = plotId,
            biomassDetails = details,
            conditions = emptySet(),
            notes = null,
            observedTime = clock.instant(),
        )
      }

      val speciesId = dslContext.fetchSingle(OBSERVATION_BIOMASS_SPECIES).id
      val recordedTrees = dslContext.fetch(RECORDED_TREES)

      assertEquals(
          plotIds.sorted(),
          recordedTrees.map { it.monitoringPlotId }.sorted(),
          "Monitoring plot IDs",
      )
      assertEquals(
          listOf(speciesId, speciesId),
          recordedTrees.map { it.biomassSpeciesId },
          "Biomass species IDs",
      )
      assertEquals(
          setOf(ObservationPlotStatus.Completed),
          dslContext
              .fetch(OBSERVATION_PLOTS)
              .filter { it.observationId == observationId }
              .map { it.statusId }
              .toSet(),
          "Plot statuses",
      )
      eventPublisher.assertEventPublished(ObservationCompletedEvent(observationId))
      assertTrue(
          dslContext.fetchSingle(OBSERVATION_SITE_RESULTS).needsRecalculation!!,
          "Site pending after biomass submission",
      )
      assertTableEmpty(OBSERVED_PLOT_SPECIES_TOTALS)
      assertTableEmpty(OBSERVATION_DEPENDENT_SUBSTRATA)

      val recalculator =
          ObservationResultsRecalculator(
                  LockService(dslContext),
                  observationResultsInvalidator,
                  ObservationRecalculationStore(dslContext),
                  systemUser,
                  transactionManager,
              )
              .apply { siteTransactionPropagation = TransactionDefinition.PROPAGATION_REQUIRED }
      assertTrue(recalculator.recalculateSite(plantingSiteId), "Biomass recalculation succeeded")

      assertTableEquals(
          ObservationSiteResultsRecord(
              needsRecalculation = false,
              observationId = observationId,
              permanentLive = 0,
              plantingSiteHistoryId = inserted.plantingSiteHistoryId,
              plantingSiteId = plantingSiteId,
              totalDead = 0,
              totalExisting = 0,
              totalLive = 2,
          ),
          message = "Submitted biomass counts",
      )
      assertTableEquals(
          ObservedSiteSpeciesTotalsRecord(
              biomassSpeciesId = speciesId,
              certaintyId = Other,
              observationId = observationId,
              permanentLive = 0,
              plantingSiteHistoryId = inserted.plantingSiteHistoryId,
              plantingSiteId = plantingSiteId,
              speciesName = "Shared species",
              totalDead = 0,
              totalExisting = 0,
              totalLive = 2,
          ),
          message = "Shared species counted once across both plots",
      )
    }

    @Test
    fun `records plants for monitoring plots`() {
      val (observationId, plotIds) = insertObservationWithPlots(ObservationType.Monitoring)
      val speciesId = insertSpecies()
      val plants =
          listOf(
              newRecordedPlant(
                  certainty = Known,
                  gpsCoordinates = point(1),
                  speciesId = speciesId,
                  status = RecordedPlantStatus.Live,
                  treeNumber = 1,
              )
          )

      service.completePlot(
          observationId = observationId,
          monitoringPlotId = plotIds.single(),
          conditions = emptySet(),
          notes = null,
          observedTime = clock.instant(),
          plants = plants,
      )

      assertTableEquals(
          RecordedPlantsRecord(
              certaintyId = Known,
              gpsCoordinates = point(1),
              monitoringPlotId = plotIds.single(),
              observationId = observationId,
              speciesId = speciesId,
              statusId = RecordedPlantStatus.Live,
          ),
      )
      assertTableEmpty(OBSERVATION_BIOMASS_DETAILS)
    }

    @Test
    fun `rejects data that does not match the observation type`() {
      val (biomassObservationId, biomassPlotIds) =
          insertObservationWithPlots(ObservationType.BiomassMeasurements)
      val (monitoringObservationId, monitoringPlotIds) =
          insertObservationWithPlots(ObservationType.Monitoring, xOffset = 2)
      val biomassPlotId = biomassPlotIds.single()
      val monitoringPlotId = monitoringPlotIds.single()
      val plants =
          listOf(
              newRecordedPlant(
                  certainty = Other,
                  gpsCoordinates = point(1),
                  speciesName = "Other",
                  status = RecordedPlantStatus.Live,
                  treeNumber = 1,
              )
          )

      val missingBiomassDetailsException =
          assertThrows<IllegalArgumentException> {
            service.completePlot(
                observationId = biomassObservationId,
                monitoringPlotId = biomassPlotId,
                conditions = emptySet(),
                notes = null,
                observedTime = clock.instant(),
            )
          }

      assertEquals(
          "Biomass observations must contain biomass details",
          missingBiomassDetailsException.message,
      )

      val plantsForBiomassException =
          assertThrows<IllegalArgumentException> {
            service.completePlot(
                observationId = biomassObservationId,
                monitoringPlotId = biomassPlotId,
                biomassDetails = biomassDetails(),
                conditions = emptySet(),
                notes = null,
                observedTime = clock.instant(),
                plants = plants,
            )
          }

      assertEquals(
          "Only Monitoring observations may contain recorded plants",
          plantsForBiomassException.message,
      )

      val biomassForMonitoringException =
          assertThrows<IllegalArgumentException> {
            service.completePlot(
                observationId = monitoringObservationId,
                monitoringPlotId = monitoringPlotId,
                biomassDetails = biomassDetails(),
                conditions = emptySet(),
                notes = null,
                observedTime = clock.instant(),
                plants = emptyList(),
            )
          }

      assertEquals(
          "Monitoring observations must not contain biomass details",
          biomassForMonitoringException.message,
      )

      val missingMonitoringPlantsException =
          assertThrows<IllegalArgumentException> {
            service.completePlot(
                observationId = monitoringObservationId,
                monitoringPlotId = monitoringPlotId,
                conditions = emptySet(),
                notes = null,
                observedTime = clock.instant(),
            )
          }

      assertEquals(
          "Monitoring observations must contain plants",
          missingMonitoringPlantsException.message,
      )
      assertTableEmpty(OBSERVATION_BIOMASS_DETAILS)
      assertTableEmpty(RECORDED_PLANTS)
    }

    @ParameterizedTest
    @EnumSource(ObservationPlotStatus::class, names = ["Completed", "NotObserved"])
    fun `rejects plots that are already completed`(status: ObservationPlotStatus) {
      val (observationId, plotIds) =
          insertObservationWithPlots(ObservationType.Monitoring, plotStatus = status)
      val plotId = plotIds.single()

      assertThrows<PlotAlreadyCompletedException> {
        service.completePlot(
            observationId = observationId,
            monitoringPlotId = plotId,
            conditions = emptySet(),
            notes = null,
            observedTime = clock.instant(),
            plants =
                listOf(
                    newRecordedPlant(
                        certainty = Other,
                        gpsCoordinates = point(1),
                        speciesName = "Other",
                        status = RecordedPlantStatus.Live,
                        treeNumber = 1,
                    )
                ),
        )
      }

      assertTableEmpty(RECORDED_PLANTS)
    }

    @Test
    fun `throws exception if observation is upcoming`() {
      val observationId = insertObservation(state = ObservationState.Upcoming)
      val plotId = insertMonitoringPlot()
      insertObservationPlot(
          claimedBy = user.userId,
          claimedTime = Instant.EPOCH,
          statusId = ObservationPlotStatus.Claimed,
      )

      assertThrows<ObservationNotStartedException> {
        service.completePlot(
            observationId = observationId,
            monitoringPlotId = plotId,
            conditions = emptySet(),
            notes = null,
            observedTime = clock.instant(),
            plants =
                listOf(
                    newRecordedPlant(
                        certainty = Other,
                        gpsCoordinates = point(1),
                        speciesName = "Other",
                        status = RecordedPlantStatus.Live,
                        treeNumber = 1,
                    )
                ),
        )
      }

      assertTableEmpty(RECORDED_PLANTS)
      assertEquals(
          ObservationPlotStatus.Claimed,
          observationPlotsDao.findAll().single().statusId,
          "Plot status",
      )
    }

    @Test
    fun `rejects plots that are not assigned to the observation`() {
      val (observationId) = insertObservationWithPlots(ObservationType.Monitoring)
      val plotId = insertMonitoringPlot(x = 2)

      assertThrows<PlotNotInObservationException> {
        service.completePlot(
            observationId = observationId,
            monitoringPlotId = plotId,
            conditions = emptySet(),
            notes = null,
            observedTime = clock.instant(),
            plants = emptyList(),
        )
      }
    }

    @Test
    fun `requires update permission`() {
      val (observationId, plotIds) = insertObservationWithPlots(ObservationType.Monitoring)
      deleteOrganizationUser()

      assertThrows<ObservationNotFoundException> {
        service.completePlot(
            observationId = observationId,
            monitoringPlotId = plotIds.single(),
            conditions = emptySet(),
            notes = null,
            observedTime = clock.instant(),
            plants = emptyList(),
        )
      }
    }

    private fun insertObservationWithPlots(
        observationType: ObservationType,
        plotCount: Int = 1,
        plotStatus: ObservationPlotStatus = ObservationPlotStatus.Claimed,
        xOffset: Int = 0,
    ): Pair<ObservationId, List<MonitoringPlotId>> {
      val observationId = insertObservation(observationType = observationType)
      val plotIds =
          List(plotCount) { index ->
            insertMonitoringPlot(x = xOffset + index * 2).also { plotId ->
              insertObservationPlot(
                  claimedBy = user.userId,
                  claimedTime = Instant.EPOCH,
                  monitoringPlotId = plotId,
                  observationId = observationId,
                  statusId = plotStatus,
              )
            }
          }

      return observationId to plotIds
    }

    private fun biomassDetails(): NewBiomassDetailsModel {
      val species =
          setOf(
              BiomassSpeciesModel(
                  isInvasive = false,
                  isThreatened = false,
                  scientificName = "Shared species",
              )
          )
      val trees =
          listOf(
              NewRecordedTreeModel(
                  id = null,
                  diameterAtBreastHeightCm = BigDecimal.ONE,
                  gpsCoordinates = null,
                  heightM = BigDecimal.ONE,
                  isDead = false,
                  pointOfMeasurementM = BigDecimal("1.3"),
                  speciesName = "Shared species",
                  stemNumber = 1,
                  treeGrowthForm = TreeGrowthForm.Tree,
                  treeNumber = 1,
              )
          )

      return NewBiomassDetailsModel(
          forestType = BiomassForestType.Terrestrial,
          herbaceousCoverPercent = 0,
          observationId = null,
          smallTreeCountRange = 0 to 0,
          soilAssessment = "Soil",
          species = species,
          plotId = null,
          trees = trees,
      )
    }
  }

  @Nested
  inner class CompleteAdHocObservation {
    @Test
    fun `rejects baseline surveys`() {
      assertThrows<IllegalArgumentException> {
        service.completeAdHocObservation(
            biomassDetails =
                NewBiomassDetailsModel(
                    description = "Baseline details",
                    forestType = BiomassForestType.Terrestrial,
                    herbaceousCoverPercent = 0,
                    observationId = null,
                    smallTreeCountRange = 0 to 0,
                    soilAssessment = "Soil assessment",
                    plotId = null,
                ),
            observedTime = clock.instant,
            observationType = ObservationType.BaselineSurvey,
            plantingSiteId = inserted.plantingSiteId,
            swCorner = point(1),
        )
      }

      assertTableEmpty(OBSERVATIONS)
      eventPublisher.assertEventNotPublished<ObservationCompletedEvent>()
    }

    @BeforeEach
    fun setUp() {
      insertOrganizationUser(role = Role.Contributor)
      insertStratum()
      insertSubstratum()
    }

    @Test
    fun `creates new completed observation, plot and plant rows for monitoring observations`() {
      val speciesId1 = insertSpecies()
      val speciesId2 = insertSpecies()

      val observedTime = Instant.ofEpochSecond(1)
      clock.instant = Instant.ofEpochSecond(123)

      val date = LocalDate.ofInstant(observedTime, TimeZones.UTC)
      val recordedPlants =
          listOf(
              newRecordedPlant(
                  certainty = Known,
                  gpsCoordinates = point(1),
                  speciesId = speciesId1,
                  status = RecordedPlantStatus.Live,
                  treeNumber = 1,
              ),
              newRecordedPlant(
                  certainty = Known,
                  gpsCoordinates = point(1),
                  speciesId = speciesId1,
                  status = RecordedPlantStatus.Live,
                  treeNumber = 2,
              ),
              newRecordedPlant(
                  certainty = Known,
                  gpsCoordinates = point(1),
                  speciesId = speciesId1,
                  status = RecordedPlantStatus.Dead,
                  treeNumber = 3,
              ),
              newRecordedPlant(
                  certainty = Known,
                  gpsCoordinates = point(1),
                  speciesId = speciesId1,
                  status = RecordedPlantStatus.Existing,
                  treeNumber = 4,
              ),
              newRecordedPlant(
                  certainty = Known,
                  gpsCoordinates = point(1),
                  speciesId = speciesId2,
                  status = RecordedPlantStatus.Existing,
                  treeNumber = 5,
              ),
              newRecordedPlant(
                  certainty = Other,
                  gpsCoordinates = point(1),
                  speciesName = "Other 1",
                  status = RecordedPlantStatus.Existing,
                  treeNumber = 6,
              ),
              newRecordedPlant(
                  certainty = Other,
                  gpsCoordinates = point(1),
                  speciesName = "Other 2",
                  status = RecordedPlantStatus.Dead,
                  treeNumber = 7,
              ),
              newRecordedPlant(
                  certainty = Unknown,
                  gpsCoordinates = point(1),
                  status = RecordedPlantStatus.Live,
                  treeNumber = 8,
              ),
          )

      val (observationId, plotId) =
          service.completeAdHocObservation(
              null,
              emptySet(),
              "Notes",
              observedTime,
              ObservationType.Monitoring,
              plantingSiteId,
              recordedPlants,
              point(1),
          )

      assertTableEquals(
          ObservationsRecord(
              completedTime = clock.instant,
              createdTime = clock.instant,
              endDate = date,
              id = observationId,
              isAdHoc = true,
              observationTypeId = ObservationType.Monitoring,
              plantingSiteId = plantingSiteId,
              plantingSiteHistoryId = inserted.plantingSiteHistoryId,
              startDate = date,
              stateId = ObservationState.Completed,
          ),
          "Observation table",
      )

      val plotBoundary = Turtle(point(1)).makePolygon { square(MONITORING_PLOT_SIZE_INT) }

      val actual = monitoringPlotsDao.fetchOneById(plotId)
      assertEquals(
          MonitoringPlotsRow(
              createdBy = user.userId,
              createdTime = clock.instant,
              id = plotId,
              isAdHoc = true,
              isAvailable = false,
              modifiedBy = user.userId,
              modifiedTime = clock.instant,
              organizationId = inserted.organizationId,
              plantingSiteId = plantingSiteId,
              plotNumber = 1,
              sizeMeters = MONITORING_PLOT_SIZE_INT,
              substratumId = inserted.substratumId,
          ),
          actual?.copy(boundary = null),
          "Ad-hoc plot row",
      )
      assertGeometryEquals(plotBoundary, actual?.boundary, "Ad-hoc plot boundary")

      val latestPlotHistoryId =
          monitoringPlotHistoriesDao.fetchByMonitoringPlotId(plotId).maxOf { it.id!! }

      assertEquals(
          ObservationPlotsRow(
              observationId = observationId,
              monitoringPlotId = plotId,
              claimedBy = user.userId,
              claimedTime = clock.instant,
              completedBy = user.userId,
              completedTime = clock.instant,
              createdBy = user.userId,
              createdTime = clock.instant,
              isPermanent = false,
              modifiedBy = user.userId,
              modifiedTime = clock.instant,
              observedTime = observedTime,
              notes = "Notes",
              statusId = ObservationPlotStatus.Completed,
              monitoringPlotHistoryId = latestPlotHistoryId,
          ),
          observationPlotsDao
              .fetchByObservationPlotId(ObservationPlotId(observationId, plotId))
              .single(),
          "Observation plot row",
      )

      val plotSpecies1Totals =
          ObservedPlotSpeciesTotalsRow(
              observationId = observationId,
              monitoringPlotId = plotId,
              speciesId = speciesId1,
              speciesName = null,
              certaintyId = Known,
              totalLive = 2,
              totalDead = 1,
              totalExisting = 1,
              permanentLive = 0,
              monitoringPlotHistoryId = latestPlotHistoryId,
          )
      val plotSpecies2Totals =
          ObservedPlotSpeciesTotalsRow(
              observationId = observationId,
              monitoringPlotId = plotId,
              speciesId = speciesId2,
              speciesName = null,
              certaintyId = Known,
              totalLive = 0,
              totalDead = 0,
              totalExisting = 1,
              permanentLive = 0,
              monitoringPlotHistoryId = latestPlotHistoryId,
          )
      val plotOther1Total =
          ObservedPlotSpeciesTotalsRow(
              observationId = observationId,
              monitoringPlotId = plotId,
              speciesId = null,
              speciesName = "Other 1",
              certaintyId = Other,
              totalLive = 0,
              totalDead = 0,
              totalExisting = 1,
              permanentLive = 0,
              monitoringPlotHistoryId = latestPlotHistoryId,
          )
      val plotOther2Total =
          ObservedPlotSpeciesTotalsRow(
              observationId = observationId,
              monitoringPlotId = plotId,
              speciesId = null,
              speciesName = "Other 2",
              certaintyId = Other,
              totalLive = 0,
              totalDead = 1,
              totalExisting = 0,
              permanentLive = 0,
              monitoringPlotHistoryId = latestPlotHistoryId,
          )
      val plotUnknownTotal =
          ObservedPlotSpeciesTotalsRow(
              observationId = observationId,
              monitoringPlotId = plotId,
              speciesId = null,
              speciesName = null,
              certaintyId = Unknown,
              totalLive = 1,
              totalDead = 0,
              totalExisting = 0,
              permanentLive = 0,
              monitoringPlotHistoryId = latestPlotHistoryId,
          )

      helper.assertTotals(
          setOf(
              plotSpecies1Totals,
              plotSpecies2Totals,
              plotOther1Total,
              plotOther2Total,
              plotUnknownTotal,
          ),
          "Totals after observation",
      )

      assertEquals(
          recordedPlants.size,
          dslContext.fetchCount(RECORDED_TREES),
          "Number of recorded trees",
      )

      eventPublisher.assertEventPublished(ObservationCompletedEvent(observationId))
    }

    @Test
    fun `creates new observation, plot and biomass details for monitoring observations`() {
      val model =
          NewBiomassDetailsModel(
              description = "Basic biomass details",
              forestType = BiomassForestType.Terrestrial,
              herbaceousCoverPercent = 0,
              observationId = null,
              smallTreeCountRange = 0 to 0,
              soilAssessment = "Basic soil assessment",
              soilType = SoilType.ClayLoam,
              plotId = null,
          )

      val observedTime = Instant.ofEpochSecond(1)
      clock.instant = Instant.ofEpochSecond(123)

      val date = LocalDate.ofInstant(observedTime, TimeZones.UTC)

      val (observationId, plotId) =
          service.completeAdHocObservation(
              biomassDetails = model,
              notes = "Notes",
              observedTime = observedTime,
              observationType = ObservationType.BiomassMeasurements,
              plantingSiteId = plantingSiteId,
              swCorner = point(1),
          )

      assertEquals(
          ObservationsRow(
              completedTime = clock.instant,
              createdTime = clock.instant,
              endDate = date,
              id = observationId,
              isAdHoc = true,
              observationTypeId = ObservationType.BiomassMeasurements,
              plantingSiteId = plantingSiteId,
              plantingSiteHistoryId = inserted.plantingSiteHistoryId,
              startDate = date,
              stateId = ObservationState.Completed,
          ),
          observationsDao.fetchOneById(observationId),
          "Observation row",
      )

      val plotBoundary = Turtle(point(1)).makePolygon { square(MONITORING_PLOT_SIZE_INT) }

      val actual = monitoringPlotsDao.fetchOneById(plotId)
      assertEquals(
          MonitoringPlotsRow(
              createdBy = user.userId,
              createdTime = clock.instant,
              id = plotId,
              isAdHoc = true,
              isAvailable = false,
              modifiedBy = user.userId,
              modifiedTime = clock.instant,
              organizationId = inserted.organizationId,
              plantingSiteId = plantingSiteId,
              plotNumber = 1,
              sizeMeters = MONITORING_PLOT_SIZE_INT,
              substratumId = inserted.substratumId,
          ),
          actual?.copy(boundary = null),
          "Ad-hoc plot row",
      )
      assertGeometryEquals(plotBoundary, actual?.boundary, "Ad-hoc plot boundary")

      val latestPlotHistoryId =
          monitoringPlotHistoriesDao.fetchByMonitoringPlotId(plotId).maxOf { it.id!! }

      assertTableEquals(
          ObservationPlotsRecord(
              observationId = observationId,
              monitoringPlotId = plotId,
              claimedBy = user.userId,
              claimedTime = clock.instant,
              completedBy = user.userId,
              completedTime = clock.instant,
              createdBy = user.userId,
              createdTime = clock.instant,
              isPermanent = false,
              modifiedBy = user.userId,
              modifiedTime = clock.instant,
              observedTime = observedTime,
              notes = "Notes",
              statusId = ObservationPlotStatus.Completed,
              monitoringPlotHistoryId = latestPlotHistoryId,
          ),
          "Observation plot record",
      )

      // Detailed biomass row and tables are covered by ObservationStoreTest
      assertTableEquals(
          ObservationBiomassDetailsRecord(
              observationId = observationId,
              monitoringPlotId = plotId,
              description = "Basic biomass details",
              forestTypeId = BiomassForestType.Terrestrial,
              herbaceousCoverPercent = 0,
              smallTreesCountLow = 0,
              smallTreesCountHigh = 0,
              soilAssessment = "Basic soil assessment",
              soilTypeId = SoilType.ClayLoam,
              nextTreeNumber = 1,
          ),
          "Biomass details table",
      )

      eventPublisher.assertEventPublished(ObservationCompletedEvent(observationId))
    }

    @Test
    fun `throws exception if no permission`() {
      deleteOrganizationUser()

      clock.instant = Instant.ofEpochSecond(500)

      assertThrows<EntityNotFoundException> {
        service.completeAdHocObservation(
            observedTime = clock.instant.minusSeconds(1),
            observationType = ObservationType.Monitoring,
            plantingSiteId = plantingSiteId,
            swCorner = point(1),
        )
      }
    }

    @Test
    fun `throws exception if planting site is not detailed`() {
      val simplePlantingSiteId = insertPlantingSite()

      assertThrows<PlantingSiteNotDetailedException> {
        service.completeAdHocObservation(
            observedTime = clock.instant.minusSeconds(1),
            observationType = ObservationType.Monitoring,
            plantingSiteId = simplePlantingSiteId,
            swCorner = point(1),
        )
      }
    }

    @Test
    fun `throws exception if no observed time is in the future outside of tolerance`() {
      assertThrows<IllegalArgumentException> {
        service.completeAdHocObservation(
            observedTime = clock.instant.plusSeconds(CLOCK_TOLERANCE_SECONDS + 1),
            observationType = ObservationType.BiomassMeasurements,
            plantingSiteId = plantingSiteId,
            swCorner = point(1),
        )
      }
    }

    @Test
    fun `throws exception if no biomass details was provided for Biomass measurements`() {
      assertThrows<IllegalArgumentException> {
        service.completeAdHocObservation(
            biomassDetails = null,
            observedTime = clock.instant,
            observationType = ObservationType.BiomassMeasurements,
            plantingSiteId = plantingSiteId,
            swCorner = point(1),
        )
      }
    }

    @Test
    fun `throws exception if plants were provided for Biomass measurements`() {
      val model =
          NewBiomassDetailsModel(
              description = "Basic biomass details",
              forestType = BiomassForestType.Terrestrial,
              herbaceousCoverPercent = 0,
              observationId = null,
              smallTreeCountRange = 0 to 0,
              soilAssessment = "Basic soil assessment",
              plotId = null,
          )

      assertThrows<IllegalArgumentException> {
        service.completeAdHocObservation(
            biomassDetails = model,
            observedTime = clock.instant,
            observationType = ObservationType.BiomassMeasurements,
            plantingSiteId = plantingSiteId,
            plants =
                setOf(
                    newRecordedPlant(
                        certainty = Other,
                        gpsCoordinates = point(1),
                        speciesName = "Other 1",
                        status = RecordedPlantStatus.Existing,
                        treeNumber = 1,
                    ),
                ),
            swCorner = point(1),
        )
      }
    }
  }

  @Nested
  inner class OnMonitoringSpeciesTotalsEditedEvent {
    @Test
    fun `publishes event with plant counts split out by status`() {
      val monitoringPlotId = MonitoringPlotId(123)
      val observationId = ObservationId(456)
      val speciesId = SpeciesId(789)

      service.on(
          MonitoringSpeciesTotalsEditedEvent(
              certainty = Known,
              changedFrom =
                  MonitoringSpeciesTotalsEditedEventValues(
                      totalDead = 1,
                      totalExisting = 2,
                      totalLive = 3,
                  ),
              changedTo =
                  MonitoringSpeciesTotalsEditedEventValues(
                      totalDead = 4,
                      totalExisting = 5,
                      totalLive = 6,
                  ),
              monitoringPlotId = monitoringPlotId,
              observationId = observationId,
              organizationId = organizationId,
              plantingSiteId = plantingSiteId,
              speciesId = speciesId,
              speciesName = null,
          )
      )

      eventPublisher.assertEventPublished(
          RateLimitedMonitoringSpeciesTotalsEditedEvent(
              changes =
                  listOf(
                      RateLimitedMonitoringSpeciesTotalsEditedEvent.PlotChange(
                          certainty = Known,
                          changedFrom = 1,
                          changedTo = 4,
                          monitoringPlotId = monitoringPlotId,
                          observationId = observationId,
                          speciesId = speciesId,
                          speciesName = null,
                          plantStatus = RecordedPlantStatus.Dead,
                      ),
                      RateLimitedMonitoringSpeciesTotalsEditedEvent.PlotChange(
                          certainty = Known,
                          changedFrom = 2,
                          changedTo = 5,
                          monitoringPlotId = monitoringPlotId,
                          observationId = observationId,
                          speciesId = speciesId,
                          speciesName = null,
                          plantStatus = RecordedPlantStatus.Existing,
                      ),
                      RateLimitedMonitoringSpeciesTotalsEditedEvent.PlotChange(
                          certainty = Known,
                          changedFrom = 3,
                          changedTo = 6,
                          monitoringPlotId = monitoringPlotId,
                          observationId = observationId,
                          speciesId = speciesId,
                          speciesName = null,
                          plantStatus = RecordedPlantStatus.Live,
                      ),
                  ),
              organizationId = organizationId,
              plantingSiteId = plantingSiteId,
          )
      )
    }

    @Test
    fun `does not publish notification event if edit was a no-op`() {
      val monitoringPlotId = MonitoringPlotId(123)
      val observationId = ObservationId(456)
      val speciesId = SpeciesId(789)

      service.on(
          MonitoringSpeciesTotalsEditedEvent(
              Known,
              MonitoringSpeciesTotalsEditedEventValues(
                  totalDead = 1,
                  totalExisting = 2,
                  totalLive = 3,
              ),
              MonitoringSpeciesTotalsEditedEventValues(
                  totalDead = 1,
                  totalExisting = 2,
                  totalLive = 3,
              ),
              monitoringPlotId,
              observationId,
              organizationId,
              plantingSiteId,
              speciesId,
              null,
          )
      )

      eventPublisher.assertEventNotPublished<RateLimitedMonitoringSpeciesTotalsEditedEvent>()
    }
  }

  @Nested
  inner class OnPlantingSiteMapEditedEvent {
    private val plantingSite: ExistingPlantingSiteModel by lazy {
      plantingSiteStore.fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Plot)
    }

    @Test
    fun `reassigns upcoming observation plots in edited stratum only`() {
      insertTwoStrata()
      val observationId = insertObservationWithPlots()
      val plotsBefore = fetchPlotIdsByStratum(observationId)
      val temporaryPlotId = fetchTemporaryPlotId(observationId, editedStratumId)
      val observationsBefore = dslContext.fetch(OBSERVATIONS)

      eventPublisher.clear()
      service.on(mapEditedEvent(editedStratumId))

      val plotsAfter = fetchPlotIdsByStratum(observationId)
      assertEquals(
          plotsBefore[otherStratumId],
          plotsAfter[otherStratumId],
          "Plots in other stratum should not change",
      )
      assertEquals(2, plotsAfter[editedStratumId]?.size, "Number of plots in edited stratum")
      assertNull(
          monitoringPlotsDao.fetchOneById(temporaryPlotId),
          "Old temporary plot should have been deleted",
      )
      assertTableEquals(observationsBefore, "Observations should not be modified")
      eventPublisher.assertEventPublished(
          ObservationPlotsReassignedEvent(
              observationId,
              ObservationType.Monitoring,
              inserted.plantingSiteId,
          )
      )
    }

    @Test
    fun `reassigns in-progress observation with no completed plots`() {
      insertTwoStrata()
      val observationId = insertObservationWithPlots(ObservationState.InProgress)
      val plotsBefore = fetchPlotIdsByStratum(observationId)
      val temporaryPlotId = fetchTemporaryPlotId(observationId, editedStratumId)

      // Claimed plots are replaced just like unclaimed ones.
      dslContext
          .update(OBSERVATION_PLOTS)
          .set(OBSERVATION_PLOTS.STATUS_ID, ObservationPlotStatus.Claimed)
          .set(OBSERVATION_PLOTS.CLAIMED_BY, user.userId)
          .set(OBSERVATION_PLOTS.CLAIMED_TIME, clock.instant())
          .where(OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(temporaryPlotId))
          .execute()

      eventPublisher.clear()
      service.on(mapEditedEvent(editedStratumId))

      val plotsAfter = fetchPlotIdsByStratum(observationId)
      assertEquals(
          plotsBefore[otherStratumId],
          plotsAfter[otherStratumId],
          "Plots in other stratum should not change",
      )
      assertEquals(2, plotsAfter[editedStratumId]?.size, "Number of plots in edited stratum")
      assertFalse(
          temporaryPlotId in plotsAfter[editedStratumId]!!,
          "Claimed temporary plot should have been replaced",
      )
      assertEquals(
          ObservationState.InProgress,
          observationsDao.fetchOneById(observationId)!!.stateId,
          "Observation state",
      )
      eventPublisher.assertEventPublished(
          ObservationPlotsReassignedEvent(
              observationId,
              ObservationType.Monitoring,
              inserted.plantingSiteId,
          )
      )
    }

    @Test
    fun `assigns plots in new stratum that a requested substratum was moved into`() {
      insertTwoStrata()
      val observationId = insertObservationWithPlots()
      val plotsBefore = fetchPlotIdsByStratum(observationId)
      val deletedStratum = plantingSite.strata.single { it.id == editedStratumId }

      // Simulate an edit that replaces the edited stratum with a new one covering the same area and
      // moves the edited stratum's substratum into it, keeping the substratum's ID.
      val newStratumId =
          insertStratum(
              width = 4,
              height = 1,
              plantNumPermanentPlots = 1,
              plantNumTemporaryPlots = 1,
          )
      dslContext
          .update(SUBSTRATA)
          .set(SUBSTRATA.STRATUM_ID, newStratumId)
          .where(SUBSTRATA.ID.eq(editedSubstratumId))
          .execute()
      dslContext.deleteFrom(STRATA).where(STRATA.ID.eq(editedStratumId)).execute()

      val editedSite =
          plantingSiteStore.fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Plot)
      val newStratum = editedSite.strata.single { it.id == newStratumId }

      eventPublisher.clear()
      service.on(
          PlantingSiteMapEditedEvent(
              editedSite,
              PlantingSiteEdit(
                  areaHaDifference = BigDecimal.ONE,
                  desiredModel = editedSite,
                  existingModel = editedSite,
                  stratumEdits =
                      listOf(
                          StratumEdit.Delete(
                              existingModel = deletedStratum,
                              substratumEdits = emptyList(),
                          ),
                          StratumEdit.Create(
                              desiredModel = newStratum,
                              monitoringPlotEdits = emptyList(),
                              substratumEdits = emptyList(),
                          ),
                      ),
              ),
              ReplacementResult(emptySet(), emptySet()),
          )
      )

      val plotsAfter = fetchPlotIdsByStratum(observationId)
      assertEquals(
          plotsBefore[otherStratumId],
          plotsAfter[otherStratumId],
          "Plots in other stratum should not change",
      )
      assertEquals(2, plotsAfter[newStratumId]?.size, "Number of plots in new stratum")
      eventPublisher.assertEventPublished(
          ObservationPlotsReassignedEvent(
              observationId,
              ObservationType.Monitoring,
              inserted.plantingSiteId,
          )
      )
    }

    @Test
    fun `deletes orphaned temporary plots when reassignment is not able to start`() {
      insertStrataWithSinglePlotSubstratum()
      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum(substratumId = roomySubstratumId)
      insertObservationRequestedSubstratum(substratumId = singlePlotSubstratumId)
      insertObservationRequestedSubstratum(substratumId = unaffectedSubstratumId)
      assertEquals(
          ObservationService.NewObservationAssignment.Assigned,
          service.assignPlotsToNewObservation(observationId),
          "Plots assigned",
      )

      excludeSinglePlotSubstratum()

      eventPublisher.clear()
      service.on(mapEditedEvent(roomyStratumId, singlePlotStratumId))

      assertNull(observationsDao.fetchOneById(observationId), "Observation should be deleted")
      eventPublisher.assertEventPublished(
          ObservationNotStartedEvent(
              observationId,
              ObservationType.Monitoring,
              inserted.plantingSiteId,
          )
      )
      assertEquals(
          emptySet<MonitoringPlotId>(),
          fetchTemporaryPlotIds(),
          "No orphaned temporary plots should remain",
      )
    }

    @Test
    fun `does not publish not-started event when in-progress observation cannot be reassigned`() {
      insertStrataWithSinglePlotSubstratum()
      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum(substratumId = roomySubstratumId)
      insertObservationRequestedSubstratum(substratumId = singlePlotSubstratumId)
      insertObservationRequestedSubstratum(substratumId = unaffectedSubstratumId)
      assertEquals(
          ObservationService.NewObservationAssignment.Assigned,
          service.assignPlotsToNewObservation(observationId),
          "Plots assigned",
      )
      dslContext
          .update(OBSERVATIONS)
          .set(OBSERVATIONS.PLANTING_SITE_HISTORY_ID, inserted.plantingSiteHistoryId)
          .set(OBSERVATIONS.STATE_ID, ObservationState.InProgress)
          .where(OBSERVATIONS.ID.eq(observationId))
          .execute()

      excludeSinglePlotSubstratum()

      eventPublisher.clear()
      service.on(mapEditedEvent(roomyStratumId, singlePlotStratumId))

      assertNull(observationsDao.fetchOneById(observationId), "Observation should be deleted")
      eventPublisher.assertEventNotPublished<ObservationNotStartedEvent>()
    }

    @Test
    fun `upcoming observation without plots is untouched`() {
      insertTwoStrata()
      insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum(substratumId = editedSubstratumId)
      val observationsBefore = dslContext.fetch(OBSERVATIONS)

      eventPublisher.clear()
      service.on(mapEditedEvent(editedStratumId))

      assertTableEquals(observationsBefore, "Observations")
      assertTableEmpty(OBSERVATION_PLOTS)
      eventPublisher.assertEventNotPublished<ObservationPlotsReassignedEvent>()
    }

    @Test
    fun `event log renders for observation after temporary plot deleted`() {
      val eventLogStore = EventLogStore(clock, dslContext, jacksonObjectMapper())
      val messages = Messages()
      val transformer =
          EventLogPayloadTransformer(dslContext, messages, SimpleUserStore(dslContext, messages))
      eventPublisher.register<PersistentEvent> { eventLogStore.insertEvent(it) }

      insertTwoStrata()
      val observationId = insertObservationWithPlots()
      val temporaryPlotId = fetchTemporaryPlotId(observationId, editedStratumId)

      service.on(mapEditedEvent(editedStratumId))

      assertNull(
          monitoringPlotsDao.fetchOneById(temporaryPlotId),
          "Old temporary plot should have been deleted",
      )

      val entries = eventLogStore.fetchByIds<PersistentEvent>(listOf(observationId))
      assertThat(
              entries
                  .map { it.event }
                  .filterIsInstance<ObservationPlotCreatedEvent>()
                  .map { it.monitoringPlotId }
          )
          .describedAs("Event log should include creation of deleted temporary plot")
          .contains(temporaryPlotId)

      val payloads = assertDoesNotThrow { transformer.eventsToPayloads(entries) }
      assertEquals(entries.size, payloads.size, "Number of event log payloads")
    }

    @Test
    fun `abandons in-progress observations in edited strata`() {
      insertStratum(plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1, width = 2, height = 7)
      insertSubstratum()
      val plotInEditedStratum = insertMonitoringPlot(permanentIndex = 1)
      insertStratum()
      insertSubstratum()
      val plotInNonEditedStratum = insertMonitoringPlot(permanentIndex = 1)

      val completedObservation = insertObservation(completedTime = Instant.EPOCH)
      insertObservationPlot(
          monitoringPlotId = plotInEditedStratum,
          isPermanent = true,
          completedBy = user.userId,
      )
      insertObservationPlot(
          monitoringPlotId = plotInNonEditedStratum,
          isPermanent = true,
          completedBy = user.userId,
      )
      val activeObservationWithCompletedPlotInEditedStratum = insertObservation()
      insertObservationPlot(
          monitoringPlotId = plotInEditedStratum,
          isPermanent = true,
          completedBy = user.userId,
      )
      insertObservationPlot(monitoringPlotId = plotInNonEditedStratum, isPermanent = true)
      val activeObservationWithCompletedPlotInNonEditedStratum = insertObservation()
      insertObservationPlot(monitoringPlotId = plotInEditedStratum, isPermanent = true)
      insertObservationPlot(
          monitoringPlotId = plotInNonEditedStratum,
          isPermanent = true,
          completedBy = user.userId,
      )
      // Active observation with no completed plots; should be deleted
      insertObservation()
      insertObservationPlot(monitoringPlotId = plotInEditedStratum, isPermanent = true)
      insertObservationPlot(monitoringPlotId = plotInNonEditedStratum, isPermanent = true)

      val event =
          PlantingSiteMapEditedEvent(
              plantingSite,
              PlantingSiteEdit(
                  areaHaDifference = BigDecimal.ONE,
                  desiredModel = plantingSite,
                  existingModel = plantingSite,
                  stratumEdits =
                      listOf(
                          StratumEdit.Update(
                              addedRegion = rectangle(0),
                              areaHaDifference = BigDecimal.ONE,
                              desiredModel = plantingSite.strata[0],
                              existingModel = plantingSite.strata[0],
                              monitoringPlotEdits = emptyList(),
                              substratumEdits = emptyList(),
                              removedRegion = rectangle(0),
                          )
                      ),
              ),
              ReplacementResult(emptySet(), emptySet()),
          )

      service.on(event)

      assertEquals(
          mapOf(
              completedObservation to ObservationState.Completed,
              activeObservationWithCompletedPlotInEditedStratum to ObservationState.InProgress,
              activeObservationWithCompletedPlotInNonEditedStratum to ObservationState.Abandoned,
          ),
          observationsDao.findAll().associate { it.id!! to it.stateId!! },
          "Observation states",
      )
    }

    @Test
    fun `refreshes history IDs of in-progress observation so reassigned plots appear in results`() {
      insertTwoStrata()
      val observationId = insertObservationWithPlots(ObservationState.InProgress)
      val newSiteHistoryId = insertSiteAndPlotHistoriesForMapEdit()

      service.on(mapEditedEvent(editedStratumId))

      assertEquals(
          newSiteHistoryId,
          observationsDao.fetchOneById(observationId)!!.plantingSiteHistoryId,
          "Observation's planting site history ID should be the latest one",
      )

      val observationPlots = observationPlotsDao.fetchByObservationId(observationId)
      assertEquals(
          observationPlots.associate { it.monitoringPlotId to fetchLatestPlotHistoryId(it) },
          observationPlots.associate { it.monitoringPlotId to it.monitoringPlotHistoryId },
          "Monitoring plot history IDs should be the latest ones",
      )

      val results = ObservationResultsStoreV2(dslContext).fetchOneById(observationId)
      assertSetEquals(
          observationPlots.map { it.monitoringPlotId!! }.toSet(),
          results.strata
              .flatMap { it.substrata }
              .flatMap { it.monitoringPlots }
              .map { it.monitoringPlotId }
              .toSet(),
          "Plots in observation results",
      )
    }
  }

  @Nested
  inner class OnStratumPlotCountsUpdatedEvent {
    @ParameterizedTest
    @CsvSource("true", "false")
    fun `reassigns upcoming observation when plot counts change`(upcomingOnly: Boolean) {
      insertTwoStrata()
      val observationId = insertObservationWithPlots()
      val plotsBefore = fetchPlotIdsByStratum(observationId)

      dslContext
          .update(STRATUM_PLOT_SELECTION_PARAMETERS)
          .set(STRATUM_PLOT_SELECTION_PARAMETERS.NUM_TEMPORARY_PLOTS, 2)
          .where(STRATUM_PLOT_SELECTION_PARAMETERS.STRATUM_ID.eq(editedStratumId))
          .and(STRATUM_PLOT_SELECTION_PARAMETERS.OBSERVATION_TYPE_ID.eq(ObservationType.Monitoring))
          .execute()

      eventPublisher.clear()
      service.on(
          StratumPlotCountsUpdatedEvent(
              inserted.plantingSiteId,
              editedStratumId,
              setOf(ObservationType.Monitoring),
              upcomingOnly = upcomingOnly,
          )
      )

      val plotsAfter = fetchPlotIdsByStratum(observationId)
      assertEquals(
          plotsBefore[otherStratumId],
          plotsAfter[otherStratumId],
          "Plots in other stratum should not change",
      )
      assertEquals(3, plotsAfter[editedStratumId]?.size, "Number of plots in edited stratum")
      eventPublisher.assertEventPublished(
          ObservationPlotsReassignedEvent(
              observationId,
              ObservationType.Monitoring,
              inserted.plantingSiteId,
          )
      )
    }

    @ParameterizedTest
    @CsvSource("true", "false")
    fun `does not reassign observations of other types`(upcomingOnly: Boolean) {
      insertTwoStrata()
      val observationId = insertObservationWithPlots()
      val plotsBefore = fetchPlotIdsByStratum(observationId)

      eventPublisher.clear()
      service.on(
          StratumPlotCountsUpdatedEvent(
              inserted.plantingSiteId,
              editedStratumId,
              setOf(ObservationType.BiomassMeasurements),
              upcomingOnly = upcomingOnly,
          )
      )

      assertEquals(plotsBefore, fetchPlotIdsByStratum(observationId), "Plots")
      eventPublisher.assertEventNotPublished<ObservationPlotsReassignedEvent>()
    }

    @Test
    fun `reassigns plots when super admin who is not an organization member changes counts`() {
      insertTwoStrata()
      val observationId = insertObservationWithPlots()
      val temporaryPlotId = fetchTemporaryPlotId(observationId, editedStratumId)

      deleteOrganizationUser()
      insertUserGlobalRole(role = GlobalRole.SuperAdmin)

      service.on(
          StratumPlotCountsUpdatedEvent(
              inserted.plantingSiteId,
              editedStratumId,
              setOf(ObservationType.Monitoring),
          )
      )

      assertNull(
          monitoringPlotsDao.fetchOneById(temporaryPlotId),
          "Old temporary plot should have been deleted",
      )
    }

    @Test
    fun `does not abandon in-progress observation with completed plot`() {
      insertTwoStrata()
      val observationId = insertObservationWithPlots(ObservationState.InProgress)
      dslContext
          .update(OBSERVATION_PLOTS)
          .set(OBSERVATION_PLOTS.STATUS_ID, ObservationPlotStatus.Completed)
          .set(OBSERVATION_PLOTS.CLAIMED_BY, user.userId)
          .set(OBSERVATION_PLOTS.CLAIMED_TIME, clock.instant())
          .set(OBSERVATION_PLOTS.COMPLETED_BY, user.userId)
          .set(OBSERVATION_PLOTS.COMPLETED_TIME, clock.instant())
          .where(OBSERVATION_PLOTS.OBSERVATION_ID.eq(observationId))
          .and(
              OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(
                  fetchTemporaryPlotId(observationId, otherStratumId)
              )
          )
          .execute()

      val observationsBefore = dslContext.fetch(OBSERVATIONS)
      val observationPlotsBefore = dslContext.fetch(OBSERVATION_PLOTS)

      eventPublisher.clear()
      service.on(
          StratumPlotCountsUpdatedEvent(
              inserted.plantingSiteId,
              editedStratumId,
              setOf(ObservationType.Monitoring),
          )
      )

      assertTableEquals(observationsBefore, "Observations")
      assertTableEquals(observationPlotsBefore, "Observation plots")
      eventPublisher.assertEventNotPublished<ObservationPlotsReassignedEvent>()
      eventPublisher.assertEventNotPublished<ObservationNotStartedEvent>()
    }

    @Test
    fun `keeps existing plots of observation that can no longer be given plots`() {
      insertStrataWithSinglePlotSubstratum()
      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum(substratumId = roomySubstratumId)
      insertObservationRequestedSubstratum(substratumId = singlePlotSubstratumId)
      assertEquals(
          ObservationService.NewObservationAssignment.Assigned,
          service.assignPlotsToNewObservation(observationId),
          "Plots assigned",
      )

      excludeSinglePlotSubstratum()

      val observationsBefore = dslContext.fetch(OBSERVATIONS)
      val observationPlotsBefore = dslContext.fetch(OBSERVATION_PLOTS)
      val monitoringPlotsBefore = dslContext.fetch(MONITORING_PLOTS)

      eventPublisher.clear()
      service.on(
          StratumPlotCountsUpdatedEvent(
              inserted.plantingSiteId,
              singlePlotStratumId,
              setOf(ObservationType.Monitoring),
          )
      )

      assertTableEquals(observationsBefore, "Observations")
      assertTableEquals(observationPlotsBefore, "Observation plots")
      assertTableEquals(monitoringPlotsBefore, "Monitoring plots")
      eventPublisher.assertEventNotPublished<ObservationPlotsReassignedEvent>()
      eventPublisher.assertEventNotPublished<ObservationNotStartedEvent>()
    }

    @Test
    fun `keeps existing plots if setting count to zero would leave observation without plots`() {
      editedStratumId = insertStratum(width = 4, height = 1, baselineNumTemporaryPlots = 1)
      editedSubstratumId = insertSubstratum(width = 4, height = 1)
      otherStratumId = insertStratum(x = 5, width = 4, height = 1, baselineNumTemporaryPlots = 1)
      otherSubstratumId = insertSubstratum(x = 5, width = 4, height = 1)

      val observationId =
          insertObservation(
              observationType = ObservationType.BaselineSurvey,
              state = ObservationState.Upcoming,
          )
      insertObservationRequestedSubstratum(substratumId = editedSubstratumId)
      insertObservationRequestedSubstratum(substratumId = otherSubstratumId)
      assertEquals(
          ObservationService.NewObservationAssignment.Assigned,
          service.assignPlotsToNewObservation(observationId),
          "Plots assigned",
      )
      dslContext
          .update(OBSERVATIONS)
          .set(OBSERVATIONS.PLANTING_SITE_HISTORY_ID, inserted.plantingSiteHistoryId)
          .set(OBSERVATIONS.STATE_ID, ObservationState.InProgress)
          .where(OBSERVATIONS.ID.eq(observationId))
          .execute()

      // Simulate the other stratum having been unable to receive plots, e.g., because its count
      // was raised after its area was excluded.
      dslContext
          .deleteFrom(OBSERVATION_PLOTS)
          .where(OBSERVATION_PLOTS.OBSERVATION_ID.eq(observationId))
          .and(
              OBSERVATION_PLOTS.MONITORING_PLOT_ID.`in`(
                  fetchPlotIdsByStratum(observationId)[otherStratumId]!!
              )
          )
          .execute()

      dslContext
          .update(STRATUM_PLOT_SELECTION_PARAMETERS)
          .set(STRATUM_PLOT_SELECTION_PARAMETERS.NUM_TEMPORARY_PLOTS, 0)
          .where(STRATUM_PLOT_SELECTION_PARAMETERS.STRATUM_ID.eq(editedStratumId))
          .and(
              STRATUM_PLOT_SELECTION_PARAMETERS.OBSERVATION_TYPE_ID.eq(
                  ObservationType.BaselineSurvey
              )
          )
          .execute()

      val observationsBefore = dslContext.fetch(OBSERVATIONS)
      val observationPlotsBefore = dslContext.fetch(OBSERVATION_PLOTS)

      eventPublisher.clear()
      service.on(
          StratumPlotCountsUpdatedEvent(
              inserted.plantingSiteId,
              editedStratumId,
              setOf(ObservationType.BaselineSurvey),
          )
      )

      assertTableEquals(observationsBefore, "Observations")
      assertTableEquals(observationPlotsBefore, "Observation plots")
      eventPublisher.assertEventNotPublished<ObservationPlotsReassignedEvent>()
    }
  }

  @Nested
  inner class ReplaceMonitoringPlotSharedWithOtherObservations {
    @Test
    fun `long-term replacement reassigns plots in upcoming observations that include the plot`() {
      insertTwoStrata()
      val observationId = insertObservationWithPlots(ObservationState.InProgress)
      val upcomingObservationId = insertObservationWithPlots(ObservationState.Upcoming)
      val inProgressObservationId = insertObservationWithPlots(ObservationState.InProgress)
      val plotId = fetchPermanentPlotId(observationId, editedStratumId)
      val inProgressPlotsBefore =
          dslContext.fetch(
              OBSERVATION_PLOTS,
              OBSERVATION_PLOTS.OBSERVATION_ID.eq(inProgressObservationId),
          )
      val upcomingOtherStratumPlotsBefore =
          dslContext.fetch(
              OBSERVATION_PLOTS,
              OBSERVATION_PLOTS.OBSERVATION_ID.eq(upcomingObservationId)
                  .and(OBSERVATION_PLOTS.monitoringPlots.substrata.STRATUM_ID.eq(otherStratumId)),
          )

      clock.instant = Instant.ofEpochSecond(60)
      eventPublisher.clear()

      val result =
          service.replaceMonitoringPlot(
              observationId,
              plotId,
              "Flooded",
              ReplacementDuration.LongTerm,
          )

      val replacementPlotId = fetchPermanentPlotId(observationId, editedStratumId)

      assertEquals(
          ReplacementResult(
              addedMonitoringPlotIds = setOf(replacementPlotId),
              removedMonitoringPlotIds = setOf(plotId),
              reassignedObservationIds = setOf(upcomingObservationId),
          ),
          result,
          "Replacement result",
      )

      assertTableEquals(
          inProgressPlotsBefore,
          "In-progress observation's plots should not change",
          where = OBSERVATION_PLOTS.OBSERVATION_ID.eq(inProgressObservationId),
      )
      assertTableEquals(
          upcomingOtherStratumPlotsBefore +
              listOf(
                  reassignedObservationPlot(upcomingObservationId, replacementPlotId, true),
                  reassignedObservationPlot(
                      upcomingObservationId,
                      fetchTemporaryPlotId(upcomingObservationId, editedStratumId),
                      false,
                  ),
              ),
          "Upcoming observation's plots",
          where = OBSERVATION_PLOTS.OBSERVATION_ID.eq(upcomingObservationId),
      )

      eventPublisher.assertEventPublished(
          ObservationPlotsReassignedEvent(
              upcomingObservationId,
              ObservationType.Monitoring,
              inserted.plantingSiteId,
          )
      )
    }

    @Test
    fun `long-term replacement deletes upcoming observation that can't be given new plots`() {
      insertTwoStrata()
      val observationId = insertObservationWithPlots(ObservationState.InProgress)
      val upcomingObservationId = insertObservationWithPlots(ObservationState.Upcoming)
      val plotId = fetchPermanentPlotId(observationId, editedStratumId)
      val plotRowBefore = monitoringPlotsDao.fetchOneById(plotId)!!

      excludeEntireSite()

      clock.instant = Instant.ofEpochSecond(60)
      eventPublisher.clear()

      val result =
          service.replaceMonitoringPlot(
              observationId,
              plotId,
              "Flooded",
              ReplacementDuration.LongTerm,
          )

      assertEquals(
          ReplacementResult(
              addedMonitoringPlotIds = emptySet(),
              removedMonitoringPlotIds = setOf(plotId),
              deletedObservationIds = setOf(upcomingObservationId),
          ),
          result,
          "Replacement result",
      )

      assertTableEmpty(
          OBSERVATIONS,
          "Upcoming observation should have been deleted",
          where = OBSERVATIONS.ID.eq(upcomingObservationId),
      )
      assertTableEmpty(
          OBSERVATION_PLOTS,
          "Upcoming observation's plots",
          where = OBSERVATION_PLOTS.OBSERVATION_ID.eq(upcomingObservationId),
      )
      assertTableEquals(
          MonitoringPlotsRecord(
              plotRowBefore.copy(
                  isAvailable = false,
                  modifiedBy = user.userId,
                  modifiedTime = clock.instant,
                  permanentIndex = null,
              )
          ),
          "Replaced plot should still exist and be unavailable",
          where = MONITORING_PLOTS.ID.eq(plotId),
      )

      eventPublisher.assertEventPublished(
          ObservationNotStartedEvent(
              upcomingObservationId,
              ObservationType.Monitoring,
              inserted.plantingSiteId,
          )
      )
    }

    @Test
    fun `temporary replacement does not affect other observations`() {
      insertTwoStrata()
      val observationId = insertObservationWithPlots(ObservationState.InProgress)
      val upcomingObservationId = insertObservationWithPlots(ObservationState.Upcoming)
      val plotId = fetchPermanentPlotId(observationId, editedStratumId)
      val temporaryPlotId = fetchTemporaryPlotId(observationId, editedStratumId)
      val upcomingPlotsBefore =
          dslContext.fetch(
              OBSERVATION_PLOTS,
              OBSERVATION_PLOTS.OBSERVATION_ID.eq(upcomingObservationId),
          )

      val result =
          service.replaceMonitoringPlot(
              observationId,
              plotId,
              "Flooded",
              ReplacementDuration.Temporary,
          )

      val replacementPlotId =
          fetchPlotIdsByStratum(observationId)[editedStratumId]!!.single { it != temporaryPlotId }

      assertEquals(
          ReplacementResult(
              addedMonitoringPlotIds = setOf(replacementPlotId),
              removedMonitoringPlotIds = setOf(plotId),
          ),
          result,
      )
      assertTableEquals(
          upcomingPlotsBefore,
          "Upcoming observation's plots",
          where = OBSERVATION_PLOTS.OBSERVATION_ID.eq(upcomingObservationId),
      )
    }

    /**
     * Returns the expected record for a plot that was added to an observation when its plots were
     * reassigned. Reassignment runs as the system user.
     */
    private fun reassignedObservationPlot(
        observationId: ObservationId,
        monitoringPlotId: MonitoringPlotId,
        isPermanent: Boolean,
    ) =
        ObservationPlotsRecord(
            createdBy = systemUser.userId,
            createdTime = clock.instant,
            isPermanent = isPermanent,
            modifiedBy = systemUser.userId,
            modifiedTime = clock.instant,
            monitoringPlotHistoryId =
                monitoringPlotHistoriesDao.fetchByMonitoringPlotId(monitoringPlotId).maxOf {
                  it.id!!
                },
            monitoringPlotId = monitoringPlotId,
            observationId = observationId,
            statusId = ObservationPlotStatus.Unclaimed,
        )
  }

  @Nested
  inner class PreviewReplaceMonitoringPlot {
    @Test
    fun `predicts long-term replacement reassigns plots in upcoming observations`() {
      insertTwoStrata()
      val observationId = insertObservationWithPlots(ObservationState.InProgress)
      val upcomingObservationId = insertObservationWithPlots(ObservationState.Upcoming)
      insertObservationWithPlots(ObservationState.InProgress)
      val plotId = fetchPermanentPlotId(observationId, editedStratumId)

      assertEquals(
          ReplacementPreview(
              listOf(
                  AffectedUpcomingObservation(
                      observationId = upcomingObservationId,
                      observationType = ObservationType.Monitoring,
                      outcome = AffectedUpcomingObservationOutcome.PlotsReassigned,
                      startDate = LocalDate.of(2023, 1, 1),
                  )
              ),
              mayDeleteObservation = false,
          ),
          service.previewReplaceMonitoringPlot(observationId, plotId, ReplacementDuration.LongTerm),
      )
    }

    @Test
    fun `predicts long-term replacement deletes upcoming observation that can't be given new plots`() {
      insertTwoStrata()
      val observationId = insertObservationWithPlots(ObservationState.InProgress)
      val upcomingObservationId = insertObservationWithPlots(ObservationState.Upcoming)
      val plotId = fetchPermanentPlotId(observationId, editedStratumId)

      excludeEntireSite()

      assertEquals(
          ReplacementPreview(
              listOf(
                  AffectedUpcomingObservation(
                      observationId = upcomingObservationId,
                      observationType = ObservationType.Monitoring,
                      outcome = AffectedUpcomingObservationOutcome.ObservationDeleted,
                      startDate = LocalDate.of(2023, 1, 1),
                  )
              ),
              mayDeleteObservation = false,
          ),
          service.previewReplaceMonitoringPlot(observationId, plotId, ReplacementDuration.LongTerm),
      )
    }

    @Test
    fun `temporary replacement does not affect other observations`() {
      insertTwoStrata()
      val observationId = insertObservationWithPlots(ObservationState.InProgress)
      insertObservationWithPlots(ObservationState.Upcoming)
      val plotId = fetchPermanentPlotId(observationId, editedStratumId)

      assertEquals(
          ReplacementPreview(emptyList(), mayDeleteObservation = false),
          service.previewReplaceMonitoringPlot(
              observationId,
              plotId,
              ReplacementDuration.Temporary,
          ),
      )
    }

    @Test
    fun `reports that replacing a started observation's only plot may delete it`() {
      helper.insertPlantedSite(width = 2, height = 7, substratumCompletedTime = Instant.EPOCH)
      val observationId = insertObservation()
      insertObservationRequestedSubstratum()
      val monitoringPlotId = insertMonitoringPlot()
      insertObservationPlot()

      assertEquals(
          ReplacementPreview(emptyList(), mayDeleteObservation = true),
          service.previewReplaceMonitoringPlot(
              observationId,
              monitoringPlotId,
              ReplacementDuration.Temporary,
          ),
      )
    }

    @Test
    fun `reports that replacing an upcoming observation's only plot does not delete it`() {
      helper.insertPlantedSite(width = 2, height = 7, substratumCompletedTime = Instant.EPOCH)
      val observationId = insertObservation(state = ObservationState.Upcoming)
      insertObservationRequestedSubstratum()
      val monitoringPlotId = insertMonitoringPlot()
      insertObservationPlot()

      assertEquals(
          ReplacementPreview(emptyList(), mayDeleteObservation = false),
          service.previewReplaceMonitoringPlot(
              observationId,
              monitoringPlotId,
              ReplacementDuration.Temporary,
          ),
      )
    }

    @Test
    fun `throws exception if plot is already completed`() {
      helper.insertPlantedSite(width = 2, height = 7, substratumCompletedTime = Instant.EPOCH)
      val observationId = insertObservation()
      insertObservationRequestedSubstratum()
      val monitoringPlotId = insertMonitoringPlot()
      insertObservationPlot(
          claimedBy = user.userId,
          claimedTime = Instant.EPOCH,
          completedBy = user.userId,
          completedTime = Instant.EPOCH,
      )

      assertThrows<PlotAlreadyCompletedException> {
        service.previewReplaceMonitoringPlot(
            observationId,
            monitoringPlotId,
            ReplacementDuration.LongTerm,
        )
      }
    }

    @Test
    fun `throws exception if plot is no longer in a substratum`() {
      helper.insertPlantedSite(width = 2, height = 7, substratumCompletedTime = Instant.EPOCH)
      val observationId = insertObservation()
      insertObservationRequestedSubstratum()
      val monitoringPlotId = insertMonitoringPlot(substratumId = null)
      insertObservationPlot()

      assertThrows<PlotNotFoundException> {
        service.previewReplaceMonitoringPlot(
            observationId,
            monitoringPlotId,
            ReplacementDuration.Temporary,
        )
      }
    }

    @Test
    fun `throws exception if plot size is different from the size of newly-created plots`() {
      helper.insertPlantedSite(width = 2, height = 7, substratumCompletedTime = Instant.EPOCH)
      val observationId = insertObservation()
      insertObservationRequestedSubstratum()
      val monitoringPlotId = insertMonitoringPlot(sizeMeters = MONITORING_PLOT_SIZE_INT - 1)
      insertObservationPlot()

      assertThrows<PlotSizeNotReplaceableException> {
        service.previewReplaceMonitoringPlot(
            observationId,
            monitoringPlotId,
            ReplacementDuration.LongTerm,
        )
      }
    }
  }

  private fun fetchPermanentPlotId(observationId: ObservationId, stratumId: StratumId) =
      dslContext
          .select(OBSERVATION_PLOTS.MONITORING_PLOT_ID)
          .from(OBSERVATION_PLOTS)
          .where(OBSERVATION_PLOTS.OBSERVATION_ID.eq(observationId))
          .and(OBSERVATION_PLOTS.IS_PERMANENT.isTrue)
          .and(OBSERVATION_PLOTS.monitoringPlots.substrata.STRATUM_ID.eq(stratumId))
          .fetchSingle(OBSERVATION_PLOTS.MONITORING_PLOT_ID)!!

  /** Covers the whole planting site with an exclusion area so there's no room for new plots. */
  private fun excludeEntireSite() {
    dslContext
        .update(PLANTING_SITES)
        .set(
            PLANTING_SITES.EXCLUSION,
            rectangle(width = 20 * MONITORING_PLOT_SIZE, height = 5 * MONITORING_PLOT_SIZE),
        )
        .where(PLANTING_SITES.ID.eq(inserted.plantingSiteId))
        .execute()
  }

  private lateinit var editedStratumId: StratumId
  private lateinit var editedSubstratumId: SubstratumId
  private lateinit var otherStratumId: StratumId
  private lateinit var otherSubstratumId: SubstratumId

  /**
   * Inserts two side-by-side strata that are each configured for 1 permanent and 1 temporary plot.
   */
  private fun insertTwoStrata() {
    editedStratumId =
        insertStratum(width = 4, height = 1, plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
    editedSubstratumId = insertSubstratum(width = 4, height = 1)
    otherStratumId =
        insertStratum(
            x = 5,
            width = 4,
            height = 1,
            plantNumPermanentPlots = 1,
            plantNumTemporaryPlots = 1,
        )
    otherSubstratumId = insertSubstratum(x = 5, width = 4, height = 1)
  }

  private fun insertObservationWithPlots(
      state: ObservationState = ObservationState.Upcoming
  ): ObservationId {
    // Plots can only be assigned to new observations while they're upcoming.
    val observationId = insertObservation(state = ObservationState.Upcoming)
    insertObservationRequestedSubstratum(substratumId = editedSubstratumId)
    insertObservationRequestedSubstratum(substratumId = otherSubstratumId)
    assertEquals(
        ObservationService.NewObservationAssignment.Assigned,
        service.assignPlotsToNewObservation(observationId),
        "Plots assigned",
    )

    if (state != ObservationState.Upcoming) {
      dslContext
          .update(OBSERVATIONS)
          .set(OBSERVATIONS.PLANTING_SITE_HISTORY_ID, inserted.plantingSiteHistoryId)
          .set(OBSERVATIONS.STATE_ID, state)
          .where(OBSERVATIONS.ID.eq(observationId))
          .execute()
    }

    return observationId
  }

  private fun fetchPlotIdsByStratum(
      observationId: ObservationId
  ): Map<StratumId, Set<MonitoringPlotId>> {
    val stratumIdField = OBSERVATION_PLOTS.monitoringPlots.substrata.STRATUM_ID
    return dslContext
        .select(stratumIdField, OBSERVATION_PLOTS.MONITORING_PLOT_ID)
        .from(OBSERVATION_PLOTS)
        .where(OBSERVATION_PLOTS.OBSERVATION_ID.eq(observationId))
        .fetchGroups(
            stratumIdField.asNonNullable(),
            OBSERVATION_PLOTS.MONITORING_PLOT_ID.asNonNullable(),
        )
        .mapValues { it.value.toSet() }
  }

  private fun fetchTemporaryPlotId(
      observationId: ObservationId,
      stratumId: StratumId,
  ): MonitoringPlotId =
      dslContext
          .select(OBSERVATION_PLOTS.MONITORING_PLOT_ID)
          .from(OBSERVATION_PLOTS)
          .where(OBSERVATION_PLOTS.OBSERVATION_ID.eq(observationId))
          .and(OBSERVATION_PLOTS.IS_PERMANENT.isFalse)
          .and(OBSERVATION_PLOTS.monitoringPlots.substrata.STRATUM_ID.eq(stratumId))
          .fetchSingle(OBSERVATION_PLOTS.MONITORING_PLOT_ID)!!

  /** Returns an event for a map edit that changed the boundaries of some strata. */
  private fun mapEditedEvent(
      vararg stratumIds: StratumId,
      site: ExistingPlantingSiteModel =
          plantingSiteStore.fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Plot),
  ): PlantingSiteMapEditedEvent {
    return PlantingSiteMapEditedEvent(
        site,
        PlantingSiteEdit(
            areaHaDifference = BigDecimal.ONE,
            desiredModel = site,
            existingModel = site,
            stratumEdits =
                stratumIds.map { stratumId ->
                  val stratum = site.strata.single { it.id == stratumId }
                  StratumEdit.Update(
                      addedRegion = rectangle(0),
                      areaHaDifference = BigDecimal.ONE,
                      desiredModel = stratum,
                      existingModel = stratum,
                      monitoringPlotEdits = emptyList(),
                      substratumEdits = emptyList(),
                      removedRegion = rectangle(0),
                  )
                },
        ),
        ReplacementResult(emptySet(), emptySet()),
    )
  }

  /**
   * Simulates the history records a map edit creates: a new site history with copies of the
   * previous one's stratum and substratum histories, and new histories for every monitoring plot in
   * the site.
   *
   * @return The new site history ID.
   */
  private fun insertSiteAndPlotHistoriesForMapEdit(): PlantingSiteHistoryId {
    val oldSiteHistoryId = inserted.plantingSiteHistoryId
    val newSiteHistoryId = insertPlantingSiteHistory()

    val newSubstratumHistoryIds =
        stratumHistoriesDao
            .fetchByPlantingSiteHistoryId(oldSiteHistoryId)
            .flatMap { oldStratum ->
              val newStratum = oldStratum.copy(id = null, plantingSiteHistoryId = newSiteHistoryId)
              stratumHistoriesDao.insert(newStratum)

              substratumHistoriesDao.fetchByStratumHistoryId(oldStratum.id!!).map { oldSubstratum ->
                val newSubstratum =
                    oldSubstratum.copy(id = null, stratumHistoryId = newStratum.id!!)
                substratumHistoriesDao.insert(newSubstratum)
                oldSubstratum.substratumId to newSubstratum.id!!
              }
            }
            .toMap()

    monitoringPlotsDao.fetchByPlantingSiteId(inserted.plantingSiteId).forEach { plot ->
      insertMonitoringPlotHistory(
          createdBy = user.userId,
          createdTime = clock.instant(),
          monitoringPlotId = plot.id!!,
          plantingSiteHistoryId = newSiteHistoryId,
          substratumId = plot.substratumId,
          substratumHistoryId = newSubstratumHistoryIds[plot.substratumId],
      )
    }

    return newSiteHistoryId
  }

  private fun fetchLatestPlotHistoryId(row: ObservationPlotsRow) =
      dslContext
          .select(DSL.max(MONITORING_PLOT_HISTORIES.ID))
          .from(MONITORING_PLOT_HISTORIES)
          .where(MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID.eq(row.monitoringPlotId))
          .fetchOne()
          ?.value1()

  private lateinit var roomyStratumId: StratumId
  private lateinit var roomySubstratumId: SubstratumId
  private lateinit var singlePlotStratumId: StratumId
  private lateinit var singlePlotSubstratumId: SubstratumId
  private lateinit var unaffectedSubstratumId: SubstratumId

  /**
   * Inserts a site with three strata, each configured for 1 permanent and 1 temporary plot. The
   * second stratum's requested substratum is a single square that [excludeSinglePlotSubstratum] can
   * exclude, after which that stratum has no room for plots.
   */
  private fun insertStrataWithSinglePlotSubstratum() {
    plantingSiteId = insertPlantingSite(width = 14, height = 1, gridOrigin = point(1))

    roomyStratumId =
        insertStratum(width = 4, height = 1, plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1)
    roomySubstratumId = insertSubstratum(width = 4, height = 1)

    singlePlotStratumId =
        insertStratum(
            x = 5,
            width = 4,
            height = 1,
            plantNumPermanentPlots = 1,
            plantNumTemporaryPlots = 1,
        )
    singlePlotSubstratumId =
        insertSubstratum(boundary = rectangle(MONITORING_PLOT_SIZE, x = 5 * MONITORING_PLOT_SIZE))
    insertSubstratum(x = 6, width = 3, height = 1)
    insertMonitoringPlot(permanentIndex = 1, x = 6, y = 0)

    insertStratum(
        x = 10,
        width = 4,
        height = 1,
        plantNumPermanentPlots = 1,
        plantNumTemporaryPlots = 1,
    )
    unaffectedSubstratumId = insertSubstratum(x = 10, width = 4, height = 1)
  }

  private fun excludeSinglePlotSubstratum() {
    dslContext
        .update(PLANTING_SITES)
        .set(
            PLANTING_SITES.EXCLUSION,
            rectangle(width = 10, height = 10, x = 5 * MONITORING_PLOT_SIZE + 10, y = 10),
        )
        .where(PLANTING_SITES.ID.eq(plantingSiteId))
        .execute()
  }

  /** Returns the IDs of all non-ad-hoc monitoring plots without permanent indexes. */
  private fun fetchTemporaryPlotIds(): Set<MonitoringPlotId> =
      monitoringPlotsDao
          .findAll()
          .filter { it.permanentIndex == null && it.isAdHoc == false }
          .map { it.id!! }
          .toSet()

  @Nested
  inner class UpdateCompletedPlot {
    private lateinit var monitoringPlotId: MonitoringPlotId
    private lateinit var observationId: ObservationId

    @BeforeEach
    fun setUpPlot() {
      insertStratum()
      insertSubstratum()
      monitoringPlotId = insertMonitoringPlot()
      observationId = insertObservation()
      insertObservationPlot(completedBy = user.userId)
    }

    @Test
    fun `calls function to perform updates`() {
      val initial = dslContext.fetchSingle(OBSERVATION_PLOTS)

      service.updateCompletedPlot(observationId, monitoringPlotId, includesQuantityUpdates = true) {
        dslContext.update(OBSERVATION_PLOTS).set(OBSERVATION_PLOTS.NOTES, "new notes").execute()
      }

      val expected = initial.copy().apply { notes = "new notes" }

      assertTableEquals(expected)
    }

    @Test
    fun `rolls back changes if function throws exception`() {
      val expected = dslContext.fetch(OBSERVATION_PLOTS)

      assertThrows<IllegalStateException> {
        service.updateCompletedPlot(observationId, monitoringPlotId) {
          dslContext.update(OBSERVATION_PLOTS).set(OBSERVATION_PLOTS.NOTES, "new notes").execute()
          throw IllegalStateException("oops")
        }
      }

      assertTableEquals(expected)
    }

    @Test
    fun `rejects trees from another plot or observation and species from another observation`() {
      val biomassId = insertObservation(observationType = ObservationType.BiomassMeasurements)
      insertObservationPlot(completedBy = user.userId)
      insertObservationBiomassDetails()
      insertMonitoringPlot()
      insertObservationPlot(completedBy = user.userId)
      insertObservationBiomassDetails()
      insertObservationBiomassSpecies(scientificName = "Shrub")
      val otherPlotTree =
          insertRecordedTree(treeGrowthForm = TreeGrowthForm.Shrub, shrubDiameterCm = 2)

      insertObservation(observationType = ObservationType.BiomassMeasurements)
      insertObservationPlot(monitoringPlotId = monitoringPlotId, completedBy = user.userId)
      insertObservationBiomassDetails(monitoringPlotId = monitoringPlotId)
      insertObservationBiomassSpecies(speciesId = insertSpecies())
      val otherTree =
          insertRecordedTree(
              monitoringPlotId = monitoringPlotId,
              treeGrowthForm = TreeGrowthForm.Shrub,
              shrubDiameterCm = 1,
          )

      for (treeId in listOf(otherTree, otherPlotTree)) {
        assertThrows<RecordedTreeNotFoundException> {
          service.updateCompletedPlot(biomassId, monitoringPlotId) {
            biomassStore.updateRecordedTree(biomassId, monitoringPlotId, treeId) {
              it.copy(isDead = true)
            }
          }
        }
      }
      assertThrows<BiomassSpeciesNotFoundException> {
        service.updateCompletedPlot(biomassId, monitoringPlotId) {
          biomassStore.updateBiomassSpecies(biomassId, monitoringPlotId, inserted.speciesId) {
            it.copy(isInvasive = true)
          }
        }
      }
    }

    @Test
    fun `throws exception if plot is not in specified observation`() {
      val otherObservationId = insertObservation()

      assertThrows<ObservationPlotNotFoundException> {
        service.updateCompletedPlot(otherObservationId, monitoringPlotId) {}
      }
    }

    @Test
    fun `throws exception if plot is not completed yet`() {
      val otherPlotId = insertMonitoringPlot()
      insertObservationPlot()

      assertThrows<PlotNotCompletedException> {
        service.updateCompletedPlot(observationId, otherPlotId) {}
      }
    }

    @Test
    fun `throws exception if no permission to update observation`() {
      deleteOrganizationUser()

      assertThrows<ObservationNotFoundException> {
        service.updateCompletedPlot(observationId, monitoringPlotId) {}
      }
    }

    @Test
    fun `throws exception if no permission to update observation quantities`() {
      deleteOrganizationUser()
      insertOrganizationUser(role = Role.Contributor)

      assertThrows<AccessDeniedException> {
        service.updateCompletedPlot(
            observationId,
            monitoringPlotId,
            includesQuantityUpdates = true,
        ) {}
      }
    }
  }

  /**
   * Inserts a permanent monitoring plot with a given index. By default, the plots are stacked
   * northward, that is, index 1 is at y=0, index 2 is at y=1, and index 3 is at y=2.
   *
   * Optionally also includes the plot in the most-recently-inserted observation.
   */
  private fun newObservationModel(
      plantingSiteId: PlantingSiteId = this.plantingSiteId,
      startDate: LocalDate = LocalDate.EPOCH,
      endDate: LocalDate = LocalDate.EPOCH.plusDays(1),
      requestedSubstratumIds: Set<SubstratumId> = emptySet(),
  ): NewObservationModel =
      NewObservationModel(
          plantingSiteId = plantingSiteId,
          id = null,
          isAdHoc = false,
          observationType = ObservationType.Monitoring,
          requestedSubstratumIds = requestedSubstratumIds,
          startDate = startDate,
          endDate = endDate,
          state = ObservationState.Upcoming,
      )

  /**
   * Inserts a planting in the most recently inserted substratum so observations can be scheduled.
   */
  private fun insertSubstratumPlanting() {
    if (inserted.speciesIds.isEmpty()) {
      insertSpecies()
    }
    if (inserted.facilityIds.isEmpty()) {
      insertFacility(type = FacilityType.Nursery)
    }
    insertNurseryWithdrawal()
    insertDelivery()
    insertPlanting()
  }

  private fun insertPermanentPlot(
      permanentIndex: Int,
      x: Int = 0,
      y: Int = (permanentIndex - 1) * 2,
      isPermanent: Boolean = false,
      insertObservationPlots: Boolean = isPermanent,
  ): MonitoringPlotId {
    val plotId = insertMonitoringPlot(permanentIndex = permanentIndex, x = x, y = y)

    if (insertObservationPlots) {
      insertObservationPlot(isPermanent = isPermanent)
    }

    return plotId
  }
}
