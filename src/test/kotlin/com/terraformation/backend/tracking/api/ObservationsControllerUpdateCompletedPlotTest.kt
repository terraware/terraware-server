package com.terraformation.backend.tracking.api

import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.RecordedTreeId
import com.terraformation.backend.tracking.ObservationService
import com.terraformation.backend.tracking.db.BiomassStore
import com.terraformation.backend.tracking.db.ObservationStore
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ObservationsControllerUpdateCompletedPlotTest {
  @Test
  fun `only dispatches supplied species changes for compatible observations`() {
    val biomassStore = mockk<BiomassStore>(relaxed = true)
    var type = ObservationType.BiomassMeasurements
    val observationService = mockk<ObservationService>()
    val quantityUpdate = slot<Boolean>()
    val quantityUpdates = mutableListOf<Boolean>()
    val observationStore = mockk<ObservationStore>(relaxed = true)
    val controller =
        ObservationsController(
            biomassStore = biomassStore,
            messages = mockk(relaxed = true),
            observationService = observationService,
            observationPlotStore = mockk(relaxed = true),
            observationStore = observationStore,
            observationResultsStoreV2 = mockk(relaxed = true),
            plantingSiteStore = mockk(relaxed = true),
        )
    val observationId = ObservationId(1)
    val monitoringPlotId = MonitoringPlotId(2)
    val recordedTreeId = RecordedTreeId(3)
    val speciesId = SpeciesId(4)
    val speciesUpdate =
        RecordedTreeUpdateOperationPayload(
            boleHeight = null,
            description = null,
            diameterAtBreastHeight = null,
            height = null,
            isDead = null,
            recordedTreeId = recordedTreeId,
            speciesId = speciesId,
            pointOfMeasurement = null,
            shrubDiameter = null,
            treeCrownDiameter = null,
        )
    assertThrows<IllegalArgumentException> { speciesUpdate.copy(scientificName = "Other tree") }

    every {
      observationService.updateCompletedPlot<Unit>(
          any(),
          any(),
          capture(quantityUpdate),
          any(),
      )
    } answers
        {
          quantityUpdates.add(quantityUpdate.captured)
          arg<(ObservationType) -> Unit>(3).invoke(type)
        }

    controller.updateCompletedObservationPlot(
        observationId,
        monitoringPlotId,
        UpdateObservationRequestPayload(listOf(speciesUpdate)),
    )
    controller.updateCompletedObservationPlot(
        observationId,
        monitoringPlotId,
        UpdateObservationRequestPayload(listOf(speciesUpdate.copy(speciesId = null))),
    )

    assertEquals(
        listOf(true, false),
        quantityUpdates,
        "Whether each request included quantity updates (species supplied, then omitted)",
    )
    val countUpdate =
        MonitoringSpeciesUpdateOperationPayload(
            certainty = RecordedSpeciesCertainty.Known,
            speciesId = speciesId,
            speciesName = null,
            totalDead = null,
            totalExisting = null,
            totalLive = 2,
        )
    assertThrows<IllegalArgumentException> {
      controller.updateCompletedObservationPlot(
          observationId,
          monitoringPlotId,
          UpdateObservationRequestPayload(listOf(speciesUpdate, countUpdate)),
      )
    }

    type = ObservationType.Monitoring
    assertThrows<IllegalArgumentException> {
      controller.updateCompletedObservationPlot(
          observationId,
          monitoringPlotId,
          UpdateObservationRequestPayload(listOf(countUpdate, speciesUpdate)),
      )
    }

    verify(exactly = 0) {
      observationStore.updateMonitoringSpecies(any(), any(), any(), any(), any(), any())
    }
    verify(exactly = 1) {
      biomassStore.changeRecordedTreeSpecies(
          observationId,
          monitoringPlotId,
          recordedTreeId,
          speciesId,
          null,
      )
    }
  }
}
