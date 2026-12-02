package com.terraformation.backend.tracking

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.TestEventPublisher
import com.terraformation.backend.TestSingletons
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.model.SystemUser
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.EntityLocker
import com.terraformation.backend.db.IdentifierGenerator
import com.terraformation.backend.db.LockService
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlotCountRecommendationResolution
import com.terraformation.backend.db.tracking.PlotPrecisionLevel
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.tables.pojos.RecordedPlantsRow
import com.terraformation.backend.db.tracking.tables.records.ObservationStratumVariabilityRecord
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_MEDIA_FILES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_STRATUM_VARIABILITY
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_SITE_SPECIES_TOTALS
import com.terraformation.backend.eventlog.EventLogService
import com.terraformation.backend.eventlog.db.EventLogStore
import com.terraformation.backend.file.FileService
import com.terraformation.backend.file.InMemoryFileStore
import com.terraformation.backend.file.event.FileReferenceDeletedEvent
import com.terraformation.backend.point
import com.terraformation.backend.tracking.db.BiomassStore
import com.terraformation.backend.tracking.db.ObservationMergeNotAllowedException
import com.terraformation.backend.tracking.db.ObservationPlotStore
import com.terraformation.backend.tracking.db.ObservationRecalculationStore
import com.terraformation.backend.tracking.db.ObservationResultsInvalidator
import com.terraformation.backend.tracking.db.ObservationStore
import com.terraformation.backend.tracking.db.ObservationTestHelper
import com.terraformation.backend.tracking.db.PlantingSiteNotificationStore
import com.terraformation.backend.tracking.db.PlantingSiteStore
import com.terraformation.backend.tracking.event.ObservationMediaFileDeletedEvent
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEvent
import com.terraformation.backend.tracking.model.PlantingSiteDepth
import com.terraformation.backend.tracking.model.StratumPlotCounts
import com.terraformation.backend.util.GeometrySimplifier
import com.terraformation.backend.util.toPlantsPerHectare
import io.mockk.every
import io.mockk.mockk
import java.math.BigDecimal
import java.time.Instant
import kotlin.math.roundToInt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNotNull
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.transaction.TransactionDefinition
import tools.jackson.module.kotlin.jacksonObjectMapper

class ObservationServiceMergeObservationsTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser

  private val entityLocker: EntityLocker by lazy { EntityLocker(dslContext) }
  private val eventPublisher = TestEventPublisher()
  private val geometrySimplifier: GeometrySimplifier = mockk()
  private val parentFetcher: ParentFetcher by lazy { ParentFetcher(dslContext) }
  private val fileService: FileService by lazy {
    FileService(dslContext, clock, eventPublisher, filesDao, InMemoryFileStore())
  }
  private val systemUser: SystemUser by lazy { SystemUser(usersDao) }
  private val recalculator: ObservationResultsRecalculator by lazy {
    ObservationResultsRecalculator(
            LockService(dslContext),
            ObservationResultsInvalidator(dslContext),
            ObservationRecalculationStore(dslContext),
            systemUser,
            transactionManager,
        )
        .apply {
          siteTransactionPropagation = TransactionDefinition.PROPAGATION_REQUIRED
        }
  }
  private val observationPlotStore: ObservationPlotStore by lazy {
    ObservationPlotStore(clock, dslContext, entityLocker, eventPublisher, parentFetcher)
  }
  private val observationStore: ObservationStore by lazy {
    ObservationStore(
        clock,
        dslContext,
        entityLocker,
        eventPublisher,
        ObservationResultsInvalidator(dslContext),
        observationsDao,
        observationPlotConditionsDao,
        observationPlotsDao,
        observationRequestedSubstrataDao,
        parentFetcher,
    )
  }
  private val plantingSiteStore: PlantingSiteStore by lazy {
    PlantingSiteStore(
        clock,
        TestSingletons.countryDetector,
        dslContext,
        entityLocker,
        eventPublisher,
        geometrySimplifier,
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
        BiomassStore(
            dslContext,
            entityLocker,
            eventPublisher,
            ObservationResultsInvalidator(dslContext),
            parentFetcher,
        ),
        clock,
        dslContext,
        entityLocker,
        eventPublisher,
        fileService,
        monitoringPlotsDao,
        mockk(),
        observationMediaFilesDao,
        observationPlotStore,
        ObservationResultsInvalidator(dslContext),
        observationStore,
        PlantingSiteNotificationStore(clock, dslContext),
        plantingSiteStore,
        parentFetcher,
        eventPublisher,
        systemUser,
        mockk(),
    )
  }

  private val helper: ObservationTestHelper by lazy {
    ObservationTestHelper(this, observationStore, user.userId)
  }

  @BeforeEach
  fun setUp() {
    every { geometrySimplifier.simplify(any(), any()) } answers { firstArg() }

    insertOrganization()
    insertOrganizationUser(role = Role.Admin)
    insertUserGlobalRole(role = GlobalRole.SuperAdmin)
  }

  @Test
  fun `combines disjoint plot totals into the target site totals`() {
    val siteId = helper.insertPlantedSite(plantNumPermanentPlots = 2)
    val speciesId = inserted.speciesId
    val affectedStratumId = inserted.stratumId
    val plotA = insertMonitoringPlot()
    val plotB = insertMonitoringPlot()
    val sourceObservationId = insertObservation()
    insertObservationRequestedSubstratum()
    val targetObservationId = insertObservation()
    insertObservationRequestedSubstratum()

    completePermanentPlot(targetObservationId, plotB, speciesId, 1)
    val originalTargetHistoryId = inserted.stratumHistoryId
    clock.instant = Instant.ofEpochSecond(1)
    completePermanentPlot(sourceObservationId, plotA, speciesId, 1)

    insertStratum()
    insertObservationStratumVariability(observationId = targetObservationId, sampledPlotCount = 3)
    val unaffectedSnapshot =
        dslContext.fetchSingle(
            OBSERVATION_STRATUM_VARIABILITY,
            OBSERVATION_STRATUM_VARIABILITY.STRATUM_HISTORY_ID.eq(inserted.stratumHistoryId),
        )

    service.mergeObservations(sourceObservationId, targetObservationId)
    recalculator.recalculateAllSites()

    assertTableEmpty(OBSERVATIONS, where = OBSERVATIONS.ID.eq(sourceObservationId))
    assertEquals(
        setOf(plotA, plotB),
        dslContext
            .select(OBSERVATION_PLOTS.MONITORING_PLOT_ID)
            .from(OBSERVATION_PLOTS)
            .where(OBSERVATION_PLOTS.OBSERVATION_ID.eq(targetObservationId))
            .fetchSet(OBSERVATION_PLOTS.MONITORING_PLOT_ID),
        "Target observation plots",
    )
    assertEquals(
        2,
        dslContext.fetchValue(
            OBSERVED_SITE_SPECIES_TOTALS.TOTAL_LIVE,
            OBSERVED_SITE_SPECIES_TOTALS.OBSERVATION_ID.eq(targetObservationId)
                .and(OBSERVED_SITE_SPECIES_TOTALS.SPECIES_ID.eq(speciesId)),
        ),
        "Site total live count in target observation",
    )
    val mergedSnapshot =
        ObservationStratumVariabilityRecord(
            configuredPlotCountAtCompletion = 3,
            estimatedPlotCountBest = 2,
            estimatedPlotCountHigh = 2,
            estimatedPlotCountLow = 2,
            measuredVariability = 0.0,
            observationId = targetObservationId,
            plausibleVariabilityHigh = 0.0,
            plausibleVariabilityLow = 0.0,
            sampledPlotCount = 2,
            stratumHistoryId = originalTargetHistoryId,
        )
    assertTableEquals(
        listOf(mergedSnapshot, unaffectedSnapshot),
        "Refresh the affected target snapshot and remove only the source snapshot",
    )
    val latest =
        plantingSiteStore
            .fetchSiteById(siteId, PlantingSiteDepth.Stratum)
            .strata
            .single { it.id == affectedStratumId }
            .latestObservationVariability
    assertEquals(targetObservationId, latest?.observationId, "Site falls back to the merged target")
  }

  @ParameterizedTest
  @CsvSource(
      ",false,None,2",
      "Accepted,false,None,2",
      "Dismissed,false,None,2",
      "SettingsChanged,false,AtCompletion,3",
      "SettingsChanged,false,Backfilled,9",
      "SettingsChanged,false,AfterCompletion,2",
      "SettingsChanged,true,None,2",
  )
  fun `rebuilds a recommendation without reopening a resolved one`(
      expectedResolution: PlotCountRecommendationResolution?,
      editAfterAcceptance: Boolean,
      countHistory: String,
      expectedConfiguredCount: Long,
  ) {
    val siteId = helper.insertPlantedSite()
    val speciesId = inserted.speciesId
    val sourcePlot = insertMonitoringPlot()
    val targetPlot = insertMonitoringPlot()
    val settingsChanged = expectedResolution == PlotCountRecommendationResolution.SettingsChanged
    val accept =
        expectedResolution == PlotCountRecommendationResolution.Accepted || editAfterAcceptance
    val stratumId = inserted.stratumId
    val eventLogService = EventLogService(EventLogStore(clock, dslContext, jacksonObjectMapper()))
    if (countHistory != "Backfilled") {
      eventPublisher.register<StratumPlotSelectionSettingsChangedEvent>(eventLogService::on)
    }
    val editTemporaryCount: (StratumPlotCounts) -> StratumPlotCounts = {
      it.copy(numTemporaryPlots = 2)
    }
    if (countHistory == "AtCompletion") {
      plantingSiteStore.updatePlotSelectionSettings(
          siteId,
          PlotPrecisionLevel.Medium,
          mapOf(stratumId to mapOf(ObservationType.Monitoring to editTemporaryCount)),
      )
    }
    val targetId = insertObservation()
    insertObservationRequestedSubstratum()
    completePermanentPlot(targetId, targetPlot, speciesId, 1)

    clock.instant = Instant.ofEpochSecond(1)
    if (countHistory == "Backfilled") {
      plantingSiteStore.updatePlotSelectionSettings(
          siteId,
          PlotPrecisionLevel.Medium,
          mapOf(stratumId to mapOf(ObservationType.Monitoring to editTemporaryCount)),
      )
      val backfill =
          javaClass
              .getResource(
                  "/db/migration/2026/11/V20261117.2332__StratumPlotSelectionSettingsEvents.sql"
              )!!
              .readText()
      dslContext.execute(backfill.substringAfter(';'))
      eventPublisher.register<StratumPlotSelectionSettingsChangedEvent>(eventLogService::on)
    } else if (countHistory == "AfterCompletion") {
      plantingSiteStore.updatePlotSelectionSettings(
          siteId,
          PlotPrecisionLevel.Medium,
          mapOf(stratumId to mapOf(ObservationType.Monitoring to editTemporaryCount)),
      )
    }

    val snapshots = OBSERVATION_STRATUM_VARIABILITY
    val acceptedTime = clock.instant()
    if (accept || expectedResolution == PlotCountRecommendationResolution.Dismissed) {
      dslContext.fetchSingle(snapshots).apply {
        measuredVariability = 50.0
        recommendedPlotCount = 9
        update()
      }
      if (accept) {
        plantingSiteStore.acceptPlotCountRecommendation(siteId, stratumId, targetId)
      } else {
        plantingSiteStore.dismissPlotCountRecommendation(siteId, stratumId, targetId)
      }
    } else {
      dslContext.deleteFrom(snapshots).where(snapshots.OBSERVATION_ID.eq(targetId)).execute()
    }
    clock.instant = Instant.ofEpochSecond(2)
    if (settingsChanged) {
      plantingSiteStore.updatePlotSelectionSettings(
          siteId,
          PlotPrecisionLevel.Medium,
          mapOf(
              stratumId to
                  mapOf(
                      ObservationType.Monitoring to
                          {
                            it.copy(errorMargin = BigDecimal.TEN, numTemporaryPlots = 8)
                          }
                  )
          ),
      )
    }
    val sourceId = insertObservation()
    insertObservationRequestedSubstratum()
    completePermanentPlot(sourceId, sourcePlot, speciesId, 3)

    service.mergeObservations(sourceId, targetId)

    val snapshot = dslContext.fetchSingle(snapshots)
    assertEquals(
        expectedConfiguredCount,
        snapshot.configuredPlotCountAtCompletion,
        "Configured plot count at target completion",
    )
    assertEquals(
        if (settingsChanged) 136L else 61L,
        snapshot.recommendedPlotCount,
        "Recomputed count",
    )
    assertEquals(
        expectedResolution,
        snapshot.recommendationResolutionId,
        "Recommendation resolution",
    )
    val resolvedTime =
        when (expectedResolution) {
          null -> null
          PlotCountRecommendationResolution.SettingsChanged -> clock.instant()
          else -> acceptedTime
        }
    assertEquals(resolvedTime, snapshot.resolvedTime, "Resolution time")
  }

  @Test
  fun `conflicting plot overwrites target media and deletes the old target files`() {
    val plantingSiteId = helper.insertPlantedSite(plantNumPermanentPlots = 2)
    val speciesId = inserted.speciesId
    val plotId = insertMonitoringPlot()
    val sourceObservationId = insertObservation()
    insertObservationRequestedSubstratum()
    val targetObservationId = insertObservation()
    insertObservationRequestedSubstratum()

    completePermanentPlot(targetObservationId, plotId, speciesId, 1)
    completePermanentPlot(sourceObservationId, plotId, speciesId, 2)

    val targetFileId = insertFile()
    insertObservationMediaFile(fileId = targetFileId, observationId = targetObservationId)
    val sourceFileId = insertFile()
    insertObservationMediaFile(fileId = sourceFileId, observationId = sourceObservationId)

    service.mergeObservations(sourceObservationId, targetObservationId)

    assertEquals(
        listOf(sourceFileId),
        dslContext
            .select(OBSERVATION_MEDIA_FILES.FILE_ID)
            .from(OBSERVATION_MEDIA_FILES)
            .where(OBSERVATION_MEDIA_FILES.OBSERVATION_ID.eq(targetObservationId))
            .fetch(OBSERVATION_MEDIA_FILES.FILE_ID),
        "Target media files after merge",
    )
    eventPublisher.assertEventPublished(FileReferenceDeletedEvent(targetFileId))
    eventPublisher.assertEventPublished(
        ObservationMediaFileDeletedEvent(
            targetFileId,
            plotId,
            targetObservationId,
            inserted.organizationId,
            plantingSiteId,
        )
    )
  }

  @Test
  fun `a plot overwritten across maps refreshes the stratum it leaves and the stratum it joins`() {
    helper.insertPlantedSite()
    val oldStratumHistoryId = inserted.stratumHistoryId
    val overwrittenPlot = insertMonitoringPlot()
    val remainingPlot = insertMonitoringPlot()
    insertStratum(plantNumPermanentPlots = 1, plantNumTemporaryPlots = 1, x = 3)
    insertSubstratum(x = 3)
    val joiningStratumHistoryId = inserted.stratumHistoryId
    val existingPlot = insertMonitoringPlot()

    val targetId = insertObservation(completedTime = clock.instant())
    listOf(overwrittenPlot, remainingPlot, existingPlot).forEach { plotId ->
      insertObservationPlot(completedBy = user.userId, monitoringPlotId = plotId)
    }
    insertObservationStratumVariability(
        configuredPlotCountAtCompletion = 2,
        sampledPlotCount = 2,
        stratumHistoryId = oldStratumHistoryId,
    )
    insertObservationStratumVariability(
        configuredPlotCountAtCompletion = 2,
        sampledPlotCount = 1,
        stratumHistoryId = joiningStratumHistoryId,
    )

    clock.instant = Instant.ofEpochSecond(1)
    insertPlantingSiteHistory()
    insertStratumHistory()
    insertSubstratumHistory()
    insertMonitoringPlotHistory(monitoringPlotId = overwrittenPlot)
    val sourceId = insertObservation(completedTime = clock.instant())
    insertObservationPlot(completedBy = user.userId, monitoringPlotId = overwrittenPlot)

    service.mergeObservations(sourceId, targetId)

    assertTableEquals(
        listOf(
            ObservationStratumVariabilityRecord(
                configuredPlotCountAtCompletion = 2,
                observationId = targetId,
                sampledPlotCount = 1,
                stratumHistoryId = oldStratumHistoryId,
            ),
            ObservationStratumVariabilityRecord(
                configuredPlotCountAtCompletion = 2,
                observationId = targetId,
                sampledPlotCount = 2,
                stratumHistoryId = joiningStratumHistoryId,
            ),
        ),
        "The overwritten plot counts only in the stratum from its incoming map",
    )
  }

  @Test
  fun `recalculates survival rate for the target observation`() {
    helper.insertPlantedSite(plantNumPermanentPlots = 2)
    val speciesId = inserted.speciesId
    val plotId = insertMonitoringPlot()
    val sourceObservationId = insertObservation()
    insertObservationRequestedSubstratum()
    val targetObservationId = insertObservation()
    insertObservationRequestedSubstratum()

    // The plot's t0 baseline density was 11 plants/ha; the source observation recorded one live
    // plant in the permanent plot. After the merge the plot moves to the target, so the survival
    // rate should be recalculated for the target as 100 * 1 / 11.
    completePermanentPlot(sourceObservationId, plotId, speciesId, 1)
    insertPlotT0Density(
        monitoringPlotId = plotId,
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(11).toPlantsPerHectare(),
    )

    service.mergeObservations(sourceObservationId, targetObservationId)
    recalculator.recalculateAllSites()

    assertEquals(
        (100.0 / 11).roundToInt(),
        dslContext.fetchValue(
            OBSERVED_SITE_SPECIES_TOTALS.SURVIVAL_RATE,
            OBSERVED_SITE_SPECIES_TOTALS.OBSERVATION_ID.eq(targetObservationId)
                .and(OBSERVED_SITE_SPECIES_TOTALS.SPECIES_ID.eq(speciesId)),
        ),
        "Target site survival rate after merge",
    )
    assertTableEmpty(OBSERVATION_STRATUM_VARIABILITY)
  }

  @Test
  fun `cannot merge an observation into itself`() {
    val plantingSiteId = insertPlantingSite()
    val observationId = insertObservation(plantingSiteId = plantingSiteId)
    assertThrows<ObservationMergeNotAllowedException> {
      service.mergeObservations(observationId, observationId)
    }
  }

  @Test
  fun `cannot merge observations from different planting sites`() {
    insertPlantingSite()
    val source = insertObservation()
    insertPlantingSite()
    val target = insertObservation()

    assertThrows<ObservationMergeNotAllowedException> { service.mergeObservations(source, target) }
  }

  @Test
  fun `cannot merge ad-hoc observations`() {
    insertPlantingSite()
    val source = insertObservation(isAdHoc = true)
    val target = insertObservation(isAdHoc = true)
    assertThrows<ObservationMergeNotAllowedException> { service.mergeObservations(source, target) }
  }

  @Test
  fun `cannot merge biomass observations`() {
    insertPlantingSite()
    val source = insertObservation(observationType = ObservationType.BiomassMeasurements)
    val target = insertObservation(observationType = ObservationType.BiomassMeasurements)

    assertThrows<ObservationMergeNotAllowedException> { service.mergeObservations(source, target) }
  }

  @Test
  fun `cannot merge upcoming observations`() {
    helper.insertPlantedSite(plantNumPermanentPlots = 2)
    val speciesId = inserted.speciesId
    val plotId = insertMonitoringPlot()
    val sourceObservationId = insertObservation()
    insertObservationRequestedSubstratum()
    completePermanentPlot(sourceObservationId, plotId, speciesId, 1)

    val targetObservationId = insertObservation(state = ObservationState.Upcoming)

    assertThrows<ObservationMergeNotAllowedException> {
      service.mergeObservations(sourceObservationId, targetObservationId)
    }

    assertNotNull(
        observationsDao.fetchOneById(sourceObservationId),
        "Source observation should not be deleted",
    )
  }

  /**
   * Adds [plotId] to [observationId] as a permanent completed plot with [liveCount] live plants.
   */
  private fun completePermanentPlot(
      observationId: ObservationId,
      plotId: MonitoringPlotId,
      speciesId: SpeciesId,
      liveCount: Int,
  ) {
    insertObservationPlot(
        observationId = observationId,
        monitoringPlotId = plotId,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        isPermanent = true,
    )
    observationStore.completePlot(
        observationId = observationId,
        monitoringPlotId = plotId,
        conditions = emptySet(),
        notes = null,
        observedTime = Instant.EPOCH,
        plants =
            List(liveCount) {
              RecordedPlantsRow(
                  certaintyId = RecordedSpeciesCertainty.Known,
                  gpsCoordinates = point(1),
                  speciesId = speciesId,
                  statusId = RecordedPlantStatus.Live,
              )
            },
    )
  }
}
