package com.terraformation.backend.auth

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpSession
import java.time.InstantSource
import java.util.UUID
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames

/**
 * Spring removes the saved authorization request before calling the success or failure handler.
 * Copy the return path and popup channel to the callback request so either handler can use them.
 */
internal class ReauthenticationRequestRepository(
    private val clock: InstantSource,
    private val delegate: AuthorizationRequestRepository<OAuth2AuthorizationRequest> =
        HttpSessionOAuth2AuthorizationRequestRepository(),
) : AuthorizationRequestRepository<OAuth2AuthorizationRequest> {
  override fun saveAuthorizationRequest(
      authorizationRequest: OAuth2AuthorizationRequest,
      request: HttpServletRequest,
      response: HttpServletResponse,
  ) {
    val channel = authorizationRequest.getAttribute<UUID>(POPUP_ATTRIBUTE)
    if (channel == null) {
      delegate.saveAuthorizationRequest(authorizationRequest, request, response)
      return
    }

    // Spring's default repository has a single slot. Store each popup separately so tabs
    // don't overwrite each other. Bound the number left behind by manually closed windows.
    val session = request.session
    session.popupKeys().sortedDescending().drop(MAX_POPUPS - 1).forEach(session::removeAttribute)
    session.setAttribute(
        "$POPUP_ATTRIBUTE.${clock.millis()}.$channel",
        authorizationRequest,
    )
  }

  private fun HttpSession.popupKeys() =
      attributeNames.asSequence().filter { it.startsWith("$POPUP_ATTRIBUTE.") }

  private fun findPopup(request: HttpServletRequest, remove: Boolean): OAuth2AuthorizationRequest? {
    // Keycloak echoes OAuth state. Use it to find the channel we saved for this popup.
    val state = request.getParameter(OAuth2ParameterNames.STATE) ?: return null
    val session = request.getSession(false) ?: return null
    for (key in session.popupKeys()) {
      val saved = session.getAttribute(key) as? OAuth2AuthorizationRequest ?: continue
      if (saved.state == state) {
        if (remove) {
          session.removeAttribute(key)
        }
        return saved
      }
    }
    return null
  }

  override fun loadAuthorizationRequest(request: HttpServletRequest): OAuth2AuthorizationRequest? =
      findPopup(request, remove = false) ?: delegate.loadAuthorizationRequest(request)

  override fun removeAuthorizationRequest(
      request: HttpServletRequest,
      response: HttpServletResponse,
  ): OAuth2AuthorizationRequest? =
      (findPopup(request, remove = true) ?: delegate.removeAuthorizationRequest(request, response))
          ?.also { saved ->
            val parameters = saved.additionalParameters
            val action = saved.getAttribute<String>(SETUP_ATTRIBUTE)
            if (action != null) {
              request.setAttribute(SETUP_ATTRIBUTE, saved)
            }
            if (action != null || parameters["max_age"] == 0 || "kc_action" in parameters) {
              val returnTo = saved.getAttribute<String>(RETURN_TO_ATTRIBUTE) ?: DEFAULT_RETURN_TO
              request.setAttribute(RETURN_TO_ATTRIBUTE, returnTo)
            }
            saved.getAttribute<UUID>(POPUP_ATTRIBUTE)?.let { channel ->
              request.setAttribute(POPUP_ATTRIBUTE, channel)
            }
          }

  companion object {
    const val ACCOUNT_MISMATCH = "account_mismatch"
    private const val MAX_POPUPS = 8
    val DEFAULT_RETURN_TO = "/myaccount/security"
    val POPUP_ATTRIBUTE = "${ReauthenticationRequestRepository::class.java.name}.popup"
    val RETURN_TO_ATTRIBUTE = "${ReauthenticationRequestRepository::class.java.name}.returnTo"
    val SETUP_ATTRIBUTE = "${ReauthenticationRequestRepository::class.java.name}.setup"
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
        throw OAuth2AuthenticationException(ACCOUNT_MISMATCH)
      }
    }

    fun getReturnTo(request: HttpServletRequest): String? =
        request.getAttribute(RETURN_TO_ATTRIBUTE) as? String

    fun getPopup(request: HttpServletRequest): UUID? =
        request.getAttribute(POPUP_ATTRIBUTE) as? UUID
  }
}
