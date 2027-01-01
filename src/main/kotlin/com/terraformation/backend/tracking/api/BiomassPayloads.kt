package com.terraformation.backend.tracking.api

import com.fasterxml.jackson.annotation.JsonAlias
import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.annotation.JsonTypeName
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.BiomassForestType
import com.terraformation.backend.db.tracking.MangroveTide
import com.terraformation.backend.db.tracking.ObservationPlotPosition
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.RecordedTreeId
import com.terraformation.backend.db.tracking.SoilType
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.tracking.model.BiomassQuadratModel
import com.terraformation.backend.tracking.model.BiomassQuadratSpeciesModel
import com.terraformation.backend.tracking.model.BiomassSpeciesKey
import com.terraformation.backend.tracking.model.BiomassSpeciesModel
import com.terraformation.backend.tracking.model.ExistingBiomassDetailsModel
import com.terraformation.backend.tracking.model.ExistingRecordedTreeModel
import com.terraformation.backend.tracking.model.NewBiomassDetailsModel
import com.terraformation.backend.tracking.model.NewRecordedTreeModel
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.ws.rs.BadRequestException
import java.math.BigDecimal
import java.time.Instant
import org.hibernate.validator.constraints.CodePointLength
import org.locationtech.jts.geom.Point

data class BiomassSpeciesPayload(
    val isInvasive: Boolean,
    val isThreatened: Boolean,
    val scientificName: String?,
    val speciesId: SpeciesId?,
) {
  constructor(
      model: BiomassSpeciesModel
  ) : this(
      isInvasive = model.isInvasive,
      isThreatened = model.isThreatened,
      speciesId = model.speciesId,
      scientificName = model.scientificName,
  )

  fun toModel(): BiomassSpeciesModel {
    return BiomassSpeciesModel(
        isInvasive = isInvasive,
        isThreatened = isThreatened,
        scientificName = scientificName,
        speciesId = speciesId,
    )
  }
}

data class ExistingBiomassQuadratPayload(
    val description: String?,
    val position: ObservationPlotPosition,
    val species: List<ExistingBiomassQuadratSpeciesPayload>,
) {
  constructor(
      model: BiomassQuadratModel,
      position: ObservationPlotPosition,
      species: Map<BiomassSpeciesKey, BiomassSpeciesModel>,
  ) : this(
      description = model.description,
      position = position,
      species = model.species.map { ExistingBiomassQuadratSpeciesPayload(it, species) },
  )
}

data class ExistingBiomassQuadratSpeciesPayload(
    val abundanceCount: Int,
    val isInvasive: Boolean,
    val isThreatened: Boolean,
    val speciesId: SpeciesId?,
    val speciesName: String?,
) {
  constructor(
      model: BiomassQuadratSpeciesModel,
      species: Map<BiomassSpeciesKey, BiomassSpeciesModel>,
  ) : this(
      abundanceCount = model.abundanceCount,
      isInvasive = species[BiomassSpeciesKey(model.speciesId, model.speciesName)]!!.isInvasive,
      isThreatened = species[BiomassSpeciesKey(model.speciesId, model.speciesName)]!!.isThreatened,
      speciesId = model.speciesId,
      speciesName = model.speciesName,
  )

  @get:Schema(description = "Use abundanceCount instead.", deprecated = true)
  val abundancePercent: Int
    get() = abundanceCount
}

data class NewBiomassQuadratPayload(
    val description: String?,
    val position: ObservationPlotPosition,
    val species: List<NewBiomassQuadratSpeciesPayload>,
) {
  fun toModel(): BiomassQuadratModel {
    return BiomassQuadratModel(
        description = description,
        species = species.map { it.toModel() }.toSet(),
    )
  }
}

data class NewBiomassQuadratSpeciesPayload(
    @Min(0)
    @Max(25) //
    val abundanceCount: Int?,
    @Min(0)
    @Max(25)
    @Schema(description = "Use abundanceCount instead.", deprecated = true) //
    val abundancePercent: Int?,
    val speciesId: SpeciesId?,
    val speciesName: String?,
) {
  fun toModel(): BiomassQuadratSpeciesModel {
    return BiomassQuadratSpeciesModel(
        abundanceCount =
            abundanceCount
                ?: abundancePercent
                ?: throw BadRequestException("Abundance count must be between 0 and 25"),
        speciesId = speciesId,
        speciesName = speciesName,
    )
  }
}

