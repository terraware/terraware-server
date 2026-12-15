package com.terraformation.backend.seedbank.db.accessionStore

import com.terraformation.backend.db.default_schema.tables.references.FACILITIES
import com.terraformation.backend.db.seedbank.AccessionId
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.WithdrawalPurpose
import com.terraformation.backend.db.seedbank.tables.pojos.AccessionsRow
import com.terraformation.backend.db.seedbank.tables.records.AccessionStateDetailsRecord
import com.terraformation.backend.seedbank.model.FinishedVisits
import com.terraformation.backend.seedbank.model.StateTimeStats
import com.terraformation.backend.seedbank.model.WithdrawalModel
import com.terraformation.backend.seedbank.model.activeValues
import com.terraformation.backend.seedbank.seeds
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class AccessionStoreStateTimeTest : AccessionStoreTest() {
  @Test
  fun `create, check-in, and Collection Date edits recalculate time in state`() {
    dslContext
        .update(FACILITIES)
        .set(FACILITIES.TIME_ZONE, ZoneId.of("America/Los_Angeles"))
        .execute()
    clock.instant = Instant.parse("2026-01-03T12:00:00Z")

    val accessionId =
        store.create(accessionModel().copy(collectedDate = LocalDate.of(2026, 1, 1))).id!!

    assertTableEquals(
        stateDetails(accessionId, Instant.parse("2026-01-01T08:00:00Z")),
        "After create",
    )

    clock.instant = Instant.parse("2026-01-05T08:00:00Z")
    store.checkIn(accessionId)

    assertTableEquals(
        stateDetails(
            accessionId,
            clock.instant,
            finishedVisits = mapOf(AccessionState.AwaitingCheckIn to finished(hours = 96)),
        ),
        "After check-in",
    )

    clock.instant = Instant.parse("2026-01-06T08:00:00Z")
    store.update(
        store
            .fetchOneById(accessionId)
            .copy(collectedDate = LocalDate.of(2026, 1, 2), collectedTime = null)
    )

    assertTableEquals(
        stateDetails(
            accessionId,
            Instant.parse("2026-01-05T08:00:00Z"),
            finishedVisits = mapOf(AccessionState.AwaitingCheckIn to finished(hours = 72)),
        ),
        "After Collection Date edit",
    )
  }

  @Test
  fun `withdrawals and quantity edits that change Used Up recalculate time in state`() {
    clock.instant = Instant.parse("2026-01-01T00:00:00Z")
    val accession =
        create(accessionModel(state = AccessionState.Drying)).andUpdate {
          it.copy(remaining = seeds(10))
        }
    val accessionId = accession.id!!

    clock.instant = Instant.parse("2026-01-10T00:00:00Z")
    val usedUp = accession.andUpdate {
      it.addWithdrawal(
          WithdrawalModel(
              date = LocalDate.of(2026, 1, 5),
              purpose = WithdrawalPurpose.Other,
              withdrawn = seeds(10),
          )
      )
    }

    assertTableEquals(
        stateDetails(
            accessionId,
            Instant.parse("2026-01-05T00:00:00Z"),
            finishedVisits =
                mapOf(AccessionState.Drying to finished(hours = 96, lowerBound = true)),
        ),
        "After withdrawing all seeds",
    )

    clock.instant = Instant.parse("2026-01-12T00:00:00Z")
    val reopened = usedUp.andUpdate { it.copy(withdrawals = emptyList()) }

    assertTableEquals(
        stateDetails(
            accessionId,
            clock.instant,
            finishedVisits =
                mapOf(AccessionState.Drying to finished(hours = 264, lowerBound = true)),
        ),
        "After deleting withdrawal",
    )

    clock.instant = Instant.parse("2026-01-15T00:00:00Z")
    reopened.andUpdate { it.copy(remaining = seeds(0)) }

    assertTableEquals(
        stateDetails(
            accessionId,
            clock.instant,
            finishedVisits =
                mapOf(
                    AccessionState.Drying to finished(hours = 264, lowerBound = true),
                    AccessionState.InStorage to finished(hours = 72),
                ),
        ),
        "After editing quantity to zero",
    )
  }

  @Test
  fun `recalculateStateTimes stores Not Available values for unreplayable history`() {
    val gapAccessionId = insertAccession(AccessionsRow(stateId = AccessionState.InStorage))
    insertAccessionStateHistory(newStateId = AccessionState.Processing)
    insertAccessionStateHistory(
        newStateId = AccessionState.InStorage,
        oldStateId = AccessionState.Drying,
        updatedTime = clock.instant.plusSeconds(1),
    )

    store.recalculateStateTimes(gapAccessionId)

    assertTableEquals(stateDetails(gapAccessionId, null))
  }

  @Test
  fun `fetchAccessionIdsWithoutStateDetails skips accessions with stored details`() {
    val uncalculatedId = insertAccession(AccessionsRow(stateId = AccessionState.AwaitingCheckIn))
    val calculatedId = insertAccession(AccessionsRow(stateId = AccessionState.AwaitingCheckIn))
    insertAccessionStateDetails(calculatedId)
    val notAvailableId = insertAccession(AccessionsRow(stateId = AccessionState.InStorage))
    store.recalculateStateTimes(notAvailableId)

    assertEquals(
        listOf(uncalculatedId),
        store.fetchAccessionIdsWithoutStateDetails(),
        "Uncalculated accession IDs",
    )
    assertEquals(
        emptyMap<AccessionState, StateTimeStats>(),
        store.fetchOneById(uncalculatedId).timeInState,
        "Uncalculated accession has empty timeInState",
    )
    assertEquals(
        AccessionState.activeValues,
        store.fetchOneById(calculatedId).timeInState.keys,
        "Calculated accession loads all active state details",
    )
    assertTrue(
        store.fetchOneById(notAvailableId).timeInState.values.none { it.isAvailable },
        "Not Available accession loads null-valued state details",
    )
    assertEquals(
        emptyMap<AccessionState, StateTimeStats>(),
        store.dryRun(store.fetchOneById(calculatedId)).timeInState,
        "Simulated update omits timeInState",
    )
  }

  private fun finished(hours: Long, lowerBound: Boolean = false): FinishedVisits {
    val duration = Duration.ofHours(hours)
    return FinishedVisits(
        lowerBoundDuration = if (lowerBound) duration else Duration.ZERO,
        lowerBoundVisits = if (lowerBound) 1 else 0,
        totalDuration = duration,
        visits = 1,
    )
  }

  /** Returns the expected details rows; a null [asOfTime] means the values are Not Available. */
  private fun stateDetails(
      accessionId: AccessionId,
      asOfTime: Instant?,
      finishedVisits: Map<AccessionState, FinishedVisits> = emptyMap(),
  ): List<AccessionStateDetailsRecord> =
      AccessionState.activeValues.map { state ->
        val finished = asOfTime?.let { finishedVisits[state] ?: FinishedVisits() }
        AccessionStateDetailsRecord(
            accessionId = accessionId,
            accessionStateId = state,
            currentVisitLowerBound = asOfTime?.let { false },
            lowerBoundSeconds = finished?.lowerBoundDuration?.seconds,
            lowerBoundVisits = finished?.lowerBoundVisits,
            timeInStateAsOf = asOfTime,
            totalSeconds = finished?.totalDuration?.seconds,
            visits = finished?.visits,
        )
      }
}
