package com.terraformation.backend.customer

import com.terraformation.backend.RunsAsUser
import com.terraformation.backend.auth.CONFIGURE_RECOVERY_AUTHN_CODES
import com.terraformation.backend.auth.CredentialRepresentation
import com.terraformation.backend.auth.FederatedIdentity
import com.terraformation.backend.auth.IdentityProvider
import com.terraformation.backend.auth.InMemoryKeycloakAdminClient
import com.terraformation.backend.auth.UserRepresentation
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.KeycloakPasswordRejectedException
import com.terraformation.backend.db.KeycloakRequestFailedException
import com.terraformation.backend.db.LockService
import com.terraformation.backend.db.default_schema.UserType
import com.terraformation.backend.mockUser
import io.mockk.every
import io.mockk.spyk
import java.io.IOException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class UserSecurityServiceTest : DatabaseTest(), RunsAsUser {
  private val authId = "keycloak-id"
  private val username = "realm-username"
  private val adminClient = spyk(InMemoryKeycloakAdminClient())
  private val service by lazy {
    UserSecurityService(clock, dslContext, adminClient, LockService(dslContext))
  }
  private val otp =
      CredentialRepresentation(id = "device", type = "otp", userLabel = "Phone", value = null)
  private val passkey =
      CredentialRepresentation(
          id = "key",
          type = "webauthn-passwordless",
          userLabel = "Laptop",
          value = null,
      )
  private val recovery =
      CredentialRepresentation(id = "codes", type = "recovery-authn-codes", value = null)
  override val user: TerrawareUser = mockUser()

  @BeforeEach
  fun setUp() {
    every { user.authId } returns authId
    insertUser(authId = authId)
    every { user.userId } returns inserted.userId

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
  fun `funders without passwords can manage two-factor authentication but cannot set passwords`() {
    every { user.userType } returns UserType.Funder
    adminClient.credentials[authId] = listOf(otp, recovery, passkey)

    assertEquals(
        UserSecurity(
            authenticators = listOf(Authenticator("device", "Phone")),
            canChangePassword = false,
            canManageTwoFactor = true,
            hasRecoveryCodes = true,
            passkeys = listOf(Authenticator("key", "Laptop")),
            reauthenticationRequired = false,
        ),
        service.getSecurity(clock.instant),
        "Security settings for a social login",
    )
    assertThrows<IllegalArgumentException> { service.changePassword("new", clock.instant) }
  }

  @Test
  fun `requires a recent login to change a password or remove an authenticator`() {
    adminClient.setPassword(authId, "old")

    assertFalse(service.reauthenticationRequired(clock.instant.minusSeconds(300)), "Recent login")

    val authenticatedAt = clock.instant.minusSeconds(301)
    assertTrue(service.reauthenticationRequired(authenticatedAt), "Reauthentication required")
    assertThrows<RecentLoginRequiredException> {
      service.changePassword("new", authenticatedAt)
    }
    assertThrows<RecentLoginRequiredException> {
      service.removeAuthenticator("device", authenticatedAt)
    }
  }

  @Test
  fun `removing a passkey preserves authenticators and recovery codes and requires another login method`() {
    adminClient.credentials[authId] = listOf(otp, recovery, passkey)
    assertThrows<IllegalArgumentException> { service.removePasskey("device", clock.instant) }
    assertThrows<IllegalArgumentException> { service.removeAuthenticator("key", clock.instant) }
    assertThrows<IllegalArgumentException> { service.removePasskey("key", clock.instant) }
    assertThrows<RecentLoginRequiredException> { service.removePasskey("key", null) }

    adminClient.credentials[authId] = listOf(otp, recovery, passkey, passkey.copy(id = "old"))
    service.removePasskey("old", clock.instant)
    assertEquals(
        listOf(otp, recovery, passkey),
        adminClient.getCredentials(authId),
        "Remaining passkey",
    )

    val password = CredentialRepresentation(id = "password", type = "password", value = null)
    adminClient.credentials[authId] = listOf(otp, recovery, passkey, password)
    service.removePasskey("key", clock.instant)

    assertEquals(
        listOf(otp, recovery, password),
        adminClient.getCredentials(authId),
        "Credentials after removing the last passkey with a password available",
    )
  }

  @Test
  fun `a linked provider can replace the last passkey only when available for realm login`() {
    val alias = "custom-oidc"
    val user = adminClient.get(authId)!!
    adminClient.update(
        user.copy(federatedIdentities = listOf(FederatedIdentity(identityProvider = alias)))
    )
    adminClient.credentials[authId] = listOf(passkey)
    // An organization-only or missing provider is absent from the realm lookup.
    assertThrows<IllegalArgumentException> { service.removePasskey("key", clock.instant) }

    val provider = IdentityProvider(alias = alias, enabled = true)

    for (unavailable in
        listOf(
            provider.copy(enabled = false),
            provider.copy(hideOnLogin = true),
            provider.copy(linkOnly = true),
        )) {
      adminClient.realmIdentityProviders[alias] = unavailable
      assertThrows<IllegalArgumentException>("Unavailable provider: $unavailable") {
        service.removePasskey("key", clock.instant)
      }
    }

    adminClient.realmIdentityProviders[alias] = provider
    service.removePasskey("key", clock.instant)
    assertEquals(
        emptyList<CredentialRepresentation>(),
        adminClient.getCredentials(authId),
        "Credentials after removing the last passkey with a linked provider",
    )
  }

  @Test
  fun `sets new password on recent login session`() {
    adminClient.setPassword(authId, "old")
    assertTrue(service.getSecurity(clock.instant).canChangePassword, "Can change password")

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

  @Test
  fun `only removes the current user's authenticators`() {
    adminClient.credentials[authId] = listOf(otp, recovery)
    adminClient.credentials["another"] = listOf(otp.copy(id = "other"))

    assertThrows<IllegalArgumentException> { service.removeAuthenticator("other", clock.instant) }
    assertThrows<IllegalArgumentException> { service.removeAuthenticator("codes", clock.instant) }
    every { user.userType } returns UserType.DeviceManager
    assertFalse(service.getSecurity(clock.instant).canManageTwoFactor, "Device manager eligibility")
    assertThrows<IllegalArgumentException> { service.removeAuthenticator("device", clock.instant) }

    assertEquals(
        listOf(otp, recovery),
        adminClient.getCredentials(authId),
        "Credentials after invalid removals",
    )
  }

  @Test
  fun `canceling pending recovery setup preserves other actions and concurrent profile edits`() {
    adminClient.credentials[authId] = listOf(otp)
    val account =
        adminClient
            .get(authId)!!
            .copy(requiredActions = listOf(CONFIGURE_RECOVERY_AUTHN_CODES, "VERIFY_EMAIL"))
    // The profile changes between reading the pending actions and writing them back.
    val edited = account.copy(firstName = "New name")
    adminClient.update(edited)
    every { adminClient.get(authId) } returns account andThenAnswer { callOriginal() }

    service.removeAuthenticator("device", clock.instant)

    assertEquals(
        edited.copy(requiredActions = listOf("VERIFY_EMAIL")),
        adminClient.get(authId),
        "Remaining required actions",
    )
  }

  @Test
  fun `keeps recovery codes until the final authenticator and allows retry after partial failure`() {
    adminClient.credentials[authId] = listOf(otp, otp.copy(id = "old"), recovery)

    service.removeAuthenticator("old", clock.instant)
    assertEquals(
        listOf(otp, recovery),
        adminClient.getCredentials(authId),
        "Credentials with one remaining device",
    )

    every { adminClient.removeCredential(authId, "device") } throws IOException()
    assertThrows<KeycloakRequestFailedException> {
      service.removeAuthenticator("device", clock.instant)
    }
    assertEquals(
        listOf(otp),
        adminClient.getCredentials(authId),
        "Authenticator after failed deletion",
    )

    every { adminClient.removeCredential(authId, "device") } answers { callOriginal() }
    service.removeAuthenticator("device", clock.instant)
    assertEquals(
        emptyList<CredentialRepresentation>(),
        adminClient.getCredentials(authId),
        "Credentials after retry",
    )
  }

  private fun passwordWrites() = adminClient.getCredentials(authId).map { it.value }
}
