package com.terraformation.backend.seedbank.search

import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.tables.pojos.AccessionsRow
import com.terraformation.backend.i18n.Locales
import com.terraformation.backend.i18n.use
import com.terraformation.backend.search.FieldNode
import com.terraformation.backend.search.NoConditionNode
import com.terraformation.backend.search.SearchFilterType
import com.terraformation.backend.search.SearchSortField
import com.terraformation.backend.search.SearchValuesResult
import io.mockk.every
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

internal class SearchServiceFetchValuesTest : SearchServiceTest() {
  @Test
  fun `localizes sort field values when needed`() {
    Locales.GIBBERISH.use {
      val sortOrderFields =
          listOf(
                  "ageMonths",
                  "ageMonths(raw)",
                  "totalWithdrawnWeightKilograms",
                  "totalWithdrawnWeightPounds",
                  "totalWithdrawnWeightPounds(raw)",
                  "collectionSiteCountry_name",
                  "state",
                  "active",
                  "collectedTime",
                  "species.scientificName",
              )
              .map { SearchSortField(rootPrefix.resolve(it)) }

      val expected =
          listOf(
              SearchValuesResult(
                  "XYZ",
                  listOf(
                      "15",
                      "15",
                      "5",
                      "11,0231",
                      "11.0231",
                      "VWdhbmRh",
                      "U3RvcmFnZQ SW4",
                      "QWN0aXZl",
                      "2019-03-02T00:00:00Z",
                      "Kousa Dogwood",
                  ),
              ),
              SearchValuesResult(
                  "ABCDEFG",
                  listOf(
                      null,
                      null,
                      null,
                      null,
                      null,
                      null,
                      "UHJvY2Vzc2luZw",
                      "QWN0aXZl",
                      null,
                      "Other Dogwood",
                  ),
              ),
          )

      assertEquals(
          expected,
          searchService.fetchValues(
              rootPrefix,
              accessionNumberField,
              emptyMap(),
              sortOrder = sortOrderFields,
          ),
      )
    }
  }

  @Test
  fun `enum sort fields sort on localized display names`() {
    accessionsDao.update(
        accessionsDao
            .fetchOneById(accessionId1)!!
            .copy(stateId = AccessionState.AwaitingProcessing),
    )
    accessionsDao.update(
        accessionsDao.fetchOneById(accessionId2)!!.copy(stateId = AccessionState.Drying),
    )
    val sortOrder = listOf(SearchSortField(stateField))
    val englishValues =
        listOf(
            SearchValuesResult("Kousa Dogwood", listOf("Awaiting Processing")),
            SearchValuesResult("Other Dogwood", listOf("Drying")),
        )

    assertEquals(
        englishValues,
        searchService.fetchValues(rootPrefix, speciesNameField, emptyMap(), sortOrder = sortOrder),
    )
    assertEquals(
        listOf(
            SearchValuesResult("Other Dogwood", listOf("RHJ5aW5n")),
            SearchValuesResult("Kousa Dogwood", listOf("UHJvY2Vzc2luZw QXdhaXRpbmc")),
        ),
        Locales.GIBBERISH.use {
          searchService.fetchValues(rootPrefix, speciesNameField, emptyMap(), sortOrder = sortOrder)
        },
    )
    assertEquals(
        englishValues,
        Locales.GIBBERISH.use {
          searchService.fetchValues(
              rootPrefix,
              speciesNameField,
              emptyMap(),
              sortOrder = listOf(SearchSortField(rootPrefix.resolve("state(raw)"))),
          )
        },
        "Uses non-localized enum values if sort field is raw",
    )
  }

  @Test
  fun `no criteria for simple column value`() {
    val values =
        searchService.fetchValues(
            rootPrefix,
            speciesNameField,
            mapOf(rootPrefix to NoConditionNode()),
        )
    assertEquals(
        listOf(SearchValuesResult("Kousa Dogwood"), SearchValuesResult("Other Dogwood")),
        values,
    )
  }

  @Test
  fun `renders null values as null, not as a string`() {
    accessionsDao.update(accessionsDao.fetchOneById(accessionId1)!!.copy(speciesId = null))
    val values =
        searchService.fetchValues(
            rootPrefix,
            speciesNameField,
            mapOf(rootPrefix to NoConditionNode()),
        )
    assertEquals(listOf(SearchValuesResult("Other Dogwood"), SearchValuesResult(null)), values)
  }

  @Test
  fun `fuzzy search of accession number with value that is not an exact match`() {
    val values =
        searchService.fetchValues(
            rootPrefix,
            speciesNameField,
            mapOf(
                rootPrefix to
                    FieldNode(accessionNumberField, listOf("xyzz"), SearchFilterType.Fuzzy),
            ),
        )
    assertEquals(listOf(SearchValuesResult("Kousa Dogwood")), values)
  }

  @Test
  fun `exact-or-fuzzy search of accession number with value that is not an exact substring match`() {
    val values =
        searchService.fetchValues(
            rootPrefix,
            speciesNameField,
            mapOf(
                rootPrefix to
                    FieldNode(
                        accessionNumberField,
                        listOf("xyzz"),
                        SearchFilterType.PartialOrFuzzy,
                    ),
            ),
        )
    assertEquals(listOf(SearchValuesResult("Kousa Dogwood")), values)
  }

