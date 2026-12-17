package com.terraformation.backend.auth

import com.terraformation.backend.api.ControllerIntegrationTest
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.get
import org.springframework.web.util.UriComponentsBuilder

@TestPropertySource(
    properties =
        [
            "spring.security.oauth2.client.registration.keycloak.authorization-grant-type=authorization_code",
            "spring.security.oauth2.client.registration.keycloak.redirect-uri={baseUrl}/api/oauth2/code/{registrationId}",
            "spring.security.oauth2.client.provider.keycloak.jwk-set-uri=http://dummy/jwks",
        ]
)
class ReauthenticationIntegrationTest : ControllerIntegrationTest() {
  @Test
  fun `canceling overlapping reauthentications honors each popup channel and same-tab return path`() {
    val browser = MockHttpSession()
    val first = UUID.randomUUID().toString()
    val second = UUID.randomUUID().toString()
    val firstState = startLogin(browser, first)
    val sameTabState = startLogin(browser, null)
    val secondState = startLogin(browser, second)

    cancelLogin(browser, firstState, first)
    cancelLogin(browser, sameTabState, null)
    cancelLogin(browser, secondState, second)
  }

  private fun startLogin(browser: MockHttpSession, channel: String?): String {
    val login =
        mockMvc
            .get("/api/oauth2/authorization/keycloak") {
              session = browser
              param("reauthenticate", "true")
              param("returnTo", "/myaccount/security?tab=account")
              if (channel != null) {
                param("popup", channel)
              }
            }
            .andReturn()
    val redirect = login.response.redirectedUrl!!
    val params = UriComponentsBuilder.fromUriString(redirect).build().queryParams
    if (channel != null) {
      assertEquals("popup", params.getFirst("display"), "Keycloak display hint")
      assertFalse(redirect.contains(channel), "Channel sent to Keycloak")
    }
    return URLDecoder.decode(params.getFirst("state")!!, UTF_8)
  }

  private fun cancelLogin(browser: MockHttpSession, state: String, channel: String?) {
    val result =
        mockMvc
            .get("/api/oauth2/code/keycloak") {
              session = browser
              param("state", state)
              param("error", "access_denied")
              param("popup", "unrelated")
            }
            .andReturn()

    if (channel == null) {
      assertEquals(
          "/myaccount/security?tab=account",
          result.response.redirectedUrl,
          "Same-tab return",
      )
      return
    }

    assertEquals(200, result.response.status, "Popup response")
    val page = result.response.contentAsString
    assertTrue(page.contains(channel), "Channel from saved request")
    assertFalse(page.contains("unrelated"), "Channel from callback")
    assertFalse(page.contains("access_denied"), "OAuth error on completion page")
  }
}
