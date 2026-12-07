package com.terraformation.backend.tracking.db

import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.default_schema.tables.references.SPECIES
import com.terraformation.backend.db.rounded
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationPlotStatus
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.db.tracking.tables.StratumHistories
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOT_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_DETAILS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_SPECIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOT_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_SITE_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_STRATUM_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_SUBSTRATUM_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_PLOT_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_SITE_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_STRATUM_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_SUBSTRATUM_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.db.tracking.tables.references.STRATUM_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATUM_HISTORIES
import com.terraformation.backend.tracking.util.ObservationResultsPlotRow
import com.terraformation.backend.tracking.util.ObservationResultsScope
import com.terraformation.backend.tracking.util.ObservationResultsSite
import com.terraformation.backend.tracking.util.ObservationResultsStratum
import com.terraformation.backend.tracking.util.ObservationResultsSubstratum
import com.terraformation.backend.tracking.util.ObservationSpeciesPlotRow
import com.terraformation.backend.tracking.util.ObservationSpeciesScope
import com.terraformation.backend.tracking.util.ObservationSpeciesSite
import com.terraformation.backend.tracking.util.ObservationSpeciesStratum
import com.terraformation.backend.tracking.util.ObservationSpeciesSubstratum
import com.terraformation.backend.util.SQUARE_METERS_PER_HECTARE
import jakarta.inject.Named
import java.math.BigDecimal
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Record
import org.jooq.Table
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType

/**
 * Recalculates observation results that have been flagged for recalculation, along with the species
 * totals they're derived from.
 */
@Named
class ObservationRecalculationStore(private val dslContext: DSLContext) {
  /**
   * Recalculates a planting site's observation results rows that are flagged for recalculation,
   * along with the species totals rows for the same observations and scopes. Plot-level species
   * totals are the source of truth for plant monitoring. Scheduled biomass plot totals are rebuilt
   * from recorded trees before aggregation.
   *
   * Works one level at a time, from plots up to the planting site, so each level only reads levels
   * that have already been recalculated. Each step is a single statement covering every flagged row
   * at that level. Does not clear the flags.
   *
   * Does not lock anything; the caller is responsible for serializing recalculations of a planting
   * site.
   */
  fun recalculateFlaggedResults(plantingSiteId: PlantingSiteId) {
    requirePermissions { updatePlantingSite(plantingSiteId) }

    rebuildFlaggedBiomassPlotSpeciesTotals(plantingSiteId)
    recalculateFlaggedPlotResults(plantingSiteId)
    recalculateFlaggedSubstratumResults(plantingSiteId)
    recalculateFlaggedStratumResults(plantingSiteId)
    recalculateFlaggedSiteResults(plantingSiteId)
  }

  private fun rebuildFlaggedBiomassPlotSpeciesTotals(plantingSiteId: PlantingSiteId) {
    val flaggedPlots =
        OBSERVATION_PLOT_RESULTS.join(OBSERVATION_PLOTS)
            .on(
                OBSERVATION_PLOTS.OBSERVATION_ID.eq(OBSERVATION_PLOT_RESULTS.OBSERVATION_ID),
                OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(
                    OBSERVATION_PLOT_RESULTS.MONITORING_PLOT_ID,
                ),
            )
    val flaggedCondition =
        DSL.and(
            OBSERVATION_PLOT_RESULTS.NEEDS_RECALCULATION.isTrue,
            siteObservationCondition(OBSERVATION_PLOT_RESULTS.OBSERVATION_ID, plantingSiteId),
            DSL.exists(
                DSL.selectOne()
                    .from(OBSERVATIONS)
                    .where(OBSERVATIONS.ID.eq(OBSERVATION_PLOT_RESULTS.OBSERVATION_ID))
                    .and(OBSERVATIONS.OBSERVATION_TYPE_ID.eq(ObservationType.BiomassMeasurements))
                    .and(OBSERVATIONS.IS_AD_HOC.isFalse),
            ),
        )

    with(OBSERVED_PLOT_SPECIES_TOTALS) {
      dslContext
          .deleteFrom(this)
          .whereExists(
              DSL.selectOne()
                  .from(flaggedPlots)
                  .where(flaggedCondition)
                  .and(OBSERVATION_PLOT_RESULTS.OBSERVATION_ID.eq(OBSERVATION_ID))
                  .and(OBSERVATION_PLOT_RESULTS.MONITORING_PLOT_ID.eq(MONITORING_PLOT_ID)),
          )
          .execute()

      // Count each tree once rather than once per trunk. A tree is live if at least one of its
      // trunks is live, and dead only if all of its trunks are dead.
      val trees =
          DSL.select(
                  RECORDED_TREES.OBSERVATION_ID,
                  RECORDED_TREES.MONITORING_PLOT_ID,
                  RECORDED_TREES.BIOMASS_SPECIES_ID,
                  RECORDED_TREES.TREE_NUMBER,
                  DSL.boolOr(RECORDED_TREES.IS_DEAD.isFalse).`as`("is_live"),
              )
              .from(RECORDED_TREES)
              .whereExists(
                  DSL.selectOne()
                      .from(OBSERVATION_PLOT_RESULTS)
                      .where(
                          OBSERVATION_PLOT_RESULTS.OBSERVATION_ID.eq(RECORDED_TREES.OBSERVATION_ID),
                      )
                      .and(
                          OBSERVATION_PLOT_RESULTS.MONITORING_PLOT_ID.eq(
                              RECORDED_TREES.MONITORING_PLOT_ID,
                          ),
                      )
                      .and(flaggedCondition),
              )
              .groupBy(
                  RECORDED_TREES.OBSERVATION_ID,
                  RECORDED_TREES.MONITORING_PLOT_ID,
                  RECORDED_TREES.BIOMASS_SPECIES_ID,
                  RECORDED_TREES.TREE_NUMBER,
              )
              .asTable("trees")
      val treesIsLive = trees.field("is_live", Boolean::class.java)!!
      val liveCount = DSL.count().filterWhere(treesIsLive.isTrue)
      val deadCount = DSL.count().filterWhere(treesIsLive.isFalse)
      dslContext
          .insertInto(this)
          .columns(
              OBSERVATION_ID,
              MONITORING_PLOT_ID,
              MONITORING_PLOT_HISTORY_ID,
              BIOMASS_SPECIES_ID,
              CERTAINTY_ID,
              SPECIES_ID,
              SPECIES_NAME,
              TOTAL_LIVE,
              TOTAL_DEAD,
              TOTAL_EXISTING,
              PERMANENT_LIVE,
          )
          .select(
              DSL.select(
                      OBSERVATION_PLOTS.OBSERVATION_ID,
                      OBSERVATION_PLOTS.MONITORING_PLOT_ID,
                      OBSERVATION_PLOTS.MONITORING_PLOT_HISTORY_ID,
                      OBSERVATION_BIOMASS_SPECIES.ID,
                      DSL.`when`(
                              OBSERVATION_BIOMASS_SPECIES.SPECIES_ID.isNotNull,
                              RecordedSpeciesCertainty.Known,
                          )
                          .else_(RecordedSpeciesCertainty.Other),
                      OBSERVATION_BIOMASS_SPECIES.SPECIES_ID,
                      DSL.`when`(
                          OBSERVATION_BIOMASS_SPECIES.SPECIES_ID.isNull,
                          OBSERVATION_BIOMASS_SPECIES.SCIENTIFIC_NAME,
                      ),
                      liveCount,
                      deadCount,
                      DSL.inline(0),
                      DSL.`when`(OBSERVATION_PLOTS.IS_PERMANENT.isTrue, liveCount)
                          .else_(DSL.inline(0)),
                  )
                  .from(flaggedPlots)
                  .join(trees)
                  .on(
                      trees
                          .field(RECORDED_TREES.OBSERVATION_ID)!!
                          .eq(OBSERVATION_PLOTS.OBSERVATION_ID),
                      trees
                          .field(RECORDED_TREES.MONITORING_PLOT_ID)!!
                          .eq(OBSERVATION_PLOTS.MONITORING_PLOT_ID),
                  )
                  .join(OBSERVATION_BIOMASS_SPECIES)
                  .on(
                      OBSERVATION_BIOMASS_SPECIES.OBSERVATION_ID.eq(
                          trees.field(RECORDED_TREES.OBSERVATION_ID),
                      ),
                      OBSERVATION_BIOMASS_SPECIES.ID.eq(
                          trees.field(RECORDED_TREES.BIOMASS_SPECIES_ID),
                      ),
                  )
                  .where(flaggedCondition)
                  .and(OBSERVATION_PLOTS.STATUS_ID.eq(ObservationPlotStatus.Completed))
                  .groupBy(
                      OBSERVATION_PLOTS.OBSERVATION_ID,
                      OBSERVATION_PLOTS.MONITORING_PLOT_ID,
                      OBSERVATION_PLOTS.MONITORING_PLOT_HISTORY_ID,
                      OBSERVATION_PLOTS.IS_PERMANENT,
                      OBSERVATION_BIOMASS_SPECIES.ID,
                      OBSERVATION_BIOMASS_SPECIES.SPECIES_ID,
                      OBSERVATION_BIOMASS_SPECIES.SCIENTIFIC_NAME,
                  ),
          )
          .execute()
    }
  }

