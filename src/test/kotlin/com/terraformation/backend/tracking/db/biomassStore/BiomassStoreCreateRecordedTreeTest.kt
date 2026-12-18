package com.terraformation.backend.tracking.db.biomassStore

import com.terraformation.backend.db.SpeciesNotFoundException
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.db.tracking.tables.records.ObservationBiomassAdditionalSpeciesRecord
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_DETAILS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_SPECIES
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.point
import com.terraformation.backend.tracking.event.BiomassSpeciesCreatedEvent
import com.terraformation.backend.tracking.event.RecordedTreeCreatedEvent
import com.terraformation.backend.tracking.model.NewRecordedTreeModel
import io.mockk.every
import java.math.BigDecimal
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.locationtech.jts.geom.Point
import org.springframework.security.access.AccessDeniedException

class BiomassStoreCreateRecordedTreeTest : BaseBiomassStoreTest() {
  private lateinit var monitoringPlotId: MonitoringPlotId
  private lateinit var observationId: ObservationId
  private lateinit var speciesId: SpeciesId

  @BeforeEach
  fun setUpObservation() {
    insertStratum()
    insertSubstratum()
    monitoringPlotId = insertMonitoringPlot(isAdHoc = true)
    observationId =
        insertObservation(isAdHoc = true, observationType = ObservationType.BiomassMeasurements)
    insertObservationPlot(completedBy = user.userId)
    speciesId = insertSpecies()

    every { user.canUpdateObservationQuantities(any()) } returns true
  }

  @Test
  fun `numbers trees using the stored counter and only trees in the plot`() {
    insertObservationBiomassDetails(
        nextTreeNumber = 6,
    )
    insertObservationBiomassSpecies(speciesId = speciesId)

    val otherMonitoringPlotId = insertMonitoringPlot(isAdHoc = true)
    insertObservationPlot(monitoringPlotId = otherMonitoringPlotId, completedBy = user.userId)
    insertObservationBiomassDetails(
        nextTreeNumber = 8,
    )

    store.createRecordedTree(observationId, monitoringPlotId, newTreeModel())

    assertEquals(
        mapOf(monitoringPlotId to listOf(6)),
        dslContext
            .fetch(RECORDED_TREES)
            .groupBy { it.monitoringPlotId }
            .mapValues { (_, trees) -> trees.mapNotNull { it.treeNumber }.sorted() },
        "Tree numbers by plot",
    )
    val details = dslContext.fetch(OBSERVATION_BIOMASS_DETAILS)
    assertEquals(
        7,
        details.single { it.monitoringPlotId == monitoringPlotId }.nextTreeNumber,
        "Next tree number of plot with new tree",
    )
    assertEquals(
        8,
        details.single { it.monitoringPlotId == otherMonitoringPlotId }.nextTreeNumber,
        "Next tree number of other plot",
    )
  }

  @Test
  fun `reuses a biomass species from another plot in the observation`() {
    insertObservationBiomassDetails()
    val biomassSpeciesId = insertObservationBiomassSpecies(speciesId = speciesId)
    val otherMonitoringPlotId = insertMonitoringPlot(isAdHoc = true)
    insertObservationPlot(monitoringPlotId = otherMonitoringPlotId, completedBy = user.userId)
    insertObservationBiomassDetails(monitoringPlotId = otherMonitoringPlotId)

    val expectedSpecies = dslContext.fetch(OBSERVATION_BIOMASS_SPECIES)

    store.createRecordedTree(observationId, otherMonitoringPlotId, newTreeModel())

    assertEquals(
        biomassSpeciesId,
        dslContext.fetchSingle(RECORDED_TREES).biomassSpeciesId,
        "Recorded tree should use the observation's existing biomass species",
    )
    assertTableEquals(expectedSpecies, "Biomass species table")
    eventPublisher.assertEventNotPublished<BiomassSpeciesCreatedEvent>()
  }

