package com.terraformation.backend.seedbank.api

import com.fasterxml.jackson.annotation.JsonProperty
import com.terraformation.backend.api.SeedBankAppEndpoint
import com.terraformation.backend.api.SuccessResponsePayload
import com.terraformation.backend.db.default_schema.FacilityId
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.seedbank.AccessionId
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.WithdrawalPurpose
import com.terraformation.backend.seedbank.db.SeedBankDashboardStore
import com.terraformation.backend.seedbank.model.CollectionAgeBand
import com.terraformation.backend.seedbank.model.SeedBankCollectionPoint
import com.terraformation.backend.seedbank.model.SeedBankDashboardActivityMonth
import com.terraformation.backend.seedbank.model.SeedBankDashboardCollectionSites
import com.terraformation.backend.seedbank.model.SeedBankDashboardScope
import com.terraformation.backend.seedbank.model.SeedBankDashboardSummary
import com.terraformation.backend.seedbank.model.SeedBankDashboardViability
import com.terraformation.backend.seedbank.model.SpeciesInventoryEntry
import com.terraformation.backend.seedbank.model.SpeciesInventoryOrder
import com.terraformation.backend.seedbank.model.SpeciesViability
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import java.math.BigDecimal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/seedbank/dashboard")
@SeedBankAppEndpoint
class SeedBankDashboardController(private val store: SeedBankDashboardStore) {
  @GetMapping("/activity")
  @Operation(summary = "Get monthly seed bank collections and withdrawals.")
  fun getSeedBankDashboardActivity(
      @RequestParam organizationId: OrganizationId,
      @RequestParam facilityId: FacilityId?,
      @RequestParam projectId: ProjectId?,
      @RequestParam(defaultValue = "false")
      @Schema(description = "Only include accessions with no project. Omit projectId when true.")
      noProject: Boolean,
  ): SeedBankDashboardActivityResponsePayload {
    val scope = SeedBankDashboardScope(organizationId, facilityId, projectId, noProject)
    return SeedBankDashboardActivityResponsePayload(
        months = store.fetchActivity(scope).map(::SeedBankDashboardActivityMonthPayload)
    )
  }

  @GetMapping("/collectionSites")
  @Operation(summary = "Get collection points and accession coordinate coverage.")
  fun getSeedBankDashboardCollectionSites(
      @RequestParam organizationId: OrganizationId,
      @RequestParam facilityId: FacilityId?,
      @RequestParam projectId: ProjectId?,
      @RequestParam(defaultValue = "false")
      @Schema(description = "Only include accessions with no project. Omit projectId when true.")
      noProject: Boolean,
  ): SeedBankDashboardCollectionSitesResponsePayload {
    val scope = SeedBankDashboardScope(organizationId, facilityId, projectId, noProject)
    return SeedBankDashboardCollectionSitesResponsePayload(store.fetchCollectionSites(scope))
  }

  @GetMapping("/speciesInventory")
  @Operation(summary = "Rank seed bank species by seeds remaining, split by collection age.")
  fun getSeedBankSpeciesInventory(
      @RequestParam organizationId: OrganizationId,
      @RequestParam facilityId: FacilityId?,
      @RequestParam projectId: ProjectId?,
      @RequestParam(defaultValue = "false")
      @Schema(description = "Only include accessions with no project. Omit projectId when true.")
      noProject: Boolean,
      @RequestParam(defaultValue = "most") order: SpeciesInventoryOrder,
      @RequestParam(defaultValue = "5") @Valid @Min(1) @Max(5) limit: Int,
  ): SeedBankSpeciesInventoryResponsePayload {
    val scope = SeedBankDashboardScope(organizationId, facilityId, projectId, noProject)
    val inventory = store.fetchSpeciesInventory(scope, order, limit)
    return SeedBankSpeciesInventoryResponsePayload(
        species = inventory.species.map(::SpeciesInventoryEntryPayload),
        totalSpecies = inventory.totalSpecies,
    )
  }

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

  @GetMapping("/viability")
  @Operation(summary = "Get recent viability for tested accessions in storage.")
  fun getSeedBankDashboardViability(
      @RequestParam organizationId: OrganizationId,
      @RequestParam facilityId: FacilityId?,
      @RequestParam projectId: ProjectId?,
      @RequestParam(defaultValue = "false")
      @Schema(description = "Only include accessions with no project. Omit projectId when true.")
      noProject: Boolean,
  ): SeedBankDashboardViabilityResponsePayload {
    val scope = SeedBankDashboardScope(organizationId, facilityId, projectId, noProject)
    return SeedBankDashboardViabilityResponsePayload(store.fetchViability(scope))
  }
}

