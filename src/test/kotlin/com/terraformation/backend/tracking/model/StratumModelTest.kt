package com.terraformation.backend.tracking.model

import com.terraformation.backend.assertGeometryEquals
import com.terraformation.backend.assertSetEquals
import com.terraformation.backend.db.SRID
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlotPrecisionLevel
import com.terraformation.backend.db.tracking.PlotSelectionMode
import com.terraformation.backend.tracking.api.StratumResponsePayload
import com.terraformation.backend.util.Turtle
import com.terraformation.backend.util.projectTo
import com.terraformation.backend.util.toMultiPolygon
import java.math.BigDecimal
import kotlin.random.Random
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.MultiPolygon
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.Polygon

class StratumModelTest : BaseStratumModelTest() {
  @ParameterizedTest
  @CsvSource(
      "PrecisionLevel,,Medium,15,8,3",
      "PrecisionLevel,High,High,10,19,6",
      "Custom,,,15,8,3",
      "Direct,,,15,8,3",
      "Custom,High,,10,19,6",
      "Direct,High,,10,19,6",
  )
  fun `factory retains a precision level only in precision level mode`(
      mode: PlotSelectionMode,
      level: PlotPrecisionLevel?,
      expectedLevel: PlotPrecisionLevel?,
      errorMargin: BigDecimal,
      permanent: Int,
      temporary: Int,
  ) {
    val model =
        StratumModel.create(
            boundary = Turtle(siteOrigin).makeMultiPolygon { square(100) },
            mode = mode,
            name = "Stratum",
            plotPrecisionLevel = level,
            substrata = emptyList(),
        )
    val expected =
        StratumPlotCounts(
            errorMargin = errorMargin,
            mode = mode,
            numPermanentPlots = permanent,
            numTemporaryPlots = temporary,
            plotPrecisionLevel = expectedLevel,
        )

    assertEquals(
        mapOf(
            ObservationType.BaselineSurvey to
                expected.copy(numPermanentPlots = 0, numTemporaryPlots = permanent + temporary),
            ObservationType.BiomassMeasurements to expected,
            ObservationType.Monitoring to expected,
        ),
        ObservationType.entries.associateWith { model.plotCounts(it) },
    )
  }

  @Test
  fun `stratum payload includes baseline plot counts`() {
    val model =
        PlantingSiteBuilder.existingSite {
              stratum(baselineNumTemporary = 10)
            }
            .strata
            .single()
    val counts =
        StratumResponsePayload(model).plotCounts.single {
          it.observationType == ObservationType.BaselineSurvey
        }

    assertEquals(0, counts.numPermanentPlots, "Baseline permanent plots")
    assertEquals(10, counts.numTemporaryPlots, "Baseline temporary plots")
  }

  @Test
  fun `baseline counts default from plant statistical settings and use only temporary plots`() {
    val model =
        StratumModel.create(
            boundary = Turtle(siteOrigin).makeMultiPolygon { square(100) },
            name = "Baseline",
            plantNumPermanentPlots = 5,
            plantNumTemporaryPlots = 3,
            plantErrorMargin = BigDecimal(12),
            substrata = emptyList(),
        )

    assertEquals(
        model.plantPlotCounts.copy(numPermanentPlots = 0, numTemporaryPlots = 17),
        model.baselinePlotCounts,
        "Baseline counts from plant statistical settings",
    )
    assertEquals(
        model.baselinePlotCounts,
        model.plotCounts(ObservationType.BaselineSurvey),
        "Baseline observation plot counts",
    )
    assertEquals(
        model.baselinePlotCounts,
        model.toNew().baselinePlotCounts,
        "New model baseline counts",
    )
  }

  @Test
  fun `baseline counts calculated from formula fold permanent plots into temporary plots`() {
    val model =
        StratumModel.create(
            boundary = Turtle(siteOrigin).makeMultiPolygon { square(100) },
            name = "Baseline",
            substrata = emptyList(),
        )

    assertEquals(
        StratumPlotCounts(numPermanentPlots = 0, numTemporaryPlots = 11),
        model.baselinePlotCounts,
    )
    assertEquals(8, model.maxPermanentPlots, "Maximum permanent plots")
    assertEquals(3, model.maxTemporaryPlots, "Maximum temporary plots")
  }

  @Test
  fun `baseline model preserves zero plot counts`() {
    val model =
        StratumModel.create(
            boundary = Turtle(siteOrigin).makeMultiPolygon { square(100) },
            name = "Baseline",
            baselineNumTemporaryPlots = 0,
            substrata = emptyList(),
        )
    assertEquals(
        StratumPlotCounts(numPermanentPlots = 0, numTemporaryPlots = 0),
        model.baselinePlotCounts,
    )
  }