  @Test
  fun `exact-or-fuzzy search of accession number with value that is an exact substring match`() {
    accessionsDao.update(accessionsDao.fetchOneById(accessionId1)!!.copy(number = "ABCD"))
    accessionsDao.update(accessionsDao.fetchOneById(accessionId2)!!.copy(number = "ABCEF"))
    insertAccession(
        AccessionsRow(
            number = "ZABCDY",
            stateId = AccessionState.Processing,
            speciesId = speciesId2,
            treesCollectedFrom = 2,
        ),
    )
    val values =
        searchService.fetchValues(
            rootPrefix,
            accessionNumberField,
            mapOf(
                rootPrefix to
                    FieldNode(
                        accessionNumberField,
                        listOf("abcd"),
                        SearchFilterType.PartialOrFuzzy,
                    ),
            ),
        )
    assertEquals(listOf(SearchValuesResult("ABCD"), SearchValuesResult("ZABCDY")), values)
  }

  @Test
  fun `exact-or-fuzzy search of collection site name with value that is an exact substring match`() {
    accessionsDao.update(
        accessionsDao.fetchOneById(accessionId1)!!.copy(collectionSiteName = "Location 10"),
    )
    accessionsDao.update(
        accessionsDao.fetchOneById(accessionId2)!!.copy(collectionSiteName = "Location 11"),
    )
    insertAccession(
        AccessionsRow(
            number = "IJK",
            stateId = AccessionState.Processing,
            speciesId = speciesId2,
            treesCollectedFrom = 2,
            collectionSiteName = "Location 2",
        ),
    )
    val values =
        searchService.fetchValues(
            rootPrefix,
            collectionSiteNameField,
            mapOf(
                rootPrefix to
                    FieldNode(
                        collectionSiteNameField,
                        listOf("location 1"),
                        SearchFilterType.PartialOrFuzzy,
                    ),
            ),
        )
    assertEquals(
        listOf(SearchValuesResult("Location 10"), SearchValuesResult("Location 11")),
        values,
    )
  }

  @Test
  fun `prefix search of accession number`() {
    val values =
        searchService.fetchValues(
            rootPrefix,
            speciesNameField,
            mapOf(
                rootPrefix to FieldNode(accessionNumberField, listOf("a"), SearchFilterType.Fuzzy),
            ),
        )
    assertEquals(listOf(SearchValuesResult("Other Dogwood")), values)
  }

  @Test
  fun `fuzzy search of text field in secondary table`() {
    val values =
        searchService.fetchValues(
            rootPrefix,
            speciesNameField,
            mapOf(
                rootPrefix to FieldNode(speciesNameField, listOf("dogwod"), SearchFilterType.Fuzzy),
            ),
        )
    assertEquals(
        listOf(SearchValuesResult("Kousa Dogwood"), SearchValuesResult("Other Dogwood")),
        values,
    )
  }

  @Test
  fun `fuzzy search of text field in secondary table not in field list`() {
    val values =
        searchService.fetchValues(
            rootPrefix,
            stateField,
            mapOf(
                rootPrefix to FieldNode(speciesNameField, listOf("dogwod"), SearchFilterType.Fuzzy),
            ),
        )
    assertEquals(listOf(SearchValuesResult("In Storage"), SearchValuesResult("Processing")), values)
  }

  @Test
  fun `exact search of integer column value`() {
    val values =
        searchService.fetchValues(
            rootPrefix,
            plantsCollectedFromField,
            mapOf(rootPrefix to FieldNode(plantsCollectedFromField, listOf("1"))),
        )

    assertEquals(listOf(SearchValuesResult("1")), values)
  }

  @Test
  fun `no criteria for computed column value`() {
    val values =
        searchService.fetchValues(rootPrefix, activeField, mapOf(rootPrefix to NoConditionNode()))
    assertEquals(listOf(SearchValuesResult("Active")), values)
  }

  @Test
  fun `can filter on computed column value`() {
    accessionsDao.update(
        accessionsDao.fetchOneById(accessionId1)!!.copy(stateId = AccessionState.UsedUp),
    )
    val values =
        searchService.fetchValues(
            rootPrefix,
            activeField,
            mapOf(rootPrefix to FieldNode(activeField, listOf("Inactive"))),
        )
    assertEquals(listOf(SearchValuesResult("Inactive")), values)
  }

  @Test
  fun `only includes values from accessions the user has permission to view`() {
    val otherFacilityId = insertFacility()

    insertAccession(facilityId = otherFacilityId, treesCollectedFrom = 3)

    val expected = listOf(SearchValuesResult("1"), SearchValuesResult("2"))

    val actual =
        searchService.fetchValues(
            rootPrefix,
            plantsCollectedFromField,
            mapOf(rootPrefix to NoConditionNode()),
        )

    assertEquals(expected, actual)
  }

  @Test
  fun `includes values from accessions at multiple facilities`() {
    val otherFacilityId = insertFacility()

    every { user.facilityRoles } returns
        mapOf(facilityId to Role.Manager, otherFacilityId to Role.Contributor)

    insertAccession(facilityId = otherFacilityId, treesCollectedFrom = 3)

    val expected = listOf(SearchValuesResult("1"), SearchValuesResult("2"), SearchValuesResult("3"))

    val actual =
        searchService.fetchValues(
            rootPrefix,
            plantsCollectedFromField,
            mapOf(rootPrefix to NoConditionNode()),
        )

    assertEquals(expected, actual)
  }
}
