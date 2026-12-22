package com.terraformation.backend.tracking.model

import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import org.locationtech.jts.geom.Point

data class RecordedSpeciesKey(
    val certainty: RecordedSpeciesCertainty,
    val id: SpeciesId?,
    val name: String?,
) {
  companion object {
    fun forPlant(id: SpeciesId?, name: String?): RecordedSpeciesKey =
        when {
          id != null -> RecordedSpeciesKey(RecordedSpeciesCertainty.Known, id, null)
          name != null -> RecordedSpeciesKey(RecordedSpeciesCertainty.Other, null, name)
          else -> RecordedSpeciesKey(RecordedSpeciesCertainty.Unknown, null, null)
        }
  }
}

/** Creates a tree model for a recorded plant without biomass measurements. */
fun newRecordedPlant(
    certainty: RecordedSpeciesCertainty,
    gpsCoordinates: Point,
    speciesId: SpeciesId? = null,
    speciesName: String? = null,
    status: RecordedPlantStatus,
    treeNumber: Int,
): NewRecordedTreeModel {
  val (id, name) =
      when (certainty) {
        RecordedSpeciesCertainty.Known ->
            requireNotNull(speciesId) { "Known species requires a species ID" } to null
        RecordedSpeciesCertainty.Other ->
            null to requireNotNull(speciesName) { "Other species requires a species name" }
        RecordedSpeciesCertainty.Unknown -> null to null
      }

  return NewRecordedTreeModel(
      gpsCoordinates = gpsCoordinates,
      id = null,
      isDead = status == RecordedPlantStatus.Dead,
      plantOrigin =
          if (status == RecordedPlantStatus.Existing) {
            PlantOrigin.PreExisting
          } else {
            PlantOrigin.Planted
          },
      speciesId = id,
      speciesName = name,
      stemNumber = 1,
      treeGrowthForm = null,
      treeNumber = treeNumber,
  )
}
