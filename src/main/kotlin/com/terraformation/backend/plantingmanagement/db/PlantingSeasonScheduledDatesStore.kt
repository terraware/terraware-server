package com.terraformation.backend.plantingmanagement.db

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.tracking.PlantingSeasonId
import com.terraformation.backend.db.tracking.ScheduledPlantingDateId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SEASONS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SEASON_ALLOCATED_SPECIES
import com.terraformation.backend.db.tracking.tables.references.SCHEDULED_PLANTING_DATES
import com.terraformation.backend.db.tracking.tables.references.SCHEDULED_PLANTING_DATE_SPECIES
import com.terraformation.backend.plantingmanagement.ExistingPlantingSeasonScheduledDateModel
import com.terraformation.backend.plantingmanagement.ExistingPlantingSeasonScheduledDateSpecies
import com.terraformation.backend.plantingmanagement.PlantingSeasonScheduledDateModel
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonScheduledDateCreatedEvent
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonScheduledDateDeletedEvent
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonScheduledDateSpeciesCreatedEvent
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonScheduledDateSpeciesDeletedEvent
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonScheduledDateSpeciesUpdatedEvent
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonScheduledDateSpeciesUpdatedEventValues
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonScheduledDateUpdatedEvent
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonScheduledDateUpdatedEventValues
import com.terraformation.backend.tracking.db.SubstratumNotFoundException
import com.terraformation.backend.util.nullIfEquals
import jakarta.inject.Named
import java.time.InstantSource
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.context.ApplicationEventPublisher

