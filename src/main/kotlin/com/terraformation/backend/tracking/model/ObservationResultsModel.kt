package com.terraformation.backend.tracking.model

import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.default_schema.UserId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservableCondition
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationMediaType
import com.terraformation.backend.db.tracking.ObservationPlotPosition
import com.terraformation.backend.db.tracking.ObservationPlotStatus
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.ObservedPlotCoordinatesId
import com.terraformation.backend.db.tracking.PlantingSiteHistoryId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.RecordedPlantId
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.SubstratumId
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.Polygon

/**
 * Biomass statistics for a completed monitoring plot, or for a stratum in a non-ad-hoc observation,
 * in a biomass measurements or baseline survey observation. Only live trees and shrubs are counted;
 * a multi-trunk tree counts as one tree in [numTrees] and [treesPerHectare], and as one large tree
 * in [numLargeTrees] if any of its live trunks has diameter at breast height of at least 70 cm.
 * Height and diameter measurements use one value per live trunk.
 *
 * Stratum values are aggregated from the stratum's completed observation plots and are null until
 * the observation is completed or ended. A plot's values are the same as aggregating that single
 * plot, so [numPlotsObserved] is 1 for a completed plot.
 */
data class BiomassStatsModel(
    val maxTreeDbhCm: BigDecimal?,
    val maxTreeHeightM: BigDecimal?,
    val meanHerbaceousCoverPercent: BigDecimal?,
    /** For strata, the mean of the plots' mean DBHs, not a pooled mean across trees. */
    val meanTreeDbhCm: BigDecimal?,
    /** For strata, the mean of the plots' mean heights, not a pooled mean across trees. */
    val meanTreeHeightM: BigDecimal?,
    val minTreeDbhCm: BigDecimal?,
    val minTreeHeightM: BigDecimal?,
    val numLargeTrees: Int?,
    /** Number of completed plots the values were computed from. */
    val numPlotsObserved: Int?,
    val numShrubSpecies: Int?,
    val numShrubs: Int?,
    val numTreeSpecies: Int?,
    val numTrees: Int?,
    val shrubsPerHectare: BigDecimal?,
    val treesPerHectare: BigDecimal?,
)

data class ObservationMonitoringPlotMediaModel(
    val caption: String?,
    val contentType: String,
    val fileId: FileId,
    val gpsCoordinates: Point?,
    val isOriginal: Boolean,
    val position: ObservationPlotPosition?,
    val type: ObservationMediaType,
)

data class ObservedPlotCoordinatesModel(
    val id: ObservedPlotCoordinatesId,
    val gpsCoordinates: Point,
    val position: ObservationPlotPosition,
)

data class ObservationSpeciesResultsModel(
    val certainty: RecordedSpeciesCertainty,
    /**
     * Number of live plants observed in monitoring plots in the latest observations. If this is for
     * a stratum or site, it may also include past observations (excluding ad-hoc) if the latest
     * observation doesn't include all subareas. For scheduled biomass, only this observation's live
     * plants are included.
     */
    val latestLive: Int,
    /**
     * Number of live plants observed in permanent plots in this observation, not including existing
     * plants. 0 if this is a plot-level result for a temporary monitoring plot.
     */
    val permanentLive: Int,
    /** Species ID if certainty is Known. */
    val speciesId: SpeciesId?,
    /** User-supplied species name if certainty is Other. */
    val speciesName: String?,
    /**
     * Percentage of plants that are still alive since the t0 point, as a fraction of [t0Density].
     * Only live plants in monitoring plots that have t0 data for this species are counted; a plot
     * without t0 data contributes to neither the numerator nor the denominator. Temporary plots
     * count only if the planting site includes them in survival rates. Null if no plot has t0 data
     * for this species. Existing plants are not included in the survival rate because the intent is
     * to track the health of plants that were introduced to the site.
     */
    val survivalRate: Int? = null,
    /** Plant Density for this species at the t0 point. */
    val t0Density: BigDecimal?,
    val totalDead: Int,
    val totalExisting: Int,
    val totalLive: Int,
    /** Total number of live, dead, and existing plants of this species. */
    val totalPlants: Int,
)

/**
 * Common values for monitoring results for different kinds of regions (plots, substrata, strata,
 * planting sites).
 */
interface BaseMonitoringResult {
  /**
   * Estimated planting density for the region based on the observed planting densities of
   * monitoring plots.
   */
  val plantingDensity: Int?

  /** List of species result used for this rollup */
  val species: List<ObservationSpeciesResultsModel>