  @Nested
  inner class PlacePermanentPlots {
    @Test
    fun `uses 200 meters when all plots fit across requests`() {
      val west = Turtle(siteOrigin).makeMultiPolygon { square(31) }
      val east =
          Turtle(siteOrigin).makeMultiPolygon {
            east(240)
            square(31)
          }
      val boundary = west.union(east).toMultiPolygon()
      val stratum = stratumModel(boundary = boundary, substrata = emptyList())

      val actual =
          stratum.placePermanentPlots(
              siteOrigin,
              null,
              listOf(
                  PermanentPlotPlacementRequest(west, listOf(1)),
                  PermanentPlotPlacementRequest(east, listOf(2)),
              ),
          )

      assertEquals(200.0, actual.spacingMeters, "Spacing used")
      assertEquals(listOf(1, 2), actual.plots.map { it.second }, "Permanent indexes placed")
    }

    @Test
    fun `falls back to 100 meters for all plots`() {
      val west = Turtle(siteOrigin).makeMultiPolygon { square(31) }
      val east =
          Turtle(siteOrigin).makeMultiPolygon {
            east(150)
            square(31)
          }
      val boundary = west.union(east).toMultiPolygon()
      val stratum = stratumModel(boundary = boundary, substrata = emptyList())

      val actual =
          stratum.placePermanentPlots(
              siteOrigin,
              null,
              listOf(
                  PermanentPlotPlacementRequest(west, listOf(1)),
                  PermanentPlotPlacementRequest(east, listOf(2)),
              ),
          )

      assertEquals(100.0, actual.spacingMeters, "Spacing used")
      assertEquals(listOf(1, 2), actual.plots.map { it.second }, "Permanent indexes placed")
    }

    @Test
    fun `falls back to zero when 100 meters does not fit`() {
      val boundary = Turtle(siteOrigin).makeMultiPolygon { rectangle(61, 31) }
      val stratum = stratumModel(boundary = boundary, substrata = emptyList())

      val actual =
          stratum.placePermanentPlots(
              siteOrigin,
              null,
              listOf(PermanentPlotPlacementRequest(boundary, listOf(1, 2))),
          )

      assertEquals(0.0, actual.spacingMeters, "Spacing used")
      assertEquals(listOf(1, 2), actual.plots.map { it.second }, "Permanent indexes placed")
    }

    @Test
    fun `chooses the level placing the most when no level fits all plots`() {
      val boundary = Turtle(siteOrigin).makeMultiPolygon { rectangle(61, 31) }
      val stratum = stratumModel(boundary = boundary, substrata = emptyList())

      val actual =
          stratum.placePermanentPlots(
              siteOrigin,
              null,
              listOf(PermanentPlotPlacementRequest(boundary, listOf(1, 2, 3))),
          )

      assertEquals(0.0, actual.spacingMeters, "Spacing used")
      assertEquals(listOf(1, 2), actual.plots.map { it.second }, "Permanent indexes that fit")
    }

    @Test
    fun `prefers higher spacing on a partial placement tie`() {
      val boundary = Turtle(siteOrigin).makeMultiPolygon { square(31) }
      val stratum = stratumModel(boundary = boundary, substrata = emptyList())
      val requests = listOf(PermanentPlotPlacementRequest(boundary, listOf(1, 2)))

      val actual = stratum.placePermanentPlots(siteOrigin, null, requests)

      assertEquals(200.0, actual.spacingMeters, "Spacing used")
      assertEquals(listOf(1), actual.plots.map { it.second }, "Permanent indexes that fit")

      val atZeroSpacing =
          stratum.placePermanentPlots(
              siteOrigin,
              null,
              requests,
              spacingOptionsMeters = listOf(0.0),
          )

      assertEquals(actual.copy(spacingMeters = 0.0), atZeroSpacing, "Fixed spacing placement")
    }

    @Test
    fun `rejects an empty list of spacings`() {
      val boundary = Turtle(siteOrigin).makeMultiPolygon { square(31) }
      val stratum = stratumModel(boundary = boundary, substrata = emptyList())
      val requests = listOf(PermanentPlotPlacementRequest(boundary, listOf(1)))

      assertThrows<IllegalArgumentException> {
        stratum.placePermanentPlots(siteOrigin, null, requests, spacingOptionsMeters = emptyList())
      }
    }
  }

