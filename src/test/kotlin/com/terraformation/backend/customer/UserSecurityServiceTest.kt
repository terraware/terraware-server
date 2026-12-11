package com.terraformation.backend.customer

import com.terraformation.backend.RunsAsUser
import com.terraformation.backend.TestClock
import com.terraformation.backend.auth.InMemoryKeycloakAdminClient
import com.terraformation.backend.auth.UserRepresentation
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.KeycloakPasswordRejectedException
import com.terraformation.backend.mockUser
import io.mockk.every
import io.mockk.spyk
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class UserSecurityServiceTest : RunsAsUser {
  private val authId = "keycloak-id"
  private val username = "realm-username"
  private val clock = TestClock(Instant.parse("2026-01-01T00:05:00Z"))
  private val adminClient = spyk(InMemoryKeycloakAdminClient())
  private val service = UserSecurityService(clock, adminClient)
  override val user: TerrawareUser = mockUser()

  @BeforeEach
  fun setUp() {
    every { user.authId } returns authId

    adminClient.create(
        UserRepresentation(
            email = "email@example.org",
            firstName = null,
            id = authId,
            lastName = null,
            username = username,
        ),
    )
  }

  @Test
  fun `requires existing password to change to new one`() {
    assertFalse(service.canChangePassword(), "Can change password")
    assertThrows<IllegalArgumentException> { service.changePassword("new", clock.instant) }
  }

  @Test
  fun `requires a recent login to set password`() {
    adminClient.setPassword(authId, "old")

    assertFalse(service.reauthenticationRequired(clock.instant.minusSeconds(300)), "Recent login")

    val authenticatedAt = clock.instant.minusSeconds(301)
    assertTrue(service.reauthenticationRequired(authenticatedAt), "Reauthentication required")
    assertThrows<RecentLoginRequiredException> {
      service.changePassword("new", authenticatedAt)
    }
  }

  @Test
  fun `sets new password on recent login session`() {
    adminClient.setPassword(authId, "old")
    assertTrue(service.canChangePassword(), "Can change password")

    service.changePassword("new", clock.instant)
    assertEquals(listOf("old", "new"), passwordWrites(), "Password updates")
  }

  @Test
  fun `throws exception if Keycloak rejects password`() {
    adminClient.setPassword(authId, "old-secret")

    assertThrows<KeycloakPasswordRejectedException> {
      service.changePassword("invalid", clock.instant)
    }
  }

  @Test
  fun `requires a valid login time`() {
    adminClient.setPassword(authId, "old")

    assertTrue(service.reauthenticationRequired(null), "Missing login time")
    assertTrue(service.reauthenticationRequired(clock.instant.plusSeconds(1)), "Future login time")
    assertThrows<RecentLoginRequiredException> { service.changePassword("new", null) }
  }

  private fun passwordWrites() = adminClient.getCredentials(authId).map { it.value }
}
