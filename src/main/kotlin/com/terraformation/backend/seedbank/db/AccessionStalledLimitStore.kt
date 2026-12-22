package com.terraformation.backend.seedbank.db

import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.tables.references.ACCESSION_STALLED_LIMITS
import jakarta.inject.Named
import org.jooq.DSLContext

@Named
class AccessionStalledLimitStore(private val dslContext: DSLContext) {
  fun fetch(organizationId: OrganizationId): Map<AccessionState, Int> {
    requirePermissions { readOrganization(organizationId) }

    val record =
        dslContext.fetchOne(
            ACCESSION_STALLED_LIMITS,
            ACCESSION_STALLED_LIMITS.ORGANIZATION_ID.eq(organizationId),
        )

    return stageColumns.mapValues { (stage, column) ->
      record?.get(column) ?: defaults.getValue(stage)
    }
  }

  fun replace(organizationId: OrganizationId, limits: Map<AccessionState, Int>) {
    requirePermissions { updateSeedBankStalledLimits(organizationId) }

    limits.forEach { (stage, days) ->
      if (stage !in stageColumns || days !in 1..365) {
        throw IllegalArgumentException("Invalid stalled limit for ${stage.jsonValue}: $days")
      }
    }

    val record = dslContext.newRecord(ACCESSION_STALLED_LIMITS)
    record.organizationId = organizationId
    stageColumns.forEach { (stage, column) -> record[column] = limits[stage] }

    dslContext
        .insertInto(ACCESSION_STALLED_LIMITS)
        .set(record)
        .onConflict(ACCESSION_STALLED_LIMITS.ORGANIZATION_ID)
        .doUpdate()
        .setAllToExcluded()
        .execute()
  }

  companion object {
    private val defaults =
        mapOf(
            AccessionState.AwaitingCheckIn to 7,
            AccessionState.AwaitingProcessing to 7,
            AccessionState.Processing to 7,
            AccessionState.Drying to 60,
        )

    private val stageColumns =
        with(ACCESSION_STALLED_LIMITS) {
          mapOf(
              AccessionState.AwaitingCheckIn to AWAITING_CHECK_IN_DAYS,
              AccessionState.AwaitingProcessing to AWAITING_PROCESSING_DAYS,
              AccessionState.Processing to PROCESSING_DAYS,
              AccessionState.Drying to DRYING_DAYS,
          )
        }
  }
}
