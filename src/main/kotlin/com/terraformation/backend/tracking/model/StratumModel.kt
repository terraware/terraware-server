package com.terraformation.backend.tracking.model

import com.terraformation.backend.db.StableId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlotPrecisionLevel
import com.terraformation.backend.db.tracking.PlotSelectionMode
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.tracking.model.StratumModel.Companion.DEFAULT_ERROR_MARGIN
import com.terraformation.backend.tracking.model.StratumModel.Companion.DEFAULT_NUM_PERMANENT_PLOTS
import com.terraformation.backend.tracking.model.StratumModel.Companion.DEFAULT_NUM_TEMPORARY_PLOTS
import com.terraformation.backend.tracking.model.StratumModel.Companion.DEFAULT_STUDENTS_T
import com.terraformation.backend.tracking.model.StratumModel.Companion.DEFAULT_VARIANCE
import com.terraformation.backend.util.bufferMeters
import com.terraformation.backend.util.calculateAreaHectares
import com.terraformation.backend.util.coveragePercent
import com.terraformation.backend.util.differenceNullable
import com.terraformation.backend.util.equalsIgnoreScale
import com.terraformation.backend.util.nearlyCoveredBy
import com.terraformation.backend.util.toMultiPolygon
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.Instant
import java.util.Objects
import kotlin.math.max
import kotlin.math.roundToInt
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.MultiPolygon
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.Polygon

data class PermanentPlotPlacementRequest(
    val searchBoundary: MultiPolygon,
    val permanentIndexes: List<Int>,
)

data class PermanentPlotPlacement(
    /** Boundaries of the placed plots, each paired with the permanent index it was placed for. */
    val plots: List<Pair<Polygon, Int>>,
    val spacingMeters: Double,
)

data class StratumPlotCounts(
    val errorMargin: BigDecimal = DEFAULT_ERROR_MARGIN,
    val mode: PlotSelectionMode = PlotSelectionMode.PrecisionLevel,
    val numPermanentPlots: Int = DEFAULT_NUM_PERMANENT_PLOTS,
    val numTemporaryPlots: Int = DEFAULT_NUM_TEMPORARY_PLOTS,
    val plotPrecisionLevel: PlotPrecisionLevel? =
        if (mode == PlotSelectionMode.PrecisionLevel) PlotPrecisionLevel.Medium else null,
    val studentsT: BigDecimal = DEFAULT_STUDENTS_T,
    val variance: BigDecimal = DEFAULT_VARIANCE,
    val customVariance: BigDecimal? =
        if (mode == PlotSelectionMode.Custom) DEFAULT_VARIANCE else null,
) {
  val effectiveVariance: BigDecimal
    get() = customVariance ?: variance

  val variability: BigDecimal
    get() = effectiveVariance.sqrt(MathContext.DECIMAL64)

  val confidenceLevel: ConfidenceLevel?
    get() =
        ConfidenceLevel.entries.firstOrNull { it.plotCountStudentsT.equalsIgnoreScale(studentsT) }

  val expectedPrecision: Double?
    get() = confidenceLevel?.let {
      PlotCountCalculator.expectedPrecision(it, numPermanentPlots + numTemporaryPlots, variability)
    }

  fun applySetting(
      observationType: ObservationType,
      setting: PlotSelectionSetting,
  ): StratumPlotCounts {
    val baseline = observationType == ObservationType.BaselineSurvey
    val parameters =
        when (setting) {
          is PlotSelectionSetting.PrecisionLevel -> {
            copy(
                customVariance = null,
                mode = PlotSelectionMode.PrecisionLevel,
                plotPrecisionLevel = setting.level,
                studentsT = ConfidenceLevel.Ninety.plotCountStudentsT,
                errorMargin = setting.level.targetMarginOfError,
            )
          }
          is PlotSelectionSetting.Custom -> {
            require(setting.targetMarginOfError in BigDecimal("5.0")..BigDecimal("25.0")) {
              "Target margin of error must be between 5.0 and 25.0"
            }
            require(setting.variability in BigDecimal("1.0")..BigDecimal("200.0")) {
              "Variability must be between 1.0 and 200.0"
            }
            require(setting.targetMarginOfError.stripTrailingZeros().scale() <= 1) {
              "Target margin of error must have at most one decimal place"
            }
            require(setting.variability.stripTrailingZeros().scale() <= 1) {
              "Variability must have at most one decimal place"
            }
            copy(
                customVariance = setting.variability.pow(2),
                mode = PlotSelectionMode.Custom,
                plotPrecisionLevel = null,
                studentsT = setting.confidenceLevel.plotCountStudentsT,
                errorMargin = setting.targetMarginOfError,
            )
          }
          is PlotSelectionSetting.Direct -> {
            require(
                if (baseline) setting.numPermanentPlots == 0 else setting.numPermanentPlots >= 1
            ) {
              "Permanent plot count must be ${if (baseline) "zero" else "at least one"}"
            }
            require(setting.numTemporaryPlots >= if (baseline) 1 else 0) {
              "Temporary plot count must be at least ${if (baseline) "one" else "zero"}"
            }
            copy(
                customVariance = null,
                mode = PlotSelectionMode.Direct,
                plotPrecisionLevel = null,
                numPermanentPlots = setting.numPermanentPlots,
                numTemporaryPlots = setting.numTemporaryPlots,
            )
          }
        }
    val result =
        if (setting is PlotSelectionSetting.Direct) {
          parameters
        } else {
          try {
            parameters.recalculatePlotCounts(observationType)
          } catch (e: ArithmeticException) {
            throw IllegalArgumentException("Calculated plot counts exceed supported limits", e)
          }
        }
    require(result.numPermanentPlots <= 10000) { "Permanent plot count must not exceed 10000" }
    require(result.numTemporaryPlots <= 10000) { "Temporary plot count must not exceed 10000" }
    return result
  }

  fun recalculatePlotCounts(observationType: ObservationType): StratumPlotCounts {
    val counts =
        PlotCountCalculator.calculatePlotCountsFromVariance(
            studentsT = studentsT,
            variance = effectiveVariance,
            targetMarginOfError = errorMargin,
        )
    return if (observationType == ObservationType.BaselineSurvey) {
      copy(numPermanentPlots = 0, numTemporaryPlots = counts.total.coerceAtLeast(1))
    } else {
      copy(numPermanentPlots = counts.permanent, numTemporaryPlots = counts.temporary)
    }
  }

  fun hasSameCountSettings(other: StratumPlotCounts) =
      numPermanentPlots == other.numPermanentPlots &&
          numTemporaryPlots == other.numTemporaryPlots &&
          errorMargin.equalsIgnoreScale(other.errorMargin) &&
          studentsT.equalsIgnoreScale(other.studentsT) &&
          effectiveVariance.equalsIgnoreScale(other.effectiveVariance)

  override fun equals(other: Any?) =
      other is StratumPlotCounts &&
          plotPrecisionLevel == other.plotPrecisionLevel &&
          mode == other.mode &&
          customVariance.equalsIgnoreScale(other.customVariance) &&
          variance.equalsIgnoreScale(other.variance) &&
          hasSameCountSettings(other)

  override fun hashCode() =
      Objects.hash(
          plotPrecisionLevel,
          mode,
          customVariance?.stripTrailingZeros(),
          errorMargin.stripTrailingZeros(),
          numPermanentPlots,
          numTemporaryPlots,
          studentsT.stripTrailingZeros(),
          variance.stripTrailingZeros(),
      )
}