  @Nested
  inner class ChoosePermanentPlots {
    @Test
    fun `only chooses plots that lie in requested substrata`() {
      val model =
          stratumModel(
              biomassNumPermanentPlots = 4,
              plantNumPermanentPlots = 8,
              substrata =
                  listOf(
                      substratumModel(
                          id = 1,
                          plots = monitoringPlotModels(permanentIds = listOf(1, 2)),
                      ),
                      substratumModel(
                          id = 2,
                          plots = monitoringPlotModels(permanentIds = listOf(3, 4)),
                      ),
                  ),
          )

      assertSetEquals(
          setOf(MonitoringPlotId(3), MonitoringPlotId(4)),
          model.choosePermanentPlots(substrataIds(2), ObservationType.BiomassMeasurements),
      )
    }
  }

  @Nested
  inner class ChooseTemporaryPlots {
    @Test
    fun `does not choose permanent plots`() {
      val model =
          stratumModel(
              plantNumTemporaryPlots = 1,
              substrata =
                  listOf(
                      substratumModel(
                          plots =
                              monitoringPlotModels(
                                  permanentIds = listOf(10, 11, 12, 13),
                                  temporaryIds = listOf(14),
                              )
                      )
                  ),
          )

      val expected = listOf(MonitoringPlotId(14))

      val actual =
          model.chooseTemporaryPlots(substrataIds(1), siteOrigin, ObservationType.Monitoring).map {
            model.findMonitoringPlot(it)?.id
          }
      assertEquals(expected, actual, "Should not have chosen permanent plot")
    }

    @Test
    fun `can choose plots with permanent indexes that are not permanent currently`() {
      val model =
          stratumModel(
              plantNumTemporaryPlots = 1,
              substrata =
                  listOf(
                      substratumModel(plots = listOf(monitoringPlotModel(10, permanentIndex = 2)))
                  ),
          )

      val indexOfSelectedPlot =
          model
              .chooseTemporaryPlots(substrataIds(1), siteOrigin, ObservationType.Monitoring)
              .mapNotNull { model.findMonitoringPlot(it) }
              .single()
              .permanentIndex

      assertEquals(2, indexOfSelectedPlot, "Should have chosen plot with unused permanent index")
    }

    @Test
    fun `uses explicit count instead of configured number of temporary plots`() {
      val model =
          stratumModel(
              plantNumTemporaryPlots = 1,
              substrata =
                  listOf(
                      substratumModel(
                          plots = monitoringPlotModels(temporaryIds = listOf(10, 11, 12))
                      )
                  ),
          )

      assertEquals(
          3,
          model
              .chooseTemporaryPlots(
                  substrataIds(1),
                  siteOrigin,
                  ObservationType.Monitoring,
                  count = 3,
              )
              .size,
          "Number of plots chosen",
      )
    }

    @Test
    fun `treats explicit permanent plot IDs as the permanent set`() {
      val model =
          stratumModel(
              biomassNumPermanentPlots = 1,
              biomassNumTemporaryPlots = 1,
              plantNumPermanentPlots = 8,
              plantNumTemporaryPlots = 5,
              substrata =
                  listOf(substratumModel(plots = monitoringPlotModels(permanentIds = listOf(10)))),
          )

      val chosen =
          model
              .chooseTemporaryPlots(
                  substrataIds(1),
                  siteOrigin,
                  ObservationType.BiomassMeasurements,
                  permanentPlotIds = emptySet(),
              )
              .mapNotNull { model.findMonitoringPlot(it)?.id }

      assertEquals(
          listOf(MonitoringPlotId(10)),
          chosen,
          "Plot excluded from the permanent set should be selectable as temporary",
      )
    }

    @Test
    fun `does not choose unavailable plots`() {
      val model =
          stratumModel(
              plantNumTemporaryPlots = 1,
              substrata =
                  listOf(
                      substratumModel(
                          plots =
                              listOf(
                                  monitoringPlotModel(10),
                                  monitoringPlotModel(11, isAvailable = false),
                              )
                      )
                  ),
          )

      val unexpected = listOf(MonitoringPlotId(11))

      val actual =
          model.chooseTemporaryPlots(substrataIds(1), siteOrigin, ObservationType.Monitoring).map {
            model.findMonitoringPlot(it)?.id
          }

      assertNotEquals(unexpected, actual, "Should not have chosen unavailable plot")
    }

    @Test
    fun `does not choose plots that lie partially outside substratum`() {
      // Stratum is three plots wide by one plot high, split horizontally into two equal-sized
      // substrata such that there are three plot locations but the middle one sits on the
      // substratum boundary. Only substratum 1 is requested.
      val substratumWidth = MONITORING_PLOT_SIZE * 1.5
      val substratumHeight = MONITORING_PLOT_SIZE + 1
      val substratum1Boundary =
          Turtle(siteOrigin).makeMultiPolygon { rectangle(substratumWidth, substratumHeight) }
      val substratum2Boundary =
          Turtle(siteOrigin).makeMultiPolygon {
            east(substratumWidth)
            rectangle(substratumWidth, substratumHeight)
          }
      val substratum1PlotBoundary = Turtle(siteOrigin).makePolygon { square(MONITORING_PLOT_SIZE) }
      val bothSubstrataPlotBoundary =
          Turtle(siteOrigin).makePolygon {
            east(MONITORING_PLOT_SIZE)
            square(MONITORING_PLOT_SIZE)
          }
      val substratum2PlotBoundary =
          Turtle(siteOrigin).makePolygon {
            east(MONITORING_PLOT_SIZE * 2)
            square(MONITORING_PLOT_SIZE)
          }

      val model =
          stratumModel(
              plantNumTemporaryPlots = 1,
              substrata =
                  listOf(
                      substratumModel(
                          boundary = substratum1Boundary,
                          id = 1,
                          plots =
                              listOf(
                                  monitoringPlotModel(boundary = substratum1PlotBoundary, id = 10),
                                  monitoringPlotModel(
                                      boundary = bothSubstrataPlotBoundary,
                                      id = 11,
                                  ),
                              ),
                      ),
                      substratumModel(
                          boundary = substratum2Boundary,
                          id = 2,
                          plots =
                              listOf(
                                  monitoringPlotModel(boundary = substratum2PlotBoundary, id = 20)
                              ),
                      ),
                  ),
          )

      val expected = monitoringPlotIds(10)

      val chosenIds =
          model.chooseTemporaryPlots(substrataIds(1), siteOrigin, ObservationType.Monitoring).map {
            model.findMonitoringPlot(it)?.id
          }

      assertEquals(expected, chosenIds.toSet())
    }

    @Test
    fun `spreads monitoring plots evenly across substrata`() {
      val model =
          stratumModel(
              plantNumTemporaryPlots = 6,
              substrata =
                  listOf(
                      substratumModel(
                          id = 1,
                          plots =
                              monitoringPlotModels(
                                  permanentIds = listOf(10),
                                  temporaryIds = listOf(11, 12, 13, 14),
                              ),
                      ),
                      substratumModel(
                          id = 2,
                          plots =
                              monitoringPlotModels(
                                  permanentIds = listOf(20),
                                  temporaryIds = listOf(21, 22, 23, 24),
                              ),
                      ),
                      substratumModel(
                          id = 3,
                          plots = monitoringPlotModels(temporaryIds = listOf(30, 31, 32, 33, 34)),
                      ),
                  ),
          )

      val availablePlotIds =
          listOf(
              monitoringPlotIds(11, 12, 13, 14),
              monitoringPlotIds(21, 22, 23, 24),
              monitoringPlotIds(30, 31, 32, 33, 34),
          )

      val chosenIds =
          model
              .chooseTemporaryPlots(substrataIds(1, 2, 3), siteOrigin, ObservationType.Monitoring)
              .map { model.findMonitoringPlot(it)?.id }
              .toSet()

      val numChosenPerSubstratum = availablePlotIds.map { ids -> ids.intersect(chosenIds).size }

      assertEquals(
          listOf(2, 2, 2),
          numChosenPerSubstratum,
          "Number of plots chosen in each substratum",
      )
    }

    @Test
    fun `places excess plots in substrata with fewest permanent plots`() {
      val model =
          stratumModel(
              plantNumPermanentPlots = 12,
              plantNumTemporaryPlots = 5,
              substrata =
                  listOf(
                      substratumModel(
                          id = 1,
                          plots =
                              listOf(
                                  monitoringPlotModel(10, permanentIndex = 1),
                                  monitoringPlotModel(11, permanentIndex = 2),
                                  monitoringPlotModel(12, permanentIndex = 3),
                                  monitoringPlotModel(13, permanentIndex = 4),
                                  monitoringPlotModel(14, permanentIndex = 5),
                                  monitoringPlotModel(15, permanentIndex = 6),
                                  monitoringPlotModel(16, permanentIndex = 7),
                                  monitoringPlotModel(17, permanentIndex = 8),
                                  monitoringPlotModel(18),
                                  monitoringPlotModel(19),
                              ),
                      ),
                      substratumModel(
                          id = 2,
                          plots =
                              listOf(
                                  monitoringPlotModel(20, permanentIndex = 9),
                                  monitoringPlotModel(21, permanentIndex = 10),
                                  monitoringPlotModel(22, permanentIndex = 11),
                                  monitoringPlotModel(23, permanentIndex = 12),
                                  monitoringPlotModel(24),
                                  monitoringPlotModel(25),
                              ),
                      ),
                      substratumModel(
                          id = 3,
                          plots = monitoringPlotModels(temporaryIds = listOf(30, 31, 32, 33, 34)),
                      ),
                  ),
          )

      val availablePlotIds =
          listOf(
              monitoringPlotIds(18, 19),
              monitoringPlotIds(24, 25),
              monitoringPlotIds(30, 31, 32, 33, 34),
          )

      val chosenIds =
          model
              .chooseTemporaryPlots(substrataIds(1, 2, 3), siteOrigin, ObservationType.Monitoring)
              .map { model.findMonitoringPlot(it)?.id }
              .toSet()

      val numChosenPerSubstratum = availablePlotIds.map { ids -> ids.intersect(chosenIds).size }

      assertEquals(
          listOf(1, 2, 2),
          numChosenPerSubstratum,
          "Number of plots chosen in each substratum",
      )
    }

    @Test
    fun `places excess plots in requested substrata if no difference in permanent plots`() {
      val model =
          stratumModel(
              plantNumPermanentPlots = 9,
              plantNumTemporaryPlots = 5,
              substrata =
                  listOf(
                      substratumModel(
                          id = 1,
                          plots =
                              listOf(
                                  monitoringPlotModel(10, permanentIndex = 1),
                                  monitoringPlotModel(11, permanentIndex = 2),
                                  monitoringPlotModel(12, permanentIndex = 3),
                                  monitoringPlotModel(13, permanentIndex = 4),
                                  monitoringPlotModel(14),
                                  monitoringPlotModel(15),
                              ),
                      ),
                      substratumModel(
                          id = 2,
                          plots =
                              listOf(
                                  monitoringPlotModel(20, permanentIndex = 5),
                                  monitoringPlotModel(21, permanentIndex = 6),
                                  monitoringPlotModel(22, permanentIndex = 7),
                                  monitoringPlotModel(23, permanentIndex = 8),
                                  monitoringPlotModel(24),
                                  monitoringPlotModel(25),
                              ),
                      ),
                      substratumModel(
                          id = 3,
                          plots = monitoringPlotModels(temporaryIds = listOf(30, 31, 32, 33, 34)),
                      ),
                  ),
          )

      val availablePlotIds =
          listOf(
              monitoringPlotIds(14, 15),
              monitoringPlotIds(24, 25),
              monitoringPlotIds(30, 31, 32, 33, 34),
          )

      val chosenIds =
          model
              .chooseTemporaryPlots(substrataIds(1, 2), siteOrigin, ObservationType.Monitoring)
              .map { model.findMonitoringPlot(it)?.id }
              .toSet()

      val numChosenPerSubstratum = availablePlotIds.map { ids -> ids.intersect(chosenIds).size }

      assertEquals(
          listOf(2, 1, 0),
          numChosenPerSubstratum,
          "Number of plots chosen in each substratum",
      )
    }

    @Test
    fun `excludes plots that would have been placed in unrequested substrata`() {
      val model =
          stratumModel(
              plantNumTemporaryPlots = 5,
              substrata =
                  listOf(
                      substratumModel(
                          id = 1,
                          plots = monitoringPlotModels(temporaryIds = listOf(10, 11, 12, 13, 14)),
                      ),
                      substratumModel(
                          id = 2,
                          plots = monitoringPlotModels(temporaryIds = listOf(20, 21, 22, 23, 24)),
                      ),
                      substratumModel(
                          id = 3,
                          plots = monitoringPlotModels(temporaryIds = listOf(30, 31, 32, 33, 34)),
                      ),
                  ),
          )

      val availablePlotIds =
          listOf(
              monitoringPlotIds(10, 11, 12, 13, 14),
              monitoringPlotIds(20, 21, 22, 23, 24),
              monitoringPlotIds(30, 31, 32, 33, 34),
          )

      val chosenIds =
          model
              .chooseTemporaryPlots(substrataIds(2, 3), siteOrigin, ObservationType.Monitoring)
              .map { model.findMonitoringPlot(it)?.id }
              .toSet()

      val numChosenPerSubstratum = availablePlotIds.map { ids -> ids.intersect(chosenIds).size }

      assertEquals(
          listOf(0, 2, 2),
          numChosenPerSubstratum,
          "Number of plots chosen in each substratum",
      )
    }

    @Test
    fun `throws exception if no substrata`() {
      val model = stratumModel(plantNumTemporaryPlots = 1, substrata = emptyList())

      assertThrows<IllegalArgumentException> {
        model.chooseTemporaryPlots(emptySet(), siteOrigin, ObservationType.Monitoring)
      }
    }

    @Test
    fun `returns fewer plots if substratum does not have room for all of them`() {
      val model =
          stratumModel(
              plantNumTemporaryPlots = 6,
              substrata =
                  listOf(substratumModel(plots = monitoringPlotModels(permanentIds = listOf(10)))),
          )

      assertEquals(
          emptyList<Polygon>(),
          model
              .chooseTemporaryPlots(substrataIds(1), siteOrigin, ObservationType.Monitoring)
              .toList(),
          "Should return no plots when the only position is taken by a permanent plot",
      )
    }

    @Test
    fun `spreads a full substratum's plots across the requested substrata that have room`() {
      val model =
          stratumModel(
              plantNumTemporaryPlots = 6,
              substrata =
                  listOf(
                      // Full substratum
                      substratumModel(
                          id = 1,
                          plots = monitoringPlotModels(permanentIds = listOf(10)),
                      ),
                      substratumModel(
                          id = 2,
                          plots = monitoringPlotModels(temporaryIds = listOf(20, 21, 22, 23, 24)),
                      ),
                      substratumModel(
                          id = 3,
                          plots = monitoringPlotModels(temporaryIds = listOf(30, 31, 32, 33, 34)),
                      ),
                      // Unrequested substratum
                      substratumModel(
                          id = 4,
                          plots = monitoringPlotModels(temporaryIds = listOf(40, 41, 42)),
                      ),
                  ),
          )

      val availablePlotIds =
          listOf(
              monitoringPlotIds(10),
              monitoringPlotIds(20, 21, 22, 23, 24),
              monitoringPlotIds(30, 31, 32, 33, 34),
              monitoringPlotIds(40, 41, 42),
          )

      val chosenIds =
          model
              .chooseTemporaryPlots(substrataIds(1, 2, 3), siteOrigin, ObservationType.Monitoring)
              .map {
                model.findMonitoringPlot(it)?.id
              }
      val chosenIdSet = chosenIds.toSet()

      val numChosenPerSubstratum = availablePlotIds.map { ids -> ids.intersect(chosenIdSet).size }

      assertEquals(
          listOf(0, 3, 2, 0),
          numChosenPerSubstratum,
          "Number of plots chosen in each substratum",
      )

      assertEquals(
          chosenIds.distinct(),
          chosenIds,
          "Should not choose the same plot multiple times",
      )
    }

    @Test
    fun `redistributes remaining plots to substrata with fewest temporary plots`() {
      val model =
          stratumModel(
              plantNumTemporaryPlots = 4,
              substrata =
                  listOf(
                      substratumModel(
                          id = 1,
                          plots = monitoringPlotModels(temporaryIds = listOf(10, 11, 12, 13)),
                      ),
                      substratumModel(
                          id = 2,
                          plots = monitoringPlotModels(temporaryIds = listOf(20, 21, 22, 23)),
                      ),
                      substratumModel(
                          id = 3,
                          plots = monitoringPlotModels(permanentIds = listOf(30)),
                      ),
                  ),
          )

      val chosenIds =
          model
              .chooseTemporaryPlots(substrataIds(1, 2, 3), siteOrigin, ObservationType.Monitoring)
              .map {
                model.findMonitoringPlot(it)?.id
              }
      val numChosenPerSubstratum =
          model.substrata.map { substratum ->
            substratum.monitoringPlots.count { it.id in chosenIds }
          }

      assertEquals(
          listOf(2, 2, 0),
          numChosenPerSubstratum,
          "Remaining plots should be spread evenly across substrata with space",
      )
    }

    @Test
    fun `returns fewer plots when no substratum has room for the remainder`() {
      val model =
          stratumModel(
              plantNumTemporaryPlots = 6,
              substrata =
                  listOf(
                      substratumModel(
                          id = 1,
                          plots = monitoringPlotModels(temporaryIds = listOf(10, 11)),
                      ),
                      substratumModel(
                          id = 2,
                          plots = monitoringPlotModels(temporaryIds = listOf(20, 21)),
                      ),
                  ),
          )

      assertEquals(
          4,
          model
              .chooseTemporaryPlots(substrataIds(1, 2), siteOrigin, ObservationType.Monitoring)
              .size,
          "Should return as many plots as will fit",
      )
    }
  }

