package com.terraformation.backend.tracking.db.biomassStore

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.db.default_schema.tables.references.SPECIES
import com.terraformation.backend.db.tracking.BiomassForestType
import com.terraformation.backend.db.tracking.MangroveTide
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationPlotPosition
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.SoilType
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.db.tracking.tables.records.ObservationBiomassAdditionalSpeciesRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationBiomassDetailsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationBiomassQuadratDetailsRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationBiomassQuadratSpeciesRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationBiomassSpeciesRecord
import com.terraformation.backend.db.tracking.tables.records.RecordedTreesRecord
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_QUADRAT_DETAILS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_SPECIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.point
import com.terraformation.backend.tracking.db.ObservationNotFoundException
import com.terraformation.backend.tracking.event.BiomassDetailsCreatedEvent
import com.terraformation.backend.tracking.event.BiomassQuadratCreatedEvent
import com.terraformation.backend.tracking.event.BiomassSpeciesCreatedEvent
import com.terraformation.backend.tracking.event.RecordedTreeCreatedEvent
import com.terraformation.backend.tracking.model.BiomassQuadratModel
import com.terraformation.backend.tracking.model.BiomassQuadratSpeciesModel
import com.terraformation.backend.tracking.model.BiomassSpeciesKey
import com.terraformation.backend.tracking.model.BiomassSpeciesModel
import com.terraformation.backend.tracking.model.NewBiomassDetailsModel
import com.terraformation.backend.tracking.model.NewRecordedTreeModel
import io.mockk.every
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.security.access.AccessDeniedException

class BiomassStoreInsertBiomassDetailsTest : BaseBiomassStoreTest() {
  private lateinit var observationId: ObservationId
  private lateinit var plotId: MonitoringPlotId

  @BeforeEach
  fun insertPlotAndObservation() {
    plotId = insertMonitoringPlot(isAdHoc = true)
    observationId =
        insertObservation(isAdHoc = true, observationType = ObservationType.BiomassMeasurements)
    insertObservationPlot(claimedBy = currentUser().userId, claimedTime = Instant.EPOCH)
  }

