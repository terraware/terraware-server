package com.terraformation.backend.auth

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest

/**
 * Spring removes the saved authorization request before calling the success or failure handler.
 * Copy the destination to the callback request so either handler can return the user to the app.
 */
internal class ReauthenticationRequestRepository(
    private val delegate: AuthorizationRequestRepository<OAuth2AuthorizationRequest> =
        HttpSessionOAuth2AuthorizationRequestRepository(),
) : AuthorizationRequestRepository<OAuth2AuthorizationRequest> by delegate {
  override fun removeAuthorizationRequest(
      request: HttpServletRequest,
      response: HttpServletResponse,
  ): OAuth2AuthorizationRequest? =
      delegate.removeAuthorizationRequest(request, response)?.also { saved ->
        val parameters = saved.additionalParameters
        // Setup may reuse an existing login, so max_age alone doesn't identify these requests.
        if (parameters["max_age"] == 0 || "kc_action" in parameters) {
          val returnTo = saved.getAttribute<String>(RETURN_TO_ATTRIBUTE) ?: DEFAULT_RETURN_TO
          request.setAttribute(RETURN_TO_ATTRIBUTE, returnTo)
        }
      }

  companion object {
    val DEFAULT_RETURN_TO = "/myaccount/security"
    val RETURN_TO_ATTRIBUTE = "${ReauthenticationRequestRepository::class.java.name}.returnTo"
    val SUBJECT_ATTRIBUTE = "${ReauthenticationRequestRepository::class.java.name}.subject"

    fun checkAccount(
        saved: OAuth2AuthorizationRequest,
        currentSubject: String?,
        newSubject: String?,
    ) {
      val expected = saved.getAttribute<String>(SUBJECT_ATTRIBUTE) ?: return
      // Reauthentication must keep the same account. Another tab may have switched accounts
      // in Terraware, or the user may have signed in to Keycloak as someone else.
      if (currentSubject != expected || newSubject != expected) {
        throw OAuth2AuthenticationException("account_mismatch")
      }
    }

    fun getReturnTo(request: HttpServletRequest): String? =
        request.getAttribute(RETURN_TO_ATTRIBUTE) as? String
  }
}
