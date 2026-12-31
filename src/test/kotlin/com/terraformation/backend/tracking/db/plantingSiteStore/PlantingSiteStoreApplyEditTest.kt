package com.terraformation.backend.tracking.db.plantingSiteStore

import com.terraformation.backend.assertGeometryEquals
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.db.NumericIdentifierType
import com.terraformation.backend.db.StableId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.SubstratumHistoryId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.db.tracking.tables.pojos.PlantingSiteHistoriesRow
import com.terraformation.backend.db.tracking.tables.pojos.StratumHistoriesRow
import com.terraformation.backend.db.tracking.tables.records.MonitoringPlotHistoriesRecord
import com.terraformation.backend.db.tracking.tables.records.SubstratumHistoriesRecord
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOT_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITE_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.STRATA
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATA
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATUM_HISTORIES
import com.terraformation.backend.plantingmanagement.db.PlantingSeasonScheduledDatesStore
import com.terraformation.backend.plantingmanagement.db.SeasonHelper
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonScheduledDateSpeciesDeletedEvent
import com.terraformation.backend.point
import com.terraformation.backend.rectangle
import com.terraformation.backend.rectanglePolygon
import com.terraformation.backend.tracking.edit.MonitoringPlotEdit
import com.terraformation.backend.tracking.edit.PlantingSiteEdit
import com.terraformation.backend.tracking.edit.PlantingSiteEditCalculator
import com.terraformation.backend.tracking.edit.PlantingSiteEditCalculatorTest
import com.terraformation.backend.tracking.edit.StratumEdit
import com.terraformation.backend.tracking.event.PlantingSiteHistoryCreatedEvent
import com.terraformation.backend.tracking.event.PlantingSiteMapEditedEvent
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEvent
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEventSource
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEventValues
import com.terraformation.backend.tracking.event.SubstratumDeletionStartedEvent
import com.terraformation.backend.tracking.model.AnyPlantingSiteModel
import com.terraformation.backend.tracking.model.ExistingPlantingSiteModel
import com.terraformation.backend.tracking.model.NewPlantingSiteModel
import com.terraformation.backend.tracking.model.PlantingSiteBuilder.Companion.newSite
import com.terraformation.backend.tracking.model.PlantingSiteDepth
import com.terraformation.backend.tracking.model.ReplacementResult
import com.terraformation.backend.util.nearlyCoveredBy
import io.mockk.every
import java.math.BigDecimal
import java.time.Instant
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.locationtech.jts.geom.Geometry
import org.springframework.security.access.AccessDeniedException

/**
 * Tests for applying edit operations to planting sites. Most of these tests don't manually
 * construct [PlantingSiteEdit] objects, but instead use [PlantingSiteEditCalculator] and rely on
 * the coverage in [PlantingSiteEditCalculatorTest] to verify that the calculated edits would be
 * correct.
 */
internal class PlantingSiteStoreApplyEditTest : BasePlantingSiteStoreTest() {
  private val editTime = Instant.ofEpochSecond(10000)

