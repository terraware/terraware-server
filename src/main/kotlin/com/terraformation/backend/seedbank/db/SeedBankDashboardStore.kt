package com.terraformation.backend.seedbank.db

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.default_schema.FacilityId
import com.terraformation.backend.db.default_schema.FacilityType
import com.terraformation.backend.db.default_schema.tables.references.FACILITIES
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATIONS
import com.terraformation.backend.db.default_schema.tables.references.SPECIES
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.SeedQuantityUnits
import com.terraformation.backend.db.seedbank.WithdrawalPurpose
import com.terraformation.backend.db.seedbank.tables.references.ACCESSIONS
import com.terraformation.backend.db.seedbank.tables.references.GEOLOCATIONS
import com.terraformation.backend.db.seedbank.tables.references.VIABILITY_TESTS
import com.terraformation.backend.db.seedbank.tables.references.WITHDRAWALS
import com.terraformation.backend.seedbank.model.CollectionAgeBand
import com.terraformation.backend.seedbank.model.SeedBankCollectionPoint
import com.terraformation.backend.seedbank.model.SeedBankDashboardActivityMonth
import com.terraformation.backend.seedbank.model.SeedBankDashboardCollectionSites
import com.terraformation.backend.seedbank.model.SeedBankDashboardScope
import com.terraformation.backend.seedbank.model.SeedBankDashboardSummary
import com.terraformation.backend.seedbank.model.SeedBankDashboardViability
import com.terraformation.backend.seedbank.model.SeedBankSpeciesInventory
import com.terraformation.backend.seedbank.model.SpeciesInventoryEntry
import com.terraformation.backend.seedbank.model.SpeciesInventoryOrder
import com.terraformation.backend.seedbank.model.SpeciesViability
import com.terraformation.backend.seedbank.model.activeValues
import jakarta.inject.Named
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.roundToInt
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.DatePart
import org.jooq.Field
import org.jooq.Record
import org.jooq.impl.DSL

@Named
class SeedBankDashboardStore(private val clock: Clock, private val dslContext: DSLContext) {
  private val attentionFields = AccessionAttentionFields(clock)
  private val currentMonth = DSL.trunc(attentionFields.today(ACCESSIONS), DatePart.MONTH)
  private val remainingSeeds =
      with(ACCESSIONS) {
        val weightEstimate =
            DSL.round(
                REMAINING_GRAMS.mul(SUBSET_COUNT)
                    .div(DSL.nullif(SUBSET_WEIGHT_GRAMS, BigDecimal.ZERO)),
                0,
            )
        DSL.case_()
            .`when`(
                REMAINING_UNITS_ID.eq(SeedQuantityUnits.Seeds),
                DSL.round(REMAINING_QUANTITY, 0),
            )
            .`when`(REMAINING_QUANTITY.eq(BigDecimal.ZERO), BigDecimal.ZERO)
            .`when`(
                REMAINING_UNITS_ID.ne(SeedQuantityUnits.Seeds)
                    .and(attentionFields.uncounted(this).not()),
                weightEstimate,
            )
      }
  private val withdrawnSeeds =
      with(WITHDRAWALS) {
        DSL.case_()
            .`when`(
                WITHDRAWN_UNITS_ID.eq(SeedQuantityUnits.Seeds),
                DSL.round(WITHDRAWN_QUANTITY, 0),
            )
            .else_(ESTIMATED_COUNT.cast(BigDecimal::class.java))
      }

  fun fetchActivity(scope: SeedBankDashboardScope): List<SeedBankDashboardActivityMonth> {
    val condition = scopeCondition(scope)
    val collectedMonth = DSL.trunc(ACCESSIONS.COLLECTED_DATE, DatePart.MONTH)
    val collected =
        dslContext
            .select(collectedMonth, DSL.count())
            .from(ACCESSIONS)
            .where(condition)
            .and(inActivityWindow(ACCESSIONS.COLLECTED_DATE))
            .groupBy(collectedMonth)
            .fetchMap({ YearMonth.from(it.value1()) }, { it.value2()!! })
    val withdrawnMonth = DSL.trunc(WITHDRAWALS.DATE, DatePart.MONTH)
    val purpose = DSL.coalesce(WITHDRAWALS.PURPOSE_ID, DSL.inline(WithdrawalPurpose.Other))
    val withdrawn =
        dslContext
            .select(withdrawnMonth, purpose, DSL.sum(withdrawnSeeds))
            .from(WITHDRAWALS)
            .join(ACCESSIONS)
            .on(ACCESSIONS.ID.eq(WITHDRAWALS.ACCESSION_ID))
            .where(condition)
            .and(inActivityWindow(WITHDRAWALS.DATE))
            .groupBy(withdrawnMonth, purpose)
            .fetchMap(
                { YearMonth.from(it.value1()) to it.value2()!! },
                { it.value3()?.toLong() ?: 0 },
            )

    return activityMonths(scope).map { month ->
      SeedBankDashboardActivityMonth(
          accessionsCollected = collected[month] ?: 0,
          month = month,
          seedsWithdrawnByPurpose =
              WithdrawalPurpose.entries.associateWith { withdrawn[month to it] ?: 0 },
      )
    }
  }

