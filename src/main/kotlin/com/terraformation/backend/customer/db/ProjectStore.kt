package com.terraformation.backend.customer.db

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.event.ProjectCreatedEvent
import com.terraformation.backend.customer.event.ProjectDeletedEvent
import com.terraformation.backend.customer.event.ProjectDeletionStartedEvent
import com.terraformation.backend.customer.event.ProjectInternalUserAddedEvent
import com.terraformation.backend.customer.event.ProjectInternalUserRemovedEvent
import com.terraformation.backend.customer.event.ProjectRenamedEvent
import com.terraformation.backend.customer.event.ProjectRenamedEventValues
import com.terraformation.backend.customer.event.ProjectUpdatedEvent
import com.terraformation.backend.customer.event.ProjectUpdatedEventValues
import com.terraformation.backend.customer.model.ExistingProjectModel
import com.terraformation.backend.customer.model.NewProjectModel
import com.terraformation.backend.customer.model.ProjectInternalUserModel
import com.terraformation.backend.customer.model.ProjectModel
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.ProjectNameInUseException
import com.terraformation.backend.db.ProjectNotFoundException
import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.ProjectInternalRole
import com.terraformation.backend.db.default_schema.UserId
import com.terraformation.backend.db.default_schema.tables.daos.ProjectsDao
import com.terraformation.backend.db.default_schema.tables.pojos.ProjectInternalUsersRow
import com.terraformation.backend.db.default_schema.tables.pojos.ProjectsRow
import com.terraformation.backend.db.default_schema.tables.references.BOTANICAL_COUNTRIES
import com.terraformation.backend.db.default_schema.tables.references.COUNTRIES
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATIONS
import com.terraformation.backend.db.default_schema.tables.references.PROJECTS
import com.terraformation.backend.db.default_schema.tables.references.PROJECT_INTERNAL_USERS
import com.terraformation.backend.util.nullIfEquals
import jakarta.inject.Named
import java.time.InstantSource
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DuplicateKeyException

