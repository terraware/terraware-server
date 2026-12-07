package com.terraformation.backend.search.table

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.db.accelerator.tables.references.APPLICATIONS
import com.terraformation.backend.db.accelerator.tables.references.EVENTS
import com.terraformation.backend.db.accelerator.tables.references.EVENT_PROJECTS
import com.terraformation.backend.db.accelerator.tables.references.PARTICIPANT_PROJECT_SPECIES
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_ACCELERATOR_DETAILS
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_DELIVERABLES
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_MODULES
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_VARIABLES
import com.terraformation.backend.db.accelerator.tables.references.REPORTS
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.tables.references.BOTANICAL_COUNTRIES
import com.terraformation.backend.db.default_schema.tables.references.COUNTRIES
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATIONS
import com.terraformation.backend.db.default_schema.tables.references.PROJECTS
import com.terraformation.backend.db.default_schema.tables.references.PROJECT_INTERNAL_USERS
import com.terraformation.backend.db.default_schema.tables.references.PROJECT_LAND_USE_MODEL_TYPES
import com.terraformation.backend.db.default_schema.tables.references.PROJECT_SPECIES
import com.terraformation.backend.db.docprod.tables.references.DOCUMENTS
import com.terraformation.backend.db.nursery.tables.references.BATCHES
import com.terraformation.backend.db.seedbank.tables.references.ACCESSIONS
import com.terraformation.backend.db.tracking.tables.references.DRAFT_PLANTING_SITES
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITE_SUMMARIES
import com.terraformation.backend.search.SearchTable
import com.terraformation.backend.search.SublistField
import com.terraformation.backend.search.field.SearchField
import com.terraformation.backend.search.field.column
import org.jooq.Condition
import org.jooq.OrderField
import org.jooq.Record
import org.jooq.Table
import org.jooq.TableField
import org.jooq.impl.DSL

class ProjectsTable(tables: SearchTables) : SearchTable() {
  override val primaryKey: TableField<out Record, out Any?>
    get() = PROJECTS.ID

  override val sublists: List<SublistField> by lazy {
    with(tables) {
      listOf(
          acceleratorReports.asMultiValueSublist(
              "acceleratorReports",
              PROJECTS.ID,
              REPORTS.PROJECT_ID,
          ),
          accessions.asMultiValueSublist("accessions", PROJECTS.ID, ACCESSIONS.PROJECT_ID),
          applications.asSingleValueSublist("application", PROJECTS.ID, APPLICATIONS.PROJECT_ID),
          batches.asMultiValueSublist("batches", PROJECTS.ID, BATCHES.PROJECT_ID),
          botanicalCountries.asSingleValueSublist(
              "botanicalCountry",
              PROJECTS.BOTANICAL_COUNTRY_CODE,
              BOTANICAL_COUNTRIES.LEVEL3_CODE,
          ),
          countries.asSingleValueSublist("country", PROJECTS.COUNTRY_CODE, COUNTRIES.CODE),
          documents.asMultiValueSublist("documents", PROJECTS.ID, DOCUMENTS.PROJECT_ID),
          draftPlantingSites.asMultiValueSublist(
              "draftPlantingSites",
              PROJECTS.ID,
              DRAFT_PLANTING_SITES.PROJECT_ID,
          ),
          events.asMultiValueSublist("events") { thisTable, otherTable ->
            eventsCondition(thisTable, otherTable)
          },
          organizations.asSingleValueSublist(
              "organization",
              PROJECTS.ORGANIZATION_ID,
              ORGANIZATIONS.ID,
          ),
          participantProjectSpecies.asMultiValueSublist(
              "participantProjectSpecies",
              PROJECTS.ID,
              PARTICIPANT_PROJECT_SPECIES.PROJECT_ID,
          ),
          plantingSites.asMultiValueSublist(
              "plantingSites",
              PROJECTS.ID,
              PLANTING_SITE_SUMMARIES.PROJECT_ID,
          ),
          projectAcceleratorDetails.asSingleValueSublist(
              "acceleratorDetails",
              PROJECTS.ID,
              PROJECT_ACCELERATOR_DETAILS.PROJECT_ID,
          ),
          projectDeliverables.asMultiValueSublist(
              "projectDeliverables",
              PROJECTS.ID,
              PROJECT_DELIVERABLES.PROJECT_ID,
          ),
          projectInternalUsers.asMultiValueSublist(
              "internalUsers",
              PROJECTS.ID,
              PROJECT_INTERNAL_USERS.PROJECT_ID,
          ),
          projectLandUseModelTypes.asMultiValueSublist(
              "landUseModelTypes",
              PROJECTS.ID,
              PROJECT_LAND_USE_MODEL_TYPES.PROJECT_ID,
          ),
          projectModules.asMultiValueSublist(
              "projectModules",
              PROJECTS.ID,
              PROJECT_MODULES.PROJECT_ID,
          ),
          projectSpecies.asMultiValueSublist(
              "projectSpecies",
              PROJECTS.ID,
              PROJECT_SPECIES.PROJECT_ID,
          ),
          projectVariables.asMultiValueSublist(
              "variables",
              PROJECTS.ID,
              PROJECT_VARIABLES.PROJECT_ID,
          ),
      )
    }
  }

  override val fields: List<SearchField> =
      listOf(
          timestampField("createdTime", PROJECTS.CREATED_TIME),
          textField("description", PROJECTS.DESCRIPTION),
          idWrapperField("id", PROJECTS.ID) { ProjectId(it) },
          timestampField("modifiedTime", PROJECTS.MODIFIED_TIME),
          textField("name", PROJECTS.NAME),
          enumField("phase", PROJECTS.PHASE_ID),
      )

  override fun conditionForVisibility(table: Table<*>): Condition {
    val projects2 = PROJECTS.`as`("projects2")
    val acceleratorCondition =
        if (currentUser().canReadAllAcceleratorDetails()) {
          table
              .column(PROJECTS.PHASE_ID)
              .isNotNull
              .or(
                  DSL.exists(
                      DSL.selectOne()
                          .from(projects2)
                          .leftJoin(APPLICATIONS)
                          .on(projects2.ID.eq(APPLICATIONS.PROJECT_ID))
                          .where(
                              projects2.ORGANIZATION_ID.eq(table.column(PROJECTS.ORGANIZATION_ID)),
                          )
                          .and(projects2.PHASE_ID.isNotNull.or(APPLICATIONS.PROJECT_ID.isNotNull)),
                  ),
              )
        } else {
          null
        }

    return DSL.or(
        listOfNotNull(
            table.column(PROJECTS.ORGANIZATION_ID).`in`(currentUser().organizationRoles.keys),
            acceleratorCondition,
        ),
    )
  }

  override val defaultOrderFields: List<OrderField<*>>
    get() = listOf(PROJECTS.ID)

  private fun eventsCondition(projectsTable: Table<*>, eventsTable: Table<*>): Condition =
      DSL.exists(
          DSL.selectOne()
              .from(EVENT_PROJECTS)
              .where(EVENT_PROJECTS.PROJECT_ID.eq(projectsTable.column(PROJECTS.ID)))
              .and(EVENT_PROJECTS.EVENT_ID.eq(eventsTable.column(EVENTS.ID))),
      )
}
