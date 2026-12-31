package com.terraformation.backend.tracking.api

import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlotPrecisionLevel
import com.terraformation.backend.db.tracking.PlotSelectionMode
import com.terraformation.backend.tracking.model.ConfidenceLevel
import com.terraformation.backend.tracking.model.PlaceablePlotCounts
import com.terraformation.backend.tracking.model.PlantingSiteBuilder.Companion.existingSite
import com.terraformation.backend.tracking.model.PlotSelectionSetting
import com.terraformation.backend.tracking.model.PreviewPlaceablePlotCounts
import com.terraformation.backend.tracking.model.StratumPlotAllocator
import com.terraformation.backend.tracking.model.StratumPlotCounts
import java.math.BigDecimal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class PlotSettingsPreviewPayloadTest {
  private val site = existingSite()
  private val current =
      StratumPlotCounts(
          studentsT = BigDecimal("1.645"),
          variance = BigDecimal("900"),
          errorMargin = BigDecimal("15"),
          numPermanentPlots = 8,
          numTemporaryPlots = 3,
      )

  @Test
  fun `preview uses preset variance for precision levels and custom variance for custom counts`() {
    val proposed =
        current.applySetting(
            ObservationType.Monitoring,
            PlotSelectionSetting.Custom(
                confidenceLevel = ConfidenceLevel.Ninety,
                targetMarginOfError = BigDecimal("15"),
                variability = BigDecimal("20"),
            ),
        )
    val stratum = site.strata.single().copy(plantPlotCounts = current)
    val model = site.copy(strata = listOf(stratum))
    val proposals = mapOf(stratum.id to mapOf(ObservationType.Monitoring to proposed))

    val placeable = StratumPlotAllocator.countPlaceablePlotsForPreview(model, proposals)
    val actual =
        PlotSettingsPreviewResponsePayload(
                model,
                proposals,
                placeable.mapValues { (_, byType) ->
                  mapOf(ObservationType.Monitoring to byType.getValue(ObservationType.Monitoring))
                },
            )
            .strata
            .single()
            .settings
    val monitoring = actual.first()

    assertEquals(
        ObservationType.entries,
        actual.map { it.observationType },
        "Observation type order",
    )
    assertEquals(
        PlaceablePlotCountsPreviewPayload(8, 3, 8, 3, current.expectedPrecision),
        monitoring.current,
        "Current settings retain stored counts and precision",
    )
    assertEquals(
        PlaceablePlotCountsPreviewPayload(4, 1, 4, 1, proposed.expectedPrecision),
        monitoring.proposed,
        "Proposed settings and placeable counts use custom variance",
    )
    val biomass = actual.single { it.observationType == ObservationType.BiomassMeasurements }
    assertEquals(biomass.current, biomass.proposed, "Omitted edits preserve current settings")
    assertEquals(
        PlotPrecisionLevel.entries,
        monitoring.precisionLevels.map { it.plotPrecisionLevel },
        "Every precision-level alternative is present in order",
    )
    val medium = PlotCountsPreviewPayload(8, 3, current.expectedPrecision)
    assertEquals(
        medium,
        monitoring.precisionLevels
            .single { it.plotPrecisionLevel == PlotPrecisionLevel.Medium }
            .counts,
        "Precision-level alternatives use preset variance",
    )
    assertEquals(
        PlotCountsPreviewPayload(4, 1, proposed.expectedPrecision),
        monitoring.custom,
        "Custom alternative uses custom variance",
    )
  }

  @Test
  fun `oversized alternatives are null but a requested oversized setting is rejected`() {
    val counts = current.copy(variance = BigDecimal("250000"), errorMargin = BigDecimal("5"))
    val stratum = site.strata.single().copy(plantPlotCounts = counts)
    val model = site.copy(strata = listOf(stratum))
    val direct =
        UpdateStratumPlotSettingPayload(
            stratum.id,
            ObservationType.Monitoring,
            PlotSelectionMode.Direct,
            numPermanentPlots = 7,
            numTemporaryPlots = 3,
        )
    val request = UpdatePlotSettingsRequestPayload(PlotPrecisionLevel.High, listOf(direct))
    val actual =
        PlotSettingsPreviewResponsePayload(model, request.toSettings(model))
            .strata
            .single()
            .settings
            .first()
    assertEquals(
        PlaceablePlotCountsPreviewPayload(
            7,
            3,
            null,
            null,
            counts.copy(numPermanentPlots = 7).expectedPrecision,
        ),
        actual.proposed,
        "A valid Direct proposal remains available despite oversized alternatives",
    )
    assertEquals(
        PlotPrecisionLevel.entries,
        actual.precisionLevels.map { it.plotPrecisionLevel },
        "Oversized alternatives retain their precision levels",
    )
    assertEquals(
        PlotCountsPreviewPayload(null, null, null),
        actual.precisionLevels
            .single { it.plotPrecisionLevel == PlotPrecisionLevel.VeryHigh }
            .counts,
        "An oversized precision alternative has null counts and precision",
    )
    val medium = counts.copy(numPermanentPlots = 2255, numTemporaryPlots = 752)
    assertEquals(
        PlotCountsPreviewPayload(2255, 752, medium.expectedPrecision),
        actual.precisionLevels.single { it.plotPrecisionLevel == PlotPrecisionLevel.Medium }.counts,
        "Alternatives below the cap remain available",
    )
    assertEquals(
        PlotCountsPreviewPayload(null, null, null),
        actual.custom,
        "An oversized custom alternative has null counts and precision",
    )
    assertThrows<IllegalArgumentException> {
      request
          .copy(
              strata =
                  listOf(
                      direct.copy(
                          mode = PlotSelectionMode.PrecisionLevel,
                          plotPrecisionLevel = PlotPrecisionLevel.VeryHigh,
                      )
                  )
          )
          .toSettings(model)
    }
  }

  @Test
  fun `preview payload copies placeable counts and leaves missing entries null`() {
    val stratum = site.strata.single()
    val proposedCounts = stratum.plantPlotCounts.copy(numPermanentPlots = 6, numTemporaryPlots = 2)
    val proposed = mapOf(stratum.id to mapOf(ObservationType.Monitoring to proposedCounts))
    val placeable =
        mapOf(
            stratum.id to
                mapOf(
                    ObservationType.Monitoring to
                        PreviewPlaceablePlotCounts(
                            current = PlaceablePlotCounts(2, 1),
                            proposed = PlaceablePlotCounts(3, 1),
                        ),
                    ObservationType.BiomassMeasurements to
                        PreviewPlaceablePlotCounts(
                            current = PlaceablePlotCounts(2, 1),
                            proposed = PlaceablePlotCounts(2, 0),
                        ),
                    ObservationType.BaselineSurvey to
                        PreviewPlaceablePlotCounts(
                            current = PlaceablePlotCounts(0, 2),
                            proposed = PlaceablePlotCounts(0, 0),
                        ),
                )
        )

    fun expectedResponse(
        monitoringCurrent: PlaceablePlotCounts?,
        monitoringProposed: PlaceablePlotCounts?,
        biomassCurrent: PlaceablePlotCounts?,
        biomassProposed: PlaceablePlotCounts?,
        baselineCurrent: PlaceablePlotCounts?,
        baselineProposed: PlaceablePlotCounts?,
    ) =
        PlotSettingsPreviewResponsePayload(
            listOf(
                StratumPlotSettingsPreviewPayload(
                    stratumId = stratum.id,
                    name = stratum.name,
                    settings =
                        listOf(
                            PlotSettingPreviewPayload(
                                ObservationType.Monitoring,
                                stratum.plantPlotCounts,
                                proposedCounts,
                                monitoringCurrent,
                                monitoringProposed,
                            ),
                            PlotSettingPreviewPayload(
                                ObservationType.BiomassMeasurements,
                                stratum.biomassPlotCounts,
                                stratum.biomassPlotCounts,
                                biomassCurrent,
                                biomassProposed,
                            ),
                            PlotSettingPreviewPayload(
                                ObservationType.BaselineSurvey,
                                stratum.baselinePlotCounts,
                                stratum.baselinePlotCounts,
                                baselineCurrent,
                                baselineProposed,
                            ),
                        ),
                )
            )
        )

    assertEquals(
        expectedResponse(
            monitoringCurrent = PlaceablePlotCounts(2, 1),
            monitoringProposed = PlaceablePlotCounts(3, 1),
            biomassCurrent = PlaceablePlotCounts(2, 1),
            biomassProposed = PlaceablePlotCounts(2, 0),
            baselineCurrent = PlaceablePlotCounts(0, 2),
            baselineProposed = PlaceablePlotCounts(0, 0),
        ),
        PlotSettingsPreviewResponsePayload(site, proposed, placeable),
        "Provided placeable counts are copied onto current and proposed settings",
    )
    assertEquals(
        expectedResponse(
            monitoringCurrent = null,
            monitoringProposed = null,
            biomassCurrent = null,
            biomassProposed = null,
            baselineCurrent = null,
            baselineProposed = null,
        ),
        PlotSettingsPreviewResponsePayload(site, proposed),
        "Missing placeable counts stay null across all observation types",
    )
  }
}
