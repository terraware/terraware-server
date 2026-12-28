package com.terraformation.backend.seedbank.db

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.SeedQuantityUnits
import com.terraformation.backend.db.seedbank.WithdrawalPurpose
import com.terraformation.backend.db.seedbank.tables.pojos.AccessionsRow
import com.terraformation.backend.seedbank.model.CollectionAgeBand
import com.terraformation.backend.seedbank.model.Geolocation
import com.terraformation.backend.seedbank.model.SeedBankCollectionPoint
import com.terraformation.backend.seedbank.model.SeedBankDashboardActivityMonth
import com.terraformation.backend.seedbank.model.SeedBankDashboardCollectionSites
import com.terraformation.backend.seedbank.model.SeedBankDashboardScope
import com.terraformation.backend.seedbank.model.SeedBankDashboardSummary
import com.terraformation.backend.seedbank.model.SeedBankDashboardViability
import com.terraformation.backend.seedbank.model.SeedBankSpeciesInventory
import com.terraformation.backend.seedbank.model.SpeciesInventoryEntry
import com.terraformation.backend.seedbank.model.SpeciesInventoryOrder
import com.terraformation.backend.seedbank.model.SpeciesViability
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class SeedBankDashboardStoreTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser
  private val geolocationStore by lazy { GeolocationStore(dslContext, clock) }
  private val store by lazy { SeedBankDashboardStore(clock, dslContext) }

  @BeforeEach
  fun setUp() {
    insertOrganization()
    insertOrganizationUser(role = Role.Admin)
    insertFacility(timeZone = ZoneId.of("America/Los_Angeles"))
    clock.instant = Instant.parse("2026-12-22T12:00:00Z")
  }

  @Test
  fun `collection site coverage counts accessions rather than points`() {
    val facility = inserted.facilityId
    val project = insertProject()
    val withCoordinates = insertAccession(projectId = project, stateId = AccessionState.UsedUp)
    insertAccession()
    insertAccession(projectId = project)
    val otherFacility = insertFacility()
    val outsideFacility = insertAccession(facilityId = otherFacility, projectId = project)
    val first = Geolocation(BigDecimal("1.0000000"), BigDecimal("2.0000000"))
    val second = Geolocation(BigDecimal("3.0000000"), BigDecimal("4.0000000"))
    geolocationStore.updateGeolocations(withCoordinates, null, setOf(first, second))
    geolocationStore.updateGeolocations(outsideFacility, null, setOf(first))
    val scope =
        SeedBankDashboardScope(inserted.organizationId, facilityId = facility, projectId = project)

    val sites = store.fetchCollectionSites(scope)
    val noProjectSites = store.fetchCollectionSites(scope.copy(projectId = null, noProject = true))

    assertEquals(
        SeedBankDashboardCollectionSites(
            accessionsWithCoordinates = 1,
            points =
                listOf(
                    SeedBankCollectionPoint(withCoordinates, first.latitude, first.longitude),
                    SeedBankCollectionPoint(withCoordinates, second.latitude, second.longitude),
                ),
            totalAccessions = 2,
        ),
        sites,
        "Collection sites for the selected seed bank and project",
    )
    assertEquals(
        SeedBankDashboardCollectionSites(0, emptyList(), 1),
        noProjectSites,
        "Collection sites for accessions without a project",
    )
  }

  @Test
  fun `viability ranks species before rounding their averages`() {
    val highest = insertSpecies()
    val lowest = insertSpecies()
    mapOf(highest to listOf(72, 72, 73), lowest to listOf(72)).forEach { (speciesId, percents) ->
      percents.forEach { percent ->
        val accession = insertAccession(speciesId = speciesId, stateId = AccessionState.InStorage)
        insertViabilityTest(accessionId = accession, totalPercentGerminated = percent)
      }
    }

    val viability = store.fetchViability(SeedBankDashboardScope(inserted.organizationId))

    assertEquals(
        listOf(lowest, highest),
        viability.lowestSpecies.map { it.speciesId },
        "Lowest first",
    )
    assertEquals(
        listOf(highest, lowest),
        viability.highestSpecies.map { it.speciesId },
        "Highest first",
    )
    assertEquals(
        listOf(72, 72),
        viability.highestSpecies.map { it.averageRecentViability },
        "Rounded averages",
    )
  }

  @Test
  fun `viability ranks stored accessions by their latest completed result`() {
    clock.instant = Instant.parse("2026-12-23T00:00:00Z")
    val project = insertProject()
    val low = insertSpecies(scientificName = "Acacia dealbata")
    val high = insertSpecies(scientificName = "Acacia confusa", commonName = "Taiwan acacia")
    val lowAccession =
        insertAccession(projectId = project, speciesId = low, stateId = AccessionState.InStorage)
    val highAccession =
        insertAccession(projectId = project, speciesId = high, stateId = AccessionState.InStorage)
    val unassigned = insertAccession(projectId = project, stateId = AccessionState.InStorage)
    val usedUp =
        insertAccession(projectId = project, speciesId = low, stateId = AccessionState.UsedUp)
    val anotherProject = insertAccession(speciesId = high, stateId = AccessionState.InStorage)
    val earlier = LocalDate.of(2024, 12, 22)
    val today = LocalDate.of(2026, 12, 22)
    insertViabilityTest(accessionId = lowAccession, startDate = earlier, totalPercentGerminated = 0)
    insertViabilityTest(accessionId = lowAccession, startDate = today)
    insertViabilityTest(
        accessionId = lowAccession,
        endDate = today.plusDays(1),
        totalPercentGerminated = 99,
    )
    insertViabilityTest(
        accessionId = highAccession,
        startDate = earlier,
        endDate = today,
        totalPercentGerminated = 81,
    )
    insertViabilityTest(
        accessionId = highAccession,
        startDate = today.minusDays(1),
        totalPercentGerminated = 21,
    )
    insertViabilityTest(accessionId = unassigned, totalPercentGerminated = 80)
    insertViabilityTest(accessionId = usedUp, endDate = today, totalPercentGerminated = 100)
    insertViabilityTest(accessionId = anotherProject, endDate = today, totalPercentGerminated = 100)
    val scope = SeedBankDashboardScope(inserted.organizationId, projectId = project)

    val viability = store.fetchViability(scope)
    val empty = store.fetchViability(scope.copy(projectId = insertProject()))

    val lowSpecies = SpeciesViability(0, null, "Acacia dealbata", low, 1)
    val highSpecies = SpeciesViability(81, "Taiwan acacia", "Acacia confusa", high, 1)
    assertEquals(
        SeedBankDashboardViability(
            averageRecentViability = 54,
            highestSpecies = listOf(highSpecies, lowSpecies),
            lowestSpecies = listOf(lowSpecies, highSpecies),
            testedAccessions = 3,
        ),
        viability,
        "Viability for the selected seed bank and project",
    )
    assertEquals(
        SeedBankDashboardViability(null, emptyList(), emptyList(), 0),
        empty,
        "Empty project",
    )
  }

  @Test
  fun `activity combines each seed bank's local months and matches the summary nursery count`() {
    clock.instant = Instant.parse("2027-01-01T00:00:00Z")
    val west = inserted.facilityId
    val east = insertFacility(timeZone = ZoneId.of("Asia/Tokyo"))
    val project = insertProject()
    val usedUp =
        insertAccession(
            AccessionsRow(collectedDate = LocalDate.of(2026, 1, 31)),
            facilityId = west,
            projectId = project,
            stateId = AccessionState.UsedUp,
        )
    val current =
        insertAccession(
            AccessionsRow(collectedDate = LocalDate.of(2027, 1, 1)),
            projectId = project,
        )
    insertAccession(AccessionsRow(collectedDate = LocalDate.of(2026, 1, 31)), projectId = project)
    insertAccession(
        AccessionsRow(collectedDate = LocalDate.of(2027, 1, 1)),
        facilityId = west,
        projectId = project,
    )
    insertAccession(projectId = project)
    insertAccession(AccessionsRow(collectedDate = LocalDate.of(2027, 1, 1)))
    repeat(2) {
      insertSeedbankWithdrawal(
          accessionId = usedUp,
          batchId = null,
          date = LocalDate.of(2026, 1, 31),
          purpose = WithdrawalPurpose.Nursery,
          withdrawnQuantity = BigDecimal("1.6"),
          withdrawnUnitsId = SeedQuantityUnits.Seeds,
      )
    }
    insertSeedbankWithdrawal(
        accessionId = current,
        batchId = null,
        date = LocalDate.of(2027, 1, 1),
        estimatedCount = 7,
        withdrawnQuantity = BigDecimal.TEN,
    )
    insertSeedbankWithdrawal(
        accessionId = current,
        batchId = null,
        date = LocalDate.of(2027, 1, 1),
        purpose = WithdrawalPurpose.OutPlanting,
        withdrawnQuantity = BigDecimal.TEN,
    )
    val scope = SeedBankDashboardScope(inserted.organizationId, projectId = project)

    val activity = store.fetchActivity(scope)
    val westActivity = store.fetchActivity(scope.copy(facilityId = west))
    val eastActivity = store.fetchActivity(scope.copy(facilityId = east))

    fun month(month: YearMonth, count: Int = 0, nursery: Long = 0, other: Long = 0) =
        SeedBankDashboardActivityMonth(
            accessionsCollected = count,
            month = month,
            seedsWithdrawnByPurpose =
                mapOf(
                    WithdrawalPurpose.Nursery to nursery,
                    WithdrawalPurpose.OutPlanting to 0L,
                    WithdrawalPurpose.ViabilityTesting to 0L,
                    WithdrawalPurpose.Other to other,
                ),
        )
    val january2026 = month(YearMonth.of(2026, 1), count = 1, nursery = 4)
    val january2027 = month(YearMonth.of(2027, 1), count = 1, other = 7)
    val emptyMonths = (2..12).map { month(YearMonth.of(2026, it)) }
    assertEquals(listOf(january2026) + emptyMonths + january2027, activity, "Both seed banks")
    assertEquals(listOf(january2026) + emptyMonths, westActivity, "West seed bank only")
    assertEquals(emptyMonths + january2027, eastActivity, "East seed bank only")
    assertEquals(4L, store.fetchSummary(scope).seedsSentToNursery, "Summary seeds sent to nursery")
  }

  @Test
  fun `species inventory ranks scoped active species and assigns boundary dates to older bands`() {
    clock.instant = Instant.parse("2026-12-03T00:00:00Z")
    val projectId = insertProject()
    val speciesId = insertSpecies(scientificName = "Acacia dealbata", commonName = "Silver wattle")
    val speciesWithUnknownQuantity = insertSpecies()
    val seedCounts =
        mapOf(
            "2025-12-03" to "1.6",
            "2025-12-02" to "2.6",
            "2023-12-02" to "4",
            "2021-12-02" to "8",
        )
    seedCounts.forEach { (date, count) ->
      insertAccession(
          AccessionsRow(
              collectedDate = LocalDate.parse(date),
              remainingQuantity = count.toBigDecimal(),
              remainingUnitsId = SeedQuantityUnits.Seeds,
          ),
          projectId = projectId,
          speciesId = speciesId,
      )
    }
    repeat(2) {
      insertAccession(
          AccessionsRow(
              remainingGrams = BigDecimal.ONE,
              remainingQuantity = BigDecimal.ONE,
              remainingUnitsId = SeedQuantityUnits.Grams,
              subsetCount = 2,
              subsetWeightGrams = BigDecimal(3),
          ),
          projectId = projectId,
          speciesId = speciesId,
      )
    }
    insertAccession(projectId = projectId, speciesId = speciesWithUnknownQuantity)
    insertAccession(projectId = projectId)
    insertAccession(
        projectId = projectId,
        speciesId = insertSpecies(),
        stateId = AccessionState.UsedUp,
    )
    insertAccession(speciesId = insertSpecies())
    val scope = SeedBankDashboardScope(inserted.organizationId, inserted.facilityId, projectId)

    val most = store.fetchSpeciesInventory(scope, SpeciesInventoryOrder.most, 1)
    val fewest = store.fetchSpeciesInventory(scope, SpeciesInventoryOrder.fewest, 1)

    with(most.species.single()) {
      assertEquals(seedsRemaining, seedsRemainingByAge.values.sum(), "Age bands add up to total")
    }
    assertEquals(
        SeedBankSpeciesInventory(
            species =
                listOf(
                    SpeciesInventoryEntry(
                        activeAccessions = 6,
                        commonName = "Silver wattle",
                        scientificName = "Acacia dealbata",
                        seedsRemaining = 19,
                        seedsRemainingByAge =
                            mapOf(
                                CollectionAgeBand.Under1Year to 2L,
                                CollectionAgeBand.Years1To3 to 3L,
                                CollectionAgeBand.Years3To5 to 4L,
                                CollectionAgeBand.Over5Years to 8L,
                                CollectionAgeBand.Unknown to 2L,
                            ),
                        speciesId = speciesId,
                    ),
                ),
            totalSpecies = 2,
        ),
        most,
    )
    assertEquals(
        speciesWithUnknownQuantity,
        fewest.species.single().speciesId,
        "Species with unknown quantity sorts first for fewest",
    )
    assertEquals(1, fewest.species.single().activeAccessions, "Uncounted accession remains active")
    assertEquals(0L, fewest.species.single().seedsRemaining, "Uncounted accession adds no seeds")
    assertEquals(19L, store.fetchSummary(scope).seedsRemaining, "Summary seeds remaining")
  }

  @Test
  fun `stalled preview groups local calendar days up to the maximum useful bucket`() {
    val facilityId = insertFacility(timeZone = ZoneId.of("Asia/Tokyo"))
    val projectId = insertProject()
    val processingId = insertAccession(createdTime = Instant.EPOCH, projectId = projectId)
    val enteredAt = Instant.parse("2026-12-14T16:00:00Z")
    insertAccessionStateHistory(
        accessionId = processingId,
        newStateId = AccessionState.Processing,
        updatedTime = enteredAt,
    )
    insertAccession(createdTime = enteredAt, projectId = projectId)
    insertAccession(
        createdTime = Instant.EPOCH,
        projectId = projectId,
        stateId = AccessionState.Drying,
    )
    insertAccession(projectId = projectId)
    insertAccession(
        createdTime = Instant.EPOCH,
        projectId = projectId,
        stateId = AccessionState.InStorage,
    )
    insertAccession(createdTime = Instant.EPOCH)

    val scope = SeedBankDashboardScope(inserted.organizationId, facilityId, projectId)
    val expected =
        mapOf(
            AccessionState.AwaitingCheckIn to emptyMap(),
            AccessionState.AwaitingProcessing to emptyMap(),
            AccessionState.Processing to mapOf(7 to 2),
            AccessionState.Drying to mapOf(366 to 1),
        )

    assertEquals(expected, store.fetchStalledPreview(scope))
    assertEquals(1, store.fetchSummary(scope).stalled, "Only Drying exceeds its current limit")
  }

  @Test
  fun `summary scopes totals pipeline attention and withdrawals to the selected seed bank and project`() {
    val facilityId = inserted.facilityId
    val projectId = insertProject()
    insertSpecies()
    val dryingId =
        insertAccession(
            AccessionsRow(
                remainingGrams = BigDecimal.ONE,
                remainingQuantity = BigDecimal.ONE,
                remainingUnitsId = SeedQuantityUnits.Grams,
                subsetCount = 300,
                subsetWeightGrams = BigDecimal(3),
            ),
            createdTime = Instant.parse("2026-10-01T00:00:00Z"),
            projectId = projectId,
            speciesId = inserted.speciesId,
            stateId = AccessionState.Drying,
        )
    val usedUpId = insertAccession(projectId = projectId, stateId = AccessionState.UsedUp)
    insertAccession(
        AccessionsRow(collectedDate = LocalDate.of(2020, 1, 1)),
        projectId = projectId,
        stateId = AccessionState.InStorage,
    )
    insertAccession(facilityId = insertFacility(), projectId = projectId)
    insertAccession(facilityId = facilityId)
    fun withdrawByWeight(date: String, count: Long, purpose: WithdrawalPurpose) {
      insertSeedbankWithdrawal(
          accessionId = dryingId,
          batchId = null,
          date = LocalDate.parse(date),
          estimatedCount = count,
          purpose = purpose,
      )
    }
    withdrawByWeight("2026-01-01", 20, WithdrawalPurpose.Nursery)
    withdrawByWeight("2025-12-31", 40, WithdrawalPurpose.Nursery)
    withdrawByWeight("2026-12-01", 80, WithdrawalPurpose.OutPlanting)
    insertSeedbankWithdrawal(
        accessionId = usedUpId,
        batchId = null,
        date = LocalDate.of(2026, 12, 22),
        purpose = WithdrawalPurpose.Nursery,
        withdrawnQuantity = BigDecimal(15),
        withdrawnUnitsId = SeedQuantityUnits.Seeds,
    )
    val scope = SeedBankDashboardScope(inserted.organizationId, facilityId, projectId)
    val stateCounts =
        AccessionState.entries.associateWith {
          if (it in setOf(AccessionState.Drying, AccessionState.InStorage, AccessionState.UsedUp)) 1
          else 0
        }
    val expected =
        SeedBankDashboardSummary(
            accessionsByState = stateCounts,
            activeAccessions = 2,
            aging = 1,
            missingSpecies = 1,
            seedsRemaining = 100,
            seedsSentToNursery = 35,
            species = 1,
            stalled = 1,
            uncounted = 1,
        )

    assertEquals(expected, store.fetchSummary(scope))
    clock.instant = Instant.parse("2027-01-01T00:00:00Z")
    assertEquals(
        35L,
        store.fetchSummary(scope).seedsSentToNursery,
        "Still December at the seed bank",
    )
    mapOf(
            scope.copy(facilityId = null) to 3,
            scope.copy(projectId = null, noProject = true) to 1,
            scope.copy(projectId = null) to 3,
        )
        .forEach { (selection, activeAccessions) ->
          assertEquals(
              activeAccessions,
              store.fetchSummary(selection).activeAccessions,
              "Active accessions for $selection",
          )
        }
  }
}