data class StratumModel<
    SID : StratumId?,
    SSID : SubstratumId?,
    TIMESTAMP : Instant?,
>(
    val areaHa: BigDecimal,
    val baselinePlotCounts: StratumPlotCounts =
        StratumPlotCounts(
            numPermanentPlots = 0,
            numTemporaryPlots = DEFAULT_NUM_PERMANENT_PLOTS + DEFAULT_NUM_TEMPORARY_PLOTS,
        ),
    val biomassPlotCounts: StratumPlotCounts = StratumPlotCounts(),
    val boundary: MultiPolygon,
    val boundaryModifiedTime: TIMESTAMP,
    val id: SID,
    val initialPlantingDensity: BigDecimal = DEFAULT_INITIAL_PLANTING_DENSITY,
    /** The time of the latest observation, if the stratum has completed observations */
    val latestObservationCompletedTime: Instant? = null,
    /** The ID of the latest observation, if the stratum has completed observations */
    val latestObservationId: ObservationId? = null,
    /** The variability snapshot from the most recent completed plant monitoring observation. */
    val latestObservationVariability: ObservationStratumVariabilityModel? = null,
    val name: String,
    val plantPlotCounts: StratumPlotCounts = StratumPlotCounts(),
    val substrata: List<SubstratumModel<SSID>>,
    val stableId: StableId,
    val targetPlantDensity: BigDecimal? = null,
) {
  /** The larger of the plant and biomass permanent plot counts. */
  val maxPermanentPlots: Int
    get() = max(plantPlotCounts.numPermanentPlots, biomassPlotCounts.numPermanentPlots)

  /** The larger of the plant and biomass temporary plot counts. */
  val maxTemporaryPlots: Int
    get() = max(plantPlotCounts.numTemporaryPlots, biomassPlotCounts.numTemporaryPlots)

  /** Returns the plot count settings for the specified observation type. */
  fun plotCounts(type: ObservationType): StratumPlotCounts =
      when (type) {
        ObservationType.Monitoring -> plantPlotCounts
        ObservationType.BaselineSurvey -> baselinePlotCounts
        ObservationType.BiomassMeasurements -> biomassPlotCounts
      }

  fun withPlotCounts(
      countsByType: Map<ObservationType, StratumPlotCounts>
  ): StratumModel<SID, SSID, TIMESTAMP> =
      copy(
          baselinePlotCounts = countsByType[ObservationType.BaselineSurvey] ?: baselinePlotCounts,
          biomassPlotCounts =
              countsByType[ObservationType.BiomassMeasurements] ?: biomassPlotCounts,
          plantPlotCounts = countsByType[ObservationType.Monitoring] ?: plantPlotCounts,
      )

  /**
   * Chooses a set of plots to act as permanent monitoring plots. The number of plots is determined
   * by [StratumPlotCounts.numPermanentPlots] for the specified observation type.
   *
   * Only plots in requested substrata are returned, meaning there may be fewer plots than
   * configured, or none at all.
   */
  fun choosePermanentPlots(
      requestedSubstratumIds: Set<SubstratumId>,
      observationType: ObservationType,
  ): Set<MonitoringPlotId> {
    if (substrata.isEmpty()) {
      throw IllegalArgumentException("No substrata found for stratum $id (wrong fetch depth?)")
    }

    val requestedSubstrata = substrata.filter { it.id != null && it.id in requestedSubstratumIds }
    val plotsInRequestedSubstrata = requestedSubstrata.flatMap { substratum ->
      substratum.monitoringPlots.filter { plot ->
        plot.permanentIndex != null &&
            plot.permanentIndex <= plotCounts(observationType).numPermanentPlots
      }
    }

    return plotsInRequestedSubstrata.map { it.id }.toSet()
  }

  /**
   * Chooses a set of plots to act as temporary monitoring plots.
   *
   * This follows some rules:
   * - Plots that are already selected as permanent plots aren't eligible.
   * - Plots that span substratum boundaries aren't eligible.
   * - Plots in substrata that were not requested for the observation aren't eligible.
   * - Plots must be spread across substrata as evenly as possible: the quota assigned to each
   *   substratum can't vary by more than 1 between substrata. This even spreading doesn't take
   *   eligibility into account.
   * - A requested substratum that doesn't have room for its whole quota passes the remainder to the
   *   other requested substrata, one plot at a time so the plots stay as evenly spread as the
   *   available space allows. Quotas belonging to unrequested substrata are dropped rather than
   *   passed on.
   * - If plots can't be exactly evenly spread across substrata (that is, the selected
   *   [StratumPlotCounts.numTemporaryPlots] is not a multiple of the number of substrata), the
   *   substrata for the remaining plots are determined using the following criteria in order (with
   *   the later criteria used as a tiebreaker if more than one substratum matches the earlier
   *   ones):
   *     - Substrata with the fewest number of permanent plots.
   *     - Substrata that were requested for the observation.
   *     - Substrata with the lowest substratum IDs. Note that it is possible for unrequested
   *       substrata to still be high enough on the priority list to have plots allocated to them;
   *       see the next point.
   * - Only substrata that have been requested should have temporary plots. However, they should be
   *   excluded only after all the preceding rules have been followed. That is, we want to choose
   *   plots based on the rules above, and then filter out plots in unrequested substrata, as
   *   opposed to only spreading plots across requested substrata. Otherwise, for an observation
   *   with a small number of requested substrata, we would end up piling the entire stratum's worth
   *   of temporary plots into a handful of substrata.
   *
   * @param count Number of temporary plots to allocate. Defaults to the selected
   *   [StratumPlotCounts.numTemporaryPlots].
   * @param permanentPlotIds If non-null, the exact set of plots to treat as permanent instead of
   *   using the stratum's configured permanent plot count.
   * @return A collection of plot boundaries. These may or may not be the boundaries of plots that
   *   already exist in the database; callers can use [findMonitoringPlot] to check whether they
   *   already exist. Fewer boundaries than requested are returned if the substrata don't have room
   *   for all of them.
   * @throws IllegalArgumentException The number of temporary plots hasn't been configured or the
   *   stratum has no substrata.
   */
  fun chooseTemporaryPlots(
      requestedSubstratumIds: Set<SubstratumId>,
      gridOrigin: Point,
      observationType: ObservationType,
      exclusion: MultiPolygon? = null,
      count: Int = plotCounts(observationType).numTemporaryPlots,
      permanentPlotIds: Set<MonitoringPlotId>? = null,
  ): Collection<Polygon> {
    if (substrata.isEmpty()) {
      throw IllegalArgumentException("No substrata found for stratum $id (wrong fetch depth?)")
    }

    // We will assign as many plots as possible evenly across all substrata, eligible or not.
    val numEvenlySpreadPlotsPerSubstratum = count / substrata.size
    val numExcessPlots = count.rem(substrata.size)

    // Any plots that can't be spread evenly will be placed in the substrata with the smallest
    // number of permanent plots, with priority given to substrata that are requested, and
    // substratum ID used as a tie-breaker.
    //
    // If we sort the substrata by those criteria, this means we can assign one extra plot each to
    // the first N substrata on that sorted list where N is the number of excess plots.
    val quotas =
        substrata
            .sortedWith(
                compareBy { substratum: SubstratumModel<SSID> ->
                  substratum.monitoringPlots.count { plot -> isPermanent(plot, permanentPlotIds) }
                }
                    .thenBy { if (it.id != null && it.id in requestedSubstratumIds) 0 else 1 }
                    .thenBy { it.id?.value ?: 0L }
            )
            .mapIndexed { index, substratum ->
              val numPlots =
                  if (index < numExcessPlots) {
                    numEvenlySpreadPlotsPerSubstratum + 1
                  } else {
                    numEvenlySpreadPlotsPerSubstratum
                  }

              substratum to numPlots
            }
            .filter { (substratum, _) ->
              substratum.id != null && substratum.id in requestedSubstratumIds
            }

    val chosenSquares = mutableListOf<Polygon>()

    // Squares that have already been chosen are excluded from later searches.
    var searchExclusion = exclusion

    fun place(substratum: SubstratumModel<SSID>, numPlots: Int): Int {
      val squares =
          findUnusedSquares(
              count = numPlots,
              exclusion = searchExclusion,
              gridOrigin = gridOrigin,
              searchBoundary = substratum.boundary,
              permanentPlotIds = permanentPlotIds,
          )

      searchExclusion =
          squares.fold(searchExclusion) { acc, square ->
            val triangle = middleTriangle(square)
            (acc?.union(triangle) ?: triangle).toMultiPolygon()
          }

      chosenSquares.addAll(squares)

      return squares.size
    }

    // Substrata that didn't have room for their whole quotas pass the remainder to the ones that
    // still have space, starting after any substrata that have already received excess plots due
    // to the plot count not being a whole multiple of the substratum count.
    var deficit = quotas.sumOf { (substratum, numPlots) -> numPlots - place(substratum, numPlots) }
    var consecutiveFullSubstrata = 0
    var quotaIndex = quotas.indexOfLast { it.second > numEvenlySpreadPlotsPerSubstratum } + 1

    while (deficit > 0 && consecutiveFullSubstrata < quotas.size) {
      val substratum = quotas[quotaIndex.rem(quotas.size)].first
      val numPlaced = place(substratum, 1)

      if (numPlaced > 0) {
        consecutiveFullSubstrata = 0
        deficit -= numPlaced
      } else {
        consecutiveFullSubstrata++
      }

      quotaIndex++
    }

    return chosenSquares
  }

  /**
   * Returns the substratum that contains a monitoring plot, or null if the plot isn't in any of the
   * substrata.
   */
  fun findSubstratumWithMonitoringPlot(monitoringPlotId: MonitoringPlotId): SubstratumModel<SSID>? {
    return substrata.firstOrNull { substratum ->
      substratum.monitoringPlots.any { it.id == monitoringPlotId }
    }
  }

  /** Returns true if the stratum contains a permanent plot with the supplied index. */
  fun permanentIndexExists(permanentIndex: Int): Boolean {
    return substrata.any { substratum ->
      substratum.monitoringPlots.any { it.permanentIndex == permanentIndex }
    }
  }

  /**
   * Returns true if a plot should be treated as permanent during plot selection.
   *
   * @param permanentPlotIds If non-null, the exact set of plots to treat as permanent. If null,
   *   some or all plots with permanent indexes are treated as permanent, depending on
   *   [includeAllIndexes].
   * @param includeAllIndexes If true, treat every plot with a permanent index as permanent
   *   regardless of [StratumPlotCounts.numPermanentPlots]. If false, only treat plots that are
   *   permanent for either observation type, that is, plots with permanent indexes less than or
   *   equal to [maxPermanentPlots], as permanent. Ignored when [permanentPlotIds] is set.
   */
  private fun isPermanent(
      plot: MonitoringPlotModel,
      permanentPlotIds: Set<MonitoringPlotId>?,
      includeAllIndexes: Boolean = false,
  ): Boolean {
    return when {
      permanentPlotIds != null -> plot.id in permanentPlotIds
      plot.permanentIndex != null -> includeAllIndexes || plot.permanentIndex <= maxPermanentPlots
      else -> false
    }
  }

  /**
   * Chooses locations for new permanent plots with the requested permanent indexes. Each spacing is
   * tried independently. Returns the first spacing that fits all the requested plots, or the one
   * that fits the most, preferring the first on ties.
   *
   * @param spacingOptionsMeters Non-empty list of spacings to try in order. Defaults to
   *   [PERMANENT_PLOT_SPACING_METERS].
   */
  fun placePermanentPlots(
      gridOrigin: Point,
      exclusion: MultiPolygon?,
      requests: List<PermanentPlotPlacementRequest>,
      excludePlotIds: Set<MonitoringPlotId> = emptySet(),
      spacingOptionsMeters: List<Double> = PERMANENT_PLOT_SPACING_METERS,
  ): PermanentPlotPlacement {
    val requestedCount = requests.sumOf { it.permanentIndexes.size }
    var best: PermanentPlotPlacement? = null

    for (spacing in spacingOptionsMeters) {
      var allocatedExclusion = exclusion
      val plots = mutableListOf<Pair<Polygon, Int>>()
      requests.forEach { request ->
        val squares =
            findUnusedSquares(
                count = request.permanentIndexes.size,
                excludeAllPermanentPlots = true,
                excludePlotIds = excludePlotIds,
                exclusion = allocatedExclusion,
                gridOrigin = gridOrigin,
                minSpacingMeters = spacing,
                searchBoundary = request.searchBoundary,
            )
        plots.addAll(squares.zip(request.permanentIndexes))
        squares.forEach { square ->
          val additionalExclusion = squareExclusion(square, spacing)
          allocatedExclusion =
              (allocatedExclusion?.union(additionalExclusion) ?: additionalExclusion)
                  .toMultiPolygon()
        }
      }

      val placement = PermanentPlotPlacement(plots, spacing)
      if (plots.size == requestedCount) {
        return placement
      }
      if (best == null || plots.size > best.plots.size) {
        best = placement
      }
    }

    return requireNotNull(best) { "At least one permanent plot spacing is required" }
  }

  /**
   * Returns a square Polygon of the requested width/height that is completely contained in the
   * stratum and does not intersect with an exclusion area.
   *
   * The square will be positioned a whole multiple of [sizeMeters] meters from the specified
   * origin.
   *
   * @param exclusion Areas to exclude from the stratum, or null if the whole stratum is available.
   * @return The unused square, or null if no suitable area could be found.
   */
  fun findUnusedSquare(
      gridOrigin: Point,
      sizeMeters: Number,
      exclusion: MultiPolygon? = null,
      searchBoundary: MultiPolygon = this.boundary,
      predicate: (Polygon) -> Boolean = { true },
  ): Polygon? {
    return UnusedSquareFinder(searchBoundary, gridOrigin, sizeMeters, exclusion, predicate)
        .findUnusedSquare()
  }

  /**
   * Returns a list of square Polygons of the requested width/height that are completely contained
   * in the stratum and does not intersect with existing permanent plots or with each other.
   *
   * The squares will all be positioned whole multiples of [sizeMeters] from the specified origin.
   *
   * @param excludeAllPermanentPlots If true, exclude the boundaries of all permanent monitoring
   *   plots. If false, only exclude the boundaries of permanent monitoring plots that will be
   *   candidates for inclusion in the next observation (that is, ignore permanent plots that were
   *   used in previous observations but won't be used in the next one).
   * @param exclusion Areas to exclude from the stratum, or null if the whole stratum is available.
   * @param permanentPlotIds If non-null, the exact set of plots to treat as permanent instead of
   *   the plots that are permanent for either observation type (permanent indexes up to
   *   [maxPermanentPlots]).
   * @param minSpacingMeters Minimum edge-to-edge gap from permanent plots and other new squares.
   * @return List of unused squares. If there is not enough room for the requested number of
   *   squares, this may be shorter than [count] elements; if there's no room for even a single
   *   square, the list will be empty.
   */
  fun findUnusedSquares(
      gridOrigin: Point,
      sizeMeters: Number = MONITORING_PLOT_SIZE,
      count: Int,
      excludeAllPermanentPlots: Boolean = false,
      excludePlotIds: Set<MonitoringPlotId> = emptySet(),
      exclusion: MultiPolygon? = null,
      searchBoundary: MultiPolygon = this.boundary,
      permanentPlotIds: Set<MonitoringPlotId>? = null,
      predicate: (Polygon) -> Boolean = { true },
      minSpacingMeters: Double = 0.0,
  ): List<Polygon> {
    // For purposes of checking whether or not a particular grid position is available, we treat
    // existing permanent plots as part of the exclusion area.
    var exclusionWithAllocatedSquares =
        getMonitoringPlotExclusions(
            excludeAllPermanentPlots,
            excludePlotIds,
            permanentPlotIds,
            minSpacingMeters,
        )
    if (exclusion != null) {
      exclusionWithAllocatedSquares =
          exclusionWithAllocatedSquares?.union(exclusion)?.toMultiPolygon() ?: exclusion
    }

    var squareNumber = 0
    return sequence {
      while (squareNumber++ < count) {
        val square =
            findUnusedSquare(
                gridOrigin,
                sizeMeters,
                exclusionWithAllocatedSquares,
                searchBoundary,
                predicate,
            )

        if (square == null) {
          break
        }

        if (squareNumber < count) {
          val additionalExclusion = squareExclusion(square, minSpacingMeters)

          val newCombinedExclusion =
              exclusionWithAllocatedSquares?.union(additionalExclusion) ?: additionalExclusion

          exclusionWithAllocatedSquares = newCombinedExclusion.toMultiPolygon()
        }

        yield(square)
      }
    }
        .toList()
  }

  /**
   * Returns a small triangle in the middle of a square. We add this to the exclusion area to
   * prevent the square from being selected. Adding the entire square might cause adjoining squares
   * to also be counted as excluded due to rounding errors.
   */
  private fun middleTriangle(square: Polygon): Polygon {
    val width = (square.coordinates[2].x - square.coordinates[0].x) / 8.0
    val height = (square.coordinates[2].y - square.coordinates[0].y) / 8.0
    val middle = square.centroid

    return square.factory.createPolygon(
        arrayOf(
            middle.coordinate,
            Coordinate(middle.x + width, middle.y),
            Coordinate(middle.x, middle.y + height),
            middle.coordinate,
        )
    )
  }

  /**
   * Returns the substratum that contains the largest portion of a shape, or null if the shape does
   * not overlap with any substratum.
   */
  fun findSubstratum(geometry: Geometry): SubstratumModel<SSID>? {
    return substrata
        .filter { it.boundary.intersects(geometry) }
        .maxByOrNull { it.boundary.intersection(geometry).area }
  }

  /**
   * Returns the monitoring plot that is of the correct size and contains the center point of a
   * shape, or null if the point isn't in any plot.
   */
  fun findMonitoringPlot(geometry: Geometry): MonitoringPlotModel? {
    val centroid = geometry.centroid

    return substrata.firstNotNullOfOrNull { substratum ->
      substratum.monitoringPlots.firstOrNull { plot ->
        plot.boundary.contains(centroid) && plot.sizeMeters == MONITORING_PLOT_SIZE_INT
      }
    }
  }

  fun validate(newModel: AnyPlantingSiteModel): List<PlantingSiteValidationFailure> {
    val problems = mutableListOf<PlantingSiteValidationFailure>()

    // Find two squares: one for a permanent plot and one for a temporary plot.
    val plotBoundaries =
        findUnusedSquares(
            count = 2,
            exclusion = newModel.exclusion,
            gridOrigin = newModel.gridOrigin!!,
        )

    if (plotBoundaries.size < 2) {
      problems.add(PlantingSiteValidationFailure.stratumTooSmall(name))
    }

    substrata
        .groupBy { it.name.lowercase() }
        .values
        .filter { it.size > 1 }
        .forEach {
          problems.add(PlantingSiteValidationFailure.duplicateSubstratumName(it[0].name, name))
        }

    if (substrata.isEmpty()) {
      problems.add(PlantingSiteValidationFailure.stratumHasNoSubstrata(name))
    }

    substrata.forEachIndexed { index, substratum ->
      if (!substratum.boundary.nearlyCoveredBy(boundary)) {
        problems.add(PlantingSiteValidationFailure.substratumNotInStratum(substratum.name, name))
      }

      if (newModel.exclusion != null && substratum.boundary.nearlyCoveredBy(newModel.exclusion)) {
        problems.add(PlantingSiteValidationFailure.substratumInExclusionArea(substratum.name, name))
      }

      substrata.drop(index + 1).forEach { otherSubstratum ->
        val overlapPercent = substratum.boundary.coveragePercent(otherSubstratum.boundary)
        if (overlapPercent > PlantingSiteModel.REGION_OVERLAP_MAX_PERCENT) {
          problems.add(
              PlantingSiteValidationFailure.substratumBoundaryOverlaps(
                  setOf(otherSubstratum.name),
                  substratum.name,
                  name,
              )
          )
        }
      }
    }

    return problems
  }

  /**
   * Returns a MultiPolygon that contains polygons in each of the stratum's permanent monitoring
   * plots, its unavailable plots, and plots with particular IDs. Returns null if there are no plots
   * matching any of the criteria.
   *
   * @param includeAll If true, include the boundaries of all permanent monitoring plots. If false,
   *   only include the boundaries of permanent monitoring plots that will be candidates for
   *   inclusion in the next observation.
   */
  private fun getMonitoringPlotExclusions(
      includeAll: Boolean = false,
      excludePlotIds: Set<MonitoringPlotId>,
      permanentPlotIds: Set<MonitoringPlotId>? = null,
      minSpacingMeters: Double = 0.0,
  ): MultiPolygon? {
    val relevantPlots =
        substrata
            .flatMap { it.monitoringPlots }
            .filter { plot ->
              !plot.isAvailable ||
                  plot.id in excludePlotIds ||
                  isPermanent(plot, permanentPlotIds, includeAll)
            }

    if (relevantPlots.isEmpty()) {
      return null
    }

    return relevantPlots
        .map { plot ->
          squareExclusion(
              plot.boundary,
              if (isPermanent(plot, permanentPlotIds, includeAll)) minSpacingMeters else 0.0,
          )
        }
        .reduce { acc: Geometry, polygon: Geometry -> acc.union(polygon) }
        .toMultiPolygon()
  }

  /**
   * Returns the area to exclude from searches so that new squares don't overlap a square or, if
   * [minSpacingMeters] is positive, come within that distance of it. With spacing, this is the
   * square expanded outward by the spacing, with rounded corners; without spacing, it is a small
   * triangle in the middle of the square.
   */
  private fun squareExclusion(square: Polygon, minSpacingMeters: Double): Geometry =
      if (minSpacingMeters > 0.0) {
        // Leave room for rounding when a grid square is exactly at the requested distance.
        square.bufferMeters((minSpacingMeters - 0.01).coerceAtLeast(0.0))
      } else {
        middleTriangle(square)
      }

  fun equals(other: Any?, tolerance: Double): Boolean {
    return other is AnyStratumModel &&
        id == other.id &&
        name == other.name &&
        baselinePlotCounts == other.baselinePlotCounts &&
        biomassPlotCounts == other.biomassPlotCounts &&
        boundaryModifiedTime == other.boundaryModifiedTime &&
        plantPlotCounts == other.plantPlotCounts &&
        plantPlotCounts.numPermanentPlots == other.plantPlotCounts.numPermanentPlots &&
        plantPlotCounts.numTemporaryPlots == other.plantPlotCounts.numTemporaryPlots &&
        areaHa.equalsIgnoreScale(other.areaHa) &&
        plantPlotCounts.errorMargin.equalsIgnoreScale(other.plantPlotCounts.errorMargin) &&
        plantPlotCounts.studentsT.equalsIgnoreScale(other.plantPlotCounts.studentsT) &&
        plantPlotCounts.variance.equalsIgnoreScale(other.plantPlotCounts.variance) &&
        initialPlantingDensity.equalsIgnoreScale(other.initialPlantingDensity) &&
        targetPlantDensity.equalsIgnoreScale(other.targetPlantDensity) &&
        substrata.zip(other.substrata).all { (a, b) -> a.equals(b, tolerance) } &&
        boundary.equalsExact(other.boundary, tolerance)
  }

  /**
   * Returns a new stratum with this stratum's stable ID, plot count settings, and planting
   * densities. The map and name default to this stratum's current values but may be overridden. If
   * the boundary is overridden, [areaHa] should be too.
   */
  fun toNew(
      areaHa: BigDecimal = this.areaHa,
      boundary: MultiPolygon = this.boundary,
      name: String = this.name,
      substrata: List<NewSubstratumModel> = this.substrata.map { it.toNew() },
  ): NewStratumModel =
      NewStratumModel(
          areaHa = areaHa,
          baselinePlotCounts = baselinePlotCounts,
          biomassPlotCounts = biomassPlotCounts,
          boundary = boundary,
          boundaryModifiedTime = null,
          id = null,
          initialPlantingDensity = initialPlantingDensity,
          name = name,
          plantPlotCounts = plantPlotCounts,
          substrata = substrata,
          stableId = stableId,
          targetPlantDensity = targetPlantDensity,
      )

  companion object {
    val DEFAULT_ERROR_MARGIN = BigDecimal(15)
    val DEFAULT_STUDENTS_T = BigDecimal("1.645")
    val DEFAULT_VARIANCE = BigDecimal(900)
    const val DEFAULT_NUM_PERMANENT_PLOTS = 8
    const val DEFAULT_NUM_TEMPORARY_PLOTS = 3

    /** Initial planting density to use if not included in stratum properties. */
    val DEFAULT_INITIAL_PLANTING_DENSITY = BigDecimal(1500)

    fun create(
        boundary: MultiPolygon,
        name: String,
        substrata: List<NewSubstratumModel>,
        exclusion: MultiPolygon? = null,
        initialPlantingDensity: BigDecimal = DEFAULT_INITIAL_PLANTING_DENSITY,
        mode: PlotSelectionMode = PlotSelectionMode.PrecisionLevel,
        plotPrecisionLevel: PlotPrecisionLevel? = null,
        plantErrorMargin: BigDecimal =
            (plotPrecisionLevel ?: PlotPrecisionLevel.Medium).targetMarginOfError,
        plantNumPermanentPlots: Int? = null,
        plantNumTemporaryPlots: Int? = null,
        plantStudentsT: BigDecimal = DEFAULT_STUDENTS_T,
        plantVariance: BigDecimal = DEFAULT_VARIANCE,
        stableId: StableId = StableId(name),
        targetPlantDensity: BigDecimal? = null,
        baselineErrorMargin: BigDecimal = plantErrorMargin,
        baselineNumTemporaryPlots: Int? = null,
        baselineStudentsT: BigDecimal = plantStudentsT,
        baselineVariance: BigDecimal = plantVariance,
        biomassErrorMargin: BigDecimal = plantErrorMargin,
        biomassNumPermanentPlots: Int? = plantNumPermanentPlots,
        biomassNumTemporaryPlots: Int? = plantNumTemporaryPlots,
        biomassStudentsT: BigDecimal = plantStudentsT,
        biomassVariance: BigDecimal = plantVariance,
    ): NewStratumModel {
      val selectedPlotPrecisionLevel =
          if (mode == PlotSelectionMode.PrecisionLevel) {
            plotPrecisionLevel ?: PlotPrecisionLevel.Medium
          } else {
            null
          }
      val areaHa: BigDecimal = boundary.differenceNullable(exclusion).calculateAreaHectares()
      val (defaultBaselinePermanentPlots, defaultBaselineTemporaryPlots) =
          calculatePlotCounts(baselineErrorMargin, baselineStudentsT, baselineVariance)
      val (defaultBiomassPermanentPlots, defaultBiomassTemporaryPlots) =
          calculatePlotCounts(biomassErrorMargin, biomassStudentsT, biomassVariance)
      val (defaultPlantPermanentPlots, defaultPlantTemporaryPlots) =
          calculatePlotCounts(plantErrorMargin, plantStudentsT, plantVariance)

      return NewStratumModel(
          areaHa = areaHa,
          baselinePlotCounts =
              StratumPlotCounts(
                  customVariance = baselineVariance.takeIf { mode == PlotSelectionMode.Custom },
                  errorMargin = baselineErrorMargin,
                  mode = mode,
                  numPermanentPlots = 0,
                  numTemporaryPlots =
                      baselineNumTemporaryPlots
                          ?: (defaultBaselinePermanentPlots + defaultBaselineTemporaryPlots),
                  plotPrecisionLevel = selectedPlotPrecisionLevel,
                  studentsT = baselineStudentsT,
                  variance =
                      if (mode == PlotSelectionMode.Custom) DEFAULT_VARIANCE else baselineVariance,
              ),
          biomassPlotCounts =
              StratumPlotCounts(
                  customVariance = biomassVariance.takeIf { mode == PlotSelectionMode.Custom },
                  errorMargin = biomassErrorMargin,
                  mode = mode,
                  numPermanentPlots = biomassNumPermanentPlots ?: defaultBiomassPermanentPlots,
                  numTemporaryPlots = biomassNumTemporaryPlots ?: defaultBiomassTemporaryPlots,
                  plotPrecisionLevel = selectedPlotPrecisionLevel,
                  studentsT = biomassStudentsT,
                  variance =
                      if (mode == PlotSelectionMode.Custom) DEFAULT_VARIANCE else biomassVariance,
              ),
          boundary = boundary,
          boundaryModifiedTime = null,
          id = null,
          initialPlantingDensity = initialPlantingDensity,
          name = name,
          plantPlotCounts =
              StratumPlotCounts(
                  customVariance = plantVariance.takeIf { mode == PlotSelectionMode.Custom },
                  errorMargin = plantErrorMargin,
                  mode = mode,
                  numPermanentPlots = plantNumPermanentPlots ?: defaultPlantPermanentPlots,
                  numTemporaryPlots = plantNumTemporaryPlots ?: defaultPlantTemporaryPlots,
                  plotPrecisionLevel = selectedPlotPrecisionLevel,
                  studentsT = plantStudentsT,
                  variance =
                      if (mode == PlotSelectionMode.Custom) DEFAULT_VARIANCE else plantVariance,
              ),
          substrata = substrata,
          stableId = stableId,
          targetPlantDensity = targetPlantDensity,
      )
    }

    /** Returns the permanent and temporary plot counts based on the statistical formula inputs. */
    fun calculatePlotCounts(
        errorMargin: BigDecimal,
        studentsT: BigDecimal,
        variance: BigDecimal,
    ): Pair<Int, Int> {
      val defaultTotalPlots =
          (studentsT * studentsT * variance / errorMargin / errorMargin)
              .setScale(0, RoundingMode.UP)
              .toInt()
      val permanentPlots = max((defaultTotalPlots * 0.75).roundToInt(), 1)
      val temporaryPlots = max(defaultTotalPlots - permanentPlots, 1)

      return Pair(permanentPlots, temporaryPlots)
    }
  }
}

/** A change to one of a stratum's planting density settings. */
data class DensityChangedEventModel(
    val densityType: DensityType,
    val previousDensity: BigDecimal?,
    val newDensity: BigDecimal?,
    val stratumId: StratumId,
    val stratumName: String,
) {
  enum class DensityType {
    Initial,
    Target,
  }
}

typealias AnyStratumModel = StratumModel<out StratumId?, out SubstratumId?, out Instant?>

typealias ExistingStratumModel = StratumModel<StratumId, SubstratumId, Instant>

typealias NewStratumModel = StratumModel<Nothing?, Nothing?, Nothing?>