  private fun activityMonths(scope: SeedBankDashboardScope): List<YearMonth> {
    val timeZone =
        DSL.coalesce(
            FACILITIES.TIME_ZONE.cast(String::class.java),
            ORGANIZATIONS.TIME_ZONE.cast(String::class.java),
            DSL.inline("UTC"),
        )
    val currentMonths =
        dslContext
            .selectDistinct(DSL.trunc(attentionFields.today(timeZone), DatePart.MONTH))
            .from(ORGANIZATIONS)
            .leftJoin(FACILITIES)
            .on(FACILITIES.ORGANIZATION_ID.eq(ORGANIZATIONS.ID))
            .and(facilityCondition(scope, FACILITIES.ID, FACILITIES.TYPE_ID))
            .where(ORGANIZATIONS.ID.eq(scope.organizationId))
            .fetch { YearMonth.from(it.value1()) }
    return currentMonths
        .flatMap { month -> (11L downTo 0L).map(month::minusMonths) }
        .distinct()
        .sorted()
  }

  fun fetchCollectionSites(scope: SeedBankDashboardScope): SeedBankDashboardCollectionSites {
    val condition = scopeCondition(scope)
    val totalAccessions = dslContext.fetchCount(ACCESSIONS, condition)
    val points =
        with(GEOLOCATIONS) {
          dslContext
              .select(ACCESSION_ID, LATITUDE, LONGITUDE)
              .from(this)
              .join(ACCESSIONS)
              .on(ACCESSIONS.ID.eq(ACCESSION_ID))
              .where(condition)
              .orderBy(ACCESSION_ID, LATITUDE, LONGITUDE)
              .fetch { row ->
                SeedBankCollectionPoint(row[ACCESSION_ID]!!, row[LATITUDE]!!, row[LONGITUDE]!!)
              }
        }

    return SeedBankDashboardCollectionSites(
        accessionsWithCoordinates = points.distinctBy { it.accessionId }.size,
        points = points,
        totalAccessions = totalAccessions,
    )
  }

  fun fetchSummary(scope: SeedBankDashboardScope): SeedBankDashboardSummary {
    val condition = scopeCondition(scope)

    return with(ACCESSIONS) {
      val active = STATE_ID.`in`(AccessionState.activeValues)
      val uncounted = attentionFields.uncounted(this)
      val stateCounts =
          AccessionState.entries.associateWith { state ->
            DSL.count().filterWhere(STATE_ID.eq(state))
          }
      val activeCount = DSL.count().filterWhere(active)
      val agingCount = DSL.count().filterWhere(attentionFields.aging(this))
      val missingSpeciesCount = DSL.count().filterWhere(attentionFields.missingSpecies(this))
      val seedsRemaining = DSL.sum(remainingSeeds).filterWhere(active)
      val speciesCount =
          DSL.countDistinct(SPECIES.ID).filterWhere(active.and(SPECIES.DELETED_TIME.isNull))
      val stalledCount = DSL.count().filterWhere(attentionFields.stalled(this))
      val uncountedCount = DSL.count().filterWhere(uncounted)
      val row =
          dslContext
              .select(
                  stateCounts.values +
                      listOf(
                          activeCount,
                          agingCount,
                          missingSpeciesCount,
                          seedsRemaining,
                          speciesCount,
                          stalledCount,
                          uncountedCount,
                      )
              )
              .from(this)
              .leftJoin(SPECIES)
              .on(SPECIES.ID.eq(SPECIES_ID))
              .where(condition)
              .fetchSingle()

      SeedBankDashboardSummary(
          accessionsByState = stateCounts.mapValues { (_, field) -> row[field]!! },
          activeAccessions = row[activeCount]!!,
          aging = row[agingCount]!!,
          missingSpecies = row[missingSpeciesCount]!!,
          seedsRemaining = row[seedsRemaining]?.toLong() ?: 0,
          seedsSentToNursery = countSeedsSentToNursery(condition),
          species = row[speciesCount]!!,
          stalled = row[stalledCount]!!,
          uncounted = row[uncountedCount]!!,
      )
    }
  }