data class ExistingTreePayload(
    @Schema(description = "Measured in meters.") //
    val boleHeight: BigDecimal?,
    val description: String?,
    @Schema(description = "Measured in centimeters.") //
    val diameterAtBreastHeight: BigDecimal?,
    val gpsCoordinates: Point?,
    @Schema(description = "Measured in meters.") //
    val height: BigDecimal?,
    val id: RecordedTreeId,
    val isDead: Boolean,
    val isInvasive: Boolean,
    val isThreatened: Boolean,
    @Schema(description = "Null if the origin was not recorded.") //
    val plantOrigin: PlantOrigin?,
    @Schema(description = "Measured in meters.") //
    val pointOfMeasurement: BigDecimal?,
    @Schema(description = "Measured in centimeters.") //
    val shrubDiameter: Int?,
    val speciesId: SpeciesId?,
    val speciesName: String?,
    val stemNumber: Int,
    @Schema(description = "Measured in centimeters.") //
    val treeCrownDiameter: Int?,
    val treeGrowthForm: TreeGrowthForm,
    val treeNumber: Int,
) {
  constructor(
      model: ExistingRecordedTreeModel,
      species: Map<BiomassSpeciesKey, BiomassSpeciesModel>,
  ) : this(
      boleHeight = model.boleHeightM,
      description = model.description,
      diameterAtBreastHeight = model.diameterAtBreastHeightCm,
      gpsCoordinates = model.gpsCoordinates,
      height = model.heightM,
      id = model.id,
      isDead = model.isDead,
      isInvasive = species[BiomassSpeciesKey(model.speciesId, model.speciesName)]!!.isInvasive,
      isThreatened = species[BiomassSpeciesKey(model.speciesId, model.speciesName)]!!.isThreatened,
      plantOrigin = model.plantOrigin,
      pointOfMeasurement = model.pointOfMeasurementM,
      shrubDiameter = model.shrubDiameterCm,
      speciesId = model.speciesId,
      speciesName = model.speciesName,
      stemNumber = model.stemNumber,
      treeCrownDiameter = model.treeCrownDiameterCm,
      treeGrowthForm = model.treeGrowthForm!!,
      treeNumber = model.treeNumber,
  )

  @get:Schema(description = "Use stemNumber instead.", deprecated = true)
  val trunkNumber: Int
    get() = stemNumber
}

@JsonSubTypes(
    JsonSubTypes.Type(name = "shrub", value = NewShrubPayload::class),
    JsonSubTypes.Type(name = "tree", value = NewTreeWithStemsPayload::class),
)
@JsonTypeInfo(
    use = JsonTypeInfo.Id.NAME,
    include = JsonTypeInfo.As.PROPERTY,
    property = "growthForm",
)
sealed interface NewTreePayload {
  @get:Schema(description = "GPS coordinates where plant was observed.") //
  val gpsCoordinates: Point?
  @get:Schema(
      description =
          "Defaults to PreExisting for baseline surveys and Planted for other observations."
  )
  val plantOrigin: PlantOrigin?
  val speciesId: SpeciesId?
  val speciesName: String?

  fun toTreeModels(treeNumber: Int): List<NewRecordedTreeModel>
}

@JsonTypeName("shrub")
data class NewShrubPayload(
    val description: String?,
    override val gpsCoordinates: Point? = null,
    val isDead: Boolean,
    override val plantOrigin: PlantOrigin? = null,
    override val speciesId: SpeciesId?,
    override val speciesName: String?,
    @Schema(description = "Measured in centimeters.") //
    val shrubDiameter: Int,
) : NewTreePayload {
  override fun toTreeModels(treeNumber: Int): List<NewRecordedTreeModel> {
    return listOf(
        NewRecordedTreeModel(
            id = null,
            description = description,
            diameterAtBreastHeightCm = null,
            gpsCoordinates = gpsCoordinates,
            heightM = null,
            isDead = isDead,
            plantOrigin = plantOrigin,
            pointOfMeasurementM = null,
            shrubDiameterCm = shrubDiameter,
            speciesId = speciesId,
            speciesName = speciesName,
            stemNumber = 1,
            treeGrowthForm = TreeGrowthForm.Shrub,
            treeNumber = treeNumber,
        )
    )
  }
}

data class NewStemPayload(
    @Min(0)
    @Schema(description = "Measured in meters.") //
    val boleHeight: BigDecimal?,
    @Schema(description = "Measured in centimeters.") //
    val diameterAtBreastHeight: BigDecimal,
    @Schema(description = "Measured in meters.") //
    val height: BigDecimal?,
    @Schema(description = "Measured in meters.") //
    val pointOfMeasurement: BigDecimal,
    val description: String?,
    val isDead: Boolean,
    @Schema(description = "Measured in centimeters.") //
    val treeCrownDiameter: Int?,
) {
  fun toTreeModel(
      gpsCoordinates: Point?,
      growthForm: TreeGrowthForm,
      speciesId: SpeciesId?,
      speciesName: String?,
      treeNumber: Int,
      stemNumber: Int,
      plantOrigin: PlantOrigin?,
  ): NewRecordedTreeModel {
    return NewRecordedTreeModel(
        id = null,
        boleHeightM = boleHeight,
        description = description,
        diameterAtBreastHeightCm = diameterAtBreastHeight,
        gpsCoordinates = gpsCoordinates,
        heightM = height,
        isDead = isDead,
        plantOrigin = plantOrigin,
        pointOfMeasurementM = pointOfMeasurement,
        shrubDiameterCm = null,
        speciesId = speciesId,
        speciesName = speciesName,
        stemNumber = stemNumber,
        treeCrownDiameterCm = treeCrownDiameter,
        treeGrowthForm = growthForm,
        treeNumber = treeNumber,
    )
  }
}

