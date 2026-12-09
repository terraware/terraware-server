package com.terraformation.backend.tracking.api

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
import com.terraformation.backend.db.tracking.PlantingSiteHistoryId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.PlotCountRecommendationResolution
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.file.api.MediaKind
import com.terraformation.backend.tracking.model.BiomassStatsModel
import com.terraformation.backend.tracking.model.ObservationMonitoringPlotMediaModel
import com.terraformation.backend.tracking.model.ObservationMonitoringPlotResultsModel
import com.terraformation.backend.tracking.model.ObservationPlotCountRange
import com.terraformation.backend.tracking.model.ObservationPlotCountRecommendation
import com.terraformation.backend.tracking.model.ObservationResultsModel
import com.terraformation.backend.tracking.model.ObservationSpeciesResultsModel
import com.terraformation.backend.tracking.model.ObservationStratumResultsModel
import com.terraformation.backend.tracking.model.ObservationStratumVariabilityModel
import com.terraformation.backend.tracking.model.ObservationSubstratumResultsModel
import com.terraformation.backend.tracking.model.PlausibleVariabilityRange
import com.terraformation.backend.tracking.model.PlotCountRecommendationType
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.Polygon

@Schema(
    description =
        "Biomass statistics for a monitoring plot or stratum in a biomass observation. Stratum " +
            "values are aggregated from the stratum's observed plots and are null until the " +
            "observation is completed or ended."
)
data class BiomassStatsPayload(
    @Schema(description = "Maximum diameter at breast height in centimeters of a live tree.")
    val maxTreeDbhCm: BigDecimal?,
    @Schema(description = "Maximum height in meters of a live tree.")
    val maxTreeHeightM: BigDecimal?,
    @Schema(
        description =
            "Herbaceous cover percentage. For strata, the mean of the observed plots' values, " +
                "skipping plots without a value."
    )
    val meanHerbaceousCoverPercent: BigDecimal?,
    @Schema(
        description =
            "Mean diameter at breast height in centimeters of live trees. For strata, the mean " +
                "of the observed plots' means."
    )
    val meanTreeDbhCm: BigDecimal?,
    @Schema(
        description =
            "Mean height in meters of live trees. For strata, the mean of the observed plots' " +
                "means."
    )
    val meanTreeHeightM: BigDecimal?,
    @Schema(description = "Minimum diameter at breast height in centimeters of a live tree.")
    val minTreeDbhCm: BigDecimal?,
    @Schema(description = "Minimum height in meters of a live tree.")
    val minTreeHeightM: BigDecimal?,
    @Schema(
        description =
            "Number of live trees with a trunk DBH of at least 70 cm. Multi-trunk trees count once."
    )
    val numLargeTrees: Int?,
    @Schema(
        description =
            "Number of plots the values were computed from. Always 1 for a completed plot."
    )
    val numPlotsObserved: Int?,
    @Schema(description = "Number of distinct biomass species among the live shrubs.")
    val numShrubSpecies: Int?,
    @Schema(description = "Number of live shrubs.") //
    val numShrubs: Int?,
    @Schema(description = "Number of distinct biomass species among the live trees.")
    val numTreeSpecies: Int?,
    @Schema(description = "Number of live trees. Multi-trunk trees count once.") //
    val numTrees: Int?,
    @Schema(
        description = "Live shrubs per hectare. For strata, the mean of the observed plots' values."
    )
    val shrubsPerHectare: BigDecimal?,
    @Schema(
        description =
            "Live trees per hectare. Multi-trunk trees count once. For strata, the mean of the " +
                "observed plots' values."
    )
    val treesPerHectare: BigDecimal?,
) {
  constructor(
      model: BiomassStatsModel
  ) : this(
      maxTreeDbhCm = model.maxTreeDbhCm,
      maxTreeHeightM = model.maxTreeHeightM,
      meanHerbaceousCoverPercent = model.meanHerbaceousCoverPercent,
      meanTreeDbhCm = model.meanTreeDbhCm,
      meanTreeHeightM = model.meanTreeHeightM,
      minTreeDbhCm = model.minTreeDbhCm,
      minTreeHeightM = model.minTreeHeightM,
      numLargeTrees = model.numLargeTrees,
      numPlotsObserved = model.numPlotsObserved,
      numShrubSpecies = model.numShrubSpecies,
      numShrubs = model.numShrubs,
      numTreeSpecies = model.numTreeSpecies,
      numTrees = model.numTrees,
      shrubsPerHectare = model.shrubsPerHectare,
      treesPerHectare = model.treesPerHectare,
  )
}

