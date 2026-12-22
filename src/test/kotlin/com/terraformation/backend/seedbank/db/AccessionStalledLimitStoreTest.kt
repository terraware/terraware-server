package com.terraformation.backend.seedbank.db

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.tables.records.AccessionStalledLimitsRecord
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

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

    store.replace(organizationId, mapOf(AccessionState.Processing to 1))

    assertEquals(
        defaults + (AccessionState.Processing to 1),
        store.fetch(organizationId),
        "After setting Processing",
    )

    store.replace(organizationId, mapOf(AccessionState.Drying to 365))

    assertEquals(
        defaults + (AccessionState.Drying to 365),
        store.fetch(organizationId),
        "After replacing Processing with Drying",
    )
    assertTableEquals(
        AccessionStalledLimitsRecord(dryingDays = 365, organizationId = organizationId)
    )
  }

  @ParameterizedTest
  @ValueSource(ints = [0, 366])
  fun `rejects limits outside the allowed range`(days: Int) {
    assertThrows<IllegalArgumentException> {
      store.replace(inserted.organizationId, mapOf(AccessionState.Processing to days))
    }
  }

  @Test
  fun `rejects stages after processing and drying`() {
    assertThrows<IllegalArgumentException> {
      store.replace(inserted.organizationId, mapOf(AccessionState.InStorage to 7))
    }
  }
}
