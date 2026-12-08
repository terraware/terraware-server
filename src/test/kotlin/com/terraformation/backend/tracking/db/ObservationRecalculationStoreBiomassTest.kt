package com.terraformation.backend.tracking.db

import com.terraformation.backend.db.tracking.ObservationPlotStatus
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOT_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_SITE_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_STRATUM_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_SUBSTRATUM_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_PLOT_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_SITE_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_STRATUM_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_SUBSTRATUM_SPECIES_TOTALS
import com.terraformation.backend.tracking.db.observationStore.BaseObservationStoreTest
import com.terraformation.backend.tracking.scenario.ExpectedStoredResultsStep
import com.terraformation.backend.tracking.scenario.ObservationScenario
import com.terraformation.backend.util.letIfNotNull
import io.mockk.every
import java.math.BigDecimal
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class ObservationRecalculationStoreBiomassTest : BaseObservationStoreTest() {
  private val recalculationStore: ObservationRecalculationStore by lazy {
    ObservationRecalculationStore(dslContext)
  }
  private val scenario by lazy { ObservationScenario.forTest(this, clock = clock) }

  @BeforeEach
  fun setUpRecalculation() {
    every { user.canUpdatePlantingSite(any()) } returns true
  }

  @Test
  fun `rolls up completed biomass plots across strata using biomass species identity`() {
    scenario.apply {
      siteCreated {
        stratum(1) { substratum(1) { plot(1) } }
        stratum(2) { substratum(2) { (2L..5L).forEach { plot(it) } } }
      }
      observation(1, type = ObservationType.BiomassMeasurements, recalculate = false) {
        biomassSpecies(1)
        biomassSpecies(2)
        biomassSpecies(3, scientificName = "Herbaceous species")
        biomassSpecies(4, scientificName = "Additional species")
        plot(1) {
          repeat(3) { trunk ->
            tree(1, treeNumber = 1, trunkNumber = trunk + 1, growthForm = TreeGrowthForm.Trunk)
          }
          // Tree with two live trunks, tree with one live and one dead trunk, and tree with all
          // trunks dead: these count as 2 live trees and 1 dead tree, not 5 and 3.
          tree(1, treeNumber = 100, trunkNumber = 1, growthForm = TreeGrowthForm.Trunk)
          tree(1, treeNumber = 100, trunkNumber = 2, growthForm = TreeGrowthForm.Trunk)
          tree(1, treeNumber = 101, trunkNumber = 1, growthForm = TreeGrowthForm.Trunk)
          tree(
              1,
              treeNumber = 101,
              trunkNumber = 2,
              growthForm = TreeGrowthForm.Trunk,
              isDead = true,
          )
          tree(
              1,
              treeNumber = 102,
              trunkNumber = 1,
              growthForm = TreeGrowthForm.Trunk,
              isDead = true,
          )
          tree(
              1,
              treeNumber = 102,
              trunkNumber = 2,
              growthForm = TreeGrowthForm.Trunk,
              isDead = true,
          )
          repeat(2) { tree(1, growthForm = TreeGrowthForm.Shrub, isDead = true) }
          repeat(4) { tree(2, growthForm = TreeGrowthForm.Shrub) }
        }
        plot(2, isPermanent = false) { repeat(5) { tree(1) } }
        plot(3)
        plot(4, status = ObservationPlotStatus.Unclaimed) { tree(1) }
        plot(5, status = ObservationPlotStatus.NotObserved) { tree(1) }
        // Move the plot so the rollup must still use its observation-time substratum.
        val plot = scenario.getMonitoringPlotId(1)
        insertPlantingSiteHistory()
        insertStratum()
        insertSubstratum()
        dslContext
            .update(MONITORING_PLOTS)
            .set(MONITORING_PLOTS.SUBSTRATUM_ID, inserted.substratumId)
            .where(MONITORING_PLOTS.ID.eq(plot))
            .execute()
        insertMonitoringPlotHistory(monitoringPlotId = plot)
        populatePendingResults(1)
      }
    }

    val plantingSiteId = scenario.plantingSiteId
    val plot1 = scenario.getMonitoringPlotId(1)
    val plot2 = scenario.getMonitoringPlotId(2)

    val quadratSpecies = scenario.getBiomassSpeciesId(1, 3)
    insertObservationBiomassDetails(monitoringPlotId = plot1)
    insertObservationBiomassDetails(monitoringPlotId = plot2)
    insertObservationBiomassQuadratDetails(monitoringPlotId = plot1)
    insertObservationBiomassQuadratSpecies(
        monitoringPlotId = plot1,
        biomassSpeciesId = quadratSpecies,
        abundanceCount = 5,
    )
    val additionalSpecies = scenario.getBiomassSpeciesId(1, 4)
    insertObservationBiomassAdditionalSpecies(
        monitoringPlotId = plot2,
        biomassSpeciesId = additionalSpecies,
    )
    listOf(
            OBSERVATION_PLOT_RESULTS,
            OBSERVATION_SUBSTRATUM_RESULTS,
            OBSERVATION_STRATUM_RESULTS,
            OBSERVATION_SITE_RESULTS,
        )
        .forEach { table ->
          val stdDevField = table.field("plant_density_std_dev", Int::class.java)
          val observedDensityField = table.field("observed_density", Int::class.java)

          dslContext
              .update(table)
              .set(table.field("plant_density", Int::class.java)!!, 99)
              .letIfNotNull(stdDevField) { query, field -> query.set(field, 99) }
              .letIfNotNull(observedDensityField) { query, field -> query.set(field, 99) }
              .execute()
        }
    recalculationStore.recalculateFlaggedResults(plantingSiteId)

    scenario.expectStoredResults(1) {
      expectExactResults()
      site {
        biomassCounts(12, totalDead = 3, permanentLive = 7)
        species(1, totalLive = 8, totalDead = 3, permanentLive = 3)
        species(2, totalLive = 4)
      }
      stratum(1) {
        biomassCounts(7, totalDead = 3)
        species(1, totalLive = 3, totalDead = 3)
        species(2, totalLive = 4)
        substratum(1) {
          biomassCounts(7, totalDead = 3)
          species(1, totalLive = 3, totalDead = 3)
          species(2, totalLive = 4)
          plot(1) {
            biomassCounts(7, totalDead = 3)
            species(1, totalLive = 3, totalDead = 3)
            species(2, totalLive = 4)
          }
        }
      }
      stratum(2) {
        biomassCounts(5, permanentLive = 0)
        species(1, totalLive = 5, permanentLive = 0)
        substratum(2) {
          biomassCounts(5, permanentLive = 0)
          species(1, totalLive = 5, permanentLive = 0)
          plot(2) {
            biomassCounts(5, permanentLive = 0)
            species(1, totalLive = 5, permanentLive = 0)
          }
          (3L..5L).forEach { plot(it) { biomassCounts(0) } }
        }
      }
    }
  }

  @Test
  fun `populates plot-level biomass values from recorded trees`() {
    scenario.apply {
      siteCreated {
        stratum(1) {
          substratum(1) {
            plot(1)
            plot(2)
          }
        }
      }
      observation(1, type = ObservationType.BiomassMeasurements, recalculate = false) {
        biomassSpecies(1)
        biomassSpecies(2)
        biomassSpecies(3)
        plot(1) {
          // Single-trunk live tree.
          tree(1, diameterAtBreastHeightCm = BigDecimal(10), heightM = BigDecimal(10))
          // Multi-trunk tree with one live and one dead trunk; counts as one tree per hectare,
          // and the dead trunk's measurements are ignored.
          tree(
              2,
              diameterAtBreastHeightCm = BigDecimal(70),
              growthForm = TreeGrowthForm.Trunk,
              heightM = BigDecimal(20),
              treeNumber = 2,
              trunkNumber = 1,
          )
          tree(
              2,
              diameterAtBreastHeightCm = BigDecimal(80),
              growthForm = TreeGrowthForm.Trunk,
              heightM = BigDecimal(30),
              isDead = true,
              treeNumber = 2,
              trunkNumber = 2,
          )
          // Multi-trunk tree with all trunks dead; contributes nothing.
          tree(
              1,
              growthForm = TreeGrowthForm.Trunk,
              isDead = true,
              treeNumber = 3,
              trunkNumber = 1,
          )
          tree(
              1,
              growthForm = TreeGrowthForm.Trunk,
              isDead = true,
              treeNumber = 3,
              trunkNumber = 2,
          )
          // Live tree with no height, just below the large-tree DBH threshold.
          tree(1, diameterAtBreastHeightCm = BigDecimal("69.9"))
          // Live tree with a tiny DBH; there is no minimum DBH cutoff.
          tree(2, diameterAtBreastHeightCm = BigDecimal("0.5"), heightM = BigDecimal("5.05"))
          // Multi-trunk tree with two live trunks; counts as one tree and one large tree.
          tree(
              1,
              diameterAtBreastHeightCm = BigDecimal(75),
              growthForm = TreeGrowthForm.Trunk,
              treeNumber = 100,
              trunkNumber = 1,
          )
          tree(
              1,
              diameterAtBreastHeightCm = BigDecimal(80),
              growthForm = TreeGrowthForm.Trunk,
              treeNumber = 100,
              trunkNumber = 2,
          )
          // Dead single-trunk tree; contributes nothing.
          tree(1, isDead = true)
          // Live and dead shrubs.
          repeat(5) { tree(3, growthForm = TreeGrowthForm.Shrub) }
          tree(3, growthForm = TreeGrowthForm.Shrub, isDead = true)
        }
        plot(2)
      }
    }

    recalculationStore.recalculateFlaggedResults(scenario.plantingSiteId)

    scenario.expectStoredResults(1) {
      stratum(1) {
        substratum(1) {
          plot(1) {
            counts(10, totalDead = 3, permanentLive = 10)
            pending(true)
            noPlantMonitoringMetrics()
            biomassStats(
                maxTreeDbhCm = BigDecimal("80.0"),
                maxTreeHeightM = BigDecimal("20.0"),
                meanTreeDbhCm = BigDecimal("50.9"),
                meanTreeHeightM = BigDecimal("11.7"),
                minTreeDbhCm = BigDecimal("0.5"),
                minTreeHeightM = BigDecimal("5.1"),
                numLargeTrees = 2,
                numShrubSpecies = 1,
                numShrubs = 5,
                numTreeSpecies = 2,
                numTrees = 5,
                shrubsPerHectare = BigDecimal("55.6"),
                treesPerHectare = BigDecimal("55.6"),
            )
          }
          plot(2) {
            counts(0, permanentLive = 0)
            pending(true)
            noPlantMonitoringMetrics()
            biomassStats()
          }
        }
      }
    }
  }

  @Test
  fun `populates biomass values for ad hoc and baseline plots but not monitoring`() {
    scenario.apply {
      siteCreated {
        stratum(1) {
          substratum(1) {
            plot(1)
            plot(2)
          }
        }
        adHocPlot(3)
      }
      observation(
          1,
          type = ObservationType.BiomassMeasurements,
          isAdHoc = true,
          recalculate = false,
      ) {
        biomassSpecies(1)
        plot(3) {
          tree(1, diameterAtBreastHeightCm = BigDecimal(10), heightM = BigDecimal(10))
        }
      }
      observation(2, type = ObservationType.BaselineSurvey, recalculate = false) {
        biomassSpecies(1)
        plot(1) { tree(1, diameterAtBreastHeightCm = BigDecimal(8), heightM = BigDecimal(20)) }
      }
      observation(3, recalculate = false) { plot(2) }
    }

    recalculationStore.recalculateFlaggedResults(scenario.plantingSiteId)

    scenario.expectStoredResults(1) {
      plot(3) {
        counts(0, permanentLive = 0)
        pending(true)
        biomassStats(
            maxTreeDbhCm = BigDecimal("10.0"),
            maxTreeHeightM = BigDecimal("10.0"),
            meanTreeDbhCm = BigDecimal("10.0"),
            meanTreeHeightM = BigDecimal("10.0"),
            minTreeDbhCm = BigDecimal("10.0"),
            minTreeHeightM = BigDecimal("10.0"),
            numTreeSpecies = 1,
            numTrees = 1,
            treesPerHectare = BigDecimal("11.1"),
        )
      }
    }
    scenario.expectStoredResults(2) {
      stratum(1) {
        substratum(1) {
          plot(1) {
            counts(0, permanentLive = 0)
            pending(true)
            biomassStats(
                maxTreeDbhCm = BigDecimal("8.0"),
                maxTreeHeightM = BigDecimal("20.0"),
                meanTreeDbhCm = BigDecimal("8.0"),
                meanTreeHeightM = BigDecimal("20.0"),
                minTreeDbhCm = BigDecimal("8.0"),
                minTreeHeightM = BigDecimal("20.0"),
                numTreeSpecies = 1,
                numTrees = 1,
                treesPerHectare = BigDecimal("11.1"),
            )
          }
        }
      }
    }
    // Monitoring observations' biomass columns stay null.
    scenario.expectStoredResults(3) {
      stratum(1) {
        substratum(1) {
          plot(2) {
            counts(0, permanentLive = 0)
            pending(true)
            plantingDensity(0)
            noBiomassStats()
          }
        }
      }
    }
  }

  @Test
  fun `populates stratum-level biomass values once the observation is abandoned`() {
    scenario.apply {
      siteCreated {
        stratum(1) {
          substratum(1) {
            plot(1)
            plot(2)
            plot(3)
          }
        }
        stratum(2) { substratum(2) { plot(4) } }
        stratum(3) {
          substratum(3) {
            plot(5)
            plot(6)
          }
        }
      }
      observation(
          1,
          type = ObservationType.BiomassMeasurements,
          initialState = ObservationState.InProgress,
          recalculate = false,
      ) {
        biomassSpecies(1)
        biomassSpecies(2)
        plot(1, herbaceousCoverPercent = 10) {
          // Large live tree of species X.
          tree(1, diameterAtBreastHeightCm = BigDecimal(70), heightM = BigDecimal(10))
          // Live tree of species Y just under the large-tree threshold.
          tree(2, diameterAtBreastHeightCm = BigDecimal("69.9"), heightM = BigDecimal(20))
        }
        plot(2, herbaceousCoverPercent = 15) {
          // Dead trees contribute only to the dead count.
          tree(1, isDead = true)
          tree(1, isDead = true)
          // Live shrub of species X, already a tree species in plot 1; still counts once.
          tree(1, growthForm = TreeGrowthForm.Shrub)
        }
        // Plot that won't be observed must be excluded from all stratum values.
        plot(3, status = ObservationPlotStatus.Unclaimed) { tree(1) }
        plot(4, herbaceousCoverPercent = 40) {
          tree(1, diameterAtBreastHeightCm = BigDecimal(5), heightM = BigDecimal(5))
        }
        plot(5) {
          listOf("0.6", "0.7", "0.7").map(::BigDecimal).forEach { measurement ->
            tree(1, diameterAtBreastHeightCm = measurement, heightM = measurement)
          }
        }
        plot(6) {
          listOf("11.4", "11.4", "11.5").map(::BigDecimal).forEach { measurement ->
            tree(1, diameterAtBreastHeightCm = measurement, heightM = measurement)
          }
        }
      }
    }

    recalculationStore.recalculateFlaggedResults(scenario.plantingSiteId)

    // While the observation is in progress, all the stratum biomass columns are null.
    scenario.expectStoredResults(1) {
      stratum(1) {
        counts(3, totalDead = 2, permanentLive = 3)
        pending(true)
        noBiomassStats()
      }
      stratum(2) {
        counts(1, permanentLive = 1)
        pending(true)
        noBiomassStats()
      }
      stratum(3) {
        counts(6, permanentLive = 6)
        pending(true)
        noBiomassStats()
      }
    }

    // An ended observation's stratum values are computed from its completed plots only.
    scenario.observationStore.abandonObservation(scenario.observationIds.getValue(1))
    recalculationStore.recalculateFlaggedResults(scenario.plantingSiteId)

    scenario.expectStoredResults(1) {
      stratum(1) {
        counts(3, totalDead = 2, permanentLive = 3)
        pending(true)
        biomassStats(
            maxTreeDbhCm = BigDecimal("70.0"),
            maxTreeHeightM = BigDecimal("20.0"),
            // Plot 1's mean of 69.95 is rounded half-up after averaging.
            meanTreeDbhCm = BigDecimal("70.0"),
            // Plot 2's null mean is skipped.
            meanTreeHeightM = BigDecimal("15.0"),
            minTreeDbhCm = BigDecimal("69.9"),
            minTreeHeightM = BigDecimal("10.0"),
            numLargeTrees = 1,
            numShrubSpecies = 1,
            numShrubs = 1,
            numTreeSpecies = 2,
            numTrees = 2,
            // Mean of plot values 0 and 11.111.
            shrubsPerHectare = BigDecimal("5.6"),
            // Mean of plot values 22.222 and 0.
            treesPerHectare = BigDecimal("11.1"),
        )
        meanHerbaceousCoverPercent(BigDecimal("12.5"))
        numPlotsObserved(2)
      }
      stratum(2) {
        counts(1, permanentLive = 1)
        pending(true)
        biomassStats(
            maxTreeDbhCm = BigDecimal("5.0"),
            maxTreeHeightM = BigDecimal("5.0"),
            meanTreeDbhCm = BigDecimal("5.0"),
            meanTreeHeightM = BigDecimal("5.0"),
            minTreeDbhCm = BigDecimal("5.0"),
            minTreeHeightM = BigDecimal("5.0"),
            numTreeSpecies = 1,
            numTrees = 1,
            treesPerHectare = BigDecimal("11.1"),
        )
        meanHerbaceousCoverPercent(BigDecimal("40.0"))
        numPlotsObserved(1)
      }
      stratum(3) {
        counts(6, permanentLive = 6)
        pending(true)
        biomassStats(
            maxTreeDbhCm = BigDecimal("11.5"),
            maxTreeHeightM = BigDecimal("11.5"),
            meanTreeDbhCm = BigDecimal("6.1"),
            meanTreeHeightM = BigDecimal("6.1"),
            minTreeDbhCm = BigDecimal("0.6"),
            minTreeHeightM = BigDecimal("0.6"),
            numTreeSpecies = 1,
            numTrees = 6,
            treesPerHectare = BigDecimal("33.3"),
        )
      }
    }
  }

  @ParameterizedTest
  @CsvSource(
      "Monitoring, false, true",
      "BiomassMeasurements, false, false",
      "BiomassMeasurements, true, true",
  )
  fun `does not rebuild input counts for excluded observations`(
      type: ObservationType,
      isAdHoc: Boolean,
      needsRecalculation: Boolean,
  ) {
    insertStratum()
    insertSubstratum()
    insertMonitoringPlot()
    insertObservation(observationType = ObservationType.BiomassMeasurements)
    insertObservationPlot(statusId = ObservationPlotStatus.Completed)
    insertObservationPlotResult(needsRecalculation = true)
    insertObservationBiomassSpecies(scientificName = "First observation species")
    insertRecordedTree(treeGrowthForm = TreeGrowthForm.Shrub, shrubDiameterCm = 10)

    val later = insertObservation(observationType = type, isAdHoc = isAdHoc)
    insertObservationPlot(statusId = ObservationPlotStatus.Completed)
    insertObservationPlotResult(needsRecalculation = needsRecalculation)
    insertObservationSubstratumResult(needsRecalculation = needsRecalculation)
    insertObservationStratumResult(needsRecalculation = needsRecalculation)
    insertObservationSiteResult(needsRecalculation = needsRecalculation)
    val speciesId = insertSpecies()
    if (!isAdHoc) {
      insertObservedPlotSpeciesTotals(speciesId = speciesId, totalLive = 42)
    }
    insertObservationBiomassSpecies(speciesId = speciesId)
    insertRecordedTree(treeGrowthForm = TreeGrowthForm.Shrub, shrubDiameterCm = 10)
    val expected =
        dslContext
            .selectFrom(OBSERVED_PLOT_SPECIES_TOTALS)
            .where(OBSERVED_PLOT_SPECIES_TOTALS.OBSERVATION_ID.eq(later))
            .fetch()

    recalculationStore.recalculateFlaggedResults(plantingSiteId)

    assertTableEquals(
        OBSERVED_PLOT_SPECIES_TOTALS,
        expected,
        message = "Later $type source counts (ad hoc=$isAdHoc, pending=$needsRecalculation)",
        where = OBSERVED_PLOT_SPECIES_TOTALS.OBSERVATION_ID.eq(later),
    )
    if (isAdHoc) {
      assertTableEmpty(OBSERVED_SUBSTRATUM_SPECIES_TOTALS)
      assertTableEmpty(OBSERVED_STRATUM_SPECIES_TOTALS)
      assertTableEmpty(OBSERVED_SITE_SPECIES_TOTALS)
    }
  }

  private fun ExpectedStoredResultsStep.ExpectedResult.biomassCounts(
      totalLive: Int,
      totalDead: Int = 0,
      permanentLive: Int = totalLive,
  ) {
    counts(totalLive, totalDead, permanentLive = permanentLive)
    expectExactSpecies()
    pending(true)
    noPlantMonitoringMetrics()
  }
}
