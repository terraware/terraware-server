package com.terraformation.backend.tracking.db

import com.terraformation.backend.db.EntityLocker
import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.tables.records.ObservationBiomassSpeciesRecord
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_SPECIES
import com.terraformation.backend.db.tracking.tables.references.RECORDED_PLANTS
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.log.perClassLogger
import com.terraformation.backend.tracking.model.RecordedSpeciesKey
import jakarta.inject.Named
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType
import org.locationtech.jts.geom.Geometry

/** Result of copying existing observations' plants to `recorded_trees`. */
data class RecordedTreeBackfillResult(
    /** Error messages for observations whose changes were rolled back. */
    val failures: Map<ObservationId, String>,
    val plantsCopied: Int,
)

/**
 * Copies the plants in `recorded_plants` to `recorded_trees` and their species to
 * `observation_biomass_species`. `recorded_plants` is the source of truth. Copying plants doesn't
 * publish events or affect species totals.
 */
@Named
class RecordedTreeBackfiller(
    private val dslContext: DSLContext,
    private val entityLocker: EntityLocker,
    private val observationSpeciesResolver: ObservationSpeciesResolver,
) {
  private val log = perClassLogger()

  /**
   * Copies a newly-completed plot's plants to `recorded_trees`. Must be called in the transaction
   * that inserts the plants, with the planting site or observation locked.
   */
  fun mirrorPlot(observationId: ObservationId, monitoringPlotId: MonitoringPlotId) {
    copyMissingPlants(
        observationId,
        RECORDED_PLANTS.OBSERVATION_ID.eq(observationId)
            .and(RECORDED_PLANTS.MONITORING_PLOT_ID.eq(monitoringPlotId)),
    )
  }

  /**
   * Copies the plants of all existing observations and checks that the copies match the originals.
   * Each observation is copied in its own transaction. If one fails, its changes are rolled back
   * and the rest are still processed. Plants that were already copied keep their tree IDs, so it's
   * safe to run this again, e.g., if it was interrupted.
   *
   * If a plant's species was changed in `recorded_plants` but not in `recorded_trees`, as happens
   * when a server instance that doesn't write to `recorded_trees` merges an Other species, the copy
   * is updated to match.
   *
   * Don't run this until every server instance is writing to `recorded_trees`. Otherwise, changes
   * that are made after their observation is processed can be missed.
   */
  fun backfill(): RecordedTreeBackfillResult {
    val observationIds =
        dslContext
            .select(OBSERVATIONS.ID)
            .from(OBSERVATIONS)
            .where(OBSERVATIONS.usesRecordedPlants)
            .orderBy(OBSERVATIONS.ID)
            .fetch(OBSERVATIONS.ID.asNonNullable())
    val failures = mutableMapOf<ObservationId, String>()
    var plantsCopied = 0

    observationIds.forEach { observationId ->
      try {
        plantsCopied += backfillObservation(observationId)
      } catch (e: ObservationNotFoundException) {
        log.info("Observation $observationId was deleted before its plants were copied")
      } catch (e: Exception) {
        log.error("Unable to copy plants of observation $observationId", e)
        failures[observationId] = e.message ?: e.toString()
      }
    }

    return RecordedTreeBackfillResult(failures, plantsCopied)
  }

  private fun backfillObservation(observationId: ObservationId): Int {
    return entityLocker.withLockedObservation(observationId) { _ ->
      copyMissingPlants(observationId, RECORDED_PLANTS.OBSERVATION_ID.eq(observationId)).also {
        updateChangedSpecies(observationId)
        validateCopiedPlants(observationId)
      }
    }
  }

  /**
   * Updates the species of recorded trees that don't match their recorded plants, then deletes the
   * observation's species that no longer have any recorded trees.
   */
  private fun updateChangedSpecies(observationId: ObservationId) {
    val plants = NumberedPlants(RECORDED_PLANTS.OBSERVATION_ID.eq(observationId))

    with(RECORDED_TREES) {
      dslContext
          .update(this)
          .set(BIOMASS_SPECIES_ID, plants.biomassSpeciesId)
          .from(plants.table)
          .where(OBSERVATION_ID.eq(observationId))
          .and(MONITORING_PLOT_ID.eq(plants.monitoringPlotId))
          .and(TREE_NUMBER.eq(plants.treeNumber))
          .and(BIOMASS_SPECIES_ID.ne(plants.biomassSpeciesId))
          .execute()
    }

    with(OBSERVATION_BIOMASS_SPECIES) {
      dslContext
          .deleteFrom(this)
          .where(OBSERVATION_ID.eq(observationId))
          .andNotExists(
              DSL.selectOne()
                  .from(RECORDED_TREES)
                  .where(RECORDED_TREES.OBSERVATION_ID.eq(observationId))
                  .and(RECORDED_TREES.BIOMASS_SPECIES_ID.eq(ID))
          )
          .execute()
    }
  }

  private fun validateCopiedPlants(observationId: ObservationId) {
    val plants = NumberedPlants(RECORDED_PLANTS.OBSERVATION_ID.eq(observationId))

    // These are functions because except() modifies the query it's called on.
    fun expected() =
        DSL.select(
                plants.monitoringPlotId,
                plants.treeNumber,
                DSL.inline(1),
                plants.biomassSpeciesId,
                plants.gpsCoordinates.asEwkb(),
                plants.isDead,
                plants.plantOrigin,
                DSL.inline(true),
            )
            .from(plants.table)

    fun actual() =
        with(RECORDED_TREES) {
          DSL.select(
                  MONITORING_PLOT_ID,
                  TREE_NUMBER,
                  STEM_NUMBER,
                  BIOMASS_SPECIES_ID,
                  GPS_COORDINATES.asEwkb(),
                  IS_DEAD,
                  PLANT_ORIGIN_ID,
                  DSL.field(TREE_GROWTH_FORM_ID.isNull),
              )
              .from(this)
              .where(OBSERVATION_ID.eq(observationId))
        }

    val mismatches =
        dslContext.fetch(expected().except(actual())) +
            dslContext.fetch(actual().except(expected()))
    if (mismatches.isNotEmpty()) {
      val examples =
          mismatches
              .map { "plot ${it.value1()} plant ${it.value2()}" }
              .distinct()
              .take(MAX_MISMATCH_EXAMPLES)
              .joinToString()
      throw IllegalStateException("Recorded trees do not match recorded plants: $examples")
    }
  }

  private fun Field<Geometry?>.asEwkb(): Field<ByteArray?> =
      DSL.function("ST_AsEWKB", SQLDataType.BLOB, this)

  /**
   * Copies the plants that match a condition to `recorded_trees`, first adding any of their species
   * that aren't already in `observation_biomass_species`. Plants that were already copied are left
   * unchanged.
   *
   * @param condition Condition on `recorded_plants`. Must only match plants from [observationId],
   *   and must include all the plants in each plot it matches because plants are numbered by their
   *   position in the plot.
   * @return The number of plants that were copied.
   */
  private fun copyMissingPlants(observationId: ObservationId, condition: Condition): Int {
    val species =
        dslContext
            .selectDistinct(RECORDED_PLANTS.SPECIES_ID, RECORDED_PLANTS.SPECIES_NAME)
            .from(RECORDED_PLANTS)
            .where(condition)
            .fetch { (speciesId, speciesName) ->
              val key = RecordedSpeciesKey.forPlant(speciesId, speciesName)
              ObservationBiomassSpeciesRecord(
                  observationId = observationId,
                  scientificName = key.name,
                  speciesId = key.id,
              )
            }
    observationSpeciesResolver.insertMissing(species)

    val plants = NumberedPlants(condition)

    return with(RECORDED_TREES) {
      dslContext
          .insertInto(
              this,
              OBSERVATION_ID,
              MONITORING_PLOT_ID,
              TREE_NUMBER,
              STEM_NUMBER,
              BIOMASS_SPECIES_ID,
              GPS_COORDINATES,
              IS_DEAD,
              PLANT_ORIGIN_ID,
          )
          .select(
              DSL.select(
                      plants.observationId,
                      plants.monitoringPlotId,
                      plants.treeNumber,
                      DSL.inline(1),
                      plants.biomassSpeciesId,
                      plants.gpsCoordinates,
                      plants.isDead,
                      plants.plantOrigin,
                  )
                  .from(plants.table)
                  .orderBy(plants.monitoringPlotId, plants.treeNumber)
          )
          .onConflictDoNothing()
          .execute()
    }
  }

  /**
   * Recorded plants with the values they should have in `recorded_trees`. Plants are numbered in ID
   * order, which is the order they were submitted in, starting from 1 in each plot.
   */
  private class NumberedPlants(condition: Condition) {
    // This is an outer join so that a plant with no matching species causes an error rather than
    // being left out.
    val table =
        DSL.select(
                RECORDED_PLANTS.OBSERVATION_ID,
                RECORDED_PLANTS.MONITORING_PLOT_ID,
                RECORDED_PLANTS.GPS_COORDINATES,
                OBSERVATION_BIOMASS_SPECIES.ID.`as`("biomass_species_id"),
                DSL.rowNumber()
                    .over(
                        DSL.partitionBy(
                                RECORDED_PLANTS.OBSERVATION_ID,
                                RECORDED_PLANTS.MONITORING_PLOT_ID,
                            )
                            .orderBy(RECORDED_PLANTS.ID)
                    )
                    .cast(SQLDataType.INTEGER)
                    .`as`("tree_number"),
                DSL.field(RECORDED_PLANTS.STATUS_ID.eq(RecordedPlantStatus.Dead)).`as`("is_dead"),
                DSL.`when`(
                        RECORDED_PLANTS.STATUS_ID.eq(RecordedPlantStatus.Existing),
                        DSL.inline(PlantOrigin.PreExisting, RECORDED_TREES.PLANT_ORIGIN_ID),
                    )
                    .else_(DSL.inline(PlantOrigin.Planted, RECORDED_TREES.PLANT_ORIGIN_ID))
                    .`as`("plant_origin_id"),
            )
            .from(RECORDED_PLANTS)
            .leftJoin(OBSERVATION_BIOMASS_SPECIES)
            .on(OBSERVATION_BIOMASS_SPECIES.OBSERVATION_ID.eq(RECORDED_PLANTS.OBSERVATION_ID))
            .and(
                OBSERVATION_BIOMASS_SPECIES.SPECIES_ID.isNotDistinctFrom(RECORDED_PLANTS.SPECIES_ID)
            )
            .and(
                OBSERVATION_BIOMASS_SPECIES.SCIENTIFIC_NAME.isNotDistinctFrom(
                    RECORDED_PLANTS.SPECIES_NAME
                )
            )
            .where(condition)
            .asTable("numbered_plants")

    val observationId = table.field(RECORDED_PLANTS.OBSERVATION_ID)!!
    val monitoringPlotId = table.field(RECORDED_PLANTS.MONITORING_PLOT_ID)!!
    val gpsCoordinates = table.field(RECORDED_PLANTS.GPS_COORDINATES)!!
    val biomassSpeciesId =
        table.field("biomass_species_id", RECORDED_TREES.BIOMASS_SPECIES_ID.dataType)!!
    val treeNumber = table.field("tree_number", RECORDED_TREES.TREE_NUMBER.dataType)!!
    val isDead = table.field("is_dead", RECORDED_TREES.IS_DEAD.dataType)!!
    val plantOrigin = table.field("plant_origin_id", RECORDED_TREES.PLANT_ORIGIN_ID.dataType)!!
  }

  companion object {
    private const val MAX_MISMATCH_EXAMPLES = 10
  }
}
