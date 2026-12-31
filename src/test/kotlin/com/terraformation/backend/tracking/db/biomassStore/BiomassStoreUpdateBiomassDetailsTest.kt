package com.terraformation.backend.tracking.db.biomassStore

import com.terraformation.backend.db.tracking.BiomassForestType
import com.terraformation.backend.db.tracking.MangroveTide
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.SoilType
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_DETAILS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOT_RESULTS
import com.terraformation.backend.tracking.event.BiomassDetailsUpdatedEvent
import com.terraformation.backend.tracking.event.BiomassDetailsUpdatedEventValues
import io.mockk.every
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.security.access.AccessDeniedException

class BiomassStoreUpdateBiomassDetailsTest : BaseBiomassStoreTest() {
  @BeforeEach
  fun setUpBiomassDetails() {
    insertStratum()
    insertSubstratum()
    insertMonitoringPlot(isAdHoc = true)
    insertObservation(isAdHoc = true, observationType = ObservationType.BiomassMeasurements)
    insertObservationPlot(completedBy = user.userId)
    insertObservationBiomassDetails(
        description = "Original description",
        herbaceousCoverPercent = 10,
        smallTreesCountLow = 1,
        smallTreesCountHigh = 4,
        soilAssessment = "Original soil assessment",
        soilType = SoilType.Loam,
    )
  }

  @ParameterizedTest
  @EnumSource(ObservationType::class, names = ["BiomassMeasurements", "BaselineSurvey"])
  fun `updates editable fields for terrestrial observation`(type: ObservationType) {
    observationsDao.update(
        observationsDao.fetchOneById(inserted.observationId)!!.copy(observationTypeId = type)
    )
    val plot = dslContext.fetchSingle(OBSERVATION_PLOTS)
    val before = dslContext.fetchSingle(OBSERVATION_BIOMASS_DETAILS)

    store.updateBiomassDetails(inserted.observationId, inserted.monitoringPlotId) {
      it.copy(
          description = "New description",
          herbaceousCoverPercent = 13,
          ph = BigDecimal.ONE,
          salinityPpt = BigDecimal.ONE,
          smallTreeCountRange = 5 to 9,
          soilAssessment = "New soil assessment",
          soilType = SoilType.LoamySand,
          tide = MangroveTide.Low,
          tideTime = Instant.EPOCH,
          waterDepthCm = 1,
      )
    }

    // Updates to mangrove-only values should be ignored
    val expected =
        before.copy().apply {
          herbaceousCoverPercent = 13
          smallTreesCountLow = 5
          smallTreesCountHigh = 9
        }

    assertTableEquals(expected)
    assertTableEquals(
        plot.copy().apply {
          description = "New description"
          soilAssessment = "New soil assessment"
          soilTypeId = SoilType.LoamySand
        }
    )

    eventPublisher.assertEventPublished(
        BiomassDetailsUpdatedEvent(
            changedFrom =
                BiomassDetailsUpdatedEventValues(
                    description = "Original description",
                    herbaceousCoverPercent = 10,
                    smallTreeCountRange = 1 to 4,
                    soilAssessment = "Original soil assessment",
                    soilType = SoilType.Loam,
                ),
            changedTo =
                BiomassDetailsUpdatedEventValues(
                    description = "New description",
                    herbaceousCoverPercent = 13,
                    smallTreeCountRange = 5 to 9,
                    soilAssessment = "New soil assessment",
                    soilType = SoilType.LoamySand,
                ),
            monitoringPlotId = inserted.monitoringPlotId,
            observationId = inserted.observationId,
            organizationId = inserted.organizationId,
            plantingSiteId = inserted.plantingSiteId,
        )
    )

    assertTrue(plotResultsFlagged(), "Plot results flagged")
  }

