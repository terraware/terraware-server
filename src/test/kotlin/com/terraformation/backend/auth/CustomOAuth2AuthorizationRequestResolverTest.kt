package com.terraformation.backend.auth

import com.terraformation.backend.customer.Authenticator
import com.terraformation.backend.customer.UserSecurity
import io.mockk.every
import io.mockk.mockk
import jakarta.servlet.http.HttpServletRequest
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.time.InstantSource
import java.util.UUID
import java.util.stream.Stream
import org.apache.http.HttpHeaders
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import org.springframework.web.util.UriComponentsBuilder

class CustomOAuth2AuthorizationRequestResolverTest {
  private val client =
      ClientRegistration.withRegistrationId("keycloak")
          .clientId("backend")
          .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
          .redirectUri("{baseUrl}/api/oauth2/code/{registrationId}")
          .authorizationUri("https://example.org/authorize")
          .tokenUri("https://example.org/token")
          .scope("openid")
          .build()
  private val repository = ReauthenticationRequestRepository(InstantSource.fixed(Instant.EPOCH))
  private var security =
      UserSecurity(
          authenticators = emptyList(),
          canChangePassword = false,
          canManageTwoFactor = true,
          hasRecoveryCodes = false,
          passkeys = emptyList(),
          reauthenticationRequired = false,
      )
  private val resolver =
      CustomOAuth2AuthorizationRequestResolver(
          InMemoryClientRegistrationRepository(client),
          "/api/oauth2/authorization",
      ) { _, _ ->
        security
      }

  @Test
  fun `only a matching callback for a forced login is marked as reauthentication`() {
    val request = MockHttpServletRequest("GET", "/api/oauth2/authorization/keycloak")
    request.setParameter("returnTo", "/settings/security?tab=passkeys&filter=a%2Bb#details")

    val email = "user+security@example.com"

    val normal = resolveAsUser(request, email)!!
    assertNull(normal.additionalParameters["max_age"], "Normal login max_age")
    assertNull(normal.additionalParameters["login_hint"], "Normal login hint")

    request.setParameter("reauthenticate", "true")
    val forced = resolveAsUser(request, email)!!
    assertEquals(0, forced.additionalParameters["max_age"], "Forced login max_age")
    assertEquals(email, forced.additionalParameters["login_hint"], "Forced login hint")

    val hintParam =
        UriComponentsBuilder.fromUriString(forced.authorizationRequestUri)
            .build()
            .queryParams
            .getFirst("login_hint")
    assertEquals(email, hintParam?.let { URLDecoder.decode(it, UTF_8) }, "Redirect login hint")
  }

