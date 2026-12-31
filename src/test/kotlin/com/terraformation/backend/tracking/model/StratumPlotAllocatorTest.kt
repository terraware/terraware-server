package com.terraformation.backend.tracking.model

import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.tracking.model.PlantingSiteBuilder.Companion.existingSite
import com.terraformation.backend.util.Turtle
import com.terraformation.backend.util.toMultiPolygon
import java.math.BigDecimal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.locationtech.jts.geom.Envelope

class StratumPlotAllocatorTest : BaseStratumModelTest() {
  @Test
  fun `temporary only shortfall allocation excludes existing permanent plots`() {
    val stratum =
        fullStratum(numPlots = 1, capacity = 4)
            .copy(
                baselinePlotCounts =
                    StratumPlotCounts(numPermanentPlots = 0, numTemporaryPlots = 10)
            )

    val allocator =
        StratumPlotAllocator(
            stratum,
            ObservationType.BaselineSurvey,
            siteOrigin,
            exclusion = null,
            assignedPermanentPlotIds = emptySet(),
        )
    val allocation = allocator.allocate(substrataIds(1))

    assertEquals(emptySet<MonitoringPlotId>(), allocation.permanentPlotIds, "Permanent assignments")
    assertEquals(3, allocation.temporaryPlotBoundaries.size, "Temporary assignments")
    assertTrue(allocation.isShortfall, "Shortfall")
    assertEquals(
        PlaceablePlotCounts(numPermanentPlots = 0, numTemporaryPlots = 3),
        allocator.countPlaceable(),
        "Placeable baseline counts exclude existing permanent plot",
    )
    allocation.temporaryPlotBoundaries.forEach { plotBoundary ->
      assertEquals(
          0.0,
          plotBoundary.intersection(monitoringPlotBoundary(10)).area,
          1e-12,
          "Permanent overlap",
      )
    }
  }

  @Test
  fun `baseline with zero configured plots is unstartable`() {
    val stratum =
        stratumModel(substrata = listOf(substratumModel(boundary = substratumBoundary(1, 4))))
            .copy(
                baselinePlotCounts = StratumPlotCounts(numPermanentPlots = 0, numTemporaryPlots = 0)
            )

    val allocator =
        StratumPlotAllocator(
            stratum,
            ObservationType.BaselineSurvey,
            siteOrigin,
            exclusion = null,
            assignedPermanentPlotIds = emptySet(),
        )
    assertThrows<StratumFullException> { allocator.allocate(substrataIds(1)) }
    assertEquals(
        PlaceablePlotCounts(numPermanentPlots = 0, numTemporaryPlots = 0),
        allocator.countPlaceable(),
        "Zero configured plots has zero placeable plots",
    )
  }

  private fun fullStratum(
      numPlots: Int = 4,
      plantNumPermanentPlots: Int = 6,
      capacity: Int = numPlots,
  ): ExistingStratumModel =
      stratumModel(
          plantNumPermanentPlots = plantNumPermanentPlots,
          plantNumTemporaryPlots = 2,
          substrata =
              listOf(
                  substratumModel(
                      plots =
                          List(numPlots) { monitoringPlotModel(10 + it, permanentIndex = it + 1) },
                      boundary = substratumBoundary(1, capacity),
                  )
              ),
      )

  @Test
  fun `uses StratumModel allocator when there is room for all the plots`() {
    val stratum =
        stratumModel(
            plantNumPermanentPlots = 1,
            plantNumTemporaryPlots = 1,
            substrata =
                listOf(
                    substratumModel(
                        id = 1,
                        plots = listOf(monitoringPlotModel(10, permanentIndex = 1)),
                        boundary = substratumBoundary(1, 2),
                    )
                ),
        )

    val allocator =
        StratumPlotAllocator(
            stratum,
            ObservationType.Monitoring,
            siteOrigin,
            exclusion = null,
            assignedPermanentPlotIds = emptySet(),
        )
    val allocation = allocator.allocate(substrataIds(1))

    assertEquals(2, allocation.numConfigured, "Configured plots")
    assertEquals(2, allocation.numAllocated, "Allocated plots")
    assertFalse(allocation.isShortfall, "Should not be a shortfall")
    assertEquals(setOf(MonitoringPlotId(10)), allocation.permanentPlotIds, "Permanent plots")
    assertEquals(1, allocation.temporaryPlotBoundaries.size, "Number of temporary plots")
    assertEquals(
        PlaceablePlotCounts(numPermanentPlots = 1, numTemporaryPlots = 1),
        allocator.countPlaceable(),
        "Placeable counts match configured counts when all plots fit",
    )
  }

