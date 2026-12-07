package com.terraformation.backend.customer.api

import com.fasterxml.jackson.annotation.JsonInclude
import com.terraformation.backend.api.CustomerEndpoint
import com.terraformation.backend.api.SimpleSuccessResponsePayload
import com.terraformation.backend.api.SuccessResponsePayload
import com.terraformation.backend.customer.ProjectService
import com.terraformation.backend.customer.db.ProjectStore
import com.terraformation.backend.customer.db.UserStore
import com.terraformation.backend.customer.model.ExistingProjectModel
import com.terraformation.backend.customer.model.NewProjectModel
import com.terraformation.backend.customer.model.ProjectInternalUserModel
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.accelerator.AcceleratorPhase
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.ProjectInternalRole
import com.terraformation.backend.db.default_schema.UserId
import com.terraformation.backend.db.default_schema.tables.pojos.ProjectInternalUsersRow
import com.terraformation.backend.db.nursery.BatchId
import com.terraformation.backend.db.seedbank.AccessionId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.util.patchNullable
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant
import java.util.Optional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@CustomerEndpoint
@RequestMapping("/api/v1/projects")
@RestController
class ProjectsController(
    private val projectService: ProjectService,
    private val projectStore: ProjectStore,
    private val userStore: UserStore,
) {
  @GetMapping
  @Operation(summary = "Lists accessible projects.")
  fun listProjects(
      @Parameter(
          description =
              "If specified, list projects in this organization. If absent, list projects in all " +
                  "the user's organizations.",
      )
      @RequestParam(required = false)
      organizationId: OrganizationId? = null,
  ): ListProjectsResponsePayload {
    val projects =
        organizationId?.let { projectStore.fetchByOrganizationId(organizationId) }
            ?: projectStore.findAll()

    return ListProjectsResponsePayload(projects.map { ProjectPayload(it) })
  }

  @GetMapping("/{id}")
  @Operation(summary = "Gets information about a specific project.")
  fun getProject(@PathVariable id: ProjectId): GetProjectResponsePayload {
    val project = projectStore.fetchOneById(id)

    return GetProjectResponsePayload(ProjectPayload(project))
  }

  @Operation(summary = "Creates a new project.")
  @PostMapping
  fun createProject(
      @RequestBody payload: CreateProjectRequestPayload,
  ): CreateProjectResponsePayload {
    val projectId =
        projectStore.create(
            NewProjectModel(
                botanicalCountryCode = payload.botanicalCountryCode,
                countryCode = payload.countryCode,
                description = payload.description,
                id = null,
                name = payload.name,
                organizationId = payload.organizationId,
            ),
        )

    return CreateProjectResponsePayload(projectId)
  }

  @DeleteMapping("/{id}")
  @Operation(
      summary = "Deletes an existing project.",
      description =
          "Any accessions, seedling batches, or planting sites that were assigned to the project " +
              "will no longer be assigned to any project.",
  )
  fun deleteProject(@PathVariable id: ProjectId): SimpleSuccessResponsePayload {
    projectStore.delete(id)

    return SimpleSuccessResponsePayload()
  }

  @Operation(summary = "Updates the location of an existing project.")
  @PutMapping("/{id}/location")
  fun updateProjectLocation(
      @PathVariable id: ProjectId,
      @RequestBody payload: UpdateProjectLocationRequestPayload,
  ): SimpleSuccessResponsePayload {
    projectStore.updateLocation(id, payload.countryCode, payload.botanicalCountryCode)
    return SimpleSuccessResponsePayload()
  }

  @Operation(summary = "Updates information about an existing project.")
  @PutMapping("/{id}")
  fun updateProject(
      @PathVariable id: ProjectId,
      @RequestBody payload: UpdateProjectRequestPayload,
  ): SimpleSuccessResponsePayload {
    projectStore.update(id, payload::applyTo)

    return SimpleSuccessResponsePayload()
  }

  @Operation(
      summary = "Assigns multiple entities to a project.",
      description = "Overwrites any existing project assignments.",
  )
  @PostMapping("/{id}/assign")
  fun assignProject(
      @PathVariable id: ProjectId,
      @RequestBody payload: AssignProjectRequestPayload,
  ): SimpleSuccessResponsePayload {
    projectService.assignProject(
        id,
        payload.accessionIds ?: emptyList(),
        payload.batchIds ?: emptyList(),
        payload.plantingSiteIds ?: emptyList(),
    )

    return SimpleSuccessResponsePayload()
  }

  @Operation(summary = "Get all internal users for a project.")
  @GetMapping("/{id}/internalUsers")
  fun getInternalUsers(@PathVariable id: ProjectId): ListProjectInternalUsersResponsePayload {
    val projectInternalUsers =
        projectStore.fetchInternalUsers(projectId = id).associateBy { it.userId }
    val users = userStore.fetchManyById(projectInternalUsers.keys.filterNotNull())

    return ListProjectInternalUsersResponsePayload(
        users.map { ProjectInternalUserResponsePayload(it, projectInternalUsers[it.userId]!!) },
    )
  }

  @Operation(summary = "Assign a user with global roles with an internal role for a project.")
  @PutMapping("/{id}/internalUsers")
  fun updateInternalUser(
      @PathVariable id: ProjectId,
      @RequestBody payload: UpdateProjectInternalUserRequestPayload,
  ): SimpleSuccessResponsePayload {
    projectService.updateInternalUsers(id, payload.internalUsers.map { it.toModel() })

    return SimpleSuccessResponsePayload()
  }
}