  private fun recalculateFlaggedPlotResults(plantingSiteId: PlantingSiteId) {
    val flaggedPlotSpecies =
        DSL.exists(
            DSL.selectOne()
                .from(OBSERVATION_PLOT_RESULTS)
                .where(
                    OBSERVATION_PLOT_RESULTS.OBSERVATION_ID.eq(
                        OBSERVED_PLOT_SPECIES_TOTALS.OBSERVATION_ID,
                    ),
                )
                .and(
                    OBSERVATION_PLOT_RESULTS.MONITORING_PLOT_ID.eq(
                        OBSERVED_PLOT_SPECIES_TOTALS.MONITORING_PLOT_ID,
                    ),
                )
                .and(OBSERVATION_PLOT_RESULTS.NEEDS_RECALCULATION.eq(true)),
        )

    with(OBSERVED_PLOT_SPECIES_TOTALS) {
      val terms = getSurvivalRateTerms(ObservationSpeciesPlotRow, OBSERVATION_ID, SPECIES_ID)

      dslContext
          .update(OBSERVED_PLOT_SPECIES_TOTALS)
          .set(
              SURVIVAL_RATE,
              getSurvivalRate(terms.numerator, terms.denominatorOrNull),
          )
          .where(flaggedPlotSpecies)
          .and(siteObservationCondition(OBSERVATION_ID, plantingSiteId))
          .and(plantMonitoringObservationCondition(OBSERVATION_ID))
          .execute()
    }

    with(OBSERVATION_PLOT_RESULTS) {
      val totals = OBSERVED_PLOT_SPECIES_TOTALS.`as`("plot_rollup")
      fun sumOfTotals(field: Field<Int?>): Field<Int> =
          DSL.field(
              DSL.select(rollup(field))
                  .from(totals)
                  .where(totals.OBSERVATION_ID.eq(OBSERVATION_ID))
                  .and(totals.MONITORING_PLOT_ID.eq(MONITORING_PLOT_ID)),
          )

      val plantDensity =
          DSL.field(
              DSL.select(
                      DSL.round(
                              sumOfTotals(totals.TOTAL_LIVE)
                                  .cast(SQLDataType.NUMERIC)
                                  .times(DSL.inline(SQUARE_METERS_PER_HECTARE))
                                  .div(
                                      MONITORING_PLOTS.SIZE_METERS.times(
                                              MONITORING_PLOTS.SIZE_METERS,
                                          )
                                          .cast(SQLDataType.NUMERIC),
                                  ),
                          )
                          .cast(SQLDataType.INTEGER),
                  )
                  .from(MONITORING_PLOTS)
                  .where(MONITORING_PLOTS.ID.eq(MONITORING_PLOT_ID)),
          )

      dslContext
          .update(OBSERVATION_PLOT_RESULTS)
          .set(TOTAL_LIVE, sumOfTotals(totals.TOTAL_LIVE))
          .set(TOTAL_DEAD, sumOfTotals(totals.TOTAL_DEAD))
          .set(TOTAL_EXISTING, sumOfTotals(totals.TOTAL_EXISTING))
          .set(PERMANENT_LIVE, sumOfTotals(totals.PERMANENT_LIVE))
          .set(PLANT_DENSITY, plantMonitoringValue(OBSERVATION_ID, plantDensity))
          .where(NEEDS_RECALCULATION.eq(true))
          .and(siteObservationCondition(OBSERVATION_ID, plantingSiteId))
          .execute()
    }

    val biomassStats =
        BiomassPlotStats(
            plantingSiteId,
            DSL.exists(
                DSL.selectOne()
                    .from(OBSERVATION_PLOT_RESULTS)
                    .where(
                        OBSERVATION_PLOT_RESULTS.OBSERVATION_ID.eq(
                            OBSERVATION_PLOTS.OBSERVATION_ID,
                        ),
                    )
                    .and(
                        OBSERVATION_PLOT_RESULTS.MONITORING_PLOT_ID.eq(
                            OBSERVATION_PLOTS.MONITORING_PLOT_ID,
                        ),
                    )
                    .and(OBSERVATION_PLOT_RESULTS.NEEDS_RECALCULATION.isTrue),
            ),
        )

    dslContext
        .update(OBSERVATION_PLOT_RESULTS)
        .set(OBSERVATION_PLOT_RESULTS.NUM_TREES, biomassStats.numTrees)
        .set(OBSERVATION_PLOT_RESULTS.NUM_SHRUBS, biomassStats.numShrubs)
        .set(OBSERVATION_PLOT_RESULTS.NUM_TREE_SPECIES, biomassStats.numTreeSpecies)
        .set(OBSERVATION_PLOT_RESULTS.NUM_SHRUB_SPECIES, biomassStats.numShrubSpecies)
        .set(OBSERVATION_PLOT_RESULTS.NUM_LARGE_TREES, biomassStats.numLargeTrees)
        .set(OBSERVATION_PLOT_RESULTS.TREES_PER_HECTARE, biomassStats.treesPerHectare.rounded(1))
        .set(OBSERVATION_PLOT_RESULTS.SHRUBS_PER_HECTARE, biomassStats.shrubsPerHectare.rounded(1))
        .set(OBSERVATION_PLOT_RESULTS.MIN_TREE_HEIGHT_M, biomassStats.minTreeHeightM.rounded(1))
        .set(OBSERVATION_PLOT_RESULTS.MAX_TREE_HEIGHT_M, biomassStats.maxTreeHeightM.rounded(1))
        .set(OBSERVATION_PLOT_RESULTS.MEAN_TREE_HEIGHT_M, biomassStats.meanTreeHeightM.rounded(1))
        .set(OBSERVATION_PLOT_RESULTS.MIN_TREE_DBH_CM, biomassStats.minTreeDbhCm.rounded(1))
        .set(OBSERVATION_PLOT_RESULTS.MAX_TREE_DBH_CM, biomassStats.maxTreeDbhCm.rounded(1))
        .set(OBSERVATION_PLOT_RESULTS.MEAN_TREE_DBH_CM, biomassStats.meanTreeDbhCm.rounded(1))
        .from(biomassStats.table)
        .where(biomassStats.observationId.eq(OBSERVATION_PLOT_RESULTS.OBSERVATION_ID))
        .and(biomassStats.monitoringPlotId.eq(OBSERVATION_PLOT_RESULTS.MONITORING_PLOT_ID))
        .and(OBSERVATION_PLOT_RESULTS.NEEDS_RECALCULATION.isTrue)
        .and(siteObservationCondition(OBSERVATION_PLOT_RESULTS.OBSERVATION_ID, plantingSiteId))
        .execute()

    recalculateFlaggedResultsRates(ObservationResultsPlotRow, plantingSiteId)
  }