  @ParameterizedTest
  @CsvSource("2,6,2", "4,6,3", "6,8,5")
  fun `tries to allocate 75 percent of plots as permanent`(
      capacity: Int,
      configuredPermanent: Int,
      expectedPermanent: Int,
  ) {
    val stratum = fullStratum(capacity, configuredPermanent)

    val allocator =
        StratumPlotAllocator(
            stratum,
            ObservationType.Monitoring,
            siteOrigin,
            exclusion = null,
            assignedPermanentPlotIds = emptySet(),
        )
    val allocation = allocator.allocate(substrataIds(1))

    assertEquals(configuredPermanent + 2, allocation.numConfigured, "Configured plots")
    assertEquals(capacity, allocation.numAllocated, "Allocated plots")
    assertTrue(allocation.isShortfall, "Should be a shortfall")
    assertEquals(
        (0..<expectedPermanent).map { MonitoringPlotId(it.toLong() + 10) }.toSet(),
        allocation.permanentPlotIds,
        "Should keep the lowest permanent indexes",
    )
    assertEquals(
        capacity - expectedPermanent,
        allocation.temporaryPlotBoundaries.size,
        "Number of temporary plots",
    )
    assertEquals(
        PlaceablePlotCounts(
            numPermanentPlots = expectedPermanent,
            numTemporaryPlots = capacity - expectedPermanent,
        ),
        allocator.countPlaceable(),
        "Placeable counts match shortfall split",
    )
  }

  @ParameterizedTest
  @CsvSource("0,3,2", "3,3,3", "4,4,4")
  fun `does not turn permanent plots that cross substratum boundaries into temporary plots`(
      numObserved: Int,
      expectedAllocated: Int,
      expectedPermanent: Int,
  ) {
    val boundary = substratumBoundary(1, 4)
    val envelope = boundary.envelopeInternal
    val splitX = envelope.minX + envelope.width / 4
    val westBoundary =
        boundary
            .intersection(
                geometryFactory.toGeometry(
                    Envelope(envelope.minX, splitX, envelope.minY, envelope.maxY)
                )
            )
            .toMultiPolygon()
    val eastBoundary = boundary.difference(westBoundary).toMultiPolygon()

    // Plots 10 and 12 cross the substratum boundary; plots 11 and 13 fit within the east
    // substratum. Plot 12 has the highest permanent index, making it a candidate for demotion.
    val stratum =
        stratumModel(
            biomassNumPermanentPlots = 6,
            biomassNumTemporaryPlots = 2,
            plantNumPermanentPlots = 20,
            plantNumTemporaryPlots = 5,
            boundary = boundary,
            substrata =
                listOf(
                    substratumModel(id = 1, boundary = westBoundary),
                    substratumModel(
                        id = 2,
                        boundary = eastBoundary,
                        plots =
                            listOf(
                                monitoringPlotModel(10, permanentIndex = 1),
                                monitoringPlotModel(11, permanentIndex = 2),
                                monitoringPlotModel(13, permanentIndex = 3),
                                monitoringPlotModel(12, permanentIndex = 4),
                            ),
                    ),
                ),
        )

    val permanentPlotIds = listOf(10, 11, 13, 12).map { MonitoringPlotId(it.toLong()) }
    val requestedSubstratumIds = substrataIds(1, 2)
    val allocator =
        StratumPlotAllocator(
            stratum,
            ObservationType.BiomassMeasurements,
            siteOrigin,
            exclusion = null,
            assignedPermanentPlotIds = permanentPlotIds.take(numObserved).toSet(),
        )
    val allocation = allocator.allocate(requestedSubstratumIds)

    assertEquals(8, allocation.numConfigured, "Configured plots")
    assertEquals(
        expectedAllocated,
        allocation.numAllocated,
        "Allocated count should span the whole stratum",
    )
    assertTrue(allocation.isShortfall, "Should be a shortfall")
    assertEquals(
        permanentPlotIds.take(expectedPermanent).toSet(),
        allocation.permanentPlotIds,
        "Should keep the lowest permanent indexes at the reduced capacity",
    )
    assertEquals(
        expectedAllocated - expectedPermanent,
        allocation.temporaryPlotBoundaries.size,
        "Number of temporary plots",
    )
    assertEquals(
        PlaceablePlotCounts(
            numPermanentPlots = expectedPermanent,
            numTemporaryPlots = expectedAllocated - expectedPermanent,
        ),
        allocator.countPlaceable(),
        "Placeable counts match cross-substratum demotion",
    )
  }

