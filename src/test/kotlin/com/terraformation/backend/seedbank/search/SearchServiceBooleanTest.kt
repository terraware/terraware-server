package com.terraformation.backend.seedbank.search

import com.terraformation.backend.db.default_schema.FacilityId
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.SeedQuantityUnits
import com.terraformation.backend.i18n.Locales
import com.terraformation.backend.i18n.toGibberish
import com.terraformation.backend.i18n.use
import com.terraformation.backend.search.FieldNode
import com.terraformation.backend.search.NoConditionNode
import com.terraformation.backend.search.SearchFieldPrefix
import com.terraformation.backend.search.SearchResults
import com.terraformation.backend.search.SearchSortField
import io.mockk.every
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

internal class SearchServiceBooleanTest : SearchServiceTest() {
  @Test
  fun `returns localized boolean values`() {
    val prefix = SearchFieldPrefix(tables.species)
    val fields = listOf(prefix.resolve("id"), prefix.resolve("rare"))
    val sortOrder = fields.map { SearchSortField(it) }

    val result =
        Locales.GIBBERISH.use {
          searchService.search(prefix, fields, mapOf(prefix to NoConditionNode()), sortOrder)
        }

    val expected =
        SearchResults(
            listOf(
                mapOf("id" to "$speciesId1", "rare" to "false".toGibberish()),
                mapOf("id" to "$speciesId2", "rare" to "true".toGibberish()),
            )
        )

    assertEquals(expected, result)
  }

  @Test
  fun `accepts localized boolean values as search criteria`() {
    val prefix = SearchFieldPrefix(tables.species)
    val fields = listOf(prefix.resolve("id"))
    val criteria = FieldNode(prefix.resolve("rare"), listOf("true".toGibberish()))

    val result =
        Locales.GIBBERISH.use { searchService.search(prefix, fields, mapOf(prefix to criteria)) }

    val expected = SearchResults(listOf(mapOf("id" to "$speciesId2")))

    assertEquals(expected, result)
  }

  @Test
  fun `stalled search uses each organization's limits and excludes the boundary`() {
    val elapsedFiveDays = Instant.parse("2020-06-10T00:00:00Z")
    val overLimit = insertAccession(createdTime = elapsedFiveDays)
    insertAccession(stateId = AccessionState.InStorage, createdTime = elapsedFiveDays)
    insertAccession(createdTime = Instant.parse("2020-06-11T00:00:00Z"))
    insertAccessionStalledLimit(
        days = 4,
        organizationId = organizationId,
        state = AccessionState.Processing,
    )

    val otherOrg = insertOrganization()
    val otherFacility = insertFacility(organizationId = otherOrg)
    every { user.facilityRoles } returns
        mapOf(facilityId to Role.Manager, otherFacility to Role.Manager)
    insertAccession(facilityId = otherFacility, createdTime = elapsedFiveDays)
    val overDefault =
        insertAccession(
            facilityId = otherFacility,
            createdTime = Instant.parse("2020-06-07T00:00:00Z"),
        )

    assertEquals(
        setOf("$overLimit"),
        matchingAccessionIds("stalled"),
        "Accessions past the override",
    )
    assertEquals(
        setOf("$overDefault"),
        matchingAccessionIds("stalled", otherFacility),
        "Accessions past the other organization's default",
    )
  }

  @Test
  fun `aging search requires old stored seeds without a recent viability test`() {
    val oldDate = LocalDate.of(2017, 6, 14)
    val aging = insertAccession(collectedDate = oldDate, stateId = AccessionState.InStorage)
    insertViabilityTest(accessionId = aging, endDate = LocalDate.of(2019, 6, 14))
    insertViabilityTest(accessionId = aging)
    val recentEndDate = insertAccession(collectedDate = oldDate, stateId = AccessionState.InStorage)
    insertViabilityTest(
        accessionId = recentEndDate,
        startDate = LocalDate.of(2019, 6, 14),
        endDate = LocalDate.of(2019, 6, 15),
    )
    val recentStartDate =
        insertAccession(collectedDate = oldDate, stateId = AccessionState.InStorage)
    insertViabilityTest(accessionId = recentStartDate, startDate = LocalDate.of(2020, 5, 1))
    val exactlyThreeYears =
        insertAccession(collectedDate = oldDate.plusDays(1), stateId = AccessionState.InStorage)
    insertAccession(stateId = AccessionState.InStorage)
    insertAccession(collectedDate = oldDate, stateId = AccessionState.Processing)

    assertEquals(setOf("$aging"), matchingAccessionIds("aging"), "Aging accessions in UTC")

    organizationsDao.update(
        organizationsDao.fetchOneById(organizationId)!!.copy(timeZone = ZoneId.of("Asia/Tokyo"))
    )
    facilitiesDao.update(
        facilitiesDao.fetchOneById(facilityId)!!.copy(timeZone = ZoneId.of("America/Los_Angeles"))
    )
    val justOverThreeYears =
        insertAccession(collectedDate = oldDate.minusDays(1), stateId = AccessionState.InStorage)

    assertEquals(
        setOf("$justOverThreeYears"),
        matchingAccessionIds("aging"),
        "Aging accessions using the facility time zone",
    )

    facilitiesDao.update(facilitiesDao.fetchOneById(facilityId)!!.copy(timeZone = null))
    clock.instant = Instant.parse("2020-06-15T16:00:00Z")

    assertEquals(
        setOf("$aging", "$exactlyThreeYears", "$justOverThreeYears", "$recentEndDate"),
        matchingAccessionIds("aging"),
        "Aging accessions using the organization time zone",
    )
  }

  @Test
  fun `uncounted search distinguishes unknown quantities from known zero and estimates`() {
    val unknownWeight =
        insertAccession(
            remainingGrams = BigDecimal.TEN,
            remainingQuantity = BigDecimal.TEN,
            remainingUnitsId = SeedQuantityUnits.Grams,
        )
    val noQuantity = insertAccession()
    insertAccession(
        remainingGrams = BigDecimal.ZERO,
        remainingQuantity = BigDecimal.ZERO,
        remainingUnitsId = SeedQuantityUnits.Grams,
    )
    insertAccession(
        remainingGrams = BigDecimal.TEN,
        remainingQuantity = BigDecimal.TEN,
        remainingUnitsId = SeedQuantityUnits.Grams,
        subsetCount = 5,
        subsetWeightGrams = BigDecimal.ONE,
    )
    insertAccession(remainingQuantity = BigDecimal.ZERO, remainingUnitsId = SeedQuantityUnits.Seeds)
    insertAccession(stateId = AccessionState.UsedUp)

    assertEquals(
        setOf("$accessionId1", "$accessionId2", "$unknownWeight", "$noQuantity"),
        matchingAccessionIds("uncounted"),
        "Active accessions without a known or estimable seed count",
    )
  }

  @Test
  fun `missing species search excludes inactive accessions`() {
    val noSpecies = insertAccession()
    insertAccession(stateId = AccessionState.UsedUp)

    assertEquals(
        setOf("$noSpecies"),
        matchingAccessionIds("missingSpecies"),
        "Active accessions with no assigned species",
    )
  }

  private fun matchingAccessionIds(
      fieldName: String,
      facility: FacilityId = facilityId,
  ): Set<Any> {
    val field = rootPrefix.resolve(fieldName)
    val result = searchAccessions(facility, listOf(field), FieldNode(field, listOf("true")))
    assertEquals(
        setOf("true"),
        result.results.map { it[fieldName] }.toSet(),
        "Returned $fieldName values",
    )
    return result.results.map { it.getValue("id") }.toSet()
  }
}
