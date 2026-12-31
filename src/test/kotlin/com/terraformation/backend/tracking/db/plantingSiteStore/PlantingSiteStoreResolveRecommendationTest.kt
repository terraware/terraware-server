package com.terraformation.backend.tracking.db.plantingSiteStore

import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlotCountRecommendationResolution
import com.terraformation.backend.db.tracking.PlotPrecisionLevel
import com.terraformation.backend.db.tracking.PlotSelectionMode
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_STRATUM_VARIABILITY
import com.terraformation.backend.db.tracking.tables.references.STRATUM_PLOT_SELECTION_PARAMETERS
import com.terraformation.backend.tracking.db.AcceleratorPlotSettingsNotEditableException
import com.terraformation.backend.tracking.db.ObservationResultsStoreV2
import com.terraformation.backend.tracking.db.PlotCountRecommendationNotAvailableException
import com.terraformation.backend.tracking.db.StratumNotFoundException
import com.terraformation.backend.tracking.event.PlantingSitePlotCountsUpdatedEvent
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEvent
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEventSource
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEventValues
import com.terraformation.backend.tracking.model.ObservationPlotCountRecommendation
import com.terraformation.backend.tracking.model.ObservationResultsDepth
import com.terraformation.backend.tracking.model.PlantingSiteDepth
import com.terraformation.backend.tracking.model.PlotCountRecommendationType
import io.mockk.every
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.security.access.AccessDeniedException

internal class PlantingSiteStoreResolveRecommendationTest : BasePlantingSiteStoreTest() {
  private val resultsStore by lazy { ObservationResultsStoreV2(dslContext) }

  @BeforeEach
  fun setUpRecommendation() {
    every { user.canReadObservation(any()) } returns true
    insertPlantingSite()
    insertStratum(name = "Test stratum")
    insertSubstratum()
    insertMonitoringPlot()
    insertObservation(completedTime = Instant.ofEpochSecond(10))
    insertObservationPlot(completedBy = user.userId)
    insertObservationStratumVariability(
        sampledPlotCount = 5,
        measuredVariability = 40.0,
        plausibleVariabilityLow = 30.0,
        plausibleVariabilityHigh = 80.0,
        configuredPlotCountAtCompletion = 8,
        estimatedPlotCountLow = 10,
        estimatedPlotCountBest = 20,
        estimatedPlotCountHigh = 75,
        recommendedPlotCount = 20,
    )
  }

  @Test
  fun `dismissal records actor and time and exposes resolution on the recommendation`() {
    val settings = dslContext.fetch(STRATUM_PLOT_SELECTION_PARAMETERS)
    val expected =
        dslContext.fetchSingle(OBSERVATION_STRATUM_VARIABILITY).apply {
          recommendationResolutionId = PlotCountRecommendationResolution.Dismissed
          resolvedBy = user.userId
          resolvedTime = clock.instant()
        }

    store.dismissPlotCountRecommendation(
        inserted.plantingSiteId,
        inserted.stratumId,
        inserted.observationId,
    )

    assertTableEquals(expected, "Dismissal records its resolution, actor and time")
    assertTableEquals(settings, "Dismissal does not change plot settings")
    val siteVariability =
        store
            .fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
            .strata
            .single()
            .latestObservationVariability!!
    val observationVariability =
        resultsStore
            .fetchOneById(inserted.observationId, ObservationResultsDepth.Stratum)
            .strata
            .single()
            .variability!!
    assertEquals(
        ObservationPlotCountRecommendation(
            PlotCountRecommendationType.Increase,
            20,
            PlotCountRecommendationResolution.Dismissed,
        ),
        siteVariability.recommendation,
        "Site retains the dismissed recommendation",
    )
    assertEquals(
        siteVariability,
        observationVariability,
        "Historical recommendation has the same resolution",
    )
    assertThrows<PlotCountRecommendationNotAvailableException> {
      store.dismissPlotCountRecommendation(
          inserted.plantingSiteId,
          inserted.stratumId,
          inserted.observationId,
      )
    }
    assertThrows<PlotCountRecommendationNotAvailableException> {
      store.acceptPlotCountRecommendation(
          inserted.plantingSiteId,
          inserted.stratumId,
          inserted.observationId,
      )
    }

    insertObservation(completedTime = Instant.ofEpochSecond(20))
    insertObservationStratumVariability(
        sampledPlotCount = 5,
        configuredPlotCountAtCompletion = 8,
        recommendedPlotCount = 20,
    )
    assertEquals(
        20L,
        store
            .fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
            .strata
            .single()
            .latestObservationVariability!!
            .recommendation!!
            .recommendedPlotCount,
        "A new snapshot has its own unresolved recommendation",
    )
  }