  @Test
  fun `keeps an assigned permanent plot permanent instead of using one with a lower index`() {
    val stratum = fullStratum()

    val allocation =
        StratumPlotAllocator(
                stratum,
                ObservationType.Monitoring,
                siteOrigin,
                exclusion = null,
                assignedPermanentPlotIds = setOf(MonitoringPlotId(13)),
            )
            .allocate(substrataIds(1))

    assertEquals(
        setOf(MonitoringPlotId(10), MonitoringPlotId(11), MonitoringPlotId(13)),
        allocation.permanentPlotIds,
        "Assigned plot should displace the highest unassigned one",
    )
  }

  @Test
  fun `exceeds the target permanent-temporary ratio when too many plots are assigned as permanent`() {
    val stratum = fullStratum()

    val allocation =
        StratumPlotAllocator(
                stratum,
                ObservationType.Monitoring,
                siteOrigin,
                exclusion = null,
                assignedPermanentPlotIds = monitoringPlotIds(10, 11, 12, 13),
            )
            .allocate(substrataIds(1))

    assertEquals(4, allocation.permanentPlotIds.size, "All assigned plots stay permanent")
    assertEquals(0, allocation.temporaryPlotBoundaries.size, "No room left for temporary plots")
  }

  @Test
  fun `does not allocate permanent plots with indexes greater than numPermanentPlots`() {
    val stratum =
        stratumModel(
            plantNumPermanentPlots = 1,
            plantNumTemporaryPlots = 7,
            substrata =
                listOf(
                    substratumModel(
                        id = 1,
                        plots =
                            listOf(
                                monitoringPlotModel(10, permanentIndex = 1),
                                // These might be plots from an older version of the stratum when
                                // numPermanentPlots was higher.
                                monitoringPlotModel(11, permanentIndex = 2),
                                monitoringPlotModel(12, permanentIndex = 3),
                                monitoringPlotModel(13, permanentIndex = 4),
                            ),
                        boundary = substratumBoundary(1, 4),
                    )
                ),
        )

    val allocation =
        StratumPlotAllocator(
                stratum,
                ObservationType.Monitoring,
                siteOrigin,
                exclusion = null,
                assignedPermanentPlotIds = emptySet(),
            )
            .allocate(substrataIds(1))

    assertEquals(4, allocation.numAllocated, "Allocated plots")
    assertEquals(setOf(MonitoringPlotId(10)), allocation.permanentPlotIds, "Permanent plots")
    assertEquals(3, allocation.temporaryPlotBoundaries.size, "Temporary plots")
  }

  @Test
  fun `throws exception if the stratum has no room for any plots at all`() {
    val stratum =
        stratumModel(
            plantNumPermanentPlots = 1,
            plantNumTemporaryPlots = 0,
            substrata =
                listOf(
                    substratumModel(
                        id = 1,
                        plots = listOf(monitoringPlotModel(10, isAvailable = false)),
                        boundary = substratumBoundary(1, 1),
                    )
                ),
        )

    val allocator =
        StratumPlotAllocator(
            stratum,
            ObservationType.Monitoring,
            siteOrigin,
            exclusion = null,
            assignedPermanentPlotIds = emptySet(),
        )
    assertThrows<StratumFullException> { allocator.allocate(substrataIds(1)) }
    assertEquals(
        PlaceablePlotCounts(numPermanentPlots = 0, numTemporaryPlots = 0),
        allocator.countPlaceable(),
        "Full stratum has zero placeable plots",
    )
  }

