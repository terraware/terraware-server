package com.terraformation.backend.tracking.db

import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.default_schema.tables.references.EVENT_LOG
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationPlotStatus
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlotCountRecommendationResolution
import com.terraformation.backend.db.tracking.PlotSelectionMode
import com.terraformation.backend.db.tracking.StratumHistoryId
import com.terraformation.backend.db.tracking.tables.records.ObservationStratumVariabilityRecord
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOT_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_STRATUM_VARIABILITY
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_PLOT_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.STRATUM_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.STRATUM_PLOT_SELECTION_PARAMETERS
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATUM_HISTORIES
import com.terraformation.backend.log.perClassLogger
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEvent
import com.terraformation.backend.tracking.model.ExistingObservationModel
import com.terraformation.backend.tracking.model.MeasuredVariability
import com.terraformation.backend.tracking.model.PlausibleVariabilityRange
import com.terraformation.backend.tracking.model.RecommendedPlotCountRange
import com.terraformation.backend.tracking.model.VariabilityCalculator
import com.terraformation.backend.util.SQUARE_METERS_PER_HECTARE
import java.math.BigDecimal
import java.time.Instant
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.SortOrder
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType

/** Records variability within the observation completion and merge transactions. */
internal class ObservationVariabilityStore(private val dslContext: DSLContext) {
  private val log = perClassLogger()

  private val plotStratum = STRATUM_HISTORIES.`as`("plot_stratum")
  private val plotsWithStratumHistory =
      OBSERVATION_PLOTS.join(MONITORING_PLOTS)
          .on(MONITORING_PLOTS.ID.eq(OBSERVATION_PLOTS.MONITORING_PLOT_ID))
          .join(MONITORING_PLOT_HISTORIES)
          .on(MONITORING_PLOT_HISTORIES.ID.eq(OBSERVATION_PLOTS.MONITORING_PLOT_HISTORY_ID))
          .join(SUBSTRATUM_HISTORIES)
          .on(SUBSTRATUM_HISTORIES.ID.eq(MONITORING_PLOT_HISTORIES.SUBSTRATUM_HISTORY_ID))
          .join(plotStratum)
          .on(plotStratum.ID.eq(SUBSTRATUM_HISTORIES.STRATUM_HISTORY_ID))
          // Replacement and merged plots may have been assigned under a different map.
          .join(STRATUM_HISTORIES)
          .on(STRATUM_HISTORIES.STABLE_ID.eq(plotStratum.STABLE_ID))

  /** Record results while the completing transaction still holds the planting site lock. */
  fun recordVariability(observationId: ObservationId) {
    val snapshots =
        calculateSnapshots(
            observationId,
            OBSERVATIONS.STATE_ID.`in`(ObservationState.InProgress, ObservationState.Overdue),
        )
    dslContext.batchInsert(snapshots).execute()
  }

  fun fetchAffectedStrata(
      sourceObservationId: ObservationId,
      target: ExistingObservationModel,
      incomingPlotIds: Set<MonitoringPlotId>,
  ): Set<StratumHistoryId> =
      dslContext
          .selectDistinct(STRATUM_HISTORIES.ID)
          .from(plotsWithStratumHistory)
          .where(STRATUM_HISTORIES.PLANTING_SITE_HISTORY_ID.eq(target.plantingSiteHistoryId))
          .and(OBSERVATION_PLOTS.OBSERVATION_ID.`in`(sourceObservationId, target.id))
          .and(OBSERVATION_PLOTS.MONITORING_PLOT_ID.`in`(incomingPlotIds))
          .and(MONITORING_PLOTS.IS_AD_HOC.isFalse)
          .fetchSet(STRATUM_HISTORIES.ID.asNonNullable())