  private fun recalculateFlaggedSubstratumResults(plantingSiteId: PlantingSiteId) {
    val speciesTotals = OBSERVED_SUBSTRATUM_SPECIES_TOTALS
    val flaggedSpecies =
        flaggedResultsCondition(
            OBSERVATION_SUBSTRATUM_RESULTS,
            speciesTotals.OBSERVATION_ID,
            OBSERVATION_SUBSTRATUM_RESULTS.SUBSTRATUM_HISTORY_ID.eq(
                speciesTotals.SUBSTRATUM_HISTORY_ID,
            ),
        )

    dslContext
        .deleteFrom(speciesTotals)
        .where(flaggedSpecies)
        .and(siteObservationCondition(speciesTotals.OBSERVATION_ID, plantingSiteId))
        .execute()

    insertPlotSpeciesRollup(
        plantingSiteId,
        speciesTotals,
        speciesTotals.SUBSTRATUM_ID,
        speciesTotals.SUBSTRATUM_HISTORY_ID,
        { plots -> plots.substratumId },
        { plots -> plots.substratumHistoryId },
        { plots ->
          flaggedResultsCondition(
              OBSERVATION_SUBSTRATUM_RESULTS,
              plots.observationId,
              OBSERVATION_SUBSTRATUM_RESULTS.SUBSTRATUM_HISTORY_ID.eq(plots.substratumHistoryId),
          )
        },
    )

    recalculateFlaggedSpeciesRates(
        ObservationSpeciesSubstratum(DSL.select(speciesTotals.SUBSTRATUM_HISTORY_ID)),
        flaggedSpecies,
        plantingSiteId,
        { plots -> plots.substratumHistoryId.eq(speciesTotals.SUBSTRATUM_HISTORY_ID) },
    )

    with(OBSERVATION_SUBSTRATUM_RESULTS) {
      val scope = ObservationResultsSubstratum(DSL.select(SUBSTRATUM_HISTORY_ID))
      val totals = OBSERVED_SUBSTRATUM_SPECIES_TOTALS.`as`("substratum_rollup")
      fun sumOfTotals(field: Field<Int?>): Field<Int> =
          DSL.field(
              DSL.select(rollup(field))
                  .from(totals)
                  .where(totals.OBSERVATION_ID.eq(OBSERVATION_ID))
                  .and(totals.SUBSTRATUM_HISTORY_ID.eq(SUBSTRATUM_HISTORY_ID)),
          )

      dslContext
          .update(OBSERVATION_SUBSTRATUM_RESULTS)
          .set(TOTAL_LIVE, sumOfTotals(totals.TOTAL_LIVE))
          .set(TOTAL_DEAD, sumOfTotals(totals.TOTAL_DEAD))
          .set(TOTAL_EXISTING, sumOfTotals(totals.TOTAL_EXISTING))
          .set(PERMANENT_LIVE, sumOfTotals(totals.PERMANENT_LIVE))
          .set(
              PLANT_DENSITY,
              plantMonitoringValue(OBSERVATION_ID, scope.latestPlantDensityField(OBSERVATION_ID)),
          )
          .set(
              PLANT_DENSITY_STD_DEV,
              plantMonitoringValue(
                  OBSERVATION_ID,
                  scope.latestPlantDensityStdDevField(OBSERVATION_ID),
              ),
          )
          .where(NEEDS_RECALCULATION.eq(true))
          .and(siteObservationCondition(OBSERVATION_ID, plantingSiteId))
          .and(nonAdHocObservationCondition(OBSERVATION_ID))
          .execute()

      recalculateFlaggedResultsRates(scope, plantingSiteId)
    }
  }

  private fun recalculateFlaggedStratumResults(plantingSiteId: PlantingSiteId) {
    val speciesTotals = OBSERVED_STRATUM_SPECIES_TOTALS
    val flaggedSpecies =
        flaggedResultsCondition(
            OBSERVATION_STRATUM_RESULTS,
            speciesTotals.OBSERVATION_ID,
            OBSERVATION_STRATUM_RESULTS.STRATUM_HISTORY_ID.eq(speciesTotals.STRATUM_HISTORY_ID),
        )

    dslContext
        .deleteFrom(speciesTotals)
        .where(flaggedSpecies)
        .and(siteObservationCondition(speciesTotals.OBSERVATION_ID, plantingSiteId))
        .execute()

    // Stratum species totals are only read alongside their stratum results, so rows for strata an
    // observation didn't observe are never used. Remove any left over from earlier calculations.
    dslContext
        .deleteFrom(speciesTotals)
        .where(flaggedResultsCondition(OBSERVATION_SITE_RESULTS, speciesTotals.OBSERVATION_ID))
        .and(siteObservationCondition(speciesTotals.OBSERVATION_ID, plantingSiteId))
        .andNotExists(
            DSL.selectOne()
                .from(OBSERVATION_STRATUM_RESULTS)
                .where(OBSERVATION_STRATUM_RESULTS.OBSERVATION_ID.eq(speciesTotals.OBSERVATION_ID))
                .and(
                    OBSERVATION_STRATUM_RESULTS.STRATUM_HISTORY_ID.eq(
                        speciesTotals.STRATUM_HISTORY_ID,
                    ),
                ),
        )
        .execute()

    insertPlotSpeciesRollup(
        plantingSiteId,
        speciesTotals,
        speciesTotals.STRATUM_ID,
        speciesTotals.STRATUM_HISTORY_ID,
        { plots -> plots.stratumId },
        { plots -> plots.stratumHistoryId },
        { plots ->
          flaggedResultsCondition(
              OBSERVATION_STRATUM_RESULTS,
              plots.observationId,
              OBSERVATION_STRATUM_RESULTS.STRATUM_HISTORY_ID.eq(plots.stratumHistoryId),
          )
        },
    )

    rollForwardPermanentLive(
        plantingSiteId,
        speciesTotals,
        speciesTotals.STRATUM_ID,
        speciesTotals.STRATUM_HISTORY_ID,
        { strata -> strata.STRATUM_ID },
        { strata -> strata.ID },
        { observationIdField, strata ->
          flaggedResultsCondition(
              OBSERVATION_STRATUM_RESULTS,
              observationIdField,
              OBSERVATION_STRATUM_RESULTS.STRATUM_HISTORY_ID.eq(strata.ID),
          )
        },
    )

    recalculateFlaggedSpeciesRates(
        ObservationSpeciesStratum(DSL.select(speciesTotals.STRATUM_HISTORY_ID)),
        flaggedSpecies,
        plantingSiteId,
        { plots -> plots.stratumHistoryId.eq(speciesTotals.STRATUM_HISTORY_ID) },
    )

    with(OBSERVATION_STRATUM_RESULTS) {
      val scope = ObservationResultsStratum(DSL.select(STRATUM_HISTORY_ID))
      val totals = OBSERVED_STRATUM_SPECIES_TOTALS.`as`("stratum_rollup")
      fun sumOfTotals(field: Field<Int?>): Field<Int> =
          DSL.field(
              DSL.select(rollup(field))
                  .from(totals)
                  .where(totals.OBSERVATION_ID.eq(OBSERVATION_ID))
                  .and(totals.STRATUM_HISTORY_ID.eq(STRATUM_HISTORY_ID)),
          )

      dslContext
          .update(OBSERVATION_STRATUM_RESULTS)
          .set(TOTAL_LIVE, sumOfTotals(totals.TOTAL_LIVE))
          .set(TOTAL_DEAD, sumOfTotals(totals.TOTAL_DEAD))
          .set(TOTAL_EXISTING, sumOfTotals(totals.TOTAL_EXISTING))
          .set(PERMANENT_LIVE, sumOfTotals(totals.PERMANENT_LIVE))
          .set(
              PLANT_DENSITY,
              plantMonitoringValue(OBSERVATION_ID, scope.latestPlantDensityField(OBSERVATION_ID)),
          )
          .set(
              PLANT_DENSITY_STD_DEV,
              plantMonitoringValue(
                  OBSERVATION_ID,
                  scope.latestPlantDensityStdDevField(OBSERVATION_ID),
              ),
          )
          .set(
              OBSERVED_DENSITY,
              plantMonitoringValue(OBSERVATION_ID, scope.observedPlantDensityField(OBSERVATION_ID)),
          )
          .where(NEEDS_RECALCULATION.eq(true))
          .and(siteObservationCondition(OBSERVATION_ID, plantingSiteId))
          .and(nonAdHocObservationCondition(OBSERVATION_ID))
          .execute()

      val biomassStats = BiomassStratumStats(plantingSiteId)
      fun <T : Any> stratumValue(value: Field<T?>): Field<T?> =
          DSL.`when`(observationEndedCondition(OBSERVATION_ID), value)

      dslContext
          .update(OBSERVATION_STRATUM_RESULTS)
          .set(NUM_PLOTS_OBSERVED, stratumValue(biomassStats.numPlotsObserved))
          .set(NUM_TREES, stratumValue(biomassStats.numTrees))
          .set(NUM_SHRUBS, stratumValue(biomassStats.numShrubs))
          .set(NUM_LARGE_TREES, stratumValue(biomassStats.numLargeTrees))
          .set(NUM_TREE_SPECIES, stratumValue(biomassStats.numTreeSpecies))
          .set(NUM_SHRUB_SPECIES, stratumValue(biomassStats.numShrubSpecies))
          .set(TREES_PER_HECTARE, stratumValue(biomassStats.treesPerHectare.rounded(1)))
          .set(SHRUBS_PER_HECTARE, stratumValue(biomassStats.shrubsPerHectare.rounded(1)))
          .set(MIN_TREE_HEIGHT_M, stratumValue(biomassStats.minTreeHeightM.rounded(1)))
          .set(MAX_TREE_HEIGHT_M, stratumValue(biomassStats.maxTreeHeightM.rounded(1)))
          .set(
              MEAN_TREE_HEIGHT_M,
              stratumValue(biomassStats.meanTreeHeightM.rounded(10).rounded(1)),
          )
          .set(MIN_TREE_DBH_CM, stratumValue(biomassStats.minTreeDbhCm.rounded(1)))
          .set(MAX_TREE_DBH_CM, stratumValue(biomassStats.maxTreeDbhCm.rounded(1)))
          .set(MEAN_TREE_DBH_CM, stratumValue(biomassStats.meanTreeDbhCm.rounded(10).rounded(1)))
          .set(
              MEAN_HERBACEOUS_COVER_PERCENT,
              stratumValue(biomassStats.meanHerbaceousCoverPercent.rounded(1)),
          )
          .from(biomassStats.table, biomassStats.speciesTable)
          .where(biomassStats.observationId.eq(OBSERVATION_ID))
          .and(biomassStats.stratumHistoryId.eq(STRATUM_HISTORY_ID))
          .and(biomassStats.speciesObservationId.eq(biomassStats.observationId))
          .and(biomassStats.speciesStratumHistoryId.eq(biomassStats.stratumHistoryId))
          .and(NEEDS_RECALCULATION.isTrue)
          .and(siteObservationCondition(OBSERVATION_ID, plantingSiteId))
          .and(nonAdHocObservationCondition(OBSERVATION_ID))
          .execute()

      recalculateFlaggedResultsRates(scope, plantingSiteId)
    }
  }