@JsonTypeName("tree")
data class NewTreeWithStemsPayload(
    override val gpsCoordinates: Point? = null,
    override val plantOrigin: PlantOrigin? = null,
    override val speciesId: SpeciesId?,
    override val speciesName: String?,
    @JsonAlias("trunks") val stems: List<NewStemPayload>,
) : NewTreePayload {
  override fun toTreeModels(treeNumber: Int): List<NewRecordedTreeModel> {
    if (stems.isEmpty()) {
      throw IllegalArgumentException("Tree $treeNumber has no stems.")
    }

    val growthForm =
        if (stems.size > 1) {
          TreeGrowthForm.Stem
        } else {
          TreeGrowthForm.Tree
        }

    return stems.mapIndexed { index, stem ->
      stem.toTreeModel(
          gpsCoordinates,
          growthForm,
          speciesId,
          speciesName,
          treeNumber,
          index + 1,
          plantOrigin,
      )
    }
  }
}

data class BiomassTreeSpeciesResultsPayload(
    val speciesId: SpeciesId?,
    @Schema(
        description =
            "Scientific name of the species. Only set for species that were recorded by name " +
                "rather than by species ID."
    )
    val speciesName: String?,
    @Schema(
        description =
            "Number of live recorded trees and shrubs of this species. A multi-stem tree " +
                "counts as one tree if any of its stems is live."
    )
    val totalLive: Int,
    @Schema(
        description =
            "Number of dead recorded trees and shrubs of this species. A multi-stem tree " +
                "counts as one dead tree only if all of its stems are dead."
    )
    val totalDead: Int,
)

data class ExistingBiomassMeasurementPayload(
    val additionalSpecies: List<BiomassSpeciesPayload>,
    val description: String?,
    val forestType: BiomassForestType,
    val herbaceousCoverPercent: Int,
    @Schema(
        description =
            "Only valid for Mangrove forests. A null value indicates that there was no water."
    )
    val ph: BigDecimal?,
    val quadrats: List<ExistingBiomassQuadratPayload>,
    @Schema(
        description =
            "Measured in ppt. Only valid for Mangrove forests. A null value indicates that there " +
                "was no water."
    )
    val salinity: BigDecimal?,
    val smallTreeCountLow: Int,
    val smallTreeCountHigh: Int,
    val soilAssessment: String,
    val soilType: SoilType?,
    @Schema(
        description =
            "Low or high tide. Only valid for Mangrove forests. A null value indicates that " +
                "there was no water."
    )
    val tide: MangroveTide?,
    @Schema(
        description =
            "Time when tide is observed. Only valid for Mangrove forests. A null value indicates " +
                "that there was no water."
    )
    val tideTime: Instant?,
    @Schema(
        description =
            "Number of dead recorded trees and shrubs across all species. A multi-stem tree " +
                "counts as one dead tree only if all of its stems are dead."
    )
    val totalDead: Int,
    @Schema(
        description =
            "Number of live recorded trees and shrubs across all species. A multi-stem tree " +
                "counts as one tree if any of its stems is live."
    )
    val totalLive: Int,
    @ArraySchema(
        arraySchema = Schema(description = "Live and dead plant counts per recorded species.")
    )
    val treeSpecies: List<BiomassTreeSpeciesResultsPayload>,
    val treeSpeciesCount: Int,
    val trees: List<ExistingTreePayload>,
    @Schema(
        description =
            "Measured in centimeters. Only valid for Mangrove forests. A null value indicates " +
                "that there was no water."
    )
    val waterDepth: Int?,
) {
  companion object {
    fun of(model: ExistingBiomassDetailsModel): ExistingBiomassMeasurementPayload {
      val species = model.species.associateBy { BiomassSpeciesKey(it.speciesId, it.scientificName) }

      val treeSpecies = species.filterKeys { key ->
        model.trees.any { BiomassSpeciesKey(it.speciesId, it.speciesName) == key }
      }

      val treeSpeciesResults =
          model.trees
              .groupBy { tree ->
                if (tree.speciesId != null) {
                  BiomassSpeciesKey(speciesId = tree.speciesId)
                } else {
                  BiomassSpeciesKey(scientificName = tree.speciesName)
                }
              }
              .map { (key, trees) ->
                val (totalLive, totalDead) = liveAndDeadTreeCounts(trees)
                BiomassTreeSpeciesResultsPayload(
                    speciesId = key.speciesId,
                    speciesName = key.scientificName,
                    totalLive = totalLive,
                    totalDead = totalDead,
                )
              }

      val (totalLive, totalDead) = liveAndDeadTreeCounts(model.trees)

      return ExistingBiomassMeasurementPayload(
          additionalSpecies = model.additionalSpecies.map { BiomassSpeciesPayload(it) },
          description = model.description,
          forestType = model.forestType,
          herbaceousCoverPercent = model.herbaceousCoverPercent,
          ph = model.ph,
          quadrats =
              model.quadrats.map { (position, quadrat) ->
                ExistingBiomassQuadratPayload(quadrat, position, species)
              },
          salinity = model.salinityPpt,
          smallTreeCountLow = model.smallTreeCountRange.first,
          smallTreeCountHigh = model.smallTreeCountRange.second,
          soilAssessment = model.soilAssessment,
          soilType = model.soilType,
          tide = model.tide,
          tideTime = model.tideTime,
          totalDead = totalDead,
          totalLive = totalLive,
          treeSpecies = treeSpeciesResults,
          treeSpeciesCount = treeSpecies.size,
          trees = model.trees.map { ExistingTreePayload(it, species) },
          waterDepth = model.waterDepthCm,
      )
    }

    /**
     * Returns the number of live and dead trees. A tree is live if at least one of its stems is
     * live, and dead only if all of its stems are dead.
     */
    private fun liveAndDeadTreeCounts(trees: List<ExistingRecordedTreeModel>): Pair<Int, Int> {
      val treeGroups = trees.groupBy { it.treeNumber }.values
      return treeGroups.count { tree -> tree.any { !it.isDead } } to
          treeGroups.count { tree -> tree.all { it.isDead } }
    }
  }
}