  @Test
  fun `reuses and creates known and Other biomass species for trees`() {
    insertObservationBiomassDetails()
    val existingBiomassSpeciesId = insertObservationBiomassSpecies(speciesId = speciesId)
    val gpsCoordinates = point(1)

    store.createRecordedTree(
        observationId,
        monitoringPlotId,
        newTreeModel(
            gpsCoordinates = gpsCoordinates,
            heightM = null,
            diameterAtBreastHeightCm = null,
            plantOrigin = PlantOrigin.PreExisting,
            pointOfMeasurementM = null,
            shrubDiameterCm = 31,
            treeGrowthForm = TreeGrowthForm.Shrub,
        ),
    )

    val shrubRecord = dslContext.fetchSingle(RECORDED_TREES)

    assertEquals(gpsCoordinates, shrubRecord.gpsCoordinates, "GPS coordinates")
    assertEquals(
        existingBiomassSpeciesId,
        shrubRecord.biomassSpeciesId,
        "Shrub should reuse existing biomass species",
    )
    assertEquals(PlantOrigin.PreExisting, shrubRecord.plantOriginId, "Shrub origin")
    assertEquals(31, shrubRecord.shrubDiameterCm, "Shrub diameter")

    eventPublisher.assertEventNotPublished<BiomassSpeciesCreatedEvent>()
    eventPublisher.assertEventPublished(
        RecordedTreeCreatedEvent(
            biomassSpeciesId = shrubRecord.biomassSpeciesId!!,
            gpsCoordinates = gpsCoordinates,
            isDead = false,
            monitoringPlotId = monitoringPlotId,
            observationId = observationId,
            organizationId = organizationId,
            plantOrigin = PlantOrigin.PreExisting,
            plantingSiteId = plantingSiteId,
            recordedTreeId = shrubRecord.id!!,
            shrubDiameterCm = 31,
            speciesId = speciesId,
            stemNumber = 1,
            treeGrowthForm = TreeGrowthForm.Shrub,
            treeNumber = 1,
        )
    )

    val otherKnownSpeciesId = insertSpecies()
    listOf(
            newTreeModel(speciesId = otherKnownSpeciesId),
            newTreeModel(speciesId = null, speciesName = "Other tree"),
        )
        .forEach { store.createRecordedTree(observationId, monitoringPlotId, it) }

    val speciesRecords = dslContext.fetch(OBSERVATION_BIOMASS_SPECIES)
    assertEquals(
        setOf(speciesId to null, otherKnownSpeciesId to null, null to "Other tree"),
        speciesRecords.map { it.speciesId to it.scientificName }.toSet(),
        "Biomass species (species ID to scientific name)",
    )
    eventPublisher.assertEventPublished {
      it is BiomassSpeciesCreatedEvent && it.speciesId == otherKnownSpeciesId
    }
    eventPublisher.assertEventPublished {
      it is BiomassSpeciesCreatedEvent && it.speciesName == "Other tree"
    }
  }

  @Test
  fun `removes species from additional species of only the tree's plot`() {
    insertObservationBiomassDetails()
    val biomassSpeciesId = insertObservationBiomassSpecies(speciesId = speciesId)
    insertObservationBiomassAdditionalSpecies()

    val otherMonitoringPlotId = insertMonitoringPlot(isAdHoc = true)
    insertObservationPlot(monitoringPlotId = otherMonitoringPlotId, completedBy = user.userId)
    insertObservationBiomassDetails(monitoringPlotId = otherMonitoringPlotId)
    insertObservationBiomassAdditionalSpecies(
        observationId = observationId,
        monitoringPlotId = otherMonitoringPlotId,
        biomassSpeciesId = biomassSpeciesId,
    )

    store.createRecordedTree(observationId, monitoringPlotId, newTreeModel())

    assertTableEquals(
        ObservationBiomassAdditionalSpeciesRecord(
            biomassSpeciesId = biomassSpeciesId,
            monitoringPlotId = otherMonitoringPlotId,
            observationId = observationId,
        ),
        "Additional species after creating tree",
    )
  }