  /**
   * Percentage of plants of all species that were alive in the region's permanent monitoring plots
   * since the t0 point. Only live plants from the current observation are counted towards this
   * percentage. Existing plants are not counted because the intent is to track the health of plants
   * that were introduced to the site.
   */
  val survivalRate: Int?

  /**
   * Total number of plants recorded. Includes all plants, regardless of live/dead status or
   * species.
   */
  val totalPlants: Int?
  /**
   * Total number of species observed. Plant monitoring excludes dead-only species; scheduled
   * biomass includes them. Includes Known and Other certainties, with each distinct user-supplied
   * Other species name counted separately.
   */
  val totalSpecies: Int?
}

data class ObservationMonitoringPlotResultsModel(
    val biomassDetails: ExistingBiomassDetailsModel?,
    /** Biomass statistics for this plot. Null for plant monitoring observations. */
    val biomassStats: BiomassStatsModel?,
    val boundary: Polygon,
    val claimedByName: String?,
    val claimedByUserId: UserId?,
    val completedTime: Instant?,
    val conditions: Set<ObservableCondition>,
    val coordinates: List<ObservedPlotCoordinatesModel>,
    val currentStratumId: StratumId?,
    val currentSubstratumId: SubstratumId?,
    val elevationMeters: BigDecimal?,
    val isAdHoc: Boolean,
    val isPermanent: Boolean,
    val monitoringPlotId: MonitoringPlotId,
    val monitoringPlotNumber: Long,
    val notes: String?,
    /** IDs of newer monitoring plots that overlap with this one. */
    val overlappedByPlotIds: Set<MonitoringPlotId>,
    /** IDs of older monitoring plots that this one overlaps with. */
    val overlapsWithPlotIds: Set<MonitoringPlotId>,
    val media: List<ObservationMonitoringPlotMediaModel>,
    /**
     * Number of live plants per hectare. This is calculated by dividing the number of live plants
     * observed by the number of hectares in the monitoring plot. Existing plants are not counted
     * because the intent is to track how many of the plants that were introduced to the site are
     * still alive.
     */
    /** True if these results are stale and waiting to be recalculated. */
    val pending: Boolean,
    override val plantingDensity: Int?,
    val plants: List<RecordedPlantModel>?,
    val sizeMeters: Int,
    override val species: List<ObservationSpeciesResultsModel>,
    val status: ObservationPlotStatus,
    /** Stratum the plot was in at the time of the observation, if it still exists. */
    val stratumId: StratumId?,
    /** Name of the stratum the plot was in at the time of the observation, if any. */
    val stratumName: String?,
    /** Substratum the plot was in at the time of the observation, if it still exists. */
    val substratumId: SubstratumId?,
    /** Name of the substratum the plot was in at the time of the observation, if any. */
    val substratumName: String?,
    /**
     * If this is a permanent monitoring plot in this observation, percentage of plants of all
     * species that have survived since the t0 point. Existing plants are not counted because the
     * intent is to track the health of plants that were introduced to the site.
     */
    override val survivalRate: Int?,
    /**
     * Total number of plants recorded. Includes all plants, regardless of live/dead status or
     * species.
     */
    override val totalPlants: Int?,
    /**
     * Total number of species observed, not counting dead plants. Includes plants with Known and
     * Other certainties. In the case of Other, each distinct user-supplied species name is counted
     * as a separate species for purposes of this total.
     */
    override val totalSpecies: Int?,
) : BaseMonitoringResult

/**
 * Common values for aggregated monitoring results for different kinds of regions (substrata,
 * strata, planting sites).
 */
interface BaseAggregatedMonitoringResult : BaseMonitoringResult {
  /** True if at least one monitoring plot in the aggregated area has completed its observation. */
  val anyPlotsCompleted: Boolean

  /**
   * Estimated number of plants in the region based on estimated planting density and area. Only
   * present if all observed substrata in the region have completed planting.
   */
  val estimatedPlants: Int?

  /**
   * Whether planting has completed. Planting is considered completed if all substrata in the region
   * have completed planting.
   */
  val plantingCompleted: Boolean

  /** Standard deviation of planting density of plots */
  val plantingDensityStdDev: Int?

  /** Standard deviation of survival rates of plots */
  val survivalRateStdDev: Int?
}

