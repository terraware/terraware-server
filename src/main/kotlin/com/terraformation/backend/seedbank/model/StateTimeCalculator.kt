package com.terraformation.backend.seedbank.model

import com.terraformation.backend.db.seedbank.AccessionState
import java.time.Duration
import java.time.Instant
import kotlin.math.floor

/**
 * A state an accession entered at [effectiveTime]. For Used Up, [effectiveTime] is when the
 * previous state ended: the date of the withdrawal that used up the accession. That date can be
 * earlier than when the change was recorded, e.g., a withdrawal entered on the 10th that happened
 * on the 5th.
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
 * Stored time-in-state totals for one active state of an accession. Null [asOfTime] indicates that
 * the accession's history could not be replayed (Not Available).
 */
data class StateTimeStats(
    val asOfTime: Instant?,
    val currentVisitLowerBound: Boolean?,
    val inProgress: Boolean,
    val lowerBoundDuration: Duration?,
    val lowerBoundVisits: Int?,
    val state: AccessionState,
    val totalDuration: Duration?,
    val visits: Int?,
) {
  val isAvailable: Boolean
    get() = asOfTime != null

  val includeCurrentVisit: Boolean
    get() = inProgress && isAvailable

  val isLowerBound: Boolean
    get() =
        isAvailable &&
            ((lowerBoundVisits ?: 0) > 0 || (includeCurrentVisit && currentVisitLowerBound == true))

  val periods: Int
    get() =
        if (!isAvailable) {
          0
        } else {
          (visits ?: 0) + if (includeCurrentVisit) 1 else 0
        }

  fun roundedDays(now: Instant): Int? {
    if (!isAvailable || periods == 0) {
      return null
    }
    val openDuration = if (includeCurrentVisit) Duration.between(asOfTime!!, now) else Duration.ZERO
    return StateTimeCalculator.roundDays((totalDuration ?: Duration.ZERO) + openDuration)
  }
}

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

  fun roundDays(duration: Duration): Int = roundDays(duration.toMillis() / 86_400_000.0)

  fun roundDays(days: Double): Int = if (days < 1) 0 else floor(days + 0.5).toInt()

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
    var current: OpenStay? = null
    var beforeUsedUp: Stay? = null

    if (initial.state != AccessionState.UsedUp) {
      current =
          OpenStay(
              initial.state,
              initialStartTime ?: initial.effectiveTime,
              initial.state in lowerBoundInitialStates,
          )
    }

    events.drop(1).forEach { event ->
      val previous = current
      if (event.state == AccessionState.UsedUp) {
        asOfTime = previous?.let { maxOf(it.start, event.effectiveTime) } ?: event.effectiveTime
        beforeUsedUp = previous?.endAt(asOfTime)
        current = null
      } else if (previous != null) {
        stays.add(previous.endAt(event.effectiveTime))
        current = OpenStay(event.state, event.effectiveTime, false)
      } else {
        val resumed = beforeUsedUp
        current =
            when {
              resumed == null -> OpenStay(event.state, event.effectiveTime, true)
              resumed.state == event.state -> resumed.reopen()
              else -> {
                stays.add(resumed.copy(end = event.effectiveTime))
                OpenStay(event.state, event.effectiveTime, false)
              }
            }
        beforeUsedUp = null
      }
    }
    beforeUsedUp?.let { stays.add(it) }

    val visits = mutableListOf<Stay>()
    stays
        .filter { it.duration() > MIN_VISIT_DURATION }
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
        last.reopen(last.lowerBound || stay.lowerBound)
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

  private data class OpenStay(
      val state: AccessionState,
      val start: Instant,
      val lowerBound: Boolean,
  ) {
    fun endAt(end: Instant) = Stay(state, start, lowerBound, end)
  }

  private data class Stay(
      val state: AccessionState,
      val start: Instant,
      val lowerBound: Boolean,
      val end: Instant,
  ) {
    fun duration(): Duration = Duration.between(start, maxOf(start, end))

    fun reopen(lowerBound: Boolean = this.lowerBound) = OpenStay(state, start, lowerBound)
  }
}