  @Test
  fun `recent login skips forced authentication but still binds setup to the initiating account`() {
    val request = MockHttpServletRequest("GET", "/api/oauth2/authorization/keycloak")
    request.setParameter("operation", "configurePasskey")
    request.setParameter("returnTo", "/settings?tab=security")
    val channel = UUID.randomUUID()
    request.setParameter("popup", channel.toString())
    val setup = resolveAsUser(request)!!
    assertFalse(setup.authorizationRequestUri.contains("kc_action"), "Setup before account check")
    assertNull(setup.additionalParameters["max_age"], "Recent login max_age")

    val response = MockHttpServletResponse()
    repository.saveAuthorizationRequest(setup, request, response)
    val callback = MockHttpServletRequest("GET", "/api/oauth2/code/keycloak")
    callback.setSession(request.session)
    callback.setParameter("state", "unrelated")
    assertNull(repository.removeAuthorizationRequest(callback, response), "Unmatched state")
    assertNull(ReauthenticationRequestRepository.getPopup(callback), "Unmatched popup")

    callback.setParameter("state", setup.state!!)
    val saved = repository.removeAuthorizationRequest(callback, response)!!
    assertEquals(channel, ReauthenticationRequestRepository.getPopup(callback), "Setup channel")
    assertEquals(
        "/settings?tab=security",
        ReauthenticationRequestRepository.getReturnTo(callback),
        "Destination after account check",
    )
    ReauthenticationRequestRepository.checkAccount(saved, "user", "user")
    val registration = resolver.resolveSetup(callback)!!
    assertNotEquals(saved.state, registration.state, "Fresh state")
    assertNotEquals(
        saved.additionalParameters["nonce"],
        registration.additionalParameters["nonce"],
        "Fresh nonce",
    )
    assertEquals(
        "popup",
        registration.additionalParameters["display"],
        "Passkey registration display mode",
    )
    assertEquals(
        "webauthn-register-passwordless",
        UriComponentsBuilder.fromUriString(registration.authorizationRequestUri)
            .build()
            .queryParams
            .getFirst("kc_action"),
        "Passkey registration action in redirect URL",
    )
    repository.saveAuthorizationRequest(registration, callback, response)
    val done = MockHttpServletRequest("GET", "/api/oauth2/code/keycloak")
    done.setSession(callback.session)
    done.setParameter("state", registration.state!!)
    val finalRequest = repository.removeAuthorizationRequest(done, response)!!
    assertEquals(
        channel,
        ReauthenticationRequestRepository.getPopup(done),
        "Popup channel after registration",
    )
    assertEquals(
        "/settings?tab=security",
        ReauthenticationRequestRepository.getReturnTo(done),
        "Destination after registration",
    )
    assertNull(resolver.resolveSetup(done), "Setup runs once")
    assertThrows<OAuth2AuthenticationException> {
      ReauthenticationRequestRepository.checkAccount(finalRequest, "user", "other")
    }
    val mismatch =
        assertThrows<OAuth2AuthenticationException> {
          ReauthenticationRequestRepository.checkAccount(saved, "user", "other")
        }
    assertEquals(
        "account_mismatch",
        mismatch.error.errorCode,
        "Error code for a different Keycloak account",
    )
    assertThrows<OAuth2AuthenticationException> {
      ReauthenticationRequestRepository.checkAccount(saved, "other", "user")
    }
  }

  @Test
  fun `recovery setup requires an enrolled authenticator and a recent login`() {
    val request = MockHttpServletRequest("GET", "/api/oauth2/authorization/keycloak")
    request.setParameter("operation", "configureRecoveryCodes")
    assertNull(resolveAsUser(request), "Recovery setup without an authenticator")

    security =
        security.copy(
            authenticators = listOf(Authenticator("otp", null)),
            reauthenticationRequired = true,
        )
    val setup = resolveAsUser(request)!!
    assertNull(setup.additionalParameters["kc_action"], "Recovery code action before account check")
    assertEquals(
        "CONFIGURE_RECOVERY_AUTHN_CODES",
        setup.getAttribute<String>(ReauthenticationRequestRepository.SETUP_ATTRIBUTE),
        "Recovery setup",
    )
    assertEquals(0, setup.additionalParameters["max_age"], "Stale login max_age")
  }

  @Test
  fun `same-tab authenticator setup uses the saved operation after the account check`() {
    val request = MockHttpServletRequest("GET", "/api/oauth2/authorization/keycloak")
    request.setParameter("operation", "configureTotp")
    val check = resolveAsUser(request)!!
    assertNull(check.additionalParameters["kc_action"], "TOTP action before account check")
    val response = MockHttpServletResponse()
    repository.saveAuthorizationRequest(check, request, response)
    val callback = MockHttpServletRequest("GET", "/api/oauth2/code/keycloak")
    callback.setSession(request.session)
    callback.setParameter("state", check.state!!)
    callback.setParameter("operation", "configurePasskey")
    val saved = repository.removeAuthorizationRequest(callback, response)!!
    ReauthenticationRequestRepository.checkAccount(saved, "user", "user")
    val setup = resolver.resolveSetup(callback)!!
    assertEquals(
        "CONFIGURE_TOTP",
        setup.additionalParameters["kc_action"],
        "Saved TOTP action after account check",
    )
    assertNull(setup.additionalParameters["display"], "Same-tab setup display mode")
    assertEquals(
        ReauthenticationRequestRepository.DEFAULT_RETURN_TO,
        ReauthenticationRequestRepository.getReturnTo(callback),
        "Default destination for same-tab setup",
    )
  }