  @Test
  fun `rejects stale snapshot and latest snapshot without recommendation`() {
    val previousObservation = inserted.observationId
    insertObservation(completedTime = Instant.ofEpochSecond(20))
    insertObservationStratumVariability(sampledPlotCount = 1)
    listOf(previousObservation, inserted.observationId).forEach { observationId ->
      assertThrows<PlotCountRecommendationNotAvailableException> {
        store.dismissPlotCountRecommendation(
            inserted.plantingSiteId,
            inserted.stratumId,
            observationId,
        )
      }
      assertThrows<PlotCountRecommendationNotAvailableException> {
        store.acceptPlotCountRecommendation(
            inserted.plantingSiteId,
            inserted.stratumId,
            observationId,
        )
      }
    }
  }

  @Test
  fun `resolution requires site update permission`() {
    every { user.canUpdatePlantingSite(any()) } returns false
    assertThrows<AccessDeniedException> {
      store.dismissPlotCountRecommendation(
          inserted.plantingSiteId,
          inserted.stratumId,
          inserted.observationId,
      )
    }
    assertThrows<AccessDeniedException> {
      store.acceptPlotCountRecommendation(
          inserted.plantingSiteId,
          inserted.stratumId,
          inserted.observationId,
      )
    }
  }

  @Test
  fun `resolution rejects accelerator sites`() {
    val before = dslContext.fetch(OBSERVATION_STRATUM_VARIABILITY)
    insertProject()
    insertProjectAcceleratorDetails()
    plantingSitesDao.update(
        plantingSitesDao
            .fetchOneById(inserted.plantingSiteId)!!
            .copy(projectId = inserted.projectId)
    )
    assertThrows<AcceleratorPlotSettingsNotEditableException> {
      store.dismissPlotCountRecommendation(
          inserted.plantingSiteId,
          inserted.stratumId,
          inserted.observationId,
      )
    }
    assertThrows<AcceleratorPlotSettingsNotEditableException> {
      store.acceptPlotCountRecommendation(
          inserted.plantingSiteId,
          inserted.stratumId,
          inserted.observationId,
      )
    }
    assertTableEquals(before, "Accelerator rejection does not resolve any variability")
  }

  @Test
  fun `resolution rejects strata outside the site`() {
    insertPlantingSite()
    assertThrows<StratumNotFoundException> {
      store.dismissPlotCountRecommendation(
          inserted.plantingSiteId,
          inserted.stratumId,
          inserted.observationId,
      )
    }
    assertThrows<StratumNotFoundException> {
      store.acceptPlotCountRecommendation(
          inserted.plantingSiteId,
          inserted.stratumId,
          inserted.observationId,
      )
    }
  }

  @Test
  fun `Monitoring user edits mark the pending recommendation as resolved`() {
    val expected = dslContext.fetchSingle(OBSERVATION_STRATUM_VARIABILITY)
    clock.instant = Instant.ofEpochSecond(100)
    expected.recommendationResolutionId = PlotCountRecommendationResolution.SettingsChanged
    expected.resolvedBy = user.userId
    expected.resolvedTime = clock.instant()

    store.updatePlotSelectionSettings(
        inserted.plantingSiteId,
        PlotPrecisionLevel.Medium,
        mapOf(
            inserted.stratumId to
                mapOf(ObservationType.Monitoring to { it.copy(variance = BigDecimal("2500")) })
        ),
        source = StratumPlotSelectionSettingsChangedEventSource.UserEdit,
    )

    assertTableEquals(expected, "Monitoring edits record SettingsChanged, the user and time")
    val recommendation =
        store
            .fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
            .strata
            .single()
            .latestObservationVariability!!
            .recommendation
    assertEquals(
        PlotCountRecommendationResolution.SettingsChanged,
        recommendation?.resolution,
        "Changing settings resolves the recommendation",
    )
  }