@Schema(description = "Information about observed plants of a particular species in a region.")
data class ObservationSpeciesResultsPayload(
    val certainty: RecordedSpeciesCertainty,
    @Schema(
        description =
            "Number of live plants observed in permanent plots in this observation, not " +
                "including existing plants. 0 if this is a plot-level result for a temporary " +
                "monitoring plot."
    )
    val permanentLive: Int,
    @Schema(
        description =
            "If certainty is Known, the ID of the species. Null if certainty is Other or Unknown."
    )
    val speciesId: SpeciesId?,
    @Schema(
        description =
            "If certainty is Other, the user-supplied name of the species. Null if certainty is " +
                "Known or Unknown."
    )
    val speciesName: String?,
    @Schema(
        description =
            "Percentage of plants in permanent monitoring plots that have survived since the t0 " +
                "point. If there are no permanent monitoring plots (or if this is a plot-level " +
                "result for a temporary monitoring plot) this will be null."
    )
    val survivalRate: Int?,
    @Schema(description = "Number of dead plants observed in this observation.") //
    val totalDead: Int,
    @Schema(description = "Number of existing plants observed in this observation.")
    val totalExisting: Int,
    @Schema(
        description =
            "Number of live plants observed in this observation, not including existing plants."
    )
    val totalLive: Int,
    @Schema(description = "Total number of live and existing plants of this species.")
    val totalPlants: Int,
) {
  constructor(
      model: ObservationSpeciesResultsModel
  ) : this(
      certainty = model.certainty,
      permanentLive = model.permanentLive,
      speciesId = model.speciesId,
      speciesName = model.speciesName,
      survivalRate = model.survivalRate,
      totalDead = model.totalDead,
      totalExisting = model.totalExisting,
      totalLive = model.totalLive,
      totalPlants = model.totalPlants,
  )
}

data class ObservationMonitoringPlotMediaPayload(
    val caption: String?,
    val fileId: FileId,
    val gpsCoordinates: Point?,
    @Schema(
        description =
            "If true, this file was uploaded as part of the original observation. If false, it " +
                "was uploaded later."
    )
    val isOriginal: Boolean,
    val mediaKind: MediaKind,
    val position: ObservationPlotPosition?,
    val type: ObservationMediaType,
) {
  constructor(
      model: ObservationMonitoringPlotMediaModel
  ) : this(
      model.caption,
      model.fileId,
      model.gpsCoordinates,
      model.isOriginal,
      MediaKind.forMimeType(model.contentType),
      model.position,
      model.type,
  )
}

