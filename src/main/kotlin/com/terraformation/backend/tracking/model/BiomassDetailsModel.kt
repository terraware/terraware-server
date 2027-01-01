package com.terraformation.backend.tracking.model

import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.BiomassForestType
import com.terraformation.backend.db.tracking.MangroveTide
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationPlotPosition
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedTreeId
import com.terraformation.backend.db.tracking.SoilType
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.tracking.event.RecordedTreeUpdatedEventValues
import com.terraformation.backend.util.nullIfEquals
import java.math.BigDecimal
import java.time.Instant
import org.jooq.Field
import org.jooq.Record
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.Point

data class BiomassSpeciesKey(
    val speciesId: SpeciesId? = null,
    val scientificName: String? = null,
)

data class BiomassSpeciesModel(
    val isInvasive: Boolean,
    val isThreatened: Boolean,
    val speciesId: SpeciesId? = null,
    val scientificName: String? = null,
) {
  init {
    require((speciesId == null) xor (scientificName == null)) {
      "One of species ID or scientific name must be specified"
    }
  }
}

data class BiomassQuadratSpeciesModel(
    val abundanceCount: Int,
    val speciesId: SpeciesId? = null,
    val speciesName: String? = null,
)

data class BiomassQuadratModel(
    val description: String? = null,
    val species: Set<BiomassQuadratSpeciesModel>,
)

