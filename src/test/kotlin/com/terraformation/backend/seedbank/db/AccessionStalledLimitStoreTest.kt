package com.terraformation.backend.seedbank.db

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.tables.records.AccessionStalledLimitsRecord
import com.terraformation.backend.db.seedbank.tables.references.ACCESSION_STALLED_LIMITS
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.dao.DataIntegrityViolationException

class AccessionStalledLimitStoreTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser
  private val store by lazy { AccessionStalledLimitStore(dslContext) }

  @BeforeEach
  fun setUp() {
    insertOrganization()
    insertOrganizationUser(role = Role.Manager)
  }

  @Test
  fun `replaces the organization's overrides and fills in defaults`() {
    val organizationId = inserted.organizationId
    val defaults =
        mapOf(
            AccessionState.AwaitingCheckIn to 7,
            AccessionState.AwaitingProcessing to 7,
            AccessionState.Processing to 7,
            AccessionState.Drying to 60,
        )

    assertEquals(defaults, store.fetch(organizationId), "Initial limits")

    val overrides = mapOf(AccessionState.Processing to 1, AccessionState.AwaitingCheckIn to 14)
    store.replace(organizationId, overrides)

    assertEquals(
        defaults + overrides,
        store.fetch(organizationId),
        "After setting Processing",
    )

    store.replace(organizationId, mapOf(AccessionState.Drying to 365))

    assertEquals(
        defaults + (AccessionState.Drying to 365),
        store.fetch(organizationId),
        "After replacing Processing with Drying",
    )
    assertTableEquals(AccessionStalledLimitsRecord(organizationId, AccessionState.Drying, 365))

    store.replace(organizationId, emptyMap())

    assertEquals(defaults, store.fetch(organizationId), "After clearing overrides")
    assertTableEmpty(ACCESSION_STALLED_LIMITS)
  }

  @ParameterizedTest
  @ValueSource(ints = [0, 366])
  fun `retains previous overrides after an invalid replacement`(days: Int) {
    val organizationId = inserted.organizationId
    store.replace(organizationId, mapOf(AccessionState.AwaitingProcessing to 4))
    assertThrows<DataIntegrityViolationException> {
      store.replace(
          organizationId,
          mapOf(AccessionState.Drying to 30, AccessionState.Processing to days),
      )
    }
    assertTableEquals(
        AccessionStalledLimitsRecord(organizationId, AccessionState.AwaitingProcessing, 4)
    )
  }

  @Test
  fun `rejects stages after processing and drying`() {
    assertThrows<DataIntegrityViolationException> {
      store.replace(inserted.organizationId, mapOf(AccessionState.InStorage to 7))
    }
  }
}