  fun fetchSpeciesInventory(
      scope: SeedBankDashboardScope,
      order: SpeciesInventoryOrder,
      limit: Int,
  ): SeedBankSpeciesInventory {
    if (limit !in 1..5) {
      throw IllegalArgumentException("Inventory limit must be between 1 and 5")
    }

    return with(ACCESSIONS) {
      val today = attentionFields.today(this)
      fun yearsAgo(years: Int) = DSL.localDateAdd(today, -years, DatePart.YEAR)
      val ageBand =
          DSL.case_()
              .`when`(COLLECTED_DATE.isNull, CollectionAgeBand.Unknown.name)
              .`when`(COLLECTED_DATE.le(yearsAgo(5)), CollectionAgeBand.Over5Years.name)
              .`when`(COLLECTED_DATE.le(yearsAgo(3)), CollectionAgeBand.Years3To5.name)
              .`when`(COLLECTED_DATE.le(yearsAgo(1)), CollectionAgeBand.Years1To3.name)
              .else_(CollectionAgeBand.Under1Year.name)
      val seedsByAge =
          CollectionAgeBand.entries.associateWith { band ->
            DSL.sum(remainingSeeds).filterWhere(ageBand.eq(band.name)).`as`(band.name)
          }
      val activeAccessions = DSL.count()
      val seedsRemaining = DSL.coalesce(DSL.sum(remainingSeeds), BigDecimal.ZERO)
      val totalSpecies = DSL.count().over()
      val sort =
          if (order == SpeciesInventoryOrder.Most) seedsRemaining.desc() else seedsRemaining.asc()
      val rows =
          dslContext
              .select(
                  listOf(
                      SPECIES.ID,
                      SPECIES.COMMON_NAME,
                      SPECIES.SCIENTIFIC_NAME,
                      activeAccessions,
                      seedsRemaining,
                      totalSpecies,
                  ) + seedsByAge.values
              )
              .from(this)
              .join(SPECIES)
              .on(SPECIES.ID.eq(SPECIES_ID))
              .where(scopeCondition(scope))
              .and(STATE_ID.`in`(AccessionState.activeValues))
              .and(SPECIES.DELETED_TIME.isNull)
              .groupBy(SPECIES.ID, SPECIES.COMMON_NAME, SPECIES.SCIENTIFIC_NAME)
              .orderBy(sort, SPECIES.ID)
              .limit(limit)
              .fetch()

      SeedBankSpeciesInventory(
          species =
              rows.map { row ->
                SpeciesInventoryEntry(
                    activeAccessions = row[activeAccessions]!!,
                    commonName = row[SPECIES.COMMON_NAME],
                    scientificName = row[SPECIES.SCIENTIFIC_NAME]!!,
                    seedsRemaining = row[seedsRemaining]!!.toLong(),
                    seedsRemainingByAge =
                        seedsByAge.mapValues { (_, field) ->
                          row[field]?.toLong() ?: 0
                        },
                    speciesId = row[SPECIES.ID]!!,
                )
              },
          totalSpecies = rows.firstOrNull()?.get(totalSpecies) ?: 0,
      )
    }
  }

  private fun countSeedsSentToNursery(condition: Condition): Long =
      with(WITHDRAWALS) {
        dslContext
            .select(DSL.sum(withdrawnSeeds))
            .from(this)
            .join(ACCESSIONS)
            .on(ACCESSIONS.ID.eq(ACCESSION_ID))
            .where(condition)
            .and(PURPOSE_ID.eq(WithdrawalPurpose.Nursery))
            .and(inActivityWindow(DATE))
            .fetchSingle()
            .value1()
            ?.toLong() ?: 0L
      }

  private fun inActivityWindow(date: Field<LocalDate?>): Condition =
      date
          .ge(DSL.localDateAdd(currentMonth, -11, DatePart.MONTH))
          .and(date.lt(DSL.localDateAdd(currentMonth, 1, DatePart.MONTH)))

  fun fetchStalledPreview(scope: SeedBankDashboardScope): Map<AccessionState, Map<Int, Int>> =
      with(ACCESSIONS) {
        val condition = scopeCondition(scope)
        val stages = AccessionStalledLimitStore.preStorageStages
        val days = attentionFields.daysInStage(this)
        val bucket = DSL.least(days, DSL.inline(366)).`as`("day_bucket")
        val scopedAccessions =
            dslContext
                .select(STATE_ID, bucket)
                .from(this)
                .where(condition)
                .and(STATE_ID.`in`(stages))
                .and(days.gt(1))
                .asTable("scoped_accessions")
        val state = scopedAccessions.field(STATE_ID)!!
        val day = scopedAccessions.field(bucket)!!
        val counts =
            dslContext
                .select(state, day, DSL.count())
                .from(scopedAccessions)
                .groupBy(state, day)
                .fetchGroups(state)

        stages.associateWith { stage ->
          counts[stage].orEmpty().associate { row -> row.value2()!! to row.value3()!! }
        }
      }

