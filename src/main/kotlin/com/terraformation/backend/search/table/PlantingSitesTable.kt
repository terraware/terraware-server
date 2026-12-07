package com.terraformation.backend.search.table

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.db.default_schema.tables.references.COUNTRIES
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATIONS
import com.terraformation.backend.db.default_schema.tables.references.PROJECTS
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.tables.references.DELIVERIES
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_DATE_REQUESTS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SEASONS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITE_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITE_POPULATIONS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITE_SPECIES_TARGETS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITE_SUMMARIES
import com.terraformation.backend.db.tracking.tables.references.SCHEDULED_PLANTING_DATES
import com.terraformation.backend.db.tracking.tables.references.STRATA
import com.terraformation.backend.search.SearchTable
import com.terraformation.backend.search.SublistField
import com.terraformation.backend.search.field.SearchField
import com.terraformation.backend.search.field.column
import org.jooq.Condition
import org.jooq.OrderField
import org.jooq.Record
import org.jooq.Table
import org.jooq.TableField
import org.jooq.impl.DSL

class PlantingSitesTable(tables: SearchTables) : SearchTable() {
  override val primaryKey: TableField<out Record, out Any?>
    get() = PLANTING_SITE_SUMMARIES.ID

  override val sublists: List<SublistField> by lazy {
    with(tables) {
      listOf(
          countries.asSingleValueSublist(
              "country",
              PLANTING_SITE_SUMMARIES.COUNTRY_CODE,
              COUNTRIES.CODE,
          ),
          deliveries.asMultiValueSublist(
              "deliveries",
              PLANTING_SITE_SUMMARIES.ID,
              DELIVERIES.PLANTING_SITE_ID,
          ),
          monitoringPlots.asMultiValueSublist("exteriorPlots") { thisTable, otherTable ->
            thisTable
                .column(PLANTING_SITE_SUMMARIES.ID)
                .eq(otherTable.column(MONITORING_PLOTS.PLANTING_SITE_ID))
                .and(
                    otherTable
                        .column(MONITORING_PLOTS.SUBSTRATUM_ID)
                        .isNull
                        .or(otherTable.column(MONITORING_PLOTS.IS_AD_HOC).isTrue),
                )
          },
          plantingSiteHistories.asMultiValueSublist(
              "histories",
              PLANTING_SITE_SUMMARIES.ID,
              PLANTING_SITE_HISTORIES.PLANTING_SITE_ID,
          ),
          monitoringPlots.asMultiValueSublist("monitoringPlots") { thisTable, otherTable ->
            thisTable
                .column(PLANTING_SITE_SUMMARIES.ID)
                .eq(otherTable.column(MONITORING_PLOTS.PLANTING_SITE_ID))
                .and(otherTable.column(MONITORING_PLOTS.SUBSTRATUM_ID).isNotNull)
                .and(otherTable.column(MONITORING_PLOTS.IS_AD_HOC).isFalse)
          },
          observations.asMultiValueSublist(
              "observations",
              PLANTING_SITE_SUMMARIES.ID,
              OBSERVATIONS.PLANTING_SITE_ID,
          ),
          organizations.asSingleValueSublist(
              "organization",
              PLANTING_SITE_SUMMARIES.ORGANIZATION_ID,
              ORGANIZATIONS.ID,
          ),
          plantingDateRequests.asMultiValueSublist("plantingDateRequests") { thisTable, otherTable
            ->
            DSL.exists(
                DSL.selectOne()
                    .from(SCHEDULED_PLANTING_DATES)
                    .join(PLANTING_SEASONS)
                    .on(SCHEDULED_PLANTING_DATES.PLANTING_SEASON_ID.eq(PLANTING_SEASONS.ID))
                    .where(
                        SCHEDULED_PLANTING_DATES.ID.eq(
                            otherTable.column(PLANTING_DATE_REQUESTS.SCHEDULED_PLANTING_DATE_ID),
                        ),
                    )
                    .and(
                        PLANTING_SEASONS.PLANTING_SITE_ID.eq(
                            thisTable.column(PLANTING_SITE_SUMMARIES.ID),
                        ),
                    ),
            )
          },
          plantingSeasons.asMultiValueSublist(
              "plantingSeasons",
              PLANTING_SITE_SUMMARIES.ID,
              PLANTING_SEASONS.PLANTING_SITE_ID,
          ),
          plantingSitePopulations.asMultiValueSublist(
              "populations",
              PLANTING_SITE_SUMMARIES.ID,
              PLANTING_SITE_POPULATIONS.PLANTING_SITE_ID,
          ),
          projects.asSingleValueSublist(
              "project",
              PLANTING_SITE_SUMMARIES.PROJECT_ID,
              PROJECTS.ID,
          ),
          strata.asMultiValueSublist(
              "plantingZones",
              PLANTING_SITE_SUMMARIES.ID,
              STRATA.PLANTING_SITE_ID,
          ),
          plantingSiteSpeciesTargets.asMultiValueSublist(
              "speciesTargets",
              PLANTING_SITE_SUMMARIES.ID,
              PLANTING_SITE_SPECIES_TARGETS.PLANTING_SITE_ID,
          ),
          strata.asMultiValueSublist(
              "strata",
              PLANTING_SITE_SUMMARIES.ID,
              STRATA.PLANTING_SITE_ID,
          ),
      )
    }
  }

  override val fields: List<SearchField> =
      listOf(
          geometryField("boundary", PLANTING_SITE_SUMMARIES.BOUNDARY),
          timestampField("createdTime", PLANTING_SITE_SUMMARIES.CREATED_TIME),
          textField("description", PLANTING_SITE_SUMMARIES.DESCRIPTION),
          geometryField("exclusion", PLANTING_SITE_SUMMARIES.EXCLUSION),
          idWrapperField("id", PLANTING_SITE_SUMMARIES.ID) { PlantingSiteId(it) },
          timestampField("modifiedTime", PLANTING_SITE_SUMMARIES.MODIFIED_TIME),
          textField("name", PLANTING_SITE_SUMMARIES.NAME),
          longField("numStrata", PLANTING_SITE_SUMMARIES.NUM_STRATA),
          longField("numSubstrata", PLANTING_SITE_SUMMARIES.NUM_SUBSTRATA),
          zoneIdField("timeZone", PLANTING_SITE_SUMMARIES.TIME_ZONE),
          bigDecimalField("totalPlants") { table ->
            DSL.field(
                DSL.select(DSL.sum(PLANTING_SITE_POPULATIONS.TOTAL_PLANTS))
                    .from(PLANTING_SITE_POPULATIONS)
                    .where(
                        PLANTING_SITE_POPULATIONS.PLANTING_SITE_ID.eq(
                            table.column(PLANTING_SITE_SUMMARIES.ID),
                        ),
                    ),
            )
          },
      )

  override fun conditionForVisibility(table: Table<*>): Condition {
    return table
        .column(PLANTING_SITE_SUMMARIES.ORGANIZATION_ID)
        .`in`(currentUser().organizationRoles.keys)
  }

  override val defaultOrderFields: List<OrderField<*>>
    get() = listOf(PLANTING_SITE_SUMMARIES.ID)
}