data class ObservationMonitoringPlotResultsPayload(
    val biomassMeasurements: ExistingBiomassMeasurementPayload?,
    @Schema(
        description = "Biomass statistics for this plot. Null for plant monitoring observations."
    )
    val biomassStats: BiomassStatsPayload?,
    val boundary: Polygon,
    val claimedByName: String?,
    val claimedByUserId: UserId?,
    val completedTime: Instant?,
    val conditions: Set<ObservableCondition>,
    @ArraySchema(
        arraySchema = Schema(description = "Observed coordinates, if any, up to one per position.")
    )
    val coordinates: List<ObservationMonitoringPlotCoordinatesPayload>,
    @Schema(
        description =
            "ID of the stratum the monitoring plot is currently located in, if any. This may " +
                "differ from the stratum it was in at the time of the observation."
    )
    val currentStratumId: StratumId?,
    @Schema(
        description =
            "ID of the substratum the monitoring plot is currently located in, if any. This " +
                "may differ from the substratum it was in at the time of the observation."
    )
    val currentSubstratumId: SubstratumId?,
    val elevationMeters: BigDecimal?,
    val isAdHoc: Boolean,
    @Schema(
        description =
            "True if this was a permanent monitoring plot in this observation. Clients should " +
                "not assume that the set of permanent monitoring plots is the same in all " +
                "observations; the number of permanent monitoring plots can be adjusted over " +
                "time based on observation results."
    )
    val isPermanent: Boolean,
    val media: List<ObservationMonitoringPlotMediaPayload>,
    val monitoringPlotId: MonitoringPlotId,
    @Schema(
        description =
            "Full name of this monitoring plot, including stratum and substratum prefixes."
    )
    val monitoringPlotName: String,
    @Schema(description = "Organization-unique number of this monitoring plot.")
    val monitoringPlotNumber: Long,
    val notes: String?,
    @Schema(description = "IDs of any newer monitoring plots that overlap with this one.")
    val overlappedByPlotIds: Set<MonitoringPlotId>,
    @Schema(description = "IDs of any older monitoring plots this one overlaps with.")
    val overlapsWithPlotIds: Set<MonitoringPlotId>,
    @Schema(
        description =
            "True if the numbers in these results are stale and will be updated shortly. The " +
                "values shown are the most recently calculated ones."
    )
    val pending: Boolean,
    @Schema(description = "Number of live plants per hectare.") //
    val plantingDensity: Int?,
    val plants: List<RecordedPlantPayload>?,
    @Schema(description = "Length of each edge of the monitoring plot in meters.")
    val sizeMeters: Int,
    val species: List<ObservationSpeciesResultsPayload>,
    val status: ObservationPlotStatus,
    @Schema(
        description =
            "ID of the stratum the monitoring plot was in at the time of the observation, if " +
                "any. Null if the plot wasn't in a stratum or if the stratum has since been " +
                "deleted."
    )
    val stratumId: StratumId?,
    @Schema(
        description =
            "Name of the stratum the monitoring plot was in at the time of the observation, if " +
                "any."
    )
    val stratumName: String?,
    @Schema(
        description =
            "ID of the substratum the monitoring plot was in at the time of the observation, if " +
                "any. Null if the plot wasn't in a substratum or if the substratum has since " +
                "been deleted."
    )
    val substratumId: SubstratumId?,
    @Schema(
        description =
            "Name of the substratum the monitoring plot was in at the time of the observation, " +
                "if any."
    )
    val substratumName: String?,
    @Schema(
        description =
            "If this is a permanent monitoring plot in this observation, percentage of plants that " +
                "have survived since t0 data."
    )
    val survivalRate: Int?,
    @Schema(
        description =
            "Total number of plants recorded. Includes all plants, regardless of live/dead " +
                "status or species."
    )
    val totalPlants: Int?,
    @Schema(
        description =
            "Total number of species observed, not counting dead plants. Includes plants with " +
                "Known and Other certainties. In the case of Other, each distinct user-supplied " +
                "species name is counted as a separate species for purposes of this total."
    )
    val totalSpecies: Int?,
    @Schema(description = "Information about plants of unknown species, if any were observed.")
    val unknownSpecies: ObservationSpeciesResultsPayload?,
) {
  constructor(
      model: ObservationMonitoringPlotResultsModel
  ) : this(
      biomassMeasurements = model.biomassDetails?.let { ExistingBiomassMeasurementPayload.of(it) },
      biomassStats = model.biomassStats?.let { BiomassStatsPayload(it) },
      boundary = model.boundary,
      claimedByName = model.claimedByName,
      claimedByUserId = model.claimedByUserId,
      completedTime = model.completedTime,
      conditions = model.conditions,
      coordinates = model.coordinates.map { ObservationMonitoringPlotCoordinatesPayload(it) },
      currentStratumId = model.currentStratumId,
      currentSubstratumId = model.currentSubstratumId,
      elevationMeters = model.elevationMeters,
      isAdHoc = model.isAdHoc,
      isPermanent = model.isPermanent,
      media = model.media.map { ObservationMonitoringPlotMediaPayload(it) },
      monitoringPlotId = model.monitoringPlotId,
      monitoringPlotName = "${model.monitoringPlotNumber}",
      monitoringPlotNumber = model.monitoringPlotNumber,
      notes = model.notes,
      overlappedByPlotIds = model.overlappedByPlotIds,
      overlapsWithPlotIds = model.overlapsWithPlotIds,
      pending = model.pending,
      plantingDensity = model.plantingDensity,
      plants = model.plants?.map { RecordedPlantPayload(it) },
      sizeMeters = model.sizeMeters,
      species =
          model.species
              .filter { it.certainty != RecordedSpeciesCertainty.Unknown }
              .map { ObservationSpeciesResultsPayload(it) },
      status = model.status,
      stratumId = model.stratumId,
      stratumName = model.stratumName,
      substratumId = model.substratumId,
      substratumName = model.substratumName,
      survivalRate = model.survivalRate,
      totalPlants = model.totalPlants,
      totalSpecies = model.totalSpecies,
      unknownSpecies =
          model.species
              .firstOrNull { it.certainty == RecordedSpeciesCertainty.Unknown }
              ?.let { ObservationSpeciesResultsPayload(it) },
  )

  // TODO: Remove this once frontend is updated to read the "media" property
  val photos: List<ObservationMonitoringPlotMediaPayload>
    get() = media
}

