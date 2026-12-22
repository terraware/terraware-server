package com.terraformation.backend.search.table

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.db.default_schema.tables.references.COUNTRIES
import com.terraformation.backend.db.default_schema.tables.references.FACILITIES
import com.terraformation.backend.db.default_schema.tables.references.PROJECTS
import com.terraformation.backend.db.default_schema.tables.references.SPECIES
import com.terraformation.backend.db.default_schema.tables.references.SUB_LOCATIONS
import com.terraformation.backend.db.seedbank.AccessionId
import com.terraformation.backend.db.seedbank.AccessionState
import com.terraformation.backend.db.seedbank.tables.Accessions
import com.terraformation.backend.db.seedbank.tables.references.ACCESSIONS
import com.terraformation.backend.db.seedbank.tables.references.ACCESSION_COLLECTORS
import com.terraformation.backend.db.seedbank.tables.references.BAGS
import com.terraformation.backend.db.seedbank.tables.references.GEOLOCATIONS
import com.terraformation.backend.db.seedbank.tables.references.VIABILITY_TESTS
import com.terraformation.backend.db.seedbank.tables.references.WITHDRAWALS
import com.terraformation.backend.i18n.currentLocale
import com.terraformation.backend.search.FieldNode
import com.terraformation.backend.search.SearchTable
import com.terraformation.backend.search.SublistField
import com.terraformation.backend.search.field.AgeField
import com.terraformation.backend.search.field.SearchField
import com.terraformation.backend.search.field.column
import com.terraformation.backend.search.field.columnSupplier
import com.terraformation.backend.seedbank.db.AccessionAttentionFields
import com.terraformation.backend.seedbank.model.AccessionActive
import com.terraformation.backend.seedbank.model.toActiveEnum
import java.time.Clock
import java.util.Locale
import java.util.ResourceBundle
import java.util.concurrent.ConcurrentHashMap
import org.jooq.Condition
import org.jooq.Field
import org.jooq.OrderField
import org.jooq.Record
import org.jooq.Table
import org.jooq.TableField
import org.jooq.impl.DSL

class AccessionsTable(private val tables: SearchTables, private val clock: Clock) : SearchTable() {
  private val attentionFields = AccessionAttentionFields(clock)

  override val primaryKey: TableField<out Record, out Any?>
    get() = ACCESSIONS.ID

  override val sublists: List<SublistField> by lazy {
    with(tables) {
      listOf(
          countries.asSingleValueSublist(
              "collectionSiteCountry",
              ACCESSIONS.COLLECTION_SITE_COUNTRY_CODE,
              COUNTRIES.CODE,
          ),
          accessionCollectors.asMultiValueSublist(
              "collectors",
              ACCESSIONS.ID,
              ACCESSION_COLLECTORS.ACCESSION_ID,
          ),
          bags.asMultiValueSublist("bags", ACCESSIONS.ID, BAGS.ACCESSION_ID),
          facilities.asSingleValueSublist("facility", ACCESSIONS.FACILITY_ID, FACILITIES.ID),
          geolocations.asMultiValueSublist(
              "geolocations",
              ACCESSIONS.ID,
              GEOLOCATIONS.ACCESSION_ID,
          ),
          projects.asSingleValueSublist("project", ACCESSIONS.PROJECT_ID, PROJECTS.ID),
          species.asSingleValueSublist("species", ACCESSIONS.SPECIES_ID, SPECIES.ID),
          subLocations.asSingleValueSublist(
              "subLocation",
              ACCESSIONS.SUB_LOCATION_ID,
              SUB_LOCATIONS.ID,
          ),
          viabilityTests.asMultiValueSublist(
              "viabilityTests",
              ACCESSIONS.ID,
              VIABILITY_TESTS.ACCESSION_ID,
          ),
          withdrawals.asMultiValueSublist(
              "withdrawals",
              ACCESSIONS.ID,
              WITHDRAWALS.ACCESSION_ID,
          ),
      )
    }
  }

