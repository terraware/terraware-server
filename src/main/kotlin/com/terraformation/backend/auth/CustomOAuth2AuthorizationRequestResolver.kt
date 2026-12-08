package com.terraformation.backend.auth

import com.terraformation.backend.log.perClassLogger
import jakarta.servlet.http.HttpServletRequest
import java.net.URI
import java.net.URISyntaxException
import java.nio.charset.StandardCharsets.UTF_8
import org.apache.http.HttpHeaders
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.web.util.UriUtils

class CustomOAuth2AuthorizationRequestResolver(
    repo: ClientRegistrationRepository,
    authorizationRequestBaseUri: String,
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

  private fun customizeAuthorizationRequest(
      authorizationRequest: OAuth2AuthorizationRequest,
      request: HttpServletRequest?,
  ): OAuth2AuthorizationRequest {
    val modifiedParams = authorizationRequest.additionalParameters.toMutableMap()
    val builder = OAuth2AuthorizationRequest.from(authorizationRequest)

    if (request?.getParameter("reauthenticate") == "true") {
      // Setting max_age to 0 forces Keycloak to reject the current auth session since it is always
      // more than 0 seconds old.
      modifiedParams["max_age"] = 0

      // If the client specified a valid URL path to return to after reauthentication, save it as
      // a session attribute.
      getReturnTo(request)?.let { returnTo ->
        builder.attributes {
          it[ReauthenticationRequestRepository.RETURN_TO_ATTRIBUTE] = returnTo
        }
      }

      // Prefill the current user's email address in the login form.
      val authentication = SecurityContextHolder.getContext().authentication
      val email = (authentication?.principal as? OidcUser)?.email
      if (authentication?.isAuthenticated == true && !email.isNullOrBlank()) {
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