data class RecordedTreeModel<TreeId : RecordedTreeId?>(
    val id: TreeId,
    val boleHeightM: BigDecimal? = null,
    val description: String? = null,
    val diameterAtBreastHeightCm: BigDecimal? = null,
    val gpsCoordinates: Point?,
    val heightM: BigDecimal? = null,
    val isDead: Boolean,
    val plantOrigin: PlantOrigin? = null,
    val pointOfMeasurementM: BigDecimal? = null,
    val shrubDiameterCm: Int? = null,
    val speciesId: SpeciesId? = null,
    val speciesName: String? = null,
    val stemNumber: Int,
    val treeCrownDiameterCm: Int? = null,
    val treeGrowthForm: TreeGrowthForm?,
    val treeNumber: Int,
) {
  fun toEventValues(other: RecordedTreeModel<*>) =
      RecordedTreeUpdatedEventValues(
          boleHeightM = boleHeightM.nullIfEquals(other.boleHeightM),
          description = description.nullIfEquals(other.description),
          diameterAtBreastHeightCm =
              diameterAtBreastHeightCm.nullIfEquals(other.diameterAtBreastHeightCm),
          heightM = heightM.nullIfEquals(other.heightM),
          isDead = isDead.nullIfEquals(other.isDead),
          pointOfMeasurementM = pointOfMeasurementM.nullIfEquals(other.pointOfMeasurementM),
          shrubDiameterCm = shrubDiameterCm.nullIfEquals(other.shrubDiameterCm),
          treeCrownDiameterCm = treeCrownDiameterCm.nullIfEquals(other.treeCrownDiameterCm),
      )

  fun validateForBiomass() {
    if (speciesId == null && speciesName == null) {
      throw IllegalArgumentException("Tree $treeNumber: speciesId or speciesName missing")
    }
    if (boleHeightM?.signum() == -1) {
      throw IllegalArgumentException("Tree $treeNumber: boleHeight may not be negative")
    }
    if (diameterAtBreastHeightCm?.signum() == -1) {
      throw IllegalArgumentException("Tree $treeNumber: diameterAtBreastHeight may not be negative")
    }
    if (heightM?.signum() == -1) {
      throw IllegalArgumentException("Tree $treeNumber: height may not be negative")
    }
    if (pointOfMeasurementM?.signum() == -1) {
      throw IllegalArgumentException("Tree $treeNumber: pointOfMeasurement may not be negative")
    }
    if (shrubDiameterCm != null && shrubDiameterCm < 0) {
      throw IllegalArgumentException("Tree $treeNumber: shrubDiameter may not be negative")
    }
    if (treeCrownDiameterCm != null && treeCrownDiameterCm < 0) {
      throw IllegalArgumentException("Tree $treeNumber: treeCrownDiameter may not be negative")
    }
    when (requireNotNull(treeGrowthForm) { "Tree $treeNumber: treeGrowthForm missing" }) {
      TreeGrowthForm.Shrub -> {
        if (boleHeightM != null) {
          throw IllegalArgumentException("Tree $treeNumber: boleHeight not allowed for Shrub")
        }
        if (diameterAtBreastHeightCm != null) {
          throw IllegalArgumentException(
              "Tree $treeNumber: diameterAtBreastHeight not allowed for Shrub"
          )
        }
        if (heightM != null) {
          throw IllegalArgumentException("Tree $treeNumber: height not allowed for Shrub")
        }
        if (pointOfMeasurementM != null) {
          throw IllegalArgumentException(
              "Tree $treeNumber: pointOfMeasurement not allowed for Shrub"
          )
        }
        if (shrubDiameterCm == null) {
          throw IllegalArgumentException("Tree $treeNumber: shrubDiameter missing for Shrub")
        }
        if (treeCrownDiameterCm != null) {
          throw IllegalArgumentException(
              "Tree $treeNumber: treeCrownDiameter not allowed for Shrub"
          )
        }
        if (stemNumber != 1) {
          throw IllegalArgumentException("Tree $treeNumber: Stem number must be 1 for Shrub")
        }
      }
      TreeGrowthForm.Tree -> {
        if (diameterAtBreastHeightCm == null) {
          throw IllegalArgumentException(
              "Tree $treeNumber: diameterAtBreastHeight missing for Tree"
          )
        }
        if (pointOfMeasurementM == null) {
          throw IllegalArgumentException("Tree $treeNumber: pointOfMeasurement missing for Tree")
        }
        if (heightM == null) {
          throw IllegalArgumentException("Tree $treeNumber: height missing for Tree")
        }
        if (shrubDiameterCm != null) {
          throw IllegalArgumentException("Tree $treeNumber: shrubDiameter not allowed for Tree")
        }
        if (stemNumber != 1) {
          throw IllegalArgumentException("Tree $treeNumber: Stem number must be 1 for Tree")
        }
      }
      TreeGrowthForm.Stem -> {
        if (diameterAtBreastHeightCm == null) {
          throw IllegalArgumentException(
              "Tree $treeNumber: diameterAtBreastHeight missing for Stem"
          )
        }
        if (pointOfMeasurementM == null) {
          throw IllegalArgumentException("Tree $treeNumber: pointOfMeasurement missing for Stem")
        }
      }
    }
  }

  /**
   * Validates this tree for plant monitoring and returns its [RecordedPlantStatus].
   *
   * Rejects biomass measurements and combinations of origin and liveness that plant monitoring
   * cannot represent.
   */
  fun validatedPlantStatus(): RecordedPlantStatus {
    requireNotNull(gpsCoordinates) { "Plant $treeNumber: GPS coordinates missing" }
    require(stemNumber == 1) { "Plant $treeNumber: Stem number must be 1" }
    require(
        treeGrowthForm == null &&
            boleHeightM == null &&
            diameterAtBreastHeightCm == null &&
            heightM == null &&
            pointOfMeasurementM == null &&
            shrubDiameterCm == null &&
            treeCrownDiameterCm == null
    ) {
      "Plant $treeNumber: Growth form and measurements are not allowed"
    }

    return when (plantOrigin) {
      PlantOrigin.Planted -> if (isDead) RecordedPlantStatus.Dead else RecordedPlantStatus.Live
      PlantOrigin.PreExisting -> {
        require(!isDead) { "Plant $treeNumber: Pre-existing plants must be alive" }
        RecordedPlantStatus.Existing
      }
      else -> throw IllegalArgumentException("Plant $treeNumber: Invalid origin $plantOrigin")
    }
  }

  companion object {
    fun of(
        record: Record,
        gpsCoordinatesField: Field<Geometry?> = RECORDED_TREES.GPS_COORDINATES,
    ): ExistingRecordedTreeModel {
      return with(RECORDED_TREES) {
        ExistingRecordedTreeModel(
            boleHeightM = record[BOLE_HEIGHT_M],
            description = record[DESCRIPTION],
            diameterAtBreastHeightCm = record[DIAMETER_AT_BREAST_HEIGHT_CM],
            gpsCoordinates = record[gpsCoordinatesField] as? Point,
            heightM = record[HEIGHT_M],
            id = record[ID]!!,
            isDead = record[IS_DEAD]!!,
            plantOrigin = record[PLANT_ORIGIN_ID],
            pointOfMeasurementM = record[POINT_OF_MEASUREMENT_M],
            shrubDiameterCm = record[SHRUB_DIAMETER_CM],
            speciesId = record[recordedTreesBiomassSpeciesIdFkey.SPECIES_ID],
            speciesName = record[recordedTreesBiomassSpeciesIdFkey.SCIENTIFIC_NAME],
            stemNumber = record[STEM_NUMBER]!!,
            treeCrownDiameterCm = record[TREE_CROWN_DIAMETER_CM],
            treeGrowthForm = record[TREE_GROWTH_FORM_ID],
            treeNumber = record[TREE_NUMBER]!!,
        )
      }
    }
  }
}

