package com.terraformation.backend.auth

import com.terraformation.backend.customer.UserSecurity
import com.terraformation.backend.log.perClassLogger
import jakarta.servlet.http.HttpServletRequest
import java.net.URI
import java.net.URISyntaxException
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import org.apache.http.HttpHeaders
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.web.util.UriUtils

class CustomOAuth2AuthorizationRequestResolver(
    repo: ClientRegistrationRepository,
    authorizationRequestBaseUri: String,
    private val getSecurity: (String, Instant?) -> UserSecurity,
) : OAuth2AuthorizationRequestResolver {
  private val log = perClassLogger()
  private val delegate =
      DefaultOAuth2AuthorizationRequestResolver(repo, authorizationRequestBaseUri)

  override fun resolve(request: HttpServletRequest): OAuth2AuthorizationRequest? {
    val authorizationRequest = delegate.resolve(request) ?: return null
    return customizeAuthorizationRequest(authorizationRequest, request)
  }

  override fun resolve(
      request: HttpServletRequest,
      clientRegistrationId: String,
  ): OAuth2AuthorizationRequest? {
    val authorizationRequest = delegate.resolve(request, clientRegistrationId) ?: return null
    return customizeAuthorizationRequest(authorizationRequest, request)
  }

  /**
   * Builds a fresh authorization request to start credential setup in Keycloak, or returns null if
   * the completed request has no pending setup action.
   *
   * Setup starts with an ordinary OpenID Connect request so we can verify that Keycloak signed in
   * the same user who requested setup in Terraware. Once that check succeeds, the authentication
   * success handler calls this method to send the saved setup action to Keycloak with a new state
   * and nonce.
   */
  internal fun resolveSetup(request: HttpServletRequest): OAuth2AuthorizationRequest? {
    val saved =
        request.getAttribute(ReauthenticationRequestRepository.SETUP_ATTRIBUTE)
            as? OAuth2AuthorizationRequest ?: return null
    val registrationId = saved.getAttribute<String>(OAuth2ParameterNames.REGISTRATION_ID)!!
    // Generate new state, nonce and PKCE parameters. Carry over only the verified account,
    // setup action and navigation details from the first request.
    val setup = delegate.resolve(request, registrationId) ?: return null
    return OAuth2AuthorizationRequest.from(setup)
        .additionalParameters { parameters ->
          parameters["kc_action"] =
              saved.getAttribute<String>(ReauthenticationRequestRepository.SETUP_ATTRIBUTE)!!
          for (key in listOf("display", "funderLogin")) {
            saved.additionalParameters[key]?.let { parameters[key] = it }
          }
        }
        .attributes { attributes ->
          attributes[ReauthenticationRequestRepository.SUBJECT_ATTRIBUTE] =
              saved.getAttribute<String>(ReauthenticationRequestRepository.SUBJECT_ATTRIBUTE)!!
          attributes[ReauthenticationRequestRepository.RETURN_TO_ATTRIBUTE] =
              ReauthenticationRequestRepository.getReturnTo(request)!!
          ReauthenticationRequestRepository.getPopup(request)?.let { popup ->
            attributes[ReauthenticationRequestRepository.POPUP_ATTRIBUTE] = popup
          }
        }
        .build()
  }

  private fun customizeAuthorizationRequest(
      authorizationRequest: OAuth2AuthorizationRequest,
      request: HttpServletRequest,
  ): OAuth2AuthorizationRequest? {
    val modifiedParams = authorizationRequest.additionalParameters.toMutableMap()
    val builder = OAuth2AuthorizationRequest.from(authorizationRequest)

    val operation = request.getParameter("operation")
    val forceLogin = request.getParameter("reauthenticate") == "true"
    if (forceLogin || operation != null) {
      val authentication = SecurityContextHolder.getContext().authentication
      val user = authentication?.takeIf { it.isAuthenticated }?.principal as? OidcUser
      val subject = user?.subject
      request.getParameter("popup")?.let { channel ->
        if (subject == null) {
          return null
        }
        val id = runCatching { UUID.fromString(channel) }.getOrNull() ?: return null
        // Keycloak only needs the layout hint. The channel is for the two Terraware tabs.
        modifiedParams["display"] = "popup"
        builder.attributes { it[ReauthenticationRequestRepository.POPUP_ATTRIBUTE] = id }
      }
      if (operation != null) {
        if (subject == null) {
          return null
        }
        val security = getSecurity(subject, user.authenticatedAt)
        if (!security.canManageTwoFactor) {
          return null
        }
        // Keycloak performs kc_action before returning to Terraware. Verify the SSO account
        // on a separate round trip first, since login_hint only prefills the login form.
        val action =
            when (operation) {
              "configurePasskey" -> "webauthn-register-passwordless"
              "configureTotp" -> "CONFIGURE_TOTP"
              "configureRecoveryCodes" -> {
                if (security.authenticators.isEmpty()) {
                  return null
                }
                CONFIGURE_RECOVERY_AUTHN_CODES
              }
              else -> return null
            }
        builder.attributes { it[ReauthenticationRequestRepository.SETUP_ATTRIBUTE] = action }
        // max_age=0 forces a fresh sign-in. Setup can reuse SSO if the user signed in recently.
        if (security.reauthenticationRequired) {
          modifiedParams["max_age"] = 0
        }
      }
      if (forceLogin) {
        modifiedParams["max_age"] = 0
      }

      // Spring saves these attributes with the request so the callback can recover the original
      // account and destination without sending either value as a query parameter to Keycloak.
      builder.attributes { attributes ->
        getReturnTo(request)?.let { target ->
          attributes[ReauthenticationRequestRepository.RETURN_TO_ATTRIBUTE] = target
        }
        if (subject != null) {
          attributes[ReauthenticationRequestRepository.SUBJECT_ATTRIBUTE] = subject
        }
      }

      // Prefill the current user's email address in the login form.
      val email = user?.email
      if (!email.isNullOrBlank()) {
        modifiedParams["login_hint"] = email
        builder.authorizationRequestUri { uri ->
          uri.replaceQueryParam("login_hint", UriUtils.encode(email, UTF_8)).build()
        }
      }
    }

    if (isRequestFunderLogin(request)) {
      modifiedParams["funderLogin"] = "true"
    }

    return builder.additionalParameters(modifiedParams).build()
  }

  /** Returns the value of the returnTo query parameter if it is a valid local URL path. */
  private fun getReturnTo(request: HttpServletRequest): String? {
    val returnTo = request.getParameter("returnTo") ?: return null

    val target = returnTo.substringBefore('#')
    val uri =
        try {
          URI(target)
        } catch (_: URISyntaxException) {
          null
        }
    if (
        uri == null ||
            !target.startsWith('/') ||
            target.startsWith("//") ||
            uri.isAbsolute ||
            uri.rawAuthority != null
    ) {
      log.error("Invalid reauthentication returnTo {}", target)
      return null
    }

    return target
  }

  fun isRequestFunderLogin(request: HttpServletRequest?): Boolean {
    val referer = request?.getHeader(HttpHeaders.REFERER)
    return request?.requestURI?.contains("/funder") == true ||
        (referer != null && referer.contains("/funder"))
  }
}
