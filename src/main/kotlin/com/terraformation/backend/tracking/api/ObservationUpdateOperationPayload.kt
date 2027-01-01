package com.terraformation.backend.tracking.api

import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.annotation.JsonTypeName
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.BiomassForestType
import com.terraformation.backend.db.tracking.MangroveTide
import com.terraformation.backend.db.tracking.ObservableCondition
import com.terraformation.backend.db.tracking.ObservationPlotPosition
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.RecordedTreeId
import com.terraformation.backend.db.tracking.SoilType
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.tracking.model.EditableBiomassDetailsModel
import com.terraformation.backend.tracking.model.EditableBiomassQuadratDetailsModel
import com.terraformation.backend.tracking.model.EditableBiomassQuadratSpeciesModel
import com.terraformation.backend.tracking.model.EditableBiomassSpeciesModel
import com.terraformation.backend.tracking.model.EditableMonitoringSpeciesModel
import com.terraformation.backend.tracking.model.EditableObservationPlotDetailsModel
import com.terraformation.backend.tracking.model.ExistingRecordedTreeModel
import com.terraformation.backend.tracking.model.NewRecordedTreeModel
import com.terraformation.backend.util.patchNullable
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.valueextraction.Unwrapping
import java.math.BigDecimal
import java.time.Instant
import java.util.Optional
import org.hibernate.validator.constraints.CodePointLength

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
sealed interface ObservationUpdateOperationPayload

@JsonTypeName("QuadratSpecies")
data class QuadratSpeciesUpdateOperationPayload(
    val abundance: Int?,
    val position: ObservationPlotPosition,
    @Schema(description = "ID of species to update. Either this or scientificName must be present.")
    val speciesId: SpeciesId?,
    @Schema(description = "Name of species to update. Either this or speciesId must be present.")
    val scientificName: String?,
) : ObservationUpdateOperationPayload {
  fun applyTo(model: EditableBiomassQuadratSpeciesModel): EditableBiomassQuadratSpeciesModel {
    return model.copy(
        abundance = abundance ?: model.abundance,
    )
  }
}

@JsonTypeName("CreateQuadratSpecies")
data class CreateQuadratSpeciesOperationPayload(
    @Schema(description = "Abundance count, from 0 through 25.", minimum = "0", maximum = "25")
    val abundance: Int,
    val position: ObservationPlotPosition,
    @Schema(
        description =
            "ID of species to add. Exactly one of this or scientificName must be specified."
    )
    val speciesId: SpeciesId?,
    @Schema(
        description = "Name of species to add. Exactly one of this or speciesId must be specified."
    )
    val scientificName: String?,
) : ObservationUpdateOperationPayload

@JsonTypeName("DeleteQuadratSpecies")
data class DeleteQuadratSpeciesOperationPayload(
    val position: ObservationPlotPosition,
    @Schema(
        description =
            "ID of species to delete. Exactly one of this or scientificName must be specified."
    )
    val speciesId: SpeciesId?,
    @Schema(
        description =
            "Name of species to delete. Exactly one of this or speciesId must be specified."
    )
    val scientificName: String?,
) : ObservationUpdateOperationPayload

@JsonTypeName("Quadrat")
data class QuadratUpdateOperationPayload(
    val description: Optional<String>?,
    val position: ObservationPlotPosition,
) : ObservationUpdateOperationPayload {
  fun applyTo(model: EditableBiomassQuadratDetailsModel): EditableBiomassQuadratDetailsModel {
    return model.copy(
        description = description.patchNullable(model.description),
    )
  }
}

@JsonTypeName("BiomassSpecies")
data class BiomassSpeciesUpdateOperationPayload(
    val isInvasive: Boolean?,
    val isThreatened: Boolean?,
    @Schema(description = "ID of species to update. Either this or scientificName must be present.")
    val speciesId: SpeciesId?,
    @Schema(description = "Name of species to update. Either this or speciesId must be present.")
    val scientificName: String?,
) : ObservationUpdateOperationPayload {
  fun applyTo(model: EditableBiomassSpeciesModel): EditableBiomassSpeciesModel {
    return model.copy(
        isInvasive = isInvasive ?: model.isInvasive,
        isThreatened = isThreatened ?: model.isThreatened,
    )
  }
}

