package com.terraformation.backend.seedbank.api

import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.seedbank.model.StateTimeStats
import com.terraformation.backend.seedbank.model.activeValues
import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

internal class AccessionPayloadV2Test {
  @Test
  fun `converts time in state stats to payload values`() {
    val now = Instant.parse("2026-10-10T12:00:00Z")
    val stats =
        mapOf(
            AccessionState.AwaitingCheckIn to
                StateTimeStats(
                    asOfTime = Instant.parse("2026-10-08T12:00:00Z"),
                    currentVisitLowerBound = false,
                    inProgress = false,
                    lowerBoundDuration = Duration.ZERO,
                    lowerBoundVisits = 0,
                    state = AccessionState.AwaitingCheckIn,
                    totalDuration = Duration.ofHours(10),
                    visits = 1,
                ),
            AccessionState.AwaitingProcessing to
                StateTimeStats(
                    asOfTime = Instant.parse("2026-10-08T12:00:00Z"),
                    currentVisitLowerBound = false,
                    inProgress = false,
                    lowerBoundDuration = Duration.ZERO,
                    lowerBoundVisits = 0,
                    state = AccessionState.AwaitingProcessing,
                    totalDuration = Duration.ZERO,
                    visits = 0,
                ),
            AccessionState.Processing to
                StateTimeStats(
                    asOfTime = Instant.parse("2026-10-08T12:00:00Z"),
                    currentVisitLowerBound = false,
                    inProgress = false,
                    lowerBoundDuration = Duration.ofHours(36),
                    lowerBoundVisits = 1,
                    state = AccessionState.Processing,
                    totalDuration = Duration.ofHours(36),
                    visits = 1,
                ),
            AccessionState.Drying to
                StateTimeStats(
                    asOfTime = Instant.parse("2026-10-08T12:00:00Z"),
                    currentVisitLowerBound = false,
                    inProgress = true,
                    lowerBoundDuration = Duration.ZERO,
                    lowerBoundVisits = 0,
                    state = AccessionState.Drying,
                    totalDuration = Duration.ofHours(12),
                    visits = 1,
                ),
            AccessionState.InStorage to
                StateTimeStats(
                    asOfTime = Instant.parse("2026-10-08T12:00:00Z"),
                    currentVisitLowerBound = false,
                    inProgress = false,
                    lowerBoundDuration = Duration.ZERO,
                    lowerBoundVisits = 0,
                    state = AccessionState.InStorage,
                    totalDuration = Duration.ZERO,
                    visits = 0,
                ),
        )

    assertEquals(
        AccessionTimeInStatePayload(
            awaitingCheckIn =
                AccessionStateTimePayload(
                    days = 0,
                    inProgress = false,
                    isLowerBound = false,
                    periods = 1,
                ),
            awaitingProcessing = null,
            drying =
                AccessionStateTimePayload(
                    days = 3,
                    inProgress = true,
                    isLowerBound = false,
                    periods = 2,
                ),
            inStorage = null,
            isAvailable = true,
            processing =
                AccessionStateTimePayload(
                    days = 2,
                    inProgress = false,
                    isLowerBound = true,
                    periods = 1,
                ),
        ),
        AccessionTimeInStatePayload.of(stats, now),
        "Rounded time-in-state payload",
    )
    assertNull(
        AccessionTimeInStatePayload.of(emptyMap(), now),
        "Unbackfilled time-in-state payload",
    )
  }

  @Test
  fun `current visit is counted immediately while in progress`() {
    val start = Instant.parse("2026-10-10T12:00:00Z")
    val stats =
        AccessionState.activeValues.associateWith { state ->
          StateTimeStats(
              asOfTime = start,
              currentVisitLowerBound = state == AccessionState.Processing,
              inProgress = state == AccessionState.Processing,
              lowerBoundDuration = Duration.ZERO,
              lowerBoundVisits = 0,
              state = state,
              totalDuration = Duration.ZERO,
              visits = 0,
          )
        }

    assertEquals(
        AccessionStateTimePayload(days = 0, inProgress = true, isLowerBound = true, periods = 1),
        AccessionTimeInStatePayload.of(stats, start.plus(Duration.ofMinutes(5)))!!.processing,
        "Current visit in progress for 5 minutes",
    )
  }

  @Test
  fun `marks not available when stored values are null`() {
    val now = Instant.parse("2026-10-10T12:00:00Z")
    val stats =
        AccessionState.activeValues.associateWith { state ->
          StateTimeStats(
              asOfTime = null,
              currentVisitLowerBound = null,
              inProgress = state == AccessionState.InStorage,
              lowerBoundDuration = null,
              lowerBoundVisits = null,
              state = state,
              totalDuration = null,
              visits = null,
          )
        }

    assertEquals(
        AccessionTimeInStatePayload(isAvailable = false),
        AccessionTimeInStatePayload.of(stats, now),
        "Not Available time-in-state payload",
    )
  }
}
