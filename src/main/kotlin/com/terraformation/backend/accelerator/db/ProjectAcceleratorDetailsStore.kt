package com.terraformation.backend.accelerator.db

import com.terraformation.backend.accelerator.event.ParticipantProjectFileNamingUpdatedEvent
import com.terraformation.backend.accelerator.event.ProjectPhaseUpdatedEvent
import com.terraformation.backend.accelerator.model.IndicatorProgressModel
import com.terraformation.backend.accelerator.model.ProjectAcceleratorDetailsModel
import com.terraformation.backend.accelerator.model.ProjectAcceleratorVariableValuesModel
import com.terraformation.backend.accelerator.model.TRACKED_ACCUMULATED_INDICATORS
import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.event.ProjectUpdatedEvent
import com.terraformation.backend.customer.event.ProjectUpdatedEventValues
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.ProjectNotFoundException
import com.terraformation.backend.db.accelerator.AutoCalculatedIndicator
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_ACCELERATOR_DETAILS
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.tables.records.ProjectLandUseModelTypesRecord
import com.terraformation.backend.db.default_schema.tables.references.PROJECTS
import com.terraformation.backend.db.default_schema.tables.references.PROJECT_LAND_USE_MODEL_TYPES
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_REPORTS
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_REPORT_AUTO_CALCULATED_INDICATORS
import jakarta.inject.Named
import java.math.BigDecimal
import java.net.URI
import java.time.InstantSource
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL
import org.springframework.context.ApplicationEventPublisher

