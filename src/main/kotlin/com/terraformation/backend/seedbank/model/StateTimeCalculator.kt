package com.terraformation.backend.seedbank.model

import com.terraformation.backend.db.seedbank.AccessionState
import java.time.Duration
import java.time.Instant

/**
 * A state an accession entered at [effectiveTime]. For Used Up, [effectiveTime] is when the
 * previous state ended, which may be earlier than when the change was recorded.
 */
data class StateTimeEvent(
    val effectiveTime: Instant,
    val state: AccessionState,
)

/** Totals for an accession's finished visits to a state. */
data class FinishedVisits(
    val lowerBoundDuration: Duration = Duration.ZERO,
    val lowerBoundVisits: Int = 0,
    val totalDuration: Duration = Duration.ZERO,
    val visits: Int = 0,
)

data class StateTimes(
    /** Start of the current visit, or when the accession was used up if it has no current visit. */
    val asOfTime: Instant,
    val currentVisitLowerBound: Boolean,
    val finishedVisits: Map<AccessionState, FinishedVisits>,
)

/**
 * Replays an accession's state history to total the time it spent in each state.
 *
 * A stay in a state counts only if it lasts more than [MIN_VISIT_DURATION]. Counted stays in the
 * same state separated only by shorter stays form one visit, including the time between them. Time
 * spent Used Up counts toward the previous state if the accession leaves Used Up.
 *
 * A visit is a lower bound if the accession was already in the state when it was added to
 * Terraware, or if it was created as Used Up and later reopened.
 */
object StateTimeCalculator {
  val MIN_VISIT_DURATION: Duration = Duration.ofMinutes(15)

  private val lowerBoundInitialStates =
      setOf(AccessionState.Processing, AccessionState.Drying, AccessionState.InStorage)

  /**
   * @param events The accession's state history in chronological order, starting with the state it
   *   was created in.
   * @param initialStartTime When the accession entered its initial state, if earlier than its
   *   creation, e.g., because of a user-entered Collection Date.
   */
  fun calculate(events: List<StateTimeEvent>, initialStartTime: Instant?): StateTimes {
    val initial = events.first()
    val stays = mutableListOf<Stay>()
    var asOfTime = initial.effectiveTime
    var current: Stay? = null
    var beforeUsedUp: Stay? = null

    if (initial.state != AccessionState.UsedUp) {
      current =
          Stay(
              initial.state,
              initialStartTime ?: initial.effectiveTime,
              initial.state in lowerBoundInitialStates,
          )
    }

    events.drop(1).forEach { event ->
      val previous = current
      if (event.state == AccessionState.UsedUp) {
        asOfTime = previous?.let { maxOf(it.start, event.effectiveTime) } ?: event.effectiveTime
        beforeUsedUp = previous?.copy(end = asOfTime)
        current = null
      } else if (previous != null) {
        stays.add(previous.copy(end = event.effectiveTime))
        current = Stay(event.state, event.effectiveTime, false)
      } else {
        val resumed = beforeUsedUp
        current =
            when {
              resumed == null -> Stay(event.state, event.effectiveTime, true)
              resumed.state == event.state -> resumed.copy(end = null)
              else -> {
                stays.add(resumed.copy(end = event.effectiveTime))
                Stay(event.state, event.effectiveTime, false)
              }
            }
        beforeUsedUp = null
      }
    }
    beforeUsedUp?.let { stays.add(it) }

    val visits = mutableListOf<Stay>()
    stays
        .filter { Duration.between(it.start, maxOf(it.start, it.end!!)) > MIN_VISIT_DURATION }
        .forEach { stay ->
          val last = visits.lastOrNull()
          if (last?.state == stay.state) {
            visits[visits.lastIndex] = last.copy(end = stay.end)
          } else {
            visits.add(stay)
          }
        }

    val currentVisit = current?.let { stay ->
      val last = visits.lastOrNull()
      if (last?.state == stay.state) {
        visits.removeLast()
        last.copy(end = null, lowerBound = last.lowerBound || stay.lowerBound)
      } else {
        stay
      }
    }

    return StateTimes(
        asOfTime = currentVisit?.start ?: asOfTime,
        currentVisitLowerBound = currentVisit?.lowerBound ?: false,
        finishedVisits =
            visits
                .groupBy { it.state }
                .mapValues { (_, stateVisits) ->
                  val lowerBoundVisits = stateVisits.filter { it.lowerBound }
                  FinishedVisits(
                      lowerBoundDuration = lowerBoundVisits.sumOf { it.duration() },
                      lowerBoundVisits = lowerBoundVisits.size,
                      totalDuration = stateVisits.sumOf { it.duration() },
                      visits = stateVisits.size,
                  )
                },
    )
  }

  private fun List<Stay>.sumOf(selector: (Stay) -> Duration): Duration =
      fold(Duration.ZERO) { total, stay -> total + selector(stay) }

  private data class Stay(
      val state: AccessionState,
      val start: Instant,
      val lowerBound: Boolean,
      val end: Instant? = null,
  ) {
    fun duration(): Duration = Duration.between(start, maxOf(start, end!!))
  }
}