  fun refreshSnapshots(
      observationId: ObservationId,
      completedTime: Instant,
      stratumHistoryIds: Set<StratumHistoryId>,
  ) {
    val snapshots = calculateSnapshots(observationId, STRATUM_HISTORIES.ID.`in`(stratumHistoryIds))
    with(OBSERVATION_STRATUM_VARIABILITY) {
      val matchingSnapshots =
          OBSERVATION_ID.eq(observationId).and(STRATUM_HISTORY_ID.`in`(stratumHistoryIds))
      val previous =
          dslContext.selectFrom(this).where(matchingSnapshots).fetchMap(STRATUM_HISTORY_ID)
      snapshots.forEach { snapshot ->
        val stratumHistoryId = snapshot.stratumHistoryId!!
        val previousSnapshot = previous[stratumHistoryId]
        val settingsCutoff =
            if (
                previousSnapshot?.recommendationResolutionId ==
                    PlotCountRecommendationResolution.Accepted
            ) {
              maxOf(completedTime, previousSnapshot.resolvedTime!!)
            } else {
              completedTime
            }
        val settingsChange =
            findSettingsChange(stratumHistoryId, EVENT_LOG.CREATED_TIME.gt(settingsCutoff))
        if (previousSnapshot != null) {
          snapshot.configuredPlotCountAtCompletion =
              previousSnapshot.configuredPlotCountAtCompletion
        } else if (settingsChange != null) {
          val settingsAtCompletion =
              findSettingsChange(stratumHistoryId, EVENT_LOG.CREATED_TIME.le(completedTime))
          val firstChangeAfterCompletion =
              if (settingsAtCompletion == null) {
                findSettingsChange(
                    stratumHistoryId,
                    EVENT_LOG.CREATED_TIME.gt(completedTime),
                    SortOrder.ASC,
                )
              } else {
                null
              }
          snapshot.configuredPlotCountAtCompletion =
              settingsAtCompletion?.value3()
                  ?: firstChangeAfterCompletion?.value4()
                  ?: snapshot.configuredPlotCountAtCompletion
        }
        if (settingsChange != null) {
          if (snapshot.recommendedPlotCount != null) {
            snapshot.recommendationResolutionId = PlotCountRecommendationResolution.SettingsChanged
            snapshot.resolvedBy = settingsChange.value1()
            snapshot.resolvedTime = settingsChange.value2()
          }
        } else if (previousSnapshot != null) {
          when (previousSnapshot.recommendationResolutionId) {
            PlotCountRecommendationResolution.Accepted,
            PlotCountRecommendationResolution.Dismissed -> {
              snapshot.recommendationResolutionId = previousSnapshot.recommendationResolutionId
              snapshot.resolvedBy = previousSnapshot.resolvedBy
              snapshot.resolvedTime = previousSnapshot.resolvedTime
            }
            else -> Unit
          }
        }
      }

      dslContext.deleteFrom(this).where(matchingSnapshots).execute()
      dslContext.batchInsert(snapshots).execute()
    }
  }

  private fun findSettingsChange(
      stratumHistoryId: StratumHistoryId,
      timeCondition: Condition,
      order: SortOrder = SortOrder.DESC,
  ) =
      with(EVENT_LOG) {
        val stratumId = DSL.jsonbGetAttributeAsText(PAYLOAD, "stratumId").cast(SQLDataType.BIGINT)
        val permanentPlots =
            DSL.jsonbGetAttributeAsText(PAYLOAD, "numPermanentPlots").cast(SQLDataType.BIGINT)
        val temporaryPlots =
            DSL.jsonbGetAttributeAsText(PAYLOAD, "numTemporaryPlots").cast(SQLDataType.BIGINT)
        val changedFrom = DSL.jsonbGetAttribute(PAYLOAD, "changedFrom")
        val previousPermanentPlots =
            DSL.jsonbGetAttributeAsText(changedFrom, "numPermanentPlots").cast(SQLDataType.BIGINT)
        val previousTemporaryPlots =
            DSL.jsonbGetAttributeAsText(changedFrom, "numTemporaryPlots").cast(SQLDataType.BIGINT)
        dslContext
            .select(
                CREATED_BY,
                CREATED_TIME,
                permanentPlots.plus(temporaryPlots),
                DSL.`when`(
                    previousPermanentPlots.isNotNull.or(previousTemporaryPlots.isNotNull),
                    DSL.coalesce(previousPermanentPlots, permanentPlots)
                        .plus(DSL.coalesce(previousTemporaryPlots, temporaryPlots)),
                ),
            )
            .from(this)
            .join(STRATUM_HISTORIES)
            .on(stratumId.eq(STRATUM_HISTORIES.STRATUM_ID.cast(SQLDataType.BIGINT)))
            .where(STRATUM_HISTORIES.ID.eq(stratumHistoryId))
            .and(EVENT_CLASS.eq(StratumPlotSelectionSettingsChangedEvent::class.java.name))
            .and(
                DSL.jsonbGetAttributeAsText(PAYLOAD, "observationType")
                    .eq(ObservationType.Monitoring.jsonValue)
            )
            .and(DSL.jsonbGetAttributeAsText(PAYLOAD, "_historical").isDistinctFrom("true"))
            .and(timeCondition)
            .orderBy(CREATED_TIME.sort(order), ID.sort(order))
            .limit(1)
            .fetchOne()
      }

