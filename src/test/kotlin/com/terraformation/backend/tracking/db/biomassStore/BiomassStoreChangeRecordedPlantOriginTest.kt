package com.terraformation.backend.tracking.db.biomassStore

import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.RecordedTreeId
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.tracking.db.RecordedTreeNotFoundException
import com.terraformation.backend.tracking.event.RecordedTreeUpdatedEvent
import com.terraformation.backend.tracking.event.RecordedTreeUpdatedEventValues
import io.mockk.every
import java.math.BigDecimal
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.security.access.AccessDeniedException

class BiomassStoreChangeRecordedPlantOriginTest : BaseBiomassStoreTest() {
  private lateinit var monitoringPlotId: MonitoringPlotId
  private lateinit var observationId: ObservationId

  @BeforeEach
  fun setUpObservation() {
    insertStratum()
    insertSubstratum()
    monitoringPlotId = insertMonitoringPlot(isAdHoc = true)
    observationId =
        insertObservation(isAdHoc = true, observationType = ObservationType.BiomassMeasurements)
    insertObservationPlot(completedBy = user.userId)
    insertObservationBiomassDetails()
    insertObservationBiomassSpecies(scientificName = "Tree species")
  }

  @Test
  fun `updates all stems of a multi-stem tree and publishes per-stem events`() {
    val otherTreeId = insertTree(treeNumber = 2, plantOrigin = PlantOrigin.Planted)
    val firstStemId =
        insertTree(treeGrowthForm = TreeGrowthForm.Stem, plantOrigin = PlantOrigin.Planted)
    val secondStemId =
        insertTree(stemNumber = 2, treeGrowthForm = TreeGrowthForm.Stem, plantOrigin = null)

    store.changeRecordedPlantOrigin(
        observationId,
        monitoringPlotId,
        firstStemId,
        PlantOrigin.NaturallyRegenerated,
    )

    assertEquals(
        mapOf(
            firstStemId to PlantOrigin.NaturallyRegenerated,
            secondStemId to PlantOrigin.NaturallyRegenerated,
            otherTreeId to PlantOrigin.Planted,
        ),
        dslContext.fetchMap(
            DSL.select(RECORDED_TREES.ID, RECORDED_TREES.PLANT_ORIGIN_ID).from(RECORDED_TREES)
        ),
        "Plant origins for tree IDs",
    )

    val event =
        RecordedTreeUpdatedEvent(
            changedFrom = RecordedTreeUpdatedEventValues(plantOrigin = PlantOrigin.Planted),
            changedTo =
                RecordedTreeUpdatedEventValues(plantOrigin = PlantOrigin.NaturallyRegenerated),
            monitoringPlotId = monitoringPlotId,
            observationId = observationId,
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            recordedTreeId = firstStemId,
        )
    eventPublisher.assertEventsPublished(
        setOf(
            event,
            event.copy(
                changedFrom = RecordedTreeUpdatedEventValues(),
                recordedTreeId = secondStemId,
            ),
        )
    )
  }

  @Test
  fun `does nothing when the tree already has the requested origin`() {
    val treeId = insertTree(plantOrigin = PlantOrigin.Planted)

    store.changeRecordedPlantOrigin(observationId, monitoringPlotId, treeId, PlantOrigin.Planted)

    assertEquals(
        PlantOrigin.Planted,
        dslContext.fetchSingle(RECORDED_TREES).plantOriginId,
        "Plant origin",
    )
    eventPublisher.assertNoEventsPublished()
  }

  @Test
  fun `changes the origin of a shrub`() {
    val shrubId =
        insertRecordedTree(
            shrubDiameterCm = 12,
            treeGrowthForm = TreeGrowthForm.Shrub,
        )

    store.changeRecordedPlantOrigin(observationId, monitoringPlotId, shrubId, PlantOrigin.Planted)

    assertEquals(
        PlantOrigin.Planted,
        dslContext.fetchSingle(RECORDED_TREES).plantOriginId,
        "Shrub origin",
    )
  }

  @Test
  fun `throws exception if tree is not part of the observation plot`() {
    val otherObservationId =
        insertObservation(observationType = ObservationType.BiomassMeasurements)

    assertThrows<RecordedTreeNotFoundException> {
      store.changeRecordedPlantOrigin(
          otherObservationId,
          monitoringPlotId,
          RecordedTreeId(1),
          PlantOrigin.Planted,
      )
    }
  }

  @Test
  fun `requires update permission`() {
    every { user.canUpdateObservation(observationId) } returns false

    assertThrows<AccessDeniedException> {
      store.changeRecordedPlantOrigin(
          observationId,
          monitoringPlotId,
          RecordedTreeId(1),
          PlantOrigin.Planted,
      )
    }
  }

  private fun insertTree(
      stemNumber: Int = 1,
      treeGrowthForm: TreeGrowthForm = TreeGrowthForm.Tree,
      treeNumber: Int = 1,
      plantOrigin: PlantOrigin? = PlantOrigin.Planted,
  ): RecordedTreeId =
      insertRecordedTree(
          diameterAtBreastHeightCm = BigDecimal.ONE,
          plantOrigin = plantOrigin,
          pointOfMeasurementM = BigDecimal("1.3"),
          stemNumber = stemNumber,
          treeGrowthForm = treeGrowthForm,
          treeNumber = treeNumber,
      )
}