  @Nested
  inner class ApplyPlantingSiteEdit {
    @ParameterizedTest
    @ValueSource(ints = [0, 16])
    fun `stores baseline temporary total unchanged on map edit`(temporaryTotal: Int) {
      val existing = createSite(newSite())
      val initial = existing.strata.single()
      val requested =
          initial.baselinePlotCounts.copy(numPermanentPlots = 0, numTemporaryPlots = temporaryTotal)
      val desired = existing.copy(strata = listOf(initial.copy(baselinePlotCounts = requested)))
      eventPublisher.clear()
      val plotSettingsChanges = mutableListOf<StratumPlotSelectionSettingsChangedEvent>()
      eventPublisher.register<StratumPlotSelectionSettingsChangedEvent> {
        plotSettingsChanges.add(it)
      }

      store.applyPlantingSiteEdit(calculateSiteEdit(existing, desired))

      val actual = store.fetchSiteById(existing.id, PlantingSiteDepth.Stratum).strata.single()
      assertEquals(requested, actual.baselinePlotCounts, "Baseline counts")
      assertEquals(initial.plantPlotCounts, actual.plantPlotCounts, "Plant counts")
      assertEquals(initial.biomassPlotCounts, actual.biomassPlotCounts, "Biomass counts")
      eventPublisher.assertEventPublished { it is PlantingSiteMapEditedEvent }
      val operationId = plotSettingsChanges.single().operationId
      assertNotNull(operationId, "Map edit operation ID")
      eventPublisher.assertEventPublished(
          StratumPlotSelectionSettingsChangedEvent(
              organizationId = organizationId,
              plantingSiteId = existing.id,
              stratumId = initial.id,
              stratumName = initial.name,
              source = StratumPlotSelectionSettingsChangedEventSource.Terraformation,
              observationType = ObservationType.BaselineSurvey,
              changedFrom =
                  StratumPlotSelectionSettingsChangedEventValues(
                      numTemporaryPlots = initial.baselinePlotCounts.numTemporaryPlots,
                      expectedPrecision = initial.baselinePlotCounts.expectedPrecision,
                  ),
              changedTo =
                  StratumPlotSelectionSettingsChangedEventValues(
                      numTemporaryPlots = temporaryTotal,
                      expectedPrecision = requested.expectedPrecision,
                  ),
              numPermanentPlots = 0,
              numTemporaryPlots = temporaryTotal,
              operationId = operationId,
          )
      )
    }

    @Test
    fun `rejects nonzero baseline permanent plots on map edit`() {
      val existing = createSite(newSite())
      val initial = existing.strata.single()
      val desired =
          existing.copy(
              strata =
                  listOf(
                      initial.copy(
                          baselinePlotCounts =
                              initial.baselinePlotCounts.copy(numPermanentPlots = 7)
                      )
                  )
          )
      val initialRows = dslContext.selectFrom(STRATA).fetch()

      val exception =
          assertThrows<IllegalArgumentException> {
            store.applyPlantingSiteEdit(calculateSiteEdit(existing, desired))
          }

      assertEquals("Baseline surveys must have zero permanent plots", exception.message, "Error")
      assertTableEquals(STRATA, initialRows)
    }

    @Test
    fun `adds map to site that has no map yet`() {
      val desired = newSite()
      val existing =
          createSite(
              desired.copy(
                  areaHa = null,
                  boundary = null,
                  gridOrigin = null,
                  strata = emptyList(),
              )
          )

      val edited = store.applyPlantingSiteEdit(calculateSiteEdit(existing, desired))

      assertEquals(desired.areaHa, edited.areaHa, "Area")
      assertGeometryEquals(desired.boundary, edited.boundary, "Boundary")
      assertGeometryEquals(desired.gridOrigin, edited.gridOrigin, "Grid origin")
      assertEquals(1, edited.strata.single().substrata.size, "Substrata")

      val history = plantingSiteHistoriesDao.fetchByPlantingSiteId(existing.id).single()
      assertGeometryEquals(edited.boundary, history.boundary, "History boundary")
      assertGeometryEquals(edited.gridOrigin, history.gridOrigin, "History grid origin")
    }

    @Test
    fun `updates existing boundaries`() {
      val (edited, existing) =
          runScenario(
              initial =
                  newSite(y = 800000, width = 100500) {
                    exclusion = rectangle(10)
                    gridOrigin = point(1)
                  },
              desired =
                  newSite(y = 800000) {
                    exclusion = rectangle(20)
                    gridOrigin = point(10, 0)
                  },
              expected =
                  newSite(y = 800000, countryCode = "TG") {
                    exclusion = rectangle(20)
                    gridOrigin = point(1)
                  },
          )

      fun ExistingPlantingSiteModel.allStratumIds(): Set<StratumId> = strata.map { it.id }.toSet()

      fun ExistingPlantingSiteModel.allSubstratumIds(): Set<SubstratumId> =
          strata.flatMap { stratum -> stratum.substrata.map { it.id } }.toSet()

      assertNull(
          existing.countryCode,
          "Initial boundary spans 2 countries so country code should be null",
      )
      assertEquals(existing.allStratumIds(), edited.allStratumIds(), "Stratum IDs")
      assertEquals(existing.allSubstratumIds(), edited.allSubstratumIds(), "Substratum IDs")
    }

    @Test
    fun `updates settings`() {
      val newPlantErrorMargin = BigDecimal(101)
      val newInitialPlantingDensity = BigDecimal(1100)
      val newPlantStudentsT = BigDecimal("1.646")
      val newPlantVariance = BigDecimal(40001)

      val (edited) =
          runScenario(
              initial = newSite(),
              desired =
                  newSite {
                    stratum {
                      plantErrorMargin = newPlantErrorMargin
                      initialPlantingDensity = newInitialPlantingDensity
                      plantStudentsT = newPlantStudentsT
                      plantVariance = newPlantVariance
                    }
                  },
          )

      assertEquals(
          newPlantErrorMargin,
          edited.strata[0].plantPlotCounts.errorMargin,
          "Error margin",
      )
      assertEquals(newPlantStudentsT, edited.strata[0].plantPlotCounts.studentsT, "Student's t")
      assertEquals(
          newInitialPlantingDensity,
          edited.strata[0].initialPlantingDensity,
          "Target planting density",
      )
      assertEquals(newPlantVariance, edited.strata[0].plantPlotCounts.variance, "Variance")
    }

    @Test
    fun `creates a stratum and groups its settings with updates to an existing stratum`() {
      val plotSettingsChanges = mutableListOf<StratumPlotSelectionSettingsChangedEvent>()
      eventPublisher.register<StratumPlotSelectionSettingsChangedEvent> {
        plotSettingsChanges.add(it)
      }

      val (edited, existing) =
          runScenario(
              newSite(width = 500),
              newSite(width = 750) {
                stratum(width = 500) { plantErrorMargin = BigDecimal(101) }
                stratum()
              },
          )
      val added = edited.strata.single { stratum -> existing.strata.none { it.id == stratum.id } }
      val original = existing.strata.single()
      val updated = edited.strata.single { it.id == original.id }
      val operationId = plotSettingsChanges.first { it.stratumId == added.id }.operationId
      assertNotNull(operationId, "Map edit operation ID")
      eventPublisher.assertEventsPublished(
          setOf(
              StratumPlotSelectionSettingsChangedEvent.of(
                  organizationId = organizationId,
                  plantingSiteId = edited.id,
                  stratumId = updated.id,
                  stratumName = updated.name,
                  source = StratumPlotSelectionSettingsChangedEventSource.Terraformation,
                  observationType = ObservationType.Monitoring,
                  counts = updated.plantPlotCounts,
                  previous = original.plantPlotCounts,
                  operationId = operationId,
              )
          ) +
              ObservationType.entries.map { type ->
                StratumPlotSelectionSettingsChangedEvent.of(
                    organizationId = organizationId,
                    plantingSiteId = edited.id,
                    stratumId = added.id,
                    stratumName = added.name,
                    source = StratumPlotSelectionSettingsChangedEventSource.Terraformation,
                    observationType = type,
                    counts = added.plotCounts(type),
                    operationId = operationId,
                )
              }
      )
    }

    @Test
    fun `deletes existing strata`() {
      runScenario(
          initial =
              newSite(width = 750) {
                stratum(width = 500)
                stratum()
              },
          desired = newSite(width = 500),
      )
    }

    @Test
    fun `deletes existing substrata`() {
      runScenario(
          initial =
              newSite(width = 750) {
                stratum(width = 750) {
                  substratum(width = 500)
                  substratum()
                }
              },
          desired = newSite(width = 500),
      )
    }

    @Test
    fun `publishes species deleted events when substratum has scheduled date species`() {
      val plantingSeasonScheduledDatesStore =
          PlantingSeasonScheduledDatesStore(
              clock,
              dslContext,
              eventPublisher,
              ParentFetcher(dslContext),
              SeasonHelper(dslContext),
          )
      eventPublisher.register<SubstratumDeletionStartedEvent> {
        plantingSeasonScheduledDatesStore.publishSpeciesDeletedEvents(it.substratumId)
      }

      val initial =
          newSite(width = 750) {
            stratum(width = 750) {
              substratum(width = 500)
              substratum()
            }
          }
      val desired = newSite(width = 500)

      val existing = createSite(initial)
      val deletedSubstratum = existing.strata[0].substrata[1]
      val deletedSubstratumId = deletedSubstratum.id

      val speciesId = insertSpecies()
      val plantingSeasonId = insertPlantingSeason(plantingSiteId = existing.id)
      val scheduledDateId = insertPlantingSeasonScheduledDate(plantingSeasonId = plantingSeasonId)
      insertScheduledPlantingDateSpecies(
          quantity = 42,
          scheduledPlantingDateId = scheduledDateId,
          speciesId = speciesId,
          substratumId = deletedSubstratumId,
      )

      val (stratumName, substratumName, substratumHistoryId) =
          substratumInfoFromDb(deletedSubstratumId)

      val plantingSiteEdit = calculateSiteEdit(existing, desired)

      clock.instant = editTime
      store.applyPlantingSiteEdit(plantingSiteEdit)

      eventPublisher.assertEventPublished(
          PlantingSeasonScheduledDateSpeciesDeletedEvent(
              organizationId = existing.organizationId,
              plantingSeasonId = plantingSeasonId,
              plantingSiteId = existing.id,
              scheduledPlantingDateId = scheduledDateId,
              speciesId = speciesId,
              stratumName = stratumName,
              substratumHistoryId = substratumHistoryId,
              substratumId = deletedSubstratumId,
              substratumName = substratumName,
          )
      )
    }

    private fun substratumInfoFromDb(
        substratumId: SubstratumId
    ): Triple<String, String, SubstratumHistoryId> {
      val sub =
          dslContext
              .select(SUBSTRATA.NAME, SUBSTRATA.STRATUM_ID)
              .from(SUBSTRATA)
              .where(SUBSTRATA.ID.eq(substratumId))
              .fetchOne()!!
      val stratumName =
          dslContext
              .select(STRATA.NAME)
              .from(STRATA)
              .where(STRATA.ID.eq(sub[SUBSTRATA.STRATUM_ID]!!))
              .fetchOne(STRATA.NAME)!!
      val historyId =
          dslContext
              .select(SUBSTRATUM_HISTORIES.ID)
              .from(SUBSTRATUM_HISTORIES)
              .where(SUBSTRATUM_HISTORIES.SUBSTRATUM_ID.eq(substratumId))
              .orderBy(SUBSTRATUM_HISTORIES.ID.desc())
              .limit(1)
              .fetchOne(SUBSTRATUM_HISTORIES.ID)!!
      return Triple(stratumName, sub[SUBSTRATA.NAME]!!, historyId)
    }

    @Test
    fun `updates plantable area totals when exclusion geometry changes`() {
      val (edited, existing) =
          runScenario(
              newSite { exclusion = rectangle(width = 100, height = 500) },
              newSite { exclusion = rectangle(width = 200, height = 500) },
          )

      assertEquals(BigDecimal("20.000"), existing.areaHa, "Site area before edit")
      assertEquals(BigDecimal("15.000"), edited.areaHa, "Site area after edit")
      assertEquals(BigDecimal("20.000"), existing.strata[0].areaHa, "Stratum area before edit")
      assertEquals(BigDecimal("15.000"), edited.strata[0].areaHa, "Stratum area after edit")
      assertEquals(
          BigDecimal("20.000"),
          existing.strata[0].substrata[0].areaHa,
          "Substratum area before edit",
      )
      assertEquals(
          BigDecimal("15.000"),
          edited.strata[0].substrata[0].areaHa,
          "Substratum area after edit",
      )
    }

    @Test
    fun `updates plot count settings`() {
      runScenario(
          initial =
              newSite {
                stratum(plantNumPermanent = 10, plantNumTemporary = 5) {
                  plantErrorMargin = BigDecimal(11)
                  plantStudentsT = BigDecimal(12)
                  plantVariance = BigDecimal(13)
                }
              },
          desired =
              newSite {
                stratum(plantNumPermanent = 20, plantNumTemporary = 9) {
                  plantErrorMargin = BigDecimal(14)
                  plantStudentsT = BigDecimal(15)
                  plantVariance = BigDecimal(16)
                }
              },
      )
    }

    @Test
    fun `optionally marks expanded substrata as not complete`() {
      runScenario(
          initial =
              newSite {
                stratum(plantNumPermanent = 1) {
                  substratum(width = 250) {
                    plantingCompletedTime = Instant.EPOCH
                    permanent()
                  }
                  substratum(width = 250) { plantingCompletedTime = Instant.EPOCH }
                }
              },
          desired =
              newSite(height = 600) {
                stratum(plantNumPermanent = 1) {
                  substratum(width = 250)
                  substratum(width = 250)
                }
              },
          expected =
              newSite(height = 600) {
                stratum(plantNumPermanent = 1) {
                  substratum(width = 250) { plantingCompletedTime = Instant.EPOCH }
                  substratum(width = 250) { plantingCompletedTime = null }
                }
              },
          getSubstrataToMarkIncomplete = { existing ->
            // Ask it to mark just one of the two expanded substrata as incomplete.
            existing.strata[0].substrata.filter { it.name == "Sub2" }.map { it.id }.toSet()
          },
      )
    }

    @Test
    fun `updates stratum boundary modified time if geometry changed`() {
      runScenario(
          initial =
              newSite(width = 1000) {
                stratum(width = 500)
                stratum(width = 500)
              },
          desired =
              newSite(width = 1100) {
                stratum(width = 500)
                stratum(width = 600)
              },
      )

      val strataRows = strataDao.findAll().associateBy { it.name }
      assertEquals(
          Instant.EPOCH,
          strataRows["S1"]?.boundaryModifiedTime,
          "Stratum with no boundary change",
      )
      assertEquals(editTime, strataRows["S2"]?.boundaryModifiedTime, "Stratum with boundary change")
    }

    @Test
    fun `publishes event if site was edited`() {
      val results = runScenario(newSite(), newSite(width = 600))

      val monitoringPlotIds =
          results.edited.strata[0].substrata[0].monitoringPlots.map { it.id }.toSet()

      eventPublisher.assertEventPublished(
          PlantingSiteMapEditedEvent(
              results.edited,
              results.plantingSiteEdit,
              ReplacementResult(monitoringPlotIds, emptySet()),
          )
      )
    }

    @Test
    fun `reshaping a stratum without changing settings does not record settings history`() {
      val existing = createSite(newSite())
      eventPublisher.clear()

      store.applyPlantingSiteEdit(calculateSiteEdit(existing, newSite(width = 600)))

      eventPublisher.assertEventPublished { it is PlantingSiteMapEditedEvent }
      eventPublisher.assertEventNotPublished<StratumPlotSelectionSettingsChangedEvent>()
    }

    @Test
    fun `does not publish event if edit was a no-op`() {
      runScenario(
          initial = newSite { stratum(plantNumPermanent = 1) { substratum { permanent() } } },
          desired = newSite { stratum(plantNumPermanent = 1) },
      )

      eventPublisher.assertEventNotPublished<PlantingSiteMapEditedEvent>()
    }

    @Test
    fun `throws exception if edit results in duplicate permanent indexes`() {
      val existing = createSite(newSite())

      assertThrows<IllegalStateException> {
        store.applyPlantingSiteEdit(
            PlantingSiteEdit(
                areaHaDifference = BigDecimal.ZERO,
                desiredModel = existing,
                existingModel = existing,
                stratumEdits =
                    listOf(
                        StratumEdit.Update(
                            addedRegion = rectangle(0),
                            areaHaDifference = BigDecimal.ZERO,
                            desiredModel = existing.strata[0],
                            existingModel = existing.strata[0],
                            monitoringPlotEdits =
                                listOf(
                                    MonitoringPlotEdit.Create(existing.boundary!!, 1),
                                    MonitoringPlotEdit.Create(existing.boundary, 1),
                                    MonitoringPlotEdit.Create(existing.boundary, 2),
                                    MonitoringPlotEdit.Create(existing.boundary, 2),
                                ),
                            substratumEdits = emptyList(),
                            removedRegion = rectangle(0),
                        )
                    ),
            )
        )
      }
    }

    @Test
    fun `throws exception if no permission to update site`() {
      val existing = store.createPlantingSite(newSite().copy(organizationId = organizationId))

      every { user.canUpdatePlantingSite(any()) } returns false

      assertThrows<AccessDeniedException> {
        store.applyPlantingSiteEdit(calculateSiteEdit(existing, newSite(width = 600)))
      }
    }

    @Test
    fun `creates new monitoring plots in requested regions`() {
      val initial = newSite(width = 501)
      val expected = newSite(width = 1000) { stratum(plantNumPermanent = 4) }
      val existingArea = initial.boundary!!
      val newArea = rectangle(x = 500, width = 500, height = 500)

      val (edited) =
          runScenario(
              initial = initial,
              desired = expected,
              expectedPlotCounts = listOf(existingArea to 2, newArea to 2),
          )

      assertPermanentPlotRegions(
          edited,
          mapOf(
              1 to existingArea,
              2 to newArea,
              3 to existingArea,
              4 to newArea,
          ),
      )
    }

    @Test
    fun `moves existing monitoring plots between substrata`() {
      val initial = newSite {
        stratum {
          substratum {
            permanent(x = 0)
            permanent(x = 300)
            permanent(x = 30)
            permanent(x = 330)
          }
        }
      }
      val expected = newSite {
        stratum(plantNumPermanent = 4) {
          substratum(width = 250)
          substratum(width = 250)
        }
      }

      val (edited) = runScenario(initial = initial, desired = expected)

      assertSubstratumPermanentIndexes(
          edited,
          mapOf("Sub1" to listOf(1, 3), "Sub2" to listOf(2, 4)),
      )
    }

    @Test
    fun `creates and adopts monitoring plots with permanent index renumbering`() {
      // This scenario is from the PRD and the edit calculation is covered in
      // PlantingSiteEditCalculatorV2Test.
      val initial =
          newSite(x = 0, width = 1000) {
            stratum(name = "A", x = 0, width = 500, plantNumPermanent = 8, plantNumTemporary = 3) {
              substratum {
                permanent(plotNumber = 1, x = 300, y = 0)
                permanent(plotNumber = 2, x = 300, y = 30)
                permanent(plotNumber = 4, x = 300, y = 60)
                permanent(plotNumber = 7, x = 300, y = 90)
              }
            }
            stratum(
                name = "B",
                x = 500,
                width = 500,
                plantNumPermanent = 8,
                plantNumTemporary = 3,
            ) {
              substratum {
                permanent(plotNumber = 16, x = 600, y = 0)
                permanent(plotNumber = 18, x = 600, y = 30)
                permanent(plotNumber = 19, x = 600, y = 60)
                permanent(plotNumber = 23, x = 600, y = 90)
                permanent(plotNumber = 25, x = 600, y = 120)
                permanent(plotNumber = 26, x = 600, y = 150)
                permanent(plotNumber = 27, x = 600, y = 180)
              }
            }
          }

      // 44% overlaps with old stratum A, 56% doesn't.
      val desired =
          newSite(x = 280, width = 500) {
            gridOrigin = point(1)
            stratum(name = "A", plantNumPermanent = 11, plantNumTemporary = 3) {}
          }

      runScenario(initial = initial, desired = desired)

      assertEquals(
          mapOf(
              16L to 1,
              1L to 2,
              18L to 3,
              2L to 4,
              19L to 5,
              4L to 6,
              23L to 7,
              25L to 8,
              7L to 9,
              26L to 10,
              29L to 11, // Newly-created plot
              27L to null,
          ),
          monitoringPlotsDao.findAll().associate { it.plotNumber to it.permanentIndex },
          "Permanent indexes for each plot number",
      )
    }

    @Test
    fun `moves existing monitoring plots between strata`() {
      val initial = newSite {
        stratum(name = "A") {
          substratum {
            permanent(plotNumber = 1, x = 100)
            permanent(plotNumber = 2, x = 400)
          }
        }
      }

      val desired = newSite {
        stratum(width = 300, name = "A", plantNumPermanent = 1)
        stratum(name = "B", plantNumPermanent = 1)
      }

      val (edited) = runScenario(initial = initial, desired = desired)

      assertSubstratumPermanentIndexes(edited, mapOf("Sub1" to listOf(1), "Sub2" to listOf(1)))
      assertSubstratumPlotNumbers(edited, mapOf("Sub1" to listOf(1L), "Sub2" to listOf(2L)))
    }

    @Test
    fun `retains stratum and substratum IDs on rename`() {
      val initial = newSite {
        stratum(name = "A", plantNumPermanent = 1, width = 250) {
          substratum(name = "Substratum")
        }
        stratum(name = "B", plantNumPermanent = 1, width = 250) {
          substratum(name = "Substratum")
        }
      }

      val desired = newSite {
        stratum(name = "C", stableId = StableId("A"), plantNumPermanent = 1, width = 250) {
          substratum(name = "Substratum", stableId = StableId("A-Substratum"))
        }
        stratum(name = "D", stableId = StableId("B"), plantNumPermanent = 1, width = 250) {
          substratum(name = "Substratum", stableId = StableId("B-Substratum"))
        }
      }

      val (edited, existing) = runScenario(initial = initial, desired = desired)

      val existingStrata = existing.strata.associateBy { it.name }

      assertEquals(
          mapOf("C" to existingStrata["A"]!!.id, "D" to existingStrata["B"]!!.id),
          edited.strata.associate { it.name to it.id },
          "Stratum IDs",
      )
      assertEquals(
          mapOf(
              "C-Substratum" to existingStrata["A"]!!.substrata.first().id,
              "D-Substratum" to existingStrata["B"]!!.substrata.first().id,
          ),
          edited.strata.flatMap { it.substrata }.associate { it.fullName to it.id },
          "Substratum IDs",
      )
    }

    @Test
    fun `can swap stratum names`() {
      val initial = newSite {
        stratum(name = "A", width = 250)
        stratum(name = "B")
      }

      val desired = newSite {
        stratum(
            name = "A",
            stableId = StableId("B"),
            x = 250,
            width = 250,
            plantNumPermanent = 3,
        ) {
          substratum(stableId = StableId("B-S2"))
        }
        stratum(
            name = "B",
            stableId = StableId("A"),
            x = 0,
            width = 250,
            plantNumPermanent = 4,
        ) {
          substratum(stableId = StableId("A-S1"))
        }
      }

      val (edited, existing) = runScenario(initial, desired)

      assertEquals(
          mapOf("A" to StableId("B"), "B" to StableId("A")),
          edited.strata.associate { it.name to it.stableId },
          "Stable IDs for stratum names after name swap",
      )
      assertEquals(
          existing.strata.associate { it.stableId to it.id },
          edited.strata.associate { it.stableId to it.id },
          "Stratum IDs by stable ID after name swap",
      )

      assertEquals(
          mapOf("A" to 3, "B" to 4),
          edited.strata.associate { stratum ->
            stratum.name to stratum.substrata.sumOf { it.monitoringPlots.size }
          },
          "Monitoring plots in each stratum",
      )
    }

    @Test
    fun `can swap substratum names`() {
      val initial = newSite {
        stratum {
          substratum(name = "Sub1", stableId = StableId("Sub1"), width = 250)
          substratum(name = "Sub2", stableId = StableId("Sub2"))
        }
      }

      val desired = newSite {
        stratum {
          substratum(name = "Sub1", stableId = StableId("Sub2"), x = 250, width = 250)
          substratum(name = "Sub2", stableId = StableId("Sub1"), x = 0, width = 250)
        }
      }

      val (edited, existing) = runScenario(initial, desired)

      assertEquals(
          mapOf("Sub1" to StableId("Sub2"), "Sub2" to StableId("Sub1")),
          edited.strata.single().substrata.associate { it.name to it.stableId },
          "Stable IDs for substratum names after name swap",
      )
      assertEquals(
          existing.strata.single().substrata.associate { it.stableId to it.id },
          edited.strata.single().substrata.associate { it.stableId to it.id },
          "Substratum IDs by stable ID after name swap",
      )
    }

    @Test
    fun `can create stratum with same name as deleted stratum`() {
      val initial = newSite { stratum(name = "Z1", stableId = StableId("old")) }
      val desired = newSite { stratum(name = "Z1", stableId = StableId("new")) }

      val (edited, existing) = runScenario(initial, desired)

      assertEquals(StableId("new"), edited.strata.single().stableId, "Stable ID")
      assertNotEquals(existing.strata.single().id, edited.strata.single().id, "Stratum ID")
    }

    @Test
    fun `can create substratum with same name as deleted substratum`() {
      val initial = newSite {
        stratum { substratum(name = "Sub1", stableId = StableId("old")) }
      }
      val desired = newSite {
        stratum { substratum(name = "Sub1", stableId = StableId("new")) }
      }

      val (edited, existing) = runScenario(initial, desired)

      val editedSubstratum = edited.strata.single().substrata.single()
      assertEquals(StableId("new"), editedSubstratum.stableId, "Stable ID")
      assertNotEquals(
          existing.strata.single().substrata.single().id,
          editedSubstratum.id,
          "Substratum ID",
      )
    }

    @Test
    fun `moves existing substrata between strata`() {
      val initial = newSite {
        stratum(name = "A", plantNumPermanent = 2) {
          substratum(name = "Substratum 1", width = 250) { permanent() }
          substratum(name = "Substratum 2", width = 250) { permanent() }
        }
      }

      val desired = newSite {
        stratum(name = "A", plantNumPermanent = 1, width = 250) {
          substratum(name = "Substratum 1")
        }
        stratum(name = "B", plantNumPermanent = 1, width = 250) {
          substratum(name = "Substratum 2", stableId = StableId("A-Substratum 2"))
        }
      }

      val (edited, existing) = runScenario(initial = initial, desired = desired)

      val existingSubstratum2 = existing.strata[0].substrata[1]
      val editedSubstratum2 = edited.strata[1].substrata[0]

      assertEquals(existingSubstratum2.id, editedSubstratum2.id, "ID of moved substratum")
      assertEquals(
          existingSubstratum2.monitoringPlots[0].copy(permanentIndex = 1),
          editedSubstratum2.monitoringPlots[0],
          "Monitoring plot in moved substratum",
      )
    }

    @Test
    fun `moves substratum from deleted stratum to new one, perhaps because the stratum was renamed`() {
      val initial = newSite {
        stratum(name = "A", plantNumPermanent = 1) {
          substratum(name = "Substratum") { permanent() }
        }
      }

      val desired = newSite {
        stratum(name = "B", plantNumPermanent = 1) {
          substratum(name = "Substratum", stableId = StableId("A-Substratum"))
        }
      }

      val (edited, existing) = runScenario(initial = initial, desired = desired)

      val existingSubstratum = existing.strata[0].substrata[0]
      val editedSubstratum = edited.strata[0].substrata[0]

      assertEquals(existingSubstratum.id, editedSubstratum.id, "ID of moved substratum")
      assertEquals(
          existingSubstratum.monitoringPlots[0].copy(permanentIndex = 1),
          editedSubstratum.monitoringPlots[0],
          "Monitoring plot in moved substratum",
      )
    }

    @Nested
    inner class AdHocPlots {
      @Test
      fun `moves ad-hoc plot to the substratum it overlaps after an edit`() {
        val existing = createSite(newSite { stratum { substratum() } })
        val adHocPlotId =
            insertAdHocPlot(existing, x = 300, substratumId = existing.strata[0].substrata[0].id)

        val edited =
            store.applyPlantingSiteEdit(
                calculateSiteEdit(
                    existing,
                    newSite {
                      stratum {
                        substratum(width = 250)
                        substratum()
                      }
                    },
                )
            )

        val sub2Id = edited.strata.single().substrata.single { it.name == "Sub2" }.id
        assertAdHocPlotSubstratum(adHocPlotId, sub2Id)
        assertNull(monitoringPlotsDao.fetchOneById(adHocPlotId)!!.permanentIndex, "Permanent index")
        assertEquals(
            emptyList<Any>(),
            edited.strata
                .flatMap { it.substrata }
                .flatMap { it.monitoringPlots }
                .filter { it.id == adHocPlotId },
            "Ad-hoc plot should not be in site model",
        )
      }

      @Test
      fun `points ad-hoc plot history at new substratum history when substratum is unchanged`() {
        val existing = createSite(newSite(width = 500) { stratum { substratum() } })
        val substratumId = existing.strata[0].substrata[0].id
        val adHocPlotId = insertAdHocPlot(existing, x = 30, substratumId = substratumId)

        store.applyPlantingSiteEdit(
            calculateSiteEdit(existing, newSite(width = 600) { stratum { substratum() } })
        )

        assertAdHocPlotSubstratum(adHocPlotId, substratumId)
      }

      @Test
      fun `removes ad-hoc plot from deleted substratum`() {
        val existing =
            createSite(
                newSite(width = 750) {
                  stratum(width = 750) {
                    substratum(width = 500)
                    substratum()
                  }
                }
            )
        val adHocPlotId =
            insertAdHocPlot(existing, x = 600, substratumId = existing.strata[0].substrata[1].id)

        store.applyPlantingSiteEdit(calculateSiteEdit(existing, newSite(width = 500)))

        assertAdHocPlotSubstratum(adHocPlotId, null)
      }

      @Test
      fun `adds ad-hoc plot to substratum when site expands to cover it`() {
        val existing = createSite(newSite(width = 500))
        val adHocPlotId = insertAdHocPlot(existing, x = 600, substratumId = null)

        val edited = store.applyPlantingSiteEdit(calculateSiteEdit(existing, newSite(width = 750)))

        assertAdHocPlotSubstratum(adHocPlotId, edited.strata.single().substrata.single().id)
      }

      private fun insertAdHocPlot(
          site: ExistingPlantingSiteModel,
          x: Int,
          substratumId: SubstratumId?,
      ): MonitoringPlotId =
          insertMonitoringPlot(
              boundary = rectanglePolygon(30, 30, x, 0),
              isAdHoc = true,
              isAvailable = false,
              plantingSiteId = site.id,
              substratumId = substratumId,
          )

      private fun assertAdHocPlotSubstratum(
          monitoringPlotId: MonitoringPlotId,
          expectedSubstratumId: SubstratumId?,
      ) {
        val plantingSiteId = monitoringPlotsDao.fetchOneById(monitoringPlotId)!!.plantingSiteId!!
        val latestSiteHistoryId =
            dslContext
                .select(DSL.max(PLANTING_SITE_HISTORIES.ID))
                .from(PLANTING_SITE_HISTORIES)
                .where(PLANTING_SITE_HISTORIES.PLANTING_SITE_ID.eq(plantingSiteId))
                .fetchSingle()
                .value1()
        val expectedSubstratumHistoryId = expectedSubstratumId?.let { substratumId ->
          dslContext
              .select(DSL.max(SUBSTRATUM_HISTORIES.ID))
              .from(SUBSTRATUM_HISTORIES)
              .where(SUBSTRATUM_HISTORIES.SUBSTRATUM_ID.eq(substratumId))
              .fetchSingle()
              .value1()
        }
        val history =
            dslContext
                .selectFrom(MONITORING_PLOT_HISTORIES)
                .where(MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID.eq(monitoringPlotId))
                .and(MONITORING_PLOT_HISTORIES.PLANTING_SITE_HISTORY_ID.eq(latestSiteHistoryId))
                .fetchSingle()

        assertEquals(
            expectedSubstratumId,
            monitoringPlotsDao.fetchOneById(monitoringPlotId)!!.substratumId,
            "Current substratum ID",
        )
        assertEquals(expectedSubstratumId, history.substratumId, "History substratum ID")
        assertEquals(
            expectedSubstratumHistoryId,
            history.substratumHistoryId,
            "Substratum history ID",
        )
      }
    }

    private fun createSite(initial: NewPlantingSiteModel): ExistingPlantingSiteModel {
      clock.instant = Instant.EPOCH

      // createPlantingSite doesn't create monitoring plots since they are expected to be created
      // on demand later on, so we need to create them ourselves.
      val existingWithoutPlots =
          store.createPlantingSite(initial.copy(organizationId = organizationId))

      val maxPlotNumber =
          initial.strata.maxOfOrNull { initialStratum ->
            val existingStratum =
                existingWithoutPlots.strata.single { it.name == initialStratum.name }

            initialStratum.substrata.maxOfOrNull { initialSubstratum ->
              val existingSubstratum =
                  existingStratum.substrata.single { it.name == initialSubstratum.name }

              initialSubstratum.monitoringPlots.maxOfOrNull { initialPlot ->
                insertMonitoringPlot(
                    boundary = initialPlot.boundary,
                    isAvailable = initialPlot.isAvailable,
                    permanentIndex = initialPlot.permanentIndex,
                    plantingSiteId = existingWithoutPlots.id,
                    substratumId = existingSubstratum.id,
                    plotNumber = initialPlot.plotNumber,
                )

                initialPlot.plotNumber
              } ?: 0L
            } ?: 0L
          } ?: 0L

      // Applying the edit may cause new plots to be created, and we don't want their plot numbers
      // to collide with the plots we've just inserted.
      do {
        val nextPlotNumber =
            identifierGenerator.generateNumericIdentifier(
                organizationId,
                NumericIdentifierType.PlotNumber,
            )
      } while (nextPlotNumber <= maxPlotNumber)

      val existing = store.fetchSiteById(existingWithoutPlots.id, PlantingSiteDepth.Plot)
      return existing
    }

    /**
     * Runs a scenario and asserts that the results are correct.
     * 1. Creates a new site with an initial configuration
     * 2. Calculates the edit to turn it into a desired configuration
     * 3. Applies the edit
     * 4. Compares the result to an expected configuration
     *
     * Since monitoring plots can be created at random locations, we can't compare them to a fixed
     * list of expected values. Instead, we assert that there are the expected number of plots in
     * specific regions.
     */
    private fun runScenario(
        initial: NewPlantingSiteModel,
        desired: NewPlantingSiteModel,
        expected: NewPlantingSiteModel = desired,
        expectedPlotCounts: List<Pair<Geometry, Int>>? = null,
        getSubstrataToMarkIncomplete: (ExistingPlantingSiteModel) -> Set<SubstratumId> = {
          emptySet()
        },
    ): ScenarioResults {
      val existing = createSite(initial)

      val plantingSiteEdit = calculateSiteEdit(existing, desired)

      clock.instant = editTime
      val substrataToMarkIncomplete = getSubstrataToMarkIncomplete(existing)
      val edited = store.applyPlantingSiteEdit(plantingSiteEdit, substrataToMarkIncomplete)

      fun NewPlantingSiteModel.withoutMonitoringPlots() =
          copy(
              strata =
                  strata.map { stratum ->
                    stratum.copy(
                        substrata =
                            stratum.substrata.map { substratum ->
                              substratum.copy(monitoringPlots = emptyList())
                            }
                    )
                  }
          )

      val expectedWithoutMonitoringPlots = expected.withoutMonitoringPlots()
      val editedWithoutMonitoringPlots = edited.toNew().withoutMonitoringPlots()
      if (!expectedWithoutMonitoringPlots.equals(editedWithoutMonitoringPlots, 0.00001)) {
        assertEquals(
            expectedWithoutMonitoringPlots,
            editedWithoutMonitoringPlots,
            "Planting site after edit",
        )
      }

      val editedMonitoringPlots =
          edited.strata.flatMap { stratum ->
            stratum.substrata.flatMap { substratum -> substratum.monitoringPlots }
          }

      if (expectedPlotCounts != null) {
        val actualPlotCounts = expectedPlotCounts.map { (boundary, _) ->
          boundary to editedMonitoringPlots.count { it.boundary.nearlyCoveredBy(boundary) }
        }

        assertEquals(
            expectedPlotCounts,
            actualPlotCounts,
            "Number of monitoring plots in regions of edited site",
        )
      }

      if (plantingSiteEdit.stratumEdits.any { !it.isNoOp() }) {
        assertHistories(existing, edited)
      }

      return ScenarioResults(edited, existing, plantingSiteEdit)
    }

    private fun calculateSiteEdit(
        existing: ExistingPlantingSiteModel,
        desired: AnyPlantingSiteModel,
    ): PlantingSiteEdit {
      val calculator = PlantingSiteEditCalculator(existing, desired)
      return calculator.calculateSiteEdit()
    }

    private fun assertHistories(
        existing: ExistingPlantingSiteModel,
        edited: ExistingPlantingSiteModel,
    ) {
      val siteHistories = plantingSiteHistoriesDao.fetchByPlantingSiteId(existing.id)
      val existingSiteHistory =
          siteHistories.firstOrNull { it.createdTime == Instant.EPOCH }
              ?: fail("No site history for initial creation")
      val editedSiteHistory =
          siteHistories.firstOrNull { it.createdTime == editTime }
              ?: fail("No site history for edit")

      assertEquals(2, siteHistories.size, "Number of site history entries")
      assertEquals(
          PlantingSiteHistoriesRow(
              areaHa = existing.areaHa,
              boundary = existing.boundary,
              createdBy = user.userId,
              createdTime = Instant.EPOCH,
              exclusion = existing.exclusion,
              gridOrigin = existing.gridOrigin,
              id = existingSiteHistory.id,
              plantingSiteId = existing.id,
          ),
          existingSiteHistory,
          "Existing site history",
      )
      assertEquals(
          PlantingSiteHistoriesRow(
              areaHa = edited.areaHa,
              boundary = edited.boundary,
              createdBy = user.userId,
              createdTime = editTime,
              exclusion = edited.exclusion,
              gridOrigin = existing.gridOrigin,
              id = editedSiteHistory.id,
              plantingSiteId = existing.id,
          ),
          editedSiteHistory,
          "Edited site history",
      )

      val editedStratumHistories =
          stratumHistoriesDao.fetchByPlantingSiteHistoryId(editedSiteHistory.id!!)

      assertEquals(
          edited.strata.size,
          editedStratumHistories.size,
          "Number of stratum histories from edit",
      )
      assertEquals(
          edited.strata
              .map { stratum ->
                StratumHistoriesRow(
                    areaHa = stratum.areaHa,
                    boundary = stratum.boundary,
                    name = stratum.name,
                    plantingSiteHistoryId = editedSiteHistory.id,
                    stratumId = stratum.id,
                    stableId = stratum.stableId,
                )
              }
              .toSet(),
          editedStratumHistories.map { it.copy(id = null) }.toSet(),
          "Stratum histories from edit",
      )

      val editedSubstratumHistories =
          substratumHistoriesDao.fetchByStratumHistoryId(
              *editedStratumHistories.map { it.id!! }.toTypedArray()
          )

      assertTableEquals(
          edited.strata.flatMap { stratum ->
            val stratumHistoryId = editedStratumHistories.first { it.stratumId == stratum.id }.id
            stratum.substrata.map { substratum ->
              SubstratumHistoriesRecord(
                  areaHa = substratum.areaHa,
                  boundary = substratum.boundary,
                  fullName = substratum.fullName,
                  name = substratum.name,
                  substratumId = substratum.id,
                  stratumHistoryId = stratumHistoryId,
                  stableId = substratum.stableId,
              )
            }
          },
          "Substratum histories from edit",
          where =
              SUBSTRATUM_HISTORIES.stratumHistories.PLANTING_SITE_HISTORY_ID.eq(
                  editedSiteHistory.id
              ),
      )

      val substratumPlotIds =
          edited.strata
              .flatMap { stratum ->
                stratum.substrata.flatMap { substratum -> substratum.monitoringPlots.map { it.id } }
              }
              .toSet()

      val ejectedPlotHistories =
          existing.strata.flatMap { stratum ->
            stratum.substrata.flatMap { substratum ->
              substratum.monitoringPlots
                  .filter { it.id !in substratumPlotIds }
                  .map { plot ->
                    MonitoringPlotHistoriesRecord(
                        createdBy = user.userId,
                        createdTime = editTime,
                        monitoringPlotId = plot.id,
                        plantingSiteHistoryId = editedSiteHistory.id,
                        plantingSiteId = edited.id,
                    )
                  }
            }
          }

      val substratumPlotHistories =
          edited.strata.flatMap { stratum ->
            stratum.substrata.flatMap { substratum ->
              val substratumHistoryId =
                  editedSubstratumHistories.first { it.substratumId == substratum.id }.id
              substratum.monitoringPlots.map { plot ->
                MonitoringPlotHistoriesRecord(
                    createdBy = user.userId,
                    createdTime = editTime,
                    monitoringPlotId = plot.id,
                    plantingSiteHistoryId = editedSiteHistory.id,
                    plantingSiteId = edited.id,
                    substratumHistoryId = substratumHistoryId,
                    substratumId = substratum.id,
                )
              }
            }
          }

      val expectedPlotHistories = ejectedPlotHistories + substratumPlotHistories

      if (expectedPlotHistories.isNotEmpty()) {
        assertTableEquals(
            expectedPlotHistories,
            "Monitoring plot histories from edit",
            where = MONITORING_PLOT_HISTORIES.PLANTING_SITE_HISTORY_ID.eq(editedSiteHistory.id),
        )
      }

      eventPublisher.assertEventPublished(
          PlantingSiteHistoryCreatedEvent(
              plantingSiteId = existing.id,
              plantingSiteHistoryId = editedSiteHistory.id!!,
          ),
          "Published new planting site history event",
      )
    }
  }