@JsonTypeName("CreateBiomassSpecies")
data class CreateBiomassSpeciesOperationPayload(
    @Schema(
        description =
            "ID of species to add. Exactly one of this or scientificName must be specified."
    )
    val speciesId: SpeciesId?,
    @Schema(
        description =
            "Scientific name of species to add. Exactly one of this or speciesId must be specified."
    )
    val scientificName: String?,
    @Schema(description = "Whether the species is invasive.") //
    val isInvasive: Boolean,
    @Schema(description = "Whether the species is threatened.") //
    val isThreatened: Boolean,
) : ObservationUpdateOperationPayload

@JsonTypeName("DeleteBiomassSpecies")
data class DeleteBiomassSpeciesOperationPayload(
    @Schema(
        description =
            "ID of species to delete. Exactly one of this or scientificName must be specified."
    )
    val speciesId: SpeciesId?,
    @Schema(
        description =
            "Name of species to delete. Exactly one of this or speciesId must be specified."
    )
    val scientificName: String?,
) : ObservationUpdateOperationPayload

@JsonTypeName("Biomass")
data class BiomassUpdateOperationPayload(
    @field:CodePointLength(max = 50, payload = [Unwrapping.Unwrap::class])
    val description: Optional<String>?,
    val forestType: BiomassForestType?,
    val herbaceousCoverPercent: Int?,
    val ph: Optional<BigDecimal>?,
    val salinity: Optional<BigDecimal>?,
    val smallTreeCountLow: Int?,
    val smallTreeCountHigh: Int?,
    val soilAssessment: String?,
    val soilType: Optional<SoilType>?,
    val tide: Optional<MangroveTide>?,
    val tideTime: Optional<Instant>?,
    val waterDepth: Optional<Int>?,
) : ObservationUpdateOperationPayload {
  fun applyTo(model: EditableBiomassDetailsModel): EditableBiomassDetailsModel {
    return model.copy(
        description = description.patchNullable(model.description),
        forestType = forestType ?: model.forestType,
        herbaceousCoverPercent = herbaceousCoverPercent ?: model.herbaceousCoverPercent,
        ph = ph.patchNullable(model.ph),
        salinityPpt = salinity.patchNullable(model.salinityPpt),
        smallTreeCountRange =
            (smallTreeCountLow ?: model.smallTreeCountRange.first) to
                (smallTreeCountHigh ?: model.smallTreeCountRange.second),
        soilAssessment = soilAssessment ?: model.soilAssessment,
        soilType = soilType.patchNullable(model.soilType),
        tide = tide.patchNullable(model.tide),
        tideTime = tideTime.patchNullable(model.tideTime),
        waterDepthCm = waterDepth.patchNullable(model.waterDepthCm),
    )
  }
}

@JsonTypeName("MonitoringSpecies")
data class MonitoringSpeciesUpdateOperationPayload(
    val certainty: RecordedSpeciesCertainty,
    @Schema(
        description = "Required if certainty is Known. Ignored if certainty is Other or Unknown."
    )
    val speciesId: SpeciesId?,
    @Schema(
        description = "Required if certainty is Other. Ignored if certainty is Known or Unknown."
    )
    val speciesName: String?,
    val totalDead: Int?,
    val totalExisting: Int?,
    val totalLive: Int?,
) : ObservationUpdateOperationPayload {
  fun applyTo(model: EditableMonitoringSpeciesModel): EditableMonitoringSpeciesModel {
    return model.copy(
        totalDead = totalDead ?: model.totalDead,
        totalExisting = totalExisting ?: model.totalExisting,
        totalLive = totalLive ?: model.totalLive,
    )
  }
}

@JsonTypeName("ObservationPlot")
data class ObservationPlotUpdateOperationPayload(
    val conditions: Set<ObservableCondition>?,
    val notes: Optional<String>?,
) : ObservationUpdateOperationPayload {
  fun applyTo(model: EditableObservationPlotDetailsModel): EditableObservationPlotDetailsModel {
    return model.copy(
        conditions = conditions ?: model.conditions,
        notes = notes.patchNullable(model.notes),
    )
  }
}