  @Nested
  inner class FindUnusedSquare {
    @Test
    fun `can find square in non-rectangular stratum`() {
      // Boundary shape:
      //
      // +-------+
      // |       |
      // |       +---+
      // |           |
      // +-----------+

      val sitePolygon =
          Turtle(siteOrigin).makePolygon {
            startDrawing()
            east(76)
            north(26)
            west(25)
            north(25)
            west(51)
          }

      val siteBoundary = geometryFactory.createMultiPolygon(arrayOf(sitePolygon))

      val stratum =
          stratumModel(
              boundary = siteBoundary,
              substrata = listOf(substratumModel(boundary = siteBoundary, plots = emptyList())),
          )

      val expected = Turtle(siteOrigin).makePolygon { square(50) }

      val actual = stratum.findUnusedSquare(siteOrigin, 50)

      if (!expected.equalsExact(actual, 0.1)) {
        assertEquals(expected, actual)
      }
    }

    @Test
    fun `all grid positions are equally likely to be chosen`() {
      // Boundary is a 21x21 square, and we'll be placing a 10m square in it, so there should be
      // 4 possible positions.
      //
      // Need to do enough runs that the random selection is highly unlikely to have huge spikes,
      // but not so many that the test takes an unacceptably long time to run. If you lower this,
      // you will probably want to increase allowedVariancePercent.
      //
      // Tested that this value is high enough by changing @Test to @RepeatedTest(5000).
      val numberOfRuns = 2000
      val expectedCount = numberOfRuns / 4

      // We expect each position to be chosen roughly the same number of times, but with some
      // variation allowed because it's a random selection.
      val allowedVariancePercent = 25.0
      val allowedVariance = (expectedCount * allowedVariancePercent / 100.0).toInt()
      val allowedRange = IntRange(expectedCount - allowedVariance, expectedCount + allowedVariance)

      val siteBoundary = Turtle(siteOrigin).makeMultiPolygon { square(21) }

      val stratum =
          stratumModel(
              boundary = siteBoundary,
              substrata = listOf(substratumModel(boundary = siteBoundary, plots = emptyList())),
          )

      val actualCounts =
          (1..numberOfRuns)
              .asSequence()
              .map { stratum.findUnusedSquare(siteOrigin, 10) }
              .also { assertNotNull(it, "Failed to find square") }
              .groupBy { it!!.coordinate }
              .mapValues { it.value.size }

      assertEquals(4, actualCounts.size, "Number of positions of selected squares")

      actualCounts.forEach { (coordinate, count) ->
        if (count !in allowedRange) {
          assertEquals(
              expectedCount,
              count,
              "Approximate count expected for coordinate $coordinate (origin ${siteOrigin.coordinate})",
          )
        }
      }
    }

    @Test
    fun `does exhaustive search of sparse map`() {
      // The site is a series of small triangles spread over a large area, plus one square that's
      // big enough to hold a monitoring plot.
      val edgeMeters = 50000

      val triangles =
          (1..20).map {
            Turtle(siteOrigin).makePolygon {
              east(Random.nextInt(edgeMeters - 10))
              north(Random.nextInt(edgeMeters - 10))

              startDrawing()
              east(10)
              north(10)
            }
          }

      val targetArea =
          Turtle(siteOrigin).makePolygon {
            east(Random.nextInt(edgeMeters - 61))
            north(Random.nextInt(edgeMeters - 61))
            square(61)
          }

      val siteBoundary = geometryFactory.createMultiPolygon((triangles + targetArea).toTypedArray())
      val stratum =
          stratumModel(
              boundary = siteBoundary,
              substrata = listOf(substratumModel(boundary = siteBoundary, plots = emptyList())),
          )

      val square = stratum.findUnusedSquare(siteOrigin, 30)
      assertNotNull(square, "Unused square")

      assertThat("foobar").contains("bar", "foo")
      assertThat(square!!.intersection(targetArea).area)
          .describedAs(
              "Area of the part of the square that is inside the only region the square should " +
                  "fit inside"
          )
          .isGreaterThanOrEqualTo(square.area * 0.999)
    }

    @Test
    fun `returns null if stratum is entirely within exclusion area`() {
      val siteBoundary = Turtle(siteOrigin).makeMultiPolygon { square(100) }
      val exclusion =
          Turtle(siteOrigin).makeMultiPolygon {
            west(10)
            south(10)
            square(120)
          }

      val stratum =
          stratumModel(
              boundary = siteBoundary,
              substrata = listOf(substratumModel(boundary = siteBoundary, plots = emptyList())),
          )

      assertNull(stratum.findUnusedSquare(siteOrigin, 30, exclusion))
    }
  }

