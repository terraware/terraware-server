package com.terraformation.backend.seedbank.api

import com.fasterxml.jackson.annotation.JsonInclude
import com.terraformation.backend.api.ApiResponse200
import com.terraformation.backend.api.ApiResponse404
import com.terraformation.backend.api.SeedBankAppEndpoint
import com.terraformation.backend.api.SuccessResponsePayload
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.seedbank.db.AccessionStore
import com.terraformation.backend.seedbank.model.SpeciesStateTimeModel
import com.terraformation.backend.seedbank.model.SpeciesSummary
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@SeedBankAppEndpoint
@RequestMapping("/api/v1/seedbank/species")
@RestController
class SpeciesController(private val accessionStore: AccessionStore) {
  @GetMapping("/{speciesId}/summary")
  @Operation(
      operationId = "getSeedBankSpeciesSummary",
      summary = "Gets a summary of accession time in each state across all seed banks.",
  )
  @ApiResponse200
  @ApiResponse404(description = "The specified species doesn't exist or isn't accessible.")
  fun getSpeciesSummary(
      @PathVariable speciesId: SpeciesId
  ): GetSeedBankSpeciesSummaryResponsePayload {
    val summary = accessionStore.getSpeciesSummary(speciesId)
    return GetSeedBankSpeciesSummaryResponsePayload(SeedBankSpeciesSummaryPayload(summary))
  }
}

data class SeedBankSpeciesSummaryPayload(
    val speciesId: SpeciesId,
    val timeInState: SpeciesTimeInStatePayload,
) {
  constructor(
      summary: SpeciesSummary
  ) : this(
      speciesId = summary.speciesId,
      timeInState = SpeciesTimeInStatePayload(summary.timeInState),
  )
}

data class SpeciesTimeInStatePayload(
    val awaitingCheckIn: SpeciesStateTimePayload,
    val awaitingProcessing: SpeciesStateTimePayload,
    val processing: SpeciesStateTimePayload,
    val drying: SpeciesStateTimePayload,
    val inStorage: SpeciesStateTimePayload,
) {
  constructor(
      stats: Map<AccessionState, SpeciesStateTimeModel>
  ) : this(
      awaitingCheckIn = SpeciesStateTimePayload(stats.getValue(AccessionState.AwaitingCheckIn)),
      awaitingProcessing =
          SpeciesStateTimePayload(stats.getValue(AccessionState.AwaitingProcessing)),
      processing = SpeciesStateTimePayload(stats.getValue(AccessionState.Processing)),
      drying = SpeciesStateTimePayload(stats.getValue(AccessionState.Drying)),
      inStorage = SpeciesStateTimePayload(stats.getValue(AccessionState.InStorage)),
  )
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class SpeciesStateTimePayload(
    @Schema(description = "Number of accessions with known time that moved past this state.") //
    val accessionCount: Int,
    @Schema(
        description = "Median days in this state. Omitted when fewer than 3 accessions contribute."
    )
    val medianDays: Int?,
    @Schema(
        description =
            "75th percentile of days in this state. Omitted when fewer than 5 accessions " +
                "contribute."
    )
    val typicalMaxDays: Int?,
    @Schema(
        description =
            "25th percentile of days in this state. Omitted when fewer than 5 accessions " +
                "contribute."
    )
    val typicalMinDays: Int?,
) {
  constructor(
      model: SpeciesStateTimeModel
  ) : this(
      accessionCount = model.accessionCount,
      medianDays = model.medianDays,
      typicalMaxDays = model.typicalMaxDays,
      typicalMinDays = model.typicalMinDays,
  )
}

data class GetSeedBankSpeciesSummaryResponsePayload(val summary: SeedBankSpeciesSummaryPayload) :
    SuccessResponsePayload