@JsonTypeName("RecordedTree")
data class RecordedTreeUpdateOperationPayload(
    val boleHeight: Optional<BigDecimal>?,
    val description: Optional<String>?,
    @Schema(description = "Only valid for Tree and Stem growth forms.") //
    val diameterAtBreastHeight: BigDecimal?,
    @Schema(description = "Only valid for Tree and Stem growth forms.") //
    val height: BigDecimal?,
    val isDead: Boolean?,
    @Schema(description = "ID of tree to update.") //
    val recordedTreeId: RecordedTreeId,
    @Schema(
        description =
            "Optional. If set, changes the species of every stem of this tree. At most one of speciesId and scientificName may be specified."
    )
    val speciesId: SpeciesId? = null,
    @Schema(
        description =
            "Optional. If set, changes the species of every stem of this tree. At most one of speciesId and scientificName may be specified."
    )
    val scientificName: String? = null,
    @Schema(description = "Only valid for Tree and Stem growth forms.") //
    val pointOfMeasurement: BigDecimal?,
    @Schema(description = "Only valid for Shrub growth form.") //
    val shrubDiameter: Int?,
    @Schema(description = "Only valid for Tree and Stem growth forms.") //
    val treeCrownDiameter: Int?,
    @Schema(description = "Changes the origin of the shrub or all stems of the tree.")
    val plantOrigin: PlantOrigin? = null,
) : ObservationUpdateOperationPayload {
  init {
    require(speciesId == null || scientificName == null) {
      "At most one of species ID and scientific name may be specified"
    }
  }

  fun applyTo(model: ExistingRecordedTreeModel): ExistingRecordedTreeModel {
    return model.copy(
        boleHeightM = boleHeight.patchNullable(model.boleHeightM),
        description = description.patchNullable(model.description),
        diameterAtBreastHeightCm = diameterAtBreastHeight ?: model.diameterAtBreastHeightCm,
        heightM = height ?: model.heightM,
        isDead = isDead ?: model.isDead,
        pointOfMeasurementM = pointOfMeasurement ?: model.pointOfMeasurementM,
        shrubDiameterCm = shrubDiameter ?: model.shrubDiameterCm,
        treeCrownDiameterCm = treeCrownDiameter ?: model.treeCrownDiameterCm,
    )
  }
}

@JsonTypeName("CreateRecordedTree")
@Schema(
    description =
        "Creates a recorded tree. The server assigns the recorded-tree ID and tree number."
)
data class CreateRecordedTreeOperationPayload(
    @Schema(description = "Exactly one of speciesId and scientificName must be specified.")
    val speciesId: SpeciesId?,
    @Schema(description = "Exactly one of speciesId and scientificName must be specified.")
    val scientificName: String?,
    @Schema(
        description = "Only Tree and Shrub growth forms are allowed.",
        allowableValues = ["Tree", "Shrub"],
        implementation = String::class,
    )
    val treeGrowthForm: TreeGrowthForm,
    @Schema(description = "Whether the recorded tree is dead.") //
    val isDead: Boolean,
    @Schema(
        description =
            "Measured in centimeters. Required for Tree growth forms; not allowed for Shrubs."
    )
    val diameterAtBreastHeight: BigDecimal?,
    @Schema(
        description = "Measured in meters. Required for Tree growth forms; not allowed for Shrubs."
    )
    val pointOfMeasurement: BigDecimal?,
    @Schema(
        description = "Measured in meters. Required for Tree growth forms; not allowed for Shrubs."
    )
    val height: BigDecimal?,
    @Schema(description = "Measured in centimeters. Required for Shrubs; not allowed for Trees.")
    val shrubDiameter: Int?,
    @Schema(description = "Measured in centimeters. Only valid for Tree growth forms.") //
    val treeCrownDiameter: Int?,
    @Schema(description = "Measured in meters. Not allowed for Shrubs.") //
    val boleHeight: BigDecimal?,
    @Schema(description = "Additional notes about the recorded tree.") //
    val description: String?,
    @Schema(description = "Defaults based on observation type if absent.")
    val plantOrigin: PlantOrigin? = null,
) : ObservationUpdateOperationPayload {
  fun toModel(): NewRecordedTreeModel =
      NewRecordedTreeModel(
          id = null,
          boleHeightM = boleHeight,
          description = description,
          diameterAtBreastHeightCm = diameterAtBreastHeight,
          gpsCoordinates = null,
          heightM = height,
          isDead = isDead,
          plantOrigin = plantOrigin,
          pointOfMeasurementM = pointOfMeasurement,
          shrubDiameterCm = shrubDiameter,
          speciesId = speciesId,
          speciesName = scientificName,
          stemNumber = 1,
          treeCrownDiameterCm = treeCrownDiameter,
          treeGrowthForm = treeGrowthForm,
          treeNumber = 1,
      )
}

@JsonTypeName("DeleteRecordedTree")
@Schema(description = "Deletes one recorded-tree record, which represents one stem.")
data class DeleteRecordedTreeOperationPayload(
    @Schema(description = "ID of the recorded-tree record to delete.")
    val recordedTreeId: RecordedTreeId
) : ObservationUpdateOperationPayload
