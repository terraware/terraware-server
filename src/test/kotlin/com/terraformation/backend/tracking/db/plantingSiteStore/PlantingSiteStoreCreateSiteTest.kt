package com.terraformation.backend.tracking.db.plantingSiteStore

import com.terraformation.backend.assertGeometryEquals
import com.terraformation.backend.assertSetEquals
import com.terraformation.backend.db.ProjectInDifferentOrganizationException
import com.terraformation.backend.db.StableId
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlotPrecisionLevel
import com.terraformation.backend.db.tracking.tables.pojos.PlantingSiteHistoriesRow
import com.terraformation.backend.db.tracking.tables.pojos.PlantingSitesRow
import com.terraformation.backend.db.tracking.tables.pojos.StrataRow
import com.terraformation.backend.db.tracking.tables.pojos.StratumHistoriesRow
import com.terraformation.backend.db.tracking.tables.pojos.SubstrataRow
import com.terraformation.backend.db.tracking.tables.pojos.SubstratumHistoriesRow
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOT_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITES
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITE_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.STRATA
import com.terraformation.backend.db.tracking.tables.references.STRATUM_PLOT_SELECTION_PARAMETERS
import com.terraformation.backend.point
import com.terraformation.backend.tracking.db.PlantingSiteMapInvalidException
import com.terraformation.backend.tracking.event.PlantingSiteHistoryCreatedEvent
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEvent
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEventSource
import com.terraformation.backend.tracking.model.PlantingSiteBuilder.Companion.newSite
import com.terraformation.backend.tracking.model.PlantingSiteModel
import com.terraformation.backend.tracking.model.StratumModel
import com.terraformation.backend.tracking.model.SubstratumModel
import com.terraformation.backend.util.Turtle
import io.mockk.every
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.security.access.AccessDeniedException