  @ParameterizedTest
  @EnumSource(ObservationType::class, names = ["BiomassMeasurements", "BaselineSurvey"])
  fun `inserts required biomass detail, quadrat species and details, trees and branches`(
      type: ObservationType
  ) {
    observationId = insertObservation(observationType = type)
    insertObservationPlot(claimedBy = user.userId, claimedTime = clock.instant)

    val herbaceousSpeciesId1 = insertSpecies()
    val herbaceousSpeciesId2 = insertSpecies()

    val treeSpeciesId1 = insertSpecies()
    val treeSpeciesId2 = insertSpecies()

    val expectedDefaultPlantOrigin =
        if (type == ObservationType.BaselineSurvey) {
          PlantOrigin.PreExisting
        } else {
          PlantOrigin.Planted
        }

    val model =
        NewBiomassDetailsModel(
            description = "description",
            forestType = BiomassForestType.Mangrove,
            herbaceousCoverPercent = 10,
            observationId = null,
            ph = BigDecimal.valueOf(6.5),
            quadrats =
                mapOf(
                    ObservationPlotPosition.NortheastCorner to
                        BiomassQuadratModel(
                            description = "NE description",
                            species =
                                setOf(
                                    BiomassQuadratSpeciesModel(
                                        abundanceCount = 10,
                                        speciesId = herbaceousSpeciesId1,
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
                                        speciesId = herbaceousSpeciesId2,
                                    ),
                                    BiomassQuadratSpeciesModel(
                                        abundanceCount = 1,
                                        speciesName = "Other herbaceous species",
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
                                        speciesId = herbaceousSpeciesId1,
                                    )
                                ),
                        ),
                    ObservationPlotPosition.SouthwestCorner to
                        BiomassQuadratModel(
                            description = "SW description",
                            species = emptySet(),
                        ),
                ),
            salinityPpt = BigDecimal.valueOf(20),
            smallTreeCountRange = 0 to 10,
            soilAssessment = "soil",
            soilType = SoilType.Sand,
            species =
                setOf(
                    BiomassSpeciesModel(
                        speciesId = herbaceousSpeciesId1,
                        isInvasive = false,
                        isThreatened = false,
                    ),
                    BiomassSpeciesModel(
                        speciesId = herbaceousSpeciesId2,
                        isInvasive = false,
                        isThreatened = true,
                    ),
                    BiomassSpeciesModel(
                        scientificName = "Other herbaceous species",
                        isInvasive = true,
                        isThreatened = false,
                    ),
                    BiomassSpeciesModel(
                        speciesId = treeSpeciesId1,
                        isInvasive = false,
                        isThreatened = true,
                    ),
                    BiomassSpeciesModel(
                        speciesId = treeSpeciesId2,
                        isInvasive = false,
                        isThreatened = false,
                    ),
                    BiomassSpeciesModel(
                        scientificName = "Other tree species",
                        isInvasive = false,
                        isThreatened = false,
                    ),
                ),
            plotId = null,
            tide = MangroveTide.High,
            tideTime = Instant.ofEpochSecond(123),
            trees =
                listOf(
                    NewRecordedTreeModel(
                        id = null,
                        isDead = false,
                        gpsCoordinates = point(1),
                        shrubDiameterCm = 25,
                        speciesId = treeSpeciesId1,
                        treeGrowthForm = TreeGrowthForm.Shrub,
                        treeNumber = 1,
                        stemNumber = 1,
                    ),
                    NewRecordedTreeModel(
                        id = null,
                        isDead = true,
                        boleHeightM = BigDecimal(8),
                        diameterAtBreastHeightCm = BigDecimal.TWO,
                        gpsCoordinates = null,
                        pointOfMeasurementM = BigDecimal.valueOf(1.3),
                        heightM = BigDecimal.TEN,
                        plantOrigin = PlantOrigin.Unknown,
                        speciesName = "Other tree species",
                        treeCrownDiameterCm = 16,
                        treeGrowthForm = TreeGrowthForm.Tree,
                        treeNumber = 2,
                        stemNumber = 1,
                    ),
                    NewRecordedTreeModel(
                        id = null,
                        isDead = false,
                        diameterAtBreastHeightCm = BigDecimal.TEN,
                        gpsCoordinates = point(2),
                        pointOfMeasurementM = BigDecimal.valueOf(1.5),
                        heightM = BigDecimal.TEN,
                        speciesId = treeSpeciesId2,
                        treeGrowthForm = TreeGrowthForm.Stem,
                        treeNumber = 3,
                        stemNumber = 1,
                    ),
                    NewRecordedTreeModel(
                        id = null,
                        diameterAtBreastHeightCm = BigDecimal.TWO,
                        gpsCoordinates = point(2),
                        pointOfMeasurementM = BigDecimal.valueOf(1.1),
                        isDead = false,
                        speciesId = treeSpeciesId2,
                        treeGrowthForm = TreeGrowthForm.Stem,
                        treeNumber = 3,
                        stemNumber = 2,
                    ),
                ),
            waterDepthCm = 2,
        )

    val plots = dslContext.fetch(OBSERVATION_PLOTS)

    store.insertBiomassDetails(observationId, plotId, model)

    assertTableEquals(
        plots.map { plot ->
          if (plot.observationId == observationId) {
            plot.copy().apply {
              description = "description"
              soilAssessment = "soil"
              soilTypeId = SoilType.Sand
            }
          } else {
            plot
          }
        }
    )
    assertTableEquals(
        ObservationBiomassDetailsRecord(
            observationId = observationId,
            monitoringPlotId = plotId,
            forestTypeId = BiomassForestType.Mangrove,
            herbaceousCoverPercent = 10,
            ph = BigDecimal.valueOf(6.5),
            salinityPpt = BigDecimal.valueOf(20),
            smallTreesCountHigh = 10,
            smallTreesCountLow = 0,
            tideId = MangroveTide.High,
            tideTime = Instant.ofEpochSecond(123),
            waterDepthCm = 2,
            nextTreeNumber = 4,
        ),
        "Biomass details table",
    )

    eventPublisher.assertEventPublished(
        BiomassDetailsCreatedEvent(
            description = "description",
            forestType = BiomassForestType.Mangrove,
            herbaceousCoverPercent = 10,
            monitoringPlotId = plotId,
            observationId = observationId,
            organizationId = organizationId,
            ph = BigDecimal.valueOf(6.5),
            plantingSiteId = plantingSiteId,
            salinityPpt = BigDecimal.valueOf(20),
            smallTreesCountHigh = 10,
            smallTreesCountLow = 0,
            soilAssessment = "soil",
            soilType = SoilType.Sand,
            tide = MangroveTide.High,
            tideTime = Instant.ofEpochSecond(123),
            waterDepthCm = 2,
        )
    )

    val biomassSpeciesIdsBySpeciesKey =
        observationBiomassSpeciesDao.findAll().associate {
          BiomassSpeciesKey(it.speciesId, it.scientificName) to it.id
        }

    val biomassHerbaceousSpeciesId1 =
        biomassSpeciesIdsBySpeciesKey[BiomassSpeciesKey(speciesId = herbaceousSpeciesId1)]!!
    val biomassHerbaceousSpeciesId2 =
        biomassSpeciesIdsBySpeciesKey[BiomassSpeciesKey(speciesId = herbaceousSpeciesId2)]!!
    val biomassHerbaceousSpeciesId3 =
        biomassSpeciesIdsBySpeciesKey[
            BiomassSpeciesKey(scientificName = "Other herbaceous species")]!!
    val biomassTreeSpeciesId1 =
        biomassSpeciesIdsBySpeciesKey[BiomassSpeciesKey(speciesId = treeSpeciesId1)]!!
    val biomassTreeSpeciesId2 =
        biomassSpeciesIdsBySpeciesKey[BiomassSpeciesKey(speciesId = treeSpeciesId2)]!!
    val biomassTreeSpeciesId3 =
        biomassSpeciesIdsBySpeciesKey[BiomassSpeciesKey(scientificName = "Other tree species")]!!

    assertTableEquals(
        setOf(
            ObservationBiomassSpeciesRecord(
                id = biomassHerbaceousSpeciesId1,
                observationId = observationId,
                speciesId = herbaceousSpeciesId1,
                isInvasive = false,
                isThreatened = false,
            ),
            ObservationBiomassSpeciesRecord(
                id = biomassHerbaceousSpeciesId2,
                observationId = observationId,
                speciesId = herbaceousSpeciesId2,
                isInvasive = false,
                isThreatened = true,
            ),
            ObservationBiomassSpeciesRecord(
                id = biomassHerbaceousSpeciesId3,
                observationId = observationId,
                scientificName = "Other herbaceous species",
                isInvasive = true,
                isThreatened = false,
            ),
            ObservationBiomassSpeciesRecord(
                id = biomassTreeSpeciesId1,
                observationId = observationId,
                speciesId = treeSpeciesId1,
                isInvasive = false,
                isThreatened = true,
            ),
            ObservationBiomassSpeciesRecord(
                id = biomassTreeSpeciesId2,
                observationId = observationId,
                speciesId = treeSpeciesId2,
                isInvasive = false,
                isThreatened = false,
            ),
            ObservationBiomassSpeciesRecord(
                id = biomassTreeSpeciesId3,
                observationId = observationId,
                scientificName = "Other tree species",
                isInvasive = false,
                isThreatened = false,
            ),
        ),
        "Biomass species table",
    )

    eventPublisher.assertEventsPublished(
        dslContext
            .fetch(OBSERVATION_BIOMASS_SPECIES)
            .map { record ->
              BiomassSpeciesCreatedEvent(
                  biomassSpeciesId = record.id!!,
                  isInvasive = record.isInvasive!!,
                  isThreatened = record.isThreatened!!,
                  monitoringPlotId = plotId,
                  observationId = observationId,
                  organizationId = organizationId,
                  plantingSiteId = plantingSiteId,
                  scientificName = record.scientificName,
                  speciesId = record.speciesId,
                  speciesName =
                      record.speciesId?.let {
                        dslContext.fetchValue(SPECIES.SCIENTIFIC_NAME, SPECIES.ID.eq(it))
                      } ?: record.scientificName ?: error("Expected a biomass species name"),
              )
            }
            .toSet()
    )

    assertTableEquals(
        setOf(
            ObservationBiomassQuadratDetailsRecord(
                observationId = observationId,
                monitoringPlotId = plotId,
                positionId = ObservationPlotPosition.NortheastCorner,
                description = "NE description",
            ),
            ObservationBiomassQuadratDetailsRecord(
                observationId = observationId,
                monitoringPlotId = plotId,
                positionId = ObservationPlotPosition.NorthwestCorner,
                description = "NW description",
            ),
            ObservationBiomassQuadratDetailsRecord(
                observationId = observationId,
                monitoringPlotId = plotId,
                positionId = ObservationPlotPosition.SoutheastCorner,
                description = "SE description",
            ),
            ObservationBiomassQuadratDetailsRecord(
                observationId = observationId,
                monitoringPlotId = plotId,
                positionId = ObservationPlotPosition.SouthwestCorner,
                description = "SW description",
            ),
        ),
        "Biomass quadrat details table",
    )

    eventPublisher.assertEventsPublished(
        dslContext
            .fetch(OBSERVATION_BIOMASS_QUADRAT_DETAILS)
            .map { record ->
              BiomassQuadratCreatedEvent(
                  record.description,
                  plotId,
                  observationId,
                  organizationId,
                  plantingSiteId,
                  record.positionId!!,
              )
            }
            .toSet()
    )

    assertTableEquals(
        listOf(
            ObservationBiomassQuadratSpeciesRecord(
                observationId = observationId,
                monitoringPlotId = plotId,
                positionId = ObservationPlotPosition.NortheastCorner,
                abundanceCount = 10,
                biomassSpeciesId = biomassHerbaceousSpeciesId1,
            ),
            ObservationBiomassQuadratSpeciesRecord(
                observationId = observationId,
                monitoringPlotId = plotId,
                positionId = ObservationPlotPosition.NorthwestCorner,
                abundanceCount = 15,
                biomassSpeciesId = biomassHerbaceousSpeciesId2,
            ),
            ObservationBiomassQuadratSpeciesRecord(
                observationId = observationId,
                monitoringPlotId = plotId,
                positionId = ObservationPlotPosition.NorthwestCorner,
                abundanceCount = 1,
                biomassSpeciesId = biomassHerbaceousSpeciesId3,
            ),
            ObservationBiomassQuadratSpeciesRecord(
                observationId = observationId,
                monitoringPlotId = plotId,
                positionId = ObservationPlotPosition.SoutheastCorner,
                abundanceCount = 23,
                biomassSpeciesId = biomassHerbaceousSpeciesId1,
            ),
        ),
        "Biomass quadrat species table",
    )

    assertTableEquals(
        listOf(
            RecordedTreesRecord(
                observationId = observationId,
                monitoringPlotId = plotId,
                biomassSpeciesId = biomassTreeSpeciesId1,
                gpsCoordinates = point(1),
                isDead = false,
                plantOriginId = expectedDefaultPlantOrigin,
                shrubDiameterCm = 25,
                treeGrowthFormId = TreeGrowthForm.Shrub,
                treeNumber = 1,
                stemNumber = 1,
            ),
            RecordedTreesRecord(
                observationId = observationId,
                monitoringPlotId = plotId,
                biomassSpeciesId = biomassTreeSpeciesId3,
                boleHeightM = BigDecimal(8),
                diameterAtBreastHeightCm = BigDecimal.TWO,
                heightM = BigDecimal.TEN,
                pointOfMeasurementM = BigDecimal.valueOf(1.3),
                isDead = true,
                plantOriginId = PlantOrigin.Unknown,
                treeCrownDiameterCm = 16,
                treeGrowthFormId = TreeGrowthForm.Tree,
                treeNumber = 2,
                stemNumber = 1,
            ),
            RecordedTreesRecord(
                observationId = observationId,
                monitoringPlotId = plotId,
                biomassSpeciesId = biomassTreeSpeciesId2,
                diameterAtBreastHeightCm = BigDecimal.TEN,
                gpsCoordinates = point(2),
                pointOfMeasurementM = BigDecimal.valueOf(1.5),
                heightM = BigDecimal.TEN,
                isDead = false,
                plantOriginId = expectedDefaultPlantOrigin,
                treeGrowthFormId = TreeGrowthForm.Stem,
                treeNumber = 3,
                stemNumber = 1,
            ),
            RecordedTreesRecord(
                observationId = observationId,
                monitoringPlotId = plotId,
                biomassSpeciesId = biomassTreeSpeciesId2,
                diameterAtBreastHeightCm = BigDecimal.TWO,
                gpsCoordinates = point(2),
                pointOfMeasurementM = BigDecimal.valueOf(1.1),
                isDead = false,
                plantOriginId = expectedDefaultPlantOrigin,
                treeGrowthFormId = TreeGrowthForm.Stem,
                treeNumber = 3,
                stemNumber = 2,
            ),
        ),
        "Recorded trees table",
    )

    val recordedTreeIdsByTreeAndStem =
        dslContext.fetch(RECORDED_TREES).associate { (it.treeNumber to it.stemNumber) to it.id }

    eventPublisher.assertEventsPublished(
        setOf(
            RecordedTreeCreatedEvent(
                biomassSpeciesId = biomassTreeSpeciesId1,
                gpsCoordinates = point(1),
                isDead = false,
                monitoringPlotId = plotId,
                observationId = observationId,
                organizationId = organizationId,
                plantOrigin = expectedDefaultPlantOrigin,
                plantingSiteId = plantingSiteId,
                recordedTreeId = recordedTreeIdsByTreeAndStem[1 to 1]!!,
                shrubDiameterCm = 25,
                speciesId = treeSpeciesId1,
                stemNumber = 1,
                treeGrowthForm = TreeGrowthForm.Shrub,
                treeNumber = 1,
            ),
            RecordedTreeCreatedEvent(
                biomassSpeciesId = biomassTreeSpeciesId3,
                boleHeightM = BigDecimal(8),
                diameterAtBreastHeightCm = BigDecimal.TWO,
                heightM = BigDecimal.TEN,
                isDead = true,
                monitoringPlotId = plotId,
                observationId = observationId,
                organizationId = organizationId,
                plantOrigin = PlantOrigin.Unknown,
                plantingSiteId = plantingSiteId,
                pointOfMeasurementM = BigDecimal.valueOf(1.3),
                recordedTreeId = recordedTreeIdsByTreeAndStem[2 to 1]!!,
                speciesName = "Other tree species",
                stemNumber = 1,
                treeCrownDiameterCm = 16,
                treeGrowthForm = TreeGrowthForm.Tree,
                treeNumber = 2,
            ),
            RecordedTreeCreatedEvent(
                biomassSpeciesId = biomassTreeSpeciesId2,
                diameterAtBreastHeightCm = BigDecimal.TEN,
                gpsCoordinates = point(2),
                heightM = BigDecimal.TEN,
                isDead = false,
                monitoringPlotId = plotId,
                observationId = observationId,
                organizationId = organizationId,
                plantOrigin = expectedDefaultPlantOrigin,
                plantingSiteId = plantingSiteId,
                pointOfMeasurementM = BigDecimal.valueOf(1.5),
                recordedTreeId = recordedTreeIdsByTreeAndStem[3 to 1]!!,
                speciesId = treeSpeciesId2,
                stemNumber = 1,
                treeGrowthForm = TreeGrowthForm.Stem,
                treeNumber = 3,
            ),
            RecordedTreeCreatedEvent(
                biomassSpeciesId = biomassTreeSpeciesId2,
                diameterAtBreastHeightCm = BigDecimal.TWO,
                gpsCoordinates = point(2),
                isDead = false,
                monitoringPlotId = plotId,
                observationId = observationId,
                organizationId = organizationId,
                plantOrigin = expectedDefaultPlantOrigin,
                plantingSiteId = plantingSiteId,
                pointOfMeasurementM = BigDecimal.valueOf(1.1),
                recordedTreeId = recordedTreeIdsByTreeAndStem[3 to 2]!!,
                speciesId = treeSpeciesId2,
                stemNumber = 2,
                treeGrowthForm = TreeGrowthForm.Stem,
                treeNumber = 3,
            ),
        )
    )
  }

