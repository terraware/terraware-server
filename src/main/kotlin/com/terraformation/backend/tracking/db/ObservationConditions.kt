package com.terraformation.backend.tracking.db

import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.tables.Observations
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.tracking.model.ObservationCalculation
import com.terraformation.backend.tracking.model.ObservationModule
import com.terraformation.backend.tracking.model.modules
import com.terraformation.backend.tracking.model.usesRecordedPlants
import org.jooq.Condition
import org.jooq.Field
import org.jooq.impl.DSL

internal fun Observations.hasModule(module: ObservationModule): Condition =
    OBSERVATION_TYPE_ID.`in`(module.types)

internal fun Field<ObservationId?>.hasModule(module: ObservationModule): Condition =
    `in`(DSL.select(OBSERVATIONS.ID).from(OBSERVATIONS).where(OBSERVATIONS.hasModule(module)))

internal fun Observations.isEligibleFor(calculation: ObservationCalculation): Condition =
    OBSERVATION_TYPE_ID.`in`(calculation.types)

internal fun Field<ObservationId?>.isEligibleFor(calculation: ObservationCalculation): Condition =
    DSL.field(
            DSL.select(OBSERVATIONS.isEligibleFor(calculation))
                .from(OBSERVATIONS)
                .where(OBSERVATIONS.ID.eq(this))
        )
        .isTrue

internal val Observations.useBiomassSpeciesTotals: Condition
  get() = isEligibleFor(ObservationCalculation.BiomassSpeciesTotals).and(IS_AD_HOC.isFalse)

private val recordedPlantTypes = ObservationType.entries.filter { it.modules.usesRecordedPlants }

internal val Observations.usesRecordedPlants: Condition
  get() = OBSERVATION_TYPE_ID.`in`(recordedPlantTypes)
