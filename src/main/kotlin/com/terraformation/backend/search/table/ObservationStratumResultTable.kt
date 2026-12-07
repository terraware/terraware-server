package com.terraformation.backend.search.table

import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_STRATUM_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_SUBSTRATUM_RESULTS
import com.terraformation.backend.db.tracking.tables.references.STRATA
import com.terraformation.backend.db.tracking.tables.references.STRATUM_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATUM_HISTORIES
import com.terraformation.backend.search.SearchTable
import com.terraformation.backend.search.SublistField
import com.terraformation.backend.search.field.SearchField
import com.terraformation.backend.search.field.column
import org.jooq.OrderField
import org.jooq.Record
import org.jooq.TableField
import org.jooq.impl.DSL

class ObservationStratumResultTable(private val tables: SearchTables) : SearchTable() {
  override val primaryKey: TableField<out Record, out Any?>
    get() = OBSERVATION_STRATUM_RESULTS.OBSERVATION_STRATUM_HISTORY_ID

  override val sublists: List<SublistField> by lazy {
    with(tables) {
      listOf(
          observations.asSingleValueSublist(
              "observation",
              OBSERVATION_STRATUM_RESULTS.OBSERVATION_ID,
              OBSERVATIONS.ID,
          ),
          strata.asSingleValueSublist(
              "stratum",
              OBSERVATION_STRATUM_RESULTS.STRATUM_ID,
              STRATA.ID,
          ),
          stratumHistories.asSingleValueSublist(
              "stratumHistory",
              OBSERVATION_STRATUM_RESULTS.STRATUM_HISTORY_ID,
              STRATUM_HISTORIES.ID,
          ),
          observationSubstratumResult.asMultiValueSublist("substratumResults") {
              thisTable,
              otherTable ->
            thisTable
                .column(OBSERVATION_STRATUM_RESULTS.OBSERVATION_ID)
                .eq(otherTable.column(OBSERVATION_SUBSTRATUM_RESULTS.OBSERVATION_ID))
                .and(
                    DSL.exists(
                        DSL.selectOne()
                            .from(SUBSTRATUM_HISTORIES)
                            .where(
                                SUBSTRATUM_HISTORIES.ID.eq(
                                    otherTable.column(
                                        OBSERVATION_SUBSTRATUM_RESULTS.SUBSTRATUM_HISTORY_ID,
                                    ),
                                ),
                            )
                            .and(
                                SUBSTRATUM_HISTORIES.STRATUM_HISTORY_ID.eq(
                                    thisTable.column(
                                        OBSERVATION_STRATUM_RESULTS.STRATUM_HISTORY_ID,
                                    ),
                                ),
                            ),
                    ),
                )
          },
      )
    }
  }

  override val fields: List<SearchField> =
      listOf(
          bigDecimalField("maxTreeDbhCm", OBSERVATION_STRATUM_RESULTS.MAX_TREE_DBH_CM),
          bigDecimalField("maxTreeHeightM", OBSERVATION_STRATUM_RESULTS.MAX_TREE_HEIGHT_M),
          bigDecimalField(
              "meanHerbaceousCoverPercent",
              OBSERVATION_STRATUM_RESULTS.MEAN_HERBACEOUS_COVER_PERCENT,
          ),
          bigDecimalField("meanTreeDbhCm", OBSERVATION_STRATUM_RESULTS.MEAN_TREE_DBH_CM),
          bigDecimalField("meanTreeHeightM", OBSERVATION_STRATUM_RESULTS.MEAN_TREE_HEIGHT_M),
          bigDecimalField("minTreeDbhCm", OBSERVATION_STRATUM_RESULTS.MIN_TREE_DBH_CM),
          bigDecimalField("minTreeHeightM", OBSERVATION_STRATUM_RESULTS.MIN_TREE_HEIGHT_M),
          integerField("numLargeTrees", OBSERVATION_STRATUM_RESULTS.NUM_LARGE_TREES),
          integerField("numPlotsObserved", OBSERVATION_STRATUM_RESULTS.NUM_PLOTS_OBSERVED),
          integerField("numShrubSpecies", OBSERVATION_STRATUM_RESULTS.NUM_SHRUB_SPECIES),
          integerField("numShrubs", OBSERVATION_STRATUM_RESULTS.NUM_SHRUBS),
          integerField("numTreeSpecies", OBSERVATION_STRATUM_RESULTS.NUM_TREE_SPECIES),
          integerField("numTrees", OBSERVATION_STRATUM_RESULTS.NUM_TREES),
          integerField("observedDensity", OBSERVATION_STRATUM_RESULTS.OBSERVED_DENSITY),
          integerField("permanentLive", OBSERVATION_STRATUM_RESULTS.PERMANENT_LIVE),
          integerField("plantDensity", OBSERVATION_STRATUM_RESULTS.PLANT_DENSITY),
          integerField("plantDensityStdDev", OBSERVATION_STRATUM_RESULTS.PLANT_DENSITY_STD_DEV),
          bigDecimalField("shrubsPerHectare", OBSERVATION_STRATUM_RESULTS.SHRUBS_PER_HECTARE),
          integerField("survivalRate", OBSERVATION_STRATUM_RESULTS.SURVIVAL_RATE),
          integerField("survivalRateStdDev", OBSERVATION_STRATUM_RESULTS.SURVIVAL_RATE_STD_DEV),
          integerField("totalDead", OBSERVATION_STRATUM_RESULTS.TOTAL_DEAD),
          integerField("totalExisting", OBSERVATION_STRATUM_RESULTS.TOTAL_EXISTING),
          integerField("totalLive", OBSERVATION_STRATUM_RESULTS.TOTAL_LIVE),
          bigDecimalField("treesPerHectare", OBSERVATION_STRATUM_RESULTS.TREES_PER_HECTARE),
      )

  override val defaultOrderFields: List<OrderField<*>>
    get() =
        listOf(
            OBSERVATION_STRATUM_RESULTS.OBSERVATION_ID,
            OBSERVATION_STRATUM_RESULTS.STRATUM_HISTORY_ID,
        )

  override val visibilitySublistName: String
    get() = "observation"
}
