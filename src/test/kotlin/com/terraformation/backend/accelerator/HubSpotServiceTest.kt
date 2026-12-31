package com.terraformation.backend.accelerator

import com.terraformation.backend.config.TerrawareServerConfig
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.accelerator.tables.records.HubspotTokenRecord
import com.terraformation.backend.dummyTerrawareServerConfig
import com.terraformation.backend.util.HttpClientConfig
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.headersOf
import org.junit.jupiter.api.Test
import tools.jackson.module.kotlin.jacksonObjectMapper

internal class HubSpotServiceTest : DatabaseTest() {
  @Test
  fun `reauthorizing replaces the single stored refresh token`() {
    val defaults = dummyTerrawareServerConfig()
    val config =
        TerrawareServerConfig(
            hubSpot =
                TerrawareServerConfig.HubSpotConfig(
                    clientId = "test",
                    clientSecret = "test",
                    enabled = true,
                ),
            keycloak = defaults.keycloak,
            webAppUrl = defaults.webAppUrl,
        )
    val tokens = listOf("first", "second").iterator()
    val engine = MockEngine {
      respond(
          content =
              """{"access_token":"access","refresh_token":"${tokens.next()}","expires_in":60}""",
          headers = headersOf("Content-Type", "application/json"),
      )
    }

    HttpClientConfig().httpClient(engine, jacksonObjectMapper()).use { client ->
      val service = HubSpotService(clock, config, countriesDao, dslContext, client)

      service.populateRefreshToken("first-code")
      assertTableEquals(HubspotTokenRecord(refreshToken = "first"))

      service.populateRefreshToken("second-code")
      assertTableEquals(HubspotTokenRecord(refreshToken = "second"))
    }
  }
}
