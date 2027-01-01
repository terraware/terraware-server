package com.terraformation.backend.search.table

import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOT_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_DETAILS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_QUADRAT_SPECIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOT_CONDITIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOT_RESULTS
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.search.SearchTable
import com.terraformation.backend.search.SublistField
import com.terraformation.backend.search.field.SearchField
import com.terraformation.backend.search.field.column
import com.terraformation.backend.search.field.columnsEqual
import org.jooq.OrderField
import org.jooq.Record
import org.jooq.TableField

class ObservationPlotsTable(private val tables: SearchTables) : SearchTable() {
  override val primaryKey: TableField<out Record, out Any?>
    get() = OBSERVATION_PLOTS.OBSERVATION_PLOT_ID

  override val sublists: List<SublistField> by lazy {
    with(tables) {
      listOf(
          observationBiomassDetails.asSingleValueSublist(
              "biomassDetails",
              OBSERVATION_PLOTS.OBSERVATION_PLOT_ID,
              OBSERVATION_BIOMASS_DETAILS.OBSERVATION_PLOT_ID,
          ),
          observationPlotConditions.asMultiValueSublist(
              "conditions",
              OBSERVATION_PLOTS.OBSERVATION_PLOT_ID,
              OBSERVATION_PLOT_CONDITIONS.OBSERVATION_PLOT_ID,
          ),
          monitoringPlots.asSingleValueSublist(
              "monitoringPlot",
              OBSERVATION_PLOTS.MONITORING_PLOT_ID,
              MONITORING_PLOTS.ID,
          ),
          monitoringPlotHistories.asSingleValueSublist(
              "monitoringPlotHistory",
              OBSERVATION_PLOTS.MONITORING_PLOT_HISTORY_ID,
              MONITORING_PLOT_HISTORIES.ID,
          ),
          observations.asSingleValueSublist(
              "observation",
              OBSERVATION_PLOTS.OBSERVATION_ID,
              OBSERVATIONS.ID,
          ),
          observationPlotResult.asSingleValueSublist("plotResults") { thisTable, otherTable ->
            thisTable
                .column(OBSERVATION_PLOTS.OBSERVATION_ID)
                .eq(otherTable.column(OBSERVATION_PLOT_RESULTS.OBSERVATION_ID))
                .and(
                    thisTable
                        .column(OBSERVATION_PLOTS.MONITORING_PLOT_ID)
                        .eq(otherTable.column(OBSERVATION_PLOT_RESULTS.MONITORING_PLOT_ID))
                )
          },
          observationBiomassQuadratSpecies.asMultiValueSublist(
              "quadratSpecies",
              OBSERVATION_PLOTS.OBSERVATION_PLOT_ID,
              OBSERVATION_BIOMASS_QUADRAT_SPECIES.OBSERVATION_PLOT_ID,
          ),
          // Filters on sublist fields join directly without applying child visibility conditions.
          recordedTrees.asMultiValueSublist("recordedTrees") { plots, trees ->
            columnsEqual(
                    plots,
                    OBSERVATION_PLOTS.OBSERVATION_PLOT_ID,
                    trees,
                    RECORDED_TREES.OBSERVATION_PLOT_ID,
                )
                .and(trees.column(RECORDED_TREES.TREE_GROWTH_FORM_ID).isNotNull)
          },
      )
    }
  }

  override val fields: List<SearchField> =
      listOf(
          timestampField("claimedTime", OBSERVATION_PLOTS.CLAIMED_TIME),
          timestampField("completedTime", OBSERVATION_PLOTS.COMPLETED_TIME),
          textField("description", OBSERVATION_PLOTS.DESCRIPTION),
          booleanField("isPermanent", OBSERVATION_PLOTS.IS_PERMANENT),
          textField("notes", OBSERVATION_PLOTS.NOTES),
          textField("soilAssessment", OBSERVATION_PLOTS.SOIL_ASSESSMENT),
          enumField("soilType", OBSERVATION_PLOTS.SOIL_TYPE_ID),
      )

  override val defaultOrderFields: List<OrderField<*>>
    get() = listOf(OBSERVATION_PLOTS.OBSERVATION_ID, OBSERVATION_PLOTS.MONITORING_PLOT_ID)

  override val visibilitySublistName: String
    get() = "observation"
}