  private fun recalculateFlaggedSiteResults(plantingSiteId: PlantingSiteId) {
    val speciesTotals = OBSERVED_SITE_SPECIES_TOTALS
    val flaggedSpecies =
        flaggedResultsCondition(OBSERVATION_SITE_RESULTS, speciesTotals.OBSERVATION_ID)

    dslContext
        .deleteFrom(speciesTotals)
        .where(flaggedSpecies)
        .and(siteObservationCondition(speciesTotals.OBSERVATION_ID, plantingSiteId))
        .execute()

    insertPlotSpeciesRollup(
        plantingSiteId,
        speciesTotals,
        speciesTotals.PLANTING_SITE_ID,
        speciesTotals.PLANTING_SITE_HISTORY_ID,
        { plots -> plots.plantingSiteId },
        { plots -> plots.plantingSiteHistoryId },
        { plots -> flaggedResultsCondition(OBSERVATION_SITE_RESULTS, plots.observationId) },
    )

    rollForwardPermanentLive(
        plantingSiteId,
        speciesTotals,
        speciesTotals.PLANTING_SITE_ID,
        speciesTotals.PLANTING_SITE_HISTORY_ID,
        { _ -> OBSERVATIONS.PLANTING_SITE_ID },
        { _ -> OBSERVATIONS.PLANTING_SITE_HISTORY_ID },
        { observationIdField, _ ->
          flaggedResultsCondition(OBSERVATION_SITE_RESULTS, observationIdField)
        },
    )

    recalculateFlaggedSpeciesRates(
        ObservationSpeciesSite(
            DSL.select(speciesTotals.PLANTING_SITE_ID),
            DSL.select(speciesTotals.PLANTING_SITE_HISTORY_ID),
        ),
        flaggedSpecies,
        plantingSiteId,
        { _ -> DSL.trueCondition() },
    )

    with(OBSERVATION_SITE_RESULTS) {
      val scope =
          ObservationResultsSite(
              DSL.select(PLANTING_SITE_HISTORY_ID),
              DSL.select(PLANTING_SITE_ID),
          )
      val totals = OBSERVED_SITE_SPECIES_TOTALS.`as`("site_rollup")
      fun sumOfTotals(field: Field<Int?>): Field<Int> =
          DSL.field(
              DSL.select(rollup(field))
                  .from(totals)
                  .where(totals.OBSERVATION_ID.eq(OBSERVATION_ID))
                  .and(totals.PLANTING_SITE_ID.eq(PLANTING_SITE_ID)),
          )

      // Site density rolls each substratum's plots forward from its latest observation, including
      // plots whose history is from an older version of the site map.
      val densityPlots = OBSERVATION_PLOT_RESULTS.`as`("site_density_plots")
      val densityPlotHistories = MONITORING_PLOT_HISTORIES.`as`("site_density_mph")
      val densitySubstrata = SUBSTRATUM_HISTORIES.`as`("site_density_ssh")
      fun densityField(aggregate: (Field<Int?>) -> Field<*>): Field<Int?> =
          DSL.field(
              DSL.select(aggregate(densityPlots.PLANT_DENSITY).cast(SQLDataType.INTEGER))
                  .from(densityPlots)
                  .join(MONITORING_PLOTS)
                  .on(MONITORING_PLOTS.ID.eq(densityPlots.MONITORING_PLOT_ID))
                  .join(densityPlotHistories)
                  .on(densityPlotHistories.ID.eq(densityPlots.MONITORING_PLOT_HISTORY_ID))
                  .join(densitySubstrata)
                  .on(densitySubstrata.ID.eq(densityPlotHistories.SUBSTRATUM_HISTORY_ID))
                  .where(MONITORING_PLOTS.PLANTING_SITE_ID.eq(PLANTING_SITE_ID))
                  .and(
                      densityPlots.OBSERVATION_ID.eq(
                          latestObservationForSubstratumField(
                              OBSERVATION_ID,
                              densitySubstrata.SUBSTRATUM_ID,
                          ),
                      ),
                  ),
          )

      dslContext
          .update(OBSERVATION_SITE_RESULTS)
          .set(TOTAL_LIVE, sumOfTotals(totals.TOTAL_LIVE))
          .set(TOTAL_DEAD, sumOfTotals(totals.TOTAL_DEAD))
          .set(TOTAL_EXISTING, sumOfTotals(totals.TOTAL_EXISTING))
          .set(PERMANENT_LIVE, sumOfTotals(totals.PERMANENT_LIVE))
          .set(PLANT_DENSITY, plantMonitoringValue(OBSERVATION_ID, densityField { DSL.avg(it) }))
          .set(
              PLANT_DENSITY_STD_DEV,
              plantMonitoringValue(OBSERVATION_ID, densityField { DSL.stddevSamp(it) }),
          )
          .set(
              OBSERVED_DENSITY,
              plantMonitoringValue(OBSERVATION_ID, scope.observedPlantDensityField(OBSERVATION_ID)),
          )
          .where(NEEDS_RECALCULATION.eq(true))
          .and(siteObservationCondition(OBSERVATION_ID, plantingSiteId))
          .and(nonAdHocObservationCondition(OBSERVATION_ID))
          .execute()

      recalculateFlaggedResultsRates(scope, plantingSiteId)
    }
  }

