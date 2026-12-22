package com.terraformation.backend.seedbank.api

import com.terraformation.backend.api.ApiResponse200
import com.terraformation.backend.api.ApiResponse400
import com.terraformation.backend.api.ApiResponse403
import com.terraformation.backend.api.ApiResponse404
import com.terraformation.backend.api.SeedBankAppEndpoint
import com.terraformation.backend.api.SimpleSuccessResponsePayload
import com.terraformation.backend.api.SuccessResponsePayload
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.seedbank.db.AccessionStalledLimitStore
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize

@SeedBankAppEndpoint
@RequestMapping("/api/v1/seedbank/stalledLimits")
@RestController
class AccessionStalledLimitsController(private val store: AccessionStalledLimitStore) {
  @GetMapping
  @Operation(summary = "Gets an organization's effective accession stalled limits in days.")
  @ApiResponse200
  @ApiResponse404(description = "The organization doesn't exist or isn't accessible.")
  fun getAccessionStalledLimits(
      @RequestParam organizationId: OrganizationId
  ): GetAccessionStalledLimitsResponsePayload =
      GetAccessionStalledLimitsResponsePayload(store.fetch(organizationId))

  @PutMapping
  @Operation(summary = "Replaces an organization's accession stalled limit overrides.")
  @ApiResponse200
  @ApiResponse400
  @ApiResponse403
  @ApiResponse404(description = "The organization doesn't exist or isn't accessible.")
  fun updateAccessionStalledLimits(
      @RequestParam organizationId: OrganizationId,
      @RequestBody payload: UpdateAccessionStalledLimitsRequestPayload,
  ): SimpleSuccessResponsePayload {
    store.replace(organizationId, payload.toOverrides())
    return SimpleSuccessResponsePayload()
  }
}

data class GetAccessionStalledLimitsResponsePayload(
    val awaitingCheckInDays: Int,
    val awaitingProcessingDays: Int,
    val dryingDays: Int,
    val processingDays: Int,
) : SuccessResponsePayload {
  constructor(
      limits: Map<AccessionState, Int>
  ) : this(
      awaitingCheckInDays = limits.getValue(AccessionState.AwaitingCheckIn),
      awaitingProcessingDays = limits.getValue(AccessionState.AwaitingProcessing),
      dryingDays = limits.getValue(AccessionState.Drying),
      processingDays = limits.getValue(AccessionState.Processing),
  )
}

@Schema(description = "Stage limits in days. Omitted or null limits reset to their defaults.")
data class UpdateAccessionStalledLimitsRequestPayload(
    @Schema(minimum = "1", maximum = "365")
    @JsonDeserialize(using = StalledLimitDaysDeserializer::class)
    val awaitingCheckInDays: Int? = null,
    @Schema(minimum = "1", maximum = "365")
    @JsonDeserialize(using = StalledLimitDaysDeserializer::class)
    val awaitingProcessingDays: Int? = null,
    @Schema(minimum = "1", maximum = "365")
    @JsonDeserialize(using = StalledLimitDaysDeserializer::class)
    val dryingDays: Int? = null,
    @Schema(minimum = "1", maximum = "365")
    @JsonDeserialize(using = StalledLimitDaysDeserializer::class)
    val processingDays: Int? = null,
) {
  fun toOverrides(): Map<AccessionState, Int> =
      listOfNotNull(
              awaitingCheckInDays?.let { AccessionState.AwaitingCheckIn to it },
              awaitingProcessingDays?.let { AccessionState.AwaitingProcessing to it },
              dryingDays?.let { AccessionState.Drying to it },
              processingDays?.let { AccessionState.Processing to it },
          )
          .toMap()
}

class StalledLimitDaysDeserializer : ValueDeserializer<Int>() {
  override fun deserialize(parser: JsonParser, ctxt: DeserializationContext): Int {
    if (!parser.isExpectedNumberIntToken) {
      return ctxt.reportInputMismatch(this, "A stalled limit must be a whole number of days")
    }
    return parser.intValue
  }
}
