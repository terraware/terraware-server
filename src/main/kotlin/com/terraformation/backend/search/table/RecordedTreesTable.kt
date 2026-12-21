package com.terraformation.backend.search.table

import com.terraformation.backend.db.tracking.RecordedTreeId
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_SPECIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.search.SearchTable
import com.terraformation.backend.search.SublistField
import com.terraformation.backend.search.field.SearchField
import com.terraformation.backend.search.field.column
import com.terraformation.backend.tracking.db.hasModule
import com.terraformation.backend.tracking.model.ObservationModule
import org.jooq.Condition
import org.jooq.Record
import org.jooq.Table
import org.jooq.TableField

class RecordedTreesTable(private val tables: SearchTables) : SearchTable() {
  override val primaryKey: TableField<out Record, out Any?>
    get() = RECORDED_TREES.ID

  override val sublists: List<SublistField> by lazy {
    with(tables) {
      listOf(
          observationBiomassSpecies.asSingleValueSublist(
              "biomassSpecies",
              RECORDED_TREES.BIOMASS_SPECIES_ID,
              OBSERVATION_BIOMASS_SPECIES.ID,
          ),
          monitoringPlots.asSingleValueSublist(
              "monitoringPlot",
              RECORDED_TREES.MONITORING_PLOT_ID,
              MONITORING_PLOTS.ID,
          ),
          observationPlots.asSingleValueSublist(
              "observationPlot",
              RECORDED_TREES.OBSERVATION_PLOT_ID,
              OBSERVATION_PLOTS.OBSERVATION_PLOT_ID,
          ),
          observations.asSingleValueSublist(
              "observation",
              RECORDED_TREES.OBSERVATION_ID,
              OBSERVATIONS.ID,
          ),
      )
    }
  }

  override val fields: List<SearchField> =
      listOf(
          bigDecimalField("boleHeight", RECORDED_TREES.BOLE_HEIGHT_M),
          textField("description", RECORDED_TREES.DESCRIPTION),
          bigDecimalField("diameterAtBreastHeight", RECORDED_TREES.DIAMETER_AT_BREAST_HEIGHT_CM),
          enumField("growthForm", RECORDED_TREES.TREE_GROWTH_FORM_ID),
          bigDecimalField("height", RECORDED_TREES.HEIGHT_M),
          idWrapperField("id", RECORDED_TREES.ID) { RecordedTreeId(it) },
          booleanField("isDead", RECORDED_TREES.IS_DEAD),
          enumField("plantOrigin", RECORDED_TREES.PLANT_ORIGIN_ID),
          bigDecimalField("pointOfMeasurement", RECORDED_TREES.POINT_OF_MEASUREMENT_M),
          integerField("shrubDiameter", RECORDED_TREES.SHRUB_DIAMETER_CM),
          integerField("stemNumber", RECORDED_TREES.STEM_NUMBER),
          integerField("treeCrownDiameter", RECORDED_TREES.TREE_CROWN_DIAMETER_CM),
          integerField("treeNumber", RECORDED_TREES.TREE_NUMBER),
          integerField("trunkNumber", RECORDED_TREES.STEM_NUMBER),
      )

  override val visibilitySublistName: String
    get() = "observation"

  override fun conditionForVisibility(table: Table<*>): Condition =
      table.column(RECORDED_TREES.OBSERVATION_ID).hasModule(ObservationModule.TreeMeasurements)
}