  /**
   * The completed plots of a planting site's observations joined with their plot-level species
   * totals and the substratum, stratum, and site versions the plots belonged to at the time of the
   * observation.
   */
  private class CompletedPlotSpecies {
    val observationPlots = OBSERVATION_PLOTS.`as`("rollup_op")
    val plotSpecies = OBSERVED_PLOT_SPECIES_TOTALS.`as`("rollup_pst")
    val plotHistories = MONITORING_PLOT_HISTORIES.`as`("rollup_mph")
    val substratumHistories = SUBSTRATUM_HISTORIES.`as`("rollup_ssh")
    val stratumHistories = STRATUM_HISTORIES.`as`("rollup_sh")
    val observations = OBSERVATIONS.`as`("rollup_obs")

    val observationId = observationPlots.OBSERVATION_ID
    val substratumId = substratumHistories.SUBSTRATUM_ID
    val substratumHistoryId = substratumHistories.ID
    val stratumId = stratumHistories.STRATUM_ID
    val stratumHistoryId = stratumHistories.ID
    val plantingSiteId = observations.PLANTING_SITE_ID
    val plantingSiteHistoryId = observations.PLANTING_SITE_HISTORY_ID

    val table =
        plotSpecies
            .join(observationPlots)
            .on(
                observationPlots.OBSERVATION_ID.eq(plotSpecies.OBSERVATION_ID),
                observationPlots.MONITORING_PLOT_ID.eq(plotSpecies.MONITORING_PLOT_ID),
            )
            .join(observations)
            .on(observations.ID.eq(observationPlots.OBSERVATION_ID))
            .join(plotHistories)
            .on(plotHistories.ID.eq(observationPlots.MONITORING_PLOT_HISTORY_ID))
            .join(substratumHistories)
            .on(substratumHistories.ID.eq(plotHistories.SUBSTRATUM_HISTORY_ID))
            .join(stratumHistories)
            .on(stratumHistories.ID.eq(substratumHistories.STRATUM_HISTORY_ID))

    fun condition(plantingSiteId: PlantingSiteId): Condition =
        DSL.and(
            observations.PLANTING_SITE_ID.eq(plantingSiteId),
            observations.IS_AD_HOC.isFalse,
            observationPlots.STATUS_ID.eq(ObservationPlotStatus.Completed),
        )
  }

  /**
   * Unrounded per-plot biomass statistics computed from the recorded trees of a planting site's
   * completed biomass observation plots, keyed by observation and monitoring plot. Only live trees
   * count; a multi-trunk tree counts as one tree in the tree counts and per-hectare densities,
   * while height and diameter measurements use one value per live trunk.
   *
   * [plotCondition] restricts which observation plots appear in the table; callers pass a condition
   * on [OBSERVATION_PLOTS]. The same unrounded per-plot values feed the plot-level and
   * stratum-level results calculations.
   */
  private class BiomassPlotStats(
      plantingSiteId: PlantingSiteId,
      plotCondition: Condition,
  ) {
    private fun Field<Int>.perHectare(): Field<BigDecimal> =
        cast(SQLDataType.NUMERIC)
            .times(DSL.inline(SQUARE_METERS_PER_HECTARE.toBigDecimal()))
            .div(MONITORING_PLOTS.SIZE_METERS.times(MONITORING_PLOTS.SIZE_METERS))
            .cast(SQLDataType.NUMERIC)

    val table: Table<*> =
        DSL.select(
                OBSERVATION_PLOTS.OBSERVATION_ID,
                OBSERVATION_PLOTS.MONITORING_PLOT_ID,
                OBSERVATION_PLOTS.MONITORING_PLOT_HISTORY_ID,
                DSL.countDistinct(RECORDED_TREES.TREE_NUMBER)
                    .filterWhere(IS_LIVE_TREE_CONDITION)
                    .`as`("num_trees"),
                DSL.count().filterWhere(IS_LIVE_SHRUB_CONDITION).`as`("num_shrubs"),
                DSL.countDistinct(RECORDED_TREES.BIOMASS_SPECIES_ID)
                    .filterWhere(IS_LIVE_TREE_CONDITION)
                    .`as`("num_tree_species"),
                DSL.countDistinct(RECORDED_TREES.BIOMASS_SPECIES_ID)
                    .filterWhere(IS_LIVE_SHRUB_CONDITION)
                    .`as`("num_shrub_species"),
                DSL.countDistinct(RECORDED_TREES.TREE_NUMBER)
                    .filterWhere(
                        IS_LIVE_TREE_CONDITION.and(
                            RECORDED_TREES.DIAMETER_AT_BREAST_HEIGHT_CM.ge(LARGE_TREE_MIN_DBH_CM),
                        ),
                    )
                    .`as`("num_large_trees"),
                DSL.countDistinct(RECORDED_TREES.TREE_NUMBER)
                    .filterWhere(IS_LIVE_TREE_CONDITION)
                    .perHectare()
                    .`as`("trees_per_hectare"),
                DSL.count()
                    .filterWhere(IS_LIVE_SHRUB_CONDITION)
                    .perHectare()
                    .`as`("shrubs_per_hectare"),
                DSL.min(RECORDED_TREES.HEIGHT_M)
                    .filterWhere(IS_LIVE_TREE_CONDITION)
                    .`as`("min_tree_height_m"),
                DSL.max(RECORDED_TREES.HEIGHT_M)
                    .filterWhere(IS_LIVE_TREE_CONDITION)
                    .`as`("max_tree_height_m"),
                DSL.avg(RECORDED_TREES.HEIGHT_M)
                    .filterWhere(IS_LIVE_TREE_CONDITION)
                    .`as`("mean_tree_height_m"),
                DSL.min(RECORDED_TREES.DIAMETER_AT_BREAST_HEIGHT_CM)
                    .filterWhere(IS_LIVE_TREE_CONDITION)
                    .`as`("min_tree_dbh_cm"),
                DSL.max(RECORDED_TREES.DIAMETER_AT_BREAST_HEIGHT_CM)
                    .filterWhere(IS_LIVE_TREE_CONDITION)
                    .`as`("max_tree_dbh_cm"),
                DSL.avg(RECORDED_TREES.DIAMETER_AT_BREAST_HEIGHT_CM)
                    .filterWhere(IS_LIVE_TREE_CONDITION)
                    .`as`("mean_tree_dbh_cm"),
            )
            .from(OBSERVATION_PLOTS)
            .join(MONITORING_PLOTS)
            .on(MONITORING_PLOTS.ID.eq(OBSERVATION_PLOTS.MONITORING_PLOT_ID))
            .leftJoin(RECORDED_TREES)
            .on(
                RECORDED_TREES.OBSERVATION_ID.eq(OBSERVATION_PLOTS.OBSERVATION_ID),
                RECORDED_TREES.MONITORING_PLOT_ID.eq(OBSERVATION_PLOTS.MONITORING_PLOT_ID),
            )
            .where(OBSERVATION_PLOTS.STATUS_ID.eq(ObservationPlotStatus.Completed))
            .and(plotCondition)
            .and(
                OBSERVATION_PLOTS.OBSERVATION_ID.`in`(
                    DSL.select(OBSERVATIONS.ID)
                        .from(OBSERVATIONS)
                        .where(OBSERVATIONS.PLANTING_SITE_ID.eq(plantingSiteId))
                        .and(
                            OBSERVATIONS.OBSERVATION_TYPE_ID.`in`(
                                ObservationType.BiomassMeasurements,
                                ObservationType.BaselineSurvey,
                            ),
                        ),
                ),
            )
            .groupBy(
                OBSERVATION_PLOTS.OBSERVATION_ID,
                OBSERVATION_PLOTS.MONITORING_PLOT_ID,
                OBSERVATION_PLOTS.MONITORING_PLOT_HISTORY_ID,
                MONITORING_PLOTS.SIZE_METERS,
            )
            .asTable("biomass_plot_stats")

    val observationId = table.field(OBSERVATION_PLOTS.OBSERVATION_ID)!!
    val monitoringPlotId = table.field(OBSERVATION_PLOTS.MONITORING_PLOT_ID)!!
    val monitoringPlotHistoryId = table.field(OBSERVATION_PLOTS.MONITORING_PLOT_HISTORY_ID)!!

    val numTrees = column<Int>("num_trees")
    val numShrubs = column<Int>("num_shrubs")
    val numTreeSpecies = column<Int>("num_tree_species")
    val numShrubSpecies = column<Int>("num_shrub_species")
    val numLargeTrees = column<Int>("num_large_trees")
    val treesPerHectare = column<BigDecimal>("trees_per_hectare")
    val shrubsPerHectare = column<BigDecimal>("shrubs_per_hectare")
    val minTreeHeightM = column<BigDecimal>("min_tree_height_m")
    val maxTreeHeightM = column<BigDecimal>("max_tree_height_m")
    val meanTreeHeightM = column<BigDecimal>("mean_tree_height_m")
    val minTreeDbhCm = column<BigDecimal>("min_tree_dbh_cm")
    val maxTreeDbhCm = column<BigDecimal>("max_tree_dbh_cm")
    val meanTreeDbhCm = column<BigDecimal>("mean_tree_dbh_cm")

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> column(name: String): Field<T?> = table.field(name) as Field<T?>
  }