  @Test
  fun `acceptance settings updates do not clear the recommendation`() {
    val expected = dslContext.fetchSingle(OBSERVATION_STRATUM_VARIABILITY)
    val initialRecommendation =
        store
            .fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
            .strata
            .single()
            .latestObservationVariability!!
            .recommendation

    store.updatePlotSelectionSettings(
        inserted.plantingSiteId,
        PlotPrecisionLevel.Medium,
        mapOf(
            inserted.stratumId to
                mapOf(ObservationType.Monitoring to { it.copy(variance = BigDecimal("2500")) })
        ),
        source = StratumPlotSelectionSettingsChangedEventSource.AcceptedRecommendation,
    )

    assertTableEquals(expected, "Settings edit preserves the pending recommendation")
    val recommendation =
        store
            .fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
            .strata
            .single()
            .latestObservationVariability!!
            .recommendation
    assertEquals(initialRecommendation, recommendation, "Recommendation remains visible")
  }

  @Test
  fun `unchanged Monitoring settings preserve the recommendation`() {
    val expected = dslContext.fetchSingle(OBSERVATION_STRATUM_VARIABILITY)
    val initialRecommendation =
        store
            .fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
            .strata
            .single()
            .latestObservationVariability!!
            .recommendation

    store.updatePlotSelectionSettings(
        inserted.plantingSiteId,
        PlotPrecisionLevel.Medium,
        mapOf(inserted.stratumId to mapOf(ObservationType.Monitoring to { it })),
        source = StratumPlotSelectionSettingsChangedEventSource.UserEdit,
    )

    assertTableEquals(expected, "Settings edit preserves the pending recommendation")
    val recommendation =
        store
            .fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
            .strata
            .single()
            .latestObservationVariability!!
            .recommendation
    assertEquals(initialRecommendation, recommendation, "Recommendation remains visible")
  }

  @Test
  fun `non-Monitoring settings edits preserve the recommendation`() {
    val expected = dslContext.fetchSingle(OBSERVATION_STRATUM_VARIABILITY)
    val initialRecommendation =
        store
            .fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
            .strata
            .single()
            .latestObservationVariability!!
            .recommendation

    store.updatePlotSelectionSettings(
        inserted.plantingSiteId,
        PlotPrecisionLevel.Medium,
        mapOf(
            inserted.stratumId to
                mapOf(
                    ObservationType.BiomassMeasurements to
                        {
                          it.copy(variance = BigDecimal("2500"))
                        }
                )
        ),
        source = StratumPlotSelectionSettingsChangedEventSource.UserEdit,
    )

    assertTableEquals(expected, "Settings edit preserves the pending recommendation")
    val recommendation =
        store
            .fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
            .strata
            .single()
            .latestObservationVariability!!
            .recommendation
    assertEquals(initialRecommendation, recommendation, "Recommendation remains visible")
  }

