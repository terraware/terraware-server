package com.terraformation.backend.search.table

import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOT_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOT_RESULTS
import com.terraformation.backend.search.SearchTable
import com.terraformation.backend.search.SublistField
import com.terraformation.backend.search.field.SearchField
import com.terraformation.backend.search.field.column
import org.jooq.OrderField
import org.jooq.Record
import org.jooq.TableField

class ObservationPlotResultTable(private val tables: SearchTables) : SearchTable() {
  override val primaryKey: TableField<out Record, out Any?>
    get() = OBSERVATION_PLOT_RESULTS.OBSERVATION_PLOT_HISTORY_ID

  override val sublists: List<SublistField> by lazy {
    with(tables) {
      listOf(
          monitoringPlots.asSingleValueSublist(
              "monitoringPlot",
              OBSERVATION_PLOT_RESULTS.MONITORING_PLOT_ID,
              MONITORING_PLOTS.ID,
          ),
          monitoringPlotHistories.asSingleValueSublist(
              "monitoringPlotHistory",
              OBSERVATION_PLOT_RESULTS.MONITORING_PLOT_HISTORY_ID,
              MONITORING_PLOT_HISTORIES.ID,
          ),
          observations.asSingleValueSublist(
              "observation",
              OBSERVATION_PLOT_RESULTS.OBSERVATION_ID,
              OBSERVATIONS.ID,
          ),
          observationPlots.asSingleValueSublist("observationPlot") { thisTable, otherTable ->
            thisTable
                .column(OBSERVATION_PLOT_RESULTS.OBSERVATION_ID)
                .eq(otherTable.column(OBSERVATION_PLOTS.OBSERVATION_ID))
                .and(
                    thisTable
                        .column(OBSERVATION_PLOT_RESULTS.MONITORING_PLOT_ID)
                        .eq(otherTable.column(OBSERVATION_PLOTS.MONITORING_PLOT_ID)),
                )
          },
      )
    }
  }

  override val fields: List<SearchField> =
      listOf(
          bigDecimalField("maxTreeDbhCm", OBSERVATION_PLOT_RESULTS.MAX_TREE_DBH_CM),
          bigDecimalField("maxTreeHeightM", OBSERVATION_PLOT_RESULTS.MAX_TREE_HEIGHT_M),
          bigDecimalField("meanTreeDbhCm", OBSERVATION_PLOT_RESULTS.MEAN_TREE_DBH_CM),
          bigDecimalField("meanTreeHeightM", OBSERVATION_PLOT_RESULTS.MEAN_TREE_HEIGHT_M),
          bigDecimalField("minTreeDbhCm", OBSERVATION_PLOT_RESULTS.MIN_TREE_DBH_CM),
          bigDecimalField("minTreeHeightM", OBSERVATION_PLOT_RESULTS.MIN_TREE_HEIGHT_M),
          integerField("numLargeTrees", OBSERVATION_PLOT_RESULTS.NUM_LARGE_TREES),
          integerField("numShrubSpecies", OBSERVATION_PLOT_RESULTS.NUM_SHRUB_SPECIES),
          integerField("numShrubs", OBSERVATION_PLOT_RESULTS.NUM_SHRUBS),
          integerField("numTreeSpecies", OBSERVATION_PLOT_RESULTS.NUM_TREE_SPECIES),
          integerField("numTrees", OBSERVATION_PLOT_RESULTS.NUM_TREES),
          integerField("permanentLive", OBSERVATION_PLOT_RESULTS.PERMANENT_LIVE),
          integerField("plantDensity", OBSERVATION_PLOT_RESULTS.PLANT_DENSITY),
          bigDecimalField("shrubsPerHectare", OBSERVATION_PLOT_RESULTS.SHRUBS_PER_HECTARE),
          integerField("survivalRate", OBSERVATION_PLOT_RESULTS.SURVIVAL_RATE),
          integerField("totalDead", OBSERVATION_PLOT_RESULTS.TOTAL_DEAD),
          integerField("totalExisting", OBSERVATION_PLOT_RESULTS.TOTAL_EXISTING),
          integerField("totalLive", OBSERVATION_PLOT_RESULTS.TOTAL_LIVE),
          bigDecimalField("treesPerHectare", OBSERVATION_PLOT_RESULTS.TREES_PER_HECTARE),
      )

  override val defaultOrderFields: List<OrderField<*>>
    get() =
        listOf(
            OBSERVATION_PLOT_RESULTS.OBSERVATION_ID,
            OBSERVATION_PLOT_RESULTS.MONITORING_PLOT_ID,
        )

  override val visibilitySublistName: String
    get() = "observation"
}