  private fun resolveAsUser(
      request: MockHttpServletRequest,
      email: String = "user@example.org",
  ): OAuth2AuthorizationRequest? {
    val idToken =
        OidcIdToken(
            "token",
            Instant.EPOCH,
            Instant.EPOCH.plusSeconds(60),
            mapOf("sub" to "user", "email" to email, "auth_time" to Instant.EPOCH),
        )
    val user = DefaultOidcUser(emptyList(), idToken)
    val context = SecurityContextHolder.getContext()
    val previousAuthentication = context.authentication
    try {
      context.authentication = OAuth2AuthenticationToken(user, user.authorities, "keycloak")
      return resolver.resolve(request)
    } finally {
      context.authentication = previousAuthentication
    }
  }

  @ParameterizedTest
  @MethodSource("returnPathTestCases")
  fun `uses the requested return path only when it is valid`(
      returnTo: String?,
      expectedReturnPath: String,
  ) {
    val request = MockHttpServletRequest("GET", "/api/oauth2/authorization/keycloak")
    request.setParameter("reauthenticate", "true")
    returnTo?.let { request.setParameter("returnTo", it) }
    val authorizationRequest = resolver.resolve(request)!!
    val response = MockHttpServletResponse()
    repository.saveAuthorizationRequest(authorizationRequest, request, response)
    val callback = MockHttpServletRequest("GET", "/api/oauth2/code/keycloak")
    callback.setSession(request.session)
    callback.setParameter("state", authorizationRequest.state!!)

    repository.removeAuthorizationRequest(callback, response)

    assertEquals(expectedReturnPath, ReauthenticationRequestRepository.getReturnTo(callback))
  }

  @ParameterizedTest(name = "Test case #{index}: uri={0}, referer={1}, expected={2}")
  @MethodSource("funderLoginTestCases")
  fun `should correctly determine if request is funder login`(
      requestUri: String?,
      referer: String?,
      expected: Boolean,
  ) {
    val request = mockk<HttpServletRequest>()

    every { request.requestURI } returns requestUri
    every { request.getHeader(HttpHeaders.REFERER) } returns referer

    val result = resolver.isRequestFunderLogin(request)

    assertEquals(expected, result)
  }

  @Test
  fun `should handle null request`() {
    assertFalse(resolver.isRequestFunderLogin(null))
  }

  companion object {
    @JvmStatic
    fun returnPathTestCases(): Stream<Arguments> {
      val defaultReturnTo = ReauthenticationRequestRepository.DEFAULT_RETURN_TO

      return Stream.of(
          Arguments.of(null, defaultReturnTo),
          Arguments.of("", defaultReturnTo),
          Arguments.of("settings/security", defaultReturnTo),
          Arguments.of("//evil.com", defaultReturnTo),
          Arguments.of("/\\evil.com", defaultReturnTo),
          Arguments.of("https://evil.com", defaultReturnTo),
          Arguments.of("%2f%2fevil.com", defaultReturnTo),
          Arguments.of("/\tevil.com", defaultReturnTo),
          Arguments.of("/bad\r\npath", defaultReturnTo),
          Arguments.of("/settings?tab=%", defaultReturnTo),
          Arguments.of("/%2fevil.com", "/%2fevil.com"),
          Arguments.of("/%5cevil.com", "/%5cevil.com"),
          Arguments.of("/%09evil.com", "/%09evil.com"),
          Arguments.of("/%00evil.com", "/%00evil.com"),
          Arguments.of("/settings?tab=%0d%0a", "/settings?tab=%0d%0a"),
      )
    }

    @JvmStatic
    fun funderLoginTestCases(): Stream<Arguments> =
        Stream.of(
            Arguments.of("/funder/login", null, true),
            Arguments.of("/funder", "https://example.com/login", true),
            Arguments.of("/login", "https://example.com/funder/page", true),
            Arguments.of("/login", "https://example.com/login", false),
            Arguments.of("/user", "https://example.com/user", false),
        )
  }
}