  @Test
  fun `admin rename preserves precision settings and count changes clear recommendations`() {
    val expected = dslContext.fetchSingle(OBSERVATION_STRATUM_VARIABILITY)
    val monitoring =
        store
            .fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
            .strata
            .single()
            .plantPlotCounts

    val settings = dslContext.fetch(STRATUM_PLOT_SELECTION_PARAMETERS)
    val submitted =
        monitoring.copy(
            customVariance = monitoring.variance,
            mode = PlotSelectionMode.Custom,
            plotPrecisionLevel = null,
        )
    store.updateStratum(inserted.stratumId, mapOf(ObservationType.Monitoring to submitted)) {
      it.copy(name = "Renamed stratum")
    }

    assertTableEquals(settings, "Rename-only admin edit preserves mode and precision level")
    assertEquals(
        "Renamed stratum",
        strataDao.fetchOneById(inserted.stratumId)!!.name,
        "Stratum name",
    )
    assertTableEquals(
        expected,
        "Unchanged admin Monitoring settings preserve the recommendation",
    )
    clock.instant = Instant.ofEpochSecond(100)
    expected.recommendationResolutionId = PlotCountRecommendationResolution.SettingsChanged
    expected.resolvedBy = user.userId
    expected.resolvedTime = clock.instant()

    store.updateStratum(
        inserted.stratumId,
        mapOf(
            ObservationType.Monitoring to
                submitted.copy(numPermanentPlots = monitoring.numPermanentPlots + 1)
        ),
    ) {
      it
    }

    assertTableEquals(
        expected,
        "Admin Monitoring edits record SettingsChanged, the user and time",
    )
    settings
        .single { it.observationTypeId == ObservationType.Monitoring }
        .apply {
          customVariance = monitoring.variance
          plotSelectionModeId = PlotSelectionMode.Custom
          plotPrecisionLevelId = null
          numPermanentPlots = monitoring.numPermanentPlots + 1
        }
    assertTableEquals(settings, "Changed counts save the submitted Custom mode")
  }

  @Test
  fun `settings edits clear only the latest pending recommendation`() {
    insertObservation(completedTime = Instant.ofEpochSecond(20))
    insertObservationStratumVariability(
        sampledPlotCount = 5,
        configuredPlotCountAtCompletion = 8,
        recommendedPlotCount = 20L,
    )
    val expected = dslContext.fetch(OBSERVATION_STRATUM_VARIABILITY)
    clock.instant = Instant.ofEpochSecond(100)
    expected
        .single { it.observationId == inserted.observationId }
        .apply {
          recommendationResolutionId = PlotCountRecommendationResolution.SettingsChanged
          resolvedBy = user.userId
          resolvedTime = clock.instant()
        }

    store.updatePlotSelectionSettings(
        inserted.plantingSiteId,
        PlotPrecisionLevel.Medium,
        mapOf(
            inserted.stratumId to
                mapOf(ObservationType.Monitoring to { it.copy(variance = BigDecimal("2500")) })
        ),
    )

    assertTableEquals(expected, "Only the latest pending recommendation is resolved")
  }

  @Test
  fun `settings edits preserve an already resolved latest recommendation`() {
    insertObservation(completedTime = Instant.ofEpochSecond(20))
    insertObservationStratumVariability(
        sampledPlotCount = 5,
        configuredPlotCountAtCompletion = 8,
        recommendedPlotCount = 20L,
    )
    store.dismissPlotCountRecommendation(
        inserted.plantingSiteId,
        inserted.stratumId,
        inserted.observationId,
    )
    val expected = dslContext.fetch(OBSERVATION_STRATUM_VARIABILITY)

    store.updatePlotSelectionSettings(
        inserted.plantingSiteId,
        PlotPrecisionLevel.Medium,
        mapOf(
            inserted.stratumId to
                mapOf(ObservationType.Monitoring to { it.copy(variance = BigDecimal("2500")) })
        ),
    )

    assertTableEquals(
        expected,
        "Resolved latest recommendation and historical snapshot remain unchanged",
    )
  }

  @Test
  fun `settings edits leave snapshots unchanged when the latest has no recommendation`() {
    insertObservation(completedTime = Instant.ofEpochSecond(20))
    insertObservationStratumVariability(
        sampledPlotCount = 5,
        configuredPlotCountAtCompletion = 8,
        recommendedPlotCount = null,
    )
    val expected = dslContext.fetch(OBSERVATION_STRATUM_VARIABILITY)

    store.updatePlotSelectionSettings(
        inserted.plantingSiteId,
        PlotPrecisionLevel.Medium,
        mapOf(
            inserted.stratumId to
                mapOf(ObservationType.Monitoring to { it.copy(variance = BigDecimal("2500")) })
        ),
    )

    assertTableEquals(
        expected,
        "Latest snapshot without a recommendation and historical snapshot remain unchanged",
    )
  }