@Named
class PlantingSeasonScheduledDatesStore(
    private val clock: InstantSource,
    private val dslContext: DSLContext,
    private val eventPublisher: ApplicationEventPublisher,
    private val parentFetcher: ParentFetcher,
    private val seasonHelper: SeasonHelper,
) {
  fun fetchList(
      plantingSeasonId: PlantingSeasonId
  ): List<ExistingPlantingSeasonScheduledDateModel> {
    requirePermissions { readPlantingSeason(plantingSeasonId) }

    return fetchByCondition(SCHEDULED_PLANTING_DATES.PLANTING_SEASON_ID.eq(plantingSeasonId))
  }

  fun fetch(
      plantingSeasonId: PlantingSeasonId,
      scheduledPlantingDateId: ScheduledPlantingDateId,
  ): ExistingPlantingSeasonScheduledDateModel {
    requirePermissions { readPlantingSeason(plantingSeasonId) }

    return fetchByCondition(
            SCHEDULED_PLANTING_DATES.ID.eq(scheduledPlantingDateId)
                .and(SCHEDULED_PLANTING_DATES.PLANTING_SEASON_ID.eq(plantingSeasonId))
        )
        .firstOrNull()
        ?: throw PlantingSeasonScheduledDateNotFoundException(scheduledPlantingDateId)
  }

  fun create(model: PlantingSeasonScheduledDateModel): ScheduledPlantingDateId {
    requirePermissions { updatePlantingSeason(model.plantingSeasonId) }

    seasonHelper.validateSeasonNotClosed(model.plantingSeasonId)

    val (plantingSiteId, organizationId) =
        seasonHelper.fetchPlantingSiteAndOrganization(model.plantingSeasonId)
    val userId = currentUser().userId
    val now = clock.instant()

    val scheduledDateId = dslContext.transactionResult { _ ->
      val newScheduledDateId =
          with(SCHEDULED_PLANTING_DATES) {
            dslContext
                .insertInto(SCHEDULED_PLANTING_DATES)
                .set(PLANTING_SEASON_ID, model.plantingSeasonId)
                .set(DATE, model.date)
                .set(CREATED_BY, userId)
                .set(CREATED_TIME, now)
                .set(MODIFIED_BY, userId)
                .set(MODIFIED_TIME, now)
                .onConflictDoNothing()
                .returning(ID)
                .fetchOne(ID)
                ?: throw PlantingSeasonScheduledDateExistsException(
                    model.plantingSeasonId,
                    model.date,
                )
          }

      with(SCHEDULED_PLANTING_DATE_SPECIES) {
        dslContext
            .insertInto(
                SCHEDULED_PLANTING_DATE_SPECIES,
                SCHEDULED_PLANTING_DATE_ID,
                SPECIES_ID,
                SUBSTRATUM_ID,
                QUANTITY,
            )
            .let { query ->
              model.species.fold(query) { step, species ->
                step.values(
                    newScheduledDateId,
                    species.speciesId,
                    species.substratumId,
                    species.quantity,
                )
              }
            }
            .execute()
      }

      val substratumInfo =
          seasonHelper.fetchSubstrataInfo(model.species.map { it.substratumId }.toSet())

      eventPublisher.publishEvent(
          PlantingSeasonScheduledDateCreatedEvent(
              date = model.date,
              organizationId = organizationId,
              plantingSeasonId = model.plantingSeasonId,
              plantingSiteId = plantingSiteId,
              scheduledPlantingDateId = newScheduledDateId,
          )
      )

      model.species.forEach { species ->
        val info =
            substratumInfo[species.substratumId]
                ?: throw IllegalStateException("Substratum ${species.substratumId} not found")
        eventPublisher.publishEvent(
            PlantingSeasonScheduledDateSpeciesCreatedEvent(
                organizationId = organizationId,
                plantingSeasonId = model.plantingSeasonId,
                plantingSiteId = plantingSiteId,
                quantity = species.quantity,
                scheduledPlantingDateId = newScheduledDateId,
                speciesId = species.speciesId,
                stratumName = info.stratumName,
                substratumHistoryId = info.substratumHistoryId,
                substratumId = species.substratumId,
                substratumName = info.substratumName,
            )
        )
      }

      newScheduledDateId
    }

    return scheduledDateId
  }

  fun update(
      scheduledDateId: ScheduledPlantingDateId,
      model: PlantingSeasonScheduledDateModel,
  ) {
    requirePermissions { updatePlantingSeason(model.plantingSeasonId) }

    seasonHelper.validateSeasonNotClosed(model.plantingSeasonId)

    withLockedDate(scheduledDateId) {
      val oldModel = fetch(model.plantingSeasonId, scheduledDateId)
      val (plantingSiteId, organizationId) =
          seasonHelper.fetchPlantingSiteAndOrganization(model.plantingSeasonId)

      val updatedCount =
          with(SCHEDULED_PLANTING_DATES) {
            dslContext
                .update(SCHEDULED_PLANTING_DATES)
                .set(DATE, model.date)
                .set(MODIFIED_BY, currentUser().userId)
                .set(MODIFIED_TIME, clock.instant())
                .where(ID.eq(scheduledDateId))
                .and(PLANTING_SEASON_ID.eq(model.plantingSeasonId))
                .execute()
          }

      if (updatedCount == 0) {
        throw PlantingSeasonScheduledDateNotFoundException(scheduledDateId)
      }

      if (oldModel.date != model.date) {
        eventPublisher.publishEvent(
            PlantingSeasonScheduledDateUpdatedEvent(
                changedFrom =
                    PlantingSeasonScheduledDateUpdatedEventValues(
                        date = oldModel.date.nullIfEquals(model.date),
                    ),
                changedTo =
                    PlantingSeasonScheduledDateUpdatedEventValues(
                        date = model.date.nullIfEquals(oldModel.date),
                    ),
                organizationId = organizationId,
                plantingSeasonId = model.plantingSeasonId,
                plantingSiteId = plantingSiteId,
                scheduledPlantingDateId = scheduledDateId,
            )
        )
      }

      with(SCHEDULED_PLANTING_DATE_SPECIES) {
        // We want to diff the old and new species lists using (substratum, species) keys so we can
        // tell which species have been added, removed, or updated in which substrata.
        val oldByIds = oldModel.species.associateBy { it.substratumId to it.speciesId }
        val newByIds = model.species.associateBy { it.substratumId to it.speciesId }

        val removedKeys = oldByIds.keys - newByIds.keys
        val addedKeys = newByIds.keys - oldByIds.keys
        val commonKeys = oldByIds.keys intersect newByIds.keys
        val touchedSubstrata = (removedKeys + addedKeys + commonKeys).map { it.first }.toSet()
        val substrataInfo = seasonHelper.fetchSubstrataInfo(touchedSubstrata)

        removedKeys.forEach { (substratumId, speciesId) ->
          val substratumInfo = substrataInfo.getValue(substratumId)

          dslContext
              .deleteFrom(SCHEDULED_PLANTING_DATE_SPECIES)
              .where(SCHEDULED_PLANTING_DATE_ID.eq(scheduledDateId))
              .and(SUBSTRATUM_ID.eq(substratumId))
              .and(SPECIES_ID.eq(speciesId))
              .execute()

          eventPublisher.publishEvent(
              PlantingSeasonScheduledDateSpeciesDeletedEvent(
                  organizationId = organizationId,
                  plantingSeasonId = model.plantingSeasonId,
                  plantingSiteId = plantingSiteId,
                  scheduledPlantingDateId = scheduledDateId,
                  speciesId = speciesId,
                  stratumName = substratumInfo.stratumName,
                  substratumHistoryId = substratumInfo.substratumHistoryId,
                  substratumId = substratumId,
                  substratumName = substratumInfo.substratumName,
              )
          )
        }

        addedKeys.forEach { key ->
          val species = newByIds.getValue(key)
          val substratumInfo = substrataInfo.getValue(species.substratumId)

          dslContext
              .insertInto(SCHEDULED_PLANTING_DATE_SPECIES)
              .set(SCHEDULED_PLANTING_DATE_ID, scheduledDateId)
              .set(SUBSTRATUM_ID, species.substratumId)
              .set(SPECIES_ID, species.speciesId)
              .set(QUANTITY, species.quantity)
              .execute()

          eventPublisher.publishEvent(
              PlantingSeasonScheduledDateSpeciesCreatedEvent(
                  organizationId = organizationId,
                  plantingSeasonId = model.plantingSeasonId,
                  plantingSiteId = plantingSiteId,
                  quantity = species.quantity,
                  scheduledPlantingDateId = scheduledDateId,
                  speciesId = species.speciesId,
                  stratumName = substratumInfo.stratumName,
                  substratumHistoryId = substratumInfo.substratumHistoryId,
                  substratumId = species.substratumId,
                  substratumName = substratumInfo.substratumName,
              )
          )
        }

        commonKeys.forEach { key ->
          val oldSpecies = oldByIds.getValue(key)
          val newSpecies = newByIds.getValue(key)
          val substratumInfo = substrataInfo.getValue(newSpecies.substratumId)

          if (oldSpecies.quantity != newSpecies.quantity) {
            dslContext
                .update(SCHEDULED_PLANTING_DATE_SPECIES)
                .set(QUANTITY, newSpecies.quantity)
                .where(SCHEDULED_PLANTING_DATE_ID.eq(scheduledDateId))
                .and(SUBSTRATUM_ID.eq(newSpecies.substratumId))
                .and(SPECIES_ID.eq(newSpecies.speciesId))
                .execute()

            eventPublisher.publishEvent(
                PlantingSeasonScheduledDateSpeciesUpdatedEvent(
                    changedFrom =
                        PlantingSeasonScheduledDateSpeciesUpdatedEventValues(
                            quantity = oldSpecies.quantity,
                        ),
                    changedTo =
                        PlantingSeasonScheduledDateSpeciesUpdatedEventValues(
                            quantity = newSpecies.quantity,
                        ),
                    organizationId = organizationId,
                    plantingSeasonId = model.plantingSeasonId,
                    plantingSiteId = plantingSiteId,
                    scheduledPlantingDateId = scheduledDateId,
                    speciesId = newSpecies.speciesId,
                    stratumName = substratumInfo.stratumName,
                    substratumHistoryId = substratumInfo.substratumHistoryId,
                    substratumId = newSpecies.substratumId,
                    substratumName = substratumInfo.substratumName,
                )
            )
          }
        }
      }
    }
  }

  fun delete(
      plantingSeasonId: PlantingSeasonId,
      scheduledDateId: ScheduledPlantingDateId,
  ) {
    requirePermissions { updatePlantingSeason(plantingSeasonId) }

    seasonHelper.validateSeasonNotClosed(plantingSeasonId)

    val (plantingSiteId, organizationId) =
        seasonHelper.fetchPlantingSiteAndOrganization(plantingSeasonId)

    with(SCHEDULED_PLANTING_DATES) {
      val rowsDeleted =
          dslContext
              .deleteFrom(SCHEDULED_PLANTING_DATES)
              .where(ID.eq(scheduledDateId))
              .and(PLANTING_SEASON_ID.eq(plantingSeasonId))
              .execute()

      if (rowsDeleted == 0) {
        throw PlantingSeasonScheduledDateNotFoundException(scheduledDateId)
      }
    }

    eventPublisher.publishEvent(
        PlantingSeasonScheduledDateDeletedEvent(
            organizationId = organizationId,
            plantingSeasonId = plantingSeasonId,
            plantingSiteId = plantingSiteId,
            scheduledPlantingDateId = scheduledDateId,
        )
    )
  }

  /**
   * Publishes "species deleted" events for all the scheduled planting date species associated with
   * a substratum. This is called when a substratum is about to be deleted.
   */
  fun publishSpeciesDeletedEvents(substratumId: SubstratumId) {
    val speciesForSubstratum =
        dslContext
            .select(
                SCHEDULED_PLANTING_DATES.ID,
                SCHEDULED_PLANTING_DATE_SPECIES.SPECIES_ID,
                PLANTING_SEASONS.ID,
                PLANTING_SEASONS.PLANTING_SITE_ID,
            )
            .from(SCHEDULED_PLANTING_DATE_SPECIES)
            .join(SCHEDULED_PLANTING_DATES)
            .on(
                SCHEDULED_PLANTING_DATE_SPECIES.SCHEDULED_PLANTING_DATE_ID.eq(
                    SCHEDULED_PLANTING_DATES.ID
                )
            )
            .join(PLANTING_SEASONS)
            .on(SCHEDULED_PLANTING_DATES.PLANTING_SEASON_ID.eq(PLANTING_SEASONS.ID))
            .where(SCHEDULED_PLANTING_DATE_SPECIES.SUBSTRATUM_ID.eq(substratumId))
            .fetch()
    if (speciesForSubstratum.isEmpty()) {
      return
    }

    val plantingSiteId =
        parentFetcher.getPlantingSiteId(substratumId)
            ?: throw SubstratumNotFoundException(substratumId)
    val organizationId =
        parentFetcher.getOrganizationId(substratumId)
            ?: throw SubstratumNotFoundException(substratumId)
    val substratumInfo =
        seasonHelper.fetchSubstrataInfo(listOf(substratumId)).getValue(substratumId)

    speciesForSubstratum.forEach { record ->
      eventPublisher.publishEvent(
          PlantingSeasonScheduledDateSpeciesDeletedEvent(
              organizationId = organizationId,
              plantingSeasonId = record[PLANTING_SEASONS.ID]!!,
              plantingSiteId = plantingSiteId,
              scheduledPlantingDateId = record[SCHEDULED_PLANTING_DATES.ID]!!,
              speciesId = record[SCHEDULED_PLANTING_DATE_SPECIES.SPECIES_ID]!!,
              stratumName = substratumInfo.stratumName,
              substratumHistoryId = substratumInfo.substratumHistoryId,
              substratumId = substratumId,
              substratumName = substratumInfo.substratumName,
          )
      )
    }
  }

  private fun fetchByCondition(
      condition: Condition
  ): List<ExistingPlantingSeasonScheduledDateModel> {
    val speciesMultiset =
        with(SCHEDULED_PLANTING_DATE_SPECIES) {
          DSL.multiset(
                  DSL.select(
                          SPECIES_ID,
                          SUBSTRATUM_ID,
                          QUANTITY,
                          PLANTING_SEASON_ALLOCATED_SPECIES.QUANTITY,
                      )
                      .from(SCHEDULED_PLANTING_DATE_SPECIES)
                      .leftJoin(PLANTING_SEASON_ALLOCATED_SPECIES)
                      .on(
                          PLANTING_SEASON_ALLOCATED_SPECIES.PLANTING_SEASON_ID.eq(
                                  scheduledPlantingDates.PLANTING_SEASON_ID
                              )
                              .and(PLANTING_SEASON_ALLOCATED_SPECIES.SPECIES_ID.eq(SPECIES_ID))
                      )
                      .where(SCHEDULED_PLANTING_DATE_ID.eq(SCHEDULED_PLANTING_DATES.ID))
                      .orderBy(SPECIES_ID, SUBSTRATUM_ID)
              )
              .convertFrom { result ->
                result.map { record ->
                  ExistingPlantingSeasonScheduledDateSpecies(
                      allocatedQuantity = record[PLANTING_SEASON_ALLOCATED_SPECIES.QUANTITY] ?: 0,
                      quantity = record[QUANTITY]!!,
                      speciesId = record[SPECIES_ID]!!,
                      substratumId = record[SUBSTRATUM_ID]!!,
                  )
                }
              }
        }

    return with(SCHEDULED_PLANTING_DATES) {
      dslContext
          .select(SCHEDULED_PLANTING_DATES.asterisk(), speciesMultiset)
          .from(SCHEDULED_PLANTING_DATES)
          .where(condition)
          .orderBy(DATE.desc())
          .fetch { record ->
            ExistingPlantingSeasonScheduledDateModel(
                date = record[DATE]!!,
                plantingSeasonId = record[PLANTING_SEASON_ID]!!,
                scheduledPlantingDateId = record[ID]!!,
                species = record[speciesMultiset],
            )
          }
    }
  }

  private fun <T> withLockedDate(
      scheduledDateId: ScheduledPlantingDateId,
      func: () -> T,
  ): T {
    return dslContext.transactionResult { _ ->
      dslContext
          .selectOne()
          .from(SCHEDULED_PLANTING_DATES)
          .where(SCHEDULED_PLANTING_DATES.ID.eq(scheduledDateId))
          .forUpdate()
          .fetchOne() ?: throw PlantingSeasonScheduledDateNotFoundException(scheduledDateId)
      func()
    }
  }
}
