package com.terraformation.backend.tracking.db.biomassStore

import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.RecordedTreeId
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.db.tracking.TreeOrigin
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

class BiomassStoreChangeRecordedTreeOriginTest : BaseBiomassStoreTest() {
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
    val otherTreeId = insertTree(treeNumber = 2, treeOrigin = TreeOrigin.Planted)
    val firstStemId =
        insertTree(treeGrowthForm = TreeGrowthForm.Stem, treeOrigin = TreeOrigin.Planted)
    val secondStemId =
        insertTree(stemNumber = 2, treeGrowthForm = TreeGrowthForm.Stem, treeOrigin = null)

    store.changeRecordedTreeOrigin(
        observationId,
        monitoringPlotId,
        firstStemId,
        TreeOrigin.NaturallyRegenerated,
    )

    assertEquals(
        mapOf(
            firstStemId to TreeOrigin.NaturallyRegenerated,
            secondStemId to TreeOrigin.NaturallyRegenerated,
            otherTreeId to TreeOrigin.Planted,
        ),
        dslContext.fetchMap(
            DSL.select(RECORDED_TREES.ID, RECORDED_TREES.TREE_ORIGIN_ID).from(RECORDED_TREES)
        ),
        "Tree origins for tree IDs",
    )

    val event =
        RecordedTreeUpdatedEvent(
            changedFrom = RecordedTreeUpdatedEventValues(treeOrigin = TreeOrigin.Planted),
            changedTo =
                RecordedTreeUpdatedEventValues(treeOrigin = TreeOrigin.NaturallyRegenerated),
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
    val treeId = insertTree(treeOrigin = TreeOrigin.Planted)

    store.changeRecordedTreeOrigin(observationId, monitoringPlotId, treeId, TreeOrigin.Planted)

    assertEquals(
        TreeOrigin.Planted,
        dslContext.fetchSingle(RECORDED_TREES).treeOriginId,
        "Tree origin",
    )
    eventPublisher.assertNoEventsPublished()
  }

  @Test
  fun `rejects shrubs`() {
    val shrubId =
        insertRecordedTree(
            shrubDiameterCm = 12,
            treeGrowthForm = TreeGrowthForm.Shrub,
        )

    assertThrows<IllegalArgumentException> {
      store.changeRecordedTreeOrigin(
          observationId,
          monitoringPlotId,
          shrubId,
          TreeOrigin.Planted,
      )
    }
  }

  @Test
  fun `throws exception if tree is not part of the observation plot`() {
    val otherObservationId =
        insertObservation(observationType = ObservationType.BiomassMeasurements)

    assertThrows<RecordedTreeNotFoundException> {
      store.changeRecordedTreeOrigin(
          otherObservationId,
          monitoringPlotId,
          RecordedTreeId(1),
          TreeOrigin.Planted,
      )
    }
  }

  @Test
  fun `requires update permission`() {
    every { user.canUpdateObservation(observationId) } returns false

    assertThrows<AccessDeniedException> {
      store.changeRecordedTreeOrigin(
          observationId,
          monitoringPlotId,
          RecordedTreeId(1),
          TreeOrigin.Planted,
      )
    }
  }

  private fun insertTree(
      stemNumber: Int = 1,
      treeGrowthForm: TreeGrowthForm = TreeGrowthForm.Tree,
      treeNumber: Int = 1,
      treeOrigin: TreeOrigin? = TreeOrigin.Planted,
  ): RecordedTreeId =
      insertRecordedTree(
          diameterAtBreastHeightCm = BigDecimal.ONE,
          pointOfMeasurementM = BigDecimal("1.3"),
          stemNumber = stemNumber,
          treeGrowthForm = treeGrowthForm,
          treeNumber = treeNumber,
          treeOrigin = treeOrigin,
      )
}
