package com.terraformation.backend.tracking.model

import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.ObservationType.BaselineSurvey
import com.terraformation.backend.db.tracking.ObservationType.BiomassMeasurements
import com.terraformation.backend.db.tracking.ObservationType.Monitoring

internal enum class ObservationModule(val types: Set<ObservationType>) {
  PlantSurvival(setOf(Monitoring)),
  TreeMeasurements(setOf(BaselineSurvey, BiomassMeasurements)),
}

/** Callers check scheduling, completion status, and plot requirements separately. */
internal enum class ObservationCalculation(val types: Set<ObservationType>) {
  BiomassSpeciesTotals(setOf(BiomassMeasurements)),
  BiomassStats(ObservationModule.TreeMeasurements.types),
  PlantDensity(ObservationModule.PlantSurvival.types),
  PlantVariability(ObservationModule.PlantSurvival.types),
  SiteResults(setOf(Monitoring, BiomassMeasurements)),
  SurvivalRate(ObservationModule.PlantSurvival.types),
}

private val modulesByType =
    ObservationType.entries.associateWith { type ->
      ObservationModule.entries.filterTo(mutableSetOf()) { type in it.types }
    }

internal val ObservationType.modules: Set<ObservationModule>
  get() = modulesByType.getValue(this)

internal val ObservationModel<*>.modules: Set<ObservationModule>
  get() = observationType.modules

/** Tree measurements supply species and status when both modules are present. */
internal val Set<ObservationModule>.usesRecordedPlants: Boolean
  get() = ObservationModule.PlantSurvival in this && ObservationModule.TreeMeasurements !in this

internal fun ObservationModel<*>.isEligibleFor(calculation: ObservationCalculation): Boolean =
    observationType in calculation.types