  @Test
  fun `only returns plots in requested substrata`() {
    val stratum =
        stratumModel(
            plantNumPermanentPlots = 6,
            plantNumTemporaryPlots = 2,
            substrata =
                listOf(
                    substratumModel(
                        id = 1,
                        plots =
                            listOf(
                                monitoringPlotModel(10, permanentIndex = 1),
                                monitoringPlotModel(11, permanentIndex = 2),
                            ),
                        boundary = substratumBoundary(1, 2),
                    ),
                    substratumModel(
                        id = 2,
                        plots =
                            listOf(
                                monitoringPlotModel(20, permanentIndex = 3),
                                monitoringPlotModel(21, permanentIndex = 4),
                            ),
                        boundary = substratumBoundary(2, 2),
                    ),
                ),
        )

    val allocation =
        StratumPlotAllocator(
                stratum,
                ObservationType.Monitoring,
                siteOrigin,
                exclusion = null,
                assignedPermanentPlotIds = emptySet(),
            )
            .allocate(substrataIds(1))

    assertEquals(4, allocation.numAllocated, "Allocated count should span the whole stratum")
    assertEquals(
        setOf(MonitoringPlotId(10), MonitoringPlotId(11)),
        allocation.permanentPlotIds,
        "Only plots in the requested substratum should be returned",
    )
  }

  @Test
  fun `countPlaceable simulates missing permanent plots when proposed count increases`() {
    val stratum =
        stratumModel(
            plantNumPermanentPlots = 3,
            plantNumTemporaryPlots = 1,
            substrata =
                listOf(
                    substratumModel(
                        id = 1,
                        plots =
                            listOf(
                                monitoringPlotModel(10, permanentIndex = 1),
                                monitoringPlotModel(11, permanentIndex = null),
                            ),
                        boundary = substratumBoundary(1, 4),
                    )
                ),
        )

    assertEquals(
        PlaceablePlotCounts(numPermanentPlots = 3, numTemporaryPlots = 1),
        StratumPlotAllocator(
                stratum,
                ObservationType.Monitoring,
                siteOrigin,
                exclusion = null,
                assignedPermanentPlotIds = emptySet(),
            )
            .countPlaceable(),
        "Simulates placing missing permanent plots when all requested plots fit",
    )

    val oversized =
        stratum.withPlotCounts(
            mapOf(
                ObservationType.Monitoring to
                    stratum.plantPlotCounts.copy(numPermanentPlots = 6, numTemporaryPlots = 2)
            )
        )
    assertEquals(
        PlaceablePlotCounts(numPermanentPlots = 3, numTemporaryPlots = 1),
        StratumPlotAllocator(
                oversized,
                ObservationType.Monitoring,
                siteOrigin,
                exclusion = null,
                assignedPermanentPlotIds = emptySet(),
            )
            .countPlaceable(),
        "Demotes simulated permanent plots to 75/25 split when stratum cannot fit all requested plots",
    )
  }

  @Test
  fun `countPlaceable uses permanent plot spacing when simulating missing permanent plots`() {
    val sub1 =
        Turtle(siteOrigin)
            .makePolygon {
              startDrawing()
              north(MONITORING_PLOT_SIZE)
              east(MONITORING_PLOT_SIZE * 1.5)
              south(MONITORING_PLOT_SIZE)
              west(MONITORING_PLOT_SIZE * 1.5)
            }
            .toMultiPolygon()
    val sub2Left =
        Turtle(siteOrigin).makePolygon {
          east(MONITORING_PLOT_SIZE * 1.5)
          startDrawing()
          north(MONITORING_PLOT_SIZE)
          east(MONITORING_PLOT_SIZE * 0.5)
          south(MONITORING_PLOT_SIZE)
          west(MONITORING_PLOT_SIZE * 0.5)
        }
    val sub2Right =
        Turtle(siteOrigin).makePolygon {
          east(MONITORING_PLOT_SIZE * 8)
          square(MONITORING_PLOT_SIZE)
        }
    val existingPermanentPlot =
        monitoringPlotModel(
            id = 10,
            boundary = Turtle(siteOrigin).makePolygon { square(MONITORING_PLOT_SIZE) },
            permanentIndex = 1,
        )
    val stratum =
        stratumModel(
            plantNumPermanentPlots = 2,
            plantNumTemporaryPlots = 1,
            substrata =
                listOf(
                    substratumModel(
                        id = 1,
                        plots = listOf(existingPermanentPlot),
                        boundary = sub1,
                    ),
                    substratumModel(
                        id = 2,
                        plots = emptyList(),
                        boundary = sub2Left.union(sub2Right).toMultiPolygon(),
                    ),
                ),
        )

    assertEquals(
        PlaceablePlotCounts(numPermanentPlots = 2, numTemporaryPlots = 0),
        StratumPlotAllocator(
                stratum,
                ObservationType.Monitoring,
                siteOrigin,
                exclusion = null,
                assignedPermanentPlotIds = emptySet(),
            )
            .countPlaceable(),
        "200m permanent plot spacing leaves only the boundary-crossing cell, fitting no temporary plots",
    )
  }

