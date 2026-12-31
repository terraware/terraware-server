package com.terraformation.backend.admin

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.terraformation.backend.api.RequireGlobalRole
import com.terraformation.backend.api.toResponseEntity
import com.terraformation.backend.db.default_schema.AssetStatus
import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.tables.references.BIRDNET_RESULTS
import com.terraformation.backend.db.default_schema.tables.references.FILES
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATIONS
import com.terraformation.backend.db.default_schema.tables.references.SPLATS
import com.terraformation.backend.file.FileStore
import java.io.InputStream
import java.net.URI
import java.nio.file.NoSuchFileException
import java.time.Instant
import org.jooq.DSLContext
import org.jooq.Record
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.core.io.InputStreamResource
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpRange
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseBody
import org.springframework.web.server.ResponseStatusException
import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.readValue

@ConditionalOnProperty("terraware.splatter.enabled")
@Controller
@RequestMapping("/admin")
@RequireGlobalRole([GlobalRole.SuperAdmin])
@Validated
class AdminBirdNetController(
    private val dslContext: DSLContext,
    private val fileStore: FileStore,
    private val objectMapper: ObjectMapper,
) {
  @GetMapping("/birdnet")
  fun listBirdNetResults(model: Model): String {
    val results =
        selectResults()
            .orderBy(BIRDNET_RESULTS.CREATED_TIME.desc(), BIRDNET_RESULTS.FILE_ID.desc())
            .fetch(::toResultRow)
    model.addAttribute("results", results)
    return "/admin/birdnet"
  }

  @GetMapping("/birdnet/{fileId}")
  fun viewBirdNetResult(@PathVariable fileId: FileId, model: Model): String {
    val result = fetchResult(fileId)
    model.addAttribute("result", result)

    if (result.status == AssetStatus.Ready) {
      try {
        val url = result.resultsStorageUrl ?: throw NoSuchFileException("birdnet.json")
        model.addAttribute(
            "detections",
            fileStore.read(url).use { BirdNetDetections.parse(objectMapper, it) },
        )
      } catch (_: NoSuchFileException) {
        model.addAttribute("loadError", "The BirdNET results file was not found.")
      } catch (_: Exception) {
        model.addAttribute("loadError", "Could not read the BirdNET results file.")
      }
    }

    return "/admin/birdnetResult"
  }

  @GetMapping("/birdnet/{fileId}/json")
  @ResponseBody
  fun downloadBirdNetResult(@PathVariable fileId: FileId): ResponseEntity<InputStreamResource> {
    val url =
        fetchResult(fileId).takeIf { it.canDownload }?.resultsStorageUrl
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)
    val stream =
        try {
          fileStore.read(url)
        } catch (_: NoSuchFileException) {
          throw ResponseStatusException(HttpStatus.NOT_FOUND)
        }

    return stream.toResponseEntity {
      contentType = MediaType.APPLICATION_JSON
      contentDisposition = ContentDisposition.attachment().filename("birdnet.json").build()
    }
  }

  @GetMapping("/birdnet/{fileId}/audio")
  @ResponseBody
  fun readBirdNetAudio(
      @PathVariable fileId: FileId,
      @RequestHeader(HttpHeaders.RANGE, required = false) range: String?,
  ): ResponseEntity<InputStreamResource> {
    val url =
        fetchResult(fileId).takeIf { it.hasAudio }?.audioStorageUrl
            ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)

    try {
      if (range != null) {
        val total = fileStore.size(url)
        val ranges =
            try {
              HttpRange.parseRanges(range)
            } catch (_: IllegalArgumentException) {
              emptyList()
            }
        val satisfiable = ranges.firstOrNull {
          val start = it.getRangeStart(total)
          start < total && start <= it.getRangeEnd(total)
        }
        if (satisfiable == null) {
          return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
              .header(HttpHeaders.ACCEPT_RANGES, "bytes")
              .header(HttpHeaders.CONTENT_RANGE, "bytes */$total")
              .build()
        }
        val start = satisfiable.getRangeStart(total)
        val end = satisfiable.getRangeEnd(total)
        val stream = fileStore.readRange(url, start, end)
        return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
            .header(HttpHeaders.ACCEPT_RANGES, "bytes")
            .header(HttpHeaders.CONTENT_RANGE, "bytes $start-$end/$total")
            .contentType(birdNetAudioType)
            .contentLength(stream.size)
            .body(InputStreamResource(stream))
      }

      return fileStore.read(url).toResponseEntity {
        set(HttpHeaders.ACCEPT_RANGES, "bytes")
        contentType = birdNetAudioType
      }
    } catch (_: NoSuchFileException) {
      throw ResponseStatusException(HttpStatus.NOT_FOUND)
    }
  }

  private fun fetchResult(fileId: FileId): AdminBirdNetResultRow =
      selectResults().where(BIRDNET_RESULTS.FILE_ID.eq(fileId)).fetchOne(::toResultRow)
          ?: throw ResponseStatusException(HttpStatus.NOT_FOUND)

  private fun selectResults() =
      dslContext
          .select(
              BIRDNET_RESULTS.ASSET_STATUS_ID,
              BIRDNET_RESULTS.AUDIO_STORAGE_URL,
              BIRDNET_RESULTS.COMPLETED_TIME,
              BIRDNET_RESULTS.CREATED_TIME,
              BIRDNET_RESULTS.ERROR_MESSAGE,
              BIRDNET_RESULTS.FILE_ID,
              BIRDNET_RESULTS.RESULTS_STORAGE_URL,
              FILES.FILE_NAME,
              ORGANIZATIONS.ID,
              ORGANIZATIONS.NAME,
          )
          .from(BIRDNET_RESULTS)
          .join(FILES)
          .on(BIRDNET_RESULTS.FILE_ID.eq(FILES.ID))
          .leftJoin(SPLATS)
          .on(BIRDNET_RESULTS.FILE_ID.eq(SPLATS.FILE_ID))
          .leftJoin(ORGANIZATIONS)
          .on(SPLATS.ORGANIZATION_ID.eq(ORGANIZATIONS.ID))

  private fun toResultRow(record: Record): AdminBirdNetResultRow {
    val status = record[BIRDNET_RESULTS.ASSET_STATUS_ID]!!
    return AdminBirdNetResultRow(
        audioStorageUrl = record[BIRDNET_RESULTS.AUDIO_STORAGE_URL],
        completedTime = record[BIRDNET_RESULTS.COMPLETED_TIME],
        createdTime = record[BIRDNET_RESULTS.CREATED_TIME]!!,
        errorMessage =
            if (status == AssetStatus.Errored) record[BIRDNET_RESULTS.ERROR_MESSAGE] else null,
        fileId = record[BIRDNET_RESULTS.FILE_ID]!!,
        filename = record[FILES.FILE_NAME],
        organizationId = record[ORGANIZATIONS.ID],
        organizationName = record[ORGANIZATIONS.NAME],
        resultsStorageUrl = record[BIRDNET_RESULTS.RESULTS_STORAGE_URL],
        status = status,
    )
  }

  companion object {
    private val birdNetAudioType = MediaType.parseMediaType("audio/wav")
  }
}

