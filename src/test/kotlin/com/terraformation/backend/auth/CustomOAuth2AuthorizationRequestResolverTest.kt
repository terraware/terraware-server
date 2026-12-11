package com.terraformation.backend.auth

import io.mockk.every
import io.mockk.mockk
import jakarta.servlet.http.HttpServletRequest
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.stream.Stream
import org.apache.http.HttpHeaders
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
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
  private val resolver =
      CustomOAuth2AuthorizationRequestResolver(
          InMemoryClientRegistrationRepository(client),
          "/api/oauth2/authorization",
      )

  @Test
  fun `only a matching callback for a forced login is marked as reauthentication`() {
    val request = MockHttpServletRequest("GET", "/api/oauth2/authorization/keycloak")
    request.setParameter("returnTo", "/settings/security?tab=passkeys&filter=a%2Bb#details")

    val email = "user+security@example.com"
    val idToken =
        OidcIdToken(
            "token",
            Instant.EPOCH,
            Instant.EPOCH.plusSeconds(60),
            mapOf("sub" to "user", "email" to email),
        )
    val user = DefaultOidcUser(emptyList(), idToken)
    val context = SecurityContextHolder.getContext()
    val previousAuthentication = context.authentication
    context.authentication = OAuth2AuthenticationToken(user, user.authorities, "keycloak")

    val normal = resolver.resolve(request)!!
    assertNull(normal.additionalParameters["max_age"], "Normal login max_age")
    assertNull(normal.additionalParameters["login_hint"], "Normal login hint")

    request.setParameter("reauthenticate", "true")
    val forced = resolver.resolve(request)!!
    assertEquals(0, forced.additionalParameters["max_age"], "Forced login max_age")
    assertEquals(email, forced.additionalParameters["login_hint"], "Forced login hint")

    context.authentication = previousAuthentication

    val hintParam =
        UriComponentsBuilder.fromUriString(forced.authorizationRequestUri)
            .build()
            .queryParams
            .getFirst("login_hint")
    assertEquals(email, hintParam?.let { URLDecoder.decode(it, UTF_8) }, "Redirect login hint")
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
    val repository = ReauthenticationRequestRepository()
    repository.saveAuthorizationRequest(authorizationRequest, request, response)
    val callback = MockHttpServletRequest("GET", "/api/oauth2/code/keycloak")
    callback.setSession(request.session)
    callback.setParameter("state", checkNotNull(authorizationRequest.state))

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
