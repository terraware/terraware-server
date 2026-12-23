package com.terraformation.backend.tracking.db.observationStore

import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_SPECIES
import com.terraformation.backend.db.tracking.tables.references.RECORDED_PLANTS
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.point
import com.terraformation.backend.tracking.db.ObservationResultsStoreV2
import com.terraformation.backend.tracking.db.RecordedTreeBackfillResult
import com.terraformation.backend.tracking.model.ObservationResultsDepth
import com.terraformation.backend.tracking.model.newRecordedPlant
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RecordedTreeBackfillerTest : BaseObservationStoreTest() {
  @Test
  fun `copies existing plants the same way as newly-completed plots`() {
    val speciesId = insertSpecies()
    insertStratum()
    insertSubstratum()
    val plotIds = List(2) { insertMonitoringPlot() }
    val observationId = insertObservation()
    plotIds.forEach { insertObservationPlot(claimedBy = user.userId, monitoringPlotId = it) }
    val adHocPlotId = insertMonitoringPlot(isAdHoc = true)
    val adHocObservationId = insertObservation(isAdHoc = true)
    insertObservationPlot(claimedBy = user.userId)

    val plants =
        RecordedPlantStatus.entries.zip(RecordedSpeciesCertainty.entries).mapIndexed {
            index,
            (status, certainty) ->
          newRecordedPlant(
              certainty = certainty,
              gpsCoordinates = point(10 - index, index),
              speciesId = speciesId,
              speciesName = "Other",
              status = status,
              treeNumber = index + 1,
          )
        }
    plotIds.forEach {
      store.completePlot(observationId, it, emptySet(), null, Instant.EPOCH, plants)
    }
    store.completePlot(adHocObservationId, adHocPlotId, emptySet(), null, Instant.EPOCH, plants)

    val resultsStore = ObservationResultsStoreV2(dslContext)
    fun fetchPlantResults() =
        listOf(observationId, adHocObservationId)
            .map { resultsStore.fetchOneById(it, ObservationResultsDepth.Plant) }
            .flatMap { results ->
              results.strata.flatMap { it.substrata }.flatMap { it.monitoringPlots } +
                  listOfNotNull(results.adHocPlot)
            }
            .associate { plot -> plot.monitoringPlotId to plot.plants?.map { it.copy(id = null) } }

    val expected = dslContext.fetch(RECORDED_TREES).onEach { it.id = null }
    val expectedResults = fetchPlantResults()
    dslContext.deleteFrom(RECORDED_TREES).execute()
    eventPublisher.clear()

    assertEquals(
        RecordedTreeBackfillResult(emptyMap(), expected.size),
        recordedTreeBackfiller.backfill(),
    )

    assertTableEquals(expected)
    eventPublisher.assertNoEventsPublished()

    dslContext.deleteFrom(RECORDED_PLANTS).execute()
    assertEquals(expectedResults, fetchPlantResults(), "Results without recorded_plants")
  }

  @Test
  fun `copies remaining plants and keeps ones that were already copied`() {
    insertSpecies()
    insertObservationWithPlants()
    recordedTreeBackfiller.backfill()
    dslContext.deleteFrom(RECORDED_TREES).where(RECORDED_TREES.TREE_NUMBER.eq(2)).execute()
    val existingTree = dslContext.fetchSingle(RECORDED_TREES)

    insertObservationWithPlants()
    insertObservation(observationType = ObservationType.BiomassMeasurements)

    assertEquals(
        RecordedTreeBackfillResult(emptyMap(), 3),
        recordedTreeBackfiller.backfill(),
    )
    assertEquals(
        existingTree,
        dslContext.fetchSingle(RECORDED_TREES, RECORDED_TREES.ID.eq(existingTree.id)),
        "Plant that was already copied",
    )
  }

  @Test
  fun `updates species that were only merged in recorded_plants`() {
    insertSpecies()
    insertObservationWithPlants()
    recordedTreeBackfiller.backfill()

    val knownSpecies =
        dslContext.fetchSingle(
            OBSERVATION_BIOMASS_SPECIES,
            OBSERVATION_BIOMASS_SPECIES.SPECIES_ID.eq(inserted.speciesId),
        )
    val expectedTrees =
        dslContext.fetch(RECORDED_TREES).onEach { it.biomassSpeciesId = knownSpecies.id }

    with(RECORDED_PLANTS) {
      dslContext
          .update(this)
          .set(CERTAINTY_ID, RecordedSpeciesCertainty.Known)
          .set(SPECIES_ID, inserted.speciesId)
          .setNull(SPECIES_NAME)
          .where(SPECIES_NAME.eq("Other"))
          .execute()
    }

    assertEquals(
        RecordedTreeBackfillResult(emptyMap(), 0),
        recordedTreeBackfiller.backfill(),
    )

    assertTableEquals(expectedTrees)
    assertTableEquals(knownSpecies)
  }

  @Test
  fun `rolls back mismatched observation and copies the rest`() {
    insertSpecies()
    val badObservationId = insertObservationWithPlants()
    val badPlotId = inserted.monitoringPlotId
    recordedTreeBackfiller.backfill()
    dslContext.deleteFrom(RECORDED_TREES).where(RECORDED_TREES.TREE_NUMBER.eq(2)).execute()
    dslContext.update(RECORDED_TREES).set(RECORDED_TREES.IS_DEAD, true).execute()
    val treesBefore = dslContext.fetch(RECORDED_TREES)

    insertObservationWithPlants()

    assertEquals(
        RecordedTreeBackfillResult(
            mapOf(
                badObservationId to
                    "Recorded trees do not match recorded plants: plot $badPlotId plant 1"
            ),
            2,
        ),
        recordedTreeBackfiller.backfill(),
    )
    assertEquals(
        treesBefore,
        dslContext.fetch(RECORDED_TREES, RECORDED_TREES.OBSERVATION_ID.eq(badObservationId)),
        "Mismatched observation's plants",
    )

    dslContext.deleteFrom(RECORDED_TREES).execute()
    dslContext.deleteFrom(OBSERVATION_BIOMASS_SPECIES).execute()

    assertEquals(
        RecordedTreeBackfillResult(emptyMap(), 4),
        recordedTreeBackfiller.backfill(),
        "Result after deleting mismatched plants",
    )
  }

  private fun insertObservationWithPlants(): ObservationId {
    insertMonitoringPlot()
    val observationId = insertObservation()
    insertObservationPlot()
    insertRecordedPlant(speciesId = inserted.speciesId)
    insertRecordedPlant(speciesName = "Other")
    return observationId
  }
}
