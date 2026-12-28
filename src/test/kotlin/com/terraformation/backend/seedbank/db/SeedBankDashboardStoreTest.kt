package com.terraformation.backend.seedbank.db

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.SeedQuantityUnits
import com.terraformation.backend.db.seedbank.WithdrawalPurpose
import com.terraformation.backend.db.seedbank.tables.pojos.AccessionsRow
import com.terraformation.backend.seedbank.model.SeedBankDashboardScope
import com.terraformation.backend.seedbank.model.SeedBankDashboardSummary
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class SeedBankDashboardStoreTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser
  private val store by lazy { SeedBankDashboardStore(clock, dslContext) }

  @BeforeEach
  fun setUp() {
    insertOrganization()
    insertOrganizationUser(role = Role.Admin)
    insertFacility(timeZone = ZoneId.of("America/Los_Angeles"))
    clock.instant = Instant.parse("2026-12-22T12:00:00Z")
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