@Schema(
    description =
        "Measurements for terrestrial and mangrove biomass observations. Water measurements must " +
            "either all be present or all be absent if forestType is Mangrove."
)
data class NewBiomassMeasurementPayload(
    @field:CodePointLength(max = 50) val description: String?,
    val forestType: BiomassForestType,
    @Schema(minimum = "0", maximum = "100") //
    val herbaceousCoverPercent: Int,
    @Schema(
        description =
            "Only valid for Mangrove forests. A null value indicates that there was no water.",
        minimum = "0",
        maximum = "14",
    )
    val ph: BigDecimal?,
    val quadrats: List<NewBiomassQuadratPayload>,
    @Schema(
        description =
            "Measured in ppt. Only valid for Mangrove forests. A null value indicates that " +
                "there was no water.",
        minimum = "0",
    )
    val salinity: BigDecimal?,
    @Schema(minimum = "0") //
    val smallTreeCountLow: Int,
    @Schema(minimum = "smallTreeCountLow") //
    val smallTreeCountHigh: Int,
    val soilAssessment: String,
    val soilType: SoilType?,
    @Schema(
        description =
            "Low or high tide. Only valid for Mangrove forests. A null value indicates that " +
                "there was no water."
    )
    val tide: MangroveTide?,
    @Schema(
        description =
            "Time when tide is observed. Only valid for Mangrove forests. A null value " +
                "indicates that there was no water."
    )
    val tideTime: Instant?,
    val trees: List<NewTreePayload>,
    @Schema(
        description =
            "List of herbaceous and tree species. Includes all recorded quadrat and additional " +
                "herbaceous species and recorded tree species. Species not assigned to a quadrat or " +
                "recorded trees will be saved as an additional herbaceous species."
    )
    val species: List<BiomassSpeciesPayload>,
    @Schema(
        description =
            "Measured in centimeters. Only valid for Mangrove forests. A null value indicates " +
                "that there was no water."
    )
    val waterDepth: Int?,
) {
  fun toModel(): NewBiomassDetailsModel {
    return NewBiomassDetailsModel(
        description = description,
        forestType = forestType,
        herbaceousCoverPercent = herbaceousCoverPercent,
        observationId = null,
        ph = ph,
        quadrats = quadrats.associateBy { it.position }.mapValues { it.value.toModel() },
        salinityPpt = salinity,
        smallTreeCountRange = smallTreeCountLow to smallTreeCountHigh,
        soilAssessment = soilAssessment,
        soilType = soilType,
        species = species.map { it.toModel() }.toSet(),
        plotId = null,
        tide = tide,
        tideTime = tideTime,
        trees = trees.flatMapIndexed { index, tree -> tree.toTreeModels(index + 1) },
        waterDepthCm = waterDepth,
    )
  }
}
