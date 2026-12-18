package com.terraformation.backend.seedbank.db.accessionStore

import com.terraformation.backend.db.SpeciesNotFoundException
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.seedbank.model.SpeciesStateTimeModel
import com.terraformation.backend.seedbank.model.SpeciesSummary
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class AccessionStoreSpeciesSummaryTest : AccessionStoreTest() {
  @Test
  fun `summarizes completed states across seed banks using unweighted percentiles`() {
    val speciesId = insertSpecies()
    val otherFacilityId = insertFacility()
    val usedUpId =
        insertAccession(
            facilityId = otherFacilityId,
            speciesId = speciesId,
            stateId = AccessionState.UsedUp,
        )
    val inStorageIds =
        List(5) {
          insertAccession(
              facilityId = facilityId,
              speciesId = speciesId,
              stateId = AccessionState.InStorage,
          )
        }

    insertAccessionStateDetails(
        accessionId = usedUpId,
        state = AccessionState.Processing,
        totalSeconds = Duration.ofDays(2).seconds,
        visits = 2,
    )
    for ((accessionId, days) in inStorageIds.zip(listOf(3L, 4L, 5L, 8L, 20L))) {
      insertAccessionStateDetails(
          accessionId = accessionId,
          state = AccessionState.Processing,
          totalSeconds = Duration.ofDays(days).seconds,
          visits = 1,
      )
    }

    val accessionIds = listOf(usedUpId) + inStorageIds
    val stateVisitHours =
        mapOf(
            AccessionState.AwaitingCheckIn to listOf(48L, 72L),
            AccessionState.AwaitingProcessing to listOf(18L, 18L, 18L),
            AccessionState.Drying to listOf(48L, 72L, 96L, 120L),
            AccessionState.InStorage to listOf(48L, 72L, 96L, 120L, 192L, 480L),
        )
    for ((state, hours) in stateVisitHours) {
      for ((accessionId, visitHours) in accessionIds.zip(hours)) {
        insertAccessionStateDetails(
            accessionId = accessionId,
            state = state,
            totalSeconds = Duration.ofHours(visitHours).seconds,
            visits = 1,
        )
      }
    }
    val secondsPerDay = Duration.ofDays(1).seconds.toDouble()

    val summary = store.getSpeciesSummary(speciesId)

    assertEquals(
        SpeciesSummary(
            speciesId = speciesId,
            timeInState =
                mapOf(
                    AccessionState.AwaitingCheckIn to SpeciesStateTimeModel.of(accessionCount = 2),
                    AccessionState.AwaitingProcessing to
                        SpeciesStateTimeModel.of(accessionCount = 3, medianSeconds = 0.0),
                    AccessionState.Processing to
                        SpeciesStateTimeModel.of(
                            accessionCount = 6,
                            medianSeconds = 5 * secondsPerDay,
                            typicalMaxSeconds = 7 * secondsPerDay,
                            typicalMinSeconds = 3 * secondsPerDay,
                        ),
                    AccessionState.Drying to
                        SpeciesStateTimeModel.of(
                            accessionCount = 4,
                            medianSeconds = 4 * secondsPerDay,
                        ),
                    AccessionState.InStorage to SpeciesStateTimeModel.of(accessionCount = 1),
                ),
        ),
        summary,
        "Species state counts, medians, and typical ranges",
    )
  }

  @Test
  fun `excludes ineligible accessions from each state's summary`() {
    val speciesId = insertSpecies()
    val otherSpeciesId = insertSpecies()
    val otherOrganizationId = insertOrganization()
    val otherFacilityId = insertFacility(organizationId = otherOrganizationId)
    val otherOrganizationSpeciesId = insertSpecies(organizationId = otherOrganizationId)

    // One lower-bound visit excludes Processing, but the known Drying visit still counts.
    insertAccession(facilityId = facilityId, speciesId = speciesId, stateId = AccessionState.UsedUp)
    insertAccessionStateDetails(
        lowerBoundSeconds = 86_400,
        lowerBoundVisits = 1,
        state = AccessionState.Processing,
        totalSeconds = 172_800,
        visits = 2,
    )
    insertAccessionStateDetails(state = AccessionState.Drying, totalSeconds = 86_400, visits = 1)

    // The accession has moved back to an earlier state.
    insertAccession(
        facilityId = facilityId,
        speciesId = speciesId,
        stateId = AccessionState.AwaitingProcessing,
    )
    insertAccessionStateDetails(
        state = AccessionState.Processing,
        totalSeconds = 86_400,
        visits = 1,
    )

    // Deleting the accession removes its Processing time.
    val deletedId =
        insertAccession(
            facilityId = facilityId,
            speciesId = speciesId,
            stateId = AccessionState.UsedUp,
        )
    insertAccessionStateDetails(
        state = AccessionState.Processing,
        totalSeconds = 86_400,
        visits = 1,
    )
    store.delete(deletedId)

    // The accession has no replayable history, so its time in state is unavailable.
    val unavailableId =
        insertAccession(
            facilityId = facilityId,
            speciesId = speciesId,
            stateId = AccessionState.UsedUp,
        )
    store.recalculateStateTimes(unavailableId)

    // This accession never completed a visit to Processing.
    insertAccession(facilityId = facilityId, speciesId = speciesId, stateId = AccessionState.UsedUp)
    insertAccessionStateDetails(state = AccessionState.Processing)

    // The accession belongs to a different species.
    insertAccession(
        facilityId = facilityId,
        speciesId = otherSpeciesId,
        stateId = AccessionState.UsedUp,
    )
    insertAccessionStateDetails(
        state = AccessionState.Processing,
        totalSeconds = 86_400,
        visits = 1,
    )

    // The accession is in a different organization's seed bank.
    insertAccession(
        facilityId = otherFacilityId,
        speciesId = otherOrganizationSpeciesId,
        stateId = AccessionState.UsedUp,
    )
    insertAccessionStateDetails(
        state = AccessionState.Processing,
        totalSeconds = 86_400,
        visits = 1,
    )

    val summary = store.getSpeciesSummary(speciesId)

    assertEquals(
        SpeciesSummary(
            speciesId = speciesId,
            timeInState =
                mapOf(
                    AccessionState.AwaitingCheckIn to SpeciesStateTimeModel.of(),
                    AccessionState.AwaitingProcessing to SpeciesStateTimeModel.of(),
                    AccessionState.Processing to SpeciesStateTimeModel.of(),
                    AccessionState.Drying to SpeciesStateTimeModel.of(accessionCount = 1),
                    AccessionState.InStorage to SpeciesStateTimeModel.of(),
                ),
        ),
        summary,
        "Only qualifying accessions for the species and state",
    )
  }

  @Test
  fun `hides summaries for species the user cannot read`() {
    insertOrganization()
    val speciesId = insertSpecies()

    assertThrows<SpeciesNotFoundException> { store.getSpeciesSummary(speciesId) }
  }
}
