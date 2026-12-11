package com.terraformation.backend.customer

import com.terraformation.backend.auth.KeycloakAdminClient
import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.db.KeycloakPasswordRejectedException
import com.terraformation.backend.db.KeycloakRequestFailedException
import com.terraformation.backend.db.default_schema.UserType
import jakarta.inject.Named
import java.time.Duration
import java.time.Instant
import java.time.InstantSource

@Named
class UserSecurityService(
    private val clock: InstantSource,
    private val keycloakAdminClient: KeycloakAdminClient,
) {
  /** If the user last authenticated more than this amount of time ago, require reauthentication. */
  private val maxSessionAge = Duration.ofMinutes(5)!!

  fun canChangePassword(): Boolean {
    return authIdForPasswordChange() != null
  }

  fun reauthenticationRequired(authenticatedAt: Instant?): Boolean {
    val now = clock.instant()
    return authenticatedAt == null ||
        authenticatedAt.isAfter(now) ||
        authenticatedAt.isBefore(now.minus(maxSessionAge))
  }

  fun changePassword(newPassword: String, authenticatedAt: Instant?) {
    val authId =
        authIdForPasswordChange()
            ?: throw IllegalArgumentException("This account does not have a changeable password")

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

  /** Returns the auth ID of a user if they're able to change their password. */
  private fun authIdForPasswordChange(): String? {
    val user = currentUser()
    return when (user.userType) {
      UserType.Individual,
      UserType.Funder -> user.authId!!.let { if (hasPassword(it)) it else null }
      else -> null
    }
  }

  private fun hasPassword(authId: String): Boolean =
      try {
        keycloakAdminClient.getCredentials(authId).any { it.type == "password" }
      } catch (e: Exception) {
        throw KeycloakRequestFailedException("Unable to load account credentials", e)
      }
}
