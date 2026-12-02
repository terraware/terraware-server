package com.terraformation.backend.tracking.db.observationStore

import com.terraformation.backend.db.tracking.ObservationState
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ObservationStoreFetchUpcomingObservationIdsWithoutPlotsTest : BaseObservationStoreTest() {
  @BeforeEach
  fun insertSite() {
    insertPlantingSite()
    insertStratum()
    insertSubstratum()
  }

  @Test
  fun `returns only non-ad-hoc upcoming observations with no plots in start-date order`() {
    val earlierStartDate = LocalDate.of(2023, 1, 1)
    val laterId =
        insertObservation(
            startDate = earlierStartDate.plusDays(1),
            state = ObservationState.Upcoming,
        )
    val firstEarlierId =
        insertObservation(startDate = earlierStartDate, state = ObservationState.Upcoming)
    val secondEarlierId =
        insertObservation(startDate = earlierStartDate, state = ObservationState.Upcoming)

    insertObservation(state = ObservationState.Upcoming)
    insertMonitoringPlot()
    insertObservationPlot()

    insertObservation(state = ObservationState.InProgress)
    insertMonitoringPlot()
    insertObservationPlot()

    insertObservation(state = ObservationState.InProgress)

    insertObservation(state = ObservationState.Upcoming, isAdHoc = true)

    insertObservation(state = ObservationState.Abandoned, completedTime = Instant.EPOCH)

    val ids = store.fetchUpcomingObservationIdsWithoutPlots()

    assertEquals(
        listOf(firstEarlierId, secondEarlierId, laterId),
        ids,
        "Eligible observations ordered by start date and then ID",
    )
  }
}
