package com.terraformation.backend.search.table

import com.terraformation.backend.db.default_schema.tables.references.SPECIES
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_DETAILS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_QUADRAT_SPECIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_SPECIES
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
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType

class ObservationBiomassSpeciesTable(private val tables: SearchTables) : SearchTable() {
  override val primaryKey: TableField<out Record, out Any?>
    get() = OBSERVATION_BIOMASS_SPECIES.ID

  override val sublists: List<SublistField> by lazy {
    with(tables) {
      listOf(
          // This sublist is only valid for single-plot observations, e.g., ad-hoc ones.
          monitoringPlots.asSingleValueSublist("monitoringPlot") { thisTable, otherTable ->
            DSL.exists(
                DSL.selectOne()
                    .from(OBSERVATION_BIOMASS_DETAILS)
                    .where(
                        OBSERVATION_BIOMASS_DETAILS.OBSERVATION_ID.eq(
                            thisTable.column(OBSERVATION_BIOMASS_SPECIES.OBSERVATION_ID)
                        )
                    )
                    .and(
                        OBSERVATION_BIOMASS_DETAILS.MONITORING_PLOT_ID.eq(
                            otherTable.column(MONITORING_PLOTS.ID)
                        )
                    )
            )
          },
          observations.asSingleValueSublist(
              "observation",
              OBSERVATION_BIOMASS_SPECIES.OBSERVATION_ID,
              OBSERVATIONS.ID,
          ),
          observationBiomassQuadratSpecies.asMultiValueSublist(
              "quadratSpecies",
              OBSERVATION_BIOMASS_SPECIES.ID,
              OBSERVATION_BIOMASS_QUADRAT_SPECIES.BIOMASS_SPECIES_ID,
          ),
          species.asSingleValueSublist(
              "species",
              OBSERVATION_BIOMASS_SPECIES.SPECIES_ID,
              SPECIES.ID,
          ),
      )
    }
  }

  override val fields: List<SearchField> =
      listOf(
          booleanField("isInvasive", OBSERVATION_BIOMASS_SPECIES.IS_INVASIVE),
          booleanField("isThreatened", OBSERVATION_BIOMASS_SPECIES.IS_THREATENED),
          // Emulate the web app's coalescing of observation-level and org-level species names.
          textField("name") { table ->
            DSL.coalesce(
                    table.column(OBSERVATION_BIOMASS_SPECIES.SCIENTIFIC_NAME),
                    DSL.select(SPECIES.SCIENTIFIC_NAME)
                        .from(SPECIES)
                        .where(SPECIES.ID.eq(table.column(OBSERVATION_BIOMASS_SPECIES.SPECIES_ID))),
                )
                .cast(SQLDataType.VARCHAR)
          },
          textField("scientificName", OBSERVATION_BIOMASS_SPECIES.SCIENTIFIC_NAME),
      )

  override val visibilitySublistName: String
    get() = "observation"

  override fun conditionForVisibility(table: Table<*>): Condition =
      table
          .column(OBSERVATION_BIOMASS_SPECIES.OBSERVATION_ID)
          .hasModule(ObservationModule.TreeMeasurements)
}
