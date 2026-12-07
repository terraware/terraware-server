package com.terraformation.backend.plantingmanagement

import com.terraformation.backend.db.default_schema.EventLogId
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.PlantingSeasonId
import com.terraformation.backend.db.tracking.PlantingSeasonNotificationPage
import com.terraformation.backend.db.tracking.PlantingSeasonStatus
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.ScheduledPlantingDateId
import com.terraformation.backend.db.tracking.SubstratumId
import java.time.LocalDate

data class NewPlantingSeasonModel(
    val endDate: LocalDate,
    val fromPlantingSeasonId: PlantingSeasonId? = null,
    val name: String,
    val plantingSiteId: PlantingSiteId,
    val speciesTargets: List<PlantingSeasonSpeciesTargetModel> = emptyList(),
    val startDate: LocalDate,
) {
  init {
    require(fromPlantingSeasonId == null || speciesTargets.isEmpty()) {
      "Can't specify species targets when copying from another planting season"
    }
    require(speciesTargets.all { it.quantity >= 0 }) { "All quantities must be >= 0" }
    require(
        speciesTargets.size == speciesTargets.distinctBy { it.substratumId to it.speciesId }.size,
    ) {
      "Species listed multiple times for substratum"
    }
  }
}

data class ExistingPlantingSeasonModel(
    val endDate: LocalDate,
    val id: PlantingSeasonId,
    val name: String,
    val plantingSiteId: PlantingSiteId,
    val speciesTargets: List<PlantingSeasonSpeciesTargetModel> = emptyList(),
    val startDate: LocalDate,
    val status: PlantingSeasonStatus,
)

data class PlantingSeasonSpeciesTargetModel(
    val quantity: Int,
    val speciesId: SpeciesId,
    val substratumId: SubstratumId,
)

data class PlantingSeasonScheduledDateSpecies(
    val quantity: Int,
    val speciesId: SpeciesId,
    val substratumId: SubstratumId,
)

data class PlantingSeasonScheduledDateModel(
    val date: LocalDate,
    val plantingSeasonId: PlantingSeasonId,
    val species: List<PlantingSeasonScheduledDateSpecies> = emptyList(),
) {
  init {
    require(species.all { it.quantity >= 0 }) { "All quantities must be >= 0" }
    require(species.size == species.distinctBy { it.substratumId to it.speciesId }.size) {
      "Species listed multiple times for substratum"
    }
  }
}

data class ExistingPlantingSeasonScheduledDateSpecies(
    val allocatedQuantity: Int,
    val quantity: Int,
    val speciesId: SpeciesId,
    val substratumId: SubstratumId,
)

data class ExistingPlantingSeasonScheduledDateModel(
    val date: LocalDate,
    val plantingSeasonId: PlantingSeasonId,
    val scheduledPlantingDateId: ScheduledPlantingDateId,
    val species: List<ExistingPlantingSeasonScheduledDateSpecies> = emptyList(),
)

enum class PlantingSeasonNotificationType {
  AllocationQuantitiesUpdated,
  PlantingSeasonClosed,
  PlantingSeasonPastEndDate,
  SeasonWithdrawalRecorded,
  ScheduledPlantingDateRequested,
  SpeciesTargetsAdded,
  SpeciesTargetsUpdated,
}

data class PlantingSeasonNotificationModel(
    val type: PlantingSeasonNotificationType,
    val speciesScientificNames: Set<String>? = null,
    val dates: Set<LocalDate>? = null,
)

data class PlantingSeasonNotificationGroupModel(
    val plantingSeasonId: PlantingSeasonId,
    val plantingSeasonName: String,
    val plantingSiteName: String,
    val lastEventLogId: EventLogId,
    val notificationPage: PlantingSeasonNotificationPage,
    val notifications: List<PlantingSeasonNotificationModel>,
)