data class ObservationSubstratumResultsPayload(
    @Schema(description = "Area of this substratum in hectares.") //
    val areaHa: BigDecimal,
    val completedTime: Instant?,
    @Schema(
        description =
            "Estimated number of plants in substratum based on estimated planting density " +
                "and substratum area. Only present if the substratum has completed planting."
    )
    val estimatedPlants: Int?,
    @Schema(
        description =
            "Percentage of plants of all species that were dead in this substratum's permanent " +
                "monitoring plots."
    )
    val monitoringPlots: List<ObservationMonitoringPlotResultsPayload>,
    val name: String,
    @Schema(
        description =
            "True if the numbers in these results are stale and will be updated shortly. The " +
                "values shown are the most recently calculated ones."
    )
    val pending: Boolean,
    @Schema(
        description =
            "Estimated planting density for the substratum based on the observed planting densities " +
                "of monitoring plots."
    )
    val plantingDensity: Int?,
    val plantingDensityStdDev: Int?,
    @Schema(
        description =
            "ID of the substratum. Absent if the substratum was deleted after the observation."
    )
    val substratumId: SubstratumId?,
    val species: List<ObservationSpeciesResultsPayload>,
    val survivalRate: Int?,
    val survivalRateStdDev: Int?,
    @Schema(
        description =
            "Total number of plants recorded. Includes all plants, regardless of live/dead " +
                "status or species."
    )
    val totalPlants: Int?,
    @Schema(
        description =
            "Total number of species observed, not counting dead plants. Includes plants with " +
                "Known and Other certainties. In the case of Other, each distinct user-supplied " +
                "species name is counted as a separate species for purposes of this total."
    )
    val totalSpecies: Int?,
) {
  constructor(
      model: ObservationSubstratumResultsModel
  ) : this(
      areaHa = model.areaHa,
      completedTime = model.completedTime,
      estimatedPlants = model.estimatedPlants,
      monitoringPlots = model.monitoringPlots.map { ObservationMonitoringPlotResultsPayload(it) },
      name = model.name,
      pending = model.pending,
      plantingDensity = model.plantingDensity,
      plantingDensityStdDev = model.plantingDensityStdDev,
      substratumId = model.substratumId,
      species =
          model.species
              .filter { it.certainty != RecordedSpeciesCertainty.Unknown }
              .map { ObservationSpeciesResultsPayload(it) },
      survivalRate = model.survivalRate,
      survivalRateStdDev = model.survivalRateStdDev,
      totalPlants = model.totalPlants,
      totalSpecies = model.totalSpecies,
  )
}