  @Test
  fun `can change terrestrial observation to mangrove`() {
    val plot = dslContext.fetchSingle(OBSERVATION_PLOTS)
    val before = dslContext.fetchSingle(OBSERVATION_BIOMASS_DETAILS)

    store.updateBiomassDetails(inserted.observationId, inserted.monitoringPlotId) {
      it.copy(
          description = "New description",
          forestType = BiomassForestType.Mangrove,
          herbaceousCoverPercent = 13,
          ph = BigDecimal.ONE,
          salinityPpt = BigDecimal.TWO,
          smallTreeCountRange = 5 to 9,
          soilAssessment = "New soil assessment",
          tide = MangroveTide.Low,
          tideTime = Instant.EPOCH,
          waterDepthCm = 1,
      )
    }

    val expected =
        before.copy().apply {
          forestTypeId = BiomassForestType.Mangrove
          herbaceousCoverPercent = 13
          ph = BigDecimal.ONE
          salinityPpt = BigDecimal.TWO
          smallTreesCountLow = 5
          smallTreesCountHigh = 9
          tideId = MangroveTide.Low
          tideTime = Instant.EPOCH
          waterDepthCm = 1
        }

    assertTableEquals(expected)
    assertTableEquals(
        plot.copy().apply {
          description = "New description"
          soilAssessment = "New soil assessment"
        }
    )

    eventPublisher.assertEventPublished(
        BiomassDetailsUpdatedEvent(
            changedFrom =
                BiomassDetailsUpdatedEventValues(
                    description = "Original description",
                    forestType = BiomassForestType.Terrestrial,
                    herbaceousCoverPercent = 10,
                    smallTreeCountRange = 1 to 4,
                    soilAssessment = "Original soil assessment",
                ),
            changedTo =
                BiomassDetailsUpdatedEventValues(
                    description = "New description",
                    forestType = BiomassForestType.Mangrove,
                    herbaceousCoverPercent = 13,
                    ph = BigDecimal.ONE,
                    salinity = BigDecimal.TWO,
                    smallTreeCountRange = 5 to 9,
                    soilAssessment = "New soil assessment",
                    tide = MangroveTide.Low,
                    tideTime = Instant.EPOCH,
                    waterDepth = 1,
                ),
            monitoringPlotId = inserted.monitoringPlotId,
            observationId = inserted.observationId,
            organizationId = inserted.organizationId,
            plantingSiteId = inserted.plantingSiteId,
        )
    )
  }

  @Test
  fun `clears mangrove-only values when changing from mangrove to terrestrial`() {
    dslContext.deleteFrom(OBSERVATION_BIOMASS_DETAILS).execute()
    insertObservationBiomassDetails(
        description = "Original description",
        forestType = BiomassForestType.Mangrove,
        herbaceousCoverPercent = 10,
        ph = BigDecimal.ONE,
        salinityPpt = BigDecimal.TWO,
        smallTreesCountLow = 1,
        smallTreesCountHigh = 4,
        soilAssessment = "Original soil assessment",
        tideId = MangroveTide.Low,
        tideTime = Instant.EPOCH,
        waterDepthCm = 1,
    )

    val before = dslContext.fetchSingle(OBSERVATION_BIOMASS_DETAILS)

    store.updateBiomassDetails(inserted.observationId, inserted.monitoringPlotId) {
      it.copy(forestType = BiomassForestType.Terrestrial)
    }

    val expected =
        before.copy().apply {
          forestTypeId = BiomassForestType.Terrestrial
          ph = null
          salinityPpt = null
          tideId = null
          tideTime = null
          waterDepthCm = null
        }

    assertTableEquals(expected)

    eventPublisher.assertEventPublished(
        BiomassDetailsUpdatedEvent(
            changedFrom =
                BiomassDetailsUpdatedEventValues(
                    forestType = BiomassForestType.Mangrove,
                    ph = BigDecimal.ONE,
                    salinity = BigDecimal.TWO,
                    tide = MangroveTide.Low,
                    tideTime = Instant.EPOCH,
                    waterDepth = 1,
                ),
            changedTo =
                BiomassDetailsUpdatedEventValues(forestType = BiomassForestType.Terrestrial),
            monitoringPlotId = inserted.monitoringPlotId,
            observationId = inserted.observationId,
            organizationId = inserted.organizationId,
            plantingSiteId = inserted.plantingSiteId,
        )
    )
  }

  @Test
  fun `updates mangrove-only values`() {
    dslContext.deleteFrom(OBSERVATION_BIOMASS_DETAILS).execute()
    insertObservationBiomassDetails(
        description = "Original description",
        forestType = BiomassForestType.Mangrove,
        herbaceousCoverPercent = 10,
        ph = BigDecimal.ONE,
        salinityPpt = BigDecimal.TWO,
        smallTreesCountLow = 1,
        smallTreesCountHigh = 4,
        soilAssessment = "Original soil assessment",
        tideId = MangroveTide.Low,
        tideTime = Instant.EPOCH,
        waterDepthCm = 1,
    )

    val before = dslContext.fetchSingle(OBSERVATION_BIOMASS_DETAILS)

    store.updateBiomassDetails(inserted.observationId, inserted.monitoringPlotId) {
      it.copy(
          ph = BigDecimal.TEN,
          salinityPpt = BigDecimal.ONE,
          tide = MangroveTide.High,
          tideTime = Instant.ofEpochSecond(120),
          waterDepthCm = 2,
      )
    }

    val expected =
        before.copy().apply {
          ph = BigDecimal.TEN
          salinityPpt = BigDecimal.ONE
          tideId = MangroveTide.High
          tideTime = Instant.ofEpochSecond(120)
          waterDepthCm = 2
        }

    assertTableEquals(expected)

    eventPublisher.assertEventPublished(
        BiomassDetailsUpdatedEvent(
            changedFrom =
                BiomassDetailsUpdatedEventValues(
                    ph = BigDecimal.ONE,
                    salinity = BigDecimal.TWO,
                    tide = MangroveTide.Low,
                    tideTime = Instant.EPOCH,
                    waterDepth = 1,
                ),
            changedTo =
                BiomassDetailsUpdatedEventValues(
                    ph = BigDecimal.TEN,
                    salinity = BigDecimal.ONE,
                    tide = MangroveTide.High,
                    tideTime = Instant.ofEpochSecond(120),
                    waterDepth = 2,
                ),
            monitoringPlotId = inserted.monitoringPlotId,
            observationId = inserted.observationId,
            organizationId = inserted.organizationId,
            plantingSiteId = inserted.plantingSiteId,
        )
    )

    assertFalse(plotResultsFlagged(), "Plot results flagged")
  }