  // This needs to be lazy-initialized because aliasField() references the list of sublists
  override val fields: List<SearchField> by lazy {
    listOf(
        upperCaseTextField("accessionNumber", ACCESSIONS.NUMBER),
        ActiveField("active", this),
        ageField("ageMonths", ACCESSIONS.COLLECTED_DATE, AgeField.MonthGranularity, clock),
        ageField("ageYears", ACCESSIONS.COLLECTED_DATE, AgeField.YearGranularity, clock),
        booleanField("aging") { DSL.field(attentionFields.aging(it as Accessions)) },
        aliasField("bagNumber", "bags_number"),
        dateField("collectedDate", ACCESSIONS.COLLECTED_DATE),
        timestampField("collectedTime", ACCESSIONS.COLLECTED_TIME),
        textField("collectionSiteCity", ACCESSIONS.COLLECTION_SITE_CITY),
        textField("collectionSiteCountryCode", ACCESSIONS.COLLECTION_SITE_COUNTRY_CODE),
        textField(
            "collectionSiteCountrySubdivision",
            ACCESSIONS.COLLECTION_SITE_COUNTRY_SUBDIVISION,
        ),
        textField("collectionSiteLandowner", ACCESSIONS.COLLECTION_SITE_LANDOWNER),
        textField(
            "collectionSiteName",
            ACCESSIONS.COLLECTION_SITE_NAME,
            collation = "en-x-icu",
        ),
        textField("collectionSiteNotes", ACCESSIONS.COLLECTION_SITE_NOTES),
        enumField("collectionSource", ACCESSIONS.COLLECTION_SOURCE_ID),
        timestampField("createdTime", ACCESSIONS.CREATED_TIME),
        dateField("dryingEndDate", ACCESSIONS.DRYING_END_DATE),
        longField("estimatedCount", ACCESSIONS.EST_SEED_COUNT),
        *weightFields(
            "estimatedWeight",
            ACCESSIONS.EST_WEIGHT_QUANTITY,
            ACCESSIONS.EST_WEIGHT_UNITS_ID,
            ACCESSIONS.EST_WEIGHT_GRAMS,
        ),
        idWrapperField("id", ACCESSIONS.ID) { AccessionId(it) },
        booleanField("missingSpecies") {
          DSL.field(attentionFields.missingSpecies(it as Accessions))
        },
        textField("plantId", ACCESSIONS.FOUNDER_ID),
        integerField("plantsCollectedFrom", ACCESSIONS.TREES_COLLECTED_FROM),
        textField("processingNotes", ACCESSIONS.PROCESSING_NOTES),
        dateField("receivedDate", ACCESSIONS.RECEIVED_DATE),
        *weightFields(
            "remaining",
            ACCESSIONS.REMAINING_QUANTITY,
            ACCESSIONS.REMAINING_UNITS_ID,
            ACCESSIONS.REMAINING_GRAMS,
        ),
        enumField("source", ACCESSIONS.DATA_SOURCE_ID),
        aliasField("speciesName", "species_scientificName"),
        dateField("stageStartDate") { attentionFields.stageStartDate(it as Accessions) },
        booleanField("stalled") { DSL.field(attentionFields.stalled(it as Accessions)) },
        enumField("state", ACCESSIONS.STATE_ID),
        integerField("totalViabilityPercent", ACCESSIONS.TOTAL_VIABILITY_PERCENT),
        longField("totalWithdrawnCount", ACCESSIONS.TOTAL_WITHDRAWN_COUNT),
        *weightFields(
            "totalWithdrawnWeight",
            ACCESSIONS.TOTAL_WITHDRAWN_WEIGHT_QUANTITY,
            ACCESSIONS.TOTAL_WITHDRAWN_WEIGHT_UNITS_ID,
            ACCESSIONS.TOTAL_WITHDRAWN_WEIGHT_GRAMS,
        ),
        booleanField("uncounted") { DSL.field(attentionFields.uncounted(it as Accessions)) },
        aliasField("withdrawalDate", "withdrawals_date"),
        aliasField("withdrawalDestination", "withdrawals_destination"),
        aliasField("withdrawalGrams", "withdrawals_grams"),
        aliasField("withdrawalNotes", "withdrawals_notes"),
        aliasField("withdrawalPurpose", "withdrawals_purpose"),
        aliasField("withdrawalQuantity", "withdrawals_quantity"),
        aliasField("withdrawalUnits", "withdrawals_units"),
    )
  }

  override fun conditionForVisibility(table: Table<*>): Condition {
    return table.column(ACCESSIONS.FACILITY_ID).`in`(currentUser().facilityRoles.keys)
  }

  override val defaultOrderFields: List<OrderField<*>>
    get() = listOf(ACCESSIONS.NUMBER, ACCESSIONS.ID)

  /**
   * Implements the `active` field. This field doesn't actually exist in the database; it is derived
   * from the `state` field.
   */
  class ActiveField(
      override val fieldName: String,
      override val table: SearchTable,
      override val localize: Boolean = true,
  ) : SearchField {
    private val activeStrings = ConcurrentHashMap<Locale, String>()
    private val inactiveStrings = ConcurrentHashMap<Locale, String>()

    private val stateIdField: Field<AccessionState?> by lazy {
      columnSupplier(ACCESSIONS.STATE_ID)(table.fromTable)
    }

    override val selectFields
      get() = listOf(stateIdField)

    override val possibleValues = AccessionActive::class.java.enumConstants!!.map { "$it" }

    override fun getConditions(fieldNode: FieldNode): List<Condition> {
      val values =
          fieldNode.values
              .filterNotNull()
              .map { stringValue ->
                when (stringValue) {
                  AccessionActive.Active.render() -> AccessionActive.Active
                  AccessionActive.Inactive.render() -> AccessionActive.Inactive
                  else -> throw IllegalArgumentException("Unrecognized value $stringValue")
                }
              }
              .toSet()

      // Asking for all possible values or none at all? Filter is a no-op.
      return if (values.isEmpty() || values.size == AccessionActive.entries.size) {
        emptyList()
      } else {
        // Filter for all the states that map to a requested active value.
        val states = AccessionState.entries.filter { it.toActiveEnum() in values }
        listOf(stateIdField.`in`(states))
      }
    }

    override fun computeValue(record: Record): String? {
      return record[stateIdField]?.toActiveEnum()?.render()
    }

    override val orderByField: Field<*>
      get() =
          DSL.case_(stateIdField)
              .mapValues(AccessionState.entries.associateWith { it?.toActiveEnum()?.render() })

    override fun raw(): SearchField? {
      return if (localize) {
        ActiveField(rawFieldName(), table, false)
      } else {
        null
      }
    }

    override fun withTable(newTable: SearchTable): SearchField {
      return ActiveField(fieldName, newTable, localize)
    }

    override fun toString() = fieldName

    override fun hashCode() = fieldName.hashCode()

    override fun equals(other: Any?) = other is ActiveField && other.fieldName == fieldName

    private fun AccessionActive.render(): String {
      return if (localize) {
        val locale = currentLocale()
        val stringMap =
            when (this) {
              AccessionActive.Active -> activeStrings
              AccessionActive.Inactive -> inactiveStrings
            }

        return stringMap.getOrPut(locale) {
          ResourceBundle.getBundle("i18n.Messages", locale).getString("accessionState.$this")
        }
      } else {
        "$this"
      }
    }
  }
}
