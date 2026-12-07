package com.terraformation.backend.plantingmanagement.db

import com.terraformation.backend.db.EntityNotFoundException
import com.terraformation.backend.db.MismatchedStateException
import com.terraformation.backend.db.tracking.PlantingSeasonId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.ScheduledPlantingDateId
import java.time.LocalDate

class PlantingSeasonNotFoundException(val plantingSeasonId: PlantingSeasonId) :
    EntityNotFoundException("Planting season $plantingSeasonId not found")

class PlantingSeasonExistsException(plantingSiteId: PlantingSiteId, name: String) :
    MismatchedStateException(
        "Planting Site $plantingSiteId already has a planting season with name $name",
    )

class PlantingSeasonScheduledDateExistsException(
    plantingSeasonId: PlantingSeasonId,
    date: LocalDate,
) :
    MismatchedStateException(
        "Planting Season $plantingSeasonId already has a scheduled planting date for $date",
    )

class PlantingSeasonScheduledDateNotFoundException(
    scheduledPlantingDateId: ScheduledPlantingDateId,
) : EntityNotFoundException("Scheduled planting date $scheduledPlantingDateId not found")

class PlantingSeasonClosedException(val plantingSeasonId: PlantingSeasonId) :
    MismatchedStateException("Planting season $plantingSeasonId already closed")

class PlantingSeasonDateRequestExistsException(
    scheduledPlantingDateId: ScheduledPlantingDateId,
) :
    MismatchedStateException(
        "Date request already exists for scheduled planting date $scheduledPlantingDateId",
    )

class PlantingSeasonDateRequestNotFoundException(scheduledPlantingDateId: ScheduledPlantingDateId) :
    EntityNotFoundException(
        "Planting date request for scheduled planting date $scheduledPlantingDateId not found",
    )

class PlantingSeasonDateRequestFulfilledException(
    scheduledPlantingDateId: ScheduledPlantingDateId,
) :
    MismatchedStateException(
        "Planting date request for scheduled planting date $scheduledPlantingDateId is already fulfilled",
    )