  @Nested
  inner class FindUnusedSquares {
    @Test
    fun `spaces new squares from permanent plots and each other`() {
      val siteBoundary = Turtle(siteOrigin).makeMultiPolygon { square(601) }
      val existingPlot =
          monitoringPlotModel(
              boundary = Turtle(siteOrigin).makePolygon { square(30) },
              permanentIndex = 1,
          )
      val stratum =
          stratumModel(
              boundary = siteBoundary,
              substrata =
                  listOf(substratumModel(boundary = siteBoundary, plots = listOf(existingPlot))),
          )

      val actual = stratum.findUnusedSquares(siteOrigin, count = 2, minSpacingMeters = 200.0)

      assertEquals(2, actual.size, "Number of spaced squares")
      val boundaries = (listOf(existingPlot.boundary) + actual).map { it.projectTo(32633) }
      boundaries.forEachIndexed { index, boundary ->
        boundaries.drop(index + 1).forEach { other ->
          assertThat(boundary.distance(other))
              .describedAs("Edge-to-edge spacing in meters")
              .isGreaterThanOrEqualTo(199.0)
        }
      }
    }

    @Test
    fun `allows exact spacing and does not space from unavailable plots`() {
      // Only x=90 fits: a 60m gap from the permanent plot at x=0 and no gap from the
      // unavailable plot at x=120. Spacing rules out x=30 and x=60; availability rules out x=120.
      val siteBoundary = Turtle(siteOrigin).makeMultiPolygon { rectangle(151, 31) }
      val existingPlot =
          monitoringPlotModel(
              boundary = Turtle(siteOrigin).makePolygon { square(30) },
              permanentIndex = 1,
          )
      val unavailablePlot =
          monitoringPlotModel(
              id = 2,
              boundary =
                  Turtle(siteOrigin).makePolygon {
                    east(120)
                    square(30)
                  },
              isAvailable = false,
          )
      val stratum =
          stratumModel(
              boundary = siteBoundary,
              substrata =
                  listOf(
                      substratumModel(
                          boundary = siteBoundary,
                          plots = listOf(existingPlot, unavailablePlot),
                      )
                  ),
          )
      val expected =
          Turtle(siteOrigin).makePolygon {
            east(90)
            square(30)
          }

      val actual = stratum.findUnusedSquares(siteOrigin, count = 2, minSpacingMeters = 60.0)

      assertEquals(1, actual.size, "Number of squares at exact spacing")
      assertGeometryEquals(expected, actual.single(), "Square at exact spacing")
    }

    @Test
    fun `spaces from permanent plots in projected coordinates`() {
      val origin = geometryFactory.createPoint(Coordinate(-63.0, 10.0))
      val siteBoundary =
          Turtle(origin).makeMultiPolygon { rectangle(61, 31) }.projectTo(SRID.UTM_20S)
              as MultiPolygon
      val existingPlot =
          monitoringPlotModel(
              boundary =
                  Turtle(origin).makePolygon { square(30) }.projectTo(SRID.UTM_20S) as Polygon,
              permanentIndex = 1,
          )
      val stratum =
          stratumModel(
              boundary = siteBoundary,
              substrata =
                  listOf(substratumModel(boundary = siteBoundary, plots = listOf(existingPlot))),
          )

      val actual =
          stratum.findUnusedSquares(
              origin.projectTo(SRID.UTM_20S) as Point,
              count = 1,
              minSpacingMeters = 200.0,
          )

      assertEquals(emptyList<Polygon>(), actual, "Squares outside projected permanent plot spacing")
    }

    @Test
    fun `excludes permanent monitoring plots`() {
      // Boundary is a 61x31m square, and there is an existing plot in the southwestern 30x30m.
      val siteBoundary = Turtle(siteOrigin).makeMultiPolygon { rectangle(61, 31) }
      val existingPlotPolygon = Turtle(siteOrigin).makePolygon { square(30) }

      val stratum =
          stratumModel(
              boundary = siteBoundary,
              substrata =
                  listOf(
                      substratumModel(
                          boundary = siteBoundary,
                          plots =
                              listOf(
                                  monitoringPlotModel(
                                      boundary = existingPlotPolygon,
                                      permanentIndex = 1,
                                  )
                              ),
                      )
                  ),
          )

      val expected =
          Turtle(siteOrigin).makePolygon {
            east(30)
            square(30)
          }

      repeat(20) {
        val actual =
            stratum.findUnusedSquares(
                gridOrigin = siteOrigin,
                sizeMeters = 30,
                count = 1,
                excludeAllPermanentPlots = true,
            )

        assertEquals(1, actual.size, "Number of squares found")

        if (!expected.equalsExact(actual[0], 0.000001)) {
          assertEquals(expected, actual[0])
        }
      }
    }
  }
}