typealias ExistingRecordedTreeModel = RecordedTreeModel<RecordedTreeId>

typealias NewRecordedTreeModel = RecordedTreeModel<Nothing?>

data class BiomassDetailsModel<
    ID : ObservationId?,
    PlotId : MonitoringPlotId?,
    TreeId : RecordedTreeId?,
>(
    /**
     * Species that were seen in the plot but have no tree or quadrat measurements there. Each of
     * these is also included in [species]. Ignored when inserting new biomass details; additional
     * species are inferred from the entries in [species] that have no measurements.
     */
    val additionalSpecies: Set<BiomassSpeciesModel> = emptySet(),
    val description: String? = null,
    val forestType: BiomassForestType,
    val herbaceousCoverPercent: Int,
    val observationId: ID,
    val ph: BigDecimal? = null,
    val quadrats: Map<ObservationPlotPosition, BiomassQuadratModel> = emptyMap(),
    val salinityPpt: BigDecimal? = null,
    val smallTreeCountRange: Pair<Int, Int>,
    val soilAssessment: String,
    val soilType: SoilType? = null,
    val species: Set<BiomassSpeciesModel> = emptySet(),
    val plotId: PlotId,
    val tide: MangroveTide? = null,
    val tideTime: Instant? = null,
    val trees: List<RecordedTreeModel<TreeId>> = emptyList(),
    val waterDepthCm: Int? = null,
) {
  fun validate() {
    val nonNullWaterValues = listOfNotNull(ph, salinityPpt, tide, tideTime, waterDepthCm)

    if (nonNullWaterValues.isNotEmpty()) {
      when (forestType) {
        BiomassForestType.Mangrove -> {
          if (nonNullWaterValues.size != 5) {
            throw IllegalStateException(
                "Water measurements must either all be set or all be absent"
            )
          }
        }
        BiomassForestType.Terrestrial -> {
          throw IllegalStateException("Water measurements not allowed for Terrestrial forest type")
        }
      }
    }

    validatePlotDescription(description)

    // Map of tree number to list of stem numbers
    val treesByNumbers = trees.groupBy { it.treeNumber }

    treesByNumbers.forEach { (treeNumber, trees) ->
      val stemNumbers = trees.map { it.stemNumber }
      if (stemNumbers.distinct() != stemNumbers) {
        throw IllegalStateException("Tree $treeNumber contains duplicates")
      }

      if (trees.size > 1) {
        if (!trees.all { it.treeGrowthForm == trees[0].treeGrowthForm }) {
          throw IllegalStateException("Tree $treeNumber consists of multiple growth forms")
        }

        if (trees[0].treeGrowthForm != TreeGrowthForm.Stem) {
          throw IllegalStateException(
              "Tree $treeNumber consists of multiple stems, but does not have growth form Stem"
          )
        }

        if (
            !trees.all {
              it.speciesName == trees[0].speciesName && it.speciesId == trees[0].speciesId
            }
        ) {
          throw IllegalStateException("Tree $treeNumber consists of multiple species")
        }

        if (!trees.all { it.plantOrigin == trees[0].plantOrigin }) {
          throw IllegalStateException("Tree $treeNumber consists of multiple plant origins")
        }
      }
    }

    trees.forEach { it.validateForBiomass() }
  }
}

typealias ExistingBiomassDetailsModel =
    BiomassDetailsModel<ObservationId, MonitoringPlotId, RecordedTreeId>

typealias NewBiomassDetailsModel = BiomassDetailsModel<Nothing?, Nothing?, Nothing?>

internal fun validatePlotDescription(description: String?) {
  require(description == null || description.codePointCount(0, description.length) <= 50) {
    "Description must not be longer than 50 characters."
  }
}
