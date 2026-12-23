package com.terraformation.backend.tracking.db.observationStore

import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.db.tracking.tables.records.ObservationBiomassSpeciesRecord
import com.terraformation.backend.db.tracking.tables.records.ObservedPlotSpeciesTotalsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservedSiteSpeciesTotalsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservedStratumSpeciesTotalsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservedSubstratumSpeciesTotalsRecord
import com.terraformation.backend.db.tracking.tables.records.RecordedPlantsRecord
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_SITE_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_PLOT_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_SITE_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_STRATUM_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_SUBSTRATUM_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.point
import com.terraformation.backend.tracking.model.newRecordedPlant
import com.terraformation.backend.util.toPlantsPerHectare
import io.mockk.every
import java.math.BigDecimal
import java.time.Instant
import kotlin.math.roundToInt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@Suppress("DEPRECATION")
class ObservationStoreMergeOtherSpeciesTest : BaseObservationStoreTest() {
  private lateinit var stratumId: StratumId
  private lateinit var monitoringPlotId: MonitoringPlotId

  @BeforeEach
  fun insertDetailedPlantingSite() {
    stratumId = insertStratum()
    insertSubstratum()
    monitoringPlotId = insertMonitoringPlot()

    every { user.canUpdateSpecies(any()) } returns true
  }

  @Test
  fun `updates raw recorded plants data`() {
    val gpsCoordinates = point(1)
    val speciesId = insertSpecies()

    val observationId1 = insertObservation()
    insertObservationRequestedSubstratum()
    insertObservationPlot()
    insertRecordedPlant(speciesName = "Species to merge", gpsCoordinates = gpsCoordinates)
    insertRecordedPlant(speciesName = "Other species", gpsCoordinates = gpsCoordinates)

    val observationId2 = insertObservation()
    insertObservationRequestedSubstratum()
    insertObservationPlot()
    insertRecordedPlant(speciesName = "Species to merge", gpsCoordinates = gpsCoordinates)

    store.mergeOtherSpeciesForMonitoring(
        observationId1,
        plantingSiteId,
        "Species to merge",
        speciesId,
    )

    recalculator.recalculateAllSites()

    assertTableEquals(
        listOf(
            RecordedPlantsRecord(
                certaintyId = RecordedSpeciesCertainty.Known,
                gpsCoordinates = gpsCoordinates,
                monitoringPlotId = monitoringPlotId,
                observationId = observationId1,
                speciesId = speciesId,
                statusId = RecordedPlantStatus.Live,
            ),
            RecordedPlantsRecord(
                certaintyId = RecordedSpeciesCertainty.Other,
                gpsCoordinates = gpsCoordinates,
                monitoringPlotId = monitoringPlotId,
                observationId = observationId1,
                speciesName = "Other species",
                statusId = RecordedPlantStatus.Live,
            ),
            RecordedPlantsRecord(
                certaintyId = RecordedSpeciesCertainty.Other,
                gpsCoordinates = gpsCoordinates,
                monitoringPlotId = monitoringPlotId,
                observationId = observationId2,
                speciesName = "Species to merge",
                statusId = RecordedPlantStatus.Live,
            ),
        )
    )
  }

  @Test
  fun `updates observed species totals`() {
    val gpsCoordinates = point(1)
    val speciesId = insertSpecies()
    insertPlotT0Density(plotDensity = BigDecimal.valueOf(10).toPlantsPerHectare())

    val observationId1 = insertObservation()
    insertObservationRequestedSubstratum()
    insertObservationPlot(claimedBy = user.userId, isPermanent = true)

    store.completePlot(
        observationId1,
        monitoringPlotId,
        emptySet(),
        null,
        Instant.EPOCH,
        listOf(
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = gpsCoordinates,
                speciesId = speciesId,
                status = RecordedPlantStatus.Live,
                treeNumber = 1,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Other,
                gpsCoordinates = gpsCoordinates,
                speciesName = " Merge ",
                status = RecordedPlantStatus.Live,
                treeNumber = 2,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Other,
                gpsCoordinates = gpsCoordinates,
                speciesName = " Merge ",
                status = RecordedPlantStatus.Dead,
                treeNumber = 3,
            ),
        ),
    )
    recalculator.recalculateAllSites()

