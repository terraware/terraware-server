package com.terraformation.backend.tracking.db

import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.default_schema.SpeciesIdConverter
import com.terraformation.backend.db.default_schema.tables.references.FILES
import com.terraformation.backend.db.forMultiset
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationPlotStatus
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.PlantingSiteIdConverter
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.StratumIdConverter
import com.terraformation.backend.db.tracking.SubstratumIdConverter
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOT_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOT_OVERLAPS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_SPECIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_MEDIA_FILES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOT_CONDITIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_PLOT_COORDINATES
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_PLOT_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_SITE_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_STRATUM_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_SUBSTRATUM_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITE_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.PLOT_T0_DENSITIES
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.db.tracking.tables.references.STRATUM_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.STRATUM_T0_TEMP_DENSITIES
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATA
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATUM_HISTORIES
import com.terraformation.backend.tracking.model.ObservationModule
import com.terraformation.backend.tracking.model.ObservationMonitoringPlotMediaModel
import com.terraformation.backend.tracking.model.ObservationSpeciesResultsModel
import com.terraformation.backend.tracking.model.ObservedPlotCoordinatesModel
import com.terraformation.backend.tracking.model.RecordedPlantModel
import com.terraformation.backend.tracking.model.RecordedSpeciesKey
import java.math.BigDecimal
import org.jooq.Condition
import org.jooq.Field
import org.jooq.Record
import org.jooq.Record10
import org.jooq.Select
import org.jooq.Table
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType
import org.locationtech.jts.geom.Point

private typealias SpeciesTotalsRecord =
    Record10<
        RecordedSpeciesCertainty?,
        SpeciesId?,
        String?,
        Int?,
        Int?,
        Int?,
        Int?,
        Int?,
        BigDecimal?,
        Int?,
    >

internal val observationPlotCoordinatesGpsField =
    OBSERVED_PLOT_COORDINATES.GPS_COORDINATES.forMultiset()

