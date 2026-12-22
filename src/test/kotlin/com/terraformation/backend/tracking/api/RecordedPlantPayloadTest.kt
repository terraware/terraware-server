package com.terraformation.backend.tracking.api

import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.point
import com.terraformation.backend.tracking.api.RecordedPlantPayload.Companion.toTreeModels
import com.terraformation.backend.tracking.model.NewRecordedTreeModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RecordedPlantPayloadTest {
  private val plant =
      RecordedPlantPayload(
          certainty = RecordedSpeciesCertainty.Known,
          gpsCoordinates = point(12, 34),
          id = null,
          speciesId = SpeciesId(1),
          speciesName = " Ignored ",
          status = RecordedPlantStatus.Live,
      )

  @Test
  fun `numbers duplicate plants in submission order and converts coordinates and species`() {
    val other =
        plant.copy(
            certainty = RecordedSpeciesCertainty.Other,
            status = RecordedPlantStatus.Existing,
        )
    val unknown =
        plant.copy(certainty = RecordedSpeciesCertainty.Unknown, status = RecordedPlantStatus.Dead)
    val expected =
        NewRecordedTreeModel(
            gpsCoordinates = point(34, 12),
            id = null,
            isDead = false,
            plantOrigin = PlantOrigin.Planted,
            speciesId = SpeciesId(1),
            stemNumber = 1,
            treeGrowthForm = null,
            treeNumber = 1,
        )

    assertEquals(
        listOf(
            expected,
            expected.copy(treeNumber = 2),
            expected.copy(
                plantOrigin = PlantOrigin.PreExisting,
                speciesId = null,
                speciesName = " Ignored ",
                treeNumber = 3,
            ),
            expected.copy(isDead = true, speciesId = null, treeNumber = 4),
        ),
        listOf(plant, plant, other, unknown).toTreeModels(lngFirst = false),
        "Plant observations with latitude first",
    )
    assertEquals(
        expected.copy(gpsCoordinates = point(12, 34)),
        listOf(plant).toTreeModels(lngFirst = true).single(),
        "Plant observation with longitude first",
    )
  }

  @Test
  fun `known plants require a species ID`() {
    assertThrows<IllegalArgumentException> {
      listOf(plant.copy(speciesId = null)).toTreeModels(lngFirst = true)
    }
  }

  @Test
  fun `other plants require a species name`() {
    val other =
        plant.copy(certainty = RecordedSpeciesCertainty.Other, speciesId = null, speciesName = null)

    assertThrows<IllegalArgumentException> { listOf(other).toTreeModels(lngFirst = true) }
  }

  @Test
  fun `biomass requires a growth form and species even when measurements are valid`() {
    val shrub =
        listOf(plant)
            .toTreeModels(lngFirst = true)
            .single()
            .copy(shrubDiameterCm = 5, treeGrowthForm = TreeGrowthForm.Shrub)

    shrub.validateForBiomass()
    assertThrows<IllegalArgumentException> {
      shrub.copy(treeGrowthForm = null).validateForBiomass()
    }
    assertThrows<IllegalArgumentException> { shrub.copy(speciesId = null).validateForBiomass() }
  }

  @Test
  fun `rejects invalid monitoring records`() {
    val tree = listOf(plant).toTreeModels(lngFirst = true).single()
    assertThrows<IllegalArgumentException> {
      tree.copy(gpsCoordinates = null).validatedPlantStatus()
    }
    assertThrows<IllegalArgumentException> {
      tree.copy(stemNumber = 2).validatedPlantStatus()
    }
    assertThrows<IllegalArgumentException> {
      tree.copy(heightM = 1.toBigDecimal()).validatedPlantStatus()
    }
    assertThrows<IllegalArgumentException> {
      tree.copy(treeGrowthForm = TreeGrowthForm.Tree).validatedPlantStatus()
    }
    assertThrows<IllegalArgumentException> { tree.copy(plantOrigin = null).validatedPlantStatus() }
    assertThrows<IllegalArgumentException> {
      tree.copy(isDead = true, plantOrigin = PlantOrigin.PreExisting).validatedPlantStatus()
    }
  }
}
