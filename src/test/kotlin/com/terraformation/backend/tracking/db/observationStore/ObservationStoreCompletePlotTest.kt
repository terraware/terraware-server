package com.terraformation.backend.tracking.db.observationStore

import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservableCondition
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationPlotStatus
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlotSelectionMode
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.embeddables.pojos.ObservationPlotId
import com.terraformation.backend.db.tracking.tables.pojos.ObservationPlotConditionsRow
import com.terraformation.backend.db.tracking.tables.pojos.ObservedPlotSpeciesTotalsRow
import com.terraformation.backend.db.tracking.tables.pojos.ObservedSiteSpeciesTotalsRow
import com.terraformation.backend.db.tracking.tables.pojos.ObservedStratumSpeciesTotalsRow
import com.terraformation.backend.db.tracking.tables.pojos.ObservedSubstratumSpeciesTotalsRow
import com.terraformation.backend.db.tracking.tables.pojos.RecordedPlantsRow
import com.terraformation.backend.db.tracking.tables.records.ObservationPlotConditionsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationPlotResultsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationPlotsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationSiteResultsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationStratumResultsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationStratumVariabilityRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationSubstratumResultsRecord
import com.terraformation.backend.db.tracking.tables.records.PlantingSitePopulationsRecord
import com.terraformation.backend.db.tracking.tables.records.RecordedPlantsRecord
import com.terraformation.backend.db.tracking.tables.records.StratumPopulationsRecord
import com.terraformation.backend.db.tracking.tables.records.SubstratumPopulationsRecord
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_DEPENDENT_SUBSTRATA
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_SITE_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_STRATUM_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_STRATUM_VARIABILITY
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_SUBSTRATUM_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_PLOT_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_SITE_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_STRATUM_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_SUBSTRATUM_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.RECORDED_PLANTS
import com.terraformation.backend.point
import com.terraformation.backend.tracking.db.PlotAlreadyCompletedException
import com.terraformation.backend.tracking.db.PlotNotInObservationException
import com.terraformation.backend.tracking.db.completePlot
import com.terraformation.backend.tracking.event.ObservationCompletedEvent
import com.terraformation.backend.tracking.model.ConfidenceLevel
import com.terraformation.backend.tracking.model.MeasuredVariability
import com.terraformation.backend.tracking.model.VariabilityCalculator
import com.terraformation.backend.util.toPlantsPerHectare
import io.mockk.every
import java.math.BigDecimal
import java.time.Instant
import kotlin.math.roundToInt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.security.access.AccessDeniedException

class ObservationStoreCompletePlotTest : BaseObservationStoreTest() {
  private lateinit var observationId: ObservationId
  private lateinit var plotId: MonitoringPlotId

  @BeforeEach
  fun insertDetailedSiteAndObservation() {
    insertStratum()
    insertSubstratum()
    plotId = insertMonitoringPlot()
    observationId = insertObservation()
    insertObservationRequestedSubstratum()
    every { user.canUpdateObservationQuantities(any()) } returns true
  }

  @ParameterizedTest
  @EnumSource(ObservationType::class, names = ["Monitoring"], mode = EnumSource.Mode.EXCLUDE)
  fun `rejects plants for non-monitoring observations before completing plot`(
      type: ObservationType
  ) {
    val biomassObservationId = insertObservation(observationType = type)
    val biomassPlotId = insertMonitoringPlot()
    insertObservationPlot(
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = biomassPlotId,
        observationId = biomassObservationId,
    )
    val plants =
        listOf(
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Other,
                gpsCoordinates = point(1),
                speciesName = "Other",
                statusId = RecordedPlantStatus.Live,
            )
        )

    val exception =
        assertThrows<IllegalArgumentException> {
          store.completePlot(
              observationId = biomassObservationId,
              monitoringPlotId = biomassPlotId,
              conditions = emptySet(),
              notes = null,
              observedTime = Instant.EPOCH,
              plants = plants,
          )
        }