  @ParameterizedTest
  @CsvSource(
      "PrecisionLevel, 40.1234, 80, 8, 20, 1.645, 10, 1609.88722756, 33, 11",
      "Custom, 40, 80, 100, 75, 1.282, 20, 6400.00, 20, 7",
      "Custom, 250, 300, 8, 20, 1.645, 10, 40000, 812, 271",
      "Custom, 0, 0, 100, 2, 1.645, 10, 1, 1, 1",
  )
  fun `acceptance uses measured increase or conservative decrease and preserves statistical settings`(
      mode: PlotSelectionMode,
      measured: Double,
      high: Double,
      configured: Long,
      recommended: Long,
      studentsT: BigDecimal,
      margin: BigDecimal,
      variance: BigDecimal,
      permanent: Int,
      temporary: Int,
  ) {
    val snapshot = dslContext.fetchSingle(OBSERVATION_STRATUM_VARIABILITY)
    snapshot.measuredVariability = measured
    snapshot.plausibleVariabilityHigh = high
    snapshot.configuredPlotCountAtCompletion = configured
    snapshot.recommendedPlotCount = recommended
    snapshot.update()
    store.updatePlotSelectionSettings(
        inserted.plantingSiteId,
        PlotPrecisionLevel.Medium,
        mapOf(
            inserted.stratumId to
                mapOf(
                    ObservationType.Monitoring to
                        { current ->
                          current.copy(
                              customVariance =
                                  BigDecimal("625").takeIf { mode == PlotSelectionMode.Custom },
                              mode = mode,
                              plotPrecisionLevel =
                                  if (mode == PlotSelectionMode.PrecisionLevel) {
                                    PlotPrecisionLevel.Medium
                                  } else {
                                    null
                                  },
                              studentsT = studentsT,
                              errorMargin = margin,
                          )
                        }
                )
        ),
        source = StratumPlotSelectionSettingsChangedEventSource.AcceptedRecommendation,
    )
    val expectedSettings =
        dslContext.fetch(STRATUM_PLOT_SELECTION_PARAMETERS).onEach { parameters ->
          if (parameters.observationTypeId == ObservationType.Monitoring) {
            parameters.customVariance = variance.takeIf { mode == PlotSelectionMode.Custom }
            parameters.variance = variance
            parameters.numPermanentPlots = permanent
            parameters.numTemporaryPlots = temporary
          }
        }
    val before =
        store
            .fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
            .strata
            .single()
            .plantPlotCounts
    val after =
        before.copy(
            customVariance = variance.takeIf { mode == PlotSelectionMode.Custom },
            variance = variance,
            numPermanentPlots = permanent,
            numTemporaryPlots = temporary,
        )
    eventPublisher.clear()
    clock.instant = Instant.ofEpochSecond(100)
    snapshot.recommendationResolutionId = PlotCountRecommendationResolution.Accepted
    snapshot.resolvedBy = user.userId
    snapshot.resolvedTime = clock.instant()

    store.acceptPlotCountRecommendation(
        inserted.plantingSiteId,
        inserted.stratumId,
        inserted.observationId,
    )

    assertTableEquals(
        expectedSettings,
        "Acceptance preserves mode and precision level and updates Monitoring variances and counts",
    )
    assertTableEquals(snapshot, "Acceptance records its resolution, actor and time")
    eventPublisher.assertEventPublished(
        PlantingSitePlotCountsUpdatedEvent(
            inserted.plantingSiteId,
            mapOf(inserted.stratumId to setOf(ObservationType.Monitoring)),
        ),
        "Changed plot counts trigger observation reassignment",
    )
    val siteVariability =
        store
            .fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
            .strata
            .single()
            .latestObservationVariability!!
    val recommendation = siteVariability.recommendation!!
    assertEquals(recommended, recommendation.recommendedPlotCount, "Original recommended count")
    assertEquals(
        PlotCountRecommendationResolution.Accepted,
        recommendation.resolution,
        "Site retains the accepted recommendation",
    )
    eventPublisher.assertEventPublished(
        StratumPlotSelectionSettingsChangedEvent(
            organizationId = organizationId,
            plantingSiteId = inserted.plantingSiteId,
            stratumId = inserted.stratumId,
            stratumName = "Test stratum",
            observationType = ObservationType.Monitoring,
            source = StratumPlotSelectionSettingsChangedEventSource.AcceptedRecommendation,
            observationId = inserted.observationId,
            measuredVariability = BigDecimal.valueOf(measured),
            changedFrom =
                StratumPlotSelectionSettingsChangedEventValues(
                    expectedPrecision = before.expectedPrecision,
                    variance = before.effectiveVariance,
                ),
            changedTo =
                StratumPlotSelectionSettingsChangedEventValues(
                    expectedPrecision = after.expectedPrecision,
                    variance = variance,
                ),
            numPermanentPlots = permanent,
            numTemporaryPlots = temporary,
        ),
        "Acceptance history records settings changes and observation metadata",
    )
    assertThrows<PlotCountRecommendationNotAvailableException> {
      store.acceptPlotCountRecommendation(
          inserted.plantingSiteId,
          inserted.stratumId,
          inserted.observationId,
      )
    }
  }