  private fun calculateSnapshots(
      observationId: ObservationId,
      condition: Condition,
  ): List<ObservationStratumVariabilityRecord> {
    val liveCount =
        with(OBSERVED_PLOT_SPECIES_TOTALS) {
          DSL.field(
              DSL.select(DSL.coalesce(DSL.sum(TOTAL_LIVE), DSL.inline(BigDecimal.ZERO)))
                  .from(this)
                  .where(OBSERVATION_ID.eq(OBSERVATION_PLOTS.OBSERVATION_ID))
                  .and(MONITORING_PLOT_ID.eq(OBSERVATION_PLOTS.MONITORING_PLOT_ID))
          )
        }

    val plotsByStratum =
        dslContext
            .select(
                STRATUM_HISTORIES.ID,
                OBSERVATION_PLOTS.STATUS_ID,
                MONITORING_PLOTS.SIZE_METERS,
                liveCount,
                STRATUM_PLOT_SELECTION_PARAMETERS.PLOT_SELECTION_MODE_ID,
                STRATUM_PLOT_SELECTION_PARAMETERS.STUDENTS_T,
                STRATUM_PLOT_SELECTION_PARAMETERS.ERROR_MARGIN,
                STRATUM_PLOT_SELECTION_PARAMETERS.NUM_PERMANENT_PLOTS,
                STRATUM_PLOT_SELECTION_PARAMETERS.NUM_TEMPORARY_PLOTS,
            )
            .from(plotsWithStratumHistory)
            .join(OBSERVATIONS)
            .on(
                OBSERVATION_PLOTS.OBSERVATION_ID.eq(OBSERVATIONS.ID),
                STRATUM_HISTORIES.PLANTING_SITE_HISTORY_ID.eq(
                    OBSERVATIONS.PLANTING_SITE_HISTORY_ID
                ),
            )
            .leftJoin(STRATUM_PLOT_SELECTION_PARAMETERS)
            .on(
                STRATUM_PLOT_SELECTION_PARAMETERS.STRATUM_ID.eq(STRATUM_HISTORIES.STRATUM_ID),
                STRATUM_PLOT_SELECTION_PARAMETERS.OBSERVATION_TYPE_ID.eq(
                    ObservationType.Monitoring
                ),
            )
            .where(OBSERVATIONS.ID.eq(observationId))
            .and(condition)
            .and(OBSERVATIONS.IS_AD_HOC.isFalse)
            .and(MONITORING_PLOTS.IS_AD_HOC.isFalse)
            .fetchGroups(STRATUM_HISTORIES.ID.asNonNullable())

    return plotsByStratum.map { (stratumHistoryId, plots) ->
      val settings = plots.first()
      // Filter after grouping so strata with only skipped plots still get a zero-sample snapshot.
      val densities = plots.mapNotNull { plot ->
        if (plot[OBSERVATION_PLOTS.STATUS_ID] != ObservationPlotStatus.Completed) {
          null
        } else {
          val sizeMeters = plot[MONITORING_PLOTS.SIZE_METERS]!!.toDouble()
          val plotArea = sizeMeters * sizeMeters
          plot[liveCount]!!.toDouble() * SQUARE_METERS_PER_HECTARE / plotArea
        }
      }

      val currentPlotCount =
          settings[STRATUM_PLOT_SELECTION_PARAMETERS.NUM_PERMANENT_PLOTS]
              ?.toLong()
              ?.plus(settings[STRATUM_PLOT_SELECTION_PARAMETERS.NUM_TEMPORARY_PLOTS]!!)
      val measurement = VariabilityCalculator.measuredVariability(densities)
      val plausibleRange = measurement?.let(VariabilityCalculator::plausibleRange)
      val plotCountRange =
          if (measurement != null && plausibleRange != null) {
            estimatePlotCounts(
                observationId,
                stratumHistoryId,
                measurement,
                plausibleRange,
                settings[STRATUM_PLOT_SELECTION_PARAMETERS.STUDENTS_T],
                settings[STRATUM_PLOT_SELECTION_PARAMETERS.ERROR_MARGIN],
            )
          } else {
            null
          }
      val recommendation =
          if (
              plotCountRange != null &&
                  currentPlotCount != null &&
                  settings[STRATUM_PLOT_SELECTION_PARAMETERS.PLOT_SELECTION_MODE_ID] !=
                      PlotSelectionMode.Direct
          ) {
            VariabilityCalculator.recommendation(currentPlotCount, plotCountRange)
          } else {
            null
          }

      ObservationStratumVariabilityRecord(
          configuredPlotCountAtCompletion = currentPlotCount,
          estimatedPlotCountBest = plotCountRange?.best?.plotCounts?.deployableTotal,
          estimatedPlotCountHigh = plotCountRange?.high?.plotCounts?.deployableTotal,
          estimatedPlotCountLow = plotCountRange?.low?.plotCounts?.deployableTotal,
          measuredVariability = measurement?.variability,
          observationId = observationId,
          plausibleVariabilityHigh = plausibleRange?.high,
          plausibleVariabilityLow = plausibleRange?.low,
          recommendedPlotCount = recommendation?.estimate?.plotCounts?.deployableTotal,
          sampledPlotCount = densities.size,
          stratumHistoryId = stratumHistoryId,
      )
    }
  }

  private fun estimatePlotCounts(
      observationId: ObservationId,
      stratumHistoryId: StratumHistoryId,
      measurement: MeasuredVariability,
      plausibleRange: PlausibleVariabilityRange,
      studentsT: BigDecimal?,
      errorMargin: BigDecimal?,
  ): RecommendedPlotCountRange? {
    if (
        studentsT == null ||
            studentsT.signum() <= 0 ||
            errorMargin == null ||
            errorMargin.signum() <= 0
    ) {
      return null
    }

    return try {
      VariabilityCalculator.recommendedPlotCountRange(
          measurement,
          plausibleRange,
          studentsT,
          errorMargin,
      )
    } catch (e: ArithmeticException) {
      log.warn(
          "Plot count estimate is out of range for observation $observationId " +
              "and stratum history $stratumHistoryId",
          e,
      )
      null
    }
  }
}