  @Test
  fun `can clear mangrove-only water measurements`() {
    dslContext.deleteFrom(OBSERVATION_BIOMASS_DETAILS).execute()
    insertObservationBiomassDetails(
        description = "Original description",
        forestType = BiomassForestType.Mangrove,
        herbaceousCoverPercent = 10,
        ph = BigDecimal.ONE,
        salinityPpt = BigDecimal.TWO,
        smallTreesCountLow = 1,
        smallTreesCountHigh = 4,
        soilAssessment = "Original soil assessment",
        tideId = MangroveTide.Low,
        tideTime = Instant.EPOCH,
        waterDepthCm = 1,
    )

    val before = dslContext.fetchSingle(OBSERVATION_BIOMASS_DETAILS)

    store.updateBiomassDetails(inserted.observationId, inserted.monitoringPlotId) {
      it.copy(
          ph = null,
          salinityPpt = null,
          tide = null,
          tideTime = null,
          waterDepthCm = null,
      )
    }

    val expected =
        before.copy().apply {
          ph = null
          salinityPpt = null
          tideId = null
          tideTime = null
          waterDepthCm = null
        }

    assertTableEquals(expected)

    eventPublisher.assertEventPublished(
        BiomassDetailsUpdatedEvent(
            changedFrom =
                BiomassDetailsUpdatedEventValues(
                    ph = BigDecimal.ONE,
                    salinity = BigDecimal.TWO,
                    tide = MangroveTide.Low,
                    tideTime = Instant.EPOCH,
                    waterDepth = 1,
                ),
            changedTo = BiomassDetailsUpdatedEventValues(),
            monitoringPlotId = inserted.monitoringPlotId,
            observationId = inserted.observationId,
            organizationId = inserted.organizationId,
            plantingSiteId = inserted.plantingSiteId,
        )
    )
  }

  @Test
  fun `omits unmodified values from events`() {
    val before = dslContext.fetchSingle(OBSERVATION_PLOTS)

    store.updateBiomassDetails(inserted.observationId, inserted.monitoringPlotId) {
      it.copy(description = "New description")
    }

    val expected = before.copy().apply { description = "New description" }

    assertTableEquals(expected)

    eventPublisher.assertEventPublished(
        BiomassDetailsUpdatedEvent(
            changedFrom = BiomassDetailsUpdatedEventValues(description = "Original description"),
            changedTo = BiomassDetailsUpdatedEventValues(description = "New description"),
            monitoringPlotId = inserted.monitoringPlotId,
            observationId = inserted.observationId,
            organizationId = inserted.organizationId,
            plantingSiteId = inserted.plantingSiteId,
        )
    )
  }

  @Test
  fun `does not publish event or modify database if nothing changed`() {
    val unmodifiedTable = dslContext.fetch(OBSERVATION_BIOMASS_DETAILS)

    store.updateBiomassDetails(inserted.observationId, inserted.monitoringPlotId) { it }

    assertTableEquals(unmodifiedTable)

    eventPublisher.assertEventNotPublished<BiomassDetailsUpdatedEvent>()
  }

  @Test
  fun `throws exception if no permission to update observation`() {
    every { user.canUpdateObservation(inserted.observationId) } returns false

    assertThrows<AccessDeniedException> {
      store.updateBiomassDetails(inserted.observationId, inserted.monitoringPlotId) { it }
    }
  }

  private fun plotResultsFlagged(): Boolean {
    return dslContext.fetchExists(
        OBSERVATION_PLOT_RESULTS,
        OBSERVATION_PLOT_RESULTS.OBSERVATION_ID.eq(inserted.observationId)
            .and(OBSERVATION_PLOT_RESULTS.MONITORING_PLOT_ID.eq(inserted.monitoringPlotId))
            .and(OBSERVATION_PLOT_RESULTS.NEEDS_RECALCULATION.isTrue),
    )
  }
}
