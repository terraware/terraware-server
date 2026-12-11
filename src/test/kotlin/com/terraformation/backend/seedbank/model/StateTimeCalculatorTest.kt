package com.terraformation.backend.seedbank.model

import com.terraformation.backend.db.seedbank.AccessionState
import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

internal class StateTimeCalculatorTest {
  @MethodSource("examples")
  @ParameterizedTest(name = "{0}")
  fun `calculates time in state`(
      name: String,
      initialStartTime: Instant?,
      events: List<StateTimeEvent>,
      expected: StateTimes,
  ) {
    assertEquals(expected, StateTimeCalculator.calculate(events, initialStartTime), name)
  }

  companion object {
    /**
     * Each example is a pipe-separated string with five fields:
     * ```
     * name|initialStartTime|events|asOfTime|finishedVisits
     * ```
     * - `initialStartTime` is a time or `-` if there is none.
     * - `events` is a semicolon-separated list of `time state`.
     * - `asOfTime` is followed by `lb` if the current visit is a lower bound.
     * - `finishedVisits` is a semicolon-separated list of `state totalDuration visits
     *   lowerBoundDuration lowerBoundVisits`.
     *
     * Times are `MM-DD` or `MM-DDTHH:MM` in 2026, UTC. States are `AC` (Awaiting Check-In), `AP`
     * (Awaiting Processing), `P` (Processing), `D` (Drying), `S` (In Storage), and `U` (Used Up).
     */
    private val exampleRows =
        listOf(
            "Moves forward through every state|01-01|01-03 AC;01-05 AP;01-06 P;01-08 D;01-10 S|" +
                "01-10|AC PT96H 1 PT0S 0;AP PT24H 1 PT0S 0;P PT48H 1 PT0S 0;D PT48H 1 PT0S 0",
            "Received Date starts Awaiting Processing|01-02|01-05 AP;01-07 P|" +
                "01-07|AP PT120H 1 PT0S 0",
            "Initial Processing is a lower bound and skipped states get no time|-|" +
                "01-01 P;01-03 S|01-03|P PT48H 1 PT48H 1",
            "Initial In Storage is a lower bound while current|-|01-01 S|01-01 lb|",
            "Moving backward adds a visit to the earlier state|-|" +
                "01-01 AP;01-02 P;01-04 D;01-05 P;01-06 S|" +
                "01-06|AP PT24H 1 PT0S 0;P PT72H 2 PT0S 0;D PT24H 1 PT0S 0",
            "Lower-bound visit is kept separate from later visits|-|" +
                "01-01 P;01-02 D;01-03 P;01-04 S|01-04|P PT48H 2 PT24H 1;D PT24H 1 PT0S 0",
            "Short stay between stays in the same state joins them into one visit|-|" +
                "01-01 AP;01-02 P;01-03 D;01-03T00:10 P;01-04 S|01-04|AP PT24H 1 PT0S 0;P PT48H 1 PT0S 0",
            "Stay must last more than 15 minutes|-|01-01 AP;01-02 P;01-02T00:15 D;01-02T00:31 S|" +
                "01-02T00:31|AP PT24H 1 PT0S 0;D PT16M 1 PT0S 0",
            "Current visit includes earlier stay before a short stay|-|" +
                "01-01 S;01-03 P;01-03T00:05 S|01-01 lb|",
            "Used Up ends previous state at its effective time|-|01-01 P;01-05 D;01-08 U|" +
                "01-08|P PT96H 1 PT96H 1;D PT72H 1 PT0S 0",
            "Used Up effective before state started ends it at its start|-|" +
                "01-01 AP;01-05 D;01-03 U|01-05|AP PT96H 1 PT0S 0",
            "Leaving Used Up resumes the same state|-|01-01 D;01-03 U;01-06 D|01-01 lb|",
            "Leaving Used Up counts the gap toward the previous state|-|" +
                "01-01 AP;01-02 D;01-04 U;01-06 S|01-06|AP PT24H 1 PT0S 0;D PT96H 1 PT0S 0",
            "Created as Used Up has no time|-|01-01 U|01-01|",
            "Reopening accession created as Used Up is a lower bound|-|01-01 U;01-05 S|01-05 lb|",
        )

    private val stateCodes =
        mapOf(
            "AC" to AccessionState.AwaitingCheckIn,
            "AP" to AccessionState.AwaitingProcessing,
            "P" to AccessionState.Processing,
            "D" to AccessionState.Drying,
            "S" to AccessionState.InStorage,
            "U" to AccessionState.UsedUp,
        )

    @JvmStatic
    fun examples() = exampleRows.map { row ->
      val (name, initialStartTime, events, asOfTime, finishedVisits) = row.split('|')
      arrayOf(
          name,
          if (initialStartTime == "-") null else instant(initialStartTime),
          events.split(';').map { event ->
            val (time, state) = event.split(' ')
            StateTimeEvent(instant(time), stateCodes.getValue(state))
          },
          StateTimes(
              asOfTime = instant(asOfTime.substringBefore(' ')),
              currentVisitLowerBound = asOfTime.endsWith(" lb"),
              finishedVisits =
                  finishedVisits
                      .split(';')
                      .filter { it.isNotEmpty() }
                      .associate { entry ->
                        val fields = entry.split(' ')
                        stateCodes.getValue(fields[0]) to
                            FinishedVisits(
                                lowerBoundDuration = Duration.parse(fields[3]),
                                lowerBoundVisits = fields[4].toInt(),
                                totalDuration = Duration.parse(fields[1]),
                                visits = fields[2].toInt(),
                            )
                      },
          ),
      )
    }

    private fun instant(time: String): Instant =
        Instant.parse("2026-$time${if ('T' in time) "" else "T00:00"}:00Z")
  }
}
