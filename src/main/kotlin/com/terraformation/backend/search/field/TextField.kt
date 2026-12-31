package com.terraformation.backend.search.field

import com.terraformation.backend.db.collation
import com.terraformation.backend.db.likeFuzzy
import com.terraformation.backend.db.unaccent
import com.terraformation.backend.i18n.currentLocale
import com.terraformation.backend.search.FieldNode
import com.terraformation.backend.search.SearchFilterType
import com.terraformation.backend.search.SearchTable
import java.util.EnumSet
import org.jooq.Condition
import org.jooq.Field
import org.jooq.impl.DSL

/**
 * Search field for arbitrary text values. This does not differentiate between short values such as
 * a person's name and longer values such as notes.
 */
class TextField(
    override val fieldName: String,
    override val getDatabaseField: DatabaseFieldSupplier<String>,
    override val table: SearchTable,
    val collation: String? = null,
) : SingleColumnSearchField<String>() {
  override val localize: Boolean
    get() = false

  override val supportedFilterTypes: Set<SearchFilterType>
    get() = EnumSet.of(SearchFilterType.Exact, SearchFilterType.Fuzzy, SearchFilterType.PhraseMatch)

  override fun getCondition(fieldNode: FieldNode): Condition {
    val nonNullValues = fieldNode.values.filterNotNull()

    return when (fieldNode.type) {
      SearchFilterType.Partial ->
          DSL.or(
              listOfNotNull(if (fieldNode.values.any { it == null }) databaseField.isNull else null)
                  .plus(
                      nonNullValues.map { value ->
                        DSL.lower(collatedDatabaseField)
                            .unaccent()
                            .contains(DSL.lower(value).unaccent())
                      }
                  )
          )
      SearchFilterType.Exact ->
          DSL.or(
              listOfNotNull(if (fieldNode.values.any { it == null }) databaseField.isNull else null)
                  .plus(
                      nonNullValues.map {
                        DSL.lower(collatedDatabaseField).unaccent().eq(DSL.lower(it).unaccent())
                      }
                  )
          )
      SearchFilterType.PartialOrFuzzy,
      SearchFilterType.Fuzzy ->
          DSL.or(
              fieldNode.values.map { value ->
                if (value != null) {
                  collatedDatabaseField.unaccent().likeFuzzy(value)
                } else {
                  databaseField.isNull
                }
              }
          )
      SearchFilterType.PhraseMatch ->
          DSL.or(
              listOfNotNull(if (fieldNode.values.any { it == null }) databaseField.isNull else null)
                  .plus(phraseMatchCondition(nonNullValues, collatedDatabaseField))
          )
      SearchFilterType.Range ->
          throw IllegalArgumentException("Range search not supported for text fields")
    }
  }

  override val orderByField: Field<*>
    get() = databaseField.collate(currentLocale().collation)

  // Text fields are always raw.
  override fun raw(): SearchField? = null

  override fun withTable(newTable: SearchTable): SearchField {
    return TextField(fieldName, getDatabaseField, newTable, collation)
  }

  private val collatedDatabaseField = collation?.let { databaseField.collate(it) } ?: databaseField
}
