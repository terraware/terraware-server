package com.terraformation.backend.seedbank.model

import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.seedbank.AccessionState

data class SpeciesSummary(
    val speciesId: SpeciesId,
    val timeInState: Map<AccessionState, SpeciesStateTimeModel>,
)