@JsonInclude(JsonInclude.Include.NON_EMPTY)
data class ProjectPayload(
    val botanicalCountryCode: String?,
    val countryCode: String?,
    val createdBy: UserId?,
    val createdTime: Instant?,
    val description: String?,
    val id: ProjectId,
    val modifiedBy: UserId?,
    val modifiedTime: Instant?,
    val name: String,
    val organizationId: OrganizationId,
    val phase: AcceleratorPhase?,
) {
  constructor(
      model: ExistingProjectModel,
  ) : this(
      botanicalCountryCode = model.botanicalCountryCode,
      countryCode = model.countryCode,
      createdBy = model.createdBy,
      createdTime = model.createdTime,
      description = model.description,
      id = model.id,
      modifiedBy = model.modifiedBy,
      modifiedTime = model.modifiedTime,
      name = model.name,
      organizationId = model.organizationId,
      phase = model.phase,
  )
}

data class AssignProjectRequestPayload(
    val accessionIds: List<AccessionId>?,
    val batchIds: List<BatchId>?,
    val plantingSiteIds: List<PlantingSiteId>?,
)

data class InternalUserPayload(
    val userId: UserId,
    val role: ProjectInternalRole? = null,
    val roleName: String? = null,
) {
  fun toModel() = ProjectInternalUserModel(userId = userId, role = role, roleName = roleName)
}

data class UpdateProjectInternalUserRequestPayload(val internalUsers: List<InternalUserPayload>)

data class CreateProjectRequestPayload(
    val botanicalCountryCode: String?,
    val countryCode: String?,
    val description: String?,
    val name: String,
    val organizationId: OrganizationId,
)

data class CreateProjectResponsePayload(val id: ProjectId) : SuccessResponsePayload

data class UpdateProjectRequestPayload(
    // TEMPORARY: Treat missing codes as "don't edit"; this can change to plain String? type once
    // clients are updated to know about this field.
    val botanicalCountryCode: Optional<String>?,
    // TEMPORARY: Treat missing country codes as "don't edit"; this can change to plain String? type
    // once clients are updated to know about this field.
    val countryCode: Optional<String>?,
    val description: String?,
    val name: String,
) {
  fun applyTo(model: ExistingProjectModel) =
      model.copy(
          botanicalCountryCode = botanicalCountryCode.patchNullable(model.botanicalCountryCode),
          countryCode = countryCode.patchNullable(model.countryCode),
          description = description,
          name = name,
      )
}

data class GetProjectResponsePayload(val project: ProjectPayload) : SuccessResponsePayload

data class ListProjectsResponsePayload(val projects: List<ProjectPayload>) : SuccessResponsePayload

data class ProjectInternalUserResponsePayload(
    val createdTime: Instant,
    val email: String,
    val firstName: String?,
    val lastName: String?,
    val modifiedTime: Instant,
    val role: ProjectInternalRole? = null,
    val roleName: String? = null,
    val userId: UserId,
) {
  constructor(
      user: TerrawareUser,
      projectInternalUser: ProjectInternalUsersRow,
  ) : this(
      createdTime = projectInternalUser.createdTime!!,
      email = user.email,
      firstName = user.firstName,
      lastName = user.lastName,
      modifiedTime = projectInternalUser.modifiedTime!!,
      role = projectInternalUser.projectInternalRoleId,
      roleName = projectInternalUser.roleName,
      userId = user.userId,
  )
}

data class ListProjectInternalUsersResponsePayload(
    val users: List<ProjectInternalUserResponsePayload>,
) : SuccessResponsePayload

data class UpdateProjectLocationRequestPayload(
    @Schema(description = "ISO 3166 alpha-2 country code. Null clears the country.", example = "AU")
    val countryCode: String?,
    @Schema(description = "TDWG Level 3 botanical country code. Null clears the botanical country.")
    val botanicalCountryCode: String?,
)