data class SeedBankDashboardCollectionSitesResponsePayload(
    val accessionsWithCoordinates: Int,
    val hasData: Boolean,
    val points: List<SeedBankCollectionPointPayload>,
    val totalAccessions: Int,
) : SuccessResponsePayload {
  constructor(
      sites: SeedBankDashboardCollectionSites
  ) : this(
      accessionsWithCoordinates = sites.accessionsWithCoordinates,
      hasData = sites.accessionsWithCoordinates > 0,
      points = sites.points.map(::SeedBankCollectionPointPayload),
      totalAccessions = sites.totalAccessions,
  )
}

data class SeedBankCollectionPointPayload(
    val accessionId: AccessionId,
    val latitude: BigDecimal,
    val longitude: BigDecimal,
) {
  constructor(
      point: SeedBankCollectionPoint
  ) : this(
      accessionId = point.accessionId,
      latitude = point.latitude,
      longitude = point.longitude,
  )
}

data class SeedBankDashboardViabilityResponsePayload(
    val averageRecentViability: Int?,
    val hasData: Boolean,
    val highestSpecies: List<SpeciesViabilityPayload>,
    val lowestSpecies: List<SpeciesViabilityPayload>,
    val testedAccessions: Int,
) : SuccessResponsePayload {
  constructor(
      viability: SeedBankDashboardViability
  ) : this(
      averageRecentViability = viability.averageRecentViability,
      hasData = viability.testedAccessions > 0,
      highestSpecies = viability.highestSpecies.map(::SpeciesViabilityPayload),
      lowestSpecies = viability.lowestSpecies.map(::SpeciesViabilityPayload),
      testedAccessions = viability.testedAccessions,
  )
}

data class SpeciesViabilityPayload(
    val averageRecentViability: Int,
    val commonName: String?,
    val scientificName: String,
    val speciesId: SpeciesId,
    val testedAccessions: Int,
) {
  constructor(
      species: SpeciesViability
  ) : this(
      averageRecentViability = species.averageRecentViability,
      commonName = species.commonName,
      scientificName = species.scientificName,
      speciesId = species.speciesId,
      testedAccessions = species.testedAccessions,
  )
}

data class SeedBankDashboardActivityResponsePayload(
    val months: List<SeedBankDashboardActivityMonthPayload>,
) : SuccessResponsePayload

data class SeedBankDashboardActivityMonthPayload(
    val accessionsCollected: Int,
    @Schema(example = "2026-12") //
    val month: String,
    @Schema(
        description = "Counts for Nursery, Out-planting, Viability Testing, and Other.",
        implementation = SeedBankWithdrawalPurposeCountsSchema::class,
    )
    val seedsWithdrawnByPurpose: Map<WithdrawalPurpose, Long>,
) {
  constructor(
      activity: SeedBankDashboardActivityMonth
  ) : this(
      accessionsCollected = activity.accessionsCollected,
      month = activity.month.toString(),
      seedsWithdrawnByPurpose = activity.seedsWithdrawnByPurpose,
  )
}

private data class SeedBankWithdrawalPurposeCountsSchema(
    @JsonProperty("Nursery") val nursery: Long,
    @JsonProperty("Out-planting") val outPlanting: Long,
    @JsonProperty("Viability Testing") val viabilityTesting: Long,
    @JsonProperty("Other") val other: Long,
)

data class SeedBankSpeciesInventoryResponsePayload(
    val species: List<SpeciesInventoryEntryPayload>,
    @Schema(description = "Number of species in scope before applying the limit.")
    val totalSpecies: Int,
) : SuccessResponsePayload

data class SpeciesInventoryEntryPayload(
    val activeAccessions: Int,
    val commonName: String?,
    val scientificName: String,
    val seedsRemaining: Long,
    val seedsRemainingByAge: Map<CollectionAgeBand, Long>,
    val speciesId: SpeciesId,
) {
  constructor(
      entry: SpeciesInventoryEntry
  ) : this(
      activeAccessions = entry.activeAccessions,
      commonName = entry.commonName,
      scientificName = entry.scientificName,
      seedsRemaining = entry.seedsRemaining,
      seedsRemainingByAge = entry.seedsRemainingByAge,
      speciesId = entry.speciesId,
  )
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