@Named
class ProjectStore(
    private val clock: InstantSource,
    private val dslContext: DSLContext,
    private val eventPublisher: ApplicationEventPublisher,
    private val parentFetcher: ParentFetcher,
    private val projectsDao: ProjectsDao,
) {
  fun fetchOneById(projectId: ProjectId): ExistingProjectModel {
    requirePermissions { readProject(projectId) }

    return projectsDao.fetchOneById(projectId)?.let { ProjectModel.of(it) }
        ?: throw ProjectNotFoundException(projectId)
  }

  fun fetchByOrganizationId(organizationId: OrganizationId): List<ExistingProjectModel> {
    requirePermissions { readOrganization(organizationId) }

    return projectsDao.fetchByOrganizationId(organizationId).map { ProjectModel.of(it) }
  }

  fun findAll(): List<ExistingProjectModel> {
    return projectsDao
        .fetchByOrganizationId(*currentUser().organizationRoles.keys.toTypedArray())
        .map { ProjectModel.of(it) }
  }

  fun findAllWithPhase(): List<ExistingProjectModel> {
    requirePermissions { readAllAcceleratorDetails() }

    return dslContext.selectFrom(PROJECTS).where(PROJECTS.PHASE_ID.isNotNull).fetch {
      ProjectModel.of(it)
    }
  }

  fun create(model: NewProjectModel): ProjectId {
    requirePermissions { createProject(model.organizationId) }

    validateBotanicalCountryCode(model.botanicalCountryCode)

    val row =
        ProjectsRow(
            botanicalCountryCode = model.botanicalCountryCode,
            countryCode = model.countryCode,
            createdBy = currentUser().userId,
            createdTime = clock.instant(),
            description = model.description,
            modifiedBy = currentUser().userId,
            modifiedTime = clock.instant(),
            name = model.name,
            organizationId = model.organizationId,
        )

    return dslContext.transactionResult { _ ->
      val existingProjects = projectsDao.fetchByOrganizationId(model.organizationId)

      try {
        projectsDao.insert(row)
      } catch (e: DuplicateKeyException) {
        throw ProjectNameInUseException(model.name)
      }

      val projectId = row.id!!

      eventPublisher.publishEvent(
          ProjectCreatedEvent(
              botanicalCountryCode = model.botanicalCountryCode,
              countryCode = model.countryCode,
              name = model.name,
              organizationId = model.organizationId,
              projectId = projectId,
          )
      )

      // If we are transitioning from 1 project to 2 projects, the existing project should inherit
      // the organization's location unless it already has its own.
      if (existingProjects.size == 1) {
        val existingProject = existingProjects.first()

        val orgLocation =
            with(ORGANIZATIONS) {
              dslContext
                  .select(BOTANICAL_COUNTRY_CODE, COUNTRY_CODE)
                  .from(ORGANIZATIONS)
                  .where(ID.eq(model.organizationId))
                  .fetchSingleInto(ORGANIZATIONS)
            }

        if (
            existingProject.botanicalCountryCode == null &&
                existingProject.countryCode == null &&
                orgLocation.botanicalCountryCode != null &&
                orgLocation.countryCode != null
        ) {
          update(existingProject.id!!) {
            it.copy(
                botanicalCountryCode = orgLocation.botanicalCountryCode,
                countryCode = orgLocation.countryCode,
            )
          }
        }
      }

      projectId
    }
  }

  fun delete(projectId: ProjectId) {
    requirePermissions { deleteProject(projectId) }

    val organizationId =
        parentFetcher.getOrganizationId(projectId) ?: throw ProjectNotFoundException(projectId)

    dslContext.transaction { _ ->
      eventPublisher.publishEvent(ProjectDeletionStartedEvent(projectId))

      projectsDao.deleteById(projectId)

      eventPublisher.publishEvent(
          ProjectDeletedEvent(organizationId = organizationId, projectId = projectId)
      )
    }
  }

  fun update(projectId: ProjectId, updateFunc: (ExistingProjectModel) -> ExistingProjectModel) {
    requirePermissions { updateProject(projectId) }

    updateWithoutPermissionCheck(projectId, updateFunc)
  }

  fun updateLocation(projectId: ProjectId, countryCode: String?, botanicalCountryCode: String?) {
    requirePermissions { updateProjectLocation(projectId) }

    val normalizedCountryCode = countryCode?.uppercase()
    validateCountryCode(normalizedCountryCode)

    updateWithoutPermissionCheck(projectId) {
      it.copy(botanicalCountryCode = botanicalCountryCode, countryCode = normalizedCountryCode)
    }
  }

  private fun updateWithoutPermissionCheck(
      projectId: ProjectId,
      updateFunc: (ExistingProjectModel) -> ExistingProjectModel,
  ) {
    val existing = fetchOneById(projectId)
    val updated = updateFunc(existing)

    validateBotanicalCountryCode(updated.botanicalCountryCode)

    dslContext.transaction { _ ->
      try {
        dslContext
            .update(PROJECTS)
            .set(PROJECTS.BOTANICAL_COUNTRY_CODE, updated.botanicalCountryCode)
            .set(PROJECTS.COUNTRY_CODE, updated.countryCode)
            .set(PROJECTS.DESCRIPTION, updated.description)
            .set(PROJECTS.MODIFIED_BY, currentUser().userId)
            .set(PROJECTS.MODIFIED_TIME, clock.instant())
            .set(PROJECTS.NAME, updated.name)
            .where(PROJECTS.ID.eq(projectId))
            .execute()
      } catch (e: DuplicateKeyException) {
        throw ProjectNameInUseException(updated.name)
      }

      if (existing.name != updated.name) {
        eventPublisher.publishEvent(
            ProjectRenamedEvent(
                changedFrom = ProjectRenamedEventValues(name = existing.name),
                changedTo = ProjectRenamedEventValues(name = updated.name),
                organizationId = existing.organizationId,
                projectId = projectId,
            )
        )
      }

      if (
          existing.botanicalCountryCode != updated.botanicalCountryCode ||
              existing.countryCode != updated.countryCode ||
              existing.description != updated.description
      ) {
        eventPublisher.publishEvent(
            ProjectUpdatedEvent(
                changedFrom =
                    ProjectUpdatedEventValues(
                        botanicalCountryCode =
                            existing.botanicalCountryCode.nullIfEquals(
                                updated.botanicalCountryCode
                            ),
                        countryCode = existing.countryCode.nullIfEquals(updated.countryCode),
                        description = existing.description.nullIfEquals(updated.description),
                    ),
                changedTo =
                    ProjectUpdatedEventValues(
                        botanicalCountryCode =
                            updated.botanicalCountryCode.nullIfEquals(
                                existing.botanicalCountryCode
                            ),
                        countryCode = updated.countryCode.nullIfEquals(existing.countryCode),
                        description = updated.description.nullIfEquals(existing.description),
                    ),
                organizationId = existing.organizationId,
                projectId = projectId,
            )
        )
      }
    }
  }

  fun addInternalUsers(projectId: ProjectId, users: Collection<ProjectInternalUserModel>) {
    requirePermissions { updateProjectInternalUsers(projectId) }

    val organizationId =
        parentFetcher.getOrganizationId(projectId) ?: throw ProjectNotFoundException(projectId)

    dslContext.transaction { _ ->
      with(PROJECT_INTERNAL_USERS) {
        val currentUserId = currentUser().userId
        val now = clock.instant()
        dslContext
            .insertInto(
                this,
                PROJECT_ID,
                USER_ID,
                PROJECT_INTERNAL_ROLE_ID,
                ROLE_NAME,
                CREATED_BY,
                CREATED_TIME,
                MODIFIED_BY,
                MODIFIED_TIME,
            )
            .let { query ->
              users.fold(query) { step, user ->
                step.values(
                    projectId,
                    user.userId,
                    user.role,
                    user.roleName,
                    currentUserId,
                    now,
                    currentUserId,
                    now,
                )
              }
            }
            .onConflict(PROJECT_ID, USER_ID)
            .doUpdate()
            .set(PROJECT_INTERNAL_ROLE_ID, DSL.excluded(PROJECT_INTERNAL_ROLE_ID))
            .set(ROLE_NAME, DSL.excluded(ROLE_NAME))
            .set(MODIFIED_BY, DSL.excluded(MODIFIED_BY))
            .set(MODIFIED_TIME, now)
            .execute()

        users.forEach { user ->
          eventPublisher.publishEvent(
              ProjectInternalUserAddedEvent(
                  projectId,
                  organizationId,
                  user.userId,
                  user.role,
                  user.roleName,
              )
          )
        }
      }
    }
  }

  fun removeInternalUsers(projectId: ProjectId, userIds: Collection<UserId>) {
    requirePermissions { updateProjectInternalUsers(projectId) }

    val organizationId =
        parentFetcher.getOrganizationId(projectId) ?: throw ProjectNotFoundException(projectId)
    dslContext.transaction { _ ->
      with(PROJECT_INTERNAL_USERS) {
        val userIdsDeleted =
            dslContext
                .deleteFrom(this)
                .where(PROJECT_ID.eq(projectId))
                .and(USER_ID.`in`(userIds))
                .returning(USER_ID)
                .fetch(USER_ID.asNonNullable())

        userIdsDeleted.forEach { userId ->
          eventPublisher.publishEvent(
              ProjectInternalUserRemovedEvent(projectId, organizationId, userId)
          )
        }
      }
    }
  }

  fun fetchInternalUsers(
      projectId: ProjectId,
      role: ProjectInternalRole? = null,
  ): List<ProjectInternalUsersRow> {
    requirePermissions { readProject(projectId) }

    val conditions =
        listOfNotNull(
            PROJECT_INTERNAL_USERS.PROJECT_ID.eq(projectId),
            role?.let { PROJECT_INTERNAL_USERS.PROJECT_INTERNAL_ROLE_ID.eq(it) },
        )

    return dslContext
        .selectFrom(PROJECT_INTERNAL_USERS)
        .where(conditions)
        .fetchInto(ProjectInternalUsersRow::class.java)
  }

  private fun validateCountryCode(countryCode: String?) {
    if (countryCode != null) {
      require(countryCode.length == 2) { "Country code must be 2 characters long" }
      require(dslContext.fetchExists(COUNTRIES, COUNTRIES.CODE.eq(countryCode.uppercase()))) {
        "Country code not recognized"
      }
    }
  }

  private fun validateBotanicalCountryCode(botanicalCountryCode: String?) {
    if (
        botanicalCountryCode != null &&
            !dslContext.fetchExists(
                BOTANICAL_COUNTRIES,
                BOTANICAL_COUNTRIES.LEVEL3_CODE.eq(botanicalCountryCode),
            )
    ) {
      throw IllegalArgumentException("Botanical country code not recognized")
    }
  }
}