  /**
   * Unrounded stratum-level biomass statistics computed by aggregating the per-plot values of
   * [BiomassPlotStats] over each flagged stratum's completed observation plots. The stratum's plot
   * set is determined by the plots' monitoring plot histories at observation time.
   *
   * [speciesTable] holds the stratum-level distinct species counts, which must count distinct
   * biomass species across all the stratum's live tree or shrub rows rather than adding up the
   * per-plot species counts, so it aggregates the raw recorded trees.
   */
  private class BiomassStratumStats(plantingSiteId: PlantingSiteId) {
    private val plotStats =
        BiomassPlotStats(
            plantingSiteId,
            DSL.exists(
                DSL.selectOne()
                    .from(MONITORING_PLOT_HISTORIES)
                    .join(SUBSTRATUM_HISTORIES)
                    .on(SUBSTRATUM_HISTORIES.ID.eq(MONITORING_PLOT_HISTORIES.SUBSTRATUM_HISTORY_ID))
                    .join(OBSERVATION_STRATUM_RESULTS)
                    .on(
                        OBSERVATION_STRATUM_RESULTS.STRATUM_HISTORY_ID.eq(
                            SUBSTRATUM_HISTORIES.STRATUM_HISTORY_ID,
                        ),
                    )
                    .where(
                        MONITORING_PLOT_HISTORIES.ID.eq(
                            OBSERVATION_PLOTS.MONITORING_PLOT_HISTORY_ID,
                        ),
                    )
                    .and(
                        OBSERVATION_STRATUM_RESULTS.OBSERVATION_ID.eq(
                            OBSERVATION_PLOTS.OBSERVATION_ID,
                        ),
                    )
                    .and(OBSERVATION_STRATUM_RESULTS.NEEDS_RECALCULATION.isTrue),
            ),
        )

    val table: Table<*> =
        DSL.select(
                plotStats.observationId,
                SUBSTRATUM_HISTORIES.STRATUM_HISTORY_ID,
                DSL.count().cast(SQLDataType.INTEGER).`as`("num_plots_observed"),
                DSL.sum(plotStats.numTrees).cast(SQLDataType.INTEGER).`as`("num_trees"),
                DSL.sum(plotStats.numShrubs).cast(SQLDataType.INTEGER).`as`("num_shrubs"),
                DSL.sum(plotStats.numLargeTrees).cast(SQLDataType.INTEGER).`as`("num_large_trees"),
                DSL.avg(plotStats.treesPerHectare).`as`("trees_per_hectare"),
                DSL.avg(plotStats.shrubsPerHectare).`as`("shrubs_per_hectare"),
                DSL.min(plotStats.minTreeHeightM).`as`("min_tree_height_m"),
                DSL.max(plotStats.maxTreeHeightM).`as`("max_tree_height_m"),
                DSL.avg(plotStats.meanTreeHeightM).`as`("mean_tree_height_m"),
                DSL.min(plotStats.minTreeDbhCm).`as`("min_tree_dbh_cm"),
                DSL.max(plotStats.maxTreeDbhCm).`as`("max_tree_dbh_cm"),
                DSL.avg(plotStats.meanTreeDbhCm).`as`("mean_tree_dbh_cm"),
                DSL.avg(OBSERVATION_BIOMASS_DETAILS.HERBACEOUS_COVER_PERCENT)
                    .`as`("mean_herbaceous_cover_percent"),
            )
            .from(plotStats.table)
            .join(MONITORING_PLOT_HISTORIES)
            .on(MONITORING_PLOT_HISTORIES.ID.eq(plotStats.monitoringPlotHistoryId))
            .join(SUBSTRATUM_HISTORIES)
            .on(SUBSTRATUM_HISTORIES.ID.eq(MONITORING_PLOT_HISTORIES.SUBSTRATUM_HISTORY_ID))
            .leftJoin(OBSERVATION_BIOMASS_DETAILS)
            .on(
                OBSERVATION_BIOMASS_DETAILS.OBSERVATION_ID.eq(plotStats.observationId),
                OBSERVATION_BIOMASS_DETAILS.MONITORING_PLOT_ID.eq(plotStats.monitoringPlotId),
            )
            .groupBy(plotStats.observationId, SUBSTRATUM_HISTORIES.STRATUM_HISTORY_ID)
            .asTable("biomass_stratum_stats")

    val speciesTable: Table<*> =
        DSL.select(
                plotStats.observationId,
                SUBSTRATUM_HISTORIES.STRATUM_HISTORY_ID,
                DSL.countDistinct(RECORDED_TREES.BIOMASS_SPECIES_ID)
                    .filterWhere(IS_LIVE_TREE_CONDITION)
                    .`as`("num_tree_species"),
                DSL.countDistinct(RECORDED_TREES.BIOMASS_SPECIES_ID)
                    .filterWhere(IS_LIVE_SHRUB_CONDITION)
                    .`as`("num_shrub_species"),
            )
            .from(plotStats.table)
            .join(MONITORING_PLOT_HISTORIES)
            .on(MONITORING_PLOT_HISTORIES.ID.eq(plotStats.monitoringPlotHistoryId))
            .join(SUBSTRATUM_HISTORIES)
            .on(SUBSTRATUM_HISTORIES.ID.eq(MONITORING_PLOT_HISTORIES.SUBSTRATUM_HISTORY_ID))
            .leftJoin(RECORDED_TREES)
            .on(
                RECORDED_TREES.OBSERVATION_ID.eq(plotStats.observationId),
                RECORDED_TREES.MONITORING_PLOT_ID.eq(plotStats.monitoringPlotId),
            )
            .groupBy(plotStats.observationId, SUBSTRATUM_HISTORIES.STRATUM_HISTORY_ID)
            .asTable("biomass_stratum_species")

    val observationId = table.field(plotStats.observationId)!!
    val stratumHistoryId = table.field(SUBSTRATUM_HISTORIES.STRATUM_HISTORY_ID)!!
    val speciesObservationId = speciesTable.field(plotStats.observationId)!!
    val speciesStratumHistoryId = speciesTable.field(SUBSTRATUM_HISTORIES.STRATUM_HISTORY_ID)!!

    val numPlotsObserved = column<Int>("num_plots_observed")
    val numTrees = column<Int>("num_trees")
    val numShrubs = column<Int>("num_shrubs")
    val numLargeTrees = column<Int>("num_large_trees")
    val numTreeSpecies = speciesColumn<Int>("num_tree_species")
    val numShrubSpecies = speciesColumn<Int>("num_shrub_species")
    val treesPerHectare = column<BigDecimal>("trees_per_hectare")
    val shrubsPerHectare = column<BigDecimal>("shrubs_per_hectare")
    val minTreeHeightM = column<BigDecimal>("min_tree_height_m")
    val maxTreeHeightM = column<BigDecimal>("max_tree_height_m")
    val meanTreeHeightM = column<BigDecimal>("mean_tree_height_m")
    val minTreeDbhCm = column<BigDecimal>("min_tree_dbh_cm")
    val maxTreeDbhCm = column<BigDecimal>("max_tree_dbh_cm")
    val meanTreeDbhCm = column<BigDecimal>("mean_tree_dbh_cm")
    val meanHerbaceousCoverPercent = column<BigDecimal>("mean_herbaceous_cover_percent")

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> column(name: String): Field<T?> = table.field(name) as Field<T?>

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> speciesColumn(name: String): Field<T?> =
        speciesTable.field(name) as Field<T?>
  }

