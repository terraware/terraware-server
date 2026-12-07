package com.terraformation.backend.tracking.scenario

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.db.DatabaseBackedTest
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservableCondition
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationPlotStatus
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.RecordedTreeId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.db.tracking.tables.pojos.ObservationBiomassSpeciesRow
import com.terraformation.backend.db.tracking.tables.pojos.RecordedPlantsRow
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_DETAILS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITE_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.point
import java.math.BigDecimal
import org.jooq.impl.DSL

class ObservationCompletedStep(
    val scenario: ObservationScenario,
    val number: Int,
    val type: ObservationType = ObservationType.Monitoring,
    val isAdHoc: Boolean = false,
    val recalculate: Boolean = true,
    val initialState: ObservationState = ObservationState.InProgress,
) : NodeWithChildren<ObservationCompletedStep.Plot>() {
  private val test: DatabaseBackedTest
    get() = scenario.test

  val requestedSubstratumIds = mutableSetOf<SubstratumId>()

  lateinit var observationId: ObservationId

  fun plot(
      number: Number,
      isPermanent: Boolean = !isAdHoc && type != ObservationType.BaselineSurvey,
      conditions: Set<ObservableCondition> = emptySet(),
      status: ObservationPlotStatus = ObservationPlotStatus.Completed,
      herbaceousCoverPercent: Int? = null,
      init: Plot.() -> Unit = {},
  ) =
      initChild(
          Plot(number.toLong(), isPermanent, conditions, status, herbaceousCoverPercent),
          init,
      )

  fun biomassSpecies(
      number: Int,
      scientificName: String? = null,
      commonName: String? = null,
      isInvasive: Boolean = false,
      isThreatened: Boolean = false,
  ) {
    require(type == ObservationType.BiomassMeasurements || type == ObservationType.BaselineSurvey) {
      "Not a biomass observation"
    }
    val speciesId = if (scientificName == null) scenario.getOrInsertSpecies(number) else null
    val id =
        test.insertObservationBiomassSpecies(
            commonName = commonName,
            isInvasive = isInvasive,
            isThreatened = isThreatened,
            observationId = observationId,
            scientificName = scientificName,
            speciesId = speciesId,
        )
    scenario.biomassSpecies[observationId to number] =
        ObservationBiomassSpeciesRow(
            commonName = commonName,
            id = id,
            isInvasive = isInvasive,
            isThreatened = isThreatened,
            observationId = observationId,
            scientificName = scientificName,
            speciesId = speciesId,
        )
  }

  override fun prepare() {
    require(!isAdHoc || type != ObservationType.BaselineSurvey) {
      "Baseline surveys can't be ad hoc"
    }
    val plantingSiteHistoryId =
        test.dslContext
            .select(DSL.max(PLANTING_SITE_HISTORIES.ID))
            .from(PLANTING_SITE_HISTORIES)
            .where(PLANTING_SITE_HISTORIES.PLANTING_SITE_ID.eq(scenario.plantingSiteId))
            .fetchSingle()
            .value1()!!
    observationId =
        test.insertObservation(
            completedTime =
                if (initialState == ObservationState.Completed) scenario.clock.instant() else null,
            isAdHoc = isAdHoc,
            plantingSiteHistoryId = plantingSiteHistoryId,
            plantingSiteId = scenario.plantingSiteId,
            state = initialState,
            observationType = type,
        )
    scenario.observationIds[number] = observationId
  }

  override fun finish() {
    // We need to complete all the plots here, rather than immediately completing them as they're
    // declared. Otherwise the observation would be marked complete after the first plot was
    // finished (since it will look like the last incomplete one).
    children.filter { it.status == ObservationPlotStatus.Completed }.forEach { it.completePlot() }
    if (recalculate) {
      scenario.observationResultsRecalculator.recalculateAllSites()
    }
  }

  inner class Plot(
      val number: Long,
      val isPermanent: Boolean,
      val conditions: Set<ObservableCondition>,
      val status: ObservationPlotStatus,
      val herbaceousCoverPercent: Int?,
  ) : NodeWithChildren<Plot.Species>() {
    private lateinit var monitoringPlotId: MonitoringPlotId

    fun completePlot() {
      scenario.observationStore.completePlot(
          observationId = observationId,
          monitoringPlotId = monitoringPlotId,
          conditions = conditions,
          notes = null,
          observedTime = scenario.clock.instant(),
          plants =
              if (type == ObservationType.Monitoring) {
                children.flatMap { species -> species.toRecordedPlantsRows() }
              } else {
                emptyList()
              },
      )
    }

    override fun prepare() {
      monitoringPlotId = scenario.getMonitoringPlotId(number)
      val plotIsAdHoc =
          test.dslContext
              .select(MONITORING_PLOTS.IS_AD_HOC)
              .from(MONITORING_PLOTS)
              .where(MONITORING_PLOTS.ID.eq(monitoringPlotId))
              .fetchSingle(MONITORING_PLOTS.IS_AD_HOC) == true
      require(plotIsAdHoc == this@ObservationCompletedStep.isAdHoc) {
        if (plotIsAdHoc) "Ad hoc plots can only be in ad hoc observations"
        else "Ad hoc observations can only contain ad hoc plots"
      }
      require(
          !isPermanent ||
              (!this@ObservationCompletedStep.isAdHoc && type != ObservationType.BaselineSurvey),
      ) {
        "Plots in ad hoc observations and baseline surveys can't be permanent"
      }
      test.insertObservationPlot(
          claimedBy =
              when (status) {
                ObservationPlotStatus.Claimed,
                ObservationPlotStatus.Completed -> currentUser().userId
                else -> null
              },
          isPermanent = isPermanent,
          monitoringPlotId = monitoringPlotId,
          monitoringPlotHistoryId = scenario.monitoringPlotHistoryIds[monitoringPlotId]!!,
          observationId = observationId,
          statusId =
              if (status == ObservationPlotStatus.Completed) ObservationPlotStatus.Claimed
              else status,
      )

      if (herbaceousCoverPercent != null) {
        require(
            type == ObservationType.BiomassMeasurements || type == ObservationType.BaselineSurvey,
        ) {
          "Not a biomass observation"
        }
        test.insertObservationBiomassDetails(
            herbaceousCoverPercent = herbaceousCoverPercent,
            monitoringPlotId = monitoringPlotId,
            observationId = observationId,
        )
      }

      scenario.monitoringPlotSubstratumIds[monitoringPlotId]?.let { substratumId ->
        if (requestedSubstratumIds.add(substratumId)) {
          test.insertObservationRequestedSubstratum(substratumId = substratumId)
        }
      }
    }

    override fun finish() {
      if (herbaceousCoverPercent != null) {
        test.dslContext
            .update(OBSERVATION_BIOMASS_DETAILS)
            .set(
                OBSERVATION_BIOMASS_DETAILS.NEXT_TREE_NUMBER,
                DSL.select(DSL.coalesce(DSL.max(RECORDED_TREES.TREE_NUMBER), 0).plus(1))
                    .from(RECORDED_TREES)
                    .where(RECORDED_TREES.OBSERVATION_ID.eq(observationId))
                    .and(RECORDED_TREES.MONITORING_PLOT_ID.eq(monitoringPlotId)),
            )
            .where(OBSERVATION_BIOMASS_DETAILS.OBSERVATION_ID.eq(observationId))
            .and(OBSERVATION_BIOMASS_DETAILS.MONITORING_PLOT_ID.eq(monitoringPlotId))
            .execute()
      }
    }

    fun species(
        number: Int,
        existing: Int? = null,
        live: Int? = null,
        dead: Int? = null,
        init: Species.() -> Unit = {},
    ): Species {
      require(type == ObservationType.Monitoring) { "Not a plant monitoring observation" }
      return initChild(Species(number, existing, live, dead), init)
    }

    fun tree(
        species: Int,
        treeNumber: Int? = null,
        trunkNumber: Int? = null,
        growthForm: TreeGrowthForm = TreeGrowthForm.Tree,
        isDead: Boolean = false,
        diameterAtBreastHeightCm: BigDecimal? =
            if (growthForm == TreeGrowthForm.Shrub) null else BigDecimal.TEN,
        heightM: BigDecimal? = null,
        pointOfMeasurementM: BigDecimal? =
            if (growthForm == TreeGrowthForm.Shrub) null else BigDecimal("1.3"),
        shrubDiameterCm: Int? = if (growthForm == TreeGrowthForm.Shrub) 10 else null,
    ): RecordedTreeId {
      require(
          type == ObservationType.BiomassMeasurements || type == ObservationType.BaselineSurvey,
      ) {
        "Not a biomass observation"
      }
      return test.insertRecordedTree(
          biomassSpeciesId =
              scenario.getBiomassSpeciesId(this@ObservationCompletedStep.number, species),
          diameterAtBreastHeightCm = diameterAtBreastHeightCm,
          heightM = heightM,
          isDead = isDead,
          monitoringPlotId = monitoringPlotId,
          observationId = observationId,
          pointOfMeasurementM = pointOfMeasurementM,
          shrubDiameterCm = shrubDiameterCm,
          treeGrowthForm = growthForm,
          treeNumber = treeNumber,
          trunkNumber = trunkNumber,
      )
    }

    inner class Species(
        val number: Int,
        var existing: Int? = null,
        var live: Int? = null,
        var dead: Int? = null,
    ) : ScenarioNode {
      private lateinit var certainty: RecordedSpeciesCertainty
      private var speciesId: SpeciesId? = null
      private var speciesName: String? = null

      fun toRecordedPlantsRows(): List<RecordedPlantsRow> {
        return toRecordedPlantsRows(RecordedPlantStatus.Dead, dead) +
            toRecordedPlantsRows(RecordedPlantStatus.Existing, existing) +
            toRecordedPlantsRows(RecordedPlantStatus.Live, live)
      }

      private fun toRecordedPlantsRows(
          status: RecordedPlantStatus,
          count: Int?,
      ): List<RecordedPlantsRow> {
        return (0..<(count ?: 0)).map { toRecordedPlantsRow(status) }
      }

      private fun toRecordedPlantsRow(status: RecordedPlantStatus) =
          RecordedPlantsRow(
              certaintyId = certainty,
              gpsCoordinates = point(1),
              monitoringPlotId = monitoringPlotId,
              observationId = observationId,
              speciesId = speciesId,
              speciesName = speciesName,
              statusId = status,
          )

      override fun prepare() {
        when (number) {
          ObservationScenario.UNKNOWN -> {
            certainty = RecordedSpeciesCertainty.Unknown
          }
          ObservationScenario.OTHER -> {
            certainty = RecordedSpeciesCertainty.Other
            speciesName = "Other"
          }
          else -> {
            certainty = RecordedSpeciesCertainty.Known
            speciesId = scenario.getOrInsertSpecies(number)
          }
        }
      }

      infix fun dead(value: Int) = apply { dead = value }

      infix fun existing(value: Int) = apply { existing = value }

      infix fun live(value: Int) = apply { live = value }
    }
  }
}
