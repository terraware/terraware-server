package com.terraformation.backend.admin

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tools.jackson.module.kotlin.jacksonObjectMapper

class AdminBirdNetControllerTest {
  private val objectMapper = jacksonObjectMapper()

  @Test
  fun `reads clock timestamps and numeric seconds with confidence scores`() {
    val json =
        """
          {
            "audioDetections": [
              {
                "commonName": "American Crow", "scientificName": "Corvus brachyrhynchos",
                "startTime": "01:02:03.25", "endTime": "3726.25", "confidence": "0.85"
              }
            ],
            "geoDetections": [{"scientificName": "Corvus brachyrhynchos", "confidence": "0.42"}]
          }
        """

    val results = BirdNetDetections.parse(objectMapper, json.byteInputStream())

    assertEquals(
        BirdNetDetections(
            audioDetections =
                listOf(
                    BirdNetDetection(
                        "American Crow",
                        0.85,
                        3726.25,
                        "Corvus brachyrhynchos",
                        3723.25,
                    )
                ),
            geoDetections =
                listOf(BirdNetDetection(null, 0.42, null, "Corvus brachyrhynchos", null)),
        ),
        results,
    )
  }

  @Test
  fun `reads empty audio results with no geo detections`() {
    val results =
        BirdNetDetections.parse(objectMapper, """{"audioDetections":[]}""".byteInputStream())

    assertEquals(BirdNetDetections(emptyList(), null), results)
  }

  @Test
  fun `keeps detections with malformed or blank numeric fields`() {
    val json =
        """
          {
            "audioDetections": [
              {"commonName": "American Crow", "startTime": "00:no:12", "endTime": " ", "confidence": "NaN"}
            ]
          }
        """

    val results = BirdNetDetections.parse(objectMapper, json.byteInputStream())

    assertEquals(
        BirdNetDetections(listOf(BirdNetDetection("American Crow", null, null, null, null)), null),
        results,
    )
  }
}