  private fun scopeCondition(scope: SeedBankDashboardScope): Condition {
    requirePermissions {
      readOrganization(scope.organizationId)
      scope.facilityId?.let { readFacility(it) }
      scope.projectId?.let { readProject(it) }
    }

    return with(ACCESSIONS) {
      val project =
          when {
            scope.projectId != null ->
                PROJECT_ID.eq(scope.projectId)
                    .and(projects.ORGANIZATION_ID.eq(scope.organizationId))
            scope.noProject -> PROJECT_ID.isNull
            else -> DSL.noCondition()
          }
      facilities.ORGANIZATION_ID.eq(scope.organizationId)
          .and(facilityCondition(scope, FACILITY_ID, facilities.TYPE_ID))
          .and(project)
    }
  }

  fun fetchViability(scope: SeedBankDashboardScope): SeedBankDashboardViability {
    val condition = scopeCondition(scope)
    val latestResult =
        with(VIABILITY_TESTS) {
          val testDate = DSL.coalesce(END_DATE, START_DATE)
          DSL.select(TOTAL_PERCENT_GERMINATED)
              .from(this)
              .where(ACCESSION_ID.eq(ACCESSIONS.ID))
              .and(TOTAL_PERCENT_GERMINATED.isNotNull)
              .and(testDate.isNull.or(testDate.le(attentionFields.today(ACCESSIONS))))
              .orderBy(testDate.desc().nullsLast(), ID.desc())
              .limit(1)
              .asField<Int?>()
              .`as`("latest_result")
        }
    val results =
        dslContext
            .select(ACCESSIONS.SPECIES_ID, latestResult)
            .from(ACCESSIONS)
            .where(condition)
            .and(ACCESSIONS.STATE_ID.eq(AccessionState.InStorage))
            .asTable("accession_viability")
    val speciesId = results.field(ACCESSIONS.SPECIES_ID)!!
    val percent = results.field(latestResult)!!
    val count = DSL.count()
    val sum = DSL.sum(percent)
    val rows =
        dslContext
            .select(SPECIES.ID, SPECIES.COMMON_NAME, SPECIES.SCIENTIFIC_NAME, count, sum)
            .from(results)
            .leftJoin(SPECIES)
            .on(SPECIES.ID.eq(speciesId).and(SPECIES.DELETED_TIME.isNull))
            .where(percent.isNotNull)
            .groupBy(SPECIES.ID, SPECIES.COMMON_NAME, SPECIES.SCIENTIFIC_NAME)
            .fetch()
    val testedAccessions = rows.sumOf { it[count]!! }
    val species = rows.filter { it[SPECIES.ID] != null }
    val byAverage =
        Comparator<Record> { left, right ->
          val leftProduct = left[sum]!! * right[count]!!.toBigDecimal()
          val rightProduct = right[sum]!! * left[count]!!.toBigDecimal()
          leftProduct.compareTo(rightProduct)
        }
    fun rankedSpecies(order: Comparator<Record>): List<SpeciesViability> =
        species.sortedWith(order.thenBy { it[SPECIES.ID] }).take(3).map { row ->
          SpeciesViability(
              averageRecentViability = (row[sum]!!.toDouble() / row[count]!!).roundToInt(),
              commonName = row[SPECIES.COMMON_NAME],
              scientificName = row[SPECIES.SCIENTIFIC_NAME]!!,
              speciesId = row[SPECIES.ID]!!,
              testedAccessions = row[count]!!,
          )
        }

    return SeedBankDashboardViability(
        averageRecentViability =
            if (testedAccessions == 0) null
            else (rows.sumOf { it[sum]!!.toLong() }.toDouble() / testedAccessions).roundToInt(),
        highestSpecies = rankedSpecies(byAverage.reversed()),
        lowestSpecies = rankedSpecies(byAverage),
        testedAccessions = testedAccessions,
    )
  }

  private fun facilityCondition(
      scope: SeedBankDashboardScope,
      facilityId: Field<FacilityId?>,
      facilityType: Field<FacilityType?>,
  ): Condition =
      facilityType
          .eq(FacilityType.SeedBank)
          .and(facilityId.`in`(currentUser().facilityRoles.keys))
          .and(scope.facilityId?.let { facilityId.eq(it) } ?: DSL.noCondition())
}
