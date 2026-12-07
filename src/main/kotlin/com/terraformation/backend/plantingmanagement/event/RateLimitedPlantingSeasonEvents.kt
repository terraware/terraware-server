package com.terraformation.backend.plantingmanagement.event

import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.PlantingSeasonId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.ScheduledPlantingDateId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.ratelimit.RateLimitedEvent
import java.time.Duration

private val plantingSeasonNotificationInitialDelay: Duration = Duration.ofMinutes(15)
private val plantingSeasonNotificationMinimumInterval: Duration = Duration.ofHours(24)

/**
 * Published when a user edit changes a species target quantity in a planting season. Adding or
 * deleting a target is treated as a change from or to 0.
 */
data class RateLimitedPlantingSeasonTargetQuantitiesChangedEvent(
    val changes: List<Change>,
    val organizationId: OrganizationId,
    val plantingSeasonId: PlantingSeasonId,
    val plantingSiteId: PlantingSiteId,
) : RateLimitedEvent<RateLimitedPlantingSeasonTargetQuantitiesChangedEvent> {
  data class Change(
      val newQuantity: Int,
      val oldQuantity: Int,
      val speciesId: SpeciesId,
      val stratumName: String,
      val substratumId: SubstratumId,
      val substratumName: String,
  )

  override fun getRateLimitKey() = mapOf("plantingSeasonId" to plantingSeasonId)

  override fun getMinimumInterval(): Duration = plantingSeasonNotificationMinimumInterval

  override fun getInitialDelay(): Duration = plantingSeasonNotificationInitialDelay

  override fun combine(
      existing: RateLimitedPlantingSeasonTargetQuantitiesChangedEvent,
  ): RateLimitedPlantingSeasonTargetQuantitiesChangedEvent {
    require(existing.plantingSeasonId == plantingSeasonId) {
      "Cannot combine events for different plantingSeasonIds"
    }

    val combinedChanges =
        (existing.changes + changes)
            .groupBy { it.speciesId to it.substratumId }
            .values
            .map { it.last().copy(oldQuantity = it.first().oldQuantity) }
            .filter { it.oldQuantity != it.newQuantity }

    return existing.copy(changes = combinedChanges)
  }
}

/**
 * Published when a user edit changes a species allocated quantity in a planting season. Adding a
 * new allocation is treated as a change from 0.
 */
data class RateLimitedPlantingSeasonAllocationQuantitiesChangedEvent(
    val changes: List<Change>,
    val organizationId: OrganizationId,
    val plantingSeasonId: PlantingSeasonId,
    val plantingSiteId: PlantingSiteId,
) : RateLimitedEvent<RateLimitedPlantingSeasonAllocationQuantitiesChangedEvent> {
  data class Change(
      val newQuantity: Int,
      val oldQuantity: Int,
      val speciesId: SpeciesId,
  )

  override fun getRateLimitKey() = mapOf("plantingSeasonId" to plantingSeasonId)

  override fun getMinimumInterval(): Duration = plantingSeasonNotificationMinimumInterval

  override fun getInitialDelay(): Duration = plantingSeasonNotificationInitialDelay

  override fun combine(
      existing: RateLimitedPlantingSeasonAllocationQuantitiesChangedEvent,
  ): RateLimitedPlantingSeasonAllocationQuantitiesChangedEvent {
    require(existing.plantingSeasonId == plantingSeasonId) {
      "Cannot combine events for different plantingSeasonIds"
    }

    val combinedChanges =
        (existing.changes + changes)
            .groupBy { it.speciesId }
            .values
            .map { it.last().copy(oldQuantity = it.first().oldQuantity) }
            .filter { it.oldQuantity != it.newQuantity }

    return existing.copy(changes = combinedChanges)
  }
}

/**
 * Published when a withdrawal request is submitted to the nursery for a planting date. Requests are
 * rate-limited separately for each planting date.
 */
data class RateLimitedPlantingDateRequestSubmittedEvent(
    val organizationId: OrganizationId,
    val plantingSeasonId: PlantingSeasonId,
    val scheduledPlantingDateId: ScheduledPlantingDateId,
) : RateLimitedEvent<RateLimitedPlantingDateRequestSubmittedEvent> {
  override fun getRateLimitKey() =
      mapOf(
          "plantingSeasonId" to plantingSeasonId,
          "scheduledPlantingDateId" to scheduledPlantingDateId,
      )

  override fun getMinimumInterval(): Duration = plantingSeasonNotificationMinimumInterval

  override fun getInitialDelay(): Duration = plantingSeasonNotificationInitialDelay

  override fun combine(
      existing: RateLimitedPlantingDateRequestSubmittedEvent,
  ): RateLimitedPlantingDateRequestSubmittedEvent = this
}
