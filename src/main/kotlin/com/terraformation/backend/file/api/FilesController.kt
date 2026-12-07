package com.terraformation.backend.file.api

import com.terraformation.backend.api.ApiResponse200
import com.terraformation.backend.api.InternalEndpoint
import com.terraformation.backend.api.SimpleSuccessResponsePayload
import com.terraformation.backend.api.SuccessResponsePayload
import com.terraformation.backend.api.toResponseEntity
import com.terraformation.backend.db.default_schema.FileBatchId
import com.terraformation.backend.db.default_schema.FileBatchType
import com.terraformation.backend.file.FileService
import io.swagger.v3.oas.annotations.Operation
import jakarta.validation.Valid
import jakarta.validation.constraints.Size
import org.springframework.core.io.InputStreamResource
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@InternalEndpoint
@RequestMapping("/api/v1/files")
@RestController
class FilesController(
    private val fileService: FileService,
) {
  @ApiResponse200
  @Operation(
      summary = "Creates a new file batch.",
      description =
          "A file batch groups together files that are uploaded as part of the same operation.",
  )
  @PostMapping("/batches")
  fun createFileBatch(
      @RequestBody payload: CreateFileBatchRequestPayload,
  ): CreateFileBatchResponsePayload {
    val fileBatchId = fileService.createFileBatch(payload.type)
    return CreateFileBatchResponsePayload(fileBatchId)
  }

  @ApiResponse200
  @Operation(
      summary = "Marks a file batch as finished uploading.",
      description =
          "Indicates that all the files in the batch have been uploaded and the batch is ready to " +
              "be processed.",
  )
  @PostMapping("/batches/{fileBatchId}/finish")
  fun finishUploadingFileBatch(
      @PathVariable fileBatchId: FileBatchId,
  ): SimpleSuccessResponsePayload {
    fileService.finishUploadingFileBatch(fileBatchId)
    return SimpleSuccessResponsePayload()
  }

  // If you change this path, update the path in MuxService too.
  @GetMapping("/tokens/{token}", produces = [MediaType.ALL_VALUE])
  @Operation(
      summary = "Gets the contents of the file associated with a file access token.",
      description =
          "This endpoint does not require authentication; it's intended to offer temporary file " +
              "access for third-party services such as video transcoding.",
  )
  @Valid
  fun getFileForToken(
      @PathVariable @Size(min = 8) token: String,
  ): ResponseEntity<InputStreamResource> {
    return fileService.readFileForToken(token).toResponseEntity()
  }
}

data class CreateFileBatchRequestPayload(val type: FileBatchType)

data class CreateFileBatchResponsePayload(val id: FileBatchId) : SuccessResponsePayload