  /**
   * Inserts species totals rows for flagged scopes by adding up the plot-level species totals of
   * the scopes' completed plots in the same observation.
   */
  private fun insertPlotSpeciesRollup(
      plantingSiteId: PlantingSiteId,
      table: Table<out Record>,
      scopeIdField: Field<*>,
      scopeHistoryIdField: Field<*>,
      plotsScopeId: (CompletedPlotSpecies) -> Field<*>,
      plotsScopeHistoryId: (CompletedPlotSpecies) -> Field<*>,
      flaggedCondition: (CompletedPlotSpecies) -> Condition,
  ) {
    val plots = CompletedPlotSpecies()
    val plotSpecies = plots.plotSpecies

    dslContext
        .insertInto(table)
        .columns(
            listOf(
                table.field("observation_id")!!,
                scopeIdField,
                scopeHistoryIdField,
                table.field("certainty_id")!!,
                table.field("species_id")!!,
                table.field("species_name")!!,
                table.field("biomass_species_id")!!,
                table.field("total_live")!!,
                table.field("total_dead")!!,
                table.field("total_existing")!!,
                table.field("permanent_live")!!,
            ),
        )
        .select(
            DSL.select(
                    plots.observationId,
                    plotsScopeId(plots),
                    plotsScopeHistoryId(plots),
                    plotSpecies.CERTAINTY_ID,
                    plotSpecies.SPECIES_ID,
                    plotSpecies.SPECIES_NAME,
                    plotSpecies.BIOMASS_SPECIES_ID,
                    rollup(plotSpecies.TOTAL_LIVE),
                    rollup(plotSpecies.TOTAL_DEAD),
                    rollup(plotSpecies.TOTAL_EXISTING),
                    rollup(
                        DSL.`when`(
                                plots.observationPlots.IS_PERMANENT.isTrue,
                                plotSpecies.TOTAL_LIVE,
                            )
                            .else_(DSL.inline(0)),
                    ),
                )
                .from(plots.table)
                .where(plots.condition(plantingSiteId))
                .and(flaggedCondition(plots))
                .groupBy(
                    plots.observationId,
                    plotsScopeId(plots),
                    plotsScopeHistoryId(plots),
                    plotSpecies.CERTAINTY_ID,
                    plotSpecies.SPECIES_ID,
                    plotSpecies.SPECIES_NAME,
                    plotSpecies.BIOMASS_SPECIES_ID,
                ),
        )
        .execute()
  }

  /**
   * For flagged stratum or site species totals in completed and abandoned observations, replaces
   * the permanent live counts with the sum of the substratum species totals rolled forward from
   * each substratum's latest observation, adding rows for species that only appear in
   * rolled-forward substrata.
   */
  private fun rollForwardPermanentLive(
      plantingSiteId: PlantingSiteId,
      table: Table<out Record>,
      scopeIdField: Field<*>,
      scopeHistoryIdField: Field<*>,
      strataScopeId: (StratumHistories) -> Field<*>,
      strataScopeHistoryId: (StratumHistories) -> Field<*>,
      flaggedCondition: (Field<ObservationId?>, StratumHistories) -> Condition,
  ) {
    val snapshotStrata = STRATUM_HISTORIES.`as`("rf_sh")
    val snapshotSubstrata = SUBSTRATUM_HISTORIES.`as`("rf_ssh")
    val substratumSpecies = OBSERVED_SUBSTRATUM_SPECIES_TOTALS.`as`("rf_sst")

    val rolledForward =
        DSL.select(
                OBSERVATIONS.ID.`as`("rf_observation_id"),
                strataScopeId(snapshotStrata).`as`("rf_scope_id"),
                strataScopeHistoryId(snapshotStrata).`as`("rf_scope_history_id"),
                substratumSpecies.CERTAINTY_ID.`as`("rf_certainty_id"),
                substratumSpecies.SPECIES_ID.`as`("rf_species_id"),
                substratumSpecies.SPECIES_NAME.`as`("rf_species_name"),
                rollup(substratumSpecies.PERMANENT_LIVE).`as`("rf_permanent_live"),
            )
            .from(OBSERVATIONS)
            .join(snapshotStrata)
            .on(snapshotStrata.PLANTING_SITE_HISTORY_ID.eq(OBSERVATIONS.PLANTING_SITE_HISTORY_ID))
            .join(snapshotSubstrata)
            .on(snapshotSubstrata.STRATUM_HISTORY_ID.eq(snapshotStrata.ID))
            .join(substratumSpecies)
            .on(substratumSpecies.SUBSTRATUM_ID.eq(snapshotSubstrata.SUBSTRATUM_ID))
            .where(OBSERVATIONS.PLANTING_SITE_ID.eq(plantingSiteId))
            .and(OBSERVATIONS.IS_AD_HOC.isFalse)
            .and(OBSERVATIONS.OBSERVATION_TYPE_ID.eq(ObservationType.Monitoring))
            .and(OBSERVATIONS.STATE_ID.`in`(ObservationState.Completed, ObservationState.Abandoned))
            .and(flaggedCondition(OBSERVATIONS.ID, snapshotStrata))
            .and(
                substratumSpecies.OBSERVATION_ID.eq(
                    latestObservationForSubstratumField(
                        OBSERVATIONS.ID,
                        substratumSpecies.SUBSTRATUM_ID,
                    ),
                ),
            )
            .groupBy(
                OBSERVATIONS.ID,
                strataScopeId(snapshotStrata),
                strataScopeHistoryId(snapshotStrata),
                substratumSpecies.CERTAINTY_ID,
                substratumSpecies.SPECIES_ID,
                substratumSpecies.SPECIES_NAME,
            )
            .asTable("rolled_forward")

    val rfObservationId = rolledForward.field("rf_observation_id", OBSERVATIONS.ID.dataType)!!
    val rfScopeId = rolledForward.field("rf_scope_id")!!
    val rfScopeHistoryId = rolledForward.field("rf_scope_history_id")!!
    val rfCertaintyId =
        rolledForward.field("rf_certainty_id", OBSERVED_PLOT_SPECIES_TOTALS.CERTAINTY_ID.dataType)!!
    val rfSpeciesId = rolledForward.field("rf_species_id", SPECIES.ID.dataType)!!
    val rfSpeciesName = rolledForward.field("rf_species_name", String::class.java)!!
    val rfPermanentLive = rolledForward.field("rf_permanent_live", Int::class.java)!!

    val observationIdField = table.field("observation_id", OBSERVATIONS.ID.dataType)!!
    val certaintyIdField =
        table.field("certainty_id", OBSERVED_PLOT_SPECIES_TOTALS.CERTAINTY_ID.dataType)!!
    val speciesIdField = table.field("species_id", SPECIES.ID.dataType)!!
    val speciesNameField = table.field("species_name", String::class.java)!!
    val permanentLiveField = table.field("permanent_live", Int::class.java)!!

    @Suppress("UNCHECKED_CAST")
    val matchesRolledForward =
        DSL.and(
            observationIdField.eq(rfObservationId),
            (scopeHistoryIdField as Field<Any?>).eq(rfScopeHistoryId as Field<Any?>),
            certaintyIdField.eq(rfCertaintyId),
            speciesIdField.isNotDistinctFrom(rfSpeciesId),
            speciesNameField.isNotDistinctFrom(rfSpeciesName),
        )

    dslContext
        .update(table)
        .set(permanentLiveField, rfPermanentLive)
        .from(rolledForward)
        .where(matchesRolledForward)
        .execute()

    dslContext
        .insertInto(table)
        .columns(
            listOf(
                observationIdField,
                scopeIdField,
                scopeHistoryIdField,
                certaintyIdField,
                speciesIdField,
                speciesNameField,
                permanentLiveField,
            ),
        )
        .select(
            DSL.select(
                    rfObservationId,
                    rfScopeId,
                    rfScopeHistoryId,
                    rfCertaintyId,
                    rfSpeciesId,
                    rfSpeciesName,
                    rfPermanentLive,
                )
                .from(rolledForward)
                .whereNotExists(DSL.selectOne().from(table).where(matchesRolledForward)),
        )
        .execute()
  }