private data class AdminBirdNetResultRow(
    val audioStorageUrl: URI?,
    val completedTime: Instant?,
    val createdTime: Instant,
    val errorMessage: String?,
    val fileId: FileId,
    val filename: String?,
    val organizationId: OrganizationId?,
    val organizationName: String?,
    val resultsStorageUrl: URI?,
    val status: AssetStatus,
) {
  val canDownload: Boolean
    get() = status == AssetStatus.Ready && resultsStorageUrl != null

  val hasAudio: Boolean
    get() = status == AssetStatus.Ready && audioStorageUrl != null
}

internal data class BirdNetDetections(
    val audioDetections: List<BirdNetDetection>,
    val geoDetections: List<BirdNetDetection>?,
) {
  companion object {
    fun parse(objectMapper: ObjectMapper, input: InputStream): BirdNetDetections {
      val raw = objectMapper.readValue<RawBirdNetDetections>(input)
      return BirdNetDetections(
          audioDetections = raw.audioDetections.map { it.toDetection() },
          geoDetections = raw.geoDetections?.map { it.toDetection() },
      )
    }
  }
}

internal data class BirdNetDetection(
    val commonName: String?,
    val confidence: Double?,
    val endTime: Double?,
    val scientificName: String?,
    val startTime: Double?,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class RawBirdNetDetections(
    val audioDetections: List<RawBirdNetDetection>,
    val geoDetections: List<RawBirdNetDetection>? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class RawBirdNetDetection(
    val commonName: String? = null,
    val confidence: String? = null,
    val endTime: String? = null,
    val scientificName: String? = null,
    val startTime: String? = null,
) {
  fun toDetection() =
      BirdNetDetection(
          commonName = commonName,
          confidence = confidence?.toDoubleOrNull()?.takeIf { it in 0.0..1.0 },
          endTime = endTime?.toSeconds(),
          scientificName = scientificName,
          startTime = startTime?.toSeconds(),
      )
}

private val birdNetClockTime = Regex("""(\d+):([0-5]\d):([0-5]\d(?:\.\d+)?)""")

private fun String.toSeconds(): Double? {
  val value = trim()
  val clockTime = birdNetClockTime.matchEntire(value)
  val seconds =
      if (clockTime == null) {
        value.toDoubleOrNull()
      } else {
        val (hours, minutes, seconds) = clockTime.destructured
        hours.toDouble() * 3600 + minutes.toDouble() * 60 + seconds.toDouble()
      }
  return seconds?.takeIf { it.isFinite() && it >= 0 }
}
