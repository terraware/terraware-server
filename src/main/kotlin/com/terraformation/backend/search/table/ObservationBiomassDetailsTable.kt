package com.terraformation.backend.search.table

import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_DETAILS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_SPECIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.search.SearchTable
import com.terraformation.backend.search.SublistField
import com.terraformation.backend.search.field.DatabaseFieldSupplier
import com.terraformation.backend.search.field.SearchField
import com.terraformation.backend.search.field.columnsEqual
import org.jooq.Field
import org.jooq.OrderField
import org.jooq.Record
import org.jooq.Table
import org.jooq.TableField
import org.jooq.impl.DSL

class ObservationBiomassDetailsTable(private val tables: SearchTables) : SearchTable() {
  override val primaryKey: TableField<out Record, out Any?>
    get() = OBSERVATION_BIOMASS_DETAILS.OBSERVATION_PLOT_ID

  override val sublists: List<SublistField> by lazy {
    with(tables) {
      listOf(
          monitoringPlots.asSingleValueSublist(
              "monitoringPlot",
              OBSERVATION_BIOMASS_DETAILS.MONITORING_PLOT_ID,
              MONITORING_PLOTS.ID,
          ),
          observationPlots.asSingleValueSublist(
              "observationPlot",
              OBSERVATION_BIOMASS_DETAILS.OBSERVATION_PLOT_ID,
              OBSERVATION_PLOTS.OBSERVATION_PLOT_ID,
          ),
          observations.asSingleValueSublist(
              "observation",
              OBSERVATION_BIOMASS_DETAILS.OBSERVATION_ID,
              OBSERVATIONS.ID,
          ),
          observationBiomassSpecies.asMultiValueSublist(
              "species",
              OBSERVATION_BIOMASS_DETAILS.OBSERVATION_ID,
              OBSERVATION_BIOMASS_SPECIES.OBSERVATION_ID,
          ),
      )
    }
  }

  override val fields: List<SearchField> =
      listOf(
          textField("description", getDatabaseField = plotField(OBSERVATION_PLOTS.DESCRIPTION)),
          enumField("forestType", OBSERVATION_BIOMASS_DETAILS.FOREST_TYPE_ID),
          integerField(
              "herbaceousCoverPercent",
              OBSERVATION_BIOMASS_DETAILS.HERBACEOUS_COVER_PERCENT,
          ),
          integerField("numPlants") { table ->
            DSL.field(
                DSL.select(DSL.countDistinct(RECORDED_TREES.TREE_NUMBER))
                    .from(RECORDED_TREES)
                    .where(sameObservationPlot(table))
            )
          },
          integerField("numSpecies") { table ->
            DSL.field(
                DSL.select(DSL.countDistinct(RECORDED_TREES.BIOMASS_SPECIES_ID))
                    .from(RECORDED_TREES)
                    .where(sameObservationPlot(table))
            )
          },
          noWater(bigDecimalField("ph", OBSERVATION_BIOMASS_DETAILS.PH)),
          integerField("smallTreesCountHigh", OBSERVATION_BIOMASS_DETAILS.SMALL_TREES_COUNT_HIGH),
          integerField("smallTreesCountLow", OBSERVATION_BIOMASS_DETAILS.SMALL_TREES_COUNT_LOW),
          noWater(bigDecimalField("salinity", OBSERVATION_BIOMASS_DETAILS.SALINITY_PPT)),
          textField(
              "soilAssessment",
              getDatabaseField = plotField(OBSERVATION_PLOTS.SOIL_ASSESSMENT),
          ),
          enumField("soilType", getDatabaseField = plotField(OBSERVATION_PLOTS.SOIL_TYPE_ID)),
          noWater(enumField("tide", OBSERVATION_BIOMASS_DETAILS.TIDE_ID)),
          noWater(timestampField("tideTime", OBSERVATION_BIOMASS_DETAILS.TIDE_TIME)),
          noWater(integerField("waterDepth", OBSERVATION_BIOMASS_DETAILS.WATER_DEPTH_CM)),
      )

  override val defaultOrderFields: List<OrderField<*>>
    get() =
        listOf(
            OBSERVATION_BIOMASS_DETAILS.OBSERVATION_ID,
            OBSERVATION_BIOMASS_DETAILS.MONITORING_PLOT_ID,
        )

  override val visibilitySublistName: String
    get() = "observation"

  private fun <T> plotField(field: Field<T?>): DatabaseFieldSupplier<T> = { table ->
    DSL.field(
        DSL.select(field)
            .from(OBSERVATION_PLOTS)
            .where(
                columnsEqual(
                    OBSERVATION_PLOTS,
                    OBSERVATION_PLOTS.OBSERVATION_PLOT_ID,
                    table,
                    OBSERVATION_BIOMASS_DETAILS.OBSERVATION_PLOT_ID,
                )
            )
    )
  }

  private fun noWater(original: SearchField) =
      nullMessageField(original, "search.observationBiomassDetails.noWater")

  /** Correlates a subquery on recorded trees with a row of this table. */
  private fun sameObservationPlot(table: Table<*>) =
      columnsEqual(
          RECORDED_TREES,
          RECORDED_TREES.OBSERVATION_PLOT_ID,
          table,
          OBSERVATION_BIOMASS_DETAILS.OBSERVATION_PLOT_ID,
      )
}