data class ObservationStratumResultsPayload(
    @Schema(description = "Area of this stratum in hectares.") //
    val areaHa: BigDecimal,
    @Schema(
        description =
            "Biomass statistics for this stratum. Null for plant monitoring and ad hoc " +
                "observations."
    )
    val biomassStats: BiomassStatsPayload?,
    val completedTime: Instant?,
    @Schema(
        description =
            "Estimated number of plants in stratum based on estimated planting density and " +
                "stratum area. Only present if all the substrata in the stratum have been " +
                "marked as having completed planting."
    )
    val estimatedPlants: Int?,
    val name: String,
    @Schema(
        description =
            "Planting density for the stratum based only on the plots observed in this observation, " +
                "without carrying forward last-observed data for substrata that weren't observed. " +
                "In contrast to plantingDensity, which uses each substratum's most recent observation."
    )
    val observedDensity: Int?,
    @Schema(
        description =
            "True if the numbers in these results are stale and will be updated shortly. The " +
                "values shown are the most recently calculated ones."
    )
    val pending: Boolean,
    @Schema(
        description =
            "Estimated planting density for the stratum based on the observed planting densities " +
                "of monitoring plots."
    )
    val plantingDensity: Int?,
    val plantingDensityStdDev: Int?,
    @Schema(
        description = "ID of the stratum. Absent if the stratum was deleted after the observation."
    )
    val stratumId: StratumId?,
    val species: List<ObservationSpeciesResultsPayload>,
    @Schema(
        description =
            "Percentage of plants of all species in this stratum's permanent monitoring plots that " +
                "have survived since the t0 point."
    )
    val substrata: List<ObservationSubstratumResultsPayload>,
    val survivalRate: Int?,
    val survivalRateStdDev: Int?,
    @Schema(
        description =
            "Total number of plants recorded. Includes all plants, regardless of live/dead " +
                "status or species."
    )
    val totalPlants: Int?,
    @Schema(
        description =
            "Total number of species observed, not counting dead plants. Includes plants with " +
                "Known and Other certainties. In the case of Other, each distinct user-supplied " +
                "species name is counted as a separate species for purposes of this total."
    )
    val totalSpecies: Int?,
    @Schema(
        description =
            "Variability and plot count estimates recorded when this observation completed."
    )
    val variability: ObservationStratumVariabilityPayload? = null,
) {
  constructor(
      model: ObservationStratumResultsModel
  ) : this(
      areaHa = model.areaHa,
      biomassStats = model.biomassStats?.let { BiomassStatsPayload(it) },
      completedTime = model.completedTime,
      estimatedPlants = model.estimatedPlants,
      name = model.name,
      observedDensity = model.observedDensity,
      pending = model.pending,
      plantingDensity = model.plantingDensity,
      plantingDensityStdDev = model.plantingDensityStdDev,
      stratumId = model.stratumId,
      species =
          model.species
              .filter { it.certainty != RecordedSpeciesCertainty.Unknown }
              .map { ObservationSpeciesResultsPayload(it) },
      substrata = model.substrata.map { ObservationSubstratumResultsPayload(it) },
      survivalRate = model.survivalRate,
      survivalRateStdDev = model.survivalRateStdDev,
      totalPlants = model.totalPlants,
      totalSpecies = model.totalSpecies,
      variability = model.variability?.let(::ObservationStratumVariabilityPayload),
  )
}

@Schema(
    description = "Variability and plot count estimates for a stratum at observation completion."
)
data class ObservationStratumVariabilityPayload(
    val observationId: ObservationId,
    @Schema(
        description =
            "Number of completed assigned plots measured, including plots with zero live plants."
    )
    val sampledPlotCount: Int,
    @Schema(description = "True if fewer than five plots were measured.")
    val hasSmallSample: Boolean,
    @Schema(
        description =
            "Unrounded variability percentage. Absent if fewer than two plots were measured " +
                "or the mean live plant density was zero."
    )
    val measuredVariability: Double?,
    @Schema(description = "90% plausible range of the true variability, as percentages.")
    val plausibleVariabilityRange: PlausibleVariabilityRangePayload?,
    @Schema(description = "Configured permanent plus temporary plot count at completion.")
    val configuredPlotCountAtCompletion: Long?,
    @Schema(description = "Low, best, and high estimates of the required deployable plot count.")
    val estimatedPlotCountRange: ObservationPlotCountRangePayload?,
    @Schema(description = "Increase or decrease recommended at completion, if any.")
    val recommendation: ObservationPlotCountRecommendationPayload?,
) {
  constructor(
      model: ObservationStratumVariabilityModel
  ) : this(
      observationId = model.observationId,
      sampledPlotCount = model.sampledPlotCount,
      hasSmallSample = model.hasSmallSample,
      measuredVariability = model.measuredVariability,
      plausibleVariabilityRange =
          model.plausibleVariabilityRange?.let(::PlausibleVariabilityRangePayload),
      configuredPlotCountAtCompletion = model.configuredPlotCountAtCompletion,
      estimatedPlotCountRange =
          model.estimatedPlotCountRange?.let(::ObservationPlotCountRangePayload),
      recommendation = model.recommendation?.let(::ObservationPlotCountRecommendationPayload),
  )
}

