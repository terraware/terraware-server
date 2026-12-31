package com.terraformation.backend.tracking.db.plantingSiteStore

import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlotPrecisionLevel
import com.terraformation.backend.db.tracking.PlotSelectionMode
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITES
import com.terraformation.backend.db.tracking.tables.references.STRATA
import com.terraformation.backend.db.tracking.tables.references.STRATUM_PLOT_SELECTION_PARAMETERS
import com.terraformation.backend.tracking.api.UpdatePlotSettingsRequestPayload
import com.terraformation.backend.tracking.api.UpdateStratumPlotSettingPayload
import com.terraformation.backend.tracking.db.AcceleratorPlotSettingsNotEditableException
import com.terraformation.backend.tracking.db.StratumNotFoundException
import com.terraformation.backend.tracking.event.DefaultPlotPrecisionLevelChangedEvent
import com.terraformation.backend.tracking.event.DefaultPlotPrecisionLevelChangedEventValues
import com.terraformation.backend.tracking.event.PlantingSitePlotCountsUpdatedEvent
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEvent
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEventSource
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEventValues
import com.terraformation.backend.tracking.model.PlantingSiteDepth
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class PlantingSiteStoreUpdatePlotSelectionSettingsTest : BasePlantingSiteStoreTest() {
  @Test
  fun `applies edits to latest stored parameters and validates before saving`() {
    val siteId = insertPlantingSite()
    val stratumId = insertStratum()
    val initial =
        store.fetchSiteById(siteId, PlantingSiteDepth.Stratum).strata.single().plantPlotCounts
    val unchangedDefault = PlotPrecisionLevel.Medium
    val siteBeforeEdits = dslContext.fetch(PLANTING_SITES)
    val expectedParameters =
        dslContext.fetch(STRATUM_PLOT_SELECTION_PARAMETERS).onEach { record ->
          if (record.observationTypeId == ObservationType.Monitoring) {
            record.customVariance = BigDecimal("75")
            record.numPermanentPlots = 7
            record.plotPrecisionLevelId = null
            record.plotSelectionModeId = PlotSelectionMode.Custom
          }
        }
    clock.instant = Instant.ofEpochSecond(100)
    // Separate updates require the count edit to retain the saved custom variance;
    // a combined copy would not detect an edit based on stale values.
    store.updatePlotSelectionSettings(
        siteId,
        unchangedDefault,
        mapOf(
            stratumId to
                mapOf(
                    ObservationType.Monitoring to
                        {
                          it.copy(
                              customVariance = BigDecimal("75"),
                              mode = PlotSelectionMode.Custom,
                              plotPrecisionLevel = null,
                          )
                        }
                )
        ),
    )
    eventPublisher.assertEventNotPublished<PlantingSitePlotCountsUpdatedEvent>()
    store.updatePlotSelectionSettings(
        siteId,
        unchangedDefault,
        mapOf(stratumId to mapOf(ObservationType.Monitoring to { it.copy(numPermanentPlots = 7) })),
    )

    assertTableEquals(expectedParameters, "Custom edits retain the preset variance")
    assertTableEquals(
        siteBeforeEdits,
        "Unchanged default preserves site metadata",
    )
    eventPublisher.assertEventNotPublished<DefaultPlotPrecisionLevelChangedEvent>()
    val expectedPlotCounts =
        initial.copy(
            customVariance = BigDecimal("75"),
            mode = PlotSelectionMode.Custom,
            numPermanentPlots = 7,
            plotPrecisionLevel = null,
        )
    assertEquals(
        expectedPlotCounts,
        store.fetchSiteById(siteId, PlantingSiteDepth.Stratum).strata.single().plantPlotCounts,
        "applies edits to latest stored parameters and validates before saving",
    )
    val siteBefore = dslContext.fetch(PLANTING_SITES)
    assertThrows<IllegalArgumentException> {
      store.updatePlotSelectionSettings(
          siteId,
          PlotPrecisionLevel.Low,
          mapOf(
              stratumId to
                  mapOf(
                      ObservationType.Monitoring to
                          {
                            throw IllegalArgumentException("Invalid edit")
                          }
                  )
          ),
      )
    }
    assertTableEquals(
        siteBefore,
        "applies edits to latest stored parameters and validates before saving",
    )
    assertEquals(
        expectedPlotCounts,
        store.fetchSiteById(siteId, PlantingSiteDepth.Stratum).strata.single().plantPlotCounts,
        "applies edits to latest stored parameters and validates before saving",
    )
  }

  @Test
  fun `merges parameters and publishes only changed types and strata`() {
    val siteId = insertPlantingSite()
    val changedId = insertStratum(name = "Changed")
    val unchangedId = insertStratum()
    insertStratum()
    val initial = store.fetchSiteById(siteId, PlantingSiteDepth.Stratum)
    val previous = initial.strata.first { it.id == changedId }.baselinePlotCounts
    val counts = previous.copy(numTemporaryPlots = previous.numTemporaryPlots + 3)
    val expectedParameters =
        dslContext.fetch(STRATUM_PLOT_SELECTION_PARAMETERS).onEach { record ->
          if (
              record.stratumId == changedId &&
                  record.observationTypeId == ObservationType.BaselineSurvey
          ) {
            record.numTemporaryPlots = counts.numTemporaryPlots
          }
        }
    val expectedStrata = dslContext.fetch(STRATA)
    clock.instant = Instant.ofEpochSecond(100)
    val expectedSite =
        dslContext.fetch(PLANTING_SITES).onEach { site ->
          site.defaultPlotPrecisionLevelId = PlotPrecisionLevel.High
          site.modifiedTime = clock.instant()
          site.modifiedBy = user.userId
        }
    val defaultChanges = mutableListOf<DefaultPlotPrecisionLevelChangedEvent>()
    eventPublisher.register<DefaultPlotPrecisionLevelChangedEvent> { defaultChanges.add(it) }

    store.updatePlotSelectionSettings(
        siteId,
        PlotPrecisionLevel.High,
        mapOf(
            changedId to
                mapOf(
                    ObservationType.BaselineSurvey to
                        {
                          it.copy(numTemporaryPlots = it.numTemporaryPlots + 3)
                        },
                    ObservationType.Monitoring to { it },
                ),
            unchangedId to mapOf(ObservationType.BaselineSurvey to { it }),
        ),
    )

    assertTableEquals(
        expectedSite,
        "merges parameters and publishes only changed types and strata",
    )
    assertTableEquals(expectedParameters)
    assertTableEquals(expectedStrata)
    val operationId = defaultChanges.single().operationId
    assertNotNull(operationId, "Plot settings operation ID")
    val expectedEvent =
        StratumPlotSelectionSettingsChangedEvent(
            organizationId = organizationId,
            plantingSiteId = siteId,
            stratumId = changedId,
            stratumName = "Changed",
            source = StratumPlotSelectionSettingsChangedEventSource.UserEdit,
            observationType = ObservationType.BaselineSurvey,
            changedFrom =
                StratumPlotSelectionSettingsChangedEventValues(
                    numTemporaryPlots = previous.numTemporaryPlots,
                    expectedPrecision = previous.expectedPrecision,
                ),
            changedTo =
                StratumPlotSelectionSettingsChangedEventValues(
                    numTemporaryPlots = counts.numTemporaryPlots,
                    expectedPrecision = counts.expectedPrecision,
                ),
            numPermanentPlots = counts.numPermanentPlots,
            numTemporaryPlots = counts.numTemporaryPlots,
            operationId = operationId,
        )
    eventPublisher.assertEventsPublished(
        listOf(
            DefaultPlotPrecisionLevelChangedEvent(
                changedFrom =
                    DefaultPlotPrecisionLevelChangedEventValues(initial.defaultPlotPrecisionLevel),
                changedTo = DefaultPlotPrecisionLevelChangedEventValues(PlotPrecisionLevel.High),
                organizationId = organizationId,
                plantingSiteId = siteId,
                plantingSiteName = initial.name,
                operationId = operationId,
            ),
            expectedEvent,
            PlantingSitePlotCountsUpdatedEvent(
                siteId,
                mapOf(changedId to setOf(ObservationType.BaselineSurvey)),
            ),
        )
    )
    store.updatePlotSelectionSettings(siteId, PlotPrecisionLevel.Medium, emptyMap())
    val nextOperationId = defaultChanges.last().operationId
    assertNotNull(nextOperationId, "Second plot settings operation ID")
    assertNotEquals(
        operationId,
        nextOperationId,
        "Separate plot settings operations have distinct IDs",
    )
  }

  @Test
  fun `applying a new site-wide default groups the default and all stratum changes`() {
    val siteId = insertPlantingSite()
    insertStratum(plantPlotPrecisionLevel = PlotPrecisionLevel.Low)
    insertStratum()
    val initial = store.fetchSiteById(siteId, PlantingSiteDepth.Stratum)
    val level = PlotPrecisionLevel.High
    val request =
        UpdatePlotSettingsRequestPayload(
            defaultPlotPrecisionLevel = level,
            strata =
                initial.strata.map { stratum ->
                  UpdateStratumPlotSettingPayload(
                      stratumId = stratum.id,
                      mode = PlotSelectionMode.PrecisionLevel,
                      plotPrecisionLevel = level,
                  )
                },
        )
    val defaultChanges = mutableListOf<DefaultPlotPrecisionLevelChangedEvent>()
    eventPublisher.register<DefaultPlotPrecisionLevelChangedEvent> { defaultChanges.add(it) }

    store.updatePlotSelectionSettings(siteId, level, request.toEdits(initial))

    val updated = store.fetchSiteById(siteId, PlantingSiteDepth.Stratum)
    assertEquals(level, updated.defaultPlotPrecisionLevel, "Stored site default")
    val operationId = defaultChanges.single().operationId
    assertNotNull(operationId, "Site-wide default operation ID")
    eventPublisher.assertEventsPublished(
        setOf(
            DefaultPlotPrecisionLevelChangedEvent(
                changedFrom =
                    DefaultPlotPrecisionLevelChangedEventValues(initial.defaultPlotPrecisionLevel),
                changedTo = DefaultPlotPrecisionLevelChangedEventValues(level),
                organizationId = organizationId,
                plantingSiteId = siteId,
                plantingSiteName = initial.name,
                operationId = operationId,
            )
        ) +
            updated.strata.flatMap { stratum ->
              val previous = initial.strata.single { it.id == stratum.id }
              ObservationType.entries.map { type ->
                val counts = stratum.plotCounts(type)
                assertEquals(
                    level,
                    counts.plotPrecisionLevel,
                    "Stored precision for ${stratum.id} and $type",
                )
                StratumPlotSelectionSettingsChangedEvent.of(
                    organizationId = organizationId,
                    plantingSiteId = siteId,
                    stratumId = stratum.id,
                    stratumName = stratum.name,
                    source = StratumPlotSelectionSettingsChangedEventSource.UserEdit,
                    observationType = type,
                    counts = counts,
                    previous = previous.plotCounts(type),
                    operationId = operationId,
                )
              }
            },
    )
  }

  @Test
  fun `changing only default leaves all stratum settings unchanged`() {
    val siteId = insertPlantingSite()
    insertStratum()
    val initial = store.fetchSiteById(siteId, PlantingSiteDepth.Stratum)
    val defaultChanges = mutableListOf<DefaultPlotPrecisionLevelChangedEvent>()
    eventPublisher.register<DefaultPlotPrecisionLevelChangedEvent> { defaultChanges.add(it) }
    store.updatePlotSelectionSettings(siteId, PlotPrecisionLevel.High, emptyMap())
    assertEquals(
        initial.copy(defaultPlotPrecisionLevel = PlotPrecisionLevel.High),
        store.fetchSiteById(siteId, PlantingSiteDepth.Stratum),
        "changing only default leaves all stratum settings unchanged",
    )
    eventPublisher.assertEventNotPublished<StratumPlotSelectionSettingsChangedEvent>()
    val event = defaultChanges.single()
    assertNotNull(event.operationId, "Site-wide default operation ID")
    assertEquals(
        DefaultPlotPrecisionLevelChangedEvent(
            changedFrom =
                DefaultPlotPrecisionLevelChangedEventValues(initial.defaultPlotPrecisionLevel),
            changedTo = DefaultPlotPrecisionLevelChangedEventValues(PlotPrecisionLevel.High),
            organizationId = organizationId,
            plantingSiteId = siteId,
            plantingSiteName = initial.name,
            operationId = event.operationId,
        ),
        event,
    )
  }

  @Test
  fun `rejects accelerator site`() {
    insertProject()
    insertProjectAcceleratorDetails()
    val siteId = insertPlantingSite(projectId = inserted.projectId)
    val initial = dslContext.fetch(PLANTING_SITES)
    assertThrows<AcceleratorPlotSettingsNotEditableException> {
      store.updatePlotSelectionSettings(siteId, PlotPrecisionLevel.High, emptyMap())
    }
    assertTableEquals(
        initial,
        "rejects accelerator site",
    )
  }

  @Test
  fun `rejects stratum from another site before saving changes`() {
    val siteId = insertPlantingSite()
    insertPlantingSite()
    val foreignId = insertStratum()
    val initial = dslContext.fetch(PLANTING_SITES)
    assertThrows<StratumNotFoundException> {
      store.updatePlotSelectionSettings(
          siteId,
          PlotPrecisionLevel.High,
          mapOf(foreignId to emptyMap()),
      )
    }
    assertTableEquals(
        initial,
        "rejects stratum from another site before saving changes",
    )
    eventPublisher.assertEventNotPublished<StratumPlotSelectionSettingsChangedEvent>()
  }
}