  @Test
  fun `acceptance resolves without history when settings already match the recommendation`() {
    val site = store.fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
    store.updatePlotSelectionSettings(
        inserted.plantingSiteId,
        site.defaultPlotPrecisionLevel,
        mapOf(
            inserted.stratumId to
                mapOf(
                    ObservationType.Monitoring to
                        { current ->
                          current
                              .copy(
                                  customVariance = BigDecimal("1600.00"),
                                  mode = PlotSelectionMode.Custom,
                                  plotPrecisionLevel = null,
                                  variance = BigDecimal("1600.00"),
                              )
                              .recalculatePlotCounts(ObservationType.Monitoring)
                        }
                )
        ),
        source = StratumPlotSelectionSettingsChangedEventSource.AcceptedRecommendation,
    )
    val settings = dslContext.fetch(STRATUM_PLOT_SELECTION_PARAMETERS)
    val expectedVariability =
        dslContext.fetchSingle(OBSERVATION_STRATUM_VARIABILITY).apply {
          recommendationResolutionId = PlotCountRecommendationResolution.Accepted
          resolvedBy = user.userId
          resolvedTime = clock.instant()
        }
    eventPublisher.clear()

    store.acceptPlotCountRecommendation(
        inserted.plantingSiteId,
        inserted.stratumId,
        inserted.observationId,
    )

    assertTableEquals(settings, "Matching settings remain unchanged")
    eventPublisher.assertEventNotPublished<PlantingSitePlotCountsUpdatedEvent>(
        "Matching counts do not trigger observation reassignment"
    )
    assertTableEquals(
        expectedVariability,
        "Matching settings still record the acceptance resolution, actor and time",
    )
    eventPublisher.assertEventNotPublished<StratumPlotSelectionSettingsChangedEvent>(
        "Matching settings do not record settings history"
    )
  }

  @Test
  fun `acceptance rejects direct mode`() {
    val site = store.fetchSiteById(inserted.plantingSiteId, PlantingSiteDepth.Stratum)
    store.updatePlotSelectionSettings(
        inserted.plantingSiteId,
        site.defaultPlotPrecisionLevel,
        mapOf(
            inserted.stratumId to
                mapOf(
                    ObservationType.Monitoring to
                        {
                          it.copy(mode = PlotSelectionMode.Direct, plotPrecisionLevel = null)
                        }
                )
        ),
        source = StratumPlotSelectionSettingsChangedEventSource.AcceptedRecommendation,
    )
    assertThrows<PlotCountRecommendationNotAvailableException> {
      store.acceptPlotCountRecommendation(
          inserted.plantingSiteId,
          inserted.stratumId,
          inserted.observationId,
      )
    }
  }
}
