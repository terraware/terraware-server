package com.terraformation.backend.tracking.db.observationStore

import com.terraformation.backend.assertEqualsIgnoreScale
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.db.tracking.tables.records.ObservedStratumSpeciesTotalsRecord
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOT_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_STRATUM_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_PLOT_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_STRATUM_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITES
import com.terraformation.backend.db.tracking.tables.references.STRATUM_T0_TEMP_DENSITIES
import com.terraformation.backend.mockUser
import com.terraformation.backend.point
import com.terraformation.backend.tracking.db.ObservationScenarioTest
import com.terraformation.backend.tracking.event.T0PlotDataAssignedEvent
import com.terraformation.backend.tracking.event.T0StratumDataAssignedEvent
import com.terraformation.backend.tracking.model.NewRecordedTreeModel
import com.terraformation.backend.tracking.model.ObservationResultsModel
import com.terraformation.backend.tracking.model.newRecordedPlant
import com.terraformation.backend.util.nullSafeMapOf
import com.terraformation.backend.util.toPlantsPerHectare
import io.mockk.every
import java.math.BigDecimal
import java.time.Instant
import kotlin.math.roundToInt
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll

class ObservationStoreSurvivalRateCalculationTest : ObservationScenarioTest() {
  override val user = mockUser()

  private lateinit var observationId: ObservationId
  private lateinit var plotId: MonitoringPlotId
  private lateinit var substratumId: SubstratumId
  private lateinit var stratumId: StratumId
  private val observedTime = Instant.ofEpochSecond(1)

  @BeforeEach
  fun setUp() {
    stratumId = insertStratum()
    substratumId = insertSubstratum()
    plotId = insertMonitoringPlot(permanentIndex = 1)
    observationId = insertObservation()
    insertObservationRequestedSubstratum()
    insertObservationPlot(claimedBy = user.userId, isPermanent = true)
  }

  @Test
  fun `site recalculation leaves ad-hoc plot survival rates null`() {
    dslContext
        .update(PLANTING_SITES)
        .set(PLANTING_SITES.SURVIVAL_RATE_INCLUDES_TEMP_PLOTS, true)
        .where(PLANTING_SITES.ID.eq(plantingSiteId))
        .execute()
    insertStratum()
    insertSubstratum()
    val speciesId = insertSpecies()
    insertStratumT0TempDensity(speciesId = speciesId)
    val adHocPlotId = insertMonitoringPlot(isAdHoc = true)
    val adHocObservationId = insertObservation(completedTime = Instant.EPOCH, isAdHoc = true)
    insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)
    insertObservedPlotSpeciesTotals(totalLive = 1)
    insertObservationPlotResult(totalLive = 1)

    observationResultsInvalidator.invalidateSite(plantingSiteId)
    observationResultsRecalculator.recalculateAllSites()