    clock.instant = Instant.ofEpochSecond(1)

    val observationId2 = insertObservation()
    insertObservationRequestedSubstratum()
    insertObservationPlot(claimedBy = user.userId, isPermanent = true)

    store.completePlot(
        observationId2,
        monitoringPlotId,
        emptySet(),
        null,
        Instant.EPOCH,
        listOf(
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = gpsCoordinates,
                speciesId = speciesId,
                status = RecordedPlantStatus.Live,
                treeNumber = 1,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Other,
                gpsCoordinates = gpsCoordinates,
                speciesName = " Merge ",
                status = RecordedPlantStatus.Live,
                treeNumber = 2,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Other,
                gpsCoordinates = gpsCoordinates,
                speciesName = " Merge ",
                status = RecordedPlantStatus.Dead,
                treeNumber = 3,
            ),
        ),
    )
    recalculator.recalculateAllSites()

    val monitoringPlotHistoryId = inserted.monitoringPlotHistoryId
    val expectedPlotsBeforeMerge =
        listOf(
            ObservedPlotSpeciesTotalsRecord(
                observationId = observationId1,
                monitoringPlotId = monitoringPlotId,
                monitoringPlotHistoryId = monitoringPlotHistoryId,
                speciesId = speciesId,
                speciesName = null,
                certaintyId = RecordedSpeciesCertainty.Known,
                totalLive = 1,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 1,
                survivalRate = (1 * 100.0 / 10).roundToInt(),
            ),
            ObservedPlotSpeciesTotalsRecord(
                observationId = observationId1,
                monitoringPlotId = monitoringPlotId,
                monitoringPlotHistoryId = monitoringPlotHistoryId,
                speciesId = null,
                speciesName = " Merge ",
                certaintyId = RecordedSpeciesCertainty.Other,
                totalLive = 1,
                totalDead = 1,
                totalExisting = 0,
                permanentLive = 1,
            ),
            ObservedPlotSpeciesTotalsRecord(
                observationId = observationId2,
                monitoringPlotId = monitoringPlotId,
                monitoringPlotHistoryId = monitoringPlotHistoryId,
                speciesId = speciesId,
                speciesName = null,
                certaintyId = RecordedSpeciesCertainty.Known,
                totalLive = 1,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 1,
                survivalRate = (1 * 100.0 / 10).roundToInt(),
            ),
            ObservedPlotSpeciesTotalsRecord(
                observationId = observationId2,
                monitoringPlotId = monitoringPlotId,
                monitoringPlotHistoryId = monitoringPlotHistoryId,
                speciesId = null,
                speciesName = " Merge ",
                certaintyId = RecordedSpeciesCertainty.Other,
                totalLive = 1,
                totalDead = 1,
                totalExisting = 0,
                permanentLive = 1,
            ),
        )

    assertTableEquals(expectedPlotsBeforeMerge, "Before merge")
    assertTableEquals(expectedPlotsBeforeMerge.map { it.toSubstratum() }, "Before merge")
    assertTableEquals(expectedPlotsBeforeMerge.map { it.toStratum() }, "Before merge")
    assertTableEquals(expectedPlotsBeforeMerge.map { it.toSite() }, "Before merge")

    store.mergeOtherSpeciesForMonitoring(observationId1, plantingSiteId, " Merge ", speciesId)

    assertEquals(
        mapOf(observationId1 to true, observationId2 to false),
        dslContext
            .select(
                OBSERVATION_SITE_RESULTS.OBSERVATION_ID,
                OBSERVATION_SITE_RESULTS.NEEDS_RECALCULATION,
            )
            .from(OBSERVATION_SITE_RESULTS)
            .fetchMap(
                OBSERVATION_SITE_RESULTS.OBSERVATION_ID,
                OBSERVATION_SITE_RESULTS.NEEDS_RECALCULATION,
            ),
        "Site results flagged for recalculation after merge",
    )

    recalculator.recalculateAllSites()

    val expectedPlotsAfterMerge =
        listOf(
            expectedPlotsBeforeMerge[0].apply {
              totalLive = 2
              totalDead = 1
              permanentLive = 2
              survivalRate = (2 * 100.0 / 10).roundToInt()
            },
            // expectedPlotsBeforeMerge[1] should be deleted
            expectedPlotsBeforeMerge[2],
            expectedPlotsBeforeMerge[3],
        )

    assertTableEquals(expectedPlotsAfterMerge, "After merge")
    assertTableEquals(expectedPlotsAfterMerge.map { it.toSubstratum() }, "After merge")
    assertTableEquals(expectedPlotsAfterMerge.map { it.toStratum() }, "After merge")
    assertTableEquals(expectedPlotsAfterMerge.map { it.toSite() }, "After merge")
  }

  @Test
  fun `updates recorded trees in all plots without changing corrected totals`() {
    val speciesId = insertSpecies()
    val otherMonitoringPlotId = insertMonitoringPlot()
    val observationId = insertObservation()
    insertObservationPlot(monitoringPlotId = monitoringPlotId)
    insertObservationPlot(monitoringPlotId = otherMonitoringPlotId)
    val biomassSpeciesId1 =
        insertObservationBiomassSpecies(
            isInvasive = null,
            isThreatened = null,
            scientificName = "Merge 1",
        )
    val biomassSpeciesId2 = insertObservationBiomassSpecies(scientificName = "Merge 2")
    val treeIds =
        listOf(
                monitoringPlotId to biomassSpeciesId1,
                monitoringPlotId to biomassSpeciesId1,
                otherMonitoringPlotId to biomassSpeciesId1,
                otherMonitoringPlotId to biomassSpeciesId2,
            )
            .map { (plotId, biomassSpeciesId) ->
              insertRecordedTree(
                  biomassSpeciesId = biomassSpeciesId,
                  gpsCoordinates = point(1),
                  monitoringPlotId = plotId,
                  plantOrigin = PlantOrigin.Planted,
                  treeGrowthForm = null,
              )
            }

    // The first plot's total was corrected from 2 to 1. "Totals only" has no recorded plants.
    listOf(
            Triple(monitoringPlotId, "Merge 1", 1),
            Triple(otherMonitoringPlotId, "Merge 1", 1),
            Triple(otherMonitoringPlotId, "Merge 2", 1),
            Triple(otherMonitoringPlotId, "Totals only", 5),
        )
        .forEach { (plotId, speciesName, totalLive) ->
          insertObservedPlotSpeciesTotals(
              certainty = RecordedSpeciesCertainty.Other,
              monitoringPlotId = plotId,
              speciesName = speciesName,
              totalLive = totalLive,
          )
        }

    // The known species isn't in the observation until after the first merge.
    listOf("Merge 1", "Merge 2", "Totals only").forEach { speciesName ->
      store.mergeOtherSpeciesForMonitoring(observationId, plantingSiteId, speciesName, speciesId)
    }

    assertTableEquals(
        ObservationBiomassSpeciesRecord(observationId = observationId, speciesId = speciesId)
    )
    assertEquals(
        treeIds.associateWith { biomassSpeciesId1 },
        dslContext.fetch(RECORDED_TREES).associate { it.id to it.biomassSpeciesId },
        "Species of each recorded tree",
    )
    assertEquals(
        mapOf(
            (monitoringPlotId to speciesId) to 1,
            (otherMonitoringPlotId to speciesId) to 7,
        ),
        dslContext.fetch(OBSERVED_PLOT_SPECIES_TOTALS).associate {
          (it.monitoringPlotId to it.speciesId) to it.totalLive
        },
        "Live plants by plot and species",
    )
  }

  @Test
  fun `does not update stratum or site species totals for ad-hoc observation`() {
    val gpsCoordinates = point(1)
    val speciesId = insertSpecies()

    monitoringPlotId = insertMonitoringPlot(substratumId = null, isAdHoc = true)
    val observationId1 = insertObservation(isAdHoc = true)
    insertObservationRequestedSubstratum()
    insertObservationPlot(claimedBy = user.userId, isPermanent = false)

    store.completePlot(
        observationId1,
        monitoringPlotId,
        emptySet(),
        null,
        Instant.EPOCH,
        listOf(
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = gpsCoordinates,
                speciesId = speciesId,
                status = RecordedPlantStatus.Live,
                treeNumber = 1,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Other,
                gpsCoordinates = gpsCoordinates,
                speciesName = " Merge ",
                status = RecordedPlantStatus.Live,
                treeNumber = 2,
            ),
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Other,
                gpsCoordinates = gpsCoordinates,
                speciesName = " Merge ",
                status = RecordedPlantStatus.Dead,
                treeNumber = 3,
            ),
        ),
    )
    recalculator.recalculateAllSites()

    clock.instant = Instant.ofEpochSecond(1)

    val expectedPlotsBeforeMerge =
        listOf(
            ObservedPlotSpeciesTotalsRecord(
                observationId = observationId1,
                monitoringPlotId = monitoringPlotId,
                monitoringPlotHistoryId = inserted.monitoringPlotHistoryId,
                speciesId = speciesId,
                speciesName = null,
                certaintyId = RecordedSpeciesCertainty.Known,
                totalLive = 1,
                totalDead = 0,
                totalExisting = 0,
                permanentLive = 0,
            ),
            ObservedPlotSpeciesTotalsRecord(
                observationId = observationId1,
                monitoringPlotId = monitoringPlotId,
                monitoringPlotHistoryId = inserted.monitoringPlotHistoryId,
                speciesId = null,
                speciesName = " Merge ",
                certaintyId = RecordedSpeciesCertainty.Other,
                totalLive = 1,
                totalDead = 1,
                totalExisting = 0,
                permanentLive = 0,
            ),
        )

    assertTableEquals(expectedPlotsBeforeMerge, "Before merge")
    assertTableEmpty(OBSERVED_SUBSTRATUM_SPECIES_TOTALS)
    assertTableEmpty(OBSERVED_STRATUM_SPECIES_TOTALS)
    assertTableEmpty(OBSERVED_SITE_SPECIES_TOTALS)

    store.mergeOtherSpeciesForMonitoring(observationId1, plantingSiteId, " Merge ", speciesId)

    recalculator.recalculateAllSites()

    val expectedPlotsAfterMerge =
        listOf(
            expectedPlotsBeforeMerge[0].apply {
              totalLive = 2
              totalDead = 1
            },
            // expectedPlotsBeforeMerge[1] should be deleted
        )

    assertTableEquals(expectedPlotsAfterMerge, "After merge")
    assertTableEmpty(OBSERVED_SUBSTRATUM_SPECIES_TOTALS)
    assertTableEmpty(OBSERVED_STRATUM_SPECIES_TOTALS)
    assertTableEmpty(OBSERVED_SITE_SPECIES_TOTALS)
  }

  private fun ObservedPlotSpeciesTotalsRecord.toSubstratum(
      substratumId: SubstratumId = inserted.substratumId
  ) =
      ObservedSubstratumSpeciesTotalsRecord(
          observationId = observationId,
          substratumId = substratumId,
          substratumHistoryId = inserted.substratumHistoryId,
          speciesId = speciesId,
          speciesName = speciesName,
          certaintyId = certaintyId,
          totalLive = totalLive,
          totalDead = totalDead,
          totalExisting = totalExisting,
          permanentLive = permanentLive,
          survivalRate = survivalRate,
      )

  private fun ObservedPlotSpeciesTotalsRecord.toStratum(stratumId: StratumId = inserted.stratumId) =
      ObservedStratumSpeciesTotalsRecord(
          observationId = observationId,
          stratumId = stratumId,
          stratumHistoryId = inserted.stratumHistoryId,
          speciesId = speciesId,
          speciesName = speciesName,
          certaintyId = certaintyId,
          totalLive = totalLive,
          totalDead = totalDead,
          totalExisting = totalExisting,
          permanentLive = permanentLive,
          survivalRate = survivalRate,
      )

  private fun ObservedPlotSpeciesTotalsRecord.toSite(
      plantingSiteId: PlantingSiteId = inserted.plantingSiteId
  ) =
      ObservedSiteSpeciesTotalsRecord(
          observationId = observationId,
          plantingSiteId = plantingSiteId,
          plantingSiteHistoryId = inserted.plantingSiteHistoryId,
          speciesId = speciesId,
          speciesName = speciesName,
          certaintyId = certaintyId,
          totalLive = totalLive,
          totalDead = totalDead,
          totalExisting = totalExisting,
          permanentLive = permanentLive,
          survivalRate = survivalRate,
      )
}
