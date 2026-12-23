package com.terraformation.backend.seedbank.db

import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATIONS
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.tables.records.AccessionStalledLimitsRecord
import com.terraformation.backend.db.seedbank.tables.references.ACCESSION_STALLED_LIMITS
import jakarta.inject.Named
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL

@Named
class AccessionStalledLimitStore(private val dslContext: DSLContext) {
  fun fetch(organizationId: OrganizationId): Map<AccessionState, Int> {
    requirePermissions { readOrganization(organizationId) }

    return with(ACCESSION_STALLED_LIMITS) {
      defaults +
          dslContext
              .select(ACCESSION_STATE_ID, DAYS)
              .from(this)
              .where(ORGANIZATION_ID.eq(organizationId))
              .fetchMap(ACCESSION_STATE_ID.asNonNullable(), DAYS.asNonNullable())
    }
  }

  fun replace(organizationId: OrganizationId, limits: Map<AccessionState, Int>) {
    requirePermissions { updateSeedBankStalledLimits(organizationId) }

    limits.forEach { (stage, days) ->
      if (stage !in defaults || days !in 1..365) {
        throw IllegalArgumentException("Invalid stalled limit for ${stage.jsonValue}: $days")
      }
    }

    dslContext.transaction { _ ->
      dslContext
          .select(ORGANIZATIONS.ID)
          .from(ORGANIZATIONS)
          .where(ORGANIZATIONS.ID.eq(organizationId))
          .forNoKeyUpdate()
          .fetchOne()

      dslContext
          .deleteFrom(ACCESSION_STALLED_LIMITS)
          .where(ACCESSION_STALLED_LIMITS.ORGANIZATION_ID.eq(organizationId))
          .execute()

      if (limits.isNotEmpty()) {
        val overrides = limits.map { (stage, days) ->
          AccessionStalledLimitsRecord(organizationId, stage, days)
        }
        dslContext.batchInsert(overrides).execute()
      }
    }
  }

  companion object {
    val preStorageStages: Set<AccessionState>
      get() = defaults.keys

    fun effectiveDaysField(
        organizationId: Field<OrganizationId?>,
        state: Field<AccessionState?>,
    ): Field<Int?> {
      val override =
          with(ACCESSION_STALLED_LIMITS) {
            DSL.select(DAYS)
                .from(this)
                .where(ORGANIZATION_ID.eq(organizationId), ACCESSION_STATE_ID.eq(state))
                .asField<Int?>()
          }
      val defaultDays =
          DSL.choose(state)
              .mapValues(defaults.mapKeys<AccessionState, Int, AccessionState?> { it.key })
      return DSL.coalesce(override, defaultDays)
    }

    private val defaults =
        mapOf(
            AccessionState.AwaitingCheckIn to 7,
            AccessionState.AwaitingProcessing to 7,
            AccessionState.Processing to 7,
            AccessionState.Drying to 60,
        )
  }
}
