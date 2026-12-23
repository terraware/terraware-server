package com.terraformation.backend.customer.api

import com.terraformation.backend.api.ApiResponse200
import com.terraformation.backend.api.ApiResponse400
import com.terraformation.backend.api.ApiResponse409
import com.terraformation.backend.api.ApiResponse423
import com.terraformation.backend.api.ApiResponseSimpleSuccess
import com.terraformation.backend.api.CustomerEndpoint
import com.terraformation.backend.api.SimpleSuccessResponsePayload
import com.terraformation.backend.api.SuccessResponsePayload
import com.terraformation.backend.customer.UserSecurityService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import java.time.Instant
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

internal const val SET_PASSWORD_ENDPOINT = "/api/v1/users/me/password"

@CustomerEndpoint
@RestController
class UserSecurityController(
    private val userSecurityService: UserSecurityService,
) {
  @GetMapping("/api/v1/users/me/security")
  @Operation(summary = "Gets the current user's account security settings.")
  @ApiResponse200
  fun getMySecurity(authentication: Authentication): GetUserSecurityResponsePayload {
    val security = userSecurityService.getSecurity(authenticatedAt(authentication))
    return GetUserSecurityResponsePayload(
        authenticators = security.authenticators.map { AuthenticatorPayload(it.id, it.label) },
        canChangePassword = security.canChangePassword,
        canManageTwoFactor = security.canManageTwoFactor,
        hasRecoveryCodes = security.hasRecoveryCodes,
        passkeys = security.passkeys.map { AuthenticatorPayload(it.id, it.label) },
        reauthenticationRequired = security.reauthenticationRequired,
    )
  }

  @DeleteMapping("/api/v1/users/me/security/authenticators/{credentialId}")
  @Operation(
      summary = "Removes an authenticator. Removing the last one also removes recovery codes."
  )
  @ApiResponseSimpleSuccess
  @ApiResponse400
  @ApiResponse409("The user must sign in again before removing an authenticator.")
  @ApiResponse423("Another removal is in progress.")
  fun removeMyAuthenticator(
      @PathVariable credentialId: String,
      authentication: Authentication,
  ): SimpleSuccessResponsePayload {
    userSecurityService.removeAuthenticator(credentialId, authenticatedAt(authentication))
    return SimpleSuccessResponsePayload()
  }

  @DeleteMapping("/api/v1/users/me/security/passkeys/{credentialId}")
  @Operation(summary = "Removes a passkey from the current user's account.")
  @ApiResponseSimpleSuccess
  @ApiResponse400
  @ApiResponse409("The user must sign in again before removing a passkey.")
  @ApiResponse423("Another removal is in progress.")
  fun removeMyPasskey(
      @PathVariable credentialId: String,
      authentication: Authentication,
  ): SimpleSuccessResponsePayload {
    userSecurityService.removePasskey(credentialId, authenticatedAt(authentication))
    return SimpleSuccessResponsePayload()
  }

  @PutMapping(SET_PASSWORD_ENDPOINT)
  @Operation(summary = "Changes the current user's password.")
  @ApiResponseSimpleSuccess
  @ApiResponse400
  @ApiResponse409("The user must sign in again before changing their password.")
  fun changeMyPassword(
      @RequestBody @Valid payload: ChangeUserPasswordRequestPayload,
      authentication: Authentication,
  ): SimpleSuccessResponsePayload {
    userSecurityService.changePassword(payload.newPassword, authenticatedAt(authentication))
    return SimpleSuccessResponsePayload()
  }

  private fun authenticatedAt(authentication: Authentication): Instant? = runCatching {
    when (authentication) {
      is JwtAuthenticationToken ->
          authentication.token.getClaimAsInstant(IdTokenClaimNames.AUTH_TIME)
      else -> (authentication.principal as? OidcUser)?.authenticatedAt
    }
  }
      .getOrNull()
}

data class AuthenticatorPayload(
    @Schema(description = "Keycloak credential ID to use when removing this authenticator.") //
    val id: String,
    @Schema(description = "Name supplied by the user during setup, if any.") //
    val label: String?,
)

data class GetUserSecurityResponsePayload(
    @Schema(description = "Enrolled time-based one-time password (TOTP) authenticators.") //
    val authenticators: List<AuthenticatorPayload>,
    val canChangePassword: Boolean,
    @Schema(
        description = "Includes users who sign in through a social provider without a password."
    )
    val canManageTwoFactor: Boolean,
    val hasRecoveryCodes: Boolean,
    @Schema(description = "Passkeys registered for passwordless sign-in.") //
    val passkeys: List<AuthenticatorPayload>,
    @Schema(description = "True if security changes require a fresh sign-in.") //
    val reauthenticationRequired: Boolean,
) : SuccessResponsePayload

class ChangeUserPasswordRequestPayload(
    @field:NotBlank
    @Schema(format = "password", accessMode = Schema.AccessMode.WRITE_ONLY)
    val newPassword: String,
)