@Named
class ProjectAcceleratorDetailsStore(
    private val clock: InstantSource,
    private val dslContext: DSLContext,
    private val eventPublisher: ApplicationEventPublisher,
    private val parentFetcher: ParentFetcher,
) {
  /**
   * Returns the accelerator details for a project. If the project doesn't have any details yet,
   * returns a model with just the non-accelerator-specific fields populated.
   */
  fun fetchOneById(
      projectId: ProjectId,
      variableValuesModel: ProjectAcceleratorVariableValuesModel,
  ): ProjectAcceleratorDetailsModel {
    requirePermissions { readProjectAcceleratorDetails(projectId) }

    return fetchOneByIdOrNull(projectId, variableValuesModel)
        ?: throw ProjectNotFoundException(projectId)
  }

  /**
   * Returns the accelerator details for every project. If the project doesn't have any details yet,
   * returns a model with just the non-accelerator-specific fields populated.
   */
  fun fetch(
      condition: Condition,
      filterFn: (ProjectId) -> Boolean = { projectId ->
        currentUser().canReadProjectAcceleratorDetails(projectId)
      },
      projectVariableValues: (ProjectId) -> ProjectAcceleratorVariableValuesModel,
  ): List<ProjectAcceleratorDetailsModel> {
    return dslContext
        .select(
            PROJECT_ACCELERATOR_DETAILS.asterisk(),
            PROJECTS.ID,
            PROJECTS.PHASE_ID,
            projectProgressMultiset,
        )
        .from(PROJECTS)
        .leftJoin(PROJECT_ACCELERATOR_DETAILS)
        .on(PROJECTS.ID.eq(PROJECT_ACCELERATOR_DETAILS.PROJECT_ID))
        .where(condition)
        .filter { filterFn(it[PROJECTS.ID]!!) }
        .map {
          ProjectAcceleratorDetailsModel.of(
              it,
              projectProgressMultiset,
              projectVariableValues(it[PROJECTS.ID]!!),
          )
        }
  }

  fun update(
      projectId: ProjectId,
      variableValues: ProjectAcceleratorVariableValuesModel,
      applyFunc: (ProjectAcceleratorDetailsModel) -> ProjectAcceleratorDetailsModel,
  ) {
    requirePermissions { updateProjectAcceleratorDetails(projectId) }

    val existing = fetchOneById(projectId, variableValues)
    val updated = applyFunc(existing)

    require(
        updated.phase == null ||
            (updated.fileNaming != null &&
                updated.dropboxFolderPath != null &&
                updated.googleFolderUrl != null),
    ) {
      "If phase is selected, file naming, dropbox folder path, and Google folder URL must be set."
    }

    val dropboxFolderPath: String?
    val googleFolderUrl: URI?

    if (currentUser().canUpdateProjectDocumentSettings(projectId)) {
      dropboxFolderPath = updated.dropboxFolderPath
      googleFolderUrl = updated.googleFolderUrl
    } else {
      dropboxFolderPath = existing.dropboxFolderPath
      googleFolderUrl = existing.googleFolderUrl
    }

    dslContext.transaction { _ ->
      with(PROJECT_ACCELERATOR_DETAILS) {
        dslContext
            .insertInto(this)
            .set(ANNUAL_CARBON, updated.annualCarbon)
            .set(APPLICATION_REFORESTABLE_LAND, updated.applicationReforestableLand)
            .set(CARBON_CAPACITY, updated.carbonCapacity)
            .set(CONFIRMED_REFORESTABLE_LAND, updated.confirmedReforestableLand)
            .set(DEAL_DESCRIPTION, updated.dealDescription)
            .set(DEAL_NAME, updated.dealName)
            .set(DEAL_STAGE_ID, updated.dealStage)
            .set(DROPBOX_FOLDER_PATH, dropboxFolderPath)
            .set(FAILURE_RISK, updated.failureRisk)
            .set(FILE_NAMING, updated.fileNaming)
            .set(GOOGLE_FOLDER_URL, googleFolderUrl)
            .set(HUBSPOT_URL, updated.hubSpotUrl)
            .set(INVESTMENT_THESIS, updated.investmentThesis)
            .set(MAX_CARBON_ACCUMULATION, updated.maxCarbonAccumulation)
            .set(MIN_CARBON_ACCUMULATION, updated.minCarbonAccumulation)
            .set(NUM_COMMUNITIES, updated.numCommunities)
            .set(NUM_NATIVE_SPECIES, updated.numNativeSpecies)
            .set(PER_HECTARE_BUDGET, updated.perHectareBudget)
            .set(PIPELINE_ID, updated.pipeline)
            .set(PLANTING_SITES_CQL, updated.plantingSitesCql)
            .set(PROJECT_BOUNDARIES_CQL, updated.projectBoundariesCql)
            .set(PROJECT_ID, projectId)
            .set(TOTAL_CARBON, updated.totalCarbon)
            .set(TOTAL_EXPANSION_POTENTIAL, updated.totalExpansionPotential)
            .set(WHAT_NEEDS_TO_BE_TRUE, updated.whatNeedsToBeTrue)
            .onConflict(PROJECT_ID)
            .doUpdate()
            .set(ANNUAL_CARBON, updated.annualCarbon)
            .set(APPLICATION_REFORESTABLE_LAND, updated.applicationReforestableLand)
            .set(CARBON_CAPACITY, updated.carbonCapacity)
            .set(CONFIRMED_REFORESTABLE_LAND, updated.confirmedReforestableLand)
            .set(DEAL_DESCRIPTION, updated.dealDescription)
            .set(DEAL_NAME, updated.dealName)
            .set(DEAL_STAGE_ID, updated.dealStage)
            .set(DROPBOX_FOLDER_PATH, dropboxFolderPath)
            .set(FAILURE_RISK, updated.failureRisk)
            .set(FILE_NAMING, updated.fileNaming)
            .set(GOOGLE_FOLDER_URL, googleFolderUrl)
            .set(HUBSPOT_URL, updated.hubSpotUrl)
            .set(INVESTMENT_THESIS, updated.investmentThesis)
            .set(MAX_CARBON_ACCUMULATION, updated.maxCarbonAccumulation)
            .set(MIN_CARBON_ACCUMULATION, updated.minCarbonAccumulation)
            .set(NUM_COMMUNITIES, updated.numCommunities)
            .set(NUM_NATIVE_SPECIES, updated.numNativeSpecies)
            .set(PER_HECTARE_BUDGET, updated.perHectareBudget)
            .set(PIPELINE_ID, updated.pipeline)
            .set(PLANTING_SITES_CQL, updated.plantingSitesCql)
            .set(PROJECT_BOUNDARIES_CQL, updated.projectBoundariesCql)
            .set(TOTAL_CARBON, updated.totalCarbon)
            .set(TOTAL_EXPANSION_POTENTIAL, updated.totalExpansionPotential)
            .set(WHAT_NEEDS_TO_BE_TRUE, updated.whatNeedsToBeTrue)
            .execute()
      }

      with(PROJECTS) {
        dslContext
            .update(PROJECTS)
            .set(COUNTRY_CODE, updated.countryCode)
            .set(MODIFIED_BY, currentUser().userId)
            .set(MODIFIED_TIME, clock.instant())
            .set(PHASE_ID, updated.phase)
            .where(ID.eq(projectId))
            .execute()
      }

      if (existing.phase != updated.phase) {
        eventPublisher.publishEvent(ProjectPhaseUpdatedEvent(projectId, updated.phase))
      }

      if (existing.countryCode != updated.countryCode) {
        eventPublisher.publishEvent(
            ProjectUpdatedEvent(
                changedFrom = ProjectUpdatedEventValues(countryCode = existing.countryCode),
                changedTo = ProjectUpdatedEventValues(countryCode = updated.countryCode),
                organizationId =
                    parentFetcher.getOrganizationId(projectId)
                        ?: throw ProjectNotFoundException(projectId),
                projectId = projectId,
            ),
        )
      }

      if (existing.landUseModelTypes != updated.landUseModelTypes) {
        with(PROJECT_LAND_USE_MODEL_TYPES) {
          dslContext.deleteFrom(this).where(PROJECT_ID.eq(projectId)).execute()

          dslContext
              .insertInto(this)
              .set(updated.landUseModelTypes.map { ProjectLandUseModelTypesRecord(projectId, it) })
              .execute()
        }
      }

      if (existing.fileNaming != updated.fileNaming) {
        eventPublisher.publishEvent(ParticipantProjectFileNamingUpdatedEvent(projectId))
      }
    }
  }

  private fun fetchOneByIdOrNull(
      projectId: ProjectId,
      variableValues: ProjectAcceleratorVariableValuesModel,
  ): ProjectAcceleratorDetailsModel? {
    return fetch(PROJECTS.ID.eq(projectId)) { variableValues }.firstOrNull()
  }

  private val projectProgressMultiset: Field<List<IndicatorProgressModel>>
    get() {
      val progressField =
          DSL.if_(
              PUBLISHED_REPORT_AUTO_CALCULATED_INDICATORS.AUTO_CALCULATED_INDICATOR_ID.eq(
                  AutoCalculatedIndicator.SpeciesPlanted,
              ),
              DSL.max(PUBLISHED_REPORT_AUTO_CALCULATED_INDICATORS.VALUE),
              DSL.sum(PUBLISHED_REPORT_AUTO_CALCULATED_INDICATORS.VALUE)
                  .cast(BigDecimal::class.java),
          )
      return DSL.multiset(
              DSL.select(
                      PUBLISHED_REPORT_AUTO_CALCULATED_INDICATORS.AUTO_CALCULATED_INDICATOR_ID,
                      progressField,
                  )
                  .from(PUBLISHED_REPORT_AUTO_CALCULATED_INDICATORS)
                  .join(PUBLISHED_REPORTS)
                  .on(
                      PUBLISHED_REPORT_AUTO_CALCULATED_INDICATORS.REPORT_ID.eq(
                          PUBLISHED_REPORTS.REPORT_ID,
                      ),
                  )
                  .where(PUBLISHED_REPORTS.PROJECT_ID.eq(PROJECTS.ID))
                  .and(
                      PUBLISHED_REPORT_AUTO_CALCULATED_INDICATORS.AUTO_CALCULATED_INDICATOR_ID.`in`(
                          TRACKED_ACCUMULATED_INDICATORS,
                      ),
                  )
                  .groupBy(PUBLISHED_REPORT_AUTO_CALCULATED_INDICATORS.AUTO_CALCULATED_INDICATOR_ID)
                  .orderBy(
                      PUBLISHED_REPORT_AUTO_CALCULATED_INDICATORS.AUTO_CALCULATED_INDICATOR_ID,
                  ),
          )
          .convertFrom { results ->
            results.map { record ->
              IndicatorProgressModel(
                  indicator =
                      record[
                          PUBLISHED_REPORT_AUTO_CALCULATED_INDICATORS
                              .AUTO_CALCULATED_INDICATOR_ID]!!,
                  progress = record[progressField] ?: BigDecimal.ZERO,
              )
            }
          }
    }
}
