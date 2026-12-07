package com.terraformation.backend.search.table

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.db.accelerator.tables.references.APPLICATIONS
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.tables.references.BOTANICAL_COUNTRIES
import com.terraformation.backend.db.default_schema.tables.references.COUNTRIES
import com.terraformation.backend.db.default_schema.tables.references.COUNTRY_SUBDIVISIONS
import com.terraformation.backend.db.default_schema.tables.references.FACILITIES
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATIONS
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATION_INTERNAL_TAGS
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATION_USERS
import com.terraformation.backend.db.default_schema.tables.references.PROJECTS
import com.terraformation.backend.db.default_schema.tables.references.PROJECT_SPECIES
import com.terraformation.backend.db.default_schema.tables.references.SEED_FUND_REPORTS
import com.terraformation.backend.db.default_schema.tables.references.SPECIES
import com.terraformation.backend.db.nursery.tables.references.BATCHES
import com.terraformation.backend.db.nursery.tables.references.INVENTORIES
import com.terraformation.backend.db.nursery.tables.references.WITHDRAWAL_SUMMARIES
import com.terraformation.backend.db.tracking.tables.references.DRAFT_PLANTING_SITES
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITE_SUMMARIES
import com.terraformation.backend.search.SearchTable
import com.terraformation.backend.search.SublistField
import com.terraformation.backend.search.field.SearchField
import com.terraformation.backend.search.field.column
import org.jooq.Condition
import org.jooq.Record
import org.jooq.Table
import org.jooq.TableField
import org.jooq.impl.DSL

class OrganizationsTable(tables: SearchTables) : SearchTable() {
  override val primaryKey: TableField<out Record, out Any?>
    get() = ORGANIZATIONS.ID

  override val sublists: List<SublistField> by lazy {
    with(tables) {
      listOf(
          batches.asMultiValueSublist("batches", ORGANIZATIONS.ID, BATCHES.ORGANIZATION_ID),
          botanicalCountries.asSingleValueSublist(
              "botanicalCountry",
              ORGANIZATIONS.BOTANICAL_COUNTRY_CODE,
              BOTANICAL_COUNTRIES.LEVEL3_CODE,
          ),
          countries.asSingleValueSublist("country", ORGANIZATIONS.COUNTRY_CODE, COUNTRIES.CODE),
          countrySubdivisions.asSingleValueSublist(
              "countrySubdivision",
              ORGANIZATIONS.COUNTRY_SUBDIVISION_CODE,
              COUNTRY_SUBDIVISIONS.CODE,
          ),
          draftPlantingSites.asMultiValueSublist(
              "draftPlantingSites",
              ORGANIZATIONS.ID,
              DRAFT_PLANTING_SITES.ORGANIZATION_ID,
          ),
          facilities.asMultiValueSublist(
              "facilities",
              ORGANIZATIONS.ID,
              FACILITIES.ORGANIZATION_ID,
          ),
          organizationInternalTags.asMultiValueSublist(
              "internalTags",
              ORGANIZATIONS.ID,
              ORGANIZATION_INTERNAL_TAGS.ORGANIZATION_ID,
          ),
          inventories.asMultiValueSublist(
              "inventories",
              ORGANIZATIONS.ID,
              INVENTORIES.ORGANIZATION_ID,
          ),
          mediaFiles.asMultiValueSublist(
              "mediaFiles",
              ORGANIZATIONS.ID,
              mediaFiles.organizationIdColumn,
          ),
          organizationUsers.asMultiValueSublist(
              "members",
              ORGANIZATIONS.ID,
              ORGANIZATION_USERS.ORGANIZATION_ID,
          ),
          nurseryWithdrawals.asMultiValueSublist(
              "nurseryWithdrawals",
              ORGANIZATIONS.ID,
              WITHDRAWAL_SUMMARIES.ORGANIZATION_ID,
          ),
          plantingSites.asMultiValueSublist(
              "plantingSites",
              ORGANIZATIONS.ID,
              PLANTING_SITE_SUMMARIES.ORGANIZATION_ID,
          ),
          projects.asMultiValueSublist("projects", ORGANIZATIONS.ID, PROJECTS.ORGANIZATION_ID),
          projectSpecies.asMultiValueSublist(
              "projectSpecies",
              ORGANIZATIONS.ID,
              PROJECT_SPECIES.ORGANIZATION_ID,
          ),
          seedFundReports.asMultiValueSublist(
              "seedFundReports",
              ORGANIZATIONS.ID,
              SEED_FUND_REPORTS.ORGANIZATION_ID,
          ),
          species.asMultiValueSublist("species", ORGANIZATIONS.ID, SPECIES.ORGANIZATION_ID),
      )
    }
  }

  override val fields: List<SearchField> =
      listOf(
          textField("countryCode", ORGANIZATIONS.COUNTRY_CODE),
          textField("countrySubdivisionCode", ORGANIZATIONS.COUNTRY_SUBDIVISION_CODE),
          timestampField("createdTime", ORGANIZATIONS.CREATED_TIME),
          idWrapperField("id", ORGANIZATIONS.ID) { OrganizationId(it) },
          textField("name", ORGANIZATIONS.NAME),
          zoneIdField("timeZone", ORGANIZATIONS.TIME_ZONE),
      )

  override fun conditionForVisibility(table: Table<*>): Condition {
    val acceleratorCondition =
        if (currentUser().canReadAllAcceleratorDetails()) {
          DSL.exists(
              DSL.selectOne()
                  .from(PROJECTS)
                  .leftJoin(APPLICATIONS)
                  .on(PROJECTS.ID.eq(APPLICATIONS.PROJECT_ID))
                  .where(PROJECTS.ORGANIZATION_ID.eq(table.column(ORGANIZATIONS.ID)))
                  .and(PROJECTS.PHASE_ID.isNotNull.or(APPLICATIONS.ID.isNotNull)),
          )
        } else {
          null
        }

    return DSL.or(
        listOfNotNull(
            table.column(ORGANIZATIONS.ID).`in`(currentUser().organizationRoles.keys),
            acceleratorCondition,
        ),
    )
  }
}