  /**
   * Asserts that each permanent plot is located somewhere in a particular region. This is used to
   * test random plot placement.
   *
   * @param expected Map of permanent indexes to expected regions.
   */
  private fun assertPermanentPlotRegions(
      edited: ExistingPlantingSiteModel,
      expected: Map<Int, Geometry>,
  ) {
    val editedMonitoringPlots =
        edited.strata.flatMap { stratum ->
          stratum.substrata.flatMap { substratum -> substratum.monitoringPlots }
        }
    val editedPermanentIndexes = editedMonitoringPlots.mapNotNull { it.permanentIndex }.sorted()
    val expectedPermanentIndexes = expected.keys.sorted()
    assertEquals(expectedPermanentIndexes, editedPermanentIndexes, "Permanent indexes after edit")

    val plotsNotInExpectedRegions =
        editedMonitoringPlots
            .filter { plot ->
              plot.permanentIndex != null &&
                  !plot.boundary.nearlyCoveredBy(expected[plot.permanentIndex]!!)
            }
            .map { it.permanentIndex!! }
            .sorted()

    assertEquals(emptyList<Int>(), plotsNotInExpectedRegions, "Plots not in expected regions")
  }

  /**
   * Asserts that each substratum contains the expected list of permanent indexes and non-permanent
   * plots. Requires that substratum names be unique across strata.
   *
   * @param expected Map of substratum names to sorted lists of expected permanent indexes. Use
   *   nulls to expect non-permanent plots.
   */
  private fun assertSubstratumPermanentIndexes(
      site: AnyPlantingSiteModel,
      expected: Map<String, List<Int?>>,
  ) {
    val actual =
        site.strata
            .flatMap { stratum ->
              stratum.substrata.map { substratum ->
                substratum.name to
                    substratum.monitoringPlots
                        .map { it.permanentIndex }
                        .sortedBy { it ?: Int.MAX_VALUE }
              }
            }
            .toMap()

    assertEquals(expected, actual, "Permanent indexes in each substratum")
  }

  /**
   * Asserts that each substratum contains the expected list of plot numbers. Requires that
   * substratum names be unique across strata.
   *
   * @param expected Map of substratum names to sorted lists of expected plot numbers.
   */
  private fun assertSubstratumPlotNumbers(
      site: AnyPlantingSiteModel,
      expected: Map<String, List<Long>>,
  ) {
    val actual =
        site.strata
            .flatMap { stratum ->
              stratum.substrata.map { substratum ->
                substratum.name to substratum.monitoringPlots.map { it.plotNumber }.sorted()
              }
            }
            .toMap()

    assertEquals(expected, actual, "Plot numbers in each substratum")
  }

  private data class ScenarioResults(
      val edited: ExistingPlantingSiteModel,
      val existing: ExistingPlantingSiteModel,
      val plantingSiteEdit: PlantingSiteEdit,
  )
}
