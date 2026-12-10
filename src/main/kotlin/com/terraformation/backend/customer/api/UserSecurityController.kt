package com.terraformation.backend.customer.api

import com.terraformation.backend.api.ApiResponse200
import com.terraformation.backend.api.ApiResponse400
import com.terraformation.backend.api.ApiResponse409
import com.terraformation.backend.api.ApiResponseSimpleSuccess
import com.terraformation.backend.api.CustomerEndpoint
import com.terraformation.backend.api.SimpleSuccessResponsePayload
import com.terraformation.backend.api.SuccessResponsePayload
import com.terraformation.backend.customer.UserSecurityService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.GetMapping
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
    return GetUserSecurityResponsePayload(
        canChangePassword = userSecurityService.canChangePassword(),
        reauthenticationRequired =
            userSecurityService.reauthenticationRequired(authenticatedAt(authentication)),
    )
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

data class GetUserSecurityResponsePayload(
    val canChangePassword: Boolean,
    val reauthenticationRequired: Boolean,
) : SuccessResponsePayload

class ChangeUserPasswordRequestPayload(
    @field:NotBlank
    @field:Size(max = 500)
    @Schema(format = "password", accessMode = Schema.AccessMode.WRITE_ONLY)
    val newPassword: String,
)
