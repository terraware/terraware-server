package com.terraformation.backend.splat.api

import com.terraformation.backend.api.ApiResponse200
import com.terraformation.backend.api.ApiResponse202
import com.terraformation.backend.api.ApiResponse404
import com.terraformation.backend.api.ApiResponse422
import com.terraformation.backend.api.CustomerEndpoint
import com.terraformation.backend.api.ErrorDetails
import com.terraformation.backend.api.SimpleErrorResponsePayload
import com.terraformation.backend.api.SimpleSuccessResponsePayload
import com.terraformation.backend.api.addImmutableCacheControlHeaders
import com.terraformation.backend.api.toResponseEntity
import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.splat.SplatGenerationFailedException
import com.terraformation.backend.splat.SplatNotReadyException
import com.terraformation.backend.splat.SplatService
import com.terraformation.backend.tracking.api.SetSplatNeedsAttentionRequestPayload
import io.swagger.v3.oas.annotations.Operation
import jakarta.ws.rs.ServiceUnavailableException
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RequestMapping("/api/v1/splats")
@RestController
@CustomerEndpoint
class SplatsController(
    private val splatServiceDependency: SplatService?,
) {
  private val splatService: SplatService
    get() =
        splatServiceDependency
            ?: throw ServiceUnavailableException("Splatter service is not enabled")

  @ApiResponse200
  @ApiResponse202("The video is still being processed and the model is not ready yet.")
  @ApiResponse404("The media file does not exist or has no splat.")
  @ApiResponse422("The system was unable to generate a splat from the requested file.")
  @GetMapping("/{fileId}")
  @Operation(summary = "Downloads a 3D Gaussian splat model.")
  fun getSplatFile(@PathVariable fileId: FileId): ResponseEntity<*> {
    return try {
      splatService.readSplat(fileId).toResponseEntity(addHeaders = addImmutableCacheControlHeaders)
    } catch (_: SplatGenerationFailedException) {
      ResponseEntity.unprocessableContent()
          .body(SimpleErrorResponsePayload(ErrorDetails("Splat generation failed.")))
    } catch (_: SplatNotReadyException) {
      ResponseEntity.accepted()
          .body(SimpleErrorResponsePayload(ErrorDetails("Splat is not ready yet.")))
    }
  }

  @ApiResponse200
  @ApiResponse404("The media file does not exist.")
  @PostMapping
  @Operation(
      summary = "Initiates splat generation from a video.",
      description = "If the video was already being processed, returns a success response.",
  )
  fun generateSplat(
      @RequestBody payload: GenerateSplatRequestPayload
  ): SimpleSuccessResponsePayload {
    splatService.generateSplat(payload.fileId)
    return SimpleSuccessResponsePayload()
  }

  @ApiResponse200
  @ApiResponse404("The media file does not exist or has no splat.")
  @DeleteMapping("/{fileId}")
  @Operation(summary = "Deletes a 3D Gaussian splat model.")
  fun deleteSplat(@PathVariable fileId: FileId): SimpleSuccessResponsePayload {
    splatService.deleteSplat(fileId)
    return SimpleSuccessResponsePayload()
  }

  @ApiResponse200
  @ApiResponse404("The media file does not exist or has no splat.")
  @GetMapping("/{fileId}/info")
  @Operation(summary = "Gets splat info and annotations.")
  fun getSplatInfo(@PathVariable fileId: FileId): GetObservationSplatInfoResponsePayload {
    return GetObservationSplatInfoResponsePayload(splatService.getSplatInfo(fileId))
  }

  @ApiResponse200
  @ApiResponse404("The media file does not exist or has no splat.")
  @PostMapping("/{fileId}/annotations")
  @Operation(
      summary = "Sets annotations for a splat model.",
      description =
          "Updates existing annotations that have IDs, deletes annotations not in the list, and creates new annotations without IDs.",
  )
  fun setSplatAnnotations(
      @PathVariable fileId: FileId,
      @RequestBody payload: SetSplatAnnotationsRequestPayload,
  ): SimpleSuccessResponsePayload {
    val annotations = payload.annotations.map { it.toModel(fileId) }
    splatService.setSplatAnnotations(fileId, annotations)
    return SimpleSuccessResponsePayload()
  }

  @ApiResponse200
  @ApiResponse404("The media file does not exist or has no splat.")
  @PutMapping("/{fileId}/needsAttention")
  @Operation(summary = "Flags a splat as needing administrator attention.")
  fun setSplatNeedsAttention(
      @PathVariable fileId: FileId,
      @RequestBody payload: SetSplatNeedsAttentionRequestPayload,
  ): SimpleSuccessResponsePayload {
    splatService.setSplatNeedsAttention(fileId, payload.needsAttention)
    return SimpleSuccessResponsePayload()
  }
}
