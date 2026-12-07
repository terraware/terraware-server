package com.terraformation.backend.seedbank.db

import com.terraformation.backend.RunsAsUser
import com.terraformation.backend.TestEventPublisher
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.db.WithdrawalCustomPurposeHelper
import com.terraformation.backend.customer.model.IndividualUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.UserNotFoundException
import com.terraformation.backend.db.default_schema.FacilityId
import com.terraformation.backend.db.default_schema.FacilityType
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.default_schema.WithdrawalCustomPurposeType
import com.terraformation.backend.db.default_schema.tables.records.WithdrawalCustomPurposesRecord
import com.terraformation.backend.db.seedbank.AccessionId
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.SeedQuantityUnits
import com.terraformation.backend.db.seedbank.ViabilityTestId
import com.terraformation.backend.db.seedbank.ViabilityTestType
import com.terraformation.backend.db.seedbank.WithdrawalPurpose
import com.terraformation.backend.db.seedbank.tables.pojos.ViabilityTestsRow
import com.terraformation.backend.db.seedbank.tables.pojos.WithdrawalsRow
import com.terraformation.backend.i18n.Messages
import com.terraformation.backend.mockUser
import com.terraformation.backend.seedbank.event.WithdrawalCreatedEvent
import com.terraformation.backend.seedbank.event.WithdrawalDeletedEvent
import com.terraformation.backend.seedbank.event.WithdrawalUpdatedEvent
import com.terraformation.backend.seedbank.event.WithdrawalUpdatedEventValues
import com.terraformation.backend.seedbank.grams
import com.terraformation.backend.seedbank.milligrams
import com.terraformation.backend.seedbank.model.AccessionHistoryModel
import com.terraformation.backend.seedbank.model.AccessionHistoryType
import com.terraformation.backend.seedbank.model.WithdrawalModel
import com.terraformation.backend.seedbank.seeds
import io.mockk.every
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class WithdrawalStoreTest : DatabaseTest(), RunsAsUser {
  override val user: IndividualUser = mockUser()

  private lateinit var store: WithdrawalStore

  private val eventPublisher = TestEventPublisher()

  private lateinit var accessionId: AccessionId
  private lateinit var facilityId: FacilityId
  private lateinit var organizationId: OrganizationId
  private lateinit var speciesId: SpeciesId

  @BeforeEach
  fun setup() {
    organizationId = insertOrganization()
    facilityId = insertFacility()
    speciesId = insertSpecies()
    accessionId = insertAccession(stateId = AccessionState.InStorage)

    store =
        WithdrawalStore(
            dslContext,
            clock,
            Messages(),
            ParentFetcher(dslContext),
            eventPublisher,
            WithdrawalCustomPurposeHelper(clock, dslContext, ParentFetcher(dslContext)),
        )

    clock.instant = Instant.ofEpochSecond(1000)
    every { user.canCreateWithdrawalCustomPurpose(organizationId) } returns true
    every { user.canReadAccession(any()) } returns true
    every { user.canReadOrganization(organizationId) } returns true
    every { user.canReadOrganizationUser(organizationId, any()) } returns true
    every { user.canSetWithdrawalUser(any()) } returns true
  }

  @Test
  fun `fetches existing withdrawals`() {
    val otherUserId = insertUser(firstName = "Other", lastName = "User")

    val batchId1 = insertBatch(readyQuantity = 1, speciesId = speciesId)
    val batchId2 = insertBatch(readyQuantity = 1, speciesId = speciesId)

    val purposeId =
        insertWithdrawalCustomPurpose(
            name = "Sale",
            type = WithdrawalCustomPurposeType.SeedBank,
        )

    val pojos =
        listOf(
            WithdrawalsRow(
                accessionId = accessionId,
                batchId = batchId1,
                customPurposeId = purposeId,
                date = LocalDate.of(2021, 1, 1),
                notes = "notes 1",
                purposeId = WithdrawalPurpose.Other,
                staffResponsible = "staff 1",
                destination = "dest 1",
                createdTime = Instant.EPOCH,
                updatedTime = clock.instant(),
                withdrawnBy = user.userId,
                withdrawnGrams = BigDecimal.TEN,
                withdrawnQuantity = BigDecimal(10000),
                withdrawnUnitsId = SeedQuantityUnits.Milligrams,
            ),
            WithdrawalsRow(
                accessionId = accessionId,
                batchId = batchId2,
                date = LocalDate.of(2021, 1, 2),
                notes = "notes 2",
                purposeId = null,
                staffResponsible = "staff 2",
                destination = "dest 2",
                createdTime = Instant.ofEpochSecond(30),
                updatedTime = clock.instant(),
                withdrawnBy = otherUserId,
                withdrawnGrams = null,
                withdrawnQuantity = BigDecimal(2),
                withdrawnUnitsId = SeedQuantityUnits.Seeds,
            ),
        )

    val expected =
        setOf(
            WithdrawalModel(
                accessionId = accessionId,
                batchId = batchId1,
                createdTime = Instant.EPOCH,
                customPurpose = "Sale",
                date = pojos[0].date!!,
                destination = pojos[0].destination,
                notes = pojos[0].notes,
                purpose = pojos[0].purposeId,
                staffResponsible = pojos[0].staffResponsible,
                withdrawn = milligrams(10000),
                withdrawnByName = user.fullName,
                withdrawnByUserId = user.userId,
            ),
            WithdrawalModel(
                accessionId = accessionId,
                batchId = batchId2,
                createdTime = Instant.ofEpochSecond(30),
                date = pojos[1].date!!,
                destination = pojos[1].destination,
                notes = pojos[1].notes,
                purpose = pojos[1].purposeId,
                staffResponsible = pojos[1].staffResponsible,
                withdrawn = seeds(2),
                withdrawnByName = "Other User",
                withdrawnByUserId = otherUserId,
            ),
        )

    withdrawalsDao.insert(pojos)

    val actual = store.fetchWithdrawals(accessionId)

    assertEquals(expected, actual.map { it.copy(id = null) }.toSet())
  }

  @Test
  fun `creates new withdrawals`() {
    val newWithdrawal =
        WithdrawalModel(
            date = LocalDate.now(),
            destination = "dest 1",
            notes = "notes 1",
            purpose = WithdrawalPurpose.Other,
            staffResponsible = "staff 1",
            withdrawn = seeds(1),
        )

    val expected =
        listOf(
            WithdrawalModel(
                accessionId = accessionId,
                createdTime = clock.instant(),
                date = newWithdrawal.date,
                destination = newWithdrawal.destination,
                notes = newWithdrawal.notes,
                purpose = newWithdrawal.purpose,
                staffResponsible = newWithdrawal.staffResponsible,
                withdrawn = seeds(1),
                withdrawnByName = user.fullName,
                withdrawnByUserId = user.userId,
            ),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(newWithdrawal))

    val actual = store.fetchWithdrawals(accessionId)

    assertEquals(expected, actual.map { it.copy(id = null) })
  }

  @Test
  fun `creates new nursery transfers`() {
    insertSpecies()
    insertFacility(type = FacilityType.Nursery)
    val batchId = insertBatch()

    val newWithdrawal =
        WithdrawalModel(
            batchId = batchId,
            date = LocalDate.now(),
            notes = "notes 1",
            purpose = WithdrawalPurpose.Nursery,
            staffResponsible = "staff 1",
            withdrawn = seeds(1),
        )

    val expected =
        listOf(
            WithdrawalModel(
                accessionId = accessionId,
                batchId = batchId,
                createdTime = clock.instant(),
                date = newWithdrawal.date,
                notes = newWithdrawal.notes,
                purpose = newWithdrawal.purpose,
                staffResponsible = newWithdrawal.staffResponsible,
                withdrawn = seeds(1),
                withdrawnByName = user.fullName,
                withdrawnByUserId = user.userId,
            ),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(newWithdrawal))

    val actual = store.fetchWithdrawals(accessionId)

    assertEquals(expected, actual.map { it.copy(id = null) })
  }

  @Test
  fun `allows new withdrawals to be attributed to other organization users`() {
    val otherUserId = insertUser(firstName = "Other", lastName = "User")
    insertOrganizationUser(otherUserId, organizationId)

    val newWithdrawal =
        WithdrawalModel(
            date = LocalDate.now(),
            destination = "dest 1",
            notes = "notes 1",
            purpose = WithdrawalPurpose.Other,
            staffResponsible = "staff 1",
            withdrawn = seeds(1),
            withdrawnByUserId = otherUserId,
        )

    val expected =
        listOf(
            WithdrawalModel(
                accessionId = accessionId,
                createdTime = clock.instant(),
                date = newWithdrawal.date,
                destination = newWithdrawal.destination,
                notes = newWithdrawal.notes,
                purpose = newWithdrawal.purpose,
                staffResponsible = newWithdrawal.staffResponsible,
                withdrawn = seeds(1),
                withdrawnByName = "Other User",
                withdrawnByUserId = otherUserId,
            ),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(newWithdrawal))

    val actual = store.fetchWithdrawals(accessionId)

    assertEquals(expected, actual.map { it.copy(id = null) })
  }

  @Test
  fun `throws exception if user sets withdrawn by to another user and has no permission to read user`() {
    val otherUserId = insertUser()

    every { user.canReadOrganizationUser(organizationId, otherUserId) } returns false

    val newWithdrawal =
        WithdrawalModel(
            date = LocalDate.now(),
            destination = "dest 1",
            notes = "notes 1",
            purpose = WithdrawalPurpose.Other,
            staffResponsible = "staff 1",
            withdrawn = seeds(1),
            withdrawnByUserId = otherUserId,
        )

    assertThrows<UserNotFoundException> {
      store.updateWithdrawals(accessionId, emptyList(), listOf(newWithdrawal))
    }
  }

  @Test
  fun `ignores withdrawnByUserId on new withdrawal if user has no permission to set withdrawal users`() {
    val otherUserId = insertUser()

    every { user.canSetWithdrawalUser(any()) } returns false

    val newWithdrawal =
        WithdrawalModel(
            date = LocalDate.now(),
            destination = "dest 1",
            notes = "notes 1",
            purpose = WithdrawalPurpose.Other,
            staffResponsible = "staff 1",
            withdrawn = seeds(1),
            withdrawnByUserId = otherUserId,
        )

    val expected =
        listOf(
            WithdrawalModel(
                accessionId = accessionId,
                createdTime = clock.instant(),
                date = LocalDate.now(),
                destination = "dest 1",
                notes = "notes 1",
                purpose = WithdrawalPurpose.Other,
                staffResponsible = "staff 1",
                withdrawn = seeds(1),
                withdrawnByName = user.fullName,
                withdrawnByUserId = user.userId,
            ),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(newWithdrawal))

    val actual = store.fetchWithdrawals(accessionId)

    assertEquals(expected, actual.map { it.copy(id = null) })
  }

  @Test
  fun `rejects new viability testing withdrawals without test IDs`() {
    val desired =
        WithdrawalModel(
            date = LocalDate.now(),
            purpose = WithdrawalPurpose.ViabilityTesting,
            withdrawn = grams(1),
        )

    assertThrows<IllegalArgumentException> {
      store.updateWithdrawals(accessionId, emptyList(), listOf(desired))
    }
  }

  @Test
  fun `rejects test IDs on non-viability-testing withdrawals`() {
    val desired =
        WithdrawalModel(
            date = LocalDate.now(),
            purpose = WithdrawalPurpose.Other,
            viabilityTestId = ViabilityTestId(9999),
            withdrawn = grams(1),
        )

    assertThrows<IllegalArgumentException> {
      store.updateWithdrawals(accessionId, emptyList(), listOf(desired))
    }
  }

  @Test
  fun `accepts new viability testing withdrawals with test IDs`() {
    val viabilityTestsRow =
        ViabilityTestsRow(accessionId = accessionId, testType = ViabilityTestType.Lab)
    viabilityTestsDao.insert(viabilityTestsRow)
    val viabilityTestId = viabilityTestsRow.id!!

    val desired =
        WithdrawalModel(
            date = LocalDate.now(),
            purpose = WithdrawalPurpose.ViabilityTesting,
            viabilityTestId = viabilityTestId,
            withdrawn = seeds(1),
        )

    val expected =
        listOf(
            WithdrawalModel(
                accessionId = accessionId,
                createdTime = clock.instant(),
                date = desired.date,
                destination = desired.destination,
                notes = desired.notes,
                purpose = desired.purpose,
                staffResponsible = desired.staffResponsible,
                viabilityTestId = viabilityTestId,
                withdrawn = seeds(1),
                withdrawnByName = user.fullName,
                withdrawnByUserId = user.userId,
            ),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(desired))

    val actual = store.fetchWithdrawals(accessionId)

    assertEquals(expected, actual.map { it.copy(id = null) })
  }

  @Test
  fun `does not allow modifying test IDs on existing viability testing withdrawals`() {
    val viabilityTestsRow =
        ViabilityTestsRow(accessionId = accessionId, testType = ViabilityTestType.Lab)
    viabilityTestsDao.insert(viabilityTestsRow)
    val viabilityTestId = viabilityTestsRow.id!!

    val initial =
        WithdrawalModel(
            date = LocalDate.now(),
            purpose = WithdrawalPurpose.ViabilityTesting,
            viabilityTestId = viabilityTestId,
            withdrawn = seeds(1),
        )
    store.updateWithdrawals(accessionId, emptyList(), listOf(initial))
    val inserted = store.fetchWithdrawals(accessionId).first()

    assertThrows<IllegalArgumentException> {
      store.updateWithdrawals(
          accessionId,
          listOf(inserted),
          listOf(inserted.copy(viabilityTestId = ViabilityTestId(viabilityTestId.value + 1))),
      )
    }
  }

  @Test
  fun `updates existing withdrawals`() {
    val initial =
        WithdrawalModel(
            date = LocalDate.now(),
            destination = "dest 1",
            notes = "notes 1",
            purpose = WithdrawalPurpose.Other,
            staffResponsible = "staff 1",
            withdrawn = grams(1),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(initial))
    val afterInsert = store.fetchWithdrawals(accessionId)

    val desired =
        initial.copy(
            id = afterInsert[0].id!!,
            destination = "updated dest",
            notes = "updated notes",
            purpose = null,
            withdrawn = grams(2),
        )

    val expected =
        listOf(
            WithdrawalModel(
                accessionId = accessionId,
                createdTime = clock.instant(),
                date = desired.date,
                destination = desired.destination,
                id = afterInsert[0].id!!,
                notes = desired.notes,
                purpose = desired.purpose,
                staffResponsible = desired.staffResponsible,
                withdrawn = grams(2),
                withdrawnByName = user.fullName,
                withdrawnByUserId = user.userId,
            ),
        )

    store.updateWithdrawals(accessionId, afterInsert, listOf(desired))

    val actual = store.fetchWithdrawals(accessionId)

    assertEquals(expected, actual)
  }

  @Test
  fun `creates new withdrawals with custom purposes, reusing and restoring saved ones`() {
    insertWithdrawalCustomPurpose(
        isArchived = true,
        name = "Sále",
        type = WithdrawalCustomPurposeType.SeedBank,
    )
    insertWithdrawalCustomPurpose(name = "Gift")

    fun withdrawal(customPurpose: String?, date: LocalDate) =
        WithdrawalModel(
            customPurpose = customPurpose,
            date = date,
            purpose = WithdrawalPurpose.Other,
            withdrawn = seeds(1),
        )

    store.updateWithdrawals(
        accessionId,
        emptyList(),
        listOf(
            withdrawal(" sale ", LocalDate.of(2021, 1, 3)),
            withdrawal("Gift", LocalDate.of(2021, 1, 2)),
            withdrawal(null, LocalDate.of(2021, 1, 1)),
        ),
    )

    val withdrawals = store.fetchWithdrawals(accessionId)

    assertEquals(
        listOf("Sále", "Gift", null),
        withdrawals.map { it.customPurpose },
        "Custom purposes",
    )

    assertTableEquals(
        listOf(
            WithdrawalCustomPurposesRecord(
                createdBy = user.userId,
                createdTime = clock.instant(),
                isArchived = false,
                modifiedBy = user.userId,
                modifiedTime = clock.instant(),
                name = "Sále",
                organizationId = organizationId,
                typeId = WithdrawalCustomPurposeType.SeedBank,
            ),
            WithdrawalCustomPurposesRecord(
                createdBy = user.userId,
                createdTime = clock.instant(),
                isArchived = false,
                modifiedBy = user.userId,
                modifiedTime = clock.instant(),
                name = "Gift",
                organizationId = organizationId,
                typeId = WithdrawalCustomPurposeType.Nursery,
            ),
            WithdrawalCustomPurposesRecord(
                createdBy = user.userId,
                createdTime = clock.instant(),
                isArchived = false,
                modifiedBy = user.userId,
                modifiedTime = clock.instant(),
                name = "Gift",
                organizationId = organizationId,
                typeId = WithdrawalCustomPurposeType.SeedBank,
            ),
        ),
    )
  }

  @Test
  fun `rejects custom purposes on non-Other withdrawals and names over 50 characters`() {
    listOf(WithdrawalPurpose.Nursery, null).forEach { purpose ->
      assertThrows<IllegalArgumentException>("Purpose $purpose") {
        WithdrawalModel(
            customPurpose = "Sale",
            date = LocalDate.now(),
            purpose = purpose,
            withdrawn = seeds(1),
        )
      }
    }

    assertThrows<IllegalArgumentException>("Name over 50 characters") {
      WithdrawalModel(
          customPurpose = "a".repeat(51),
          date = LocalDate.now(),
          purpose = WithdrawalPurpose.Other,
          withdrawn = seeds(1),
      )
    }
  }

  @Test
  fun `updates change and clear custom purposes`() {
    store.updateWithdrawals(
        accessionId,
        emptyList(),
        listOf(
            WithdrawalModel(
                customPurpose = "Sale",
                date = LocalDate.now(),
                purpose = WithdrawalPurpose.Other,
                withdrawn = grams(1),
            ),
        ),
    )
    val afterInsert = store.fetchWithdrawals(accessionId)

    store.updateWithdrawals(
        accessionId,
        afterInsert,
        listOf(afterInsert[0].copy(customPurpose = "Gift")),
    )
    val afterChange = store.fetchWithdrawals(accessionId)
    assertEquals("Gift", afterChange[0].customPurpose, "Custom purpose after change")

    store.updateWithdrawals(
        accessionId,
        afterChange,
        listOf(afterChange[0].copy(customPurpose = null)),
    )
    assertNull(
        store.fetchWithdrawals(accessionId)[0].customPurpose,
        "Custom purpose after clear",
    )
  }

  @Test
  fun `update ignores withdrawnByUserId if user has no permission to set withdrawal users`() {
    val otherUserId = insertUser(firstName = "Other", lastName = "User")

    val initial =
        WithdrawalModel(
            date = LocalDate.now(),
            destination = "dest 1",
            notes = "notes 1",
            purpose = WithdrawalPurpose.Other,
            staffResponsible = "staff 1",
            withdrawn = grams(1),
            withdrawnByUserId = otherUserId,
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(initial))
    val afterInsert = store.fetchWithdrawals(accessionId)

    val desired =
        initial.copy(
            id = afterInsert[0].id!!,
            destination = "updated dest",
            notes = "updated notes",
            purpose = null,
            withdrawn = grams(2),
            withdrawnByUserId = user.userId,
        )

    val expected =
        listOf(
            WithdrawalModel(
                accessionId = accessionId,
                createdTime = clock.instant(),
                date = desired.date,
                destination = desired.destination,
                id = afterInsert[0].id,
                notes = desired.notes,
                purpose = desired.purpose,
                staffResponsible = desired.staffResponsible,
                withdrawn = grams(2),
                withdrawnByName = "Other User",
                withdrawnByUserId = otherUserId,
            ),
        )

    every { user.canSetWithdrawalUser(accessionId) } returns false

    store.updateWithdrawals(accessionId, afterInsert, listOf(desired))

    val actual = store.fetchWithdrawals(accessionId)

    assertEquals(expected, actual)
  }

  @Test
  fun `rejects attempts to change existing withdrawal purpose to viability testing`() {
    val initial =
        WithdrawalModel(
            date = LocalDate.now(),
            destination = "dest 1",
            purpose = WithdrawalPurpose.Other,
            withdrawn = grams(1),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(initial))
    val afterInsert = store.fetchWithdrawals(accessionId)

    val desired =
        initial.copy(id = afterInsert[0].id!!, purpose = WithdrawalPurpose.ViabilityTesting)

    assertThrows<IllegalArgumentException>("Cannot switch purpose to viability testing") {
      store.updateWithdrawals(accessionId, afterInsert, listOf(desired))
    }
  }

  @Test
  fun `rejects zero weights`() {
    assertThrows<IllegalArgumentException> {
      store.updateWithdrawals(
          accessionId,
          emptyList(),
          listOf(
              WithdrawalModel(
                  date = LocalDate.now(),
                  purpose = WithdrawalPurpose.Other,
                  withdrawn = grams(0),
              ),
          ),
      )
    }
  }

  @Test
  fun `rejects negative weights`() {
    assertThrows<IllegalArgumentException> {
      store.updateWithdrawals(
          accessionId,
          emptyList(),
          listOf(
              WithdrawalModel(
                  date = LocalDate.now(),
                  purpose = WithdrawalPurpose.Other,
                  withdrawn = grams(-1),
              ),
          ),
      )
    }
  }

  @Test
  fun `fetches history descriptions based on purpose and quantity`() {
    val batchId = insertBatch()
    val viabilityTestsRow1 =
        ViabilityTestsRow(accessionId = accessionId, testType = ViabilityTestType.Lab)
    val viabilityTestsRow2 = viabilityTestsRow1.copy()
    viabilityTestsDao.insert(viabilityTestsRow1)
    viabilityTestsDao.insert(viabilityTestsRow2)
    val viabilityTestId1 = viabilityTestsRow1.id!!
    val viabilityTestId2 = viabilityTestsRow2.id!!

    // with quantity, no purpose
    insertSeedbankWithdrawal(withdrawnQuantity = BigDecimal.ONE)

    // with quantity, all 4 purposes
    insertSeedbankWithdrawal(withdrawnQuantity = BigDecimal(2), purpose = WithdrawalPurpose.Other)
    insertSeedbankWithdrawal(
        withdrawnQuantity = BigDecimal(3),
        purpose = WithdrawalPurpose.ViabilityTesting,
        viabilityTestId = viabilityTestId1,
    )
    insertSeedbankWithdrawal(
        withdrawnQuantity = BigDecimal(4),
        purpose = WithdrawalPurpose.OutPlanting,
    )
    insertSeedbankWithdrawal(withdrawnQuantity = BigDecimal(5), purpose = WithdrawalPurpose.Nursery)

    // no quantity, all 4 purposes
    insertSeedbankWithdrawal(purpose = WithdrawalPurpose.Other)
    insertSeedbankWithdrawal(
        purpose = WithdrawalPurpose.ViabilityTesting,
        viabilityTestId = viabilityTestId2,
    )
    insertSeedbankWithdrawal(purpose = WithdrawalPurpose.OutPlanting)
    insertSeedbankWithdrawal(purpose = WithdrawalPurpose.Nursery)

    // no quantity, no purpose
    insertSeedbankWithdrawal()

    // custom purposes
    val customPurposeId =
        insertWithdrawalCustomPurpose(
            name = "Sále",
            type = WithdrawalCustomPurposeType.SeedBank,
        )
    insertSeedbankWithdrawal(
        customPurposeId = customPurposeId,
        purpose = WithdrawalPurpose.Other,
        withdrawnQuantity = BigDecimal(6),
    )
    insertSeedbankWithdrawal(customPurposeId = customPurposeId, purpose = WithdrawalPurpose.Other)

    val accessionHistoryDefaults =
        AccessionHistoryModel(
            batchId = batchId,
            createdTime = clock.instant,
            date = LocalDate.EPOCH,
            description = "withdrew 1 gram",
            fullName = user.fullName,
            type = AccessionHistoryType.Withdrawal,
            userId = user.userId,
        )

    val expected =
        listOf(
            accessionHistoryDefaults.copy(
                description = "withdrew 1 gram",
                type = AccessionHistoryType.Withdrawal,
            ),
            accessionHistoryDefaults.copy(
                description = "withdrew 2 grams for other",
                type = AccessionHistoryType.Withdrawal,
            ),
            accessionHistoryDefaults.copy(
                description = "withdrew 3 grams for viability testing",
                type = AccessionHistoryType.ViabilityTesting,
            ),
            accessionHistoryDefaults.copy(
                description = "withdrew 4 grams for outplanting",
                type = AccessionHistoryType.Withdrawal,
            ),
            accessionHistoryDefaults.copy(
                description = "withdrew 5 grams for nursery",
                type = AccessionHistoryType.Withdrawal,
            ),
            accessionHistoryDefaults.copy(
                description = "withdrew seeds for other",
                type = AccessionHistoryType.Withdrawal,
            ),
            accessionHistoryDefaults.copy(
                description = "withdrew seeds for viability testing",
                type = AccessionHistoryType.ViabilityTesting,
            ),
            accessionHistoryDefaults.copy(
                description = "withdrew seeds for outplanting",
                type = AccessionHistoryType.Withdrawal,
            ),
            accessionHistoryDefaults.copy(
                description = "withdrew seeds for nursery",
                type = AccessionHistoryType.Withdrawal,
            ),
            accessionHistoryDefaults.copy(
                description = "withdrew seeds",
                type = AccessionHistoryType.Withdrawal,
            ),
            accessionHistoryDefaults.copy(
                description = "withdrew 6 grams for other: Sále",
                type = AccessionHistoryType.Withdrawal,
            ),
            accessionHistoryDefaults.copy(
                description = "withdrew seeds for other: Sále",
                type = AccessionHistoryType.Withdrawal,
            ),
        )

    val actual = store.fetchHistory(accessionId)

    assertEquals(expected, actual, "descriptions should be based on purpose and quantity")
  }

  @Test
  fun `creating a withdrawal publishes WithdrawalCreatedEvent`() {
    insertWithdrawalCustomPurpose(
        name = "Sále",
        type = WithdrawalCustomPurposeType.SeedBank,
    )

    val newWithdrawal =
        WithdrawalModel(
            customPurpose = "sale",
            date = LocalDate.of(2021, 3, 4),
            destination = "dest 1",
            estimatedWeight = grams(6),
            notes = "notes 1",
            purpose = WithdrawalPurpose.Other,
            staffResponsible = "staff 1",
            withdrawn = seeds(3),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(newWithdrawal))

    val withdrawalId = store.fetchWithdrawals(accessionId).first().id!!

    eventPublisher.assertEventPublished(
        WithdrawalCreatedEvent(
            purpose = WithdrawalPurpose.Other,
            customPurpose = "Sále",
            date = LocalDate.of(2021, 3, 4),
            withdrawnQuantity = seeds(3),
            estimatedWeight = grams(6),
            batchId = null,
            notes = "notes 1",
            staffResponsible = "staff 1",
            destination = "dest 1",
            withdrawnByUserId = user.userId,
            withdrawalId = withdrawalId,
            accessionId = accessionId,
            facilityId = facilityId,
            organizationId = organizationId,
        ),
    )
  }

  @Test
  fun `WithdrawalCreatedEvent includes estimated count but not estimated weight for weight-based withdrawals`() {
    val newWithdrawal =
        WithdrawalModel(
            date = LocalDate.of(2021, 3, 4),
            estimatedCount = 13,
            estimatedWeight = grams(3),
            purpose = WithdrawalPurpose.Other,
            withdrawn = grams(3),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(newWithdrawal))

    eventPublisher.assertEventPublished { event ->
      event is WithdrawalCreatedEvent &&
          event.estimatedCount == 13L &&
          event.estimatedWeight == null
    }
  }

  @Test
  fun `WithdrawalCreatedEvent has null estimated count if no estimate was computed`() {
    val newWithdrawal =
        WithdrawalModel(
            date = LocalDate.of(2021, 3, 4),
            purpose = WithdrawalPurpose.Other,
            withdrawn = grams(3),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(newWithdrawal))

    eventPublisher.assertEventPublished { event ->
      event is WithdrawalCreatedEvent && event.estimatedCount == null
    }
  }

  @Test
  fun `WithdrawalCreatedEvent has null estimated count for count-based withdrawals`() {
    val newWithdrawal =
        WithdrawalModel(
            date = LocalDate.of(2021, 3, 4),
            estimatedCount = 3,
            purpose = WithdrawalPurpose.Other,
            withdrawn = seeds(3),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(newWithdrawal))

    eventPublisher.assertEventPublished { event ->
      event is WithdrawalCreatedEvent && event.estimatedCount == null
    }
  }

  @Test
  fun `creating a nursery transfer publishes WithdrawalCreatedEvent with a batch ID`() {
    insertSpecies()
    insertFacility(type = FacilityType.Nursery)
    val batchId = insertBatch()

    val newWithdrawal =
        WithdrawalModel(
            batchId = batchId,
            date = LocalDate.of(2021, 5, 6),
            notes = "notes 1",
            purpose = WithdrawalPurpose.Nursery,
            staffResponsible = "staff 1",
            withdrawn = seeds(1),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(newWithdrawal))

    val withdrawalId = store.fetchWithdrawals(accessionId).first().id!!

    eventPublisher.assertEventPublished { event ->
      event is WithdrawalCreatedEvent &&
          event.withdrawalId == withdrawalId &&
          event.batchId == batchId &&
          event.purpose == WithdrawalPurpose.Nursery &&
          event.accessionId == accessionId &&
          event.facilityId == facilityId &&
          event.organizationId == organizationId
    }
  }

  @Test
  fun `editing a withdrawal publishes WithdrawalUpdatedEvent with only the changed fields`() {
    val initial =
        WithdrawalModel(
            date = LocalDate.of(2021, 1, 1),
            destination = "dest 1",
            notes = "notes 1",
            purpose = WithdrawalPurpose.Other,
            staffResponsible = "staff 1",
            withdrawn = grams(1),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(initial))
    val afterInsert = store.fetchWithdrawals(accessionId)
    val withdrawalId = afterInsert[0].id!!
    eventPublisher.clear()

    val desired = afterInsert[0].copy(customPurpose = "Gift", notes = "updated notes")

    store.updateWithdrawals(accessionId, afterInsert, listOf(desired))

    eventPublisher.assertEventPublished(
        WithdrawalUpdatedEvent(
            changedFrom = WithdrawalUpdatedEventValues(notes = "notes 1"),
            changedTo =
                WithdrawalUpdatedEventValues(customPurpose = "Gift", notes = "updated notes"),
            withdrawalId = withdrawalId,
            accessionId = accessionId,
            facilityId = facilityId,
            organizationId = organizationId,
        ),
    )

    // Retyping the custom purpose with different case resolves to the same saved
    // purpose, so it isn't a change.
    val afterGift = store.fetchWithdrawals(accessionId)
    eventPublisher.clear()

    store.updateWithdrawals(
        accessionId,
        afterGift,
        listOf(afterGift[0].copy(customPurpose = "GIFT", notes = "final notes")),
    )

    eventPublisher.assertEventPublished(
        WithdrawalUpdatedEvent(
            changedFrom = WithdrawalUpdatedEventValues(notes = "updated notes"),
            changedTo = WithdrawalUpdatedEventValues(notes = "final notes"),
            withdrawalId = withdrawalId,
            accessionId = accessionId,
            facilityId = facilityId,
            organizationId = organizationId,
        ),
    )
  }

  @Test
  fun `editing only the withdrawn by user publishes WithdrawalUpdatedEvent with the user change`() {
    val otherUserId = insertUser(firstName = "Other", lastName = "User")
    insertOrganizationUser(otherUserId, organizationId)

    val initial =
        WithdrawalModel(
            date = LocalDate.of(2021, 1, 1),
            destination = "dest 1",
            notes = "notes 1",
            purpose = WithdrawalPurpose.Other,
            staffResponsible = "staff 1",
            withdrawn = grams(1),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(initial))
    val afterInsert = store.fetchWithdrawals(accessionId)
    val withdrawalId = afterInsert[0].id!!
    eventPublisher.clear()

    val desired = afterInsert[0].copy(withdrawnByUserId = otherUserId)

    store.updateWithdrawals(accessionId, afterInsert, listOf(desired))

    eventPublisher.assertEventPublished(
        WithdrawalUpdatedEvent(
            changedFrom = WithdrawalUpdatedEventValues(withdrawnByUserId = user.userId),
            changedTo = WithdrawalUpdatedEventValues(withdrawnByUserId = otherUserId),
            withdrawalId = withdrawalId,
            accessionId = accessionId,
            facilityId = facilityId,
            organizationId = organizationId,
        ),
    )
  }

  @Test
  fun `unchanged withdrawal does not publish WithdrawalUpdatedEvent`() {
    val initial =
        WithdrawalModel(
            date = LocalDate.of(2021, 1, 1),
            destination = "dest 1",
            notes = "notes 1",
            purpose = WithdrawalPurpose.Other,
            staffResponsible = "staff 1",
            withdrawn = grams(1),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(initial))
    val afterInsert = store.fetchWithdrawals(accessionId)
    eventPublisher.clear()

    store.updateWithdrawals(accessionId, afterInsert, afterInsert)

    eventPublisher.assertEventNotPublished<WithdrawalUpdatedEvent>()
  }

  @Test
  fun `deleting a withdrawal publishes WithdrawalDeletedEvent`() {
    val initial =
        WithdrawalModel(
            date = LocalDate.of(2021, 1, 1),
            purpose = WithdrawalPurpose.Other,
            withdrawn = grams(1),
        )

    store.updateWithdrawals(accessionId, emptyList(), listOf(initial))
    val afterInsert = store.fetchWithdrawals(accessionId)
    val withdrawalId = afterInsert[0].id!!
    eventPublisher.clear()

    store.updateWithdrawals(accessionId, afterInsert, emptyList())

    eventPublisher.assertEventPublished(
        WithdrawalDeletedEvent(
            withdrawalId = withdrawalId,
            accessionId = accessionId,
            facilityId = facilityId,
            organizationId = organizationId,
        ),
    )
  }
}
