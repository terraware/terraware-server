package com.terraformation.backend.seedbank.model

import com.terraformation.backend.db.default_schema.FacilityId
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.seedbank.AccessionId
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.WithdrawalPurpose
import java.math.BigDecimal
import java.time.YearMonth

data class SeedBankDashboardScope(
    val organizationId: OrganizationId,
    val facilityId: FacilityId? = null,
    val projectId: ProjectId? = null,
    val noProject: Boolean = false,
) {
  init {
    if (noProject && projectId != null) {
      throw IllegalArgumentException("Cannot specify both projectId and noProject")
    }
  }
}

data class SeedBankDashboardSummary(
    val accessionsByState: Map<AccessionState, Int>,
    val activeAccessions: Int,
    val aging: Int,
    val missingSpecies: Int,
    val seedsRemaining: Long,
    val seedsSentToNursery: Long,
    val species: Int,
    val stalled: Int,
    val uncounted: Int,
)

data class SeedBankDashboardActivityMonth(
    val accessionsCollected: Int,
    val month: YearMonth,
    val seedsWithdrawnByPurpose: Map<WithdrawalPurpose, Long>,
)

data class SeedBankDashboardCollectionSites(
    val accessionsWithCoordinates: Int,
    val points: List<SeedBankCollectionPoint>,
    val totalAccessions: Int,
)

data class SeedBankCollectionPoint(
    val accessionId: AccessionId,
    val latitude: BigDecimal,
    val longitude: BigDecimal,
)

data class SeedBankDashboardViability(
    val averageRecentViability: Int?,
    val highestSpecies: List<SpeciesViability>,
    val lowestSpecies: List<SpeciesViability>,
    val testedAccessions: Int,
)

data class SpeciesViability(
    val averageRecentViability: Int,
    val commonName: String?,
    val scientificName: String,
    val speciesId: SpeciesId,
    val testedAccessions: Int,
)

enum class CollectionAgeBand {
  Under1Year,
  Years1To3,
  Years3To5,
  Over5Years,
  Unknown,
}

enum class SpeciesInventoryOrder {
  Most,
  Fewest,
}

data class SeedBankSpeciesInventory(
    val species: List<SpeciesInventoryEntry>,
    val totalSpecies: Int,
)

data class SpeciesInventoryEntry(
    val activeAccessions: Int,
    val commonName: String?,
    val scientificName: String,
    val seedsRemaining: Long,
    val seedsRemainingByAge: Map<CollectionAgeBand, Long>,
    val speciesId: SpeciesId,
)