  /**
   * Recalculates the per-species survival rates of flagged species totals rows. In completed and
   * abandoned observations, every species with t0 data gets a rate. In other observations, a
   * species only gets a rate if it was recorded in a permanent plot in the scope or the planting
   * site includes temporary plots in survival rates.
   */
  private fun <ID : Any, HistoryId : Any> recalculateFlaggedSpeciesRates(
      scope: ObservationSpeciesScope<ID, HistoryId>,
      flaggedCondition: Condition,
      plantingSiteId: PlantingSiteId,
      plotInScopeCondition: (CompletedPlotSpecies) -> Condition,
  ) {
    val table = scope.observedTotalsTable
    val observationIdField = table.field("observation_id", OBSERVATIONS.ID.dataType)!!
    val speciesIdField = table.field("species_id", SPECIES.ID.dataType)!!
    val survivalRateField = table.field("survival_rate", Int::class.java)!!

    val terms = getSurvivalRateTerms(scope, observationIdField, speciesIdField)
    val survivalRate = getSurvivalRate(terms.numerator, terms.denominatorOrNull)

    val gatingPlots = CompletedPlotSpecies()
    val rateIsCalculated =
        DSL.or(
            observationIdField.`in`(
                DSL.select(OBSERVATIONS.ID)
                    .from(OBSERVATIONS)
                    .where(
                        OBSERVATIONS.STATE_ID.`in`(
                            ObservationState.Completed,
                            ObservationState.Abandoned,
                        ),
                    )
                    .or(
                        OBSERVATIONS.plantingSites.SURVIVAL_RATE_INCLUDES_TEMP_PLOTS.isTrue.and(
                            speciesIdField.isNotNull,
                        ),
                    ),
            ),
            DSL.exists(
                DSL.selectOne()
                    .from(gatingPlots.table)
                    .where(gatingPlots.observationId.eq(observationIdField))
                    .and(gatingPlots.plotSpecies.SPECIES_ID.eq(speciesIdField))
                    .and(gatingPlots.observationPlots.IS_PERMANENT.isTrue)
                    .and(plotInScopeCondition(gatingPlots)),
            ),
        )

    dslContext
        .update(table)
        .set(
            survivalRateField,
            DSL.`when`(rateIsCalculated, survivalRate).else_(DSL.castNull(SQLDataType.INTEGER)),
        )
        .where(flaggedCondition)
        .and(siteObservationCondition(observationIdField, plantingSiteId))
        .and(plantMonitoringObservationCondition(observationIdField))
        .execute()
  }

  /**
   * Recalculates the survival rates, and where the table has them the survival rate standard
   * deviations and areas, of flagged results rows. Rates are only calculated for scopes whose plots
   * in the observation are all completed.
   */
  private fun <ID : Any, HistoryId : Any> recalculateFlaggedResultsRates(
      scope: ObservationResultsScope<ID, HistoryId>,
      plantingSiteId: PlantingSiteId,
  ) {
    val table = scope.observedTotalsTable
    val observationIdField = table.field("observation_id", OBSERVATIONS.ID.dataType)!!
    val needsRecalculationField = table.field("needs_recalculation", Boolean::class.java)!!
    val survivalRateField = table.field("survival_rate", Int::class.java)!!
    val survivalRateStdDevField = table.field("survival_rate_std_dev", Int::class.java)
    val survivalRateAreaField = table.field("survival_rate_area", BigDecimal::class.java)

    val terms = getSurvivalRateTerms(scope, observationIdField)
    val recalculationCondition =
        DSL.and(
            needsRecalculationField.eq(true),
            siteObservationCondition(observationIdField, plantingSiteId),
            nonAdHocObservationCondition(observationIdField),
            plantMonitoringObservationCondition(observationIdField),
            DSL.notExists(
                DSL.selectOne()
                    .from(OBSERVATION_PLOTS)
                    .where(scope.observationPlotsCondition(observationIdField))
                    .and(OBSERVATION_PLOTS.COMPLETED_TIME.isNull)
                    .and(OBSERVATION_PLOTS.STATUS_ID.ne(ObservationPlotStatus.NotObserved)),
            ),
        )

    dslContext
        .update(table)
        .set(
            survivalRateField,
            scope.survivalRateValue(observationIdField, terms.numerator, terms.denominatorOrNull),
        )
        .where(recalculationCondition)
        .execute()

    // Std dev and area depend on the survival rate computed above, so they're set in a separate
    // statement that reads the stored value.
    if (survivalRateStdDevField != null && survivalRateAreaField != null) {
      dslContext
          .update(table)
          .set(
              survivalRateStdDevField,
              DSL.if_(
                  survivalRateField.isNotNull,
                  getSurvivalRateWeightedStandardDeviation(scope, observationIdField),
                  DSL.castNull(SQLDataType.INTEGER),
              ),
          )
          .set(
              survivalRateAreaField,
              DSL.if_(
                  survivalRateField.isNotNull,
                  scope.survivalRateAreaValue(observationIdField),
                  DSL.castNull(SQLDataType.NUMERIC),
              ),
          )
          .where(recalculationCondition)
          .execute()
    }
  }

  /** Condition on a results table joined by observation ID that its row is flagged. */
  private fun flaggedResultsCondition(
      resultsTable: Table<*>,
      observationIdField: Field<ObservationId?>,
      scopeCondition: Condition = DSL.trueCondition(),
  ): Condition {
    val resultsObservationId = resultsTable.field("observation_id", OBSERVATIONS.ID.dataType)!!
    val needsRecalculation = resultsTable.field("needs_recalculation", Boolean::class.java)!!

    return DSL.exists(
        DSL.selectOne()
            .from(resultsTable)
            .where(resultsObservationId.eq(observationIdField))
            .and(scopeCondition)
            .and(needsRecalculation.eq(true)),
    )
  }

  private fun siteObservationCondition(
      observationIdField: Field<ObservationId?>,
      plantingSiteId: PlantingSiteId,
  ): Condition =
      observationIdField.`in`(
          DSL.select(OBSERVATIONS.ID)
              .from(OBSERVATIONS)
              .where(OBSERVATIONS.PLANTING_SITE_ID.eq(plantingSiteId)),
      )

  private fun plantMonitoringValue(
      observationIdField: Field<ObservationId?>,
      value: Field<Int?>,
  ): Field<Int?> = DSL.`when`(plantMonitoringObservationCondition(observationIdField), value)

  private fun plantMonitoringObservationCondition(
      observationIdField: Field<ObservationId?>,
  ): Condition =
      DSL.field(
              DSL.select(OBSERVATIONS.OBSERVATION_TYPE_ID)
                  .from(OBSERVATIONS)
                  .where(OBSERVATIONS.ID.eq(observationIdField)),
          )
          .eq(ObservationType.Monitoring)

  private fun nonAdHocObservationCondition(observationIdField: Field<ObservationId?>): Condition =
      observationIdField.`in`(
          DSL.select(OBSERVATIONS.ID).from(OBSERVATIONS).where(OBSERVATIONS.IS_AD_HOC.isFalse),
      )

  private fun observationEndedCondition(observationIdField: Field<ObservationId?>): Condition =
      DSL.field(
              DSL.select(OBSERVATIONS.STATE_ID)
                  .from(OBSERVATIONS)
                  .where(OBSERVATIONS.ID.eq(observationIdField)),
          )
          .`in`(ObservationState.Completed, ObservationState.Abandoned)

  private companion object {
    /** Minimum diameter at breast height, in centimeters, for a tree to count as a large tree. */
    val LARGE_TREE_MIN_DBH_CM: BigDecimal = BigDecimal(70)

    /** Live recorded trees and trunks. */
    val IS_LIVE_TREE_CONDITION: Condition =
        RECORDED_TREES.IS_DEAD.isFalse.and(
            RECORDED_TREES.TREE_GROWTH_FORM_ID.`in`(TreeGrowthForm.Tree, TreeGrowthForm.Trunk),
        )

    /** Live recorded shrubs. */
    val IS_LIVE_SHRUB_CONDITION: Condition =
        RECORDED_TREES.IS_DEAD.isFalse.and(
            RECORDED_TREES.TREE_GROWTH_FORM_ID.eq(TreeGrowthForm.Shrub),
        )
  }
}