    assertEquals(
        listOf(null),
        dslContext
            .select(OBSERVED_PLOT_SPECIES_TOTALS.SURVIVAL_RATE)
            .from(OBSERVED_PLOT_SPECIES_TOTALS)
            .where(OBSERVED_PLOT_SPECIES_TOTALS.MONITORING_PLOT_ID.eq(adHocPlotId))
            .and(OBSERVED_PLOT_SPECIES_TOTALS.OBSERVATION_ID.eq(adHocObservationId))
            .fetch(OBSERVED_PLOT_SPECIES_TOTALS.SURVIVAL_RATE),
        "Plot species survival rate",
    )
    assertEquals(
        listOf(null),
        dslContext
            .select(OBSERVATION_PLOT_RESULTS.SURVIVAL_RATE)
            .from(OBSERVATION_PLOT_RESULTS)
            .where(OBSERVATION_PLOT_RESULTS.MONITORING_PLOT_ID.eq(adHocPlotId))
            .fetch(OBSERVATION_PLOT_RESULTS.SURVIVAL_RATE),
        "Plot results survival rate",
    )
  }

  @Test
  fun `does not calculate survival rate if no plot density`() {
    val speciesId = insertSpecies()
    val recordedPlants =
        listOf(
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId,
                status = RecordedPlantStatus.Live,
                treeNumber = 1,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Unknown,
                gpsCoordinates = point(2),
                status = RecordedPlantStatus.Dead,
                treeNumber = 2,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Other,
                gpsCoordinates = point(3),
                speciesName = "Who knows",
                status = RecordedPlantStatus.Existing,
                treeNumber = 3,
            ),
        )
    observationStore.completePlot(
        observationId,
        plotId,
        emptySet(),
        "Notes",
        observedTime,
        recordedPlants,
    )
    observationResultsRecalculator.recalculateAllSites()

    assertSurvivalRates(
        SurvivalRates(
            mapOf(plotId to mapOf(speciesId to null)),
            mapOf(substratumId to mapOf(speciesId to null)),
            mapOf(stratumId to mapOf(speciesId to null)),
            mapOf(plantingSiteId to mapOf(speciesId to null)),
        ),
        "All survival rates should be null",
    )
  }

  @Test
  fun `survival rate area is stored at substratum, stratum, and site levels`() {
    // Already have a stratum, substratum (area 1), and plot. Add another substratum of area 2
    // and then a second stratum with a substratum of area 4 so we can easily check that the
    // substratum areas are added at the stratum and site levels.
    val speciesId = insertSpecies()
    insertPlotT0Density(plotDensity = BigDecimal.TEN.toPlantsPerHectare())

    insertSubstratum(areaHa = BigDecimal(2))
    insertObservationRequestedSubstratum()
    val plotId2 = insertMonitoringPlot()
    insertObservationPlot(claimedBy = inserted.userId, isPermanent = true)
    insertPlotT0Density(plotDensity = BigDecimal.TEN.toPlantsPerHectare())

    insertStratum()
    insertSubstratum(areaHa = BigDecimal(4))
    insertObservationRequestedSubstratum()
    val plotId3 = insertMonitoringPlot()
    insertObservationPlot(claimedBy = inserted.userId, isPermanent = true)
    insertPlotT0Density(plotDensity = BigDecimal.TEN.toPlantsPerHectare())

    // Substratum that doesn't contribute to survival rate; we shouldn't include its area in totals.
    insertSubstratum(areaHa = BigDecimal(8))

    val recordedPlants =
        listOf(
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId,
                status = RecordedPlantStatus.Live,
                treeNumber = 1,
            ),
        )

    listOf(plotId, plotId2, plotId3).forEach { plotIdToComplete ->
      observationStore.completePlot(
          observationId,
          plotIdToComplete,
          emptySet(),
          "Notes",
          observedTime,
          recordedPlants,
      )
      observationResultsRecalculator.recalculateAllSites()
    }

    val substratumRow = observationSubstratumResultsDao.fetchBySubstratumId(substratumId).single()
    val stratumRow = observationStratumResultsDao.fetchByStratumId(stratumId).single()
    val siteRow = observationSiteResultsDao.fetchOneByObservationId(observationId)!!

    assertAll(
        {
          assertEqualsIgnoreScale(BigDecimal(1), substratumRow.survivalRateArea, "Substratum area")
        },
        { assertEqualsIgnoreScale(BigDecimal(3), stratumRow.survivalRateArea, "Stratum area") },
        { assertEqualsIgnoreScale(BigDecimal(7), siteRow.survivalRateArea, "Site area") },
    )
  }

  @Test
  fun `survival rate is 0 if plot density is 0`() {
    val speciesId = insertSpecies()
    insertPlotT0Density(plotDensity = BigDecimal.ZERO)
    val plotId2 = insertMonitoringPlot(permanentIndex = 2)
    insertObservationPlot(claimedBy = user.userId, isPermanent = true)
    insertPlotT0Density(plotDensity = BigDecimal.ZERO)
    val recordedPlants =
        listOf(
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId,
                status = RecordedPlantStatus.Live,
                treeNumber = 1,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Unknown,
                gpsCoordinates = point(2),
                status = RecordedPlantStatus.Dead,
                treeNumber = 2,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Other,
                gpsCoordinates = point(3),
                speciesName = "Who knows",
                status = RecordedPlantStatus.Existing,
                treeNumber = 3,
            ),
        )
    observationStore.completePlot(
        observationId,
        plotId,
        emptySet(),
        "Notes",
        observedTime,
        recordedPlants,
    )
    observationResultsRecalculator.recalculateAllSites()

    assertSurvivalRates(
        SurvivalRates(
            mapOf(
                plotId to mapOf(speciesId to BigDecimal.ZERO, null to BigDecimal.ZERO),
            ),
            mapOf(substratumId to mapOf(speciesId to BigDecimal.ZERO)),
            mapOf(stratumId to mapOf(speciesId to BigDecimal.ZERO)),
            mapOf(plantingSiteId to mapOf(speciesId to BigDecimal.ZERO)),
        ),
        "All survival rates should be 0",
    )

    // ensure that updating rates also works correctly with 0 for density
    observationStore.completePlot(
        observationId,
        plotId2,
        emptySet(),
        "Notes",
        observedTime,
        recordedPlants,
    )
    observationResultsRecalculator.recalculateAllSites()

    assertSurvivalRates(
        SurvivalRates(
            mapOf(
                plotId to mapOf(speciesId to BigDecimal.ZERO, null to BigDecimal.ZERO),
                plotId2 to mapOf(speciesId to BigDecimal.ZERO, null to BigDecimal.ZERO),
            ),
            mapOf(substratumId to mapOf(speciesId to BigDecimal.ZERO, null to BigDecimal.ZERO)),
            mapOf(stratumId to mapOf(speciesId to BigDecimal.ZERO, null to BigDecimal.ZERO)),
            mapOf(plantingSiteId to mapOf(speciesId to BigDecimal.ZERO, null to BigDecimal.ZERO)),
        ),
        "Updated rates should be 0",
    )
  }

  @Test
  fun `survival rate is null if plot is no longer permanent`() {
    val observation2 = insertObservation()
    insertObservationPlot(claimedBy = user.userId, isPermanent = false)

    val speciesId = insertSpecies()
    insertPlotT0Density(plotDensity = BigDecimal.TEN.toPlantsPerHectare())
    val recordedPlants =
        listOf(
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId,
                status = RecordedPlantStatus.Live,
                treeNumber = 1,
            ),
        )
    observationStore.completePlot(
        observationId,
        plotId,
        emptySet(),
        "Notes",
        observedTime,
        recordedPlants,
    )
    observationResultsRecalculator.recalculateAllSites()
    observationStore.completePlot(
        observation2,
        plotId,
        emptySet(),
        "Notes",
        observedTime.plusSeconds(30),
        recordedPlants,
    )
    observationResultsRecalculator.recalculateAllSites()

    assertSurvivalRates(
        SurvivalRates(
            mapOf(plotId to mapOf(speciesId to null)),
            mapOf(substratumId to mapOf(speciesId to null)),
            mapOf(stratumId to mapOf(speciesId to null)),
            mapOf(plantingSiteId to mapOf(speciesId to null)),
        ),
        "All survival rates should be null",
    )
  }

  @Test
  fun `survival rate is calculated for a plot using plot density`() {
    val speciesId1 = insertSpecies()
    insertPlotT0Density(plotDensity = BigDecimal.valueOf(11).toPlantsPerHectare())

    val recordedPlants =
        listOf(
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId1,
                status = RecordedPlantStatus.Live,
                treeNumber = 1,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Unknown,
                gpsCoordinates = point(2),
                status = RecordedPlantStatus.Dead,
                treeNumber = 2,
            ),
        )
    observationStore.completePlot(
        observationId,
        plotId,
        emptySet(),
        "Notes",
        observedTime,
        recordedPlants,
    )
    observationResultsRecalculator.recalculateAllSites()

    val allSurvivalRate = (100.0 * 1 / 11)
    assertSurvivalRates(
        SurvivalRates(
            mapOf(plotId to mapOf(speciesId1 to allSurvivalRate, null to allSurvivalRate)),
            mapOf(substratumId to mapOf(speciesId1 to allSurvivalRate, null to allSurvivalRate)),
            mapOf(stratumId to mapOf(speciesId1 to allSurvivalRate, null to allSurvivalRate)),
            mapOf(plantingSiteId to mapOf(speciesId1 to allSurvivalRate, null to allSurvivalRate)),
        ),
        "Plot survival rates",
    )
  }

  @Test
  fun `survival rate is calculated for a substratum using all plots`() {
    val speciesId1 = insertSpecies()
    val speciesId2 = insertSpecies()
    val speciesId3 = insertSpecies()
    insertPlotT0Density(
        speciesId = speciesId1,
        plotDensity = BigDecimal.valueOf(15).toPlantsPerHectare(),
    )
    insertPlotT0Density(
        speciesId = speciesId2,
        plotDensity = BigDecimal.valueOf(23).toPlantsPerHectare(),
    )
    insertPlotT0Density(
        speciesId = speciesId3,
        plotDensity = BigDecimal.valueOf(31).toPlantsPerHectare(),
    )

    // plot with no density for species 3
    val plot2 = insertMonitoringPlot(permanentIndex = 3)
    insertObservationPlot(claimedBy = user.userId, isPermanent = true)
    insertPlotT0Density(
        speciesId = speciesId1,
        plotDensity = BigDecimal.valueOf(9).toPlantsPerHectare(),
    )
    insertPlotT0Density(
        speciesId = speciesId2,
        plotDensity = BigDecimal.valueOf(19).toPlantsPerHectare(),
    )

    val plot1Plants =
        createPlants(
            mapOf(speciesId1 to 9, speciesId2 to 18, speciesId3 to 27),
            RecordedPlantStatus.Live,
        ) +
            createPlants(
                mapOf(speciesId1 to 1, speciesId2 to 1, speciesId3 to 2),
                RecordedPlantStatus.Dead,
            ) +
            listOf(
                newRecordedPlant(
                    certainty = RecordedSpeciesCertainty.Unknown,
                    gpsCoordinates = point(100),
                    status = RecordedPlantStatus.Dead,
                    treeNumber = 1,
                ),
                newRecordedPlant(
                    certainty = RecordedSpeciesCertainty.Other,
                    gpsCoordinates = point(101),
                    speciesName = "Who knows",
                    status = RecordedPlantStatus.Existing,
                    treeNumber = 2,
                ),
            )
    observationStore.completePlot(
        observationId,
        plotId,
        emptySet(),
        "Notes1",
        observedTime,
        plot1Plants.mapIndexed { index, plant -> plant.copy(treeNumber = index + 1) },
    )
    observationResultsRecalculator.recalculateAllSites()

    val plot1SurvivalRates: Map<Any, Map<SpeciesId?, Double?>> =
        mapOf(
            plotId to
                mapOf(
                    speciesId1 to (100.0 * 9 / 15),
                    speciesId2 to (100.0 * 18 / 23),
                    speciesId3 to (100.0 * 27 / 31),
                    null to 100.0 * (9 + 18 + 27) / (15 + 23 + 31),
                )
        )
    val survivalRates1: Map<SpeciesId?, Double?> =
        mapOf(
            speciesId1 to 100.0 * 9 / 15,
            speciesId2 to 100.0 * 18 / 23,
            speciesId3 to 100.0 * 27 / 31,
        )

    assertSurvivalRates(
        SurvivalRates(
            plot1SurvivalRates,
            mapOf(substratumId to survivalRates1),
            mapOf(stratumId to survivalRates1),
            mapOf(plantingSiteId to survivalRates1),
        ),
        "Plot 1 survival rates",
    )

    val plot2Plants =
        createPlants(
            mapOf(speciesId1 to 10, speciesId2 to 17, speciesId3 to 25),
            RecordedPlantStatus.Live,
        ) +
            createPlants(
                mapOf(speciesId1 to 0, speciesId2 to 1, speciesId3 to 1),
                RecordedPlantStatus.Dead,
            ) +
            listOf(
                newRecordedPlant(
                    certainty = RecordedSpeciesCertainty.Other,
                    gpsCoordinates = point(102),
                    speciesName = "Who knows",
                    status = RecordedPlantStatus.Existing,
                    treeNumber = 1,
                )
            )
    observationStore.completePlot(
        observationId,
        plot2,
        emptySet(),
        "Notes2",
        observedTime,
        plot2Plants.mapIndexed { index, plant -> plant.copy(treeNumber = index + 1) },
    )
    observationResultsRecalculator.recalculateAllSites()

    // Plot 2 has no t0 density for species 3, so its species 3 plants don't count toward any
    // survival rate.
    val plot2SurvivalRates: Map<Any, Map<SpeciesId?, Double?>> =
        mapOf(
            plot2 to
                mapOf(
                    speciesId1 to (100.0 * 10 / 9),
                    speciesId2 to (100.0 * 17 / 19),
                    speciesId3 to null,
                    null to 100.0 * (10 + 17) / (9 + 19),
                )
        )
    val survivalRates1And2: Map<SpeciesId?, Double?> =
        mapOf(
            speciesId1 to (100.0 * (9 + 10) / (15 + 9)),
            speciesId2 to (100.0 * (17 + 18) / (23 + 19)),
            speciesId3 to (100.0 * 27 / 31),
            null to 100.0 * (9 + 10 + 17 + 18 + 27) / (15 + 9 + 23 + 19 + 31),
        )
    assertSurvivalRates(
        SurvivalRates(
            plot1SurvivalRates + plot2SurvivalRates,
            mapOf(substratumId to survivalRates1And2),
            mapOf(stratumId to survivalRates1And2),
            mapOf(plantingSiteId to survivalRates1And2),
        ),
        "Plots 1 and 2 survival rates",
    )
  }

  @Test
  fun `survival rate rollups only include permanent plots that have t0 data`() {
    val speciesId = insertSpecies()
    insertPlotT0Density(
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(50).toPlantsPerHectare(),
    )

    val plotWithoutT0 = insertMonitoringPlot(permanentIndex = 2)
    insertObservationPlot(claimedBy = user.userId, isPermanent = true)

    observationStore.completePlot(
        observationId,
        plotId,
        emptySet(),
        "Notes1",
        observedTime,
        createPlants(mapOf(speciesId to 40), RecordedPlantStatus.Live),
    )
    observationResultsRecalculator.recalculateAllSites()
    observationStore.completePlot(
        observationId,
        plotWithoutT0,
        emptySet(),
        "Notes2",
        observedTime,
        createPlants(mapOf(speciesId to 30), RecordedPlantStatus.Live),
    )
    observationResultsRecalculator.recalculateAllSites()

    val survivalRate = 100.0 * 40 / 50
    val rollupRates: Map<SpeciesId?, Number?> = mapOf(speciesId to survivalRate)

    assertSurvivalRates(
        SurvivalRates(
            mapOf(
                plotId to mapOf(speciesId to survivalRate, null to survivalRate),
                plotWithoutT0 to mapOf(speciesId to null),
            ),
            mapOf(substratumId to rollupRates),
            mapOf(stratumId to rollupRates),
            mapOf(plantingSiteId to rollupRates),
        ),
        "Plot without t0 data should not contribute to rollups",
    )
  }

  /**
   * This uses a single plot, separately from the above test of plots without t0 data, because a
   * plot without t0 data has a null survival rate, which makes the all-species rollup rates null
   * too. Covering both cases in one test would leave the all-species rollup numerators untested.
   */
  @Test
  fun `survival rate numerators only include species that have t0 data in the plot`() {
    val speciesWithT0 = insertSpecies()
    val speciesWithoutT0 = insertSpecies()
    insertPlotT0Density(
        speciesId = speciesWithT0,
        plotDensity = BigDecimal.valueOf(50).toPlantsPerHectare(),
    )

    observationStore.completePlot(
        observationId,
        plotId,
        emptySet(),
        "Notes",
        observedTime,
        createPlants(
            mapOf(speciesWithT0 to 40, speciesWithoutT0 to 30),
            RecordedPlantStatus.Live,
        ),
    )
    observationResultsRecalculator.recalculateAllSites()

    val survivalRate = 100.0 * 40 / 50
    val rates: Map<SpeciesId?, Number?> =
        mapOf(speciesWithT0 to survivalRate, speciesWithoutT0 to null, null to survivalRate)

    assertSurvivalRates(
        SurvivalRates(
            mapOf(plotId to rates),
            mapOf(substratumId to rates),
            mapOf(stratumId to rates),
            mapOf(plantingSiteId to rates),
        ),
        "Live plants of a species without t0 data should not contribute to survival rates",
    )
  }

  @Test
  fun `temp plot without t0 data nulls aggregate rollups when site includes temp plots`() {
    with(PLANTING_SITES) {
      dslContext
          .update(this)
          .set(SURVIVAL_RATE_INCLUDES_TEMP_PLOTS, true)
          .where(ID.eq(plantingSiteId))
          .execute()
    }

    val speciesId = insertSpecies()
    insertPlotT0Density(
        monitoringPlotId = plotId,
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(50).toPlantsPerHectare(),
    )

    // Temp plot in the first stratum, which has no t0 temp density, so the plot has no t0 data.
    val tempPlotWithoutT0 = insertMonitoringPlot(substratumId = substratumId)
    insertObservationPlot(claimedBy = user.userId, isPermanent = false)

    val stratum2 = insertStratum()
    val substratum2 = insertSubstratum()
    insertObservationRequestedSubstratum()
    val tempPlotWithT0 = insertMonitoringPlot()
    insertObservationPlot(claimedBy = user.userId, isPermanent = false)
    insertStratumT0TempDensity(
        stratumId = stratum2,
        speciesId = speciesId,
        stratumDensity = BigDecimal.valueOf(50).toPlantsPerHectare(),
    )

    mapOf(plotId to 30, tempPlotWithoutT0 to 5, tempPlotWithT0 to 10).forEach {
        (plotIdToComplete, live) ->
      observationStore.completePlot(
          observationId,
          plotIdToComplete,
          emptySet(),
          "Notes",
          observedTime,
          createPlants(mapOf(speciesId to live), RecordedPlantStatus.Live),
      )
      observationResultsRecalculator.recalculateAllSites()
    }

    val permanentPlotRate = 100.0 * 30 / 50
    val tempPlotRate = 100.0 * 10 / 50
    // The temp plot with no t0 data contributes neither live plants nor t0 density to the
    // per-species rollups, but it nulls the aggregate rates of its substratum and everything above.
    val siteSpeciesRate = 100.0 * (30 + 10) / (50 + 50)

    assertSurvivalRates(
        SurvivalRates(
            mapOf(
                plotId to mapOf(speciesId to permanentPlotRate, null to permanentPlotRate),
                tempPlotWithoutT0 to mapOf(speciesId to null),
                tempPlotWithT0 to mapOf(speciesId to tempPlotRate, null to tempPlotRate),
            ),
            mapOf(
                substratumId to mapOf(speciesId to permanentPlotRate),
                substratum2 to mapOf(speciesId to tempPlotRate, null to tempPlotRate),
            ),
            mapOf(
                stratumId to mapOf(speciesId to permanentPlotRate),
                stratum2 to mapOf(speciesId to tempPlotRate, null to tempPlotRate),
            ),
            mapOf(plantingSiteId to mapOf(speciesId to siteSpeciesRate)),
        ),
        "Temp plot without t0 data should null aggregate rollups",
    )
  }

  @Test
  fun `survival rate is recalculated correctly for a substratum that has only temp plots`() {
    val plantingSiteId = insertPlantingSite(survivalRateIncludesTempPlots = true)
    val stratumId = insertStratum()
    val substratum1 = insertSubstratum()
    val observationId1 = insertObservation()
    insertObservationRequestedSubstratum()
    val tempPlot1 = insertMonitoringPlot()
    insertObservationPlot(claimedBy = user.userId, isPermanent = false)
    val observationId2 = insertObservation()
    val substratum2 = insertSubstratum()
    insertObservationRequestedSubstratum()
    val tempPlot2 = insertMonitoringPlot()
    insertObservationPlot(claimedBy = user.userId, isPermanent = false)
    val speciesId1 = insertSpecies()
    val speciesId2 = insertSpecies()
    insertStratumT0TempDensity(
        speciesId = speciesId1,
        stratumDensity = BigDecimal.valueOf(15).toPlantsPerHectare(),
    )
    insertStratumT0TempDensity(
        speciesId = speciesId2,
        stratumDensity = BigDecimal.valueOf(30).toPlantsPerHectare(),
    )

    every { user.canReadObservation(any()) } returns true
    every { user.canUpdateObservation(any()) } returns true
    every { user.canReadPlantingSite(plantingSiteId) } returns true

    val plot1Plants =
        createPlants(
            mapOf(speciesId1 to 10, speciesId2 to 15),
            RecordedPlantStatus.Live,
        )
    observationStore.completePlot(
        observationId1,
        tempPlot1,
        emptySet(),
        "NotesPlot2",
        observedTime,
        plot1Plants,
    )
    observationResultsRecalculator.recalculateAllSites()

    val plot1SurvivalRates: Map<SpeciesId?, Double?> =
        mapOf(
            speciesId1 to 100.0 * 10 / 15,
            speciesId2 to 100.0 * 15 / 30,
            null to 100.0 * (10 + 15) / (15 + 30),
        )
    assertSurvivalRates(
        SurvivalRates(
            mapOf(tempPlot1 to plot1SurvivalRates),
            mapOf(substratum1 to plot1SurvivalRates),
            mapOf(stratumId to plot1SurvivalRates),
            mapOf(plantingSiteId to plot1SurvivalRates),
        ),
        "Temp plot 1 survival rates",
    )

    val plot2Plants =
        createPlants(mapOf(speciesId1 to 4, speciesId2 to 9), RecordedPlantStatus.Live)
    observationStore.completePlot(
        observationId2,
        tempPlot2,
        emptySet(),
        "NotesPlot2",
        observedTime,
        plot2Plants,
    )
    observationResultsRecalculator.recalculateAllSites()

    val plot2SurvivalRates: Map<SpeciesId?, Double?> =
        mapOf(
            speciesId1 to 100.0 * 4 / 15,
            speciesId2 to 100.0 * 9 / 30,
            null to 100.0 * (4 + 9) / (15 + 30),
        )
    val survivalRates1And2: Map<SpeciesId?, Double?> =
        mapOf(
            speciesId1 to (100.0 * (10 + 4) / (15 + 15)),
            speciesId2 to (100.0 * (15 + 9) / (30 + 30)),
            null to 100.0 * (10 + 4 + 15 + 9) / (15 + 15 + 30 + 30),
        )
    assertSurvivalRates(
        SurvivalRates(
            // excludes plot1 because it's in a different observation
            mapOf(tempPlot2 to plot2SurvivalRates),
            mapOf(substratum2 to plot2SurvivalRates),
            // but include plot1 at the stratum and site level
            mapOf(stratumId to survivalRates1And2),
            mapOf(plantingSiteId to survivalRates1And2),
        ),
        "Plots 1 and 2 survival rates",
    )
  }

  @Test
  fun `survival rate is recalculated for all plots in a stratum correctly after geometry and t0 changes`() {
    // includes plots that are no longer part of their substrata
    with(PLANTING_SITES) {
      dslContext
          .update(this)
          .set(SURVIVAL_RATE_INCLUDES_TEMP_PLOTS, true)
          .where(ID.eq(plantingSiteId))
          .execute()
    }
    val speciesId = insertSpecies()
    insertPlotT0Density(plotDensity = BigDecimal.valueOf(10).toPlantsPerHectare())

    val permanentPlotRemoved = insertMonitoringPlot(permanentIndex = 2)
    insertObservationPlot(claimedBy = user.userId, isPermanent = true)
    insertPlotT0Density(plotDensity = BigDecimal.valueOf(5).toPlantsPerHectare())
    val tempPlot = insertMonitoringPlot()
    insertObservationPlot(claimedBy = user.userId, isPermanent = false)
    val tempPlotRemoved = insertMonitoringPlot()
    insertObservationPlot(claimedBy = user.userId, isPermanent = false)
    insertStratumT0TempDensity(stratumDensity = BigDecimal.valueOf(20).toPlantsPerHectare())
    val plotInDeletedSubstratum = insertMonitoringPlot(permanentIndex = 3, substratumId = null)
    insertObservationPlot(claimedBy = user.userId, isPermanent = true)
    insertPlotT0Density(plotDensity = BigDecimal.valueOf(6).toPlantsPerHectare())

    val obs1Plots =
        listOf(plotId, permanentPlotRemoved, tempPlot, tempPlotRemoved, plotInDeletedSubstratum)
    val obs2Plots = listOf(plotId, tempPlot)
    val removedPlots = listOf(permanentPlotRemoved, tempPlotRemoved)

    val plantsList =
        listOf(
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId,
                status = RecordedPlantStatus.Live,
                treeNumber = 1,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Unknown,
                gpsCoordinates = point(2),
                status = RecordedPlantStatus.Dead,
                treeNumber = 2,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Other,
                gpsCoordinates = point(3),
                speciesName = "Who knows",
                status = RecordedPlantStatus.Existing,
                treeNumber = 3,
            ),
        )

    obs1Plots.forEach { plotId ->
      observationStore.completePlot(
          observationId,
          plotId,
          emptySet(),
          "Notes1",
          observedTime,
          plantsList,
      )
      observationResultsRecalculator.recalculateAllSites()
    }

    val permPlot1Rates = mapOf(speciesId to 100.0 * 1 / 10, null to 100.0 * 1 / 10)
    val permPlot2Rates = mapOf(speciesId to 100.0 * 1 / 5, null to 100.0 * 1 / 5)
    val tempPlotRates = mapOf(speciesId to 100.0 * 1 / 20, null to 100.0 * 1 / 20)
    val allPlotRates = mapOf(speciesId to 100.0 * 4 / 55, null to 100.0 * 4 / 55)
    assertSurvivalRates(
        SurvivalRates(
            mapOf(
                plotId to permPlot1Rates,
                permanentPlotRemoved to permPlot2Rates,
                tempPlot to tempPlotRates,
                tempPlotRemoved to tempPlotRates,
            ),
            mapOf(substratumId to allPlotRates),
            mapOf(stratumId to allPlotRates),
            mapOf(plantingSiteId to allPlotRates),
        ),
        "Before geometry change, Observation 1",
    )

    // update planting site
    insertPlantingSiteHistory()
    insertStratumHistory()
    insertSubstratumHistory()
    dslContext
        .update(MONITORING_PLOTS)
        .set(MONITORING_PLOTS.PERMANENT_INDEX, DSL.castNull(SQLDataType.INTEGER))
        .set(
            MONITORING_PLOTS.SUBSTRATUM_ID,
            DSL.castNull(SubstratumId::class.java),
        )
        .where(MONITORING_PLOTS.ID.`in`(removedPlots))
        .execute()
    val newPlotHistory = insertMonitoringPlotHistory(monitoringPlotId = plotId)
    val newTempPlotHistory = insertMonitoringPlotHistory(monitoringPlotId = tempPlot)
    removedPlots.forEach { plotId ->
      insertMonitoringPlotHistory(
          monitoringPlotId = plotId,
          substratumId = null,
          substratumHistoryId = null,
      )
    }
    // deleted substratum
    insertSubstratumHistory(substratumId = null)
    insertMonitoringPlotHistory(monitoringPlotId = plotInDeletedSubstratum, substratumId = null)
    // end planting site update

    val observationId2 = insertObservation()
    insertObservationRequestedSubstratum()
    insertObservationPlot(
        claimedBy = user.userId,
        monitoringPlotId = plotId,
        isPermanent = true,
        monitoringPlotHistoryId = newPlotHistory,
    )
    insertObservationPlot(
        claimedBy = user.userId,
        monitoringPlotId = tempPlot,
        isPermanent = false,
        monitoringPlotHistoryId = newTempPlotHistory,
    )

    obs2Plots.forEach { plotId ->
      observationStore.completePlot(
          observationId2,
          plotId,
          emptySet(),
          "Notes2",
          observedTime.plusSeconds(10),
          plantsList,
      )
      observationResultsRecalculator.recalculateAllSites()
    }

    val obs2AllPlotsRates = mapOf(speciesId to 100.0 * 2 / 30, null to 100.0 * 2 / 30)
    assertSurvivalRates(
        SurvivalRates(
            mapOf(plotId to permPlot1Rates, tempPlot to tempPlotRates),
            mapOf(substratumId to obs2AllPlotsRates),
            mapOf(stratumId to obs2AllPlotsRates),
            mapOf(plantingSiteId to obs2AllPlotsRates),
        ),
        "After geometry change, Observation 2",
    )

    with(STRATUM_T0_TEMP_DENSITIES) {
      dslContext
          .update(this)
          .set(STRATUM_DENSITY, BigDecimal.valueOf(30).toPlantsPerHectare())
          .where(STRATUM_ID.eq(stratumId))
          .and(SPECIES_ID.eq(speciesId))
          .execute()
    }
    observationResultsInvalidator.on(T0StratumDataAssignedEvent(stratumId))
    observationResultsRecalculator.recalculateAllSites()

    val actualResults = resultsStoreV2.fetchByPlantingSiteId(inserted.plantingSiteId, limit = 2)
    val obs1UpdatedResults = ratesObjectFromResults(actualResults[1], plantingSiteId)
    val obs2UpdatedResults = ratesObjectFromResults(actualResults[0], plantingSiteId)

    val tempPlotRatesUpdated = mapOf(speciesId to 100.0 * 1 / 30, null to 100.0 * 1 / 30)
    val obs2AllPlotsRatesUpdated = mapOf(speciesId to 100.0 * 2 / 40, null to 100.0 * 2 / 40)
    val allPlotRatesUpdated = mapOf(speciesId to 100.0 * 4 / 75, null to 100.0 * 4 / 75)
    val obs1Expected =
        SurvivalRates(
            mapOf(
                plotId to permPlot1Rates,
                permanentPlotRemoved to permPlot2Rates,
                tempPlot to tempPlotRatesUpdated,
                tempPlotRemoved to tempPlotRatesUpdated,
            ),
            mapOf(substratumId to allPlotRatesUpdated),
            mapOf(stratumId to allPlotRatesUpdated),
            mapOf(plantingSiteId to allPlotRatesUpdated),
        )
    val obs2Expected =
        SurvivalRates(
            mapOf(plotId to permPlot1Rates, tempPlot to tempPlotRatesUpdated),
            mapOf(substratumId to obs2AllPlotsRatesUpdated),
            mapOf(stratumId to obs2AllPlotsRatesUpdated),
            mapOf(plantingSiteId to obs2AllPlotsRatesUpdated),
        )
    assertAll(
        {
          assertSurvivalRates(
              obs1Expected,
              obs1UpdatedResults,
              "Observation 1 is updated correctly",
          )
        },
        {
          assertSurvivalRates(
              obs2Expected,
              obs2UpdatedResults,
              "Observation 2 is updated correctly",
          )
        },
    )
  }

  @Test
  fun `survival rate includes species with densities that weren't recorded in later observations`() {
    // but were recorded in earlier observations (this is an important distinction)
    val species1 = insertSpecies()
    insertPlotT0Density(plotDensity = BigDecimal.valueOf(10).toPlantsPerHectare())
    val species2 = insertSpecies()
    insertPlotT0Density(plotDensity = BigDecimal.valueOf(20).toPlantsPerHectare())
    observationStore.completePlot(
        observationId,
        plotId,
        emptySet(),
        "Notes",
        observedTime,
        listOf(
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = species1,
                status = RecordedPlantStatus.Dead,
                treeNumber = 1,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = species2,
                status = RecordedPlantStatus.Dead,
                treeNumber = 2,
            ),
        ),
    )
    observationResultsRecalculator.recalculateAllSites()
    val rates1 = mapOf(species1 to 0, species2 to 0, null to 0)
    val expected1 =
        SurvivalRates(
            mapOf(plotId to rates1),
            mapOf(substratumId to rates1),
            mapOf(stratumId to rates1),
            mapOf(plantingSiteId to rates1),
        )
    assertSurvivalRates(expected1, "Survival rates for all species - observation 1")

    val observation2 = insertObservation()
    insertObservationRequestedSubstratum()
    insertObservationPlot(claimedBy = user.userId, isPermanent = true)
    observationStore.completePlot(
        observation2,
        plotId,
        emptySet(),
        "Notes",
        observedTime.plusSeconds(10),
        listOf(
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = species1,
                status = RecordedPlantStatus.Live,
                treeNumber = 1,
            )
        ),
    )
    observationResultsRecalculator.recalculateAllSites()
    val rates2 = mapOf(species1 to 100.0 * 1 / 10, species2 to 0, null to 100.0 * 1 / 30)
    val expected2 =
        SurvivalRates(
            mapOf(plotId to rates2),
            mapOf(substratumId to rates2),
            mapOf(stratumId to rates2),
            mapOf(plantingSiteId to rates2),
        )
    assertSurvivalRates(expected2, "Survival rates includes species not in observation 2")
  }

  @Test
  fun `survival rate recalc skips observations that do not depend on the edited plot's data`() {
    every { user.canUpdateObservationQuantities(any()) } returns true

    val species1 = insertSpecies()
    insertPlotT0Density(plotDensity = BigDecimal.valueOf(10).toPlantsPerHectare())
    val plotQ = insertMonitoringPlot(permanentIndex = 2)
    insertPlotT0Density(plotDensity = BigDecimal.valueOf(10).toPlantsPerHectare())

    observationStore.completePlot(
        observationId,
        plotId,
        emptySet(),
        "Notes",
        observedTime,
        listOf(
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = species1,
                status = RecordedPlantStatus.Live,
                treeNumber = 1,
            )
        ),
    )
    observationResultsRecalculator.recalculateAllSites()

    val observation2 = insertObservation()
    insertObservationRequestedSubstratum()
    insertObservationPlot(
        monitoringPlotId = plotQ,
        observationId = observation2,
        claimedBy = user.userId,
        isPermanent = true,
    )
    observationStore.completePlot(
        observation2,
        plotQ,
        emptySet(),
        "Notes",
        observedTime.plusSeconds(10),
        listOf(
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = species1,
                status = RecordedPlantStatus.Live,
                treeNumber = 1,
            )
        ),
    )
    observationResultsRecalculator.recalculateAllSites()

    // Stamp a sentinel into observation 2's stratum survival rate after completion. A correct
    // recalc scoped to dependents of observation 1 must leave this untouched.
    val sentinel = 999
    dslContext
        .update(OBSERVATION_STRATUM_RESULTS)
        .set(OBSERVATION_STRATUM_RESULTS.SURVIVAL_RATE, sentinel)
        .where(OBSERVATION_STRATUM_RESULTS.OBSERVATION_ID.eq(observation2))
        .and(OBSERVATION_STRATUM_RESULTS.STRATUM_ID.eq(stratumId))
        .execute()

    // Edit observation 1's species totals for plot P, then run the recalc that the edit path
    // triggers via the MonitoringSpeciesTotalsEditedEvent listener.
    observationStore.updateMonitoringSpecies(
        observationId,
        plotId,
        RecordedSpeciesCertainty.Known,
        species1,
        null,
    ) { model ->
      model.copy(totalLive = model.totalLive + 1)
    }
    observationResultsInvalidator.on(T0PlotDataAssignedEvent(plotId))
    observationResultsRecalculator.recalculateAllSites()

    val obs1StratumRate =
        observationStratumResultsDao
            .fetchByObservationId(observationId)
            .single { it.stratumId == stratumId }
            .survivalRate
    val obs2StratumRate =
        observationStratumResultsDao
            .fetchByObservationId(observation2)
            .single { it.stratumId == stratumId }
            .survivalRate

    assertAll(
        {
          assertEquals(
              100 * 2 / 10,
              obs1StratumRate,
              "Observation 1 stratum survival rate should be recomputed from the " +
                  "edited totals",
          )
        },
        {
          assertEquals(
              sentinel,
              obs2StratumRate,
              "Observation 2 stratum survival rate should not be affected because it " +
                  "does not depend on observation 1",
          )
        },
    )
  }

  @Test
  fun `survival rate is calculated for a site using all data`() {
    runSurvivalRateScenario("/tracking/observation/SurvivalRateSiteData", numSpecies = 3)
  }

  @Test
  fun `survival rate is calculated for a site including temp plot data`() {
    val newPlantingSiteId =
        insertPlantingSite(areaHa = BigDecimal(2500), survivalRateIncludesTempPlots = true)

    every { user.canReadPlantingSite(newPlantingSiteId) } returns true

    runSurvivalRateScenario("/tracking/observation/SurvivalRateSiteTempData", numSpecies = 3)
  }

  @Test
  fun `survival rate calculation excludes t0 densities for plots that have no observations`() {
    runSurvivalRateScenario("/tracking/observation/SurvivalRateNoObservations", numSpecies = 2)
  }

  @Test
  fun `survival rate calculation includes t0 densities for species that have no recorded plants`() {
    runSurvivalRateScenario("/tracking/observation/SurvivalRateNoRecorded", numSpecies = 2)
  }

  @Test
  fun `survival rate is updated when t0 density changes`() {
    scenario {
      siteCreated {
        stratum(1) {
          substratum(1, area = 50) {
            plot(111)
            plot(112)
          }
          substratum(2, area = 50) {
            plot(211) //
          }
        }
        stratum(2) {
          substratum(3, area = 200) {
            plot(311) //
          }
        }
      }

      t0DensitySet {
        plot(111) {
          species(0, density = 10)
          species(1, density = 20)
        }
        plot(112) {
          species(0, density = 30)
          species(1, density = 40)
        }
        plot(211) {
          species(0, density = 50)
          species(1, density = 60)
        }
        plot(311) {
          species(0, density = 70)
          species(1, density = 80)
        }
      }

      observation(1) {
        plot(111) {
          species(0, live = 9)
          species(1, live = 20)
        }
        plot(112) {
          species(0, live = 30)
          species(1, live = 39)
        }
        plot(211) {
          species(0, live = 55)
          species(1, live = 55)
        }
        plot(311) {
          species(0, live = 61)
          species(1, live = 78)
        }
      }

      val baseline =
          expectResults(1) {
            survivalRate(97)
            species(0, survivalRate = 97)
            species(1, survivalRate = 96)
            stratum(1) {
              survivalRate(99)
              species(0, survivalRate = 104)
              species(1, survivalRate = 95)
              substratum(1) {
                survivalRate(98)
                species(0, survivalRate = 98)
                species(1, survivalRate = 98)
                plot(111) {
                  survivalRate(97)
                  species(0, survivalRate = 90)
                  species(1, survivalRate = 100)
                }
                plot(112) {
                  survivalRate(99)
                  species(0, survivalRate = 100)
                  species(1, survivalRate = 98)
                }
              }
              substratum(2) {
                survivalRate(100)
                species(0, survivalRate = 110)
                species(1, survivalRate = 92)
                plot(211) {
                  survivalRate(100)
                  species(0, survivalRate = 110)
                  species(1, survivalRate = 92)
                }
              }
            }
            stratum(2) {
              survivalRate(93)
              species(0, survivalRate = 87)
              species(1, survivalRate = 97)
              substratum(3) {
                survivalRate(93)
                species(0, survivalRate = 87)
                species(1, survivalRate = 97)
                plot(311) {
                  survivalRate(93)
                  species(0, survivalRate = 87)
                  species(1, survivalRate = 97)
                }
              }
            }
          }

      t0DensitySet {
        plot(111) {
          species(0, density = 20) //
        }
      }

      expectResults(1, baseline = baseline) {
        survivalRate(94)
        species(0, survivalRate = 91)

        stratum(1) {
          survivalRate(95)
          species(0, survivalRate = 94)

          substratum(1) {
            survivalRate(89)
            species(0, survivalRate = 78)

            plot(111) {
              survivalRate(73)
              species(0, survivalRate = 45)
            }
          }
        }
      }
    }
  }

  @Test
  fun `survival rate with temp plots is updated when t0 stratum density changes`() {
    scenario {
      siteCreated(survivalRateIncludesTempPlots = true) {
        stratum(1) {
          substratum(1) {
            plot(111)
            plot(112)
          }
        }
        stratum(2) {
          substratum(2) {
            plot(211)
            plot(212)
          }
        }
      }

      t0DensitySet {
        plot(211) {
          species(0, density = 50)
          species(1, density = 60)
        }
        stratum(1) {
          species(0, density = 40)
          species(1, density = 80)
        }
        stratum(2) {
          species(0, density = 120)
          species(1, density = 150)
        }
      }

      observation(1) {
        plot(111, isPermanent = false) {
          species(0, live = 9)
          species(1, live = 20)
        }
        plot(112, isPermanent = false) {
          species(0, live = 30)
          species(1, live = 39)
        }
        plot(211, isPermanent = true) {
          species(0, live = 55)
          species(1, live = 55)
        }
        plot(212, isPermanent = false) {
          species(0, live = 61)
          species(1, live = 78)
        }
      }

      val baseline =
          expectResults(1) {
            survivalRate(54)
            species(0, survivalRate = 62)
            species(1, survivalRate = 52)
            stratum(1) {
              survivalRate(41)
              species(0, survivalRate = 49)
              species(1, survivalRate = 37)
              substratum(1) {
                survivalRate(41)
                species(0, survivalRate = 49)
                species(1, survivalRate = 37)
                plot(111) {
                  survivalRate(24)
                  species(0, survivalRate = 23)
                  species(1, survivalRate = 25)
                }
                plot(112) {
                  survivalRate(58)
                  species(0, survivalRate = 75)
                  species(1, survivalRate = 49)
                }
              }
            }
            stratum(2) {
              survivalRate(66)
              species(0, survivalRate = 68)
              species(1, survivalRate = 63)
              substratum(2) {
                survivalRate(66)
                species(0, survivalRate = 68)
                species(1, survivalRate = 63)
                plot(211) {
                  survivalRate(100)
                  species(0, survivalRate = 110)
                  species(1, survivalRate = 92)
                }
                plot(212) {
                  survivalRate(51)
                  species(0, survivalRate = 51)
                  species(1, survivalRate = 52)
                }
              }
            }
          }

      t0DensitySet {
        stratum(1) {
          species(0, density = 20) //
        }
      }

      // Only species 0's results should change, and only in stratum 1.
      expectResults(1, baseline = baseline) {
        survivalRate(58)
        species(0, survivalRate = 74)
        stratum(1) {
          survivalRate(49)
          species(0, survivalRate = 98)
          substratum(1) {
            survivalRate(49)
            species(0, survivalRate = 98)
            plot(111) {
              survivalRate(29)
              species(0, survivalRate = 45)
            }
            plot(112) {
              survivalRate(69)
              species(0, survivalRate = 150)
            }
          }
        }
      }
    }
  }

  @Test
  fun `survival rate with geometry change between observations`() {
    every { user.canReadPlantingSite(any()) } returns true
    every { user.canUpdatePlantingSite(any()) } returns true

    scenario {
      siteCreated {
        stratum(1) {
          substratum(1) {
            plot(111)
            plot(112)
          }
          substratum(2) {
            plot(211)
            plot(212)
            plot(213)
          }
        }
        stratum(2) { substratum(3) { plot(311) } }
      }

      t0DensitySet {
        plot(111) {
          species(0, density = 10)
          species(1, density = 20)
        }
        plot(112) {
          species(0, density = 30)
          species(1, density = 40)
        }
        plot(211) {
          species(0, density = 50)
          species(1, density = 60)
        }
        plot(212) {
          species(0, density = 100)
          species(1, density = 105)
        }
        plot(213) {
          species(0, density = 65)
          species(1, density = 75)
        }
        plot(311) {
          species(0, density = 70)
          species(1, density = 80)
        }
      }

      observation(1) {
        plot(111) {
          species(0, live = 9)
          species(1, live = 20)
        }
        plot(112) {
          species(0, live = 30)
          species(1, live = 39)
        }
        plot(211) {
          species(0, live = 55)
          species(1, live = 55)
        }
        plot(212) {
          species(0, live = 54)
          species(1, live = 61)
        }
        plot(213) {
          species(0, live = 60)
          species(1, live = 50)
        }
        plot(311) {
          species(0, live = 61)
          species(1, live = 78)
        }
      }

      val observation1Results =
          expectResults(1) {
            survivalRate(83)
            species(0, survivalRate = 83)
            species(1, survivalRate = 80)
            stratum(1) {
              survivalRate(78)
              species(0, survivalRate = 82)
              species(1, survivalRate = 75)
              substratum(1) {
                survivalRate(98)
                species(0, survivalRate = 98)
                species(1, survivalRate = 98)
                plot(111) {
                  survivalRate(97)
                  species(0, survivalRate = 90)
                  species(1, survivalRate = 100)
                }
                plot(112) {
                  survivalRate(99)
                  species(0, survivalRate = 100)
                  species(1, survivalRate = 98)
                }
              }
              substratum(2) {
                survivalRate(74)
                species(0, survivalRate = 79)
                species(1, survivalRate = 69)
                plot(211) {
                  survivalRate(100)
                  species(0, survivalRate = 110)
                  species(1, survivalRate = 92)
                }
                plot(212) {
                  survivalRate(56)
                  species(0, survivalRate = 54)
                  species(1, survivalRate = 58)
                }
                plot(213) {
                  survivalRate(79)
                  species(0, survivalRate = 92)
                  species(1, survivalRate = 67)
                }
              }
            }
            stratum(2) {
              survivalRate(93)
              species(0, survivalRate = 87)
              species(1, survivalRate = 97)
              substratum(3) {
                survivalRate(93)
                species(0, survivalRate = 87)
                species(1, survivalRate = 97)
                plot(311) {
                  survivalRate(93)
                  species(0, survivalRate = 87)
                  species(1, survivalRate = 97)
                }
              }
            }
          }

      siteEdited {
        stratum(1) {
          substratum(1) {
            plot(111) //
          }
          substratum(2) {
            plot(112) // Moved from substratum 1
            plot(211)
            plot(212)
            // Plot 213 is no longer in site boundary
          }
        }
        stratum(2) {
          substratum(3) {
            plot(311)
            plot(312) // Newly created
          }
        }
      }

      t0DensitySet {
        plot(312) {
          species(0, density = 90)
          species(1, density = 100)
        }
      }

      observation(2) {
        plot(111) {
          species(0, live = 8)
          species(1, live = 19)
        }
        plot(112) {
          species(0, live = 30)
          species(1, live = 38)
        }
        plot(211) {
          species(0, live = 51)
          species(1, live = 52)
        }
        plot(212, isPermanent = false) {
          species(0, live = 54)
          species(1, live = 61)
        }
        plot(311) {
          species(0, live = 60)
          species(1, live = 70)
        }
        plot(312) {
          species(0, live = 81)
          species(1, live = 99)
        }
      }

      expectUnchangedResults(observation = 1, baseline = observation1Results)

      expectResults(observation = 2) {
        survivalRate(93)
        species(0, survivalRate = 92)
        species(1, survivalRate = 93)
        stratum(1) {
          survivalRate(94)
          species(0, survivalRate = 99)
          species(1, survivalRate = 91)
          substratum(1) {
            survivalRate(90)
            species(0, survivalRate = 80)
            species(1, survivalRate = 95)
            plot(111) {
              survivalRate(90)
              species(0, survivalRate = 80)
              species(1, survivalRate = 95)
            }
          }
          substratum(2) {
            survivalRate(95)
            species(0, survivalRate = 101)
            species(1, survivalRate = 90)
            plot(112) {
              survivalRate(97)
              species(0, survivalRate = 100)
              species(1, survivalRate = 95)
            }
            plot(211) {
              survivalRate(94)
              species(0, survivalRate = 102)
              species(1, survivalRate = 87)
            }
          }
        }
        stratum(2) {
          survivalRate(91)
          species(0, survivalRate = 88)
          species(1, survivalRate = 94)
          substratum(3) {
            survivalRate(91)
            species(0, survivalRate = 88)
            species(1, survivalRate = 94)
            plot(311) {
              survivalRate(87)
              species(0, survivalRate = 86)
              species(1, survivalRate = 87)
            }
            plot(312) {
              survivalRate(95)
              species(0, survivalRate = 90)
              species(1, survivalRate = 99)
            }
          }
        }
      }
    }
  }

  @Test
  fun `survival rate with geometry change between observations of disjoint substrata`() {
    every { user.canReadPlantingSite(any()) } returns true
    every { user.canUpdatePlantingSite(any()) } returns true

    dslContext.deleteFrom(MONITORING_PLOTS).execute()

    scenario {
      siteCreated {
        stratum(1) {
          substratum(1) { plot(1) }
          substratum(2) { plot(2) }
        }
        stratum(2) { substratum(3) { plot(3) } }
      }

      val densities = nullSafeMapOf(1 to 30, 2 to 40, 3 to 50)
      t0DensitySet {
        plot(1) { species(0, density = densities[1]) }
        plot(2) { species(0, density = densities[2]) }
        plot(3) { species(0, density = densities[3]) }
      }

      // Map<observation number, Map<plot number, live plant count>>
      val obsLive =
          nullSafeMapOf(
              1 to nullSafeMapOf(1 to 13, 2 to 14, 3 to 15),
              2 to nullSafeMapOf(1 to 23),
              3 to nullSafeMapOf(3 to 35),
          )

      observation(1) {
        plot(1) { species(0, live = obsLive[1][1]) }
        plot(2) { species(0, live = obsLive[1][2]) }
        plot(3) { species(0, live = obsLive[1][3]) }
      }

      fun areaWeightedSiteRate(stratumRates: List<Pair<Int, Int>>): Int {
        val totalWeight = stratumRates.sumOf { it.first }
        val weighted = stratumRates.sumOf { (weight, rate) -> weight * rate }
        return weighted
            .toBigDecimal()
            .divide(totalWeight.toBigDecimal(), 0, java.math.RoundingMode.HALF_UP)
            .toInt()
      }

      expectResults(observation = 1) {
        val stratum1ObsRate1 = percent(obsLive[1][1] + obsLive[1][2], densities[1] + densities[2])
        val stratum2ObsRate1 = percent(obsLive[1][3], densities[3])
        survivalRate(areaWeightedSiteRate(listOf(2 to stratum1ObsRate1, 1 to stratum2ObsRate1)))
        stratum(1) {
          survivalRate(stratum1ObsRate1)
          substratum(1) {
            survivalRate(percent(obsLive[1][1], densities[1]))
            plot(1) { survivalRate(percent(obsLive[1][1], densities[1])) }
          }
          substratum(2) {
            survivalRate(percent(obsLive[1][2], densities[2]))
            plot(2) { survivalRate(percent(obsLive[1][2], densities[2])) }
          }
        }
        stratum(2) {
          survivalRate(stratum2ObsRate1)
          substratum(3) {
            survivalRate(stratum2ObsRate1)
            plot(3) { survivalRate(stratum2ObsRate1) }
          }
        }
      }

      observation(2) { plot(1) { species(0, live = obsLive[2][1]) } }

      expectResults(observation = 2) {
        // Stratum 2 has no result in this observation, so it contributes the rate and area it had
        // in observation 1.
        val stratum1ObsRate2 = percent(obsLive[2][1] + obsLive[1][2], densities[1] + densities[2])
        val stratum2ObsRate1 = percent(obsLive[1][3], densities[3])
        survivalRate(areaWeightedSiteRate(listOf(2 to stratum1ObsRate2, 1 to stratum2ObsRate1)))
        stratum(1) {
          survivalRate(stratum1ObsRate2)
          substratum(1) {
            survivalRate(percent(obsLive[2][1], densities[1]))
            plot(1) { survivalRate(percent(obsLive[2][1], densities[1])) }
          }
        }
        noResultForStratum(2)
      }

      siteEdited {
        stratum(1) { //
          substratum(1) { plot(1) }
        }
        stratum(2) {
          substratum(2) { plot(2) } // Moved from stratum 1
          substratum(3) { plot(3) }
        }
      }

      observation(3) { plot(3) { species(0, live = obsLive[3][3]) } }

      expectResults(observation = 3) {
        // Stratum 1 has no OBSERVATION_STRATUM_RESULTS row in this observation (no plot in it was
        // observed), so it contributes observation 2's rate along with the 2 ha area stored on
        // that row.
        val stratum1ObsRate2 = percent(obsLive[2][1] + obsLive[1][2], densities[1] + densities[2])
        val stratum2ObsRate3 = percent(obsLive[1][2] + obsLive[3][3], densities[2] + densities[3])
        survivalRate(areaWeightedSiteRate(listOf(200 to stratum1ObsRate2, 18 to stratum2ObsRate3)))
        noResultForStratum(1)
        stratum(2) {
          // Should pull substratum 2 rate from observation 1, but credit it to stratum 2
          // thanks to the map edit
          survivalRate(stratum2ObsRate3)
          noResultForSubstratum(2)
          substratum(3) { survivalRate(percent(obsLive[3][3], densities[3])) }
        }
      }
    }
  }

  @Test
  fun `survival rate with geometry change between observations, includes temp`() {
    val newPlantingSiteId =
        insertPlantingSite(areaHa = BigDecimal(2500), survivalRateIncludesTempPlots = true)
    every { user.canReadPlantingSite(newPlantingSiteId) } returns true

    fun updatePlantingSite() {
      // change plot 112 to permanent and adds plot 312 to site (also temp)
      // adds all history objects that would occur with this edit
      insertPlantingSiteHistory()
      val stratum1 = stratumIds["Stratum1"]!!
      val stratum2 = stratumIds["Stratum2"]!!
      val newStratum1History = insertStratumHistory(stratumId = stratum1)
      val newStratum2History = insertStratumHistory(stratumId = stratum2)
      val substratum1 = substratumIds["Substratum1"]!!
      val substratum2 = substratumIds["Substratum2"]!!
      val substratum3 = substratumIds["Substratum3"]!!
      val newSubstratum1History =
          insertSubstratumHistory(
              substratumId = substratum1,
              stratumHistoryId = newStratum1History,
          )
      val newSubstratum2History =
          insertSubstratumHistory(
              substratumId = substratum2,
              stratumHistoryId = newStratum1History,
          )
      val newSubstratum3History =
          insertSubstratumHistory(
              substratumId = substratum3,
              stratumHistoryId = newStratum2History,
          )
      plotHistoryIds[plotIds["111"]!!] =
          insertMonitoringPlotHistory(
              monitoringPlotId = plotIds["111"]!!,
              substratumId = substratum1,
              substratumHistoryId = newSubstratum1History,
          )
      val plot2 = plotIds["112"]!!
      dslContext
          .update(MONITORING_PLOTS)
          .set(MONITORING_PLOTS.PERMANENT_INDEX, 112)
          .where(MONITORING_PLOTS.ID.eq(plot2))
          .execute()
      plotHistoryIds[plot2] =
          insertMonitoringPlotHistory(
              monitoringPlotId = plot2,
              substratumId = substratum1,
              substratumHistoryId = newSubstratum1History,
          )
      permanentPlotNumbers.add("112")
      permanentPlotIds.add(plot2)
      val species1 = speciesIds["Species 0"]!!
      val species2 = speciesIds["Species 1"]!!
      insertPlotT0Density(
          monitoringPlotId = plot2,
          speciesId = species1,
          plotDensity = BigDecimal.valueOf(30).toPlantsPerHectare(),
      )
      insertPlotT0Density(
          monitoringPlotId = plot2,
          speciesId = species2,
          plotDensity = BigDecimal.valueOf(40).toPlantsPerHectare(),
      )
      plotHistoryIds[plotIds["211"]!!] =
          insertMonitoringPlotHistory(
              monitoringPlotId = plotIds["211"]!!,
              substratumId = substratum2,
              substratumHistoryId = newSubstratum2History,
          )
      val plot212 = plotIds["212"]!!
      dslContext
          .update(MONITORING_PLOTS)
          .set(
              MONITORING_PLOTS.SUBSTRATUM_ID,
              DSL.castNull(SubstratumId::class.java),
          )
          .where(MONITORING_PLOTS.ID.eq(plot212))
          .execute()
      plotHistoryIds[plot212] =
          insertMonitoringPlotHistory(
              monitoringPlotId = plot212,
              substratumId = null,
              substratumHistoryId = null,
          )
      plotHistoryIds[plotIds["311"]!!] =
          insertMonitoringPlotHistory(
              monitoringPlotId = plotIds["311"]!!,
              substratumId = substratum3,
              substratumHistoryId = newSubstratum3History,
          )

      val newPlotId =
          insertMonitoringPlot(
              insertHistory = false,
              substratumId = substratum3,
              plotNumber = 312,
              sizeMeters = 30,
              permanentIndex = null,
          )
      plotHistoryIds[newPlotId] =
          insertMonitoringPlotHistory(
              substratumId = substratum3,
              substratumHistoryId = newSubstratum3History,
          )
      plotIds["312"] = newPlotId
    }

    val prefix = "/tracking/observation/SurvivalRateSiteGeometryChangeTemp"
    val numSpecies = 2

    runSurvivalRateScenario(
        prefix,
        numSpecies,
    ) {
      updatePlantingSite()

      importObservationsCsv(prefix, numSpecies, 1, Instant.EPOCH.plusSeconds(10), false)
    }

    // ensure that observation1 didn't change
    val observation1Expected = loadExpectedSurvivalRates(prefix, numSpecies)
    val observation1Result =
        resultsStoreV2.fetchByPlantingSiteId(inserted.plantingSiteId, limit = 2)[1]
    val observation1Actual =
        ratesObjectFromResults(
            observation1Result,
            inserted.plantingSiteId,
            observation1Result.survivalRate,
        )
    assertSurvivalRates(observation1Expected, observation1Actual, "Observation 1 shouldn't change")
  }

  private var lastCoord: Int = 1

  private fun runSurvivalRateScenario(
      prefix: String,
      numSpecies: Int,
      changeFunction: (() -> Unit)? = null,
  ) {
    importSiteFromCsvFile(prefix, 30)
    observationId = insertObservation()
    importT0DensitiesCsv(prefix)
    importT0StratumDensitiesCsv(prefix)
    importObservationsCsv(prefix, numSpecies, 0, Instant.EPOCH, false)

    val expectedRates = loadExpectedSurvivalRates(prefix, numSpecies)
    assertSurvivalRates(expectedRates, "$prefix - Survival Rate")

    if (changeFunction == null) {
      return
    }

    changeFunction()

    val ratesAfterChange = loadExpectedSurvivalRates("$prefix/AfterUpdate", numSpecies)
    assertSurvivalRates(ratesAfterChange, "$prefix - Survival Rate After Change")
  }

  private fun loadExpectedSurvivalRates(
      prefix: String,
      numSpecies: Int,
  ): SurvivalRates {
    val speciesIds = (0 until numSpecies).map { "Species $it" to this.speciesIds["Species $it"]!! }

    val plotRates = mutableMapOf<Any, Map<SpeciesId?, Number?>>()
    mapCsv("$prefix/PlotRates.csv", 1) { cols ->
      val plotName = cols[0]
      val plotId = plotIds[plotName] ?: throw IllegalArgumentException("Plot $plotName not found")
      val ratesMap = mutableMapOf<SpeciesId?, Number?>()

      for ((index, speciesPair) in speciesIds.withIndex()) {
        val rateStr = cols[index + 2].takeIf { it.isNotEmpty() }
        val rate = rateStr?.removeSuffix("%")?.toDoubleOrNull()
        if (rate != null) {
          ratesMap[speciesPair.second] = rate
        }
      }
      cols[1]
          .takeIf { it.isNotEmpty() }
          ?.let { ratesMap[null] = it.removeSuffix("%").toDoubleOrNull() }
      plotRates[plotId] = ratesMap
    }

    val substratumRates = mutableMapOf<Any, Map<SpeciesId?, Number?>>()
    mapCsv("$prefix/SubstratumRates.csv", 1) { cols ->
      val substratumName = cols[0]
      val substratumId =
          substratumIds[substratumName]
              ?: throw IllegalArgumentException("Substratum $substratumName not found")
      val ratesMap = mutableMapOf<SpeciesId?, Number?>()

      for ((index, speciesPair) in speciesIds.withIndex()) {
        val rateStr = cols[index + 2].takeIf { it.isNotEmpty() }
        val rate = rateStr?.removeSuffix("%")?.toDoubleOrNull()
        if (rate != null) {
          ratesMap[speciesPair.second] = rate
        }
      }
      cols[1]
          .takeIf { it.isNotEmpty() }
          ?.let { ratesMap[null] = it.removeSuffix("%").toDoubleOrNull() }
      substratumRates[substratumId] = ratesMap
    }

    val stratumRates = mutableMapOf<Any, Map<SpeciesId?, Number?>>()
    mapCsv("$prefix/StratumRates.csv", 1) { cols ->
      val stratumName = cols[0]
      val stratumId =
          stratumIds[stratumName]
              ?: throw IllegalArgumentException("Stratum $stratumName not found")
      val ratesMap = mutableMapOf<SpeciesId?, Number?>()

      for ((index, speciesPair) in speciesIds.withIndex()) {
        val rateStr = cols[index + 2].takeIf { it.isNotEmpty() }
        val rate = rateStr?.removeSuffix("%")?.toDoubleOrNull()
        if (rate != null) {
          ratesMap[speciesPair.second] = rate
        }
      }
      cols[1]
          .takeIf { it.isNotEmpty() }
          ?.let { ratesMap[null] = it.removeSuffix("%").toDoubleOrNull() }
      stratumRates[stratumId] = ratesMap
    }

    val siteRates = mutableMapOf<Any, Map<SpeciesId?, Number?>>()
    mapCsv("$prefix/SiteRates.csv", 1) { cols ->
      val ratesMap = mutableMapOf<SpeciesId?, Number?>()

      for ((index, speciesPair) in speciesIds.withIndex()) {
        val rateStr = cols[index + 2].takeIf { it.isNotEmpty() }
        val rate = rateStr?.removeSuffix("%")?.toDoubleOrNull()
        if (rate != null) {
          ratesMap[speciesPair.second] = rate
        }
      }
      cols[1]
          .takeIf { it.isNotEmpty() }
          ?.let { ratesMap[null] = it.removeSuffix("%").toDoubleOrNull() }
      siteRates[inserted.plantingSiteId] = ratesMap
    }

    return SurvivalRates(plotRates, substratumRates, stratumRates, siteRates)
  }

  @Test
  fun `abandoning an observation rolls its unobserved substrata forward into the rollups`() {
    val speciesId = insertSpecies()
    insertPlotT0Density(
        monitoringPlotId = plotId,
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(10).toPlantsPerHectare(),
    )

    val substratumB = insertSubstratum()
    val plotB = insertMonitoringPlot(permanentIndex = 2, substratumId = substratumB)
    insertPlotT0Density(
        monitoringPlotId = plotB,
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(20).toPlantsPerHectare(),
    )

    // observation 1 observes both A and B.
    insertObservationRequestedSubstratum(observationId = observationId, substratumId = substratumB)
    insertObservationPlot(
        observationId = observationId,
        monitoringPlotId = plotB,
        claimedBy = user.userId,
        isPermanent = true,
    )
    observationStore.completePlot(
        observationId,
        plotId,
        emptySet(),
        "Notes",
        observedTime,
        createPlants(mapOf(speciesId to 8), RecordedPlantStatus.Live),
    )
    observationResultsRecalculator.recalculateAllSites()
    observationStore.completePlot(
        observationId,
        plotB,
        emptySet(),
        "Notes",
        observedTime,
        createPlants(mapOf(speciesId to 16), RecordedPlantStatus.Live),
    )
    observationResultsRecalculator.recalculateAllSites()

    // observation 2 requests A and B and has plots in both, but only A's plot is completed before
    // the observation is abandoned, leaving B requested-but-unobserved.
    val observation2 = insertObservation()
    insertObservationRequestedSubstratum(observationId = observation2, substratumId = substratumId)
    insertObservationRequestedSubstratum(observationId = observation2, substratumId = substratumB)
    insertObservationPlot(
        observationId = observation2,
        monitoringPlotId = plotId,
        claimedBy = user.userId,
        isPermanent = true,
    )
    insertObservationPlot(
        observationId = observation2,
        monitoringPlotId = plotB,
        claimedBy = user.userId,
        isPermanent = true,
    )
    observationStore.completePlot(
        observation2,
        plotId,
        emptySet(),
        "Notes",
        observedTime.plusSeconds(10),
        createPlants(mapOf(speciesId to 9), RecordedPlantStatus.Live),
    )
    observationResultsRecalculator.recalculateAllSites()

    observationStore.abandonObservation(observation2)
    observationResultsRecalculator.recalculateAllSites()

    // B was never observed in observation 2, so its dependency row rolls forward to observation 1.
    val bDependency =
        observationDependentSubstrataDao.fetchByObservationId(observation2).single {
          it.dependsOnObservationId != observation2
        }
    assertEquals(
        observationId,
        bDependency.dependsOnObservationId,
        "B should roll forward to observation 1",
    )

    // An abandoned observation is treated like a completed one (its not-observed plot is ignored),
    // so it rolls B forward into the stratum survival rate in both the numerator (live) and the
    // denominator (T0): (A live 9 + B live 16) / (A T0 10 + B T0 20) = 25/30 ~= 83%.
    val stratumResult =
        observationStratumResultsDao.fetchByObservationId(observation2).single {
          it.stratumId == stratumId
        }
    assertEquals(
        83,
        stratumResult.survivalRate,
        "Abandoned observation should roll B's survival rate forward",
    )
    assertNotNull(stratumResult.plantDensity, "Abandoned observation rolls B's density forward")
    // The survival-rate std dev must weigh both A's observed plot and B's rolled-forward plot; with
    // only A's plot it would be 0 (a single sample).
    assertEquals(
        5,
        stratumResult.survivalRateStdDev,
        "Abandoned observation should roll B's plot into the survival-rate std dev",
    )
  }

  @Test
  fun `a full recalculation keeps a rolled-forward substratum's stratum survival rate consistent`() {
    val speciesId = insertSpecies()
    val stratumHistoryId = inserted.stratumHistoryId
    insertPlotT0Density(
        monitoringPlotId = plotId,
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(10).toPlantsPerHectare(),
    )

    val substratumB = insertSubstratum()
    val plotB = insertMonitoringPlot(permanentIndex = 2, substratumId = substratumB)
    insertPlotT0Density(
        monitoringPlotId = plotB,
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(20).toPlantsPerHectare(),
    )

    // observation 1 observes both A and B.
    insertObservationRequestedSubstratum(observationId = observationId, substratumId = substratumB)
    insertObservationPlot(
        observationId = observationId,
        monitoringPlotId = plotB,
        claimedBy = user.userId,
        isPermanent = true,
    )
    observationStore.completePlot(
        observationId,
        plotId,
        emptySet(),
        "Notes",
        observedTime,
        createPlants(mapOf(speciesId to 8), RecordedPlantStatus.Live),
    )
    observationResultsRecalculator.recalculateAllSites()
    observationStore.completePlot(
        observationId,
        plotB,
        emptySet(),
        "Notes",
        observedTime,
        createPlants(mapOf(speciesId to 16), RecordedPlantStatus.Live),
    )
    observationResultsRecalculator.recalculateAllSites()

    // observation 2 observes only A and is abandoned
    val observation2 = insertObservation()
    insertObservationRequestedSubstratum(observationId = observation2, substratumId = substratumId)
    insertObservationRequestedSubstratum(observationId = observation2, substratumId = substratumB)
    insertObservationPlot(
        observationId = observation2,
        monitoringPlotId = plotId,
        claimedBy = user.userId,
        isPermanent = true,
    )
    insertObservationPlot(
        observationId = observation2,
        monitoringPlotId = plotB,
        claimedBy = user.userId,
        isPermanent = true,
    )

    clock.instant = Instant.ofEpochSecond(10)
    observationStore.completePlot(
        observation2,
        plotId,
        emptySet(),
        "Notes",
        observedTime.plusSeconds(10),
        createPlants(mapOf(speciesId to 9), RecordedPlantStatus.Live),
    )
    observationResultsRecalculator.recalculateAllSites()

    observationStore.abandonObservation(observation2)
    observationResultsRecalculator.recalculateAllSites()

    assertTableEquals(
        ObservedStratumSpeciesTotalsRecord(
            observationId = observation2,
            stratumId = stratumId,
            stratumHistoryId = stratumHistoryId,
            certaintyId = RecordedSpeciesCertainty.Known,
            speciesId = speciesId,
            speciesName = null,
            totalLive = 9,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 25,
            survivalRate = 83,
        ),
        message = "Stratum species totals for observation 2 uses data from observation 1",
        where = OBSERVED_STRATUM_SPECIES_TOTALS.OBSERVATION_ID.eq(observation2),
    )

    observationStore.updateMonitoringSpecies(
        observationId,
        plotB,
        RecordedSpeciesCertainty.Known,
        speciesId,
        null,
    ) { model ->
      model.copy(totalLive = 6)
    }
    observationResultsRecalculator.recalculateAllSites()

    assertTableEquals(
        ObservedStratumSpeciesTotalsRecord(
            observationId = observation2,
            stratumId = stratumId,
            stratumHistoryId = stratumHistoryId,
            certaintyId = RecordedSpeciesCertainty.Known,
            speciesId = speciesId,
            speciesName = null,
            totalLive = 9,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 15,
            survivalRate = 50,
        ),
        message = "Stratum species totals for observation 2 after editing observation 1's B data",
        where = OBSERVED_STRATUM_SPECIES_TOTALS.OBSERVATION_ID.eq(observation2),
    )
  }

  @Test
  fun `site survival rate rolls forward a stratum the observation skipped`() {
    val speciesId = insertSpecies()
    insertPlotT0Density(
        monitoringPlotId = plotId,
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(10).toPlantsPerHectare(),
    )

    val stratumB = insertStratum()
    val substratumB = insertSubstratum()
    val plotB = insertMonitoringPlot(permanentIndex = 2, substratumId = substratumB)
    insertPlotT0Density(
        monitoringPlotId = plotB,
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(20).toPlantsPerHectare(),
    )

    // Observation 1 observes both strata: A is 10/10 = 100%, B is 10/20 = 50%. The substrata have
    // the same area, so the site is (100 + 50) / 2 = 75%.
    insertObservationRequestedSubstratum(observationId = observationId, substratumId = substratumB)
    insertObservationPlot(
        observationId = observationId,
        monitoringPlotId = plotB,
        claimedBy = user.userId,
        isPermanent = true,
    )
    observationStore.completePlot(
        observationId,
        plotId,
        emptySet(),
        "Notes",
        observedTime,
        createPlants(mapOf(speciesId to 10), RecordedPlantStatus.Live),
    )
    observationResultsRecalculator.recalculateAllSites()
    observationStore.completePlot(
        observationId,
        plotB,
        emptySet(),
        "Notes",
        observedTime,
        createPlants(mapOf(speciesId to 10), RecordedPlantStatus.Live),
    )
    observationResultsRecalculator.recalculateAllSites()

    // Observation 2 observes only stratum A: 8/10 = 80%.
    clock.instant = Instant.ofEpochSecond(10)
    val observation2 = insertObservation()
    insertObservationRequestedSubstratum(observationId = observation2, substratumId = substratumId)
    insertObservationPlot(
        observationId = observation2,
        monitoringPlotId = plotId,
        claimedBy = user.userId,
        isPermanent = true,
    )
    observationStore.completePlot(
        observation2,
        plotId,
        emptySet(),
        "Notes",
        observedTime.plusSeconds(10),
        createPlants(mapOf(speciesId to 8), RecordedPlantStatus.Live),
    )
    observationResultsRecalculator.recalculateAllSites()

    assertEquals(
        emptyList<Any>(),
        observationStratumResultsDao.fetchByObservationId(observation2).filter {
          it.stratumId == stratumB
        },
        "Observation 2 should have no stratum results for the stratum it skipped",
    )

    val rolledForward = observationSiteResultsDao.fetchOneByObservationId(observation2)!!

    assertAll(
        {
          assertEquals(
              65,
              rolledForward.survivalRate,
              "Site rate should weigh B's rate from observation 1 with A's from observation 2",
          )
        },
        {
          assertEqualsIgnoreScale(
              BigDecimal(2),
              rolledForward.survivalRateArea,
              "Site area should include the skipped stratum",
          )
        },
    )

    // Editing B's data in observation 1 raises B to 20/20 = 100%, which observation 2 rolls
    // forward: (80 + 100) / 2 = 90%.
    observationStore.updateMonitoringSpecies(
        observationId,
        plotB,
        RecordedSpeciesCertainty.Known,
        speciesId,
        null,
    ) { model ->
      model.copy(totalLive = 20)
    }
    observationResultsRecalculator.recalculateAllSites()

    assertEquals(
        90,
        observationSiteResultsDao.fetchOneByObservationId(observation2)!!.survivalRate,
        "Site rate after editing the skipped stratum's data in observation 1",
    )
  }

  @Test
  fun `site survival rate rolls a stratum forward past an observation that lacks its results`() {
    every { user.canReadPlantingSite(any()) } returns true
    every { user.canUpdatePlantingSite(any()) } returns true

    dslContext.deleteFrom(MONITORING_PLOTS).execute()

    scenario {
      siteCreated {
        stratum(1) {
          substratum(1) { plot(1) }
          substratum(2) { plot(2) }
        }
        stratum(2) { substratum(3) { plot(3) } }
      }

      val densities = nullSafeMapOf(1 to 30, 2 to 40, 3 to 50)
      t0DensitySet {
        plot(1) { species(0, density = densities[1]) }
        plot(2) { species(0, density = densities[2]) }
        plot(3) { species(0, density = densities[3]) }
      }

      // Map<observation number, Map<plot number, live plant count>>
      val obsLive =
          nullSafeMapOf(
              1 to nullSafeMapOf(1 to 13, 2 to 14, 3 to 15),
              2 to nullSafeMapOf(2 to 24),
              3 to nullSafeMapOf(1 to 33),
          )

      observation(1) {
        plot(1) { species(0, live = obsLive[1][1]) }
        plot(2) { species(0, live = obsLive[1][2]) }
        plot(3) { species(0, live = obsLive[1][3]) }
      }

      // Only substratum 2 is observed, so stratum 2 gets no results row in this observation.
      observation(2) { plot(2) { species(0, live = obsLive[2][2]) } }

      siteEdited {
        stratum(1) { substratum(1) { plot(1) } }
        stratum(2) {
          substratum(2) { plot(2) } // Moved from stratum 1
          substratum(3) { plot(3) }
        }
      }

      observation(3) { plot(1) { species(0, live = obsLive[3][1]) } }

      expectResults(observation = 3) {
        // Stratum 2 isn't observed here. Its substratum 2 was last observed in observation 2, but
        // under stratum 1, so observation 2 holds no stratum 2 results to roll forward; the rollup
        // has to reach further back to observation 1, which does. That gives stratum 2 substratum
        // 3's rate over the 1 ha area stored on the observation 1 row, against stratum 1's own row
        // covering substratum 1's post-edit 0.09 ha:
        //
        //   (110 * 0.09 + 30 * 1) / 1.09 = 37
        survivalRate(37)
        stratum(1) {
          survivalRate(percent(obsLive[3][1], densities[1]))
          substratum(1) { survivalRate(percent(obsLive[3][1], densities[1])) }
        }
        noResultForStratum(2)
      }
    }
  }

  @Test
  fun `editing a removed substratum updates observations that roll its stratum forward`() {
    every { user.canReadPlantingSite(any()) } returns true
    every { user.canUpdatePlantingSite(any()) } returns true
    every { user.canUpdateObservationQuantities(any()) } returns true

    dslContext.deleteFrom(MONITORING_PLOTS).execute()

    scenario {
      siteCreated {
        stratum(1) {
          substratum(1) { plot(1) }
          substratum(2) { plot(2) }
        }
        stratum(2) { substratum(3) { plot(3) } }
      }

      val densities = nullSafeMapOf(1 to 30, 2 to 40, 3 to 50)
      t0DensitySet {
        plot(1) { species(0, density = densities[1]) }
        plot(2) { species(0, density = densities[2]) }
        plot(3) { species(0, density = densities[3]) }
      }

      observation(1) {
        plot(1) { species(0, live = 13) }
        plot(2) { species(0, live = 14) }
        plot(3) { species(0, live = 15) }
      }

      // Substratum 2 is dropped from the site, but stratum 1's observation 1 results still
      // include its data.
      siteEdited {
        stratum(1) { substratum(1) { plot(1) } }
        stratum(2) { substratum(3) { plot(3) } }
      }

      // Stratum 1 isn't observed, so observation 2's site rate rolls its observation 1 row
      // forward.
      observation(2) { plot(3) { species(0, live = 35) } }

      expectResults(observation = 2) {
        // Stratum 1 contributes its observation 1 rate, 27/70 = 39%, over the 2 ha area stored on
        // that row; stratum 2 contributes its own row over substratum 3's post-edit 0.09 ha:
        //
        //   (39 * 2 + 70 * 0.09) / 2.09 = 40
        survivalRate(40)
        noResultForStratum(1)
        stratum(2) { survivalRate(percent(35, densities[3])) }
      }

      // Editing the removed substratum's data in observation 1 leaves stratum 1 with no rate
      // there, which observation 2 has to pick up.
      observationEdited(1) { plot(2) { species(0, live = 1) } }

      expectResults(observation = 2) {
        survivalRate(null)
        noResultForStratum(1)
        stratum(2) { survivalRate(percent(35, densities[3])) }
      }
    }
  }

  @Test
  fun `editing an observation updates observations that depend on it indirectly`() {
    every { user.canReadPlantingSite(any()) } returns true
    every { user.canUpdatePlantingSite(any()) } returns true
    every { user.canUpdateObservationQuantities(any()) } returns true

    dslContext.deleteFrom(MONITORING_PLOTS).execute()

    scenario {
      siteCreated {
        stratum(1) {
          substratum(1) { plot(1) } // Dropped from the site before observation 3
          substratum(2) { plot(2) }
        }
        stratum(2) { substratum(3) { plot(3) } }
      }

      val densities = nullSafeMapOf(1 to 30, 2 to 40, 3 to 50)
      t0DensitySet {
        plot(1) { species(0, density = densities[1]) }
        plot(2) { species(0, density = densities[2]) }
        plot(3) { species(0, density = densities[3]) }
      }

      observation(1) {
        plot(1) { species(0, live = 13) }
        plot(3) { species(0, live = 15) }
      }

      // Substratum 1 isn't observed, so stratum 1's row here rolls its observation 1 data
      // forward alongside substratum 2's: (13 + 24) / (30 + 40) = 53%, over 2 ha.
      observation(2) { plot(2) { species(0, live = 24) } }

      siteEdited {
        stratum(1) { substratum(2) { plot(2) } }
        stratum(2) { substratum(3) { plot(3) } }
      }

      // Stratum 1 isn't observed here either, and its only remaining substratum was last observed
      // in observation 2, so observation 3 rolls observation 2's stratum row forward. Observation
      // 3 has no dependency on observation 1 at all: substratum 1 is gone from its snapshot.
      observation(3) { plot(3) { species(0, live = 35) } }

      expectResults(observation = 3) {
        // (53 * 2 + 70 * 0.09) / 2.09 = 54
        survivalRate(54)
        noResultForStratum(1)
        stratum(2) { survivalRate(percent(35, densities[3])) }
      }

      observationEdited(1) { plot(1) { species(0, live = 3) } }

      // Recalculating observation 2 drops the now-removed substratum 1 from its stratum row,
      // taking it to 24 / 40 = 60% over 1 ha. Observation 3 consumes that row, so it has to be
      // recalculated too even though nothing links it to observation 1:
      //
      //   (60 * 1 + 70 * 0.09) / 1.09 = 61
      expectResults(observation = 3) {
        survivalRate(61)
        noResultForStratum(1)
        stratum(2) { survivalRate(percent(35, densities[3])) }
      }
    }
  }

  private fun createPlants(
      counts: Map<SpeciesId, Int>,
      status: RecordedPlantStatus,
  ): List<NewRecordedTreeModel> {
    var treeNumber = 1
    return counts.flatMap { (speciesId, count) ->
      (1..count).map {
        newRecordedPlant(
            certainty = RecordedSpeciesCertainty.Known,
            gpsCoordinates = point(lastCoord++),
            speciesId = speciesId,
            status = status,
            treeNumber = treeNumber++,
        )
      }
    }
  }

  /**
   * Asserts that the survival rates for each level of the planting site match the expected.
   *
   * The expected survival rates are specified as a list of maps, one for each level of the site, in
   * the order of Plot, Substratum, Stratum, Site. Within the maps, a null SpeciesId represents the
   * total survival rate for that area, e.g. the Plot Survival Rate, across all species in that
   * plot.
   */
  private fun assertSurvivalRates(
      expected: SurvivalRates,
      message: String,
  ) {
    val siteResults = resultsStoreV2.fetchByPlantingSiteId(inserted.plantingSiteId, limit = 1)[0]
    val actual =
        ratesObjectFromResults(siteResults, inserted.plantingSiteId, siteResults.survivalRate)
    assertSurvivalRates(expected, actual, message)
    assertResultTablesSurvivalRates(expected, siteResults.observationId, message)
  }

  private fun assertSurvivalRates(
      expected: SurvivalRates,
      actual: SurvivalRates,
      message: String,
  ) {
    assertAll(
        assertSurvivalRates(expected.plotRates, actual.plotRates, "Plot", message),
        assertSurvivalRates(
            expected.substratumRates,
            actual.substratumRates,
            "Substratum",
            message,
        ),
        assertSurvivalRates(expected.stratumRates, actual.stratumRates, "Stratum", message),
        assertSurvivalRates(expected.siteRates, actual.siteRates, "Site", message),
    )
  }

  private fun assertSurvivalRates(
      expected: Map<Any, Map<SpeciesId?, Number?>>,
      actual: Map<Any, Map<SpeciesId?, Number?>>,
      level: String,
      message: String,
  ): () -> Unit = {
    val allIdsMatch =
        actual.all { (id, actualSpeciesMap) ->
          val expectedSpeciesMap = expected[id] ?: return@all false

          actualSpeciesMap.all { (speciesId, actualRate) ->
            val expectedRate = expectedSpeciesMap[speciesId]
            when {
              expectedRate == null -> actualRate == null
              actualRate == null -> false
              expectedRate is Double -> expectedRate.roundToInt() == actualRate
              else -> expectedRate == actualRate
            }
          } && expectedSpeciesMap.all { (speciesId, _) -> actualSpeciesMap.containsKey(speciesId) }
        } && expected.all { (id, _) -> actual.containsKey(id) }

    if (!allIdsMatch) {
      val expectedString =
          expected.entries
              .sortedBy { "${it.key}" }
              .joinToString("\n") { (id, speciesMap) ->
                "$level $id: {${speciesMap.entries.sortedBy { "${it.key}" }.joinToString(", ") { "SpeciesId: ${it.key} -> SurvivalRate: ${it.value?.let { value -> if (value is Double) value.roundToInt() else value }}" }}}"
              }
      val actualString =
          actual.entries
              .sortedBy { "${it.key}" }
              .joinToString("\n") { (id, speciesMap) ->
                "$level $id: {${speciesMap.entries.sortedBy { "${it.key}" }.joinToString(", ") { "SpeciesId: ${it.key} -> SurvivalRate: ${it.value}" }}}"
              }
      assertEquals(expectedString, actualString, "$message - $level")
    }
  }

  private fun assertResultTablesSurvivalRates(
      expected: SurvivalRates,
      obsId: ObservationId,
      message: String,
  ) {
    val completedPlotIds =
        observationPlotsDao
            .fetchByObservationId(obsId)
            .filter { it.completedTime != null }
            .mapNotNull { it.monitoringPlotId }
            .toSet()
    val plotResults =
        observationPlotResultsDao.fetchByObservationId(obsId).associateBy { it.monitoringPlotId!! }
    val substratumResults =
        observationSubstratumResultsDao.fetchByObservationId(obsId).associateBy {
          it.substratumId!!
        }
    val stratumResults =
        observationStratumResultsDao.fetchByObservationId(obsId).associateBy { it.stratumId!! }
    val siteResult = observationSiteResultsDao.fetchOneByObservationId(obsId)

    val expectedPlotRates =
        completedPlotIds
            .mapNotNull { plotId ->
              val speciesMap = expected.plotRates[plotId] ?: return@mapNotNull null
              if (!speciesMap.containsKey(null)) {
                return@mapNotNull null
              }
              plotId to speciesMap[null]?.toRoundedInt()
            }
            .toMap()
    val expectedSubstratumRates =
        expected.substratumRates
            .filterKeys { it in substratumResults }
            .filterValues { it.containsKey(null) }
            .mapKeys { it.key as SubstratumId }
            .mapValues { it.value[null]?.toRoundedInt() }
    val expectedStratumRates =
        expected.stratumRates
            .filterKeys { it in stratumResults }
            .filterValues { it.containsKey(null) }
            .mapKeys { it.key as StratumId }
            .mapValues { it.value[null]?.toRoundedInt() }
    val expectedSiteRates =
        expected.siteRates
            .filterValues { it.containsKey(null) }
            .mapKeys { it.key as PlantingSiteId }
            .mapValues { it.value[null]?.toRoundedInt() }

    assertAll(
        {
          assertEquals(
              expectedPlotRates,
              plotResults
                  .filterKeys { it in expectedPlotRates }
                  .mapValues { it.value.survivalRate },
              "$message - Raw Plot survival rates",
          )
        },
        {
          assertEquals(
              expectedSubstratumRates,
              substratumResults
                  .filterKeys { it in expectedSubstratumRates }
                  .mapValues { it.value.survivalRate },
              "$message - Raw Substratum survival rates",
          )
        },
        {
          assertEquals(
              expectedStratumRates,
              stratumResults
                  .filterKeys { it in expectedStratumRates }
                  .mapValues { it.value.survivalRate },
              "$message - Raw Stratum survival rates",
          )
        },
        {
          assertEquals(
              expectedSiteRates,
              expectedSiteRates.keys.associateWith { siteResult?.survivalRate },
              "$message - Raw Site survival rates",
          )
        },
    )
  }

  private fun Number.toRoundedInt(): Int = if (this is Double) roundToInt() else toInt()

  private fun ratesObjectFromResults(
      siteResults: ObservationResultsModel,
      plantingSiteId: PlantingSiteId,
      siteSurvivalRateOverride: Int? = siteResults.survivalRate,
  ): SurvivalRates {
    val siteMap = mutableMapOf<SpeciesId?, Int?>()
    val allStrataMap = mutableMapOf<Any, Map<SpeciesId?, Int?>>()
    val allSubstrataMap = mutableMapOf<Any, Map<SpeciesId?, Int?>>()
    val allPlotsMap = mutableMapOf<Any, Map<SpeciesId?, Int?>>()
    siteResults.species
        .filter { it.certainty == RecordedSpeciesCertainty.Known }
        .forEach { species -> siteMap[species.speciesId] = species.survivalRate }
    siteSurvivalRateOverride?.let { siteMap[null] = it }

    siteResults.strata.forEach { stratum ->
      val stratumMap = mutableMapOf<SpeciesId?, Int?>()
      stratum.species
          .filter { it.certainty == RecordedSpeciesCertainty.Known }
          .forEach { species -> stratumMap[species.speciesId] = species.survivalRate }
      stratum.survivalRate?.let { stratumMap[null] = it }

      stratum.substrata.forEach { substratum ->
        val substratumMap = mutableMapOf<SpeciesId?, Int?>()
        substratum.species
            .filter { it.certainty == RecordedSpeciesCertainty.Known }
            .forEach { species -> substratumMap[species.speciesId] = species.survivalRate }
        substratum.survivalRate?.let { substratumMap[null] = it }

        substratum.monitoringPlots.forEach { plot ->
          val plotMap = mutableMapOf<SpeciesId?, Int?>()
          plot.species
              .filter { it.certainty == RecordedSpeciesCertainty.Known }
              .forEach { species -> plotMap[species.speciesId] = species.survivalRate }
          plot.survivalRate?.let { plotMap[null] = it }

          if (plotMap.isNotEmpty()) {
            allPlotsMap[plot.monitoringPlotId] = plotMap
          }
        }

        if (substratumMap.isNotEmpty()) {
          allSubstrataMap[substratum.substratumId!!] = substratumMap
        }
      }

      if (stratumMap.isNotEmpty()) {
        allStrataMap[stratum.stratumId!!] = stratumMap
      }
    }

    return SurvivalRates(
        allPlotsMap,
        allSubstrataMap,
        allStrataMap,
        mapOf(plantingSiteId to siteMap),
    )
  }

  data class SurvivalRates(
      val plotRates: Map<Any, Map<SpeciesId?, Number?>>,
      val substratumRates: Map<Any, Map<SpeciesId?, Number?>>,
      val stratumRates: Map<Any, Map<SpeciesId?, Number?>>,
      val siteRates: Map<Any, Map<SpeciesId?, Number?>>,
  )
}