internal val observationPlotCoordinatesMultiset =
    DSL.multiset(
            DSL.select(
                    OBSERVED_PLOT_COORDINATES.ID,
                    observationPlotCoordinatesGpsField,
                    OBSERVED_PLOT_COORDINATES.POSITION_ID,
                )
                .from(OBSERVED_PLOT_COORDINATES)
                .where(OBSERVED_PLOT_COORDINATES.OBSERVATION_ID.eq(OBSERVATIONS.ID))
                .and(OBSERVED_PLOT_COORDINATES.MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
                .orderBy(OBSERVED_PLOT_COORDINATES.POSITION_ID)
        )
        .convertFrom { result ->
          result.map { record ->
            ObservedPlotCoordinatesModel(
                id = record[OBSERVED_PLOT_COORDINATES.ID.asNonNullable()],
                gpsCoordinates =
                    record[observationPlotCoordinatesGpsField.asNonNullable()].centroid,
                position = record[OBSERVED_PLOT_COORDINATES.POSITION_ID.asNonNullable()],
            )
          }
        }

internal val filesGeolocationField = FILES.GEOLOCATION.forMultiset()

internal val observationMediaMultiset =
    DSL.multiset(
            DSL.select(
                    FILES.CONTENT_TYPE,
                    filesGeolocationField,
                    OBSERVATION_MEDIA_FILES.CAPTION,
                    OBSERVATION_MEDIA_FILES.FILE_ID,
                    OBSERVATION_MEDIA_FILES.IS_ORIGINAL,
                    OBSERVATION_MEDIA_FILES.POSITION_ID,
                    OBSERVATION_MEDIA_FILES.TYPE_ID,
                )
                .from(OBSERVATION_MEDIA_FILES)
                .join(FILES)
                .on(OBSERVATION_MEDIA_FILES.FILE_ID.eq(FILES.ID))
                .where(OBSERVATION_MEDIA_FILES.OBSERVATION_ID.eq(OBSERVATIONS.ID))
                .and(OBSERVATION_MEDIA_FILES.MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
                .orderBy(OBSERVATION_MEDIA_FILES.FILE_ID)
        )
        .convertFrom { result ->
          result.map { record ->
            ObservationMonitoringPlotMediaModel(
                caption = record[OBSERVATION_MEDIA_FILES.CAPTION],
                contentType = record[FILES.CONTENT_TYPE.asNonNullable()],
                fileId = record[OBSERVATION_MEDIA_FILES.FILE_ID.asNonNullable()],
                gpsCoordinates = record[filesGeolocationField]?.centroid,
                isOriginal = record[OBSERVATION_MEDIA_FILES.IS_ORIGINAL.asNonNullable()],
                position = record[OBSERVATION_MEDIA_FILES.POSITION_ID],
                type = record[OBSERVATION_MEDIA_FILES.TYPE_ID.asNonNullable()],
            )
          }
        }

internal fun plotHasCompletedObservations(
    monitoringPlotIdField: Field<MonitoringPlotId?>,
    isPermanent: Boolean,
): Condition =
    DSL.exists(
        DSL.selectOne()
            .from(
                DSL.select(OBSERVATION_PLOTS.IS_PERMANENT)
                    .from(OBSERVATION_PLOTS)
                    .where(
                        OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(monitoringPlotIdField)
                            .and(OBSERVATION_PLOTS.COMPLETED_TIME.isNotNull)
                    )
                    .and(OBSERVATION_PLOTS.COMPLETED_TIME.le(OBSERVATIONS.COMPLETED_TIME))
                    .and(OBSERVATION_PLOTS.observations.hasModule(ObservationModule.PlantSurvival))
                    .orderBy(
                        OBSERVATION_PLOTS.COMPLETED_TIME.desc(),
                        OBSERVATION_PLOTS.OBSERVATION_ID.desc(),
                    )
                    .limit(1)
                    .asTable("most_recent")
            )
            .where(DSL.field("most_recent.IS_PERMANENT", Boolean::class.java).eq(isPermanent))
    )

/**
 * Returns a field that converts query results with per-species totals to
 * [ObservationSpeciesResultsModel] objects.
 *
 * @param query A query with the following fields in the following order:
 *     1. Certainty (non-nullable)
 *     2. Species ID (nullable)
 *     3. Species name (nullable)
 *     4. Total live (non-nullable)
 *     5. Total dead (non-nullable)
 *     6. Total existing (non-nullable)
 *     7. Total live in permanent plots (non-nullable)
 *     8. Survival Rate (nullable)
 *     9. T0 Density (nullable)
 *     10. Latest Live from latest observation (or across multiple observations if not all substrata
 *         are in the latest observation) (non-nullable)
 */
internal fun observationSpeciesTotalsMultiset(
    query: Select<SpeciesTotalsRecord>,
    totals: Table<out Record>,
    scopeCondition: Condition,
): Field<List<ObservationSpeciesResultsModel>> {
  return DSL.`when`(
          OBSERVATIONS.useBiomassSpeciesTotals,
          DSL.multiset(biomassSpeciesTotalsQuery(totals, OBSERVATIONS.ID, scopeCondition)),
      )
      .otherwise(DSL.multiset(query))
      .convertFrom { results ->
        results.map { record ->
          val certainty = record.value1()!!
          val speciesId = record.value2()
          val speciesName = record.value3()
          val totalLive = record.value4()!!
          val totalDead = record.value5()!!
          val totalExisting = record.value6()!!
          val permanentLive = record.value7()!!
          val survivalRate = record.value8()
          val t0Density = record.value9()
          val latestLive = record.value10()!!

          ObservationSpeciesResultsModel(
              certainty = certainty,
              latestLive = latestLive,
              permanentLive = permanentLive,
              speciesId = speciesId,
              speciesName = speciesName,
              survivalRate = survivalRate,
              t0Density = t0Density,
              totalDead = totalDead,
              totalExisting = totalExisting,
              totalLive = totalLive,
              totalPlants = totalLive + totalExisting + totalDead,
          )
        }
      }
}

private fun biomassSpeciesTotalsQuery(
    totals: Table<out Record>,
    observationIdField: Field<ObservationId?>,
    scopeCondition: Condition,
): Select<SpeciesTotalsRecord> {
  val certainty = totals.field("certainty_id", OBSERVED_SITE_SPECIES_TOTALS.CERTAINTY_ID.dataType)!!
  val speciesId = totals.field("species_id", OBSERVED_SITE_SPECIES_TOTALS.SPECIES_ID.dataType)!!
  val speciesName =
      totals.field("species_name", OBSERVED_SITE_SPECIES_TOTALS.SPECIES_NAME.dataType)!!
  val live = totals.field("total_live", OBSERVED_SITE_SPECIES_TOTALS.TOTAL_LIVE.dataType)!!
  val dead = totals.field("total_dead", OBSERVED_SITE_SPECIES_TOTALS.TOTAL_DEAD.dataType)!!
  val permanentLive =
      totals.field("permanent_live", OBSERVED_SITE_SPECIES_TOTALS.PERMANENT_LIVE.dataType)!!

  return DSL.select(
          certainty,
          speciesId,
          speciesName,
          live,
          dead,
          DSL.inline(0),
          permanentLive,
          DSL.castNull(OBSERVED_SITE_SPECIES_TOTALS.SURVIVAL_RATE),
          DSL.castNull(PLOT_T0_DENSITIES.PLOT_DENSITY),
          live,
      )
      .from(totals)
      .where(
          totals
              .field("observation_id", OBSERVED_SITE_SPECIES_TOTALS.OBSERVATION_ID.dataType)!!
              .eq(observationIdField)
      )
      .and(scopeCondition)
      .and(totals.field("biomass_species_id")!!.isNotNull)
      .and(live.plus(dead).gt(0))
      .orderBy(speciesId, speciesName)
}

internal val monitoringPlotConditionsMultiset =
    DSL.multiset(
            DSL.select(OBSERVATION_PLOT_CONDITIONS.CONDITION_ID)
                .from(OBSERVATION_PLOT_CONDITIONS)
                .where(
                    OBSERVATION_PLOT_CONDITIONS.OBSERVATION_ID.eq(OBSERVATION_PLOTS.OBSERVATION_ID)
                )
                .and(
                    OBSERVATION_PLOT_CONDITIONS.MONITORING_PLOT_ID.eq(
                        OBSERVATION_PLOTS.MONITORING_PLOT_ID
                    )
                )
        )
        .convertFrom { results ->
          results.map { record -> record[OBSERVATION_PLOT_CONDITIONS.CONDITION_ID]!! }.toSet()
        }

internal val monitoringPlotOverlappedByMultiset =
    DSL.multiset(
            DSL.select(MONITORING_PLOT_OVERLAPS.MONITORING_PLOT_ID)
                .from(MONITORING_PLOT_OVERLAPS)
                .where(MONITORING_PLOT_OVERLAPS.OVERLAPS_PLOT_ID.eq(MONITORING_PLOTS.ID))
                .orderBy(MONITORING_PLOT_OVERLAPS.MONITORING_PLOT_ID)
        )
        .convertFrom { results ->
          results.map { record -> record[MONITORING_PLOT_OVERLAPS.MONITORING_PLOT_ID]!! }.toSet()
        }

internal val monitoringPlotOverlapsMultiset =
    DSL.multiset(
            DSL.select(MONITORING_PLOT_OVERLAPS.OVERLAPS_PLOT_ID)
                .from(MONITORING_PLOT_OVERLAPS)
                .where(MONITORING_PLOT_OVERLAPS.MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
                .orderBy(MONITORING_PLOT_OVERLAPS.OVERLAPS_PLOT_ID)
        )
        .convertFrom { results ->
          results.map { record -> record[MONITORING_PLOT_OVERLAPS.OVERLAPS_PLOT_ID]!! }.toSet()
        }

internal val monitoringPlotSpeciesMultiset = run {
  val plotTotals = OBSERVED_PLOT_SPECIES_TOTALS.`as`("plot_totals")

  with(plotTotals) {
    observationSpeciesTotalsMultiset(
        DSL.select(
                DSL.coalesce(CERTAINTY_ID, RecordedSpeciesCertainty.Known),
                DSL.coalesce(
                    SPECIES_ID,
                    PLOT_T0_DENSITIES.SPECIES_ID,
                    STRATUM_T0_TEMP_DENSITIES.SPECIES_ID,
                ),
                SPECIES_NAME,
                DSL.coalesce(TOTAL_LIVE, 0),
                DSL.coalesce(TOTAL_DEAD, 0),
                DSL.coalesce(TOTAL_EXISTING, 0),
                DSL.coalesce(PERMANENT_LIVE, 0),
                DSL.coalesce(
                    SURVIVAL_RATE,
                    DSL.`when`(
                        PLOT_T0_DENSITIES.PLOT_DENSITY.isNotNull.or(
                            STRATUM_T0_TEMP_DENSITIES.STRATUM_DENSITY.isNotNull
                        ),
                        DSL.inline(BigDecimal.ZERO),
                    ),
                ),
                DSL.case_()
                    .`when`(
                        OBSERVATION_PLOTS.IS_PERMANENT,
                        PLOT_T0_DENSITIES.PLOT_DENSITY,
                    )
                    .`when`(
                        MONITORING_PLOTS.plantingSites.SURVIVAL_RATE_INCLUDES_TEMP_PLOTS.eq(true)
                            .and(OBSERVATION_PLOTS.IS_PERMANENT.eq(false)),
                        STRATUM_T0_TEMP_DENSITIES.STRATUM_DENSITY,
                    )
                    .else_(null as BigDecimal?),
                DSL.coalesce(TOTAL_LIVE, 0),
            )
            .from(
                plotTotals.where(
                    OBSERVATION_ID.eq(OBSERVATIONS.ID)
                        .and(MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
                )
            )
            // full outer join because we want survival rate to be 0 if a species wasn't
            // observed but has t0 density data set
            .fullOuterJoin(PLOT_T0_DENSITIES)
            .on(
                PLOT_T0_DENSITIES.MONITORING_PLOT_ID.eq(MONITORING_PLOT_ID)
                    .and(PLOT_T0_DENSITIES.SPECIES_ID.eq(SPECIES_ID))
                    .and(OBSERVATION_PLOTS.IS_PERMANENT.eq(true))
            )
            .fullOuterJoin(STRATUM_T0_TEMP_DENSITIES)
            .on(
                STRATUM_T0_TEMP_DENSITIES.STRATUM_ID.eq(
                        OBSERVATION_PLOTS.monitoringPlotHistories.substratumHistories
                            .stratumHistories
                            .STRATUM_ID
                    )
                    .and(STRATUM_T0_TEMP_DENSITIES.SPECIES_ID.eq(SPECIES_ID))
                    .and(OBSERVATION_PLOTS.IS_PERMANENT.eq(false))
                    .and(MONITORING_PLOTS.IS_AD_HOC.eq(false))
            )
            .where(
                MONITORING_PLOT_ID.isNotNull
                    .or(
                        OBSERVATION_PLOTS.IS_PERMANENT.eq(true)
                            .and(PLOT_T0_DENSITIES.MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
                    )
                    .or(
                        MONITORING_PLOT_ID.isNull
                            .and(OBSERVATION_PLOTS.IS_PERMANENT.eq(false))
                            .and(MONITORING_PLOTS.IS_AD_HOC.eq(false))
                            .and(
                                STRATUM_T0_TEMP_DENSITIES.STRATUM_ID.eq(
                                    OBSERVATION_PLOTS.monitoringPlotHistories.substratumHistories
                                        .stratumHistories
                                        .STRATUM_ID
                                )
                            )
                    )
            )
            .and(OBSERVATION_PLOTS.STATUS_ID.eq(ObservationPlotStatus.Completed))
            .orderBy(SPECIES_ID, SPECIES_NAME),
        plotTotals,
        MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID)
            .and(OBSERVATION_PLOTS.STATUS_ID.eq(ObservationPlotStatus.Completed)),
    )
  }
}

/**
 * The individual plants recorded in a monitoring plot, in the order they were submitted. Always
 * empty for observations that don't use recorded plants, even if they have recorded trees.
 */
internal val recordedPlantsMultiset =
    with(RECORDED_TREES) {
      DSL.multiset(
              DSL.select(
                      ID,
                      IS_DEAD,
                      PLANT_ORIGIN_ID,
                      OBSERVATION_BIOMASS_SPECIES.SCIENTIFIC_NAME,
                      OBSERVATION_BIOMASS_SPECIES.SPECIES_ID,
                      recordedTreesGpsCoordinatesField,
                  )
                  .from(this)
                  .join(OBSERVATION_BIOMASS_SPECIES)
                  .on(BIOMASS_SPECIES_ID.eq(OBSERVATION_BIOMASS_SPECIES.ID))
                  .and(OBSERVATION_ID.eq(OBSERVATION_BIOMASS_SPECIES.OBSERVATION_ID))
                  .where(OBSERVATION_ID.eq(OBSERVATIONS.ID))
                  .and(MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
                  .and(OBSERVATIONS.usesRecordedPlants)
                  .orderBy(TREE_NUMBER)
          )
          .convertFrom { results ->
            results.map { record ->
              val species =
                  RecordedSpeciesKey.forPlant(
                      record[OBSERVATION_BIOMASS_SPECIES.SPECIES_ID],
                      record[OBSERVATION_BIOMASS_SPECIES.SCIENTIFIC_NAME],
                  )

              RecordedPlantModel(
                  certainty = species.certainty,
                  gpsCoordinates =
                      record[recordedTreesGpsCoordinatesField.asNonNullable()] as Point,
                  id = record[ID.asNonNullable()],
                  speciesId = species.id,
                  speciesName = species.name,
                  status =
                      when {
                        record[PLANT_ORIGIN_ID] == PlantOrigin.PreExisting ->
                            RecordedPlantStatus.Existing
                        record[IS_DEAD.asNonNullable()] -> RecordedPlantStatus.Dead
                        else -> RecordedPlantStatus.Live
                      },
              )
            }
          }
    }

internal val monitoringPlotsBoundaryField = MONITORING_PLOTS.BOUNDARY.forMultiset()

internal fun substratumSpeciesMultiset(): Field<List<ObservationSpeciesResultsModel>> {
  val substratumTotals = OBSERVED_SUBSTRATUM_SPECIES_TOTALS.`as`("substratum_totals")
  val permanentSubstratumT0 =
      with(PLOT_T0_DENSITIES) {
        DSL.select(
                MONITORING_PLOT_HISTORIES.SUBSTRATUM_ID,
                SPECIES_ID,
                DSL.sum(PLOT_DENSITY).`as`("plot_density"),
            )
            .from(this)
            .join(MONITORING_PLOT_HISTORIES)
            .on(MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID.eq(MONITORING_PLOT_ID))
            .where(plotHasCompletedObservations(MONITORING_PLOT_ID, true))
            .and(observationIdForPlot(MONITORING_PLOT_ID, OBSERVATIONS.ID, true).isNotNull)
            .and(MONITORING_PLOT_HISTORIES.PLANTING_SITE_HISTORY_ID.eq(PLANTING_SITE_HISTORIES.ID))
            .groupBy(MONITORING_PLOT_HISTORIES.SUBSTRATUM_ID, SPECIES_ID)
            .asTable()
      }

  val tempSubstratumT0 =
      with(MONITORING_PLOT_HISTORIES) {
        DSL.select(
                SUBSTRATUM_ID,
                STRATUM_T0_TEMP_DENSITIES.SPECIES_ID,
                DSL.sum(STRATUM_T0_TEMP_DENSITIES.STRATUM_DENSITY).`as`("plot_density"),
            )
            .from(this)
            .join(STRATUM_T0_TEMP_DENSITIES)
            .on(
                STRATUM_T0_TEMP_DENSITIES.STRATUM_ID.eq(
                    substratumHistories.stratumHistories.STRATUM_ID
                )
            )
            .where(plotHasCompletedObservations(MONITORING_PLOT_ID, false))
            .and(observationIdForPlot(MONITORING_PLOT_ID, OBSERVATIONS.ID, false).isNotNull)
            .and(PLANTING_SITE_HISTORY_ID.eq(PLANTING_SITE_HISTORIES.ID))
            .and(plantingSites.SURVIVAL_RATE_INCLUDES_TEMP_PLOTS.eq(true))
            .and(monitoringPlots.IS_AD_HOC.eq(false))
            .groupBy(SUBSTRATUM_ID, STRATUM_T0_TEMP_DENSITIES.SPECIES_ID)
            .asTable()
      }

  val permSubstratumCol =
      permanentSubstratumT0.field(
          "substratum_id",
          SQLDataType.BIGINT.asConvertedDataType(SubstratumIdConverter()),
      )!!
  val permSpeciesCol =
      permanentSubstratumT0.field(
          "species_id",
          SQLDataType.BIGINT.asConvertedDataType(SpeciesIdConverter()),
      )!!
  val permDensityCol = permanentSubstratumT0.field("plot_density", BigDecimal::class.java)!!

  val tempSubstratumCol =
      tempSubstratumT0.field(
          "substratum_id",
          SQLDataType.BIGINT.asConvertedDataType(SubstratumIdConverter()),
      )!!
  val tempSpeciesCol =
      tempSubstratumT0.field(
          "species_id",
          SQLDataType.BIGINT.asConvertedDataType(SpeciesIdConverter()),
      )!!
  val tempDensityCol = tempSubstratumT0.field("plot_density", BigDecimal::class.java)!!

  return with(substratumTotals) {
    observationSpeciesTotalsMultiset(
        DSL.select(
                DSL.coalesce(CERTAINTY_ID, RecordedSpeciesCertainty.Known),
                DSL.coalesce(SPECIES_ID, permSpeciesCol, tempSpeciesCol),
                SPECIES_NAME,
                DSL.coalesce(TOTAL_LIVE, 0),
                DSL.coalesce(TOTAL_DEAD, 0),
                DSL.coalesce(TOTAL_EXISTING, 0),
                DSL.coalesce(PERMANENT_LIVE, 0),
                DSL.coalesce(
                    SURVIVAL_RATE,
                    DSL.`when`(
                        DSL.coalesce(permDensityCol, tempDensityCol).isNotNull,
                        BigDecimal.ZERO,
                    ),
                ),
                DSL.coalesce(permDensityCol.plus(tempDensityCol), permDensityCol, tempDensityCol),
                DSL.coalesce(TOTAL_LIVE, 0),
            )
            .from(substratumTotals.where(OBSERVATION_ID.eq(OBSERVATIONS.ID)))
            // full outer join because we want survival rate to be 0 if a species wasn't observed
            // but has t0 density data set
            .fullOuterJoin(permanentSubstratumT0)
            .on(permSubstratumCol.eq(SUBSTRATUM_ID).and(permSpeciesCol.eq(SPECIES_ID)))
            .fullOuterJoin(tempSubstratumT0)
            // Match against the permanent t0 row too, so a species with both permanent and
            // temporary t0 data but no observed totals row comes out as a single row.
            .on(
                tempSubstratumCol
                    .eq(DSL.coalesce(SUBSTRATUM_ID, permSubstratumCol))
                    .and(tempSpeciesCol.eq(DSL.coalesce(SPECIES_ID, permSpeciesCol)))
            )
            .where(
                SUBSTRATUM_HISTORY_ID.eq(SUBSTRATUM_HISTORIES.ID)
                    .or(permSubstratumCol.eq(SUBSTRATUM_HISTORIES.SUBSTRATUM_ID))
                    .or(tempSubstratumCol.eq(SUBSTRATUM_HISTORIES.SUBSTRATUM_ID))
            )
            .orderBy(SPECIES_ID, SPECIES_NAME),
        substratumTotals,
        SUBSTRATUM_HISTORY_ID.eq(SUBSTRATUM_HISTORIES.ID),
    )
  }
}

internal fun stratumSpeciesMultiset(): Field<List<ObservationSpeciesResultsModel>> {
  val stratumTotals = OBSERVED_STRATUM_SPECIES_TOTALS.`as`("stratum_totals")
  val stratumHistoryAlias = STRATUM_HISTORIES.`as`("stratum_histories_2")
  val permStratumT0 =
      with(PLOT_T0_DENSITIES) {
        DSL.select(
                stratumHistoryAlias.STRATUM_ID,
                SPECIES_ID,
                DSL.sum(PLOT_DENSITY).`as`("plot_density"),
            )
            .from(this)
            .join(MONITORING_PLOT_HISTORIES)
            .on(MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID.eq(MONITORING_PLOT_ID))
            .join(SUBSTRATUM_HISTORIES)
            .on(SUBSTRATUM_HISTORIES.ID.eq(MONITORING_PLOT_HISTORIES.SUBSTRATUM_HISTORY_ID))
            .join(stratumHistoryAlias)
            .on(stratumHistoryAlias.ID.eq(SUBSTRATUM_HISTORIES.STRATUM_HISTORY_ID))
            .where(plotHasCompletedObservations(MONITORING_PLOT_ID, true))
            .and(observationIdForPlot(MONITORING_PLOT_ID, OBSERVATIONS.ID, true).isNotNull)
            .and(MONITORING_PLOT_HISTORIES.PLANTING_SITE_HISTORY_ID.eq(PLANTING_SITE_HISTORIES.ID))
            .groupBy(stratumHistoryAlias.STRATUM_ID, SPECIES_ID)
            .asTable()
      }

  val tempStratumT0 =
      with(MONITORING_PLOT_HISTORIES) {
        DSL.select(
                substratumHistories.stratumHistories.STRATUM_ID,
                STRATUM_T0_TEMP_DENSITIES.SPECIES_ID,
                DSL.sum(STRATUM_T0_TEMP_DENSITIES.STRATUM_DENSITY).`as`("plot_density"),
            )
            .from(this)
            .join(SUBSTRATUM_HISTORIES)
            .on(SUBSTRATUM_HISTORIES.ID.eq(SUBSTRATUM_HISTORY_ID))
            .join(STRATUM_T0_TEMP_DENSITIES)
            .on(
                STRATUM_T0_TEMP_DENSITIES.STRATUM_ID.eq(
                    substratumHistories.stratumHistories.STRATUM_ID
                )
            )
            .where(plotHasCompletedObservations(MONITORING_PLOT_ID, false))
            .and(observationIdForPlot(MONITORING_PLOT_ID, OBSERVATIONS.ID, false).isNotNull)
            .and(PLANTING_SITE_HISTORY_ID.eq(PLANTING_SITE_HISTORIES.ID))
            .and(plantingSites.SURVIVAL_RATE_INCLUDES_TEMP_PLOTS.eq(true))
            .and(monitoringPlots.IS_AD_HOC.eq(false))
            .groupBy(
                substratumHistories.stratumHistories.STRATUM_ID,
                STRATUM_T0_TEMP_DENSITIES.SPECIES_ID,
            )
            .asTable()
      }

  val permStratumCol =
      permStratumT0.field(
          "stratum_id",
          SQLDataType.BIGINT.asConvertedDataType(StratumIdConverter()),
      )!!
  val permSpeciesCol =
      permStratumT0.field(
          "species_id",
          SQLDataType.BIGINT.asConvertedDataType(SpeciesIdConverter()),
      )!!
  val permDensityCol = permStratumT0.field("plot_density", BigDecimal::class.java)!!

  val tempStratumCol =
      tempStratumT0.field(
          "stratum_id",
          SQLDataType.BIGINT.asConvertedDataType(StratumIdConverter()),
      )!!
  val tempSpeciesCol =
      tempStratumT0.field(
          "species_id",
          SQLDataType.BIGINT.asConvertedDataType(SpeciesIdConverter()),
      )!!
  val tempDensityCol = tempStratumT0.field("plot_density", BigDecimal::class.java)!!

  val latestLiveField =
      with(OBSERVED_SUBSTRATUM_SPECIES_TOTALS) {
        DSL.field(
            DSL.select(DSL.sum(DSL.coalesce(TOTAL_LIVE, 0)).cast(SQLDataType.INTEGER))
                .from(SUBSTRATA)
                .join(this)
                .on(SUBSTRATUM_ID.eq(SUBSTRATA.ID))
                .where(
                    SUBSTRATA.STRATUM_ID.eq(stratumTotals.STRATUM_ID)
                        .and(SPECIES_ID.eq(stratumTotals.SPECIES_ID))
                )
                .and(
                    OBSERVATION_ID.eq(
                        latestObservationForSubstratumField(
                            stratumTotals.OBSERVATION_ID,
                            SUBSTRATUM_ID,
                        )
                    )
                )
        )
      }

  return with(stratumTotals) {
    observationSpeciesTotalsMultiset(
        DSL.select(
                DSL.coalesce(CERTAINTY_ID, RecordedSpeciesCertainty.Known),
                DSL.coalesce(SPECIES_ID, permSpeciesCol, tempSpeciesCol),
                SPECIES_NAME,
                DSL.coalesce(TOTAL_LIVE, 0),
                DSL.coalesce(TOTAL_DEAD, 0),
                DSL.coalesce(TOTAL_EXISTING, 0),
                DSL.coalesce(PERMANENT_LIVE, 0),
                DSL.coalesce(
                    SURVIVAL_RATE,
                    DSL.`when`(
                        DSL.coalesce(permDensityCol, tempDensityCol).isNotNull,
                        BigDecimal.ZERO,
                    ),
                ),
                DSL.coalesce(permDensityCol.plus(tempDensityCol), permDensityCol, tempDensityCol),
                DSL.coalesce(latestLiveField, 0),
            )
            .from(stratumTotals.where(OBSERVATION_ID.eq(OBSERVATIONS.ID)))
            // full outer join because we want survival rate to be 0 if a species wasn't observed
            // but has t0 density data set
            .fullOuterJoin(permStratumT0)
            .on(permStratumCol.eq(STRATUM_ID).and(permSpeciesCol.eq(SPECIES_ID)))
            .fullOuterJoin(tempStratumT0)
            // Match against the permanent t0 row too, so a species with both permanent and
            // temporary t0 data but no observed totals row comes out as a single row.
            .on(
                tempStratumCol
                    .eq(DSL.coalesce(STRATUM_ID, permStratumCol))
                    .and(tempSpeciesCol.eq(DSL.coalesce(SPECIES_ID, permSpeciesCol)))
            )
            .where(
                STRATUM_HISTORY_ID.eq(STRATUM_HISTORIES.ID)
                    .or(permStratumCol.eq(STRATUM_HISTORIES.STRATUM_ID))
                    .or(tempStratumCol.eq(STRATUM_HISTORIES.STRATUM_ID))
            )
            .orderBy(SPECIES_ID, SPECIES_NAME),
        stratumTotals,
        STRATUM_HISTORY_ID.eq(STRATUM_HISTORIES.ID),
    )
  }
}

internal val stratumPlantingCompletedField =
    DSL.field(
        DSL.notExists(
            DSL.selectOne()
                .from(SUBSTRATA)
                .where(SUBSTRATA.STRATUM_ID.eq(STRATUM_HISTORIES.STRATUM_ID))
                .and(
                    SUBSTRATA.PLANTING_COMPLETED_TIME.gt(OBSERVATIONS.COMPLETED_TIME)
                        .or(SUBSTRATA.PLANTING_COMPLETED_TIME.isNull)
                )
        )
    )

internal fun plantingSiteSpeciesMultiset(): Field<List<ObservationSpeciesResultsModel>> {
  val siteTotals = OBSERVED_SITE_SPECIES_TOTALS.`as`("site_totals")
  val permSiteT0 =
      with(PLOT_T0_DENSITIES) {
        DSL.select(
                MONITORING_PLOT_HISTORIES.PLANTING_SITE_ID,
                SPECIES_ID,
                DSL.sum(PLOT_DENSITY).`as`("plot_density"),
            )
            .from(this)
            .join(MONITORING_PLOT_HISTORIES)
            .on(MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID.eq(MONITORING_PLOT_ID))
            .where(plotHasCompletedObservations(MONITORING_PLOT_ID, true))
            .and(observationIdForPlot(MONITORING_PLOT_ID, OBSERVATIONS.ID, true).isNotNull)
            .and(MONITORING_PLOT_HISTORIES.PLANTING_SITE_HISTORY_ID.eq(PLANTING_SITE_HISTORIES.ID))
            .groupBy(MONITORING_PLOT_HISTORIES.PLANTING_SITE_ID, SPECIES_ID)
            .asTable()
      }

  val tempSiteT0 =
      with(MONITORING_PLOT_HISTORIES) {
        DSL.select(
                plantingSiteHistories.plantingSites.ID.`as`("planting_site_id"),
                STRATUM_T0_TEMP_DENSITIES.SPECIES_ID,
                DSL.sum(STRATUM_T0_TEMP_DENSITIES.STRATUM_DENSITY).`as`("plot_density"),
            )
            .from(this)
            .join(STRATUM_T0_TEMP_DENSITIES)
            .on(
                STRATUM_T0_TEMP_DENSITIES.STRATUM_ID.eq(
                    substratumHistories.stratumHistories.STRATUM_ID
                )
            )
            .join(MONITORING_PLOTS)
            .on(MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
            .where(plotHasCompletedObservations(MONITORING_PLOT_ID, false))
            .and(observationIdForPlot(MONITORING_PLOT_ID, OBSERVATIONS.ID, false).isNotNull)
            .and(PLANTING_SITE_HISTORY_ID.eq(PLANTING_SITE_HISTORIES.ID))
            .and(plantingSites.SURVIVAL_RATE_INCLUDES_TEMP_PLOTS.eq(true))
            .and(MONITORING_PLOTS.IS_AD_HOC.eq(false))
            .groupBy(
                plantingSiteHistories.plantingSites.ID,
                STRATUM_T0_TEMP_DENSITIES.SPECIES_ID,
            )
            .asTable()
      }

  val permSiteCol =
      permSiteT0.field(
          "planting_site_id",
          SQLDataType.BIGINT.asConvertedDataType(PlantingSiteIdConverter()),
      )!!
  val permSpeciesCol =
      permSiteT0.field(
          "species_id",
          SQLDataType.BIGINT.asConvertedDataType(SpeciesIdConverter()),
      )!!
  val permDensityCol = permSiteT0.field("plot_density", BigDecimal::class.java)!!

  val tempSiteCol =
      tempSiteT0.field(
          "planting_site_id",
          SQLDataType.BIGINT.asConvertedDataType(PlantingSiteIdConverter()),
      )!!
  val tempSpeciesCol =
      tempSiteT0.field(
          "species_id",
          SQLDataType.BIGINT.asConvertedDataType(SpeciesIdConverter()),
      )!!
  val tempDensityCol = tempSiteT0.field("plot_density", BigDecimal::class.java)!!

  val latestLiveField =
      with(OBSERVED_SUBSTRATUM_SPECIES_TOTALS) {
        DSL.field(
            DSL.select(DSL.sum(DSL.coalesce(TOTAL_LIVE, 0)).cast(SQLDataType.INTEGER))
                .from(SUBSTRATA)
                .join(this)
                .on(SUBSTRATUM_ID.eq(SUBSTRATA.ID))
                .where(
                    SUBSTRATA.PLANTING_SITE_ID.eq(siteTotals.PLANTING_SITE_ID)
                        .and(
                            SPECIES_ID.eq(siteTotals.SPECIES_ID)
                                .or(
                                    SPECIES_ID.isNull
                                        .and(siteTotals.SPECIES_ID.isNull)
                                        .and(CERTAINTY_ID.eq(RecordedSpeciesCertainty.Other))
                                        .and(
                                            siteTotals.CERTAINTY_ID.eq(
                                                RecordedSpeciesCertainty.Other
                                            )
                                        )
                                )
                        )
                )
                .and(
                    OBSERVATION_ID.eq(
                        latestObservationForSubstratumField(
                            siteTotals.OBSERVATION_ID,
                            SUBSTRATUM_ID,
                        )
                    )
                )
        )
      }

  return with(siteTotals) {
    observationSpeciesTotalsMultiset(
        DSL.select(
                DSL.coalesce(CERTAINTY_ID, RecordedSpeciesCertainty.Known),
                DSL.coalesce(SPECIES_ID, permSpeciesCol, tempSpeciesCol),
                SPECIES_NAME,
                DSL.coalesce(TOTAL_LIVE, 0),
                DSL.coalesce(TOTAL_DEAD, 0),
                DSL.coalesce(TOTAL_EXISTING, 0),
                DSL.coalesce(PERMANENT_LIVE, 0),
                DSL.coalesce(
                    SURVIVAL_RATE,
                    DSL.`when`(
                        DSL.coalesce(permDensityCol, tempDensityCol).isNotNull,
                        BigDecimal.ZERO,
                    ),
                ),
                DSL.coalesce(permDensityCol.plus(tempDensityCol), permDensityCol, tempDensityCol),
                DSL.coalesce(latestLiveField, 0),
            )
            .from(siteTotals.where(OBSERVATION_ID.eq(OBSERVATIONS.ID)))
            // full outer join because we want survival rate to be 0 if a species wasn't observed
            // but has t0 density data set
            .fullOuterJoin(permSiteT0)
            .on(permSiteCol.eq(PLANTING_SITE_ID).and(permSpeciesCol.eq(SPECIES_ID)))
            .fullOuterJoin(tempSiteT0)
            // Match against the permanent t0 row too, so a species with both permanent and
            // temporary t0 data but no observed totals row comes out as a single row.
            .on(
                tempSiteCol
                    .eq(DSL.coalesce(PLANTING_SITE_ID, permSiteCol))
                    .and(tempSpeciesCol.eq(DSL.coalesce(SPECIES_ID, permSpeciesCol)))
            )
            .where(
                PLANTING_SITE_HISTORY_ID.eq(PLANTING_SITE_HISTORIES.ID)
                    .or(permSiteCol.eq(PLANTING_SITE_HISTORIES.PLANTING_SITE_ID))
                    .or(tempSiteCol.eq(PLANTING_SITE_HISTORIES.PLANTING_SITE_ID))
            )
            .orderBy(SPECIES_ID, SPECIES_NAME),
        siteTotals,
        PLANTING_SITE_HISTORY_ID.eq(PLANTING_SITE_HISTORIES.ID),
    )
  }
}
