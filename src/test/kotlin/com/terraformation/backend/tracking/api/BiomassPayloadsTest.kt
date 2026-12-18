package com.terraformation.backend.tracking.api

import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.BiomassForestType
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationPlotPosition
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.RecordedTreeId
import com.terraformation.backend.db.tracking.SoilType
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.point
import com.terraformation.backend.tracking.model.BiomassQuadratModel
import com.terraformation.backend.tracking.model.BiomassQuadratSpeciesModel
import com.terraformation.backend.tracking.model.BiomassSpeciesModel
import com.terraformation.backend.tracking.model.ExistingBiomassDetailsModel
import com.terraformation.backend.tracking.model.ExistingRecordedTreeModel
import com.terraformation.backend.tracking.model.NewRecordedTreeModel
import java.math.BigDecimal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/** Tests to ensure logic to translate from API payloads to models. */
class BiomassPayloadsTest {
  @Nested
  inner class NewTreePayloadsTest {
    @Test
    fun `converts to NewRecordedTreeModels and assign tree and stem numbers correctly`() {
      val treeList =
          listOf(
              NewShrubPayload(
                  description = "Live shrub description",
                  gpsCoordinates = point(1),
                  isDead = false,
                  plantOrigin = PlantOrigin.NaturallyRegenerated,
                  shrubDiameter = 5,
                  speciesId = SpeciesId(10),
                  speciesName = null,
              ),
              NewShrubPayload(
                  description = "Dead shrub description",
                  isDead = true,
                  shrubDiameter = 3,
                  speciesId = SpeciesId(10),
                  speciesName = null,
              ),
              NewTreeWithStemsPayload(
                  gpsCoordinates = point(2),
                  speciesId = null,
                  speciesName = "Other tree",
                  stems =
                      listOf(
                          NewStemPayload(
                              boleHeight = null,
                              description = "Single stem description",
                              diameterAtBreastHeight = BigDecimal(7),
                              height = BigDecimal(16),
                              isDead = false,
                              pointOfMeasurement = BigDecimal(1.3),
                              treeCrownDiameter = 30,
                          ),
                      ),
              ),
              NewTreeWithStemsPayload(
                  gpsCoordinates = point(3),
                  speciesId = SpeciesId(5),
                  speciesName = null,
                  stems =
                      listOf(
                          NewStemPayload(
                              boleHeight = BigDecimal(3),
                              description = "Multi-stem description 1",
                              diameterAtBreastHeight = BigDecimal(4),
                              height = BigDecimal(4),
                              isDead = false,
                              pointOfMeasurement = BigDecimal(1.3),
                              treeCrownDiameter = null,
                          ),
                          NewStemPayload(
                              boleHeight = null,
                              description = "Multi-stem description 2",
                              diameterAtBreastHeight = BigDecimal(8),
                              height = BigDecimal(9),
                              isDead = false,
                              pointOfMeasurement = BigDecimal(1.3),
                              treeCrownDiameter = 15,
                          ),
                      ),
                  plantOrigin = PlantOrigin.NaturallyRegenerated,
              ),
          )

      val actual = treeList.flatMapIndexed { index, tree -> tree.toTreeModels(index + 1) }
      val expected =
          listOf(
              NewRecordedTreeModel(
                  id = null,
                  description = "Live shrub description",
                  gpsCoordinates = point(1),
                  isDead = false,
                  plantOrigin = PlantOrigin.NaturallyRegenerated,
                  shrubDiameterCm = 5,
                  speciesId = SpeciesId(10),
                  speciesName = null,
                  stemNumber = 1,
                  treeGrowthForm = TreeGrowthForm.Shrub,
                  treeNumber = 1,
              ),
              NewRecordedTreeModel(
                  id = null,
                  description = "Dead shrub description",
                  gpsCoordinates = null,
                  isDead = true,
                  shrubDiameterCm = 3,
                  speciesId = SpeciesId(10),
                  speciesName = null,
                  stemNumber = 1,
                  treeGrowthForm = TreeGrowthForm.Shrub,
                  treeNumber = 2,
              ),
              NewRecordedTreeModel(
                  id = null,
                  description = "Single stem description",
                  diameterAtBreastHeightCm = BigDecimal(7),
                  gpsCoordinates = point(2),
                  heightM = BigDecimal(16),
                  isDead = false,
                  pointOfMeasurementM = BigDecimal(1.3),
                  speciesId = null,
                  speciesName = "Other tree",
                  stemNumber = 1,
                  treeCrownDiameterCm = 30,
                  treeGrowthForm = TreeGrowthForm.Tree,
                  treeNumber = 3,
              ),
              NewRecordedTreeModel(
                  id = null,
                  boleHeightM = BigDecimal(3),
                  description = "Multi-stem description 1",
                  diameterAtBreastHeightCm = BigDecimal(4),
                  gpsCoordinates = point(3),
                  heightM = BigDecimal(4),
                  isDead = false,
                  plantOrigin = PlantOrigin.NaturallyRegenerated,
                  pointOfMeasurementM = BigDecimal(1.3),
                  speciesId = SpeciesId(5),
                  speciesName = null,
                  stemNumber = 1,
                  treeGrowthForm = TreeGrowthForm.Stem,
                  treeNumber = 4,
              ),
              NewRecordedTreeModel(
                  id = null,
                  description = "Multi-stem description 2",
                  diameterAtBreastHeightCm = BigDecimal(8),
                  gpsCoordinates = point(3),
                  heightM = BigDecimal(9),
                  isDead = false,
                  plantOrigin = PlantOrigin.NaturallyRegenerated,
                  pointOfMeasurementM = BigDecimal(1.3),
                  speciesId = SpeciesId(5),
                  speciesName = null,
                  stemNumber = 2,
                  treeCrownDiameterCm = 15,
                  treeGrowthForm = TreeGrowthForm.Stem,
                  treeNumber = 4,
              ),
          )

      assertEquals(expected, actual)
    }
  }