  @Test
  fun `records species without trees or quadrat entries as additional species`() {
    val measuredSpeciesId = insertSpecies()

    store.insertBiomassDetails(
        observationId,
        plotId,
        NewBiomassDetailsModel(
            forestType = BiomassForestType.Terrestrial,
            herbaceousCoverPercent = 10,
            observationId = null,
            plotId = null,
            quadrats =
                mapOf(
                    ObservationPlotPosition.NortheastCorner to
                        BiomassQuadratModel(
                            species =
                                setOf(
                                    BiomassQuadratSpeciesModel(
                                        abundanceCount = 1,
                                        speciesId = measuredSpeciesId,
                                    )
                                )
                        )
                ),
            smallTreeCountRange = 0 to 10,
            soilAssessment = "soil",
            species =
                setOf(
                    BiomassSpeciesModel(
                        speciesId = measuredSpeciesId,
                        isInvasive = false,
                        isThreatened = false,
                    ),
                    BiomassSpeciesModel(
                        scientificName = "Additional species",
                        isInvasive = false,
                        isThreatened = false,
                    ),
                ),
        ),
    )

    assertTableEquals(
        ObservationBiomassAdditionalSpeciesRecord(
            biomassSpeciesId =
                dslContext.fetchValue(
                    OBSERVATION_BIOMASS_SPECIES.ID,
                    OBSERVATION_BIOMASS_SPECIES.SCIENTIFIC_NAME.eq("Additional species"),
                ),
            monitoringPlotId = plotId,
            observationId = observationId,
        ),
        "Additional species",
    )
  }