data class PlausibleVariabilityRangePayload(val low: Double, val high: Double) {
  constructor(model: PlausibleVariabilityRange) : this(model.low, model.high)
}

data class ObservationPlotCountRangePayload(val low: Long, val best: Long, val high: Long) {
  constructor(model: ObservationPlotCountRange) : this(model.low, model.best, model.high)
}

data class ObservationPlotCountRecommendationPayload(
    val type: PlotCountRecommendationType,
    val recommendedPlotCount: Long,
    val resolution: PlotCountRecommendationResolution?,
) {
  constructor(
      model: ObservationPlotCountRecommendation
  ) : this(model.type, model.recommendedPlotCount, model.resolution)
}

data class ObservationResultsPayload(
    val adHocPlot: ObservationMonitoringPlotResultsPayload?,
    val areaHa: BigDecimal?,
    @Schema(
        deprecated = true,
        description = "Use the plot-level biomassMeasurements field instead.",
    )
    val biomassMeasurements: ExistingBiomassMeasurementPayload?,
    val completedTime: Instant?,
    @Schema(
        description =
            "Estimated total number of live plants at the site, based on the estimated planting " +
                "density and site size. Only present if all the substrata in the site have been " +
                "marked as having completed planting."
    )
    val estimatedPlants: Int?,
    @Schema(
        description =
            "Percentage of plants of all species that were dead in this site's permanent " +
                "monitoring plots."
    )
    val isAdHoc: Boolean,
    val observationId: ObservationId,
    @Schema(
        description =
            "Planting density for the site based only on the plots observed in this observation, " +
                "without carrying forward last-observed data for substrata that weren't observed. " +
                "In contrast to plantingDensity, which uses each substratum's most recent observation."
    )
    val observedDensity: Int?,
    @Schema(
        description =
            "True if the numbers in these results are stale and will be updated shortly. The " +
                "values shown are the most recently calculated ones."
    )
    val pending: Boolean,
    @Schema(
        description =
            "Estimated planting density for the site, based on the observed planting densities " +
                "of monitoring plots."
    )
    val plantingDensity: Int?,
    val plantingDensityStdDev: Int?,
    val plantingSiteHistoryId: PlantingSiteHistoryId?,
    val plantingSiteId: PlantingSiteId,
    val species: List<ObservationSpeciesResultsPayload>,
    val startDate: LocalDate,
    val state: ObservationState,
    val strata: List<ObservationStratumResultsPayload>,
    val survivalRate: Int?,
    val survivalRateStdDev: Int?,
    val totalPlants: Int?,
    val totalSpecies: Int?,
    val type: ObservationType,
) {
  constructor(
      model: ObservationResultsModel
  ) : this(
      adHocPlot = model.adHocPlot?.let { ObservationMonitoringPlotResultsPayload(it) },
      areaHa = model.areaHa,
      biomassMeasurements =
          model.adHocPlot?.biomassDetails?.let { ExistingBiomassMeasurementPayload.of(it) },
      completedTime = model.completedTime,
      estimatedPlants = model.estimatedPlants,
      isAdHoc = model.isAdHoc,
      observationId = model.observationId,
      observedDensity = model.observedDensity,
      pending = model.pending,
      plantingDensity = model.plantingDensity,
      plantingDensityStdDev = model.plantingDensityStdDev,
      plantingSiteHistoryId = model.plantingSiteHistoryId,
      plantingSiteId = model.plantingSiteId,
      species =
          model.species
              .filter { it.certainty != RecordedSpeciesCertainty.Unknown }
              .map { ObservationSpeciesResultsPayload(it) },
      startDate = model.startDate,
      state = model.state,
      strata = model.strata.map { ObservationStratumResultsPayload(it) },
      survivalRate = model.survivalRate,
      survivalRateStdDev = model.survivalRateStdDev,
      totalPlants = model.totalPlants,
      totalSpecies = model.totalSpecies,
      type = model.observationType,
  )
}
