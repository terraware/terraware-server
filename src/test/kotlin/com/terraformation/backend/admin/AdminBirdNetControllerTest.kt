package com.terraformation.backend.admin

import com.terraformation.backend.api.ControllerIntegrationTest
import com.terraformation.backend.db.default_schema.AssetStatus
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.file.FileStore
import com.terraformation.backend.splat.SplatService
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.get
import tools.jackson.module.kotlin.jacksonObjectMapper

@TestPropertySource(
    properties =
        [
            "terraware.splatter.enabled=true",
            "terraware.splatter.request-queue-url=https://example.com/request",
            "terraware.splatter.response-queue-url=https://example.com/response",
        ]
)
class AdminBirdNetControllerTest : ControllerIntegrationTest() {
  @MockitoBean private lateinit var splatService: SplatService
  @Autowired private lateinit var fileStore: FileStore

  private val objectMapper = jacksonObjectMapper()
  private val audioUrl = URI("file:///birdnet.wav")

  @BeforeEach
  fun setUp() {
    insertUserGlobalRole(role = GlobalRole.SuperAdmin)
  }

  @ParameterizedTest
  @CsvSource(
      "200, , , abcdef",
      "206, bytes=2-3, bytes 2-3/6, cd",
      "206, bytes=-2, bytes 4-5/6, ef",
      "416, bytes=6-, bytes */6, ''",
  )
  fun `serves full audio and satisfiable ranges`(
      expectedStatus: Int,
      range: String?,
      contentRange: String?,
      body: String,
  ) {
    insertFile()
    insertBirdnetResult(audioStorageUrl = audioUrl)
    fileStore.write(audioUrl, "abcdef".byteInputStream())

    mockMvc
        .get("/admin/birdnet/${inserted.fileId}/audio") {
          if (range != null) {
            header("Range", range)
          }
        }
        .andExpect {
          status { isEqualTo(expectedStatus) }
          header {
            string("Accept-Ranges", "bytes")
            if (contentRange != null) {
              string("Content-Range", contentRange)
            } else {
              doesNotExist("Content-Range")
            }
          }
          content {
            if (expectedStatus != 416) {
              contentType("audio/wav")
            }
            string(body)
          }
          if (expectedStatus != 416) {
            header { string("Content-Length", body.length.toString()) }
          }
        }
  }

  @ParameterizedTest
  @CsvSource("Preparing, true", "Ready, false", "Ready, true")
  fun `returns not found when audio cannot be served`(assetStatus: AssetStatus, hasUrl: Boolean) {
    insertFile()
    insertBirdnetResult(assetStatus = assetStatus, audioStorageUrl = audioUrl.takeIf { hasUrl })
    if (assetStatus != AssetStatus.Ready) {
      fileStore.write(audioUrl, "abcdef".byteInputStream())
    }

    mockMvc.get("/admin/birdnet/${inserted.fileId}/audio").andExpect { status { isNotFound() } }
  }

  @Test
  fun `denies audio access without the super-admin role`() {
    val regularUserId = insertUser()
    switchToUser(regularUserId)

    mockMvc.get("/admin/birdnet/1/audio").andExpect { status { isForbidden() } }
  }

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
