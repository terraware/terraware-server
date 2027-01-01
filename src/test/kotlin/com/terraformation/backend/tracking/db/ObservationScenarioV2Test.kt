package com.terraformation.backend.tracking.db

import com.terraformation.backend.assertSetEquals
import com.terraformation.backend.db.OrganizationNotFoundException
import com.terraformation.backend.db.ProjectNotFoundException
import com.terraformation.backend.db.tracking.BiomassForestType
import com.terraformation.backend.db.tracking.ObservableCondition
import com.terraformation.backend.db.tracking.ObservationPlotPosition
import com.terraformation.backend.db.tracking.ObservationPlotStatus
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.SoilType
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.mockUser
import com.terraformation.backend.point
import com.terraformation.backend.rectanglePolygon
import com.terraformation.backend.tracking.model.BiomassQuadratModel
import com.terraformation.backend.tracking.model.BiomassQuadratSpeciesModel
import com.terraformation.backend.tracking.model.BiomassSpeciesModel
import com.terraformation.backend.tracking.model.BiomassStatsModel
import com.terraformation.backend.tracking.model.ExistingBiomassDetailsModel
import com.terraformation.backend.tracking.model.ExistingRecordedTreeModel
import com.terraformation.backend.tracking.model.ObservationMonitoringPlotResultsModel
import com.terraformation.backend.tracking.model.ObservationResultsDepth
import com.terraformation.backend.tracking.model.ObservationResultsModel
import com.terraformation.backend.tracking.model.ObservationSiteStatsModel
import com.terraformation.backend.tracking.model.ObservationSpeciesResultsModel
import com.terraformation.backend.tracking.model.ObservationStratumStatsModel
import com.terraformation.backend.tracking.model.ObservationSubstratumStatsModel
import com.terraformation.backend.tracking.model.ObservedPlotCoordinatesModel
import com.terraformation.backend.tracking.model.RecordedPlantModel
import com.terraformation.backend.tracking.model.RecordedSpeciesKey
import com.terraformation.backend.tracking.model.newRecordedPlant
import com.terraformation.backend.util.toPlantsPerHectare
import io.mockk.every
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class ObservationScenarioV2Test : ObservationScenarioTest() {
  override val user = mockUser()

  @BeforeEach
  fun setUp() {
    every { user.canReadOrganization(organizationId) } returns true
  }

  private fun runV2Scenario(
      prefix: String,
      numObservations: Int,
      sizeMeters: Int,
      plantingSiteId: com.terraformation.backend.db.tracking.PlantingSiteId,
  ) {
    importFromCsvFiles(prefix, numObservations, sizeMeters)
    val allResults =
        resultsStoreV2
            .fetchByPlantingSiteId(plantingSiteId, ObservationResultsDepth.Plant)
            .sortedBy { it.observationId }

    assertAll(
        { assertResults(prefix, allResults) },
        {
          assertSiteObservationStats(
              prefix,
              resultsStoreV2.fetchStatsForSite(plantingSiteId).single(),
          )
        },
    )
  }

  @Nested
  inner class FetchByOrganizationId {
    @Test
    fun `results are in descending completed time order`() {
      val completedObservationId1 = insertObservation(completedTime = Instant.ofEpochSecond(1))
      val completedObservationId2 = insertObservation(completedTime = Instant.ofEpochSecond(2))
      val inProgressObservationId = insertObservation(state = ObservationState.InProgress)
      val upcomingObservationId = insertObservation(state = ObservationState.Upcoming)

      val results = resultsStoreV2.fetchByOrganizationId(organizationId)

      assertEquals(
          listOf(
              completedObservationId2,
              completedObservationId1,
              upcomingObservationId,
              inProgressObservationId,
          ),
          results.map { it.observationId },
          "Observation IDs",
      )
    }

    @Test
    fun `respects states`() {
      val completedObservationId1 = insertObservation(completedTime = Instant.ofEpochSecond(1))
      val completedObservationId2 = insertObservation(completedTime = Instant.ofEpochSecond(2))
      val inProgressObservationId = insertObservation(state = ObservationState.InProgress)
      insertObservation(state = ObservationState.Upcoming)

      val results =
          resultsStoreV2.fetchByOrganizationId(
              organizationId,
              states = setOf(ObservationState.Completed, ObservationState.InProgress),
          )

      assertEquals(
          listOf(
              completedObservationId2,
              completedObservationId1,
              inProgressObservationId,
          ),
          results.map { it.observationId },
          "Observation IDs",
      )
    }

    @Test
    fun `respects depth`() {
      insertStratum()
      insertSubstratum()
      insertMonitoringPlot()
      insertObservation(completedTime = Instant.ofEpochSecond(1))
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)

      // Partially completed observation
      insertObservation()
      insertObservationPlot()
      insertMonitoringPlot()
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)
      insertSpecies()
      insertObservedPlotSpeciesTotals(totalLive = 1)
      insertObservedSubstratumSpeciesTotals(totalLive = 1)
      insertObservedStratumSpeciesTotals(totalLive = 1)
      insertObservedSiteSpeciesTotals(totalLive = 1)
      insertObservationBiomassSpecies(
          isInvasive = null,
          isThreatened = null,
          speciesId = inserted.speciesId,
      )
      insertRecordedTree(
          gpsCoordinates = point(1),
          plantOrigin = PlantOrigin.Planted,
          treeGrowthForm = null,
      )

      val plantResults =
          resultsStoreV2.fetchByOrganizationId(
              organizationId,
              depth = ObservationResultsDepth.Plant,
          )
      val plotResults =
          resultsStoreV2.fetchByOrganizationId(organizationId, depth = ObservationResultsDepth.Plot)
      val substratumResults =
          resultsStoreV2.fetchByOrganizationId(
              organizationId,
              depth = ObservationResultsDepth.Substratum,
          )
      val stratumResults =
          resultsStoreV2.fetchByOrganizationId(
              organizationId,
              depth = ObservationResultsDepth.Stratum,
          )
      val siteResults =
          resultsStoreV2.fetchByOrganizationId(organizationId, depth = ObservationResultsDepth.Site)

      assertEquals(
          listOf(
              RecordedPlantModel(
                  certainty = RecordedSpeciesCertainty.Known,
                  gpsCoordinates = point(1),
                  id = inserted.recordedTreeId,
                  speciesId = inserted.speciesId,
                  speciesName = null,
                  status = RecordedPlantStatus.Live,
              )
          ),
          plantResults
              .single { it.observationId == inserted.observationId }
              .strata[0]
              .substrata[0]
              .monitoringPlots
              .single { it.monitoringPlotId == inserted.monitoringPlotId }
              .plants,
          "Plant depth contains plants",
      )

      val expectedPlotResults = plantResults.map { result ->
        result.copy(
            strata =
                result.strata.map { stratum ->
                  stratum.copy(
                      substrata =
                          stratum.substrata.map { substratum ->
                            substratum.copy(
                                monitoringPlots =
                                    substratum.monitoringPlots.map { plot ->
                                      plot.copy(plants = null)
                                    }
                            )
                          }
                  )
                }
        )
      }

      assertEquals(
          expectedPlotResults,
          plotResults,
          "Plot-level results should have nulled-out plot-level plants list",
      )

      val expectedSubstratumResults = expectedPlotResults.map { result ->
        result.copy(
            strata =
                result.strata.map { stratum ->
                  stratum.copy(
                      substrata =
                          stratum.substrata.map { substratum ->
                            substratum.copy(monitoringPlots = emptyList())
                          }
                  )
                }
        )
      }

      assertEquals(
          expectedSubstratumResults,
          substratumResults,
          "Substratum-level results should have empty plot lists",
      )

      val expectedStratumResults = expectedSubstratumResults.map { result ->
        result.copy(
            strata =
                result.strata.map { stratum ->
                  stratum.copy(substrata = emptyList())
                }
        )
      }

      assertEquals(
          expectedStratumResults,
          stratumResults,
          "Stratum-level results should have empty substratum lists",
      )

      val expectedSiteResults = expectedStratumResults.map { result ->
        result.copy(strata = emptyList())
      }

      assertEquals(
          expectedSiteResults,
          siteResults,
          "Site-level results should have empty stratum lists",
      )
    }

    @Test
    fun `throws exception if no permission to read organization`() {
      every { user.canReadOrganization(organizationId) } returns false

      assertThrows<OrganizationNotFoundException> {
        resultsStoreV2.fetchByOrganizationId(organizationId)
      }
    }
  }

  @Nested
  inner class FetchByPlantingSiteId {
    @Test
    fun `limit of 1 returns most recently completed observation`() {
      insertObservation(completedTime = Instant.ofEpochSecond(1))
      val mostRecentlyCompletedObservationId =
          insertObservation(completedTime = Instant.ofEpochSecond(3))
      insertObservation(completedTime = Instant.ofEpochSecond(2))

      val results = resultsStoreV2.fetchByPlantingSiteId(plantingSiteId, limit = 1)

      assertEquals(
          listOf(mostRecentlyCompletedObservationId),
          results.map { it.observationId },
          "Observation IDs",
      )
    }

    @Test
    fun `associates monitoring plots with the substrata they were in at the time of the observation`() {
      insertStratum()
      val substratumId1 = insertSubstratum()
      val plotId = insertMonitoringPlot()
      insertObservation(completedTime = Instant.ofEpochSecond(1))
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)

      insertPlantingSiteHistory()
      insertStratum()
      val substratumId2 = insertSubstratum()
      monitoringPlotsDao.update(
          monitoringPlotsDao.fetchOneById(plotId)!!.copy(substratumId = substratumId2)
      )
      insertMonitoringPlotHistory()

      insertObservation(completedTime = Instant.ofEpochSecond(2))
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)

      val results = resultsStoreV2.fetchByPlantingSiteId(plantingSiteId)

      assertEquals(
          listOf(substratumId2),
          results[0].strata.flatMap { stratum ->
            stratum.substrata
                .filter { substratum ->
                  substratum.monitoringPlots.any { it.monitoringPlotId == plotId }
                }
                .map { it.substratumId }
          },
          "Substratum of monitoring plot in second observation",
      )
      assertEquals(
          listOf(substratumId1),
          results[1].strata.flatMap { stratum ->
            stratum.substrata
                .filter { substratum ->
                  substratum.monitoringPlots.any { it.monitoringPlotId == plotId }
                }
                .map { it.substratumId }
          },
          "Substratum of monitoring plot in first observation",
      )
    }

    @Test
    fun `includes monitoring plots in substrata that have subsequently been deleted`() {
      insertStratum()
      val substratumId = insertSubstratum()
      val plotId = insertMonitoringPlot()
      insertObservation(completedTime = Instant.EPOCH)
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)

      substrataDao.deleteById(substratumId)

      val results = resultsStoreV2.fetchByPlantingSiteId(plantingSiteId)

      assertNotEquals(
          emptyList<ObservationResultsModel>(),
          results,
          "Should have returned observation result",
      )
      assertEquals(
          listOf(plotId),
          results[0].strata.flatMap { stratum ->
            stratum.substrata.flatMap { substratum ->
              substratum.monitoringPlots.map { it.monitoringPlotId }
            }
          },
          "Monitoring plot IDs in observation",
      )
    }

    @Test
    fun `reports historical substratum names for plots whose substratum was deleted`() {
      insertStratum(name = "S1")
      val substratumId = insertSubstratum(fullName = "S1-Sub1", name = "Sub1")
      insertMonitoringPlot()
      insertObservation(completedTime = Instant.EPOCH)
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)

      substrataDao.deleteById(substratumId)

      val plot =
          resultsStoreV2
              .fetchByPlantingSiteId(plantingSiteId)[0]
              .strata
              .flatMap { stratum -> stratum.substrata.flatMap { it.monitoringPlots } }
              .single()

      assertEquals("S1", plot.stratumName, "Stratum name")
      assertNull(plot.substratumId, "Substratum ID")
      assertEquals("Sub1", plot.substratumName, "Substratum name")
    }

    @Test
    fun `reports plots recorded against an earlier version of the site map`() {
      insertStratum(name = "S1")
      val substratumId = insertSubstratum(fullName = "S1-Sub1", name = "Sub1")
      val plotId = insertMonitoringPlot()
      val earlierPlotHistoryId = inserted.monitoringPlotHistoryId

      insertPlantingSiteHistory()
      insertStratumHistory()
      insertSubstratumHistory(fullName = "S1-Renamed", name = "Renamed")
      insertMonitoringPlotHistory()
      val observationId = insertObservation(completedTime = Instant.ofEpochSecond(1))
      insertObservationPlot(
          completedBy = user.userId,
          monitoringPlotHistoryId = earlierPlotHistoryId,
      )

      val substratum = resultsStoreV2.fetchOneById(observationId).strata.single().substrata.single()
      val plot = substratum.monitoringPlots.single()

      assertEquals("Renamed", substratum.name, "Substratum name in the observation's map")
      assertEquals(plotId, plot.monitoringPlotId, "Plot ID")
      assertEquals(substratumId, plot.substratumId, "Substratum ID when plot was observed")
      assertEquals("Sub1", plot.substratumName, "Substratum name when plot was observed")
    }

    @Test
    fun `includes monitoring plots in strata that have subsequently been deleted`() {
      val stratumId = insertStratum()
      insertSubstratum()
      val plotId = insertMonitoringPlot()
      insertObservation(completedTime = Instant.EPOCH)
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)

      strataDao.deleteById(stratumId)

      val results = resultsStoreV2.fetchByPlantingSiteId(plantingSiteId)

      assertNotEquals(
          emptyList<ObservationResultsModel>(),
          results,
          "Should have returned observation result",
      )
      assertEquals(
          listOf(plotId),
          results[0].strata.flatMap { stratum ->
            stratum.substrata.flatMap { substratum ->
              substratum.monitoringPlots.map { it.monitoringPlotId }
            }
          },
          "Monitoring plot IDs in observation",
      )
    }

    @Test
    fun `returns observed coordinates in counterclockwise position order`() {
      insertStratum()
      insertSubstratum()
      insertMonitoringPlot()
      insertObservation(completedTime = Instant.EPOCH)
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)

      val northwest = point(1)
      val northeast = point(2)
      val southwest = point(3)

      val id1 =
          insertObservedCoordinates(
              position = ObservationPlotPosition.NorthwestCorner,
              gpsCoordinates = northwest,
          )
      val id2 =
          insertObservedCoordinates(
              position = ObservationPlotPosition.SouthwestCorner,
              gpsCoordinates = southwest,
          )
      val id3 =
          insertObservedCoordinates(
              position = ObservationPlotPosition.NortheastCorner,
              gpsCoordinates = northeast,
          )

      val results = resultsStoreV2.fetchByPlantingSiteId(plantingSiteId)

      val actualCoordinates = results[0].strata[0].substrata[0].monitoringPlots[0].coordinates

      assertEquals(
          listOf(
              ObservedPlotCoordinatesModel(id2, southwest, ObservationPlotPosition.SouthwestCorner),
              ObservedPlotCoordinatesModel(id3, northeast, ObservationPlotPosition.NortheastCorner),
              ObservedPlotCoordinatesModel(id1, northwest, ObservationPlotPosition.NorthwestCorner),
          ),
          actualCoordinates,
      )
    }

    @Test
    fun `returns stratum and substratum names even for strata that have subsequently been deleted`() {
      insertObservation(completedTime = Instant.EPOCH)
      insertStratum(name = "Stratum 1")
      insertSubstratum(name = "Substratum 1")
      insertMonitoringPlot()
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)
      insertObservationPlotCondition(condition = ObservableCondition.AnimalDamage)
      val stratumId2 = insertStratum(name = "Stratum 2")
      insertSubstratum(name = "Substratum 2")
      insertMonitoringPlot()
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)
      insertObservationPlotCondition(condition = ObservableCondition.Pests)

      strataDao.deleteById(stratumId2)

      val results = resultsStoreV2.fetchByPlantingSiteId(plantingSiteId)

      val stratum1Result =
          results[0].strata.single { stratum ->
            stratum.substrata.any { substratum ->
              substratum.monitoringPlots.any { ObservableCondition.AnimalDamage in it.conditions }
            }
          }
      val stratum2Result =
          results[0].strata.single { stratum ->
            stratum.substrata.any { substratum ->
              substratum.monitoringPlots.any { ObservableCondition.Pests in it.conditions }
            }
          }

      assertEquals("Stratum 1", stratum1Result.name)
      assertEquals("Stratum 2", stratum2Result.name)
      assertNull(stratum2Result.stratumId, "ID of deleted stratum")
      assertEquals(
          listOf("Substratum 1"),
          stratum1Result.substrata.map { it.name },
          "Names of all substrata in stratum 1",
      )
      assertEquals(
          listOf("Substratum 2"),
          stratum2Result.substrata.map { it.name },
          "Names of all substrata in stratum 2",
      )
    }

    @Test
    fun `returns plot information`() {
      insertMonitoringPlot(isAdHoc = true)
      val adHocObservationId = insertObservation(completedTime = Instant.EPOCH, isAdHoc = true)
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)

      insertStratum()
      insertSubstratum()
      insertMonitoringPlot()
      insertObservation(completedTime = Instant.EPOCH)
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)
      insertObservationPlotCondition(condition = ObservableCondition.AnimalDamage)
      insertObservationPlotCondition(condition = ObservableCondition.Fungus)
      insertObservationPlotCondition(condition = ObservableCondition.UnfavorableWeather)

      val results = resultsStoreV2.fetchByPlantingSiteId(plantingSiteId)
      assertNull(results.find { it.observationId == adHocObservationId }, "No ad-hoc observation")

      val observationResults = results.first()
      assertEquals(inserted.observationId, observationResults.observationId, "Observation ID")
      assertFalse(observationResults.isAdHoc, "Observation Is Ad Hoc")
      assertNull(observationResults.survivalRate, "Observation survival rate with no plants")

      val plotResults = observationResults.strata.first().substrata.first().monitoringPlots.first()
      assertEquals(inserted.monitoringPlotId, plotResults.monitoringPlotId, "Plot ID")
      assertFalse(plotResults.isAdHoc, "Plot Is Ad Hoc")
      assertEquals(2L, plotResults.monitoringPlotNumber, "Plot number")
      assertSetEquals(
          setOf(
              ObservableCondition.AnimalDamage,
              ObservableCondition.Fungus,
              ObservableCondition.UnfavorableWeather,
          ),
          plotResults.conditions,
          "Plot conditions",
      )
    }

    @Test
    fun `returns plot overlaps in both directions`() {
      insertStratum()
      insertSubstratum()
      insertObservation(completedTime = Instant.EPOCH)
      val oldPlotId1 = insertMonitoringPlot()
      val oldPlotId2 = insertMonitoringPlot()
      val currentPlotId = insertMonitoringPlot()
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)
      val newPlotId1 = insertMonitoringPlot()
      val newPlotId2 = insertMonitoringPlot()

      insertMonitoringPlotOverlap(monitoringPlotId = currentPlotId, overlapsPlotId = oldPlotId1)
      insertMonitoringPlotOverlap(monitoringPlotId = currentPlotId, overlapsPlotId = oldPlotId2)
      insertMonitoringPlotOverlap(monitoringPlotId = newPlotId1, overlapsPlotId = currentPlotId)
      insertMonitoringPlotOverlap(monitoringPlotId = newPlotId2, overlapsPlotId = currentPlotId)

      val results = resultsStoreV2.fetchByPlantingSiteId(plantingSiteId)
      val plotResults = results[0].strata[0].substrata[0].monitoringPlots[0]

      assertSetEquals(
          setOf(oldPlotId1, oldPlotId2),
          plotResults.overlapsWithPlotIds,
          "Overlaps with",
      )
      assertSetEquals(
          setOf(newPlotId1, newPlotId2),
          plotResults.overlappedByPlotIds,
          "Overlapped by",
      )
    }

    @Test
    fun `throws exception if no permission to read planting site`() {
      every { user.canReadPlantingSite(plantingSiteId) } returns false

      assertThrows<PlantingSiteNotFoundException> {
        resultsStoreV2.fetchByPlantingSiteId(plantingSiteId)
      }
    }

    @Test
    fun `reads survival rate and planting density from results tables`() {
      val speciesId = insertSpecies()
      insertStratum()
      insertSubstratum()
      insertMonitoringPlot()
      val observationId = insertObservation()
      insertObservationRequestedSubstratum()
      insertObservationPlot(claimedBy = user.userId, isPermanent = true)
      insertPlotT0Density(
          plotDensity = BigDecimal.valueOf(10).toPlantsPerHectare(),
          speciesId = speciesId,
      )

      observationStore.completePlot(
          observationId,
          inserted.monitoringPlotId,
          emptySet(),
          null,
          Instant.EPOCH,
          listOf(
              newRecordedPlant(
                  certainty = RecordedSpeciesCertainty.Known,
                  gpsCoordinates = point(1),
                  speciesId = speciesId,
                  status = RecordedPlantStatus.Live,
                  treeNumber = 1,
              ),
              newRecordedPlant(
                  certainty = RecordedSpeciesCertainty.Other,
                  gpsCoordinates = point(2, 3),
                  speciesName = " Wild ",
                  status = RecordedPlantStatus.Existing,
                  treeNumber = 2,
              ),
              newRecordedPlant(
                  certainty = RecordedSpeciesCertainty.Unknown,
                  gpsCoordinates = point(4, 5),
                  status = RecordedPlantStatus.Dead,
                  treeNumber = 3,
              ),
          ),
      )
      insertObservation(
          completedTime = Instant.ofEpochSecond(1),
          observationType = ObservationType.BiomassMeasurements,
      )
      insertObservationPlot(completedTime = Instant.ofEpochSecond(1), isPermanent = false)
      observationResultsRecalculator.recalculateAllSites()

      val results = resultsStoreV2.fetchOneById(observationId, ObservationResultsDepth.Plant)
      val stratumResults = results.strata[0]
      val substratumResults = stratumResults.substrata[0]
      val plotResults = substratumResults.monitoringPlots[0]

      val ids = dslContext.fetch(RECORDED_TREES).sortedBy { it.treeNumber }.map { it.id!! }
      assertEquals(
          listOf(
              RecordedPlantModel(
                  RecordedSpeciesCertainty.Known,
                  point(1),
                  ids[0],
                  speciesId,
                  null,
                  RecordedPlantStatus.Live,
              ),
              RecordedPlantModel(
                  RecordedSpeciesCertainty.Other,
                  point(2, 3),
                  ids[1],
                  null,
                  " Wild ",
                  RecordedPlantStatus.Existing,
              ),
              RecordedPlantModel(
                  RecordedSpeciesCertainty.Unknown,
                  point(4, 5),
                  ids[2],
                  null,
                  null,
                  RecordedPlantStatus.Dead,
              ),
          ),
          plotResults.plants,
          "Recorded plants in submission order",
      )

      // 1 live / 10 T0 = 10%
      assertEquals(10, plotResults.survivalRate, "Plot survival rate")
      assertEquals(10, substratumResults.survivalRate, "Substratum survival rate")
      assertEquals(10, stratumResults.survivalRate, "Stratum survival rate")
      assertEquals(10, results.survivalRate, "Site survival rate")

      // 1 permanent live / 0.09 ha = 11 plants/ha (rounded from 11.11)
      assertEquals(11, plotResults.plantingDensity, "Plot planting density")
      assertEquals(11, substratumResults.plantingDensity, "Substratum planting density")
      assertEquals(11, stratumResults.plantingDensity, "Stratum planting density")
      assertEquals(11, results.plantingDensity, "Site planting density")
    }

    @Test
    fun `reads planting density std dev from results tables when multiple plots are present`() {
      val speciesId = insertSpecies()
      insertStratum()
      insertSubstratum()
      val plot1Id = insertMonitoringPlot()
      insertPlotT0Density(
          plotDensity = BigDecimal.valueOf(10).toPlantsPerHectare(),
          speciesId = speciesId,
      )
      val plot2Id = insertMonitoringPlot()
      insertPlotT0Density(
          plotDensity = BigDecimal.valueOf(10).toPlantsPerHectare(),
          speciesId = speciesId,
      )

      val observationId = insertObservation()
      insertObservationRequestedSubstratum()
      insertObservationPlot(
          claimedBy = user.userId,
          isPermanent = true,
          monitoringPlotId = plot1Id,
      )
      insertObservationPlot(
          claimedBy = user.userId,
          isPermanent = true,
          monitoringPlotId = plot2Id,
      )

      // Plot 1: 1 live plant → density = 1/0.09 ≈ 11
      observationStore.completePlot(
          observationId,
          plot1Id,
          emptySet(),
          null,
          Instant.EPOCH,
          listOf(
              newRecordedPlant(
                  certainty = RecordedSpeciesCertainty.Known,
                  gpsCoordinates = point(1),
                  speciesId = speciesId,
                  status = RecordedPlantStatus.Live,
                  treeNumber = 1,
              )
          ),
      )
      observationResultsRecalculator.recalculateAllSites()

      // Plot 2: 3 live plants → density = 3/0.09 ≈ 33
      observationStore.completePlot(
          observationId,
          plot2Id,
          emptySet(),
          null,
          Instant.EPOCH,
          List(3) { index ->
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Known,
                gpsCoordinates = point(1),
                speciesId = speciesId,
                status = RecordedPlantStatus.Live,
                treeNumber = index + 1,
            )
          },
      )
      observationResultsRecalculator.recalculateAllSites()

      val results = resultsStoreV2.fetchOneById(observationId)
      val substratumResults = results.strata[0].substrata[0]

      // avg(11, 33) = 22
      assertEquals(22, substratumResults.plantingDensity, "Substratum planting density")
      assertNotNull(substratumResults.plantingDensityStdDev, "Substratum planting density std dev")
      assertNotNull(results.strata[0].plantingDensityStdDev, "Stratum planting density std dev")
      assertNotNull(results.plantingDensityStdDev, "Site planting density std dev")

      // survival rate std dev is also populated for multi-plot observations
      assertNotNull(substratumResults.survivalRateStdDev, "Substratum survival rate std dev")
      assertNotNull(results.strata[0].survivalRateStdDev, "Stratum survival rate std dev")
      assertNotNull(results.survivalRateStdDev, "Site survival rate std dev")
    }
  }

  @Nested
  inner class Pending {
    @Test
    fun `results at every level are pending until they are recalculated`() {
      insertStratum()
      insertSubstratum()
      val plotId = insertMonitoringPlot(permanentIndex = 1)
      val observationId = insertObservation()
      insertObservationRequestedSubstratum()
      insertObservationPlot(claimedBy = user.userId, isPermanent = true)

      observationStore.completePlot(
          observationId,
          plotId,
          emptySet(),
          null,
          Instant.EPOCH,
          emptyList(),
      )

      fun pendingFlags(): Map<String, Boolean> {
        val results = resultsStoreV2.fetchOneById(observationId)
        val stratum = results.strata.single()
        val substratum = stratum.substrata.single()
        return mapOf(
            "site" to results.pending,
            "stratum" to stratum.pending,
            "substratum" to substratum.pending,
            "plot" to substratum.monitoringPlots.single().pending,
        )
      }

      assertEquals(
          mapOf("site" to true, "stratum" to true, "substratum" to true, "plot" to true),
          pendingFlags(),
          "Before recalculation",
      )

      observationResultsRecalculator.recalculateAllSites()

      assertEquals(
          mapOf("site" to false, "stratum" to false, "substratum" to false, "plot" to false),
          pendingFlags(),
          "After recalculation",
      )
    }
  }

  @Nested
  inner class FetchOneById {
    @Test
    fun `returns observation results by ID`() {
      insertStratum()
      insertSubstratum()
      val plotId = insertMonitoringPlot()
      val observationId = insertObservation(completedTime = Instant.EPOCH)
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)

      val results = resultsStoreV2.fetchOneById(observationId)

      assertEquals(observationId, results.observationId, "Observation ID")
      assertEquals(
          listOf(plotId),
          results.strata
              .flatMap { it.substrata }
              .flatMap { it.monitoringPlots }
              .map { it.monitoringPlotId },
          "Monitoring plot IDs",
      )
    }

    @Test
    fun `uses site structure based on map at time of observation`() {
      val speciesId = insertSpecies()
      val originalStratumId = insertStratum(name = "Original Stratum")
      val originalSubstratumId = insertSubstratum(name = "Original Substratum")
      val plotId = insertMonitoringPlot()
      val observationId = insertObservation()
      insertObservationRequestedSubstratum()
      insertObservationPlot(claimedBy = user.userId, isPermanent = true)

      observationStore.completePlot(
          observationId,
          plotId,
          emptySet(),
          null,
          Instant.EPOCH,
          listOf(
              newRecordedPlant(
                  certainty = RecordedSpeciesCertainty.Known,
                  gpsCoordinates = point(1),
                  speciesId = speciesId,
                  status = RecordedPlantStatus.Live,
                  treeNumber = 1,
              )
          ),
      )

      // Now there's a map edit and the plot is in a different stratum/substratum.
      insertPlantingSiteHistory()
      val newStratumId = insertStratum(name = "New Stratum")
      val newSubstratumId = insertSubstratum(name = "New Substratum")
      monitoringPlotsDao.update(
          monitoringPlotsDao.fetchOneById(plotId)!!.copy(substratumId = newSubstratumId)
      )

      val results = resultsStoreV2.fetchOneById(observationId)
      val stratum = results.strata.single()
      val substratum = stratum.substrata.single()
      val plot = substratum.monitoringPlots.single()

      assertEquals(originalStratumId, stratum.stratumId, "Stratum ID at time of observation")
      assertEquals(
          originalSubstratumId,
          substratum.substratumId,
          "Substratum ID at time of observation",
      )
      assertEquals("Original Stratum", stratum.name, "Stratum name at time of observation")
      assertEquals("Original Substratum", substratum.name, "Substratum name at time of observation")
      assertEquals(newStratumId, plot.currentStratumId, "Current stratum ID")
      assertEquals(newSubstratumId, plot.currentSubstratumId, "Current substratum ID")
    }

    @Suppress("DEPRECATION")
    @Test
    fun `lists individual plants separately from corrected and merged totals`() {
      val speciesId = insertSpecies()
      val totalsOnlySpeciesId = insertSpecies()
      insertStratum()
      insertSubstratum()
      val plotId = insertMonitoringPlot()
      val observationId = insertObservation()
      insertObservationRequestedSubstratum()
      insertObservationPlot(claimedBy = user.userId)
      val emptyPlotId = insertMonitoringPlot()
      insertObservationPlot(claimedBy = user.userId)

      val plants =
          List(10) { index ->
            newRecordedPlant(
                certainty = RecordedSpeciesCertainty.Other,
                gpsCoordinates = point(1),
                speciesName = "Wild",
                status = RecordedPlantStatus.Live,
                treeNumber = index + 1,
            )
          }
      mapOf(plotId to plants, emptyPlotId to emptyList()).forEach { (id, plotPlants) ->
        observationStore.completePlot(
            observationId,
            id,
            emptySet(),
            null,
            Instant.EPOCH,
            plotPlants,
        )
      }
      observationStore.updateMonitoringSpecies(
          observationId,
          plotId,
          RecordedSpeciesCertainty.Other,
          null,
          "Wild",
      ) {
        it.copy(totalLive = 8)
      }
      observationStore.updateMonitoringSpecies(
          observationId,
          plotId,
          RecordedSpeciesCertainty.Known,
          totalsOnlySpeciesId,
          null,
      ) {
        it.copy(totalLive = 3)
      }

      val treeIds = dslContext.fetch(RECORDED_TREES).sortedBy { it.treeNumber }.map { it.id!! }

      fun assertPlantsAndTotals(species: RecordedSpeciesKey, message: String) {
        observationResultsRecalculator.recalculateAllSites()

        val results = resultsStoreV2.fetchOneById(observationId, ObservationResultsDepth.Plant)
        val plots = results.strata.single().substrata.single().monitoringPlots
        val expectedPlants = treeIds.map { treeId ->
          RecordedPlantModel(
              certainty = species.certainty,
              gpsCoordinates = point(1),
              id = treeId,
              speciesId = species.id,
              speciesName = species.name,
              status = RecordedPlantStatus.Live,
          )
        }
        val expectedTotals = mapOf(species.id to 8, totalsOnlySpeciesId to 3)

        assertEquals(
            mapOf(plotId to expectedPlants, emptyPlotId to emptyList()),
            plots.associate { it.monitoringPlotId to it.plants },
            "Plants $message",
        )
        assertEquals(
            expectedTotals,
            plots
                .single { it.monitoringPlotId == plotId }
                .species
                .associate { it.speciesId to it.totalLive },
            "Plot totals $message",
        )
        assertEquals(
            expectedTotals,
            results.species.associate { it.speciesId to it.totalLive },
            "Site totals $message",
        )
      }

      assertPlantsAndTotals(
          RecordedSpeciesKey(RecordedSpeciesCertainty.Other, null, "Wild"),
          "after correction",
      )

      observationStore.mergeOtherSpeciesForMonitoring(
          observationId,
          plantingSiteId,
          "Wild",
          speciesId,
      )

      assertPlantsAndTotals(
          RecordedSpeciesKey(RecordedSpeciesCertainty.Known, speciesId, null),
          "after merge",
      )
    }

    @Test
    fun `returns one entry for an unobserved species with both permanent and temporary t0 densities`() {
      every { user.canReadPlantingSite(any()) } returns true

      scenario {
        siteCreated(survivalRateIncludesTempPlots = true) {
          stratum(1) {
            substratum(1) {
              plot(1)
              plot(2, permanentIndex = null)
            }
          }
        }

        t0DensitySet {
          plot(1) {
            species(0, density = 10)
            species(1, density = 20)
          }
          stratum(1) {
            species(0, density = 10)
            species(1, density = 30)
          }
        }

        val completedTime = clock.instant
        observation(1) {
          plot(1) { species(0, live = 5) }
          plot(2, isPermanent = false) { species(0, live = 5) }
        }

        insertObservation(
            completedTime = completedTime,
            observationType = ObservationType.BiomassMeasurements,
        )
        insertObservationPlot(
            completedTime = completedTime,
            isPermanent = false,
            monitoringPlotId = monitoringPlotIds[1L]!!,
        )

        val unobservedSpeciesId = speciesIds[1]!!
        val expectedT0Density = BigDecimal(20 + 30).toPlantsPerHectare()
        val results = resultsStoreV2.fetchOneById(observationIds[1]!!)
        val stratum = results.strata.single()
        val substratum = stratum.substrata.single()

        listOf(
                "Site" to results.species,
                "Stratum" to stratum.species,
                "Substratum" to substratum.species,
            )
            .forEach { (level, species) ->
              val entries = species.filter { it.speciesId == unobservedSpeciesId }
              assertEquals(1, entries.size, "$level entries for unobserved species")
              assertEquals(
                  expectedT0Density.setScale(2, RoundingMode.HALF_UP),
                  entries.single().t0Density?.setScale(2, RoundingMode.HALF_UP),
                  "$level t0 density for unobserved species",
              )
            }
      }
    }

    @Test
    fun `returns temporary t0 density for species another plot observed but this plot did not`() {
      every { user.canReadPlantingSite(any()) } returns true

      scenario {
        siteCreated(survivalRateIncludesTempPlots = true) {
          stratum(1) {
            substratum(1) {
              plot(1, permanentIndex = null)
              plot(2, permanentIndex = null)
            }
          }
        }

        t0DensitySet {
          stratum(1) {
            species(0, density = 10)
            species(1, density = 20)
          }
        }

        observation(1) {
          plot(1, isPermanent = false) {
            species(0, live = 5)
            species(1, live = 5)
          }
          plot(2, isPermanent = false) { species(0, live = 5) }
        }

        val unobservedSpeciesId = speciesIds[1]!!
        val results = resultsStoreV2.fetchOneById(observationIds[1]!!)
        val plot2 =
            results.strata.single().substrata.single().monitoringPlots.single {
              it.monitoringPlotNumber == 2L
            }

        val entry = plot2.species.single { it.speciesId == unobservedSpeciesId }
        assertEquals(0, entry.totalLive, "Live plants of unobserved species")
        assertEquals(0, entry.survivalRate, "Survival rate of unobserved species")
        assertEquals(
            BigDecimal(20).toPlantsPerHectare().setScale(2, RoundingMode.HALF_UP),
            entry.t0Density?.setScale(2, RoundingMode.HALF_UP),
            "t0 density of unobserved species",
        )
      }
    }

    @Test
    fun `throws exception if no permission to read observation`() {
      val observationId = insertObservation(completedTime = Instant.EPOCH)
      every { user.canReadObservation(observationId) } returns false

      assertThrows<ObservationNotFoundException> { resultsStoreV2.fetchOneById(observationId) }
    }

    @Test
    fun `counts plots with a t0 density of zero toward survival rates`() {
      assertSurvivalRatesWithT0Densities(
          plot1T0Density = 0,
          plot2T0Density = 10,
          expectedPlotRates = listOf(0, 100),
          expectedRate = 200,
      )
    }

    @Test
    fun `survival rate is zero if every t0 density is zero`() {
      assertSurvivalRatesWithT0Densities(
          plot1T0Density = 0,
          plot2T0Density = 0,
          expectedPlotRates = listOf(0, 0),
          expectedRate = 0,
      )
    }

    private fun assertSurvivalRatesWithT0Densities(
        plot1T0Density: Int,
        plot2T0Density: Int,
        expectedPlotRates: List<Int>,
        expectedRate: Int,
    ) {
      every { user.canReadPlantingSite(any()) } returns true

      scenario {
        siteCreated {
          stratum(1) {
            substratum(1) {
              plot(1)
              plot(2)
            }
          }
        }

        t0DensitySet {
          plot(1) { species(0, density = plot1T0Density) }
          plot(2) { species(0, density = plot2T0Density) }
        }

        observation(1) {
          plot(1) { species(0, live = 10) }
          plot(2) { species(0, live = 10) }
        }

        val results = resultsStoreV2.fetchOneById(observationIds[1]!!)
        val stratum = results.strata.single()
        val substratum = stratum.substrata.single()

        assertEquals(
            mapOf(
                "Plots" to expectedPlotRates,
                "Substratum" to expectedRate,
                "Stratum" to expectedRate,
                "Site" to expectedRate,
            ),
            mapOf(
                "Plots" to
                    substratum.monitoringPlots
                        .sortedBy { it.monitoringPlotNumber }
                        .map { it.survivalRate },
                "Substratum" to substratum.survivalRate,
                "Stratum" to stratum.survivalRate,
                "Site" to results.survivalRate,
            ),
        )
      }
    }
  }

  @Nested
  inner class AdHocResults {
    @Test
    fun `includes substratum at time of observation and current substratum`() {
      val stratumId = insertStratum(name = "S1")
      val substratumId1 = insertSubstratum(fullName = "S1-Sub1", name = "Sub1")
      val plotId = insertMonitoringPlot(isAdHoc = true)
      val observationId = insertObservation(completedTime = Instant.EPOCH, isAdHoc = true)
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)

      // A later map edit moves the plot to another substratum.
      val substratumId2 = insertSubstratum(fullName = "S1-Sub2", name = "Sub2")
      dslContext
          .update(MONITORING_PLOTS)
          .set(MONITORING_PLOTS.SUBSTRATUM_ID, substratumId2)
          .where(MONITORING_PLOTS.ID.eq(plotId))
          .execute()

      val plot = resultsStoreV2.fetchOneById(observationId).adHocPlot!!

      assertEquals(substratumId1, plot.substratumId, "Substratum ID")
      assertEquals("Sub1", plot.substratumName, "Substratum name")
      assertEquals(stratumId, plot.stratumId, "Stratum ID")
      assertEquals("S1", plot.stratumName, "Stratum name")
      assertEquals(substratumId2, plot.currentSubstratumId, "Current substratum ID")
      assertEquals(stratumId, plot.currentStratumId, "Current stratum ID")
    }

    @Test
    fun `fetches ad-hoc plot details at every depth`() {
      insertMonitoringPlot(isAdHoc = true)
      val observationId = insertObservation(completedTime = Instant.EPOCH, isAdHoc = true)
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)
      insertObservationPlotCondition(condition = ObservableCondition.AnimalDamage)
      val speciesId = insertSpecies()
      insertObservedPlotSpeciesTotals(totalLive = 1)
      insertObservationBiomassSpecies(
          isInvasive = null,
          isThreatened = null,
          speciesId = speciesId,
      )
      val treeIdsInSubmissionOrder =
          listOf(2, 1)
              .map { treeNumber ->
                insertRecordedTree(
                    gpsCoordinates = point(1),
                    plantOrigin = PlantOrigin.Planted,
                    treeGrowthForm = null,
                    treeNumber = treeNumber,
                )
              }
              .reversed()

      val expected = expectedAdHocResults()
      val expectedPlot =
          expected.adHocPlot!!.copy(
              conditions = setOf(ObservableCondition.AnimalDamage),
              species =
                  listOf(
                      ObservationSpeciesResultsModel(
                          certainty = RecordedSpeciesCertainty.Known,
                          latestLive = 1,
                          permanentLive = 0,
                          speciesId = speciesId,
                          speciesName = null,
                          survivalRate = null,
                          t0Density = null,
                          totalDead = 0,
                          totalExisting = 0,
                          totalLive = 1,
                          totalPlants = 1,
                      )
                  ),
              totalPlants = 1,
              totalSpecies = 1,
          )
      val expectedPlants = treeIdsInSubmissionOrder.map { treeId ->
        RecordedPlantModel(
            certainty = RecordedSpeciesCertainty.Known,
            gpsCoordinates = point(1),
            id = treeId,
            speciesId = speciesId,
            speciesName = null,
            status = RecordedPlantStatus.Live,
        )
      }

      ObservationResultsDepth.entries.forEach { depth ->
        assertEquals(
            expected.copy(
                adHocPlot =
                    expectedPlot.copy(
                        plants =
                            if (depth == ObservationResultsDepth.Plant) expectedPlants else null
                    )
            ),
            resultsStoreV2.fetchOneById(observationId, depth),
            "$depth depth",
        )
      }
    }

    @Test
    fun `ad-hoc plot results ignore stratum temporary plot t0 densities`() {
      insertPlantingSite(survivalRateIncludesTempPlots = true)
      insertStratum()
      insertSubstratum()
      insertMonitoringPlot(isAdHoc = true)
      val observationId = insertObservation(completedTime = Instant.EPOCH, isAdHoc = true)
      insertObservationPlot(claimedBy = user.userId, completedBy = user.userId)
      val speciesId = insertSpecies()
      insertObservedPlotSpeciesTotals(totalLive = 1)
      insertStratumT0TempDensity(speciesId = speciesId)
      val unobservedSpeciesId = insertSpecies()
      insertStratumT0TempDensity(speciesId = unobservedSpeciesId)

      assertEquals(
          listOf(
              ObservationSpeciesResultsModel(
                  certainty = RecordedSpeciesCertainty.Known,
                  latestLive = 1,
                  permanentLive = 0,
                  speciesId = speciesId,
                  speciesName = null,
                  survivalRate = null,
                  t0Density = null,
                  totalDead = 0,
                  totalExisting = 0,
                  totalLive = 1,
                  totalPlants = 1,
              )
          ),
          resultsStoreV2.fetchOneById(observationId).adHocPlot!!.species,
      )
    }

    @Test
    fun `fetches only ad-hoc results for the requested site or organization`() {
      insertMonitoringPlot(isAdHoc = true)
      insertObservation(completedTime = Instant.EPOCH, isAdHoc = true)
      insertObservationPlot(completedBy = user.userId)
      val expected = expectedAdHocResults()
      insertObservation(completedTime = Instant.EPOCH) // non-ad-hoc observation

      insertPlantingSite()
      insertMonitoringPlot(isAdHoc = true)
      insertObservation(completedTime = Instant.ofEpochSecond(1), isAdHoc = true)
      insertObservationPlot(completedBy = user.userId)
      val expectedOtherSite =
          expectedAdHocResults(
              plotNumber = 2,
              areaHa = null,
              completedTime = Instant.ofEpochSecond(1),
          )

      insertOrganization()
      insertPlantingSite()
      insertMonitoringPlot(isAdHoc = true)
      insertObservation(completedTime = Instant.ofEpochSecond(2), isAdHoc = true)
      insertObservationPlot(completedBy = user.userId)

      assertEquals(
          listOf(expected),
          resultsStoreV2.fetchByPlantingSiteId(plantingSiteId, isAdHoc = true),
          "Site observations",
      )
      assertEquals(
          listOf(expectedOtherSite, expected),
          resultsStoreV2.fetchByOrganizationId(organizationId, isAdHoc = true),
          "Organization observations",
      )
    }

    @ParameterizedTest
    @EnumSource(ObservationType::class, names = ["BiomassMeasurements", "BaselineSurvey"])
    fun `fetches biomass observation results`(observationType: ObservationType) {
      val isAdHoc = observationType == ObservationType.BiomassMeasurements
      if (!isAdHoc) {
        insertStratum()
        insertSubstratum()
      }
      val plotId = insertMonitoringPlot(isAdHoc = isAdHoc)
      val observationId =
          insertObservation(
              completedTime = Instant.EPOCH,
              isAdHoc = isAdHoc,
              observationType = observationType,
          )
      insertObservationPlot(
          completedBy = user.userId,
          description = "Forest plot",
          soilAssessment = "Moist soil",
          soilType = SoilType.Loam,
      )
      insertObservationBiomassDetails(
          forestType = BiomassForestType.Terrestrial,
          herbaceousCoverPercent = 25,
          smallTreesCountLow = 5,
          smallTreesCountHigh = 10,
      )
      val speciesId = insertSpecies()
      insertObservationBiomassSpecies(speciesId = speciesId, isThreatened = true)
      insertObservationBiomassQuadratDetails(
          position = ObservationPlotPosition.NortheastCorner,
          description = "Dense ground cover",
      )
      insertObservationBiomassQuadratSpecies(
          position = ObservationPlotPosition.NortheastCorner,
          abundanceCount = 7,
      )
      val treeId =
          insertRecordedTree(
              diameterAtBreastHeightCm = BigDecimal(20),
              pointOfMeasurementM = BigDecimal("1.3"),
              heightM = BigDecimal(12),
          )
      val additionalSpeciesId = insertSpecies()
      insertObservationBiomassSpecies(speciesId = additionalSpeciesId)
      insertObservationBiomassAdditionalSpecies()
      insertObservationPlotResult(
          maxTreeDbhCm = BigDecimal("12.3"),
          meanTreeHeightM = BigDecimal("8.0"),
          minTreeDbhCm = BigDecimal("10.0"),
          numLargeTrees = 0,
          numShrubs = 1,
          numTreeSpecies = 1,
          numTrees = 2,
          treesPerHectare = BigDecimal("4.4"),
      )

      val expected =
          expectedAdHocResults(
                  biomassDetails =
                      ExistingBiomassDetailsModel(
                          description = "Forest plot",
                          forestType = BiomassForestType.Terrestrial,
                          herbaceousCoverPercent = 25,
                          observationId = observationId,
                          plotId = plotId,
                          smallTreeCountRange = 5 to 10,
                          soilAssessment = "Moist soil",
                          soilType = SoilType.Loam,
                          additionalSpecies =
                              setOf(
                                  BiomassSpeciesModel(
                                      speciesId = additionalSpeciesId,
                                      isInvasive = false,
                                      isThreatened = false,
                                  )
                              ),
                          species =
                              setOf(
                                  BiomassSpeciesModel(
                                      speciesId = speciesId,
                                      isInvasive = false,
                                      isThreatened = true,
                                  ),
                                  BiomassSpeciesModel(
                                      speciesId = additionalSpeciesId,
                                      isInvasive = false,
                                      isThreatened = false,
                                  ),
                              ),
                          quadrats =
                              mapOf(
                                  ObservationPlotPosition.NortheastCorner to
                                      BiomassQuadratModel(
                                          description = "Dense ground cover",
                                          species =
                                              setOf(
                                                  BiomassQuadratSpeciesModel(
                                                      abundanceCount = 7,
                                                      speciesId = speciesId,
                                                  )
                                              ),
                                      ),
                                  ObservationPlotPosition.NorthwestCorner to
                                      BiomassQuadratModel(species = emptySet()),
                                  ObservationPlotPosition.SoutheastCorner to
                                      BiomassQuadratModel(species = emptySet()),
                                  ObservationPlotPosition.SouthwestCorner to
                                      BiomassQuadratModel(species = emptySet()),
                              ),
                          trees =
                              listOf(
                                  ExistingRecordedTreeModel(
                                      id = treeId,
                                      diameterAtBreastHeightCm = BigDecimal(20),
                                      gpsCoordinates = null,
                                      heightM = BigDecimal(12),
                                      isDead = false,
                                      pointOfMeasurementM = BigDecimal("1.3"),
                                      speciesId = speciesId,
                                      stemNumber = 1,
                                      treeGrowthForm = TreeGrowthForm.Tree,
                                      treeNumber = 1,
                                  )
                              ),
                      ),
                  biomassStats =
                      BiomassStatsModel(
                          maxTreeDbhCm = BigDecimal("12.3"),
                          maxTreeHeightM = null,
                          meanHerbaceousCoverPercent = BigDecimal(25),
                          meanTreeDbhCm = null,
                          meanTreeHeightM = BigDecimal("8.0"),
                          minTreeDbhCm = BigDecimal("10.0"),
                          minTreeHeightM = null,
                          numLargeTrees = 0,
                          numPlotsObserved = 1,
                          numShrubSpecies = null,
                          numShrubs = 1,
                          numTreeSpecies = 1,
                          numTrees = 2,
                          shrubsPerHectare = null,
                          treesPerHectare = BigDecimal("4.4"),
                      ),
              )
              .let { results ->
                results.copy(
                    adHocPlot = results.adHocPlot!!.copy(plants = emptyList()),
                    observationType = observationType,
                )
              }
      val depth = ObservationResultsDepth.Plant

      mapOf(
              "Observation by ID" to resultsStoreV2.fetchOneById(observationId, depth),
              "Site observations" to
                  resultsStoreV2
                      .fetchByPlantingSiteId(plantingSiteId, depth, isAdHoc = isAdHoc)
                      .single(),
              "Organization observations" to
                  resultsStoreV2
                      .fetchByOrganizationId(organizationId, depth, isAdHoc = isAdHoc)
                      .single(),
          )
          .forEach { (description, actual) ->
            assertEquals(observationType, actual.observationType, "$description type")
            if (isAdHoc) {
              assertEquals(expected, actual, description)
            } else {
              val plot = actual.strata.single().substrata.single().monitoringPlots.single()
              assertEquals(
                  expected.adHocPlot!!.biomassDetails,
                  plot.biomassDetails,
                  "$description biomass details",
              )
              assertEquals(emptyList<RecordedPlantModel>(), plot.plants, "$description plants")
            }
          }
    }

    private fun expectedAdHocResults(
        plotNumber: Long = 1,
        areaHa: BigDecimal? = BigDecimal(2500),
        completedTime: Instant = Instant.EPOCH,
        biomassDetails: ExistingBiomassDetailsModel? = null,
        biomassStats: BiomassStatsModel? = null,
    ) =
        ObservationResultsModel(
            adHocPlot =
                ObservationMonitoringPlotResultsModel(
                    biomassDetails = biomassDetails,
                    biomassStats = biomassStats,
                    boundary = rectanglePolygon(30),
                    claimedByName = "First Last",
                    claimedByUserId = user.userId,
                    completedTime = Instant.EPOCH,
                    conditions = emptySet(),
                    coordinates = emptyList(),
                    currentStratumId = null,
                    currentSubstratumId = null,
                    elevationMeters = null,
                    isAdHoc = true,
                    isPermanent = false,
                    monitoringPlotId = inserted.monitoringPlotId,
                    monitoringPlotNumber = plotNumber,
                    notes = null,
                    overlappedByPlotIds = emptySet(),
                    overlapsWithPlotIds = emptySet(),
                    media = emptyList(),
                    pending = false,
                    plantingDensity = null,
                    plants = null,
                    sizeMeters = 30,
                    species = emptyList(),
                    status = ObservationPlotStatus.Completed,
                    stratumId = null,
                    stratumName = null,
                    substratumId = null,
                    substratumName = null,
                    survivalRate = null,
                    totalPlants = null,
                    totalSpecies = null,
                ),
            anyPlotsCompleted = false,
            areaHa = areaHa,
            completedTime = completedTime,
            estimatedPlants = null,
            isAdHoc = true,
            observationId = inserted.observationId,
            observationType = ObservationType.Monitoring,
            observedDensity = null,
            plantingCompleted = false,
            pending = false,
            plantingDensity = null,
            plantingDensityStdDev = null,
            plantingSiteHistoryId = inserted.plantingSiteHistoryId,
            plantingSiteId = inserted.plantingSiteId,
            species = emptyList(),
            startDate = LocalDate.of(2023, 1, 1),
            state = ObservationState.Completed,
            strata = emptyList(),
            survivalRate = null,
            survivalRateIncludesTempPlots = false,
            survivalRateStdDev = null,
            totalPlants = null,
            totalSpecies = null,
        )
  }

  @Nested
  inner class IncompletePlots {
    @Test
    fun `planting density calculations only consider completed plots`() {
      insertSpecies()
      insertStratum()
      insertSubstratum()
      insertObservation()
      insertObservationRequestedSubstratum()

      val completePlotId = insertMonitoringPlot()
      insertObservationPlot(claimedBy = user.userId)

      val incompletePlotId = insertMonitoringPlot()
      insertObservationPlot(claimedBy = user.userId)

      observationStore.completePlot(
          inserted.observationId,
          completePlotId,
          emptySet(),
          "Notes",
          Instant.EPOCH,
          listOf(
              newRecordedPlant(
                  certainty = RecordedSpeciesCertainty.Known,
                  gpsCoordinates = point(1),
                  speciesId = inserted.speciesId,
                  status = RecordedPlantStatus.Live,
                  treeNumber = 1,
              )
          ),
      )
      observationResultsRecalculator.recalculateAllSites()

      observationStore.abandonObservation(inserted.observationId)
      observationResultsRecalculator.recalculateAllSites()

      val results = resultsStoreV2.fetchOneById(inserted.observationId)
      val stratumResults = results.strata[0]
      val substratumResults = stratumResults.substrata[0]
      val incompletePlotResults =
          substratumResults.monitoringPlots.first { it.monitoringPlotId == incompletePlotId }
      val completePlotResults =
          substratumResults.monitoringPlots.first { it.monitoringPlotId == completePlotId }

      assertEquals(ObservationState.Abandoned, results.state, "Observation state")
      assertEquals(11, results.plantingDensity, "Site Planting Density")
      assertNull(results.plantingDensityStdDev, "Site Planting Density Standard Deviation")
      assertEquals(11, stratumResults.plantingDensity, "Stratum Planting Density")
      assertNull(
          stratumResults.plantingDensityStdDev,
          "Stratum Planting Density Standard Deviation",
      )
      assertEquals(11, substratumResults.plantingDensity, "Substratum Planting Density")
      assertNull(
          substratumResults.plantingDensityStdDev,
          "Substratum Planting Density Standard Deviation",
      )

      assertEquals(11, completePlotResults.plantingDensity, "Completed Plot Planting Density")
      assertEquals(
          ObservationPlotStatus.Completed,
          completePlotResults.status,
          "Completed Plot Status",
      )
      assertNull(incompletePlotResults.plantingDensity, "Incomplete Plot Planting Density")
      assertNull(incompletePlotResults.totalPlants, "Incomplete Plot Total Plants")
      assertNull(incompletePlotResults.totalSpecies, "Incomplete Plot Total Species")
      assertEquals(
          ObservationPlotStatus.NotObserved,
          incompletePlotResults.status,
          "Incomplete Plot Status",
      )
    }

    @Test
    fun `plant counts and survival rate are null if there are no completed plots`() {
      insertSpecies()
      val observationId = insertObservation()
      val incompleteStratumId = insertStratum()
      insertSubstratum()
      val incompletePlotId = insertMonitoringPlot()
      insertObservationPlot(claimedBy = user.userId, isPermanent = true)
      insertPlotT0Density()

      val results = resultsStoreV2.fetchOneById(observationId)
      val incompleteStratumResults = results.strata.single { it.stratumId == incompleteStratumId }
      val incompleteSubstratumResults = incompleteStratumResults.substrata[0]
      val incompletePlotResults =
          incompleteSubstratumResults.monitoringPlots.first {
            it.monitoringPlotId == incompletePlotId
          }

      assertNull(results.totalPlants, "Site Total Plants")
      assertNull(results.totalSpecies, "Site Total Species")
      assertNull(results.plantingDensity, "Site Planting Density")
      assertNull(results.survivalRate, "Site Survival Rate")

      assertNull(incompleteStratumResults.totalPlants, "Incomplete Stratum Total Plants")
      assertNull(incompleteStratumResults.totalSpecies, "Incomplete Stratum Total Species")
      assertNull(incompleteStratumResults.plantingDensity, "Incomplete Stratum Planting Density")
      assertNull(incompleteStratumResults.survivalRate, "Incomplete Stratum Survival Rate")
      assertNull(incompleteSubstratumResults.totalPlants, "Incomplete Substratum Total Plants")
      assertNull(incompleteSubstratumResults.totalSpecies, "Incomplete Substratum Total Species")
      assertNull(
          incompleteSubstratumResults.plantingDensity,
          "Incomplete Substratum Planting Density",
      )
      assertNull(incompleteSubstratumResults.survivalRate, "Incomplete Substratum Survival Rate")
      assertNull(incompletePlotResults.totalPlants, "Incomplete Plot Total Plants")
      assertNull(incompletePlotResults.totalSpecies, "Incomplete Plot Total Species")
      assertNull(incompletePlotResults.plantingDensity, "Incomplete Plot Planting Density")
      assertEquals(emptyList<Any>(), incompletePlotResults.species, "Incomplete Plot Species")
    }
  }

  @Nested
  inner class FetchSiteObservationStats {
    @Test
    fun `only counts completed and abandoned observations of scheduled plant monitoring`() {
      importFromCsvFiles(
          "/tracking/observation/DisjointSubstrata",
          numObservations = 3,
          sizeMeters = 30,
      )

      val (_, observationId2, _) = inserted.observationIds
      val alpha1PlotId = plotIds["111"]!!

      // Newer than observation 3 and it completed a plot in Alpha-1, so Alpha-1 uses it.
      clock.instant = Instant.ofEpochSecond(10)
      val abandonedObservationId = insertObservation(state = ObservationState.InProgress)
      insertObservationRequestedSubstratum(substratumId = substratumIds["Alpha-1"]!!)
      insertObservationRequestedSubstratum(substratumId = substratumIds["Alpha-2"]!!)
      insertObservationPlot(
          claimedBy = user.userId,
          claimedTime = Instant.EPOCH,
          isPermanent = true,
          monitoringPlotId = alpha1PlotId,
          monitoringPlotHistoryId = plotHistoryIds[alpha1PlotId]!!,
      )
      // Left unobserved, so the observation stays in progress and can be abandoned.
      val alpha2PlotId = plotIds["112"]!!
      insertObservationPlot(
          isPermanent = true,
          monitoringPlotId = alpha2PlotId,
          monitoringPlotHistoryId = plotHistoryIds[alpha2PlotId]!!,
      )
      observationStore.completePlot(
          abandonedObservationId,
          alpha1PlotId,
          emptySet(),
          "Notes",
          Instant.ofEpochSecond(10),
          emptyList(),
      )
      observationResultsRecalculator.recalculateAllSites()
      observationStore.abandonObservation(abandonedObservationId)
      observationResultsRecalculator.recalculateAllSites()

      // Newer still, but none of these are eligible.
      clock.instant = Instant.ofEpochSecond(20)
      insertObservation(state = ObservationState.InProgress)
      insertObservation(state = ObservationState.Upcoming)
      insertObservation(completedTime = Instant.ofEpochSecond(20), isAdHoc = true)
      insertObservation(
          completedTime = Instant.ofEpochSecond(20),
          observationType = ObservationType.BiomassMeasurements,
      )
      insertObservationPlot(
          completedTime = Instant.ofEpochSecond(20),
          monitoringPlotId = alpha1PlotId,
      )
      insertObservationSubstratumResult(
          substratumId = substratumIds["Alpha-1"]!!,
          substratumHistoryId = substratumHistoryIds[substratumIds["Alpha-1"]!!]!!,
      )
      insertObservationStratumResult()
      insertObservationSiteResult()

      val stats = resultsStoreV2.fetchStatsForSite(plantingSiteId).single()
      val substrataById = stats.strata.single().substrata.associateBy { it.substratumId }

      assertEquals(
          abandonedObservationId,
          substrataById[substratumIds["Alpha-1"]!!]?.observationId,
          "Alpha-1 uses the abandoned observation, which completed its plot",
      )
      assertEquals(
          observationId2,
          substrataById[substratumIds["Alpha-2"]!!]?.observationId,
          "Alpha-2 skips the abandoned observation, which left its plot unobserved",
      )
      assertEquals(
          abandonedObservationId,
          stats.strata.single().observationId,
          "Stratum uses the abandoned observation",
      )
      assertEquals(
          abandonedObservationId,
          stats.observationId,
          "Site uses the abandoned observation",
      )
    }

    @Test
    fun `includes areas that have never been observed`() {
      importSiteFromCsvFile("/tracking/observation/DisjointSubstrata", sizeMeters = 30)

      val stats = resultsStoreV2.fetchStatsForSite(plantingSiteId).single()

      assertEquals(
          ObservationSiteStatsModel(
              completedTime = null,
              observationId = null,
              plantingDensity = null,
              plantingSiteId = plantingSiteId,
              strata =
                  listOf(
                      ObservationStratumStatsModel(
                          completedTime = null,
                          observationId = null,
                          plantingDensity = null,
                          stratumId = stratumIds["Alpha"]!!,
                          substrata =
                              listOf("Alpha-1", "Alpha-2").map { name ->
                                ObservationSubstratumStatsModel(
                                    completedTime = null,
                                    observationId = null,
                                    plantingDensity = null,
                                    substratumId = substratumIds[name]!!,
                                    survivalRate = null,
                                    totalPlants = null,
                                    totalSpecies = null,
                                )
                              },
                          survivalRate = null,
                          totalPlants = null,
                          totalSpecies = null,
                      )
                  ),
              survivalRate = null,
              totalPlants = null,
              totalSpecies = null,
          ),
          stats,
      )
    }

    @Test
    fun `throws exception if no permission to read planting site`() {
      every { user.canReadPlantingSite(plantingSiteId) } returns false

      assertThrows<PlantingSiteNotFoundException> {
        resultsStoreV2.fetchStatsForSite(plantingSiteId)
      }
    }
  }

  @Nested
  inner class FetchStatsForProject {
    @Test
    fun `only returns planting sites of the project`() {
      val projectId = insertProject()
      val otherProjectId = insertProject()

      // The site from initialSetUp has no project at all.
      val siteInProjectId = insertPlantingSite(name = "In project", projectId = projectId)
      insertPlantingSite(name = "Other project", projectId = otherProjectId)

      every { user.canReadProject(any()) } returns true

      assertEquals(
          listOf(siteInProjectId),
          resultsStoreV2.fetchStatsForProject(projectId).map { it.plantingSiteId },
          "Planting site IDs",
      )
    }

    @Test
    fun `returns sites in name order`() {
      val projectId = insertProject()
      val siteBId = insertPlantingSite(name = "B", projectId = projectId)
      val siteAId = insertPlantingSite(name = "A", projectId = projectId)

      every { user.canReadProject(any()) } returns true

      assertEquals(
          listOf(siteAId, siteBId),
          resultsStoreV2.fetchStatsForProject(projectId).map { it.plantingSiteId },
          "Planting site IDs",
      )
    }

    @Test
    fun `throws exception if no permission to read project`() {
      val projectId = insertProject()
      insertPlantingSite(projectId = projectId)

      every { user.canReadProject(any()) } returns false

      assertThrows<ProjectNotFoundException> { resultsStoreV2.fetchStatsForProject(projectId) }
    }
  }

  @Nested
  inner class Scenarios {
    @Test
    fun `site with two observations`() {
      runV2Scenario(
          "/tracking/observation/TwoObservations",
          numObservations = 2,
          sizeMeters = 30,
          plantingSiteId,
      )
    }

    @Test
    fun `partial observations of disjoint substratum lists`() {
      runV2Scenario(
          "/tracking/observation/DisjointSubstrata",
          numObservations = 3,
          sizeMeters = 30,
          plantingSiteId,
      )
    }

    @Test
    fun `stratum not observed in the latest observation still counts toward the site`() {
      runV2Scenario(
          "/tracking/observation/DisjointStrata",
          numObservations = 2,
          sizeMeters = 30,
          plantingSiteId,
      )
    }

    @Test
    fun `permanent plots being added and removed`() {
      runV2Scenario(
          "/tracking/observation/PermanentPlotChanges",
          numObservations = 3,
          sizeMeters = 25,
          plantingSiteId,
      )
    }
  }
}