  @Test
  fun `stores explicit plant origin and defaults it based on observation type`() {
    insertObservationBiomassDetails()

    store.createRecordedTree(
        observationId,
        monitoringPlotId,
        newTreeModel(plantOrigin = PlantOrigin.NaturallyRegenerated),
    )

    store.createRecordedTree(observationId, monitoringPlotId, newTreeModel())

    assertEquals(
        mapOf(1 to PlantOrigin.NaturallyRegenerated, 2 to PlantOrigin.Planted),
        dslContext.fetchMap(
            DSL.select(RECORDED_TREES.TREE_NUMBER, RECORDED_TREES.PLANT_ORIGIN_ID)
                .from(RECORDED_TREES)
        ),
        "Plant origins by tree number for biomass measurements observation",
    )

    val baselineObservationId =
        insertObservation(isAdHoc = true, observationType = ObservationType.BaselineSurvey)
    insertObservationPlot(completedBy = user.userId)
    insertObservationBiomassDetails()

    store.createRecordedTree(baselineObservationId, monitoringPlotId, newTreeModel())

    assertEquals(
        PlantOrigin.PreExisting,
        dslContext
            .fetchSingle(RECORDED_TREES, RECORDED_TREES.OBSERVATION_ID.eq(baselineObservationId))
            .plantOriginId,
        "Defaulted plant origin for baseline survey observation",
    )
  }

  @Test
  fun `rejects invalid species and measurements`() {
    insertObservationBiomassDetails()
    listOf(
            newTreeModel(speciesId = null, speciesName = null),
            newTreeModel(treeGrowthForm = TreeGrowthForm.Stem),
            newTreeModel(diameterAtBreastHeightCm = null),
            newTreeModel(heightM = null),
            newTreeModel(diameterAtBreastHeightCm = BigDecimal("-1")),
            newTreeModel(shrubDiameterCm = 12),
            newTreeModel(treeGrowthForm = TreeGrowthForm.Shrub),
        )
        .forEach { model ->
          assertThrows<IllegalArgumentException> {
            store.createRecordedTree(observationId, monitoringPlotId, model)
          }
        }

    val foreignSpeciesId = insertSpecies(organizationId = insertOrganization())
    assertThrows<SpeciesNotFoundException> {
      store.createRecordedTree(
          observationId,
          monitoringPlotId,
          newTreeModel(speciesId = foreignSpeciesId),
      )
    }
    assertTableEmpty(RECORDED_TREES)
    assertTableEmpty(OBSERVATION_BIOMASS_SPECIES)
  }

  @Test
  fun `rejects users without quantity permission`() {
    insertObservationBiomassDetails()
    every { user.canUpdateObservationQuantities(observationId) } returns false

    assertThrows<AccessDeniedException> {
      store.createRecordedTree(observationId, monitoringPlotId, newTreeModel())
    }
  }

  private fun newTreeModel(
      speciesId: SpeciesId? = this.speciesId,
      speciesName: String? = null,
      treeGrowthForm: TreeGrowthForm = TreeGrowthForm.Tree,
      gpsCoordinates: Point? = null,
      diameterAtBreastHeightCm: BigDecimal? = BigDecimal.ONE,
      heightM: BigDecimal? = BigDecimal.TEN,
      pointOfMeasurementM: BigDecimal? = BigDecimal("1.3"),
      shrubDiameterCm: Int? = null,
      plantOrigin: PlantOrigin? = null,
  ): NewRecordedTreeModel =
      NewRecordedTreeModel(
          id = null,
          diameterAtBreastHeightCm = diameterAtBreastHeightCm,
          gpsCoordinates = gpsCoordinates,
          heightM = heightM,
          isDead = false,
          plantOrigin = plantOrigin,
          pointOfMeasurementM = pointOfMeasurementM,
          shrubDiameterCm = shrubDiameterCm,
          speciesId = speciesId,
          speciesName = speciesName,
          stemNumber = 1,
          treeGrowthForm = treeGrowthForm,
          treeNumber = 1,
      )
}