  @Nested
  inner class ExistingBiomassPayload {
    @Test
    fun `converts model to payload`() {
      val model =
          ExistingBiomassDetailsModel(
              additionalSpecies =
                  setOf(
                      BiomassSpeciesModel(
                          speciesId = SpeciesId(3),
                          isInvasive = false,
                          isThreatened = true,
                      ),
                      BiomassSpeciesModel(
                          scientificName = "Additional species",
                          isInvasive = true,
                          isThreatened = false,
                      ),
                  ),
              description = "description",
              forestType = BiomassForestType.Terrestrial,
              herbaceousCoverPercent = 10,
              observationId = ObservationId(1),
              quadrats =
                  mapOf(
                      ObservationPlotPosition.NortheastCorner to
                          BiomassQuadratModel(
                              description = "NE description",
                              species =
                                  setOf(
                                      BiomassQuadratSpeciesModel(
                                          abundanceCount = 10,
                                          speciesId = SpeciesId(1),
                                      )
                                  ),
                          ),
                      ObservationPlotPosition.NorthwestCorner to
                          BiomassQuadratModel(
                              description = "NW description",
                              species =
                                  setOf(
                                      BiomassQuadratSpeciesModel(
                                          abundanceCount = 15,
                                          speciesId = SpeciesId(2),
                                      ),
                                      BiomassQuadratSpeciesModel(
                                          abundanceCount = 1,
                                          speciesName = "Herbaceous species",
                                      ),
                                  ),
                          ),
                      ObservationPlotPosition.SoutheastCorner to
                          BiomassQuadratModel(
                              description = "SE description",
                              species =
                                  setOf(
                                      BiomassQuadratSpeciesModel(
                                          abundanceCount = 23,
                                          speciesId = SpeciesId(1),
                                      )
                                  ),
                          ),
                      ObservationPlotPosition.SouthwestCorner to
                          BiomassQuadratModel(
                              description = "SW description",
                              species = emptySet(),
                          ),
                  ),
              smallTreeCountRange = 0 to 10,
              soilAssessment = "soil",
              soilType = SoilType.Loam,
              species =
                  setOf(
                      BiomassSpeciesModel(
                          speciesId = SpeciesId(1),
                          isInvasive = true,
                          isThreatened = false,
                      ),
                      BiomassSpeciesModel(
                          speciesId = SpeciesId(2),
                          isInvasive = false,
                          isThreatened = false,
                      ),
                      BiomassSpeciesModel(
                          speciesId = SpeciesId(3),
                          isInvasive = false,
                          isThreatened = true,
                      ),
                      BiomassSpeciesModel(
                          scientificName = "Herbaceous species",
                          isInvasive = false,
                          isThreatened = true,
                      ),
                      BiomassSpeciesModel(
                          scientificName = "Additional species",
                          isInvasive = true,
                          isThreatened = false,
                      ),
                      BiomassSpeciesModel(
                          speciesId = SpeciesId(11),
                          isInvasive = false,
                          isThreatened = true,
                      ),
                      BiomassSpeciesModel(
                          speciesId = SpeciesId(12),
                          isInvasive = true,
                          isThreatened = false,
                      ),
                      BiomassSpeciesModel(
                          scientificName = "Tree species",
                          isInvasive = false,
                          isThreatened = false,
                      ),
                  ),
              plotId = MonitoringPlotId(1),
              trees =
                  listOf(
                      ExistingRecordedTreeModel(
                          gpsCoordinates = point(1),
                          id = RecordedTreeId(1),
                          isDead = false,
                          plantOrigin = PlantOrigin.NaturallyRegenerated,
                          shrubDiameterCm = 25,
                          speciesId = SpeciesId(11),
                          stemNumber = 1,
                          treeGrowthForm = TreeGrowthForm.Shrub,
                          treeNumber = 1,
                      ),
                      ExistingRecordedTreeModel(
                          id = RecordedTreeId(2),
                          diameterAtBreastHeightCm = BigDecimal.TWO,
                          gpsCoordinates = null,
                          pointOfMeasurementM = BigDecimal.valueOf(1.3),
                          heightM = BigDecimal.TEN,
                          isDead = true,
                          plantOrigin = PlantOrigin.PreExisting,
                          speciesName = "Tree species",
                          treeCrownDiameterCm = 22,
                          treeGrowthForm = TreeGrowthForm.Tree,
                          treeNumber = 2,
                          stemNumber = 1,
                      ),
                      ExistingRecordedTreeModel(
                          id = RecordedTreeId(3),
                          boleHeightM = BigDecimal(8),
                          description = "Multi-stem description 1",
                          diameterAtBreastHeightCm = BigDecimal.TEN,
                          gpsCoordinates = point(2),
                          pointOfMeasurementM = BigDecimal.valueOf(1.5),
                          isDead = false,
                          speciesId = SpeciesId(12),
                          treeGrowthForm = TreeGrowthForm.Stem,
                          treeNumber = 3,
                          stemNumber = 1,
                      ),
                      ExistingRecordedTreeModel(
                          id = RecordedTreeId(4),
                          description = "Multi-stem description 2",
                          diameterAtBreastHeightCm = BigDecimal.TWO,
                          gpsCoordinates = point(2),
                          pointOfMeasurementM = BigDecimal.valueOf(1.1),
                          isDead = false,
                          speciesId = SpeciesId(12),
                          treeGrowthForm = TreeGrowthForm.Stem,
                          treeNumber = 3,
                          stemNumber = 2,
                      ),
                      // Tree 4 counts as live because it has a live stem, even though it also
                      // has a dead one.
                      ExistingRecordedTreeModel(
                          id = RecordedTreeId(5),
                          diameterAtBreastHeightCm = BigDecimal.TEN,
                          gpsCoordinates = point(3),
                          pointOfMeasurementM = BigDecimal.valueOf(1.3),
                          isDead = false,
                          speciesId = SpeciesId(12),
                          treeGrowthForm = TreeGrowthForm.Stem,
                          treeNumber = 4,
                          stemNumber = 1,
                      ),
                      ExistingRecordedTreeModel(
                          id = RecordedTreeId(6),
                          diameterAtBreastHeightCm = BigDecimal.TEN,
                          gpsCoordinates = point(3),
                          pointOfMeasurementM = BigDecimal.valueOf(1.3),
                          isDead = true,
                          speciesId = SpeciesId(12),
                          treeGrowthForm = TreeGrowthForm.Stem,
                          treeNumber = 4,
                          stemNumber = 2,
                      ),
                      // Tree 5 counts as dead because all of its stems are dead.
                      ExistingRecordedTreeModel(
                          id = RecordedTreeId(7),
                          diameterAtBreastHeightCm = BigDecimal.TEN,
                          gpsCoordinates = point(4),
                          pointOfMeasurementM = BigDecimal.valueOf(1.3),
                          isDead = true,
                          speciesId = SpeciesId(12),
                          treeGrowthForm = TreeGrowthForm.Stem,
                          treeNumber = 5,
                          stemNumber = 1,
                      ),
                      ExistingRecordedTreeModel(
                          id = RecordedTreeId(8),
                          diameterAtBreastHeightCm = BigDecimal.TEN,
                          gpsCoordinates = point(4),
                          pointOfMeasurementM = BigDecimal.valueOf(1.3),
                          isDead = true,
                          speciesId = SpeciesId(12),
                          treeGrowthForm = TreeGrowthForm.Stem,
                          treeNumber = 5,
                          stemNumber = 2,
                      ),
                  ),
          )

      val expected =
          ExistingBiomassMeasurementPayload(
              additionalSpecies =
                  listOf(
                      BiomassSpeciesPayload(
                          speciesId = SpeciesId(3),
                          scientificName = null,
                          isInvasive = false,
                          isThreatened = true,
                      ),
                      BiomassSpeciesPayload(
                          speciesId = null,
                          scientificName = "Additional species",
                          isInvasive = true,
                          isThreatened = false,
                      ),
                  ),
              description = "description",
              forestType = BiomassForestType.Terrestrial,
              herbaceousCoverPercent = 10,
              ph = null,
              quadrats =
                  listOf(
                      ExistingBiomassQuadratPayload(
                          description = "SW description",
                          position = ObservationPlotPosition.SouthwestCorner,
                          species = emptyList(),
                      ),
                      ExistingBiomassQuadratPayload(
                          description = "SE description",
                          position = ObservationPlotPosition.SoutheastCorner,
                          species =
                              listOf(
                                  ExistingBiomassQuadratSpeciesPayload(
                                      abundanceCount = 23,
                                      isInvasive = true,
                                      isThreatened = false,
                                      speciesId = SpeciesId(1),
                                      speciesName = null,
                                  ),
                              ),
                      ),
                      ExistingBiomassQuadratPayload(
                          description = "NE description",
                          position = ObservationPlotPosition.NortheastCorner,
                          species =
                              listOf(
                                  ExistingBiomassQuadratSpeciesPayload(
                                      abundanceCount = 10,
                                      isInvasive = true,
                                      isThreatened = false,
                                      speciesId = SpeciesId(1),
                                      speciesName = null,
                                  ),
                              ),
                      ),
                      ExistingBiomassQuadratPayload(
                          description = "NW description",
                          position = ObservationPlotPosition.NorthwestCorner,
                          species =
                              listOf(
                                  ExistingBiomassQuadratSpeciesPayload(
                                      abundanceCount = 15,
                                      isInvasive = false,
                                      isThreatened = false,
                                      speciesId = SpeciesId(2),
                                      speciesName = null,
                                  ),
                                  ExistingBiomassQuadratSpeciesPayload(
                                      abundanceCount = 1,
                                      isInvasive = false,
                                      isThreatened = true,
                                      speciesId = null,
                                      speciesName = "Herbaceous species",
                                  ),
                              ),
                      ),
                  ),
              salinity = null,
              smallTreeCountLow = 0,
              smallTreeCountHigh = 10,
              soilAssessment = "soil",
              soilType = SoilType.Loam,
              tide = null,
              tideTime = null,
              totalDead = 2,
              totalLive = 3,
              treeSpecies =
                  listOf(
                      BiomassTreeSpeciesResultsPayload(
                          speciesId = SpeciesId(11),
                          speciesName = null,
                          totalLive = 1,
                          totalDead = 0,
                      ),
                      BiomassTreeSpeciesResultsPayload(
                          speciesId = null,
                          speciesName = "Tree species",
                          totalLive = 0,
                          totalDead = 1,
                      ),
                      BiomassTreeSpeciesResultsPayload(
                          speciesId = SpeciesId(12),
                          speciesName = null,
                          totalLive = 2,
                          totalDead = 1,
                      ),
                  ),
              treeSpeciesCount = 3,
              trees =
                  listOf(
                      ExistingTreePayload(
                          boleHeight = null,
                          description = null,
                          diameterAtBreastHeight = null,
                          gpsCoordinates = point(1),
                          height = null,
                          id = RecordedTreeId(1),
                          isDead = false,
                          isInvasive = false,
                          isThreatened = true,
                          plantOrigin = PlantOrigin.NaturallyRegenerated,
                          pointOfMeasurement = null,
                          shrubDiameter = 25,
                          speciesId = SpeciesId(11),
                          speciesName = null,
                          stemNumber = 1,
                          treeCrownDiameter = null,
                          treeGrowthForm = TreeGrowthForm.Shrub,
                          treeNumber = 1,
                      ),
                      ExistingTreePayload(
                          boleHeight = null,
                          description = null,
                          diameterAtBreastHeight = BigDecimal.TWO,
                          gpsCoordinates = null,
                          height = BigDecimal.TEN,
                          id = RecordedTreeId(2),
                          isDead = true,
                          isInvasive = false,
                          isThreatened = false,
                          plantOrigin = PlantOrigin.PreExisting,
                          pointOfMeasurement = BigDecimal.valueOf(1.3),
                          shrubDiameter = null,
                          speciesId = null,
                          speciesName = "Tree species",
                          stemNumber = 1,
                          treeCrownDiameter = 22,
                          treeGrowthForm = TreeGrowthForm.Tree,
                          treeNumber = 2,
                      ),
                      ExistingTreePayload(
                          boleHeight = BigDecimal(8),
                          description = "Multi-stem description 1",
                          diameterAtBreastHeight = BigDecimal.TEN,
                          gpsCoordinates = point(2),
                          height = null,
                          id = RecordedTreeId(3),
                          isDead = false,
                          isInvasive = true,
                          isThreatened = false,
                          plantOrigin = null,
                          pointOfMeasurement = BigDecimal.valueOf(1.5),
                          shrubDiameter = null,
                          speciesId = SpeciesId(12),
                          speciesName = null,
                          stemNumber = 1,
                          treeCrownDiameter = null,
                          treeGrowthForm = TreeGrowthForm.Stem,
                          treeNumber = 3,
                      ),
                      ExistingTreePayload(
                          boleHeight = null,
                          description = "Multi-stem description 2",
                          diameterAtBreastHeight = BigDecimal.TWO,
                          gpsCoordinates = point(2),
                          height = null,
                          id = RecordedTreeId(4),
                          isDead = false,
                          isInvasive = true,
                          isThreatened = false,
                          plantOrigin = null,
                          pointOfMeasurement = BigDecimal.valueOf(1.1),
                          shrubDiameter = null,
                          speciesId = SpeciesId(12),
                          speciesName = null,
                          stemNumber = 2,
                          treeCrownDiameter = null,
                          treeGrowthForm = TreeGrowthForm.Stem,
                          treeNumber = 3,
                      ),
                      ExistingTreePayload(
                          boleHeight = null,
                          description = null,
                          diameterAtBreastHeight = BigDecimal.TEN,
                          gpsCoordinates = point(3),
                          height = null,
                          id = RecordedTreeId(5),
                          isDead = false,
                          isInvasive = true,
                          isThreatened = false,
                          plantOrigin = null,
                          pointOfMeasurement = BigDecimal.valueOf(1.3),
                          shrubDiameter = null,
                          speciesId = SpeciesId(12),
                          speciesName = null,
                          stemNumber = 1,
                          treeCrownDiameter = null,
                          treeGrowthForm = TreeGrowthForm.Stem,
                          treeNumber = 4,
                      ),
                      ExistingTreePayload(
                          boleHeight = null,
                          description = null,
                          diameterAtBreastHeight = BigDecimal.TEN,
                          gpsCoordinates = point(3),
                          height = null,
                          id = RecordedTreeId(6),
                          isDead = true,
                          isInvasive = true,
                          isThreatened = false,
                          plantOrigin = null,
                          pointOfMeasurement = BigDecimal.valueOf(1.3),
                          shrubDiameter = null,
                          speciesId = SpeciesId(12),
                          speciesName = null,
                          stemNumber = 2,
                          treeCrownDiameter = null,
                          treeGrowthForm = TreeGrowthForm.Stem,
                          treeNumber = 4,
                      ),
                      ExistingTreePayload(
                          boleHeight = null,
                          description = null,
                          diameterAtBreastHeight = BigDecimal.TEN,
                          gpsCoordinates = point(4),
                          height = null,
                          id = RecordedTreeId(7),
                          isDead = true,
                          isInvasive = true,
                          isThreatened = false,
                          plantOrigin = null,
                          pointOfMeasurement = BigDecimal.valueOf(1.3),
                          shrubDiameter = null,
                          speciesId = SpeciesId(12),
                          speciesName = null,
                          stemNumber = 1,
                          treeCrownDiameter = null,
                          treeGrowthForm = TreeGrowthForm.Stem,
                          treeNumber = 5,
                      ),
                      ExistingTreePayload(
                          boleHeight = null,
                          description = null,
                          diameterAtBreastHeight = BigDecimal.TEN,
                          gpsCoordinates = point(4),
                          height = null,
                          id = RecordedTreeId(8),
                          isDead = true,
                          isInvasive = true,
                          isThreatened = false,
                          plantOrigin = null,
                          pointOfMeasurement = BigDecimal.valueOf(1.3),
                          shrubDiameter = null,
                          speciesId = SpeciesId(12),
                          speciesName = null,
                          stemNumber = 2,
                          treeCrownDiameter = null,
                          treeGrowthForm = TreeGrowthForm.Stem,
                          treeNumber = 5,
                      ),
                  ),
              waterDepth = null,
          )

      val actual = ExistingBiomassMeasurementPayload.of(model)
      assertEquals(
          expected.copy(quadrats = emptyList()),
          actual.copy(quadrats = emptyList()),
          "Payload without quadrats",
      )

      assertEquals(expected.quadrats.toSet(), actual.quadrats.toSet(), "Payload quadrats")
    }
  }
}
