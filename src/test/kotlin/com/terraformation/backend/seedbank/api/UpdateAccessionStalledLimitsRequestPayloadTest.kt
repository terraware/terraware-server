package com.terraformation.backend.seedbank.api

import com.terraformation.backend.db.seedbank.AccessionState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import tools.jackson.databind.exc.MismatchedInputException
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue

class UpdateAccessionStalledLimitsRequestPayloadTest {
  private val objectMapper = jacksonObjectMapper()

  @Test
  fun `maps only supplied day limits to stages`() {
    val payload =
        objectMapper.readValue<UpdateAccessionStalledLimitsRequestPayload>(
            """{"awaitingCheckInDays":5,"awaitingProcessingDays":null,"dryingDays":92}"""
        )

    assertEquals(
        mapOf(AccessionState.AwaitingCheckIn to 5, AccessionState.Drying to 92),
        payload.toOverrides(),
    )
  }

  @ParameterizedTest
  @ValueSource(strings = ["1.5", "\"1\""])
  fun `rejects day limits that are not JSON integers`(value: String) {
    assertThrows<MismatchedInputException> {
      objectMapper.readValue<UpdateAccessionStalledLimitsRequestPayload>(
          """{"processingDays":$value}"""
      )
    }
  }
}
