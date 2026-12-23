package com.terraformation.backend.tracking.db

import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.tables.records.ObservationBiomassSpeciesRecord
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_SPECIES
import com.terraformation.backend.db.tracking.tables.references.RECORDED_PLANTS
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.tracking.model.RecordedSpeciesKey
import jakarta.inject.Named
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType

/**
 * Copies the plants in `recorded_plants` to `recorded_trees` and their species to
 * `observation_biomass_species`. `recorded_plants` is the source of truth. Copying plants doesn't
 * publish events or affect species totals.
 */
@Named
class RecordedTreeBackfiller(
    private val dslContext: DSLContext,
    private val observationSpeciesResolver: ObservationSpeciesResolver,
) {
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
}
