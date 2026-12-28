package com.terraformation.backend.seedbank.api

import com.terraformation.backend.api.SeedBankAppEndpoint
import com.terraformation.backend.api.SuccessResponsePayload
import com.terraformation.backend.db.default_schema.FacilityId
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.seedbank.db.SeedBankDashboardStore
import com.terraformation.backend.seedbank.model.SeedBankDashboardScope
import com.terraformation.backend.seedbank.model.SeedBankDashboardSummary
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/seedbank/dashboard")
@SeedBankAppEndpoint
class SeedBankDashboardController(private val store: SeedBankDashboardStore) {
  @GetMapping("/summary")
  @Operation(summary = "Get scoped seed bank dashboard totals and counts.")
  fun getSeedBankDashboardSummary(
      @RequestParam organizationId: OrganizationId,
      @RequestParam facilityId: FacilityId?,
      @RequestParam projectId: ProjectId?,
      @RequestParam(defaultValue = "false")
      @Schema(description = "Only include accessions with no project. Omit projectId when true.")
      noProject: Boolean,
  ): SeedBankDashboardSummaryResponsePayload {
    val scope = SeedBankDashboardScope(organizationId, facilityId, projectId, noProject)
    return SeedBankDashboardSummaryResponsePayload(store.fetchSummary(scope))
  }

  @GetMapping("/stalledPreview")
  @Operation(summary = "Get scoped days-in-stage counts for previewing stalled limits.")
  fun getSeedBankStalledPreview(
      @RequestParam organizationId: OrganizationId,
      @RequestParam facilityId: FacilityId?,
      @RequestParam projectId: ProjectId?,
      @RequestParam(defaultValue = "false")
      @Schema(description = "Only include accessions with no project. Omit projectId when true.")
      noProject: Boolean,
  ): SeedBankStalledPreviewResponsePayload {
    val scope = SeedBankDashboardScope(organizationId, facilityId, projectId, noProject)
    return SeedBankStalledPreviewResponsePayload(store.fetchStalledPreview(scope))
  }
}

data class SeedBankStalledPreviewResponsePayload(
    @Schema(
        description = "Counts by stage and days in stage. Omits days 0–1; 366 means 366 or more."
    )
    val countsByStageAndDays: Map<AccessionState, Map<Int, Int>>,
) : SuccessResponsePayload

data class SeedBankDashboardSummaryResponsePayload(
    val accessionsByState: Map<AccessionState, Int>,
    val activeAccessions: Int,
    val hasUncountedAccessions: Boolean,
    val needsAttention: SeedBankNeedsAttentionPayload,
    val seedsRemaining: Long,
    val seedsSentToNursery: Long,
    val species: Int,
) : SuccessResponsePayload {
  constructor(
      summary: SeedBankDashboardSummary
  ) : this(
      accessionsByState = summary.accessionsByState,
      activeAccessions = summary.activeAccessions,
      hasUncountedAccessions = summary.uncounted > 0,
      needsAttention =
          SeedBankNeedsAttentionPayload(
              aging = summary.aging,
              missingSpecies = summary.missingSpecies,
              stalled = summary.stalled,
              uncounted = summary.uncounted,
          ),
      seedsRemaining = summary.seedsRemaining,
      seedsSentToNursery = summary.seedsSentToNursery,
      species = summary.species,
  )
}

data class SeedBankNeedsAttentionPayload(
    val aging: Int,
    val missingSpecies: Int,
    val stalled: Int,
    val uncounted: Int,
)