data class ObservationSubstratumResultsModel(
    override val anyPlotsCompleted: Boolean,
    val areaHa: BigDecimal,
    val completedTime: Instant?,
    override val estimatedPlants: Int?,
    val monitoringPlots: List<ObservationMonitoringPlotResultsModel>,
    val name: String,
    override val plantingCompleted: Boolean,
    /** True if these results are stale and waiting to be recalculated. */
    val pending: Boolean,
    override val plantingDensity: Int?,
    override val plantingDensityStdDev: Int?,
    override val species: List<ObservationSpeciesResultsModel>,
    val substratumId: SubstratumId?,
    override val survivalRate: Int?,
    override val survivalRateStdDev: Int?,
    val survivalRateIncludesTempPlots: Boolean,
    override val totalPlants: Int?,
    override val totalSpecies: Int?,
) : BaseAggregatedMonitoringResult

data class ObservationStratumResultsModel(
    override val anyPlotsCompleted: Boolean,
    val areaHa: BigDecimal,
    /**
     * Biomass statistics for this stratum. Null for plant monitoring and ad hoc observations; field
     * values are null until the observation is completed or ended.
     */
    val biomassStats: BiomassStatsModel?,
    val completedTime: Instant?,
    override val estimatedPlants: Int?,
    val name: String,
    /**
     * Plant density based only on the plots observed in this observation, without carrying forward
     * last-observed data for substrata that weren't observed. In contrast to [plantingDensity],
     * which uses each substratum's most recent observation.
     */
    val observedDensity: Int? = null,
    override val plantingCompleted: Boolean,
    /** True if these results are stale and waiting to be recalculated. */
    val pending: Boolean,
    override val plantingDensity: Int?,
    override val plantingDensityStdDev: Int?,
    override val species: List<ObservationSpeciesResultsModel>,
    val stratumId: StratumId?,
    val substrata: List<ObservationSubstratumResultsModel>,
    override val survivalRate: Int?,
    override val survivalRateStdDev: Int?,
    override val totalPlants: Int?,
    override val totalSpecies: Int?,
    val variability: ObservationStratumVariabilityModel? = null,
) : BaseAggregatedMonitoringResult

data class ObservationResultsModel(
    val adHocPlot: ObservationMonitoringPlotResultsModel?,
    override val anyPlotsCompleted: Boolean,
    val areaHa: BigDecimal?,
    val completedTime: Instant?,
    override val estimatedPlants: Int?,
    val isAdHoc: Boolean,
    val observationId: ObservationId,
    val observationType: ObservationType,
    /**
     * Plant density based only on the plots observed in this observation, without carrying forward
     * last-observed data for substrata that weren't observed. In contrast to [plantingDensity],
     * which uses each substratum's most recent observation.
     */
    val observedDensity: Int? = null,
    override val plantingCompleted: Boolean,
    /** True if these results are stale and waiting to be recalculated. */
    val pending: Boolean,
    override val plantingDensity: Int?,
    override val plantingDensityStdDev: Int?,
    val plantingSiteHistoryId: PlantingSiteHistoryId?,
    val plantingSiteId: PlantingSiteId,
    override val species: List<ObservationSpeciesResultsModel>,
    val startDate: LocalDate,
    val state: ObservationState,
    val strata: List<ObservationStratumResultsModel>,
    override val survivalRate: Int?,
    val survivalRateIncludesTempPlots: Boolean,
    override val survivalRateStdDev: Int?,
    override val totalPlants: Int?,
    override val totalSpecies: Int?,
) : BaseAggregatedMonitoringResult

data class RecordedPlantModel(
    val certainty: RecordedSpeciesCertainty,
    val gpsCoordinates: Point,
    val id: RecordedPlantId?,
    val speciesId: SpeciesId?,
    val speciesName: String?,
    val status: RecordedPlantStatus,
)

/**
 * A completed monitoring plot observation whose data is included in an observation's rolled-up
 * results. For substrata the observation did not cover, this is a plot observation from the
 * substratum's latest earlier observation.
 */
data class ObservationIncludedPlotModel(
    val completedTime: Instant?,
    /**
     * Whether the plot has t0 density for at least one species. Zero-density rows don't count, to
     * match the survival rate null rule.
     */
    val hasT0Density: Boolean,
    val isPermanent: Boolean,
    val isRolledForwardFromDeletedSubstratum: Boolean,
    val monitoringPlotId: MonitoringPlotId,
    val monitoringPlotNumber: Long,
    val observationId: ObservationId,
    val stratumId: StratumId?,
    val substratumId: SubstratumId?,
    val survivalRate: Int?,
    val totalLive: Int?,
)
