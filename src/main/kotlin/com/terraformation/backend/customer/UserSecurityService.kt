package com.terraformation.backend.customer

import com.terraformation.backend.auth.CONFIGURE_RECOVERY_AUTHN_CODES
import com.terraformation.backend.auth.CredentialRepresentation
import com.terraformation.backend.auth.KeycloakAdminClient
import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.KeycloakPasswordRejectedException
import com.terraformation.backend.db.KeycloakRequestFailedException
import com.terraformation.backend.db.LockService
import com.terraformation.backend.db.LockType
import com.terraformation.backend.db.OperationInProgressException
import com.terraformation.backend.db.default_schema.UserType
import jakarta.inject.Named
import java.time.Duration
import java.time.Instant
import java.time.InstantSource
import org.jooq.DSLContext
import org.jooq.exception.DataAccessException

private const val OTP = "otp"
private const val PASSKEY = "webauthn-passwordless"
private const val RECOVERY_CODES = "recovery-authn-codes"

data class Authenticator(val id: String, val label: String?)

data class UserSecurity(
    val authenticators: List<Authenticator>,
    val canChangePassword: Boolean,
    val canManageTwoFactor: Boolean,
    val hasRecoveryCodes: Boolean,
    val passkeys: List<Authenticator>,
    val reauthenticationRequired: Boolean,
)

@Named
class UserSecurityService(
    private val clock: InstantSource,
    private val dslContext: DSLContext,
    private val keycloakAdminClient: KeycloakAdminClient,
    private val lockService: LockService,
) {
  /** If the user last authenticated more than this amount of time ago, require reauthentication. */
  private val maxSessionAge = Duration.ofMinutes(5)!!

  fun getSecurity(authenticatedAt: Instant?, user: TerrawareUser = currentUser()): UserSecurity {
    val authId = securityAuthId(user)
    val credentials = authId?.let { getCredentials(it) }.orEmpty()
    return UserSecurity(
        authenticators =
            credentials.filter { it.type == OTP }.map { Authenticator(it.id!!, it.userLabel) },
        canChangePassword = credentials.any { it.type == "password" },
        canManageTwoFactor = authId != null,
        hasRecoveryCodes = credentials.any { it.type == RECOVERY_CODES },
        passkeys =
            credentials.filter { it.type == PASSKEY }.map { Authenticator(it.id!!, it.userLabel) },
        reauthenticationRequired = reauthenticationRequired(authenticatedAt),
    )
  }

  fun reauthenticationRequired(authenticatedAt: Instant?): Boolean {
    val now = clock.instant()
    return authenticatedAt == null ||
        authenticatedAt.isAfter(now) ||
        authenticatedAt.isBefore(now.minus(maxSessionAge))
  }

  fun changePassword(newPassword: String, authenticatedAt: Instant?) {
    val authId =
        securityAuthId(currentUser())?.takeIf { id ->
          getCredentials(id).any { it.type == "password" }
        } ?: throw IllegalArgumentException("This account does not have a changeable password")

    if (reauthenticationRequired(authenticatedAt)) {
      throw RecentLoginRequiredException()
    }

    try {
      keycloakAdminClient.setPassword(authId, newPassword)
    } catch (e: KeycloakPasswordRejectedException) {
      throw e
    } catch (e: Exception) {
      throw KeycloakRequestFailedException("Unable to change the password", e)
    }
  }

  fun removeAuthenticator(credentialId: String, authenticatedAt: Instant?) {
    removeCredential(credentialId, authenticatedAt, OTP)
  }

  fun removePasskey(credentialId: String, authenticatedAt: Instant?) {
    removeCredential(credentialId, authenticatedAt, PASSKEY)
  }

  private fun removeCredential(credentialId: String, authenticatedAt: Instant?, type: String) {
    val user = currentUser()
    val authId =
        requireNotNull(securityAuthId(user)) { "This account cannot manage authenticators" }
    if (reauthenticationRequired(authenticatedAt)) {
      throw RecentLoginRequiredException()
    }

    try {
      dslContext.transaction { _ ->
        // Two concurrent removals must not each see the other device as a remaining factor.
        if (
            !lockService.tryExclusiveTransactional(
                LockType.AUTHENTICATOR_REMOVAL,
                user.userId.value,
            )
        ) {
          throw OperationInProgressException("An authenticator is being removed")
        }
        removeCredential(authId, credentialId, type)
      }
    } catch (e: DataAccessException) {
      // jOOQ wraps checked exceptions thrown inside the transaction.
      throw e.cause as? KeycloakRequestFailedException ?: e
    }
  }

  private fun removeCredential(authId: String, credentialId: String, type: String) {
    val credentials = getCredentials(authId)
    val devices = credentials.filter { it.type == type }
    require(devices.any { it.id == credentialId }) { "Unknown authenticator" }

    if (type == PASSKEY && devices.size == 1 && credentials.none { it.type == "password" }) {
      require(hasLinkedSignInProvider(authId)) { "Cannot remove the only sign-in method" }
    }

    try {
      if (type == OTP && devices.size == 1) {
        // Leave a working authenticator if recovery cleanup fails.
        cancelPendingRecoverySetup(authId)
        credentials
            .filter { it.type == RECOVERY_CODES }
            .forEach { credential ->
              keycloakAdminClient.removeCredential(authId, credential.id!!)
            }
      }
      keycloakAdminClient.removeCredential(authId, credentialId)
    } catch (e: Exception) {
      // The delete may have succeeded even if we didn't receive the response.
      if (getCredentials(authId).any { it.id == credentialId }) {
        throw KeycloakRequestFailedException("Unable to remove the authenticator", e)
      }
    }
  }

  private fun hasLinkedSignInProvider(authId: String): Boolean {
    try {
      val identities = keycloakAdminClient.get(authId)?.federatedIdentities.orEmpty()
      return identities.any { identity ->
        val provider =
            keycloakAdminClient.getIdentityProvider(identity.identityProvider) ?: return@any false
        // Keycloak's realm login page excludes providers linked to an organization.
        provider.enabled &&
            provider.hideOnLogin != true &&
            provider.linkOnly != true &&
            provider.organizationLinks.isNullOrEmpty()
      }
    } catch (e: Exception) {
      throw KeycloakRequestFailedException("Unable to load linked accounts", e)
    }
  }

  /** Keycloak schedules recovery setup when the first OTP is verified, even if the popup closes. */
  private fun cancelPendingRecoverySetup(authId: String) {
    val actions = keycloakAdminClient.get(authId)!!.requiredActions.orEmpty()
    if (CONFIGURE_RECOVERY_AUTHN_CODES in actions) {
      keycloakAdminClient.updateRequiredActions(authId, actions - CONFIGURE_RECOVERY_AUTHN_CODES)
    }
  }

  private fun securityAuthId(user: TerrawareUser): String? {
    return when (user.userType) {
      UserType.Individual,
      UserType.Funder -> user.authId
      else -> null
    }
  }

  private fun getCredentials(authId: String): List<CredentialRepresentation> =
      try {
        keycloakAdminClient.getCredentials(authId)
      } catch (e: Exception) {
        throw KeycloakRequestFailedException("Unable to load account credentials", e)
      }
}
