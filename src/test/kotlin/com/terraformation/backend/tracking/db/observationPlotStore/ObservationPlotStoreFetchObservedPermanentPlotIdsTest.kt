package com.terraformation.backend.tracking.db.observationPlotStore

import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ObservationPlotStoreFetchObservedPermanentPlotIdsTest : BaseObservationPlotStoreTest() {
  @Test
  fun `returns only plots assigned as permanent`() {
    insertStratum()
    insertSubstratum()
    val permanentPlotId = insertMonitoringPlot(permanentIndex = 1, x = 0, y = 0)
    val temporaryPlotId = insertMonitoringPlot(permanentIndex = 2, x = 1, y = 0)
    insertMonitoringPlot(permanentIndex = 3, x = 2, y = 0)

    insertObservation()
    insertObservationPlot(monitoringPlotId = permanentPlotId, isPermanent = true)
    insertObservationPlot(monitoringPlotId = temporaryPlotId, isPermanent = false)

    val plotIds = store.fetchAssignedPermanentPlotIds(plantingSiteId)

    assertEquals(setOf(permanentPlotId), plotIds, "Assigned permanent plots")
  }

  @Test
  fun `includes assignments from other upcoming observations but not from the excluded observation`() {
    insertStratum()
    insertSubstratum()
    val inProgressPlotId = insertMonitoringPlot(permanentIndex = 1, x = 0, y = 0)
    val upcomingPlotId = insertMonitoringPlot(permanentIndex = 2, x = 1, y = 0)
    val excludedPlotId = insertMonitoringPlot(permanentIndex = 3, x = 2, y = 0)

    insertObservation(state = ObservationState.InProgress)
    insertObservationPlot(monitoringPlotId = inProgressPlotId, isPermanent = true)
    insertObservation(
        observationType = ObservationType.BiomassMeasurements,
        state = ObservationState.Upcoming,
    )
    insertObservationPlot(monitoringPlotId = upcomingPlotId, isPermanent = true)

    val excludedObservationId = insertObservation(state = ObservationState.Upcoming)
    insertObservationPlot(monitoringPlotId = upcomingPlotId, isPermanent = true)
    insertObservationPlot(monitoringPlotId = excludedPlotId, isPermanent = true)

    val plotIds =
        store.fetchAssignedPermanentPlotIds(
            plantingSiteId,
            excludeObservationId = excludedObservationId,
        )

    assertEquals(
        setOf(inProgressPlotId, upcomingPlotId),
        plotIds,
        "Permanent plots assigned to other observations",
    )
  }
}
