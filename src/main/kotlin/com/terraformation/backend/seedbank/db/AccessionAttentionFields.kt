package com.terraformation.backend.seedbank.db

import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.tables.references.FACILITIES
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATIONS
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.SeedQuantityUnits
import com.terraformation.backend.db.seedbank.tables.Accessions
import com.terraformation.backend.db.seedbank.tables.references.ACCESSION_STATE_HISTORY
import com.terraformation.backend.db.seedbank.tables.references.VIABILITY_TESTS
import com.terraformation.backend.seedbank.model.activeValues
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import org.jooq.Condition
import org.jooq.DatePart
import org.jooq.Field
import org.jooq.impl.CustomField
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType

class AccessionAttentionFields(private val clock: Clock) {
  private val today =
      CustomField.of("today", SQLDataType.LOCALDATE) { ctx ->
        ctx.visit(DSL.value(LocalDate.now(clock)))
      }
  private val now =
      CustomField.of("now", SQLDataType.INSTANT) { ctx ->
        ctx.visit(DSL.value(clock.instant()))
      }

  fun stageStartDate(accessions: Accessions): Field<LocalDate?> =
      stageStartDate(accessions, effectiveTimeZone(accessions))

  private fun stageStartDate(
      accessions: Accessions,
      timeZone: Field<String?>,
  ): Field<LocalDate?> {
    val lastEntry =
        with(ACCESSION_STATE_HISTORY) {
          DSL.select(DSL.max(UPDATED_TIME))
              .from(this)
              .where(ACCESSION_ID.eq(accessions.ID), NEW_STATE_ID.eq(accessions.STATE_ID))
              .asField<Instant?>()
        }
    return localDate(DSL.coalesce(lastEntry, accessions.CREATED_TIME), timeZone)
  }

  fun stalled(accessions: Accessions): Condition {
    val organizationId =
        DSL.select(FACILITIES.ORGANIZATION_ID)
            .from(FACILITIES)
            .where(FACILITIES.ID.eq(accessions.FACILITY_ID))
            .asField<OrganizationId?>()
    val limit = AccessionStalledLimitStore.effectiveDaysField(organizationId, accessions.STATE_ID)
    val timeZone = effectiveTimeZone(accessions)
    val days = DSL.localDateDiff(localDate(now, timeZone), stageStartDate(accessions, timeZone))
    return DSL.coalesce(days.gt(limit), false).isTrue
  }

  fun aging(accessions: Accessions): Condition {
    val recentTest =
        with(VIABILITY_TESTS) {
          DSL.selectOne()
              .from(this)
              .where(
                  ACCESSION_ID.eq(accessions.ID),
                  DSL.coalesce(END_DATE, START_DATE)
                      .between(DSL.localDateAdd(today, -12, DatePart.MONTH), today),
              )
        }
    return accessions.STATE_ID.eq(AccessionState.InStorage)
        .and(accessions.COLLECTED_DATE.isNotNull)
        .and(accessions.COLLECTED_DATE.lt(DSL.localDateAdd(today, -3, DatePart.YEAR)))
        .andNotExists(recentTest)
  }

  fun uncounted(accessions: Accessions): Condition =
      with(accessions) {
        val canEstimate =
            REMAINING_GRAMS.isNotNull
                .and(SUBSET_COUNT.isNotNull)
                .and(SUBSET_WEIGHT_GRAMS.isNotNull)
                .and(SUBSET_WEIGHT_GRAMS.gt(BigDecimal.ZERO))
        active(this)
            .and(
                REMAINING_QUANTITY.isNull.or(
                    REMAINING_UNITS_ID.ne(SeedQuantityUnits.Seeds)
                        .and(REMAINING_QUANTITY.ne(BigDecimal.ZERO))
                        .and(canEstimate.not())
                )
            )
      }

  fun missingSpecies(accessions: Accessions): Condition =
      active(accessions).and(accessions.SPECIES_ID.isNull)

  private fun active(accessions: Accessions): Condition =
      accessions.STATE_ID.`in`(AccessionState.activeValues)

  private fun effectiveTimeZone(accessions: Accessions): Field<String?> =
      DSL.coalesce(
          DSL.select(
                  DSL.coalesce(FACILITIES.TIME_ZONE, ORGANIZATIONS.TIME_ZONE)
                      .cast(String::class.java)
              )
              .from(FACILITIES)
              .join(ORGANIZATIONS)
              .on(ORGANIZATIONS.ID.eq(FACILITIES.ORGANIZATION_ID))
              .where(FACILITIES.ID.eq(accessions.FACILITY_ID))
              .asField<String?>(),
          "UTC",
      )

  private fun localDate(instant: Field<Instant?>, timeZone: Field<String?>): Field<LocalDate?> =
      DSL.field(
          "cast((cast({0} as timestamptz) at time zone {1}) as date)",
          SQLDataType.LOCALDATE,
          instant,
          timeZone,
      )
}