internal class PlantingSiteStoreCreateSiteTest : BasePlantingSiteStoreTest() {
  @Nested
  inner class CreatePlantingSite {
    @ParameterizedTest
    @ValueSource(ints = [0, 16])
    fun `stores baseline temporary total unchanged on create`(temporaryTotal: Int) {
      val requested = newSite {
        stratum(baselineNumTemporary = temporaryTotal)
      }
          .copy(organizationId = organizationId)

      val actual = store.createPlantingSite(requested)

      assertEquals(
          requested.strata.single().baselinePlotCounts,
          actual.strata.single().baselinePlotCounts,
          "Baseline counts",
      )
      assertEquals(
          temporaryTotal,
          dslContext
              .fetchSingle(
                  STRATUM_PLOT_SELECTION_PARAMETERS,
                  STRATUM_PLOT_SELECTION_PARAMETERS.OBSERVATION_TYPE_ID.eq(
                      ObservationType.BaselineSurvey
                  ),
              )
              .numTemporaryPlots,
          "Persisted baseline temporary total",
      )
    }

    @Test
    fun `rejects nonzero baseline permanent plots on create`() {
      val initial = newSite().copy(organizationId = organizationId)
      val stratum = initial.strata.single()
      val requested =
          initial.copy(
              strata =
                  listOf(
                      stratum.copy(
                          baselinePlotCounts =
                              stratum.baselinePlotCounts.copy(numPermanentPlots = 7)
                      )
                  )
          )

      val exception = assertThrows<IllegalArgumentException> { store.createPlantingSite(requested) }

      assertEquals("Baseline surveys must have zero permanent plots", exception.message, "Error")
      assertTableEmpty(PLANTING_SITES)
      assertTableEmpty(STRATA)
      assertTableEmpty(PLANTING_SITE_HISTORIES)
    }

    @Test
    fun `inserts new site`() {
      val projectId = insertProject()
      val model =
          store.createPlantingSite(
              PlantingSiteModel.create(
                  description = "description",
                  name = "name",
                  organizationId = organizationId,
                  projectId = projectId,
                  timeZone = timeZone,
              )
          )

      assertEquals(
          listOf(
              PlantingSitesRow(
                  defaultPlotPrecisionLevelId = PlotPrecisionLevel.Medium,
                  id = model.id,
                  organizationId = organizationId,
                  name = "name",
                  description = "description",
                  createdBy = user.userId,
                  createdTime = Instant.EPOCH,
                  modifiedBy = user.userId,
                  modifiedTime = Instant.EPOCH,
                  projectId = projectId,
                  survivalRateIncludesTempPlots = false,
                  timeZone = timeZone,
              )
          ),
          plantingSitesDao.findAll(),
          "Planting sites",
      )

      assertTableEmpty(PLANTING_SITE_HISTORIES)
      assertTableEmpty(STRATA)
    }

    @Test
    fun `calculates correct area and grid origin for simple site with boundary`() {
      val gridOrigin = point(1)
      val boundary = Turtle(gridOrigin).makeMultiPolygon { square(150) }

      val model =
          store.createPlantingSite(
              PlantingSiteModel.create(
                  boundary = boundary,
                  name = "name",
                  organizationId = organizationId,
              )
          )

      assertEquals(
          listOf(
              PlantingSitesRow(
                  defaultPlotPrecisionLevelId = PlotPrecisionLevel.Medium,
                  areaHa = BigDecimal("2.250"),
                  boundary = boundary,
                  createdBy = user.userId,
                  createdTime = Instant.EPOCH,
                  gridOrigin = gridOrigin,
                  id = model.id,
                  modifiedBy = user.userId,
                  modifiedTime = Instant.EPOCH,
                  name = "name",
                  organizationId = organizationId,
                  survivalRateIncludesTempPlots = false,
              )
          ),
          plantingSitesDao.findAll(),
          "Planting sites",
      )

      assertTableEmpty(STRATA)
    }

    @Test
    fun `inserts detailed planting site`() {
      val gridOrigin = point(0.0, 51.0) // Southeastern Great Britain
      val siteBoundary = Turtle(gridOrigin).makeMultiPolygon { rectangle(200, 150) }
      val stratum1Boundary = Turtle(gridOrigin).makeMultiPolygon { rectangle(100, 150) }
      val substratum11Boundary = Turtle(gridOrigin).makeMultiPolygon { rectangle(100, 75) }
      val substratum12Boundary =
          Turtle(gridOrigin).makeMultiPolygon {
            north(75)
            rectangle(100, 75)
          }
      val stratum2Boundary =
          Turtle(gridOrigin).makeMultiPolygon {
            east(100)
            rectangle(100, 150)
          }
      val substratum21Boundary =
          Turtle(gridOrigin).makeMultiPolygon {
            east(100)
            rectangle(100, 75)
          }
      val substratum22Boundary =
          Turtle(gridOrigin).makeMultiPolygon {
            east(100)
            north(75)
            rectangle(100, 75)
          }

      val newModel =
          PlantingSiteModel.create(
              boundary = siteBoundary,
              name = "name",
              organizationId = organizationId,
              strata =
                  listOf(
                      StratumModel.create(
                              baselineErrorMargin = BigDecimal(31),
                              baselineNumTemporaryPlots = 65,
                              baselineStudentsT = BigDecimal(34),
                              baselineVariance = BigDecimal(35),
                              biomassErrorMargin = BigDecimal(21),
                              biomassNumPermanentPlots = 22,
                              biomassNumTemporaryPlots = 23,
                              biomassStudentsT = BigDecimal(24),
                              biomassVariance = BigDecimal(25),
                              boundary = stratum1Boundary,
                              initialPlantingDensity = BigDecimal(6),
                              name = "Stratum 1",
                              plantErrorMargin = BigDecimal(1),
                              plantNumPermanentPlots = 3,
                              plantNumTemporaryPlots = 4,
                              plantStudentsT = BigDecimal(5),
                              plantVariance = BigDecimal(7),
                              substrata =
                                  listOf(
                                      SubstratumModel.create(
                                          boundary = substratum11Boundary,
                                          fullName = "Stratum 1-Substratum 1",
                                          name = "Substratum 1",
                                      ),
                                      SubstratumModel.create(
                                          boundary = substratum12Boundary,
                                          fullName = "Stratum 1-Substratum 2",
                                          name = "Substratum 2",
                                      ),
                                  ),
                              targetPlantDensity = BigDecimal(8),
                          )
                          .let { stratum ->
                            stratum.copy(
                                biomassPlotCounts =
                                    stratum.biomassPlotCounts.copy(
                                        plotPrecisionLevel = PlotPrecisionLevel.Low
                                    ),
                                plantPlotCounts =
                                    stratum.plantPlotCounts.copy(
                                        plotPrecisionLevel = PlotPrecisionLevel.High
                                    ),
                            )
                          },
                      StratumModel.create(
                          boundary = stratum2Boundary,
                          name = "Stratum 2",
                          substrata =
                              listOf(
                                  SubstratumModel.create(
                                      boundary = substratum21Boundary,
                                      fullName = "Stratum 2-Substratum 1",
                                      name = "Substratum 1",
                                  ),
                                  SubstratumModel.create(
                                      boundary = substratum22Boundary,
                                      fullName = "Stratum 2-Substratum 2",
                                      name = "Substratum 2",
                                  ),
                              ),
                      ),
                  ),
          )

      val plotSettingsChanges = mutableListOf<StratumPlotSelectionSettingsChangedEvent>()
      eventPublisher.register<StratumPlotSelectionSettingsChangedEvent> {
        plotSettingsChanges.add(it)
      }

      val model = store.createPlantingSite(newModel)

      val plantingSitesRow = plantingSitesDao.findAll().single()

      assertGeometryEquals(siteBoundary, plantingSitesRow.boundary, "Planting site boundary")
      assertGeometryEquals(gridOrigin, plantingSitesRow.gridOrigin, "Planting site grid origin")
      assertEquals(
          PlantingSitesRow(
              defaultPlotPrecisionLevelId = PlotPrecisionLevel.Medium,
              areaHa = BigDecimal("3.000"),
              countryCode = "GB",
              createdBy = user.userId,
              createdTime = Instant.EPOCH,
              id = model.id,
              modifiedBy = user.userId,
              modifiedTime = Instant.EPOCH,
              name = "name",
              organizationId = organizationId,
              survivalRateIncludesTempPlots = false,
          ),
          plantingSitesRow.copy(boundary = null, gridOrigin = null),
          "Planting site",
      )

      val commonStrataRow =
          StrataRow(
              areaHa = BigDecimal("1.500"),
              boundaryModifiedBy = user.userId,
              boundaryModifiedTime = Instant.EPOCH,
              createdBy = user.userId,
              createdTime = Instant.EPOCH,
              modifiedBy = user.userId,
              modifiedTime = Instant.EPOCH,
              plantingSiteId = model.id,
          )

      val actualStrata = strataDao.findAll().associateBy { it.name!! }

      assertTableEquals(
          newModel.strata.flatMap { stratum ->
            ObservationType.entries.map { type ->
              dslContext
                  .newRecord(STRATUM_PLOT_SELECTION_PARAMETERS, stratum.plotCounts(type))
                  .apply {
                    stratumId = actualStrata.getValue(stratum.name).id
                    observationTypeId = type
                    plotPrecisionLevelId = stratum.plotCounts(type).plotPrecisionLevel
                    plotSelectionModeId = stratum.plotCounts(type).mode
                  }
            }
          }
      )

      assertGeometryEquals(
          stratum1Boundary,
          actualStrata["Stratum 1"]?.boundary,
          "Stratum 1 boundary",
      )
      assertGeometryEquals(
          stratum2Boundary,
          actualStrata["Stratum 2"]?.boundary,
          "Stratum 2 boundary",
      )
      assertSetEquals(
          setOf(
              commonStrataRow.copy(
                  id = actualStrata["Stratum 1"]?.id,
                  initialPlantingDensity = BigDecimal(6),
                  name = "Stratum 1",
                  stableId = StableId("Stratum 1"),
                  targetPlantDensity = BigDecimal(8),
              ),
              commonStrataRow.copy(
                  id = actualStrata["Stratum 2"]?.id,
                  initialPlantingDensity = StratumModel.DEFAULT_INITIAL_PLANTING_DENSITY,
                  name = "Stratum 2",
                  stableId = StableId("Stratum 2"),
              ),
          ),
          actualStrata.values.map { it.copy(boundary = null) }.toSet(),
          "Strata",
      )

      val commonSubstrataRow =
          SubstrataRow(
              areaHa = BigDecimal("0.750"),
              createdBy = user.userId,
              createdTime = Instant.EPOCH,
              modifiedBy = user.userId,
              modifiedTime = Instant.EPOCH,
              plantingSiteId = model.id,
          )

      val actualSubstrata = substrataDao.findAll().map { it.copy(id = null) }

      assertGeometryEquals(
          substratum11Boundary,
          actualSubstrata.single { it.fullName == "Stratum 1-Substratum 1" }.boundary,
          "Z1S1 boundary",
      )
      assertGeometryEquals(
          substratum12Boundary,
          actualSubstrata.single { it.fullName == "Stratum 1-Substratum 2" }.boundary,
          "Z1S2 boundary",
      )
      assertGeometryEquals(
          substratum21Boundary,
          actualSubstrata.single { it.fullName == "Stratum 2-Substratum 1" }.boundary,
          "Z2S1 boundary",
      )
      assertGeometryEquals(
          substratum22Boundary,
          actualSubstrata.single { it.fullName == "Stratum 2-Substratum 2" }.boundary,
          "Z2S2 boundary",
      )
      assertSetEquals(
          setOf(
              commonSubstrataRow.copy(
                  fullName = "Stratum 1-Substratum 1",
                  name = "Substratum 1",
                  stratumId = actualStrata["Stratum 1"]?.id,
                  stableId = StableId("Stratum 1-Substratum 1"),
              ),
              commonSubstrataRow.copy(
                  fullName = "Stratum 1-Substratum 2",
                  name = "Substratum 2",
                  stratumId = actualStrata["Stratum 1"]?.id,
                  stableId = StableId("Stratum 1-Substratum 2"),
              ),
              commonSubstrataRow.copy(
                  fullName = "Stratum 2-Substratum 1",
                  name = "Substratum 1",
                  stratumId = actualStrata["Stratum 2"]?.id,
                  stableId = StableId("Stratum 2-Substratum 1"),
              ),
              commonSubstrataRow.copy(
                  fullName = "Stratum 2-Substratum 2",
                  name = "Substratum 2",
                  stratumId = actualStrata["Stratum 2"]?.id,
                  stableId = StableId("Stratum 2-Substratum 2"),
              ),
          ),
          actualSubstrata.map { it.copy(boundary = null) }.toSet(),
          "Substrata",
      )

      val operationId = plotSettingsChanges.first().operationId
      assertNotNull(operationId, "Site creation operation ID")
      newModel.strata.forEach { stratum ->
        eventPublisher.assertEventsPublished(
            ObservationType.entries.map { type ->
              StratumPlotSelectionSettingsChangedEvent.of(
                  organizationId = organizationId,
                  plantingSiteId = model.id,
                  stratumId = actualStrata.getValue(stratum.name).id!!,
                  stratumName = stratum.name,
                  source = StratumPlotSelectionSettingsChangedEventSource.Terraformation,
                  observationType = type,
                  counts = stratum.plotCounts(type),
                  operationId = operationId,
              )
            }
        )
      }
    }

    @Test
    fun `creates initial history entry if simple site has a boundary`() {
      val gridOrigin = point(1)
      val boundary = Turtle(gridOrigin).makeMultiPolygon { square(150) }
      val exclusion = Turtle(gridOrigin).makeMultiPolygon { square(10) }

      val model =
          store.createPlantingSite(
              PlantingSiteModel.create(
                  boundary = boundary,
                  exclusion = exclusion,
                  name = "name",
                  organizationId = organizationId,
              )
          )

      assertNotNull(model.historyId, "History ID")

      assertEquals(
          listOf(
              PlantingSiteHistoriesRow(
                  areaHa = BigDecimal("2.240"),
                  boundary = boundary,
                  createdBy = user.userId,
                  createdTime = clock.instant,
                  exclusion = exclusion,
                  gridOrigin = gridOrigin,
                  id = model.historyId,
                  plantingSiteId = model.id,
              ),
          ),
          plantingSiteHistoriesDao.findAll(),
      )
    }

    @Test
    fun `creates initial history entries for detailed site`() {
      val gridOrigin = point(1)
      val siteBoundary = Turtle(gridOrigin).makeMultiPolygon { square(200) }
      val stratumBoundary = Turtle(gridOrigin).makeMultiPolygon { square(199.9) }
      val substratumBoundary = Turtle(gridOrigin).makeMultiPolygon { square(199.8) }
      val exclusion = Turtle(gridOrigin).makeMultiPolygon { square(5) }

      val model =
          store.createPlantingSite(
              PlantingSiteModel.create(
                  boundary = siteBoundary,
                  exclusion = exclusion,
                  name = "site",
                  organizationId = organizationId,
                  strata =
                      listOf(
                          StratumModel.create(
                              boundary = stratumBoundary,
                              exclusion = exclusion,
                              name = "stratum",
                              substrata =
                                  listOf(
                                      SubstratumModel.create(
                                          boundary = substratumBoundary,
                                          exclusion = exclusion,
                                          fullName = "stratum-substratum",
                                          name = "substratum",
                                      )
                                  ),
                          )
                      ),
              )
          )

      assertNotNull(model.historyId, "History ID")
      assertEquals(
          listOf(
              PlantingSiteHistoriesRow(
                  areaHa = BigDecimal("3.997"),
                  boundary = siteBoundary,
                  createdBy = user.userId,
                  createdTime = clock.instant,
                  exclusion = exclusion,
                  gridOrigin = gridOrigin,
                  id = model.historyId,
                  plantingSiteId = model.id,
              ),
          ),
          plantingSiteHistoriesDao.findAll(),
          "Planting site histories",
      )

      val stratumHistories = stratumHistoriesDao.findAll()
      assertEquals(
          listOf(
              StratumHistoriesRow(
                  areaHa = BigDecimal("3.993"),
                  boundary = stratumBoundary,
                  name = "stratum",
                  plantingSiteHistoryId = model.historyId,
                  stratumId = model.strata.first().id,
                  stableId = StableId("stratum"),
              ),
          ),
          stratumHistories.map { it.copy(id = null) },
          "Stratum histories",
      )

      assertEquals(
          listOf(
              SubstratumHistoriesRow(
                  areaHa = BigDecimal("3.990"),
                  boundary = substratumBoundary,
                  fullName = "stratum-substratum",
                  name = "substratum",
                  substratumId = model.strata.first().substrata.first().id,
                  stratumHistoryId = stratumHistories.first().id,
                  stableId = StableId("stratum-substratum"),
              ),
          ),
          substratumHistoriesDao.findAll().map { it.copy(id = null) },
          "Substratum histories",
      )

      assertTableEmpty(MONITORING_PLOT_HISTORIES)

      eventPublisher.assertEventPublished(
          PlantingSiteHistoryCreatedEvent(
              plantingSiteId = model.id,
              plantingSiteHistoryId = model.historyId!!,
          ),
          "Published new planting site history event",
      )
    }

    @Test
    fun `throws exception if no permission`() {
      every { user.canCreatePlantingSite(any()) } returns false

      assertThrows<AccessDeniedException> {
        store.createPlantingSite(
            PlantingSiteModel.create(
                name = "name",
                organizationId = organizationId,
            )
        )
      }
    }

    @Test
    fun `throws exception if project is in a different organization`() {
      insertOrganization()
      val projectId = insertProject()

      assertThrows<ProjectInDifferentOrganizationException> {
        store.createPlantingSite(
            PlantingSiteModel.create(
                name = "name",
                organizationId = organizationId,
                projectId = projectId,
            )
        )
      }
    }

    // Validation rules are tested more comprehensively in PlantingSiteModelTest.
    @Test
    fun `rejects invalid planting site maps`() {
      val boundary = Turtle(point(0)).makeMultiPolygon { square(100) }
      val newModel =
          PlantingSiteModel.create(
              boundary = boundary,
              name = "name",
              organizationId = organizationId,
              strata =
                  listOf(
                      StratumModel.create(
                          boundary = boundary,
                          name = "name",
                          // Empty substratum list is invalid.
                          substrata = emptyList(),
                      )
                  ),
          )

      assertThrows<PlantingSiteMapInvalidException> { store.createPlantingSite(newModel) }
    }
  }
}