  @Test
  fun `site placeable plot helpers compute per-stratum counts and return empty without a map`() {
    val smallSite =
        existingSite(width = 60, height = 60) {
          stratum(
              baselineNumTemporary = 2,
              biomassNumTemporary = 0,
              plantNumPermanent = 2,
              plantNumTemporary = 1,
          ) {
            substratum {
              plot(x = 0, y = 0, permanentIndex = 1)
              plot(x = 30, y = 0, permanentIndex = 2)
              plot(x = 0, y = 30, permanentIndex = 3)
              plot(x = 30, y = 30, permanentIndex = 4)
            }
          }
        }
    val stratum = smallSite.strata.single()
    val allObserved = stratum.substrata.single().monitoringPlots.map { it.id }.toSet()
    val proposed =
        mapOf(
            stratum.id to
                mapOf(
                    ObservationType.Monitoring to
                        stratum.plantPlotCounts
                            .copy(variance = BigDecimal("25"))
                            .applySetting(
                                ObservationType.Monitoring,
                                PlotSelectionSetting.Custom(
                                    confidenceLevel = ConfidenceLevel.Ninety,
                                    targetMarginOfError = BigDecimal("15"),
                                    variability = BigDecimal("25"),
                                ),
                            )
                )
        )

    assertEquals(
        mapOf(
            stratum.id to
                mapOf(
                    ObservationType.Monitoring to PlaceablePlotCounts(2, 1),
                    ObservationType.BiomassMeasurements to PlaceablePlotCounts(2, 1),
                    ObservationType.BaselineSurvey to PlaceablePlotCounts(0, 3),
                )
        ),
        StratumPlotAllocator.countPlaceablePlots(smallSite),
        "Site placeable counts derive every observation type from Monitoring",
    )
    assertEquals(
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
                            proposed = PlaceablePlotCounts(3, 1),
                        ),
                    ObservationType.BaselineSurvey to
                        PreviewPlaceablePlotCounts(
                            current = PlaceablePlotCounts(0, 3),
                            proposed = PlaceablePlotCounts(0, 4),
                        ),
                )
        ),
        StratumPlotAllocator.countPlaceablePlotsForPreview(smallSite, proposed),
        "Preview uses custom variance for Custom Monitoring placement and derives other types",
    )
    assertEquals(
        PreviewPlaceablePlotCounts(
            current = PlaceablePlotCounts(2, 1),
            proposed = PlaceablePlotCounts(4, 0),
        ),
        StratumPlotAllocator.countPlaceablePlotsForPreview(smallSite, proposed, allObserved)
            .getValue(stratum.id)
            .getValue(ObservationType.Monitoring),
        "Preview helper keeps assigned permanent plots",
    )
    assertEquals(
        emptyMap<Any, Any>(),
        StratumPlotAllocator.countPlaceablePlots(smallSite.copy(gridOrigin = null)),
        "Unmapped site has no placeable counts",
    )
    assertEquals(
        emptyMap<Any, Any>(),
        StratumPlotAllocator.countPlaceablePlotsForPreview(
            smallSite.copy(gridOrigin = null),
            proposed,
        ),
        "Unmapped site has no preview placeable counts",
    )
  }
}
