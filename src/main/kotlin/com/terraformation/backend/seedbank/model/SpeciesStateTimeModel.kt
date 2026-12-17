package com.terraformation.backend.seedbank.model

import java.time.Duration

@ConsistentCopyVisibility
data class SpeciesStateTimeModel
private constructor(
    val accessionCount: Int,
    val medianDays: Int?,
    val typicalMaxDays: Int?,
    val typicalMinDays: Int?,
) {
  companion object {
    private const val MIN_MEDIAN_ACCESSION_COUNT = 3
    private const val MIN_TYPICAL_RANGE_ACCESSION_COUNT = 5
    private val secondsPerDay = Duration.ofDays(1).seconds

    fun of(
        accessionCount: Int = 0,
        medianSeconds: Double? = null,
        typicalMaxSeconds: Double? = null,
        typicalMinSeconds: Double? = null,
    ): SpeciesStateTimeModel {
      val hasMedian = accessionCount >= MIN_MEDIAN_ACCESSION_COUNT
      val hasRange = accessionCount >= MIN_TYPICAL_RANGE_ACCESSION_COUNT

      return SpeciesStateTimeModel(
          accessionCount = accessionCount,
          medianDays = medianSeconds.takeIf { hasMedian }?.let { roundSeconds(it) },
          typicalMaxDays = typicalMaxSeconds.takeIf { hasRange }?.let { roundSeconds(it) },
          typicalMinDays = typicalMinSeconds.takeIf { hasRange }?.let { roundSeconds(it) },
      )
    }

    private fun roundSeconds(seconds: Double): Int =
        StateTimeCalculator.roundDays(seconds / secondsPerDay)
  }
}
