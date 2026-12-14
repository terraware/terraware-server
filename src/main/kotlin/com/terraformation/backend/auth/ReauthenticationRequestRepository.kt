package com.terraformation.backend.auth

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest

/**
 * Distinguishes forced OIDC reauthentication from ordinary sign-in. When a callback matches a saved
 * authorization request with `max_age=0`, exposes its validated return path to the success handler,
 * falling back to the account Security page.
 */
internal class ReauthenticationRequestRepository(
    private val delegate: AuthorizationRequestRepository<OAuth2AuthorizationRequest> =
        HttpSessionOAuth2AuthorizationRequestRepository(),
) : AuthorizationRequestRepository<OAuth2AuthorizationRequest> by delegate {
  override fun removeAuthorizationRequest(
      request: HttpServletRequest,
      response: HttpServletResponse,
  ): OAuth2AuthorizationRequest? =
      delegate.removeAuthorizationRequest(request, response)?.also {
        if (it.additionalParameters["max_age"] == 0) {
          val returnTo = it.getAttribute<String>(RETURN_TO_ATTRIBUTE) ?: DEFAULT_RETURN_TO
          request.setAttribute(RETURN_TO_ATTRIBUTE, returnTo)
        }
      }

  companion object {
    val DEFAULT_RETURN_TO = "/myaccount/security"
    val RETURN_TO_ATTRIBUTE = "${ReauthenticationRequestRepository::class.java.name}.returnTo"

    fun getReturnTo(request: HttpServletRequest): String? =
        request.getAttribute(RETURN_TO_ATTRIBUTE) as? String
  }
}