    assertEquals("Only Monitoring observations may contain recorded plants", exception.message)
    assertTableEmpty(RECORDED_PLANTS)
    assertEquals(
        ObservationPlotStatus.Claimed,
        observationPlotsDao
            .fetchByObservationPlotId(ObservationPlotId(biomassObservationId, biomassPlotId))
            .single()
            .statusId,
        "Plot status",
    )
  }

  @Test
  fun `records plot data`() {
    val speciesId = insertSpecies()
    insertObservationPlot(claimedBy = user.userId, claimedTime = Instant.EPOCH)
    insertMonitoringPlot()
    insertObservationPlot(claimedBy = user.userId, claimedTime = Instant.EPOCH)
    insertObservation()
    insertObservationRequestedSubstratum()
    insertObservationPlot(
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plotId,
    )

    val initialRows = observationPlotsDao.findAll()

    val observedTime = Instant.ofEpochSecond(1)
    clock.instant = Instant.ofEpochSecond(123)

    val recordedPlants =
        listOf(
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Live,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Unknown,
                gpsCoordinates = point(2),
                statusId = RecordedPlantStatus.Dead,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Other,
                gpsCoordinates = point(3),
                speciesName = "Who knows",
                statusId = RecordedPlantStatus.Existing,
            ),
        )

    store.completePlot(
        observationId,
        plotId,
        setOf(ObservableCondition.AnimalDamage, ObservableCondition.FastGrowth),
        "Notes",
        observedTime,
        recordedPlants,
    )
    recalculator.recalculateAllSites()

    val expectedConditions =
        setOf(
            ObservationPlotConditionsRow(observationId, plotId, ObservableCondition.AnimalDamage),
            ObservationPlotConditionsRow(observationId, plotId, ObservableCondition.FastGrowth),
        )

    val expectedPlants =
        listOf(
            RecordedPlantsRecord(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                monitoringPlotId = plotId,
                observationId = observationId,
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Live,
            ),
            RecordedPlantsRecord(
                certaintyId = RecordedSpeciesCertainty.Unknown,
                gpsCoordinates = point(2),
                monitoringPlotId = plotId,
                observationId = observationId,
                statusId = RecordedPlantStatus.Dead,
            ),
            RecordedPlantsRecord(
                certaintyId = RecordedSpeciesCertainty.Other,
                gpsCoordinates = point(3),
                monitoringPlotId = plotId,
                observationId = observationId,
                speciesName = "Who knows",
                statusId = RecordedPlantStatus.Existing,
            ),
        )
    // Verify that only the row for this plot in this observation was updated.
    val expectedRows =
        initialRows
            .map { row ->
              if (row.observationId == observationId && row.monitoringPlotId == plotId) {
                row.copy(
                    completedBy = user.userId,
                    completedTime = clock.instant,
                    notes = "Notes",
                    observedTime = observedTime,
                    statusId = ObservationPlotStatus.Completed,
                )
              } else {
                row
              }
            }
            .toSet()

    assertEquals(expectedConditions, observationPlotConditionsDao.findAll().toSet())
    assertTableEquals(expectedPlants)
    assertEquals(expectedRows, observationPlotsDao.findAll().toSet())

    assertEquals(
        observedTime,
        substrataDao.fetchOneById(inserted.substratumId)?.observedTime,
        "Substratum observed time",
    )
  }

  @Test
  fun `updates observed species totals`() {
    val speciesId1 = insertSpecies()
    val speciesId2 = insertSpecies()
    val speciesId3 = insertSpecies()
    val plot1HistoryId = inserted.monitoringPlotHistoryId
    val stratum1HistoryId = inserted.stratumHistoryId
    val stratum1Substratum1HistoryId = inserted.substratumHistoryId
    val plantingSiteHistoryId = inserted.plantingSiteHistoryId
    insertObservationPlot(claimedBy = user.userId, claimedTime = Instant.EPOCH, isPermanent = true)
    insertPlotT0Density(
        speciesId = speciesId1,
        plotDensity = BigDecimal.valueOf(1).toPlantsPerHectare(),
    )
    insertPlotT0Density(
        speciesId = speciesId2,
        plotDensity = BigDecimal.valueOf(2).toPlantsPerHectare(),
    )
    insertPlotT0Density(
        speciesId = speciesId3,
        plotDensity = BigDecimal.valueOf(3).toPlantsPerHectare(),
    )
    val stratumId1 = inserted.stratumId
    val stratum1SubstratumId1 = inserted.substratumId
    val stratum1PlotId2 = insertMonitoringPlot()
    val stratum1Plot2HistoryId = inserted.monitoringPlotHistoryId
    insertObservationPlot(claimedBy = user.userId, claimedTime = Instant.EPOCH, isPermanent = false)
    // excluded densities because not permanent
    insertPlotT0Density(
        speciesId = speciesId1,
        plotDensity = BigDecimal.valueOf(4).toPlantsPerHectare(),
    )
    insertPlotT0Density(
        speciesId = speciesId2,
        plotDensity = BigDecimal.valueOf(5).toPlantsPerHectare(),
    )
    insertPlotT0Density(
        speciesId = speciesId3,
        plotDensity = BigDecimal.valueOf(6).toPlantsPerHectare(),
    )
    val stratumId2 = insertStratum()
    val stratum2HistoryId = inserted.stratumHistoryId
    val stratum2SubstratumId1 = insertSubstratum()
    val stratum2Substratum1HistoryId = inserted.substratumHistoryId
    insertObservationRequestedSubstratum()
    val stratum2PlotId1 = insertMonitoringPlot()
    val stratum2Plot1HistoryId = inserted.monitoringPlotHistoryId
    insertObservationPlot(claimedBy = user.userId, claimedTime = Instant.EPOCH, isPermanent = true)
    insertPlotT0Density(
        speciesId = speciesId1,
        plotDensity = BigDecimal.valueOf(7).toPlantsPerHectare(),
    )
    insertPlotT0Density(
        speciesId = speciesId2,
        plotDensity = BigDecimal.valueOf(8).toPlantsPerHectare(),
    )
    insertPlotT0Density(
        speciesId = speciesId3,
        plotDensity = BigDecimal.valueOf(9).toPlantsPerHectare(),
    )

    // We want to verify that the "plants since last observation" numbers aren't reset until all
    // the plots are completed.
    insertMonitoringPlot()
    insertObservationPlot()
    // excluded densities because not permanent
    insertPlotT0Density(
        speciesId = speciesId1,
        plotDensity = BigDecimal.valueOf(10).toPlantsPerHectare(),
    )
    insertPlotT0Density(
        speciesId = speciesId2,
        plotDensity = BigDecimal.valueOf(11).toPlantsPerHectare(),
    )
    insertPlotT0Density(
        speciesId = speciesId3,
        plotDensity = BigDecimal.valueOf(12).toPlantsPerHectare(),
    )
    insertPlantingSitePopulation(totalPlants = 3)
    insertStratumPopulation(totalPlants = 2)
    insertSubstratumPopulation(totalPlants = 1)

    val observedTime = Instant.ofEpochSecond(1)
    clock.instant = Instant.ofEpochSecond(123)

    store.completePlot(
        observationId,
        plotId,
        emptySet(),
        "Notes",
        observedTime,
        listOf(
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId1,
                statusId = RecordedPlantStatus.Live,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId1,
                statusId = RecordedPlantStatus.Live,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId1,
                statusId = RecordedPlantStatus.Dead,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId1,
                statusId = RecordedPlantStatus.Existing,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId2,
                statusId = RecordedPlantStatus.Dead,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId3,
                statusId = RecordedPlantStatus.Existing,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Other,
                gpsCoordinates = point(1),
                speciesName = "Other 1",
                statusId = RecordedPlantStatus.Live,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Other,
                gpsCoordinates = point(1),
                speciesName = "Other 1",
                statusId = RecordedPlantStatus.Dead,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Other,
                gpsCoordinates = point(1),
                speciesName = "Other 2",
                statusId = RecordedPlantStatus.Live,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Unknown,
                gpsCoordinates = point(1),
                statusId = RecordedPlantStatus.Live,
            ),
        ),
    )
    recalculator.recalculateAllSites()

    val stratum1Plot1Species1Totals =
        ObservedPlotSpeciesTotalsRow(
            observationId = observationId,
            monitoringPlotId = plotId,
            speciesId = speciesId1,
            certaintyId = RecordedSpeciesCertainty.Known,
            totalLive = 2,
            totalDead = 1,
            totalExisting = 1,
            permanentLive = 2,
            survivalRate = 2 * 100 / 1,
            monitoringPlotHistoryId = plot1HistoryId,
        )
    // Parameter names omitted after this to keep the test method size manageable.
    val stratum1Plot1Species2Totals =
        ObservedPlotSpeciesTotalsRow(
            observationId,
            plotId,
            speciesId2,
            null,
            RecordedSpeciesCertainty.Known,
            0,
            1,
            0,
            0,
            0,
            monitoringPlotHistoryId = plot1HistoryId,
        )
    val stratum1Plot1Species3Totals =
        ObservedPlotSpeciesTotalsRow(
            observationId,
            plotId,
            speciesId3,
            null,
            RecordedSpeciesCertainty.Known,
            0,
            0,
            1,
            0,
            0,
            monitoringPlotHistoryId = plot1HistoryId,
        )
    val stratum1Plot1Other1Totals =
        ObservedPlotSpeciesTotalsRow(
            observationId,
            plotId,
            null,
            "Other 1",
            RecordedSpeciesCertainty.Other,
            1,
            1,
            0,
            1,
            monitoringPlotHistoryId = plot1HistoryId,
        )
    val stratum1Plot1Other2Totals =
        ObservedPlotSpeciesTotalsRow(
            observationId,
            plotId,
            null,
            "Other 2",
            RecordedSpeciesCertainty.Other,
            1,
            0,
            0,
            1,
            monitoringPlotHistoryId = plot1HistoryId,
        )
    val stratum1Plot1UnknownTotals =
        ObservedPlotSpeciesTotalsRow(
            observationId,
            plotId,
            null,
            null,
            RecordedSpeciesCertainty.Unknown,
            1,
            0,
            0,
            1,
            monitoringPlotHistoryId = plot1HistoryId,
        )
    var siteSpecies1Totals =
        ObservedSiteSpeciesTotalsRow(
            observationId,
            inserted.plantingSiteId,
            speciesId1,
            null,
            RecordedSpeciesCertainty.Known,
            2,
            1,
            1,
            2,
            2 * 100 / 1,
            plantingSiteHistoryId = plantingSiteHistoryId,
        )
    val siteSpecies2Totals =
        ObservedSiteSpeciesTotalsRow(
            observationId,
            inserted.plantingSiteId,
            speciesId2,
            null,
            RecordedSpeciesCertainty.Known,
            0,
            1,
            0,
            0,
            0,
            plantingSiteHistoryId = plantingSiteHistoryId,
        )
    var siteSpecies3Totals =
        ObservedSiteSpeciesTotalsRow(
            observationId,
            inserted.plantingSiteId,
            speciesId3,
            null,
            RecordedSpeciesCertainty.Known,
            0,
            0,
            1,
            0,
            0,
            plantingSiteHistoryId = plantingSiteHistoryId,
        )
    var siteOther1Totals =
        ObservedSiteSpeciesTotalsRow(
            observationId,
            plantingSiteId,
            null,
            "Other 1",
            RecordedSpeciesCertainty.Other,
            1,
            1,
            0,
            1,
            plantingSiteHistoryId = plantingSiteHistoryId,
        )
    val siteOther2Totals =
        ObservedSiteSpeciesTotalsRow(
            observationId,
            plantingSiteId,
            null,
            "Other 2",
            RecordedSpeciesCertainty.Other,
            1,
            0,
            0,
            1,
            plantingSiteHistoryId = plantingSiteHistoryId,
        )
    var siteUnknownTotals =
        ObservedSiteSpeciesTotalsRow(
            observationId,
            plantingSiteId,
            null,
            null,
            RecordedSpeciesCertainty.Unknown,
            1,
            0,
            0,
            1,
            plantingSiteHistoryId = plantingSiteHistoryId,
        )
    var stratum1Species1Totals =
        ObservedStratumSpeciesTotalsRow(
            observationId,
            stratumId1,
            speciesId1,
            null,
            RecordedSpeciesCertainty.Known,
            2,
            1,
            1,
            2,
            2 * 100 / 1,
            stratumHistoryId = stratum1HistoryId,
        )
    val stratum1Species2Totals =
        ObservedStratumSpeciesTotalsRow(
            observationId,
            stratumId1,
            speciesId2,
            null,
            RecordedSpeciesCertainty.Known,
            0,
            1,
            0,
            0,
            0,
            stratumHistoryId = stratum1HistoryId,
        )
    var stratum1Species3Totals =
        ObservedStratumSpeciesTotalsRow(
            observationId,
            stratumId1,
            speciesId3,
            null,
            RecordedSpeciesCertainty.Known,
            0,
            0,
            1,
            0,
            0,
            stratumHistoryId = stratum1HistoryId,
        )
    val stratum1Other1Totals =
        ObservedStratumSpeciesTotalsRow(
            observationId,
            stratumId1,
            null,
            "Other 1",
            RecordedSpeciesCertainty.Other,
            1,
            1,
            0,
            1,
            stratumHistoryId = stratum1HistoryId,
        )
    val stratum1Other2Totals =
        ObservedStratumSpeciesTotalsRow(
            observationId,
            stratumId1,
            null,
            "Other 2",
            RecordedSpeciesCertainty.Other,
            1,
            0,
            0,
            1,
            stratumHistoryId = stratum1HistoryId,
        )
    var stratum1UnknownTotals =
        ObservedStratumSpeciesTotalsRow(
            observationId,
            stratumId1,
            null,
            null,
            RecordedSpeciesCertainty.Unknown,
            1,
            0,
            0,
            1,
            stratumHistoryId = stratum1HistoryId,
        )
    var stratum1Substratum1Species1Totals =
        ObservedSubstratumSpeciesTotalsRow(
            observationId,
            stratum1SubstratumId1,
            speciesId1,
            null,
            RecordedSpeciesCertainty.Known,
            2,
            1,
            1,
            2,
            2 * 100 / 1,
            substratumHistoryId = stratum1Substratum1HistoryId,
        )
    val stratum1Substratum1Species2Totals =
        ObservedSubstratumSpeciesTotalsRow(
            observationId,
            stratum1SubstratumId1,
            speciesId2,
            null,
            RecordedSpeciesCertainty.Known,
            0,
            1,
            0,
            0,
            0,
            substratumHistoryId = stratum1Substratum1HistoryId,
        )
    var stratum1Substratum1Species3Totals =
        ObservedSubstratumSpeciesTotalsRow(
            observationId,
            stratum1SubstratumId1,
            speciesId3,
            null,
            RecordedSpeciesCertainty.Known,
            0,
            0,
            1,
            0,
            0,
            substratumHistoryId = stratum1Substratum1HistoryId,
        )
    val stratum1Substratum1Other1Totals =
        ObservedSubstratumSpeciesTotalsRow(
            observationId,
            stratum1SubstratumId1,
            null,
            "Other 1",
            RecordedSpeciesCertainty.Other,
            1,
            1,
            0,
            1,
            substratumHistoryId = stratum1Substratum1HistoryId,
        )
    val stratum1Substratum1Other2Totals =
        ObservedSubstratumSpeciesTotalsRow(
            observationId,
            stratum1SubstratumId1,
            null,
            "Other 2",
            RecordedSpeciesCertainty.Other,
            1,
            0,
            0,
            1,
            substratumHistoryId = stratum1Substratum1HistoryId,
        )
    var stratum1Substratum1UnknownTotals =
        ObservedSubstratumSpeciesTotalsRow(
            observationId,
            stratum1SubstratumId1,
            null,
            null,
            RecordedSpeciesCertainty.Unknown,
            1,
            0,
            0,
            1,
            substratumHistoryId = stratum1Substratum1HistoryId,
        )

    helper.assertTotals(
        setOf(
            siteOther1Totals,
            siteOther2Totals,
            siteSpecies1Totals,
            siteSpecies2Totals,
            siteSpecies3Totals,
            siteUnknownTotals,
            stratum1Other1Totals,
            stratum1Other2Totals,
            stratum1Plot1Other1Totals,
            stratum1Plot1Other2Totals,
            stratum1Plot1Species1Totals,
            stratum1Plot1Species2Totals,
            stratum1Plot1Species3Totals,
            stratum1Plot1UnknownTotals,
            stratum1Species1Totals,
            stratum1Species2Totals,
            stratum1Species3Totals,
            stratum1Substratum1Other1Totals,
            stratum1Substratum1Other2Totals,
            stratum1Substratum1Species1Totals,
            stratum1Substratum1Species2Totals,
            stratum1Substratum1Species3Totals,
            stratum1Substratum1UnknownTotals,
            stratum1UnknownTotals,
        ),
        "Totals after first plot completed",
    )

    store.completePlot(
        observationId,
        stratum1PlotId2,
        emptySet(),
        null,
        observedTime,
        listOf(
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId1,
                statusId = RecordedPlantStatus.Live,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId3,
                statusId = RecordedPlantStatus.Existing,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Unknown,
                gpsCoordinates = point(1),
                statusId = RecordedPlantStatus.Live,
            ),
        ),
    )
    recalculator.recalculateAllSites()

    // no survival rates here because it's not a permanent plot
    val stratum1Plot2Species1Totals =
        ObservedPlotSpeciesTotalsRow(
            observationId,
            stratum1PlotId2,
            speciesId1,
            null,
            RecordedSpeciesCertainty.Known,
            1,
            0,
            0,
            0,
            monitoringPlotHistoryId = stratum1Plot2HistoryId,
        )
    val stratum1Plot2Species3Totals =
        ObservedPlotSpeciesTotalsRow(
            observationId,
            stratum1PlotId2,
            speciesId3,
            null,
            RecordedSpeciesCertainty.Known,
            0,
            0,
            1,
            0,
            monitoringPlotHistoryId = stratum1Plot2HistoryId,
        )
    val stratum1Plot2UnknownTotals =
        ObservedPlotSpeciesTotalsRow(
            observationId,
            stratum1PlotId2,
            null,
            null,
            RecordedSpeciesCertainty.Unknown,
            1,
            0,
            0,
            0,
            monitoringPlotHistoryId = stratum1Plot2HistoryId,
        )
    siteSpecies1Totals = siteSpecies1Totals.copy(totalLive = 3)
    siteSpecies3Totals = siteSpecies3Totals.copy(totalExisting = 2)
    siteUnknownTotals = siteUnknownTotals.copy(totalLive = 2)
    stratum1Species1Totals = stratum1Species1Totals.copy(totalLive = 3)
    stratum1Species3Totals = stratum1Species3Totals.copy(totalExisting = 2)
    stratum1UnknownTotals = stratum1UnknownTotals.copy(totalLive = 2)
    stratum1Substratum1Species1Totals = stratum1Substratum1Species1Totals.copy(totalLive = 3)
    stratum1Substratum1Species3Totals = stratum1Substratum1Species3Totals.copy(totalExisting = 2)
    stratum1Substratum1UnknownTotals = stratum1Substratum1UnknownTotals.copy(totalLive = 2)

    helper.assertTotals(
        setOf(
            siteOther1Totals,
            siteOther2Totals,
            siteSpecies1Totals,
            siteSpecies2Totals,
            siteSpecies3Totals,
            siteUnknownTotals,
            stratum1Other1Totals,
            stratum1Other2Totals,
            stratum1Plot1Other1Totals,
            stratum1Plot1Other2Totals,
            stratum1Plot1Species1Totals,
            stratum1Plot1Species2Totals,
            stratum1Plot1Species3Totals,
            stratum1Plot1UnknownTotals,
            stratum1Plot2Species1Totals,
            stratum1Plot2Species3Totals,
            stratum1Plot2UnknownTotals,
            stratum1Species1Totals,
            stratum1Species2Totals,
            stratum1Species3Totals,
            stratum1Substratum1Other1Totals,
            stratum1Substratum1Other2Totals,
            stratum1Substratum1Species1Totals,
            stratum1Substratum1Species2Totals,
            stratum1Substratum1Species3Totals,
            stratum1Substratum1UnknownTotals,
            stratum1UnknownTotals,
        ),
        "Totals after additional live plant recorded",
    )

    store.completePlot(
        observationId,
        stratum2PlotId1,
        emptySet(),
        null,
        observedTime,
        listOf(
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId1,
                statusId = RecordedPlantStatus.Dead,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId1,
                statusId = RecordedPlantStatus.Existing,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Other,
                gpsCoordinates = point(1),
                speciesName = "Other 1",
                statusId = RecordedPlantStatus.Live,
            ),
        ),
    )
    recalculator.recalculateAllSites()

    val stratum2Plot1Species1Totals =
        ObservedPlotSpeciesTotalsRow(
            observationId,
            stratum2PlotId1,
            speciesId1,
            null,
            RecordedSpeciesCertainty.Known,
            0,
            1,
            1,
            0,
            0,
            monitoringPlotHistoryId = stratum2Plot1HistoryId,
        )
    val stratum2Plot1Other1Totals =
        ObservedPlotSpeciesTotalsRow(
            observationId,
            stratum2PlotId1,
            null,
            "Other 1",
            RecordedSpeciesCertainty.Other,
            1,
            0,
            0,
            1,
            monitoringPlotHistoryId = stratum2Plot1HistoryId,
        )
    val stratum2Substratum1Species1Totals =
        ObservedSubstratumSpeciesTotalsRow(
            observationId,
            stratum2SubstratumId1,
            speciesId1,
            null,
            RecordedSpeciesCertainty.Known,
            0,
            1,
            1,
            0,
            0,
            substratumHistoryId = stratum2Substratum1HistoryId,
        )
    val stratum2Substratum1Other1Totals =
        ObservedSubstratumSpeciesTotalsRow(
            observationId,
            stratum2SubstratumId1,
            null,
            "Other 1",
            RecordedSpeciesCertainty.Other,
            1,
            0,
            0,
            1,
            substratumHistoryId = stratum2Substratum1HistoryId,
        )
    val stratum2Species1Totals =
        ObservedStratumSpeciesTotalsRow(
            observationId,
            stratumId2,
            speciesId1,
            null,
            RecordedSpeciesCertainty.Known,
            0,
            1,
            1,
            0,
            0,
            stratumHistoryId = stratum2HistoryId,
        )
    val stratum2Other1Totals =
        ObservedStratumSpeciesTotalsRow(
            observationId,
            stratumId2,
            null,
            "Other 1",
            RecordedSpeciesCertainty.Other,
            1,
            0,
            0,
            1,
            stratumHistoryId = stratum2HistoryId,
        )
    siteSpecies1Totals =
        siteSpecies1Totals.copy(
            totalLive = 3,
            totalDead = 2,
            totalExisting = 2,
            survivalRate = (2 * 100.0 / (1 + 7)).roundToInt(),
        )
    siteOther1Totals = siteOther1Totals.copy(totalLive = 2, permanentLive = 2)

    helper.assertTotals(
        setOf(
            siteOther1Totals,
            siteOther2Totals,
            siteSpecies1Totals,
            siteSpecies2Totals,
            siteSpecies3Totals,
            siteUnknownTotals,
            stratum1Other1Totals,
            stratum1Other2Totals,
            stratum1Plot1Other1Totals,
            stratum1Plot1Other2Totals,
            stratum1Plot1UnknownTotals,
            stratum1Plot1Species1Totals,
            stratum1Plot1Species2Totals,
            stratum1Plot1Species3Totals,
            stratum1Plot2Species1Totals,
            stratum1Plot2UnknownTotals,
            stratum1Plot2Species3Totals,
            stratum1Species1Totals,
            stratum1Species2Totals,
            stratum1Substratum1Other1Totals,
            stratum1Substratum1Other2Totals,
            stratum1Substratum1Species1Totals,
            stratum1Substratum1Species2Totals,
            stratum1Substratum1Species3Totals,
            stratum1Substratum1UnknownTotals,
            stratum1UnknownTotals,
            stratum1Species3Totals,
            stratum2Other1Totals,
            stratum2Plot1Other1Totals,
            stratum2Plot1Species1Totals,
            stratum2Species1Totals,
            stratum2Substratum1Other1Totals,
            stratum2Substratum1Species1Totals,
        ),
        "Totals after observation in second stratum",
    )

    assertTableEquals(
        PlantingSitePopulationsRecord(plantingSiteId, inserted.speciesId, 3),
        "Planting site total populations should be unchanged",
    )

    assertTableEquals(
        StratumPopulationsRecord(inserted.stratumId, inserted.speciesId, 2),
        "Stratum total populations should be unchanged",
    )

    assertTableEquals(
        SubstratumPopulationsRecord(inserted.substratumId, inserted.speciesId, 1),
        "Substratum total populations should be unchanged",
    )
  }

  @Test
  fun `does not update total plants if plant rows are empty`() {
    insertSpecies()
    insertObservationPlot(claimedBy = user.userId, claimedTime = Instant.EPOCH, isPermanent = true)

    insertPlantingSitePopulation(totalPlants = 3)
    insertStratumPopulation(totalPlants = 2)
    insertSubstratumPopulation(totalPlants = 1)

    val observedTime = Instant.ofEpochSecond(1)
    clock.instant = Instant.ofEpochSecond(123)

    store.completePlot(
        observationId,
        plotId,
        setOf(ObservableCondition.AnimalDamage, ObservableCondition.FastGrowth),
        "Notes",
        observedTime,
        emptyList(),
    )
    recalculator.recalculateAllSites()

    val expectedConditions =
        setOf(
            ObservationPlotConditionsRecord(
                observationId,
                plotId,
                ObservableCondition.AnimalDamage,
            ),
            ObservationPlotConditionsRecord(observationId, plotId, ObservableCondition.FastGrowth),
        )

    val newRow =
        observationPlotsDao
            .fetchByObservationPlotId(
                ObservationPlotId(inserted.observationId, inserted.monitoringPlotId)
            )
            .single()
            .copy(
                notes = "Notes",
                observedTime = observedTime,
                statusId = ObservationPlotStatus.Completed,
            )

    assertTableEquals(ObservationPlotsRecord(newRow), "Updated observation plot entry")
    assertTableEquals(expectedConditions, "Inserted observation plot conditions")
    assertTableEmpty(RECORDED_PLANTS, "No plants recorded")

    assertTableEmpty(OBSERVED_PLOT_SPECIES_TOTALS, "Observed plot species should be empty")
    assertTableEmpty(
        OBSERVED_SUBSTRATUM_SPECIES_TOTALS,
        "Observed substratum species should be empty",
    )
    assertTableEmpty(OBSERVED_STRATUM_SPECIES_TOTALS, "Observed stratum species should be empty")
    assertTableEmpty(OBSERVED_SITE_SPECIES_TOTALS, "Observed site species should be empty")

    assertTableEquals(
        PlantingSitePopulationsRecord(plantingSiteId, inserted.speciesId, 3),
        "Planting site total plants should be unchanged",
    )

    assertTableEquals(
        StratumPopulationsRecord(inserted.stratumId, inserted.speciesId, 2),
        "Stratum total plants should be unchanged",
    )

    assertTableEquals(
        SubstratumPopulationsRecord(inserted.substratumId, inserted.speciesId, 1),
        "Substratum total plants should be unchanged",
    )
  }

  @Test
  fun `marks observation as completed if this was the last incomplete plot`() {
    insertObservationPlot(claimedBy = user.userId, claimedTime = Instant.EPOCH)

    clock.instant = Instant.ofEpochSecond(123)
    store.completePlot(observationId, plotId, emptySet(), null, Instant.EPOCH, emptyList())
    recalculator.recalculateAllSites()

    val observation = store.fetchObservationById(observationId)

    assertEquals(ObservationState.Completed, observation.state, "Observation state")
    assertEquals(clock.instant, observation.completedTime, "Completed time")

    assertTableEquals(
        ObservationStratumVariabilityRecord(
            observationId = observationId,
            stratumHistoryId = inserted.stratumHistoryId,
            sampledPlotCount = 1,
            configuredPlotCountAtCompletion = 11,
        )
    )

    eventPublisher.assertEventPublished(ObservationCompletedEvent(observationId))
  }

  @ParameterizedTest
  @EnumSource(PlotSelectionMode::class, names = ["Direct", "PrecisionLevel"])
  fun `measures live plant density of plots observed at completion`(mode: PlotSelectionMode) {
    insertStratum(
        plantPlotSelectionMode = mode,
        plantNumPermanentPlots = 119,
        plantNumTemporaryPlots = 2,
        plantErrorMargin = BigDecimal.TEN,
    )
    insertSubstratum()
    val permanentPlot = insertMonitoringPlot(sizeMeters = 10)
    val temporaryPlot = insertMonitoringPlot(sizeMeters = 20)
    val emptyPlot = insertMonitoringPlot(sizeMeters = 10)
    val previousObservation = insertObservation(completedTime = Instant.EPOCH.minusSeconds(1))
    insertObservationPlot(monitoringPlotId = permanentPlot, completedBy = user.userId)
    insertObservedPlotSpeciesTotals(
        monitoringPlotId = permanentPlot,
        observationId = previousObservation,
        certainty = RecordedSpeciesCertainty.Unknown,
        totalLive = 3,
    )
    insertObservationPlot(
        claimedBy = user.userId,
        observationId = observationId,
        monitoringPlotId = permanentPlot,
        isPermanent = true,
    )
    insertObservationPlot(
        claimedBy = user.userId,
        observationId = observationId,
        monitoringPlotId = temporaryPlot,
    )
    insertObservationPlot(
        claimedBy = user.userId,
        observationId = observationId,
        monitoringPlotId = emptyPlot,
    )

    val livePlant =
        RecordedPlantsRow(
            certaintyId = RecordedSpeciesCertainty.Unknown,
            gpsCoordinates = point(1),
            statusId = RecordedPlantStatus.Live,
        )
    store.completePlot(
        observationId,
        permanentPlot,
        emptySet(),
        null,
        Instant.EPOCH,
        listOf(livePlant, livePlant),
    )
    store.updateMonitoringSpecies(
        observationId,
        permanentPlot,
        RecordedSpeciesCertainty.Unknown,
        null,
        null,
    ) {
      it.copy(totalLive = 1)
    }
    store.completePlot(
        observationId,
        temporaryPlot,
        emptySet(),
        null,
        Instant.EPOCH,
        listOf(livePlant, livePlant),
    )
    assertTableEmpty(OBSERVATION_STRATUM_VARIABILITY)

    val deadPlant = livePlant.copy(statusId = RecordedPlantStatus.Dead)
    store.completePlot(observationId, emptyPlot, emptySet(), null, Instant.EPOCH, listOf(deadPlant))

    // The three densities are 100, 50, and 0 plants per hectare.
    val measurement = MeasuredVariability(100.0, 3)
    val plausibleRange = VariabilityCalculator.plausibleRange(measurement)
    val plotCountRange =
        VariabilityCalculator.recommendedPlotCountRange(
            measurement,
            ConfidenceLevel.Ninety,
            BigDecimal.TEN,
        )
    assertTableEquals(
        ObservationStratumVariabilityRecord(
            observationId = observationId,
            stratumHistoryId = inserted.stratumHistoryId,
            sampledPlotCount = 3,
            measuredVariability = 100.0,
            plausibleVariabilityLow = plausibleRange.low,
            plausibleVariabilityHigh = plausibleRange.high,
            configuredPlotCountAtCompletion = 121,
            estimatedPlotCountLow = plotCountRange.low.plotCounts.deployableTotal,
            estimatedPlotCountBest = 271,
            estimatedPlotCountHigh = plotCountRange.high.plotCounts.deployableTotal,
            recommendedPlotCount = if (mode == PlotSelectionMode.Direct) null else 271,
        )
    )
  }

  @Test
  fun `records a replacement plot against the observation's original stratum history`() {
    val originalStratumHistoryId = inserted.stratumHistoryId
    insertPlantingSiteHistory()
    insertStratumHistory()
    insertSubstratumHistory()
    val replacementPlot = insertMonitoringPlot()
    insertObservationPlot(claimedBy = user.userId, monitoringPlotId = replacementPlot)

    store.completePlot(observationId, replacementPlot, emptySet(), null, Instant.EPOCH, emptyList())

    assertEquals(
        originalStratumHistoryId,
        dslContext.fetchSingle(OBSERVATION_STRATUM_VARIABILITY).stratumHistoryId,
    )
  }

  @Test
  fun `updates observation results for plot, substratum, stratum, and site`() {
    val speciesId = insertSpecies()
    insertObservationPlot(isPermanent = true, claimedBy = user.userId, claimedTime = Instant.EPOCH)

    val plants =
        listOf(
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(0),
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Live,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(0),
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Live,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(0),
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Dead,
            ),
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(0),
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Existing,
            ),
        )

    store.completePlot(observationId, plotId, emptySet(), null, Instant.EPOCH, plants)
    recalculator.recalculateAllSites()

    // areaHa = 30 * 30 / 10000.0 = 0.09; permanentLive = 2; plantDensity = (2 / 0.09).toInt() = 22
    assertTableEquals(
        ObservationPlotResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            monitoringPlotId = plotId,
            monitoringPlotHistoryId = inserted.monitoringPlotHistoryId,
            totalLive = 2,
            totalDead = 1,
            totalExisting = 1,
            permanentLive = 2,
            plantDensity = 22,
        ),
        "observation plot results",
    )
    assertTableEquals(
        ObservationSubstratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            substratumId = inserted.substratumId,
            substratumHistoryId = inserted.substratumHistoryId,
            totalLive = 2,
            totalDead = 1,
            totalExisting = 1,
            permanentLive = 2,
            plantDensity = 22,
            plantDensityStdDev = null,
        ),
        "observation substratum results",
    )
    assertTableEquals(
        ObservationStratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            stratumId = inserted.stratumId,
            stratumHistoryId = inserted.stratumHistoryId,
            totalLive = 2,
            totalDead = 1,
            totalExisting = 1,
            permanentLive = 2,
            plantDensity = 22,
            plantDensityStdDev = null,
            observedDensity = 22,
        ),
        "observation stratum results",
    )
    assertTableEquals(
        ObservationSiteResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            plantingSiteId = plantingSiteId,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            totalLive = 2,
            totalDead = 1,
            totalExisting = 1,
            permanentLive = 2,
            plantDensity = 22,
            plantDensityStdDev = null,
            observedDensity = 22,
        ),
        "observation site results",
    )
  }

  @Test
  fun `aggregates results across multiple plot completions`() {
    val speciesId = insertSpecies()
    val plot1HistoryId = inserted.monitoringPlotHistoryId
    val plot2Id = insertMonitoringPlot()
    val plot2HistoryId = inserted.monitoringPlotHistoryId

    insertObservationPlot(
        isPermanent = true,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plotId,
        monitoringPlotHistoryId = plot1HistoryId,
    )
    insertObservationPlot(isPermanent = true, claimedBy = user.userId, claimedTime = Instant.EPOCH)

    store.completePlot(
        observationId,
        plotId,
        emptySet(),
        null,
        Instant.EPOCH,
        listOf(
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(0),
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Live,
            ),
        ),
    )
    recalculator.recalculateAllSites()
    // plot1: permanentLive=1, density=(1/0.09).toInt()=11; STDDEV_SAMP of single value is null
    assertTableEquals(
        ObservationPlotResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            monitoringPlotId = plotId,
            monitoringPlotHistoryId = plot1HistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            plantDensity = 11,
        ),
        "observation plot results after first plot completion",
    )
    assertTableEquals(
        ObservationSubstratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            substratumId = inserted.substratumId,
            substratumHistoryId = inserted.substratumHistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            plantDensity = 11,
            plantDensityStdDev = null,
        ),
        "observation substratum results after first plot completion",
    )
    assertTableEquals(
        ObservationStratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            stratumId = inserted.stratumId,
            stratumHistoryId = inserted.stratumHistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            plantDensity = 11,
            plantDensityStdDev = null,
            observedDensity = 11,
        ),
        "observation stratum results after first plot completion",
    )
    assertTableEquals(
        ObservationSiteResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            plantingSiteId = plantingSiteId,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            plantDensity = 11,
            plantDensityStdDev = null,
            observedDensity = 11,
        ),
        "observation site results after first plot completion",
    )

    store.completePlot(
        observationId,
        plot2Id,
        emptySet(),
        null,
        Instant.EPOCH,
        List(3) {
          RecordedPlantsRow(
              certaintyId = RecordedSpeciesCertainty.Known,
              gpsCoordinates = point(0),
              speciesId = speciesId,
              statusId = RecordedPlantStatus.Live,
          )
        },
    )
    recalculator.recalculateAllSites()

    assertTableEquals(
        listOf(
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = observationId,
                monitoringPlotId = plotId,
                monitoringPlotHistoryId = plot1HistoryId,
                totalLive = 1,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 1,
                plantDensity = 11,
            ),
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = observationId,
                monitoringPlotId = plot2Id,
                monitoringPlotHistoryId = plot2HistoryId,
                totalLive = 3,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 3,
                plantDensity = 33,
            ),
        ),
        "observation plot results after second plot completion",
    )
    assertTableEquals(
        ObservationSubstratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            substratumId = inserted.substratumId,
            substratumHistoryId = inserted.substratumHistoryId,
            totalLive = 4,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            plantDensity = 22,
            plantDensityStdDev = 16,
        ),
        "observation substratum results after second plot completion",
    )
    assertTableEquals(
        ObservationStratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            stratumId = inserted.stratumId,
            stratumHistoryId = inserted.stratumHistoryId,
            totalLive = 4,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            plantDensity = 22,
            plantDensityStdDev = 16,
            observedDensity = 22,
        ),
        "observation stratum results after second plot completion",
    )
    assertTableEquals(
        ObservationSiteResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            plantingSiteId = plantingSiteId,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            totalLive = 4,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            plantDensity = 22,
            plantDensityStdDev = 16,
            observedDensity = 22,
        ),
        "observation site results after second plot completion",
    )
  }

  @Test
  fun `calculates survival rates in results tables using T0 densities`() {
    val speciesId = insertSpecies()
    val plot1HistoryId = inserted.monitoringPlotHistoryId

    insertPlotT0Density(
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(4).toPlantsPerHectare(),
    )

    val plot2Id = insertMonitoringPlot()
    val plot2HistoryId = inserted.monitoringPlotHistoryId

    insertPlotT0Density(
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(4).toPlantsPerHectare(),
    )

    val plot3Id = insertMonitoringPlot()
    val plot3HistoryId = inserted.monitoringPlotHistoryId

    insertStratumT0TempDensity(
        speciesId = speciesId,
        stratumDensity = BigDecimal.valueOf(4).toPlantsPerHectare(),
    )

    insertObservationPlot(
        isPermanent = true,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plotId,
        monitoringPlotHistoryId = plot1HistoryId,
    )
    insertObservationPlot(
        isPermanent = true,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plot2Id,
        monitoringPlotHistoryId = plot2HistoryId,
    )
    insertObservationPlot(
        isPermanent = false,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plot3Id,
        monitoringPlotHistoryId = plot3HistoryId,
    )

    store.completePlot(
        observationId,
        plotId,
        emptySet(),
        null,
        Instant.EPOCH,
        listOf(
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(0),
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Live,
            ),
        ),
    )
    recalculator.recalculateAllSites()

    assertTableEquals(
        ObservationPlotResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            monitoringPlotId = plotId,
            monitoringPlotHistoryId = plot1HistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            survivalRate = 25,
            plantDensity = 11,
        ),
        "plot results after first plot completion",
    )
    assertTableEquals(
        ObservationSubstratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            substratumId = inserted.substratumId,
            substratumHistoryId = inserted.substratumHistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 11,
            plantDensityStdDev = null,
        ),
        "substratum results after first plot completion",
    )
    assertTableEquals(
        ObservationStratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            stratumId = inserted.stratumId,
            stratumHistoryId = inserted.stratumHistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 11,
            plantDensityStdDev = null,
            observedDensity = 11,
        ),
        "stratum results after first plot completion",
    )
    assertTableEquals(
        ObservationSiteResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            plantingSiteId = plantingSiteId,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 11,
            plantDensityStdDev = null,
            observedDensity = 11,
        ),
        "site results after first plot completion",
    )

    store.completePlot(
        observationId,
        plot2Id,
        emptySet(),
        null,
        Instant.EPOCH,
        List(3) {
          RecordedPlantsRow(
              certaintyId = RecordedSpeciesCertainty.Known,
              gpsCoordinates = point(0),
              speciesId = speciesId,
              statusId = RecordedPlantStatus.Live,
          )
        },
    )
    recalculator.recalculateAllSites()

    assertTableEquals(
        listOf(
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = observationId,
                monitoringPlotId = plotId,
                monitoringPlotHistoryId = plot1HistoryId,
                totalLive = 1,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 1,
                survivalRate = 25,
                plantDensity = 11,
            ),
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = observationId,
                monitoringPlotId = plot2Id,
                monitoringPlotHistoryId = plot2HistoryId,
                totalLive = 3,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 3,
                survivalRate = 75,
                plantDensity = 33,
            ),
        ),
        "plot results after second plot completion",
    )
    assertTableEquals(
        ObservationSubstratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            substratumId = inserted.substratumId,
            substratumHistoryId = inserted.substratumHistoryId,
            totalLive = 4,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 22,
            plantDensityStdDev = 16,
        ),
        "substratum results after second plot completion",
    )
    assertTableEquals(
        ObservationStratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            stratumId = inserted.stratumId,
            stratumHistoryId = inserted.stratumHistoryId,
            totalLive = 4,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 22,
            plantDensityStdDev = 16,
            observedDensity = 22,
        ),
        "stratum results after second plot completion",
    )
    assertTableEquals(
        ObservationSiteResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            plantingSiteId = plantingSiteId,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            totalLive = 4,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 22,
            plantDensityStdDev = 16,
            observedDensity = 22,
        ),
        "site results after second plot completion",
    )

    store.completePlot(
        observationId,
        plot3Id,
        emptySet(),
        null,
        Instant.EPOCH,
        List(6) {
          RecordedPlantsRow(
              certaintyId = RecordedSpeciesCertainty.Known,
              gpsCoordinates = point(0),
              speciesId = speciesId,
              statusId = RecordedPlantStatus.Live,
          )
        },
    )
    recalculator.recalculateAllSites()

    assertTableEquals(
        listOf(
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = observationId,
                monitoringPlotId = plotId,
                monitoringPlotHistoryId = plot1HistoryId,
                totalLive = 1,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 1,
                survivalRate = 25,
                plantDensity = 11,
            ),
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = observationId,
                monitoringPlotId = plot2Id,
                monitoringPlotHistoryId = plot2HistoryId,
                totalLive = 3,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 3,
                survivalRate = 75,
                plantDensity = 33,
            ),
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = observationId,
                monitoringPlotId = plot3Id,
                monitoringPlotHistoryId = plot3HistoryId,
                totalLive = 6,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 0,
                survivalRate = null,
                plantDensity = 67,
            ),
        ),
        "plot results after third plot completion",
    )
    // plot3 has null survival_rate (no plot T0 density), so it is excluded from std dev;
    // std dev remains the same as after second plot completion.
    assertTableEquals(
        ObservationSubstratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            substratumId = inserted.substratumId,
            substratumHistoryId = inserted.substratumHistoryId,
            totalLive = 10,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            survivalRate = 50,
            survivalRateArea = BigDecimal.ONE,
            survivalRateStdDev = 22,
            plantDensity = 37,
            plantDensityStdDev = 28,
        ),
        "substratum results after third plot completion",
    )
    assertTableEquals(
        ObservationStratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            stratumId = inserted.stratumId,
            stratumHistoryId = inserted.stratumHistoryId,
            totalLive = 10,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            survivalRate = 50,
            survivalRateArea = BigDecimal.ONE,
            survivalRateStdDev = 22,
            plantDensity = 37,
            plantDensityStdDev = 28,
            observedDensity = 37,
        ),
        "stratum results after third plot completion",
    )
    assertTableEquals(
        ObservationSiteResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            plantingSiteId = plantingSiteId,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            totalLive = 10,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            survivalRate = 50,
            survivalRateArea = BigDecimal.ONE,
            survivalRateStdDev = 22,
            plantDensity = 37,
            plantDensityStdDev = 28,
            observedDensity = 37,
        ),
        "site results after third plot completion",
    )
  }

  @Test
  fun `calculates survival rates in results tables using T0 densities with temp plots enabled`() {
    val speciesId = insertSpecies()

    insertPlantingSite(survivalRateIncludesTempPlots = true)
    insertStratum()
    insertSubstratum()

    val plot1Id = insertMonitoringPlot()
    val plot1HistoryId = inserted.monitoringPlotHistoryId

    insertPlotT0Density(
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(4).toPlantsPerHectare(),
    )

    val plot2Id = insertMonitoringPlot()
    val plot2HistoryId = inserted.monitoringPlotHistoryId

    insertPlotT0Density(
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(4).toPlantsPerHectare(),
    )

    val plot3Id = insertMonitoringPlot()
    val plot3HistoryId = inserted.monitoringPlotHistoryId

    insertStratumT0TempDensity(
        speciesId = speciesId,
        stratumDensity = BigDecimal.valueOf(4).toPlantsPerHectare(),
    )

    insertObservation()
    insertObservationRequestedSubstratum()

    insertObservationPlot(
        isPermanent = true,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plot1Id,
        monitoringPlotHistoryId = plot1HistoryId,
    )
    insertObservationPlot(
        isPermanent = true,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plot2Id,
        monitoringPlotHistoryId = plot2HistoryId,
    )
    insertObservationPlot(
        isPermanent = false,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plot3Id,
        monitoringPlotHistoryId = plot3HistoryId,
    )

    store.completePlot(
        inserted.observationId,
        plot1Id,
        emptySet(),
        null,
        Instant.EPOCH,
        listOf(
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(0),
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Live,
            ),
        ),
    )
    recalculator.recalculateAllSites()

    assertTableEquals(
        ObservationPlotResultsRecord(
            needsRecalculation = false,
            observationId = inserted.observationId,
            monitoringPlotId = plot1Id,
            monitoringPlotHistoryId = plot1HistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            survivalRate = 25,
            plantDensity = 11,
        ),
        "plot results after first plot completion",
    )
    assertTableEquals(
        ObservationSubstratumResultsRecord(
            needsRecalculation = false,
            observationId = inserted.observationId,
            substratumId = inserted.substratumId,
            substratumHistoryId = inserted.substratumHistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 11,
            plantDensityStdDev = null,
        ),
        "substratum results after first plot completion",
    )
    assertTableEquals(
        ObservationStratumResultsRecord(
            needsRecalculation = false,
            observationId = inserted.observationId,
            stratumId = inserted.stratumId,
            stratumHistoryId = inserted.stratumHistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 11,
            plantDensityStdDev = null,
            observedDensity = 11,
        ),
        "stratum results after first plot completion",
    )
    assertTableEquals(
        ObservationSiteResultsRecord(
            needsRecalculation = false,
            observationId = inserted.observationId,
            plantingSiteId = inserted.plantingSiteId,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 11,
            plantDensityStdDev = null,
            observedDensity = 11,
        ),
        "site results after first plot completion",
    )

    store.completePlot(
        inserted.observationId,
        plot2Id,
        emptySet(),
        null,
        Instant.EPOCH,
        List(3) {
          RecordedPlantsRow(
              certaintyId = RecordedSpeciesCertainty.Known,
              gpsCoordinates = point(0),
              speciesId = speciesId,
              statusId = RecordedPlantStatus.Live,
          )
        },
    )
    recalculator.recalculateAllSites()

    assertTableEquals(
        listOf(
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = inserted.observationId,
                monitoringPlotId = plot1Id,
                monitoringPlotHistoryId = plot1HistoryId,
                totalLive = 1,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 1,
                survivalRate = 25,
                plantDensity = 11,
            ),
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = inserted.observationId,
                monitoringPlotId = plot2Id,
                monitoringPlotHistoryId = plot2HistoryId,
                totalLive = 3,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 3,
                survivalRate = 75,
                plantDensity = 33,
            ),
        ),
        "plot results after second plot completion",
    )
    assertTableEquals(
        ObservationSubstratumResultsRecord(
            needsRecalculation = false,
            observationId = inserted.observationId,
            substratumId = inserted.substratumId,
            substratumHistoryId = inserted.substratumHistoryId,
            totalLive = 4,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 22,
            plantDensityStdDev = 16,
        ),
        "substratum results after second plot completion",
    )
    assertTableEquals(
        ObservationStratumResultsRecord(
            needsRecalculation = false,
            observationId = inserted.observationId,
            stratumId = inserted.stratumId,
            stratumHistoryId = inserted.stratumHistoryId,
            totalLive = 4,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 22,
            plantDensityStdDev = 16,
            observedDensity = 22,
        ),
        "stratum results after second plot completion",
    )
    assertTableEquals(
        ObservationSiteResultsRecord(
            needsRecalculation = false,
            observationId = inserted.observationId,
            plantingSiteId = inserted.plantingSiteId,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            totalLive = 4,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 22,
            plantDensityStdDev = 16,
            observedDensity = 22,
        ),
        "site results after second plot completion",
    )

    store.completePlot(
        inserted.observationId,
        plot3Id,
        emptySet(),
        null,
        Instant.EPOCH,
        List(6) {
          RecordedPlantsRow(
              certaintyId = RecordedSpeciesCertainty.Known,
              gpsCoordinates = point(0),
              speciesId = speciesId,
              statusId = RecordedPlantStatus.Live,
          )
        },
    )
    recalculator.recalculateAllSites()

    assertTableEquals(
        listOf(
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = inserted.observationId,
                monitoringPlotId = plot1Id,
                monitoringPlotHistoryId = plot1HistoryId,
                totalLive = 1,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 1,
                survivalRate = 25,
                plantDensity = 11,
            ),
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = inserted.observationId,
                monitoringPlotId = plot2Id,
                monitoringPlotHistoryId = plot2HistoryId,
                totalLive = 3,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 3,
                survivalRate = 75,
                plantDensity = 33,
            ),
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = inserted.observationId,
                monitoringPlotId = plot3Id,
                monitoringPlotHistoryId = plot3HistoryId,
                totalLive = 6,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 0,
                survivalRate = 150,
                plantDensity = 67,
            ),
        ),
        "plot results after third plot completion",
    )
    // plot3 has plantDensity=0, so weight=0, and it does not affect the std dev formula.
    assertTableEquals(
        ObservationSubstratumResultsRecord(
            needsRecalculation = false,
            observationId = inserted.observationId,
            substratumId = inserted.substratumId,
            substratumHistoryId = inserted.substratumHistoryId,
            totalLive = 10,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            survivalRate = 83,
            survivalRateArea = BigDecimal.ONE,
            survivalRateStdDev = 45,
            plantDensity = 37,
            plantDensityStdDev = 28,
        ),
        "substratum results after third plot completion",
    )
    assertTableEquals(
        ObservationStratumResultsRecord(
            needsRecalculation = false,
            observationId = inserted.observationId,
            stratumId = inserted.stratumId,
            stratumHistoryId = inserted.stratumHistoryId,
            totalLive = 10,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            survivalRate = 83,
            survivalRateArea = BigDecimal.ONE,
            survivalRateStdDev = 45,
            plantDensity = 37,
            plantDensityStdDev = 28,
            observedDensity = 37,
        ),
        "stratum results after third plot completion",
    )
    assertTableEquals(
        ObservationSiteResultsRecord(
            needsRecalculation = false,
            observationId = inserted.observationId,
            plantingSiteId = inserted.plantingSiteId,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            totalLive = 10,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 4,
            survivalRate = 83,
            survivalRateArea = BigDecimal.ONE,
            survivalRateStdDev = 45,
            plantDensity = 37,
            plantDensityStdDev = 28,
            observedDensity = 37,
        ),
        "site results after third plot completion",
    )
  }

  @Test
  fun `survival rate std dev is null when no plots have T0 densities`() {
    val speciesId = insertSpecies()
    val plot1HistoryId = inserted.monitoringPlotHistoryId
    val plot2Id = insertMonitoringPlot()
    val plot2HistoryId = inserted.monitoringPlotHistoryId

    // No T0 densities inserted for either plot.

    insertObservationPlot(
        isPermanent = true,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plotId,
        monitoringPlotHistoryId = plot1HistoryId,
    )
    insertObservationPlot(
        isPermanent = true,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plot2Id,
        monitoringPlotHistoryId = plot2HistoryId,
    )

    store.completePlot(
        observationId,
        plotId,
        emptySet(),
        null,
        Instant.EPOCH,
        listOf(
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(0),
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Live,
            ),
        ),
    )
    recalculator.recalculateAllSites()
    store.completePlot(
        observationId,
        plot2Id,
        emptySet(),
        null,
        Instant.EPOCH,
        List(2) {
          RecordedPlantsRow(
              certaintyId = RecordedSpeciesCertainty.Known,
              gpsCoordinates = point(0),
              speciesId = speciesId,
              statusId = RecordedPlantStatus.Live,
          )
        },
    )
    recalculator.recalculateAllSites()

    // No T0 denominator means survivalRate=null on every plot result row.
    // The SURVIVAL_RATE.isNotNull filter removes all rows, so all SUM aggregates
    // return NULL and survivalRateStdDev is null.
    // plantDensity: AVG(1/0.09, 2/0.09) = 16.67 → 17; plantDensityStdDev: STDDEV_SAMP ≈ 7.86 → 8
    assertTableEquals(
        ObservationSubstratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            substratumId = inserted.substratumId,
            substratumHistoryId = inserted.substratumHistoryId,
            totalLive = 3,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 3,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 17,
            plantDensityStdDev = 8,
        ),
        "substratum results - survival rate std dev is null with no T0 densities",
    )
    assertTableEquals(
        ObservationStratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            stratumId = inserted.stratumId,
            stratumHistoryId = inserted.stratumHistoryId,
            totalLive = 3,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 3,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 17,
            plantDensityStdDev = 8,
            observedDensity = 17,
        ),
        "stratum results - survival rate std dev is null with no T0 densities",
    )
    assertTableEquals(
        ObservationSiteResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            plantingSiteId = plantingSiteId,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            totalLive = 3,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 3,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 17,
            plantDensityStdDev = 8,
            observedDensity = 17,
        ),
        "site results - survival rate std dev is null with no T0 densities",
    )
  }

  @Test
  fun `excludes plots without survival rate from std dev calculation`() {
    val speciesId = insertSpecies()
    val plot1HistoryId = inserted.monitoringPlotHistoryId

    // Only plot1 has a T0 density; plot2 does not.
    insertPlotT0Density(
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(4).toPlantsPerHectare(),
    )

    val plot2Id = insertMonitoringPlot()
    val plot2HistoryId = inserted.monitoringPlotHistoryId

    insertObservationPlot(
        isPermanent = true,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plotId,
        monitoringPlotHistoryId = plot1HistoryId,
    )
    insertObservationPlot(
        isPermanent = true,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plot2Id,
        monitoringPlotHistoryId = plot2HistoryId,
    )

    // plot1: 1 live, T0=4 → survivalRate=25, plantDensity=11
    store.completePlot(
        observationId,
        plotId,
        emptySet(),
        null,
        Instant.EPOCH,
        listOf(
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(0),
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Live,
            ),
        ),
    )
    recalculator.recalculateAllSites()
    // plot2: 2 live, no T0 → survivalRate=null, plantDensity=22
    store.completePlot(
        observationId,
        plot2Id,
        emptySet(),
        null,
        Instant.EPOCH,
        List(2) {
          RecordedPlantsRow(
              certaintyId = RecordedSpeciesCertainty.Known,
              gpsCoordinates = point(0),
              speciesId = speciesId,
              statusId = RecordedPlantStatus.Live,
          )
        },
    )
    recalculator.recalculateAllSites()

    assertTableEquals(
        listOf(
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = observationId,
                monitoringPlotId = plotId,
                monitoringPlotHistoryId = plot1HistoryId,
                totalLive = 1,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 1,
                survivalRate = 25,
                plantDensity = 11,
            ),
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = observationId,
                monitoringPlotId = plot2Id,
                monitoringPlotHistoryId = plot2HistoryId,
                totalLive = 2,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 2,
                survivalRate = null,
                plantDensity = 22,
            ),
        ),
        "plot results",
    )

    // Aggregate survival rate uses permanentLive from both plots but T0 from plot1 only:
    // (1+2)*100/4 = 75. Std dev: only plot1 (survivalRate=25) contributes because plot2 has
    // null survivalRate; single contributing point → variance=0, std dev=0.
    // plantDensity: AVG(1/0.09, 2/0.09) = 16.67 → 17; plantDensityStdDev: STDDEV_SAMP ≈ 7.86 → 8
    assertTableEquals(
        ObservationSubstratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            substratumId = inserted.substratumId,
            substratumHistoryId = inserted.substratumHistoryId,
            totalLive = 3,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 3,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 17,
            plantDensityStdDev = 8,
        ),
        "substratum results - plot2 excluded from std dev due to null survival rate",
    )
    assertTableEquals(
        ObservationStratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            stratumId = inserted.stratumId,
            stratumHistoryId = inserted.stratumHistoryId,
            totalLive = 3,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 3,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 17,
            plantDensityStdDev = 8,
            observedDensity = 17,
        ),
        "stratum results - plot2 excluded from std dev due to null survival rate",
    )
    assertTableEquals(
        ObservationSiteResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            plantingSiteId = plantingSiteId,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            totalLive = 3,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 3,
            survivalRate = null,
            survivalRateStdDev = null,
            plantDensity = 17,
            plantDensityStdDev = 8,
            observedDensity = 17,
        ),
        "site results - plot2 excluded from std dev due to null survival rate",
    )
  }

  @Test
  fun `treats plots with zero plant density as non-existent in std dev calculation`() {
    val speciesId = insertSpecies()
    val plot1HistoryId = inserted.monitoringPlotHistoryId
    insertPlotT0Density(
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(4).toPlantsPerHectare(),
    )

    val plot2Id = insertMonitoringPlot()
    val plot2HistoryId = inserted.monitoringPlotHistoryId
    insertPlotT0Density(
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(4).toPlantsPerHectare(),
    )

    insertObservationPlot(
        isPermanent = true,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plotId,
        monitoringPlotHistoryId = plot1HistoryId,
    )
    insertObservationPlot(
        isPermanent = true,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plot2Id,
        monitoringPlotHistoryId = plot2HistoryId,
    )

    // plot1: 1 live → survivalRate=25, plantDensity=11 (weight=11)
    store.completePlot(
        observationId,
        plotId,
        emptySet(),
        null,
        Instant.EPOCH,
        listOf(
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(0),
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Live,
            ),
        ),
    )
    recalculator.recalculateAllSites()
    // plot2: 0 plants → survivalRate=0, plantDensity=0 (weight=0, non-existent in std dev)
    store.completePlot(
        observationId,
        plot2Id,
        emptySet(),
        null,
        Instant.EPOCH,
        emptyList(),
    )
    recalculator.recalculateAllSites()

    assertTableEquals(
        listOf(
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = observationId,
                monitoringPlotId = plotId,
                monitoringPlotHistoryId = plot1HistoryId,
                totalLive = 1,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 1,
                survivalRate = 25,
                plantDensity = 11,
            ),
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = observationId,
                monitoringPlotId = plot2Id,
                monitoringPlotHistoryId = plot2HistoryId,
                totalLive = 0,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 0,
                survivalRate = 0,
                plantDensity = 0,
            ),
        ),
        "plot results",
    )

    // Both plots have T0 so denominator=8; permanentLive=1; survivalRate=1*100/8=13.
    // Std dev: plot1 (weight=11) contributes; plot2 (weight=0) does not → single point → 0.
    // plantDensity: AVG(1/0.09, 0/0.09) = 5.56 → 6; plantDensityStdDev: STDDEV_SAMP ≈ 7.86 → 8.
    assertTableEquals(
        ObservationSubstratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            substratumId = inserted.substratumId,
            substratumHistoryId = inserted.substratumHistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            survivalRate = 13,
            survivalRateArea = BigDecimal.ONE,
            survivalRateStdDev = 0,
            plantDensity = 6,
            plantDensityStdDev = 8,
        ),
        "substratum results - zero-density plot is non-existent in std dev",
    )
    assertTableEquals(
        ObservationStratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            stratumId = inserted.stratumId,
            stratumHistoryId = inserted.stratumHistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            survivalRate = 13,
            survivalRateArea = BigDecimal.ONE,
            survivalRateStdDev = 0,
            plantDensity = 6,
            plantDensityStdDev = 8,
            observedDensity = 6,
        ),
        "stratum results - zero-density plot is non-existent in std dev",
    )
    assertTableEquals(
        ObservationSiteResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            plantingSiteId = plantingSiteId,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 1,
            survivalRate = 13,
            survivalRateArea = BigDecimal.ONE,
            survivalRateStdDev = 0,
            plantDensity = 6,
            plantDensityStdDev = 8,
            observedDensity = 6,
        ),
        "site results - zero-density plot is non-existent in std dev",
    )
  }

  @Test
  fun `survival rate std dev is null when all plots have zero plant density`() {
    val speciesId = insertSpecies()
    val plot1HistoryId = inserted.monitoringPlotHistoryId
    insertPlotT0Density(
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(4).toPlantsPerHectare(),
    )

    val plot2Id = insertMonitoringPlot()
    val plot2HistoryId = inserted.monitoringPlotHistoryId
    insertPlotT0Density(
        speciesId = speciesId,
        plotDensity = BigDecimal.valueOf(4).toPlantsPerHectare(),
    )

    insertObservationPlot(
        isPermanent = true,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plotId,
        monitoringPlotHistoryId = plot1HistoryId,
    )
    insertObservationPlot(
        isPermanent = true,
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = plot2Id,
        monitoringPlotHistoryId = plot2HistoryId,
    )

    // Both plots have 0 plants → survivalRate=0, plantDensity=0 for each.
    store.completePlot(
        observationId,
        plotId,
        emptySet(),
        null,
        Instant.EPOCH,
        emptyList(),
    )
    recalculator.recalculateAllSites()
    store.completePlot(
        observationId,
        plot2Id,
        emptySet(),
        null,
        Instant.EPOCH,
        emptyList(),
    )
    recalculator.recalculateAllSites()

    assertTableEquals(
        listOf(
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = observationId,
                monitoringPlotId = plotId,
                monitoringPlotHistoryId = plot1HistoryId,
                totalLive = 0,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 0,
                survivalRate = 0,
                plantDensity = 0,
            ),
            ObservationPlotResultsRecord(
                needsRecalculation = false,
                observationId = observationId,
                monitoringPlotId = plot2Id,
                monitoringPlotHistoryId = plot2HistoryId,
                totalLive = 0,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 0,
                survivalRate = 0,
                plantDensity = 0,
            ),
        ),
        "plot results",
    )

    // All plot densities are 0 so totalWeight=0; the zero-weight guard returns null for std dev.
    // survivalRate=0*100/8=0; plantDensity=AVG(0,0)=0; plantDensityStdDev=STDDEV_SAMP(0,0)=0.
    assertTableEquals(
        ObservationSubstratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            substratumId = inserted.substratumId,
            substratumHistoryId = inserted.substratumHistoryId,
            totalLive = 0,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 0,
            survivalRate = 0,
            survivalRateArea = BigDecimal.ONE,
            survivalRateStdDev = null,
            plantDensity = 0,
            plantDensityStdDev = 0,
        ),
        "substratum results - std dev is null when all plots have zero density",
    )
    assertTableEquals(
        ObservationStratumResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            stratumId = inserted.stratumId,
            stratumHistoryId = inserted.stratumHistoryId,
            totalLive = 0,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 0,
            survivalRate = 0,
            survivalRateArea = BigDecimal.ONE,
            survivalRateStdDev = null,
            plantDensity = 0,
            plantDensityStdDev = 0,
            observedDensity = 0,
        ),
        "stratum results - std dev is null when all plots have zero density",
    )
    assertTableEquals(
        ObservationSiteResultsRecord(
            needsRecalculation = false,
            observationId = observationId,
            plantingSiteId = plantingSiteId,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            totalLive = 0,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 0,
            survivalRate = 0,
            survivalRateArea = BigDecimal.ONE,
            survivalRateStdDev = null,
            plantDensity = 0,
            plantDensityStdDev = 0,
            observedDensity = 0,
        ),
        "site results - std dev is null when all plots have zero density",
    )
  }

  @Test
  fun `skips aggregate results for ad-hoc observations`() {
    val speciesId = insertSpecies()
    val adHocPlotId = insertMonitoringPlot(isAdHoc = true, substratumId = null)
    val adHocPlotHistoryId = inserted.monitoringPlotHistoryId
    val adHocObservationId = insertObservation(isAdHoc = true)
    insertObservationPlot(
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = adHocPlotId,
        monitoringPlotHistoryId = adHocPlotHistoryId,
        observationId = adHocObservationId,
    )

    store.completePlot(
        adHocObservationId,
        adHocPlotId,
        emptySet(),
        null,
        Instant.EPOCH,
        listOf(
            RecordedPlantsRow(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(0),
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Live,
            ),
        ),
    )
    recalculator.recalculateAllSites()

    assertTableEquals(
        ObservationPlotResultsRecord(
            needsRecalculation = false,
            observationId = adHocObservationId,
            monitoringPlotId = adHocPlotId,
            monitoringPlotHistoryId = adHocPlotHistoryId,
            totalLive = 1,
            totalDead = 0,
            totalExisting = 0,
            permanentLive = 0,
            plantDensity = 11,
        ),
        "observation plot results",
    )
    assertTableEmpty(OBSERVATION_SUBSTRATUM_RESULTS)
    assertTableEmpty(OBSERVATION_STRATUM_RESULTS)
    assertTableEmpty(OBSERVATION_SITE_RESULTS)
  }

  @ParameterizedTest
  @EnumSource(ObservationType::class)
  fun `does not update substratum observed time or aggregates for ad-hoc plots in substrata`(
      type: ObservationType
  ) {
    val speciesId = insertSpecies()
    val adHocPlotId = insertMonitoringPlot(isAdHoc = true)
    val adHocObservationId = insertObservation(isAdHoc = true, observationType = type)
    insertObservationPlot(
        claimedBy = user.userId,
        claimedTime = Instant.EPOCH,
        monitoringPlotId = adHocPlotId,
        observationId = adHocObservationId,
    )

    store.completePlot(
        adHocObservationId,
        adHocPlotId,
        emptySet(),
        null,
        Instant.ofEpochSecond(1),
        if (type == ObservationType.Monitoring)
            listOf(
                RecordedPlantsRow(
                    certaintyId = RecordedSpeciesCertainty.Known,
                    gpsCoordinates = point(0),
                    speciesId = speciesId,
                    statusId = RecordedPlantStatus.Live,
                ),
            )
        else emptyList(),
    )

    assertEquals(
        null,
        substrataDao.fetchOneById(inserted.substratumId)?.observedTime,
        "Substratum observed time",
    )
    assertTableEmpty(OBSERVATION_SUBSTRATUM_RESULTS)
    assertTableEmpty(OBSERVATION_STRATUM_RESULTS)
    assertTableEmpty(OBSERVATION_SITE_RESULTS)
    assertTableEmpty(OBSERVED_SUBSTRATUM_SPECIES_TOTALS)
    assertTableEmpty(OBSERVED_STRATUM_SPECIES_TOTALS)
    assertTableEmpty(OBSERVED_SITE_SPECIES_TOTALS)
    // Ad hoc plots get plot-level results rows flagged for recalculation, but no substratum- or
    // site-level ones.
    assertTableEquals(
        ObservationPlotResultsRecord(
            monitoringPlotHistoryId = inserted.monitoringPlotHistoryId,
            monitoringPlotId = adHocPlotId,
            needsRecalculation = true,
            observationId = adHocObservationId,
            permanentLive = 0,
            totalDead = 0,
            totalExisting = 0,
            totalLive = 0,
        ),
        "observation plot results",
    )
    if (type == ObservationType.BiomassMeasurements) {
      assertTableEmpty(OBSERVED_PLOT_SPECIES_TOTALS)
      assertTableEmpty(OBSERVATION_DEPENDENT_SUBSTRATA)
    }
  }

  @Test
  fun `throws exception if plot was already completed`() {
    insertObservationPlot(
        completedBy = user.userId,
        observedTime = Instant.EPOCH,
    )

    assertThrows<PlotAlreadyCompletedException> {
      store.completePlot(observationId, plotId, emptySet(), null, Instant.EPOCH, emptyList())
      recalculator.recalculateAllSites()
    }
  }

  @Test
  fun `throws exception if no permission to update observation`() {
    insertObservationPlot(claimedBy = user.userId, claimedTime = Instant.EPOCH)

    every { user.canUpdateObservation(observationId) } returns false

    assertThrows<AccessDeniedException> {
      store.completePlot(observationId, plotId, emptySet(), null, Instant.EPOCH, emptyList())
      recalculator.recalculateAllSites()
    }
  }

  @Test
  fun `throws exception if monitoring plot not assigned to observation`() {
    assertThrows<PlotNotInObservationException> {
      store.completePlot(observationId, plotId, emptySet(), null, Instant.EPOCH, emptyList())
      recalculator.recalculateAllSites()
    }
  }
}