  @Test
  fun `reuses species across plots when inserting biomass details`() {
    val secondPlotId = insertMonitoringPlot(isAdHoc = true)
    insertObservationPlot(claimedBy = currentUser().userId, claimedTime = Instant.EPOCH)
    val firstPlotDetails =
        NewBiomassDetailsModel(
            forestType = BiomassForestType.Terrestrial,
            herbaceousCoverPercent = 0,
            observationId = null,
            smallTreeCountRange = 0 to 0,
            soilAssessment = "Soil",
            species =
                setOf(
                    BiomassSpeciesModel(
                        isInvasive = true,
                        isThreatened = true,
                        scientificName = "Shared species",
                    )
                ),
            plotId = null,
        )

    store.insertBiomassDetails(observationId, plotId, firstPlotDetails)

    val expectedSpecies = dslContext.fetch(OBSERVATION_BIOMASS_SPECIES)
    val biomassSpeciesId = expectedSpecies.single().id!!
    eventPublisher.clear()

    store.insertBiomassDetails(
        observationId,
        secondPlotId,
        firstPlotDetails.copy(
            species =
                setOf(
                    BiomassSpeciesModel(
                        isInvasive = false,
                        isThreatened = false,
                        scientificName = "Shared species",
                    )
                ),
            trees =
                listOf(
                    NewRecordedTreeModel(
                        id = null,
                        isDead = false,
                        gpsCoordinates = null,
                        diameterAtBreastHeightCm = BigDecimal.ONE,
                        heightM = BigDecimal.ONE,
                        pointOfMeasurementM = BigDecimal("1.3"),
                        speciesName = "Shared species",
                        treeGrowthForm = TreeGrowthForm.Tree,
                        treeNumber = 1,
                        stemNumber = 1,
                    )
                ),
        ),
    )

    assertTableEquals(expectedSpecies, "Species rows shared across plots")
    assertEquals(
        biomassSpeciesId,
        dslContext.fetchSingle(RECORDED_TREES).biomassSpeciesId,
        "Recorded tree should reference the shared biomass species",
    )
    assertTableEquals(
        ObservationBiomassAdditionalSpeciesRecord(
            biomassSpeciesId = biomassSpeciesId,
            monitoringPlotId = plotId,
            observationId = observationId,
        ),
        "Additional species",
    )
    eventPublisher.assertEventNotPublished<BiomassSpeciesCreatedEvent>()
  }

  @Test
  fun `throws exception if no permission`() {
    val model =
        NewBiomassDetailsModel(
            description = "Basic biomass details",
            forestType = BiomassForestType.Terrestrial,
            herbaceousCoverPercent = 0,
            observationId = null,
            smallTreeCountRange = 0 to 0,
            soilAssessment = "Basic soil assessment",
            plotId = null,
        )

    every { user.canUpdateObservation(any()) } returns false

    assertThrows<AccessDeniedException> { store.insertBiomassDetails(observationId, plotId, model) }

    every { user.canReadObservation(any()) } returns false

    assertThrows<ObservationNotFoundException> {
      store.insertBiomassDetails(observationId, plotId, model)
    }
  }
}
