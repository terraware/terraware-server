package com.terraformation.backend.customer.db

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.TestEventPublisher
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
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.OrganizationNotFoundException
import com.terraformation.backend.db.ProjectNameInUseException
import com.terraformation.backend.db.ProjectNotFoundException
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.ProjectInternalRole
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.default_schema.UserId
import com.terraformation.backend.db.default_schema.tables.pojos.ProjectInternalUsersRow
import com.terraformation.backend.db.default_schema.tables.pojos.ProjectsRow
import com.terraformation.backend.db.default_schema.tables.records.OrganizationUsersRecord
import com.terraformation.backend.db.default_schema.tables.records.ProjectInternalUsersRecord
import com.terraformation.backend.db.default_schema.tables.records.ProjectsRecord
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATIONS
import com.terraformation.backend.db.default_schema.tables.references.PROJECTS
import com.terraformation.backend.db.default_schema.tables.references.PROJECT_INTERNAL_USERS
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.access.AccessDeniedException

class ProjectStoreTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser

  private val eventPublisher = TestEventPublisher()
  private val parentFetcher: ParentFetcher by lazy { ParentFetcher(dslContext) }
  private val store: ProjectStore by lazy {
    ProjectStore(
        clock,
        dslContext,
        eventPublisher,
        parentFetcher,
        projectsDao,
    )
  }

  private lateinit var organizationId: OrganizationId
  private val projectId: ProjectId by lazy {
    insertProject(description = "Description 1", name = "Project 1")
  }

  @BeforeEach
  fun setUp() {
    organizationId = insertOrganization()
    insertOrganizationUser(role = Role.Admin)
  }

  @Nested
  inner class Create {
    @Test
    fun `creates project`() {
      val botanicalCountryCode = insertBotanicalCountry()
      clock.instant = Instant.ofEpochSecond(123)

      val newProjectId =
          store.create(
              NewProjectModel(
                  botanicalCountryCode = botanicalCountryCode,
                  countryCode = "US",
                  description = "Project description",
                  id = null,
                  name = "Project name",
                  organizationId = organizationId,
              ),
          )

      val expected =
          ProjectsRow(
              botanicalCountryCode = botanicalCountryCode,
              countryCode = "US",
              createdBy = user.userId,
              createdTime = clock.instant,
              description = "Project description",
              id = newProjectId,
              modifiedBy = user.userId,
              modifiedTime = clock.instant,
              organizationId = organizationId,
              name = "Project name",
          )
      val actual = projectsDao.fetchOneById(newProjectId)

      assertEquals(expected, actual)

      eventPublisher.assertEventPublished(
          ProjectCreatedEvent(
              botanicalCountryCode = botanicalCountryCode,
              countryCode = "US",
              name = "Project name",
              organizationId = organizationId,
              projectId = newProjectId,
          ),
      )
    }

    @Test
    fun `first project inherits org location when second project created`() {
      val newBotanicalCountryCode = insertBotanicalCountry()

      dslContext
          .fetchSingle(ORGANIZATIONS)
          .apply {
            botanicalCountryCode = newBotanicalCountryCode
            countryCode = "US"
          }
          .update()

      val projectId1 = insertProject()

      val projectId2 =
          store.create(
              NewProjectModel(
                  id = null,
                  name = "Second project",
                  organizationId = organizationId,
              ),
          )

      assertTableEquals(
          listOf(
              ProjectsRecord(
                  botanicalCountryCode = newBotanicalCountryCode,
                  countryCode = "US",
                  createdBy = user.userId,
                  createdTime = Instant.EPOCH,
                  id = projectId1,
                  modifiedBy = user.userId,
                  modifiedTime = Instant.EPOCH,
                  name = "Project 1",
                  organizationId = organizationId,
              ),
              ProjectsRecord(
                  createdBy = user.userId,
                  createdTime = Instant.EPOCH,
                  id = projectId2,
                  modifiedBy = user.userId,
                  modifiedTime = Instant.EPOCH,
                  name = "Second project",
                  organizationId = organizationId,
              ),
          ),
      )
    }

    @Test
    fun `throws exception if no permission`() {
      insertOrganizationUser(role = Role.Contributor)

      assertThrows<AccessDeniedException> {
        store.create(NewProjectModel(id = null, name = "Name", organizationId = organizationId))
      }
    }

    @Test
    fun `throws exception on duplicate name`() {
      insertProject()

      assertThrows<ProjectNameInUseException> {
        store.create(
            NewProjectModel(id = null, name = "Project 1", organizationId = organizationId),
        )
      }
    }

    @Test
    fun `throws exception on bad botanical country code`() {
      assertThrows<IllegalArgumentException> {
        store.create(
            NewProjectModel(
                botanicalCountryCode = "XXX",
                id = null,
                name = "Project 1",
                organizationId = organizationId,
            ),
        )
      }
    }
  }

  @Nested
  inner class FetchOneById {
    @Test
    fun `fetches project`() {
      val currentUserId = user.userId

      val expected =
          ExistingProjectModel(
              createdBy = currentUserId,
              createdTime = Instant.EPOCH,
              description = "Description 1",
              id = projectId,
              modifiedBy = currentUserId,
              modifiedTime = Instant.EPOCH,
              name = "Project 1",
              organizationId = organizationId,
          )
      val actual = store.fetchOneById(projectId)

      assertEquals(expected, actual)
    }

    @Test
    fun `throws exception if no permission`() {
      deleteOrganizationUser()

      assertThrows<ProjectNotFoundException> { store.fetchOneById(projectId) }
    }
  }

  @Nested
  inner class FetchByOrganizationId {
    @Test
    fun `fetches projects`() {
      val currentUserId = user.userId
      val projectId1 = insertProject(description = "Description 1", name = "Project 1")
      val projectId2 = insertProject(name = "Project 2")
      insertOrganization()
      insertProject(name = "Other org project")

      val expected =
          setOf(
              ExistingProjectModel(
                  createdBy = currentUserId,
                  createdTime = Instant.EPOCH,
                  description = "Description 1",
                  id = projectId1,
                  modifiedBy = currentUserId,
                  modifiedTime = Instant.EPOCH,
                  name = "Project 1",
                  organizationId = organizationId,
              ),
              ExistingProjectModel(
                  createdBy = currentUserId,
                  createdTime = Instant.EPOCH,
                  id = projectId2,
                  name = "Project 2",
                  modifiedBy = currentUserId,
                  modifiedTime = Instant.EPOCH,
                  organizationId = organizationId,
              ),
          )

      val actual = store.fetchByOrganizationId(organizationId).toSet()

      assertEquals(expected, actual)
    }

    @Test
    fun `throws exception if no permission`() {
      deleteOrganizationUser()

      assertThrows<OrganizationNotFoundException> { store.fetchByOrganizationId(organizationId) }
    }
  }

  @Nested
  inner class FindAll {
    @Test
    fun `fetches projects across organizations`() {
      val currentUserId = user.userId
      val botanicalCountryCode = insertBotanicalCountry()
      val otherUserOrganizationId = insertOrganization()
      val nonMemberOrganizationId = insertOrganization()

      insertOrganizationUser(organizationId = organizationId, role = Role.Contributor)
      insertOrganizationUser(organizationId = otherUserOrganizationId, role = Role.Contributor)

      val projectId1 = insertProject(name = "Project 1", organizationId = organizationId)
      val projectId2 = insertProject(name = "Project 2", organizationId = organizationId)
      val projectId3 =
          insertProject(
              botanicalCountryCode = botanicalCountryCode,
              name = "Project 3",
              organizationId = otherUserOrganizationId,
          )
      insertProject(organizationId = nonMemberOrganizationId)

      val expected =
          setOf(
              ExistingProjectModel(
                  createdBy = currentUserId,
                  createdTime = Instant.EPOCH,
                  id = projectId1,
                  modifiedBy = currentUserId,
                  modifiedTime = Instant.EPOCH,
                  name = "Project 1",
                  organizationId = organizationId,
              ),
              ExistingProjectModel(
                  createdBy = currentUserId,
                  createdTime = Instant.EPOCH,
                  id = projectId2,
                  modifiedBy = currentUserId,
                  modifiedTime = Instant.EPOCH,
                  name = "Project 2",
                  organizationId = organizationId,
              ),
              ExistingProjectModel(
                  botanicalCountryCode = botanicalCountryCode,
                  createdBy = currentUserId,
                  createdTime = Instant.EPOCH,
                  id = projectId3,
                  modifiedBy = currentUserId,
                  modifiedTime = Instant.EPOCH,
                  name = "Project 3",
                  organizationId = otherUserOrganizationId,
              ),
          )

      val actual = store.findAll().toSet()

      assertEquals(expected, actual)
    }
  }

  @Nested
  inner class UpdateLocation {
    @BeforeEach
    fun setUp() {
      insertOrganizationUser(role = Role.Manager)
      insertProject(countryCode = "US", description = "Keep description")
    }

    @Test
    fun `updates location and publishes event`() {
      val botanicalCode = insertBotanicalCountry()
      val before = dslContext.fetchSingle(PROJECTS)
      clock.instant = Instant.ofEpochSecond(123)

      store.updateLocation(inserted.projectId, "AU", botanicalCode)

      assertTableEquals(
          before.apply {
            botanicalCountryCode = botanicalCode
            countryCode = "AU"
            modifiedBy = user.userId
            modifiedTime = clock.instant
          },
      )
      eventPublisher.assertEventPublished(
          ProjectUpdatedEvent(
              changedFrom = ProjectUpdatedEventValues(countryCode = "US"),
              changedTo =
                  ProjectUpdatedEventValues(
                      botanicalCountryCode = botanicalCode,
                      countryCode = "AU",
                  ),
              organizationId = inserted.organizationId,
              projectId = inserted.projectId,
          ),
      )
    }

    @Test
    fun `uppercases country code`() {
      val before = dslContext.fetchSingle(PROJECTS)

      store.updateLocation(inserted.projectId, "au", null)

      assertTableEquals(before.apply { countryCode = "AU" })
    }

    @Test
    fun `null clears location`() {
      val botanicalCode = insertBotanicalCountry()
      store.updateLocation(inserted.projectId, "US", botanicalCode)
      val before = dslContext.fetchSingle(PROJECTS)

      store.updateLocation(inserted.projectId, null, null)

      assertTableEquals(
          before.apply {
            botanicalCountryCode = null
            countryCode = null
          },
      )
      eventPublisher.assertEventPublished(
          ProjectUpdatedEvent(
              changedFrom =
                  ProjectUpdatedEventValues(
                      botanicalCountryCode = botanicalCode,
                      countryCode = "US",
                  ),
              changedTo = ProjectUpdatedEventValues(),
              organizationId = inserted.organizationId,
              projectId = inserted.projectId,
          ),
      )
    }

    @Test
    fun `unchanged location does not publish event`() {
      val before = dslContext.fetchSingle(PROJECTS)

      store.updateLocation(inserted.projectId, "US", null)

      assertTableEquals(before)
      eventPublisher.assertEventNotPublished<ProjectUpdatedEvent>()
    }

    @Test
    fun `rejects invalid country codes`() {
      val before = dslContext.fetchSingle(PROJECTS)

      assertThrows<IllegalArgumentException>("Invalid botanical country code") {
        store.updateLocation(inserted.projectId, "AU", "XXX")
      }

      assertThrows<IllegalArgumentException>("Invalid country code") {
        store.updateLocation(inserted.projectId, "XX", null)
      }

      assertTableEquals(before)
      eventPublisher.assertNoEventsPublished()
    }
  }

  @Nested
  inner class Update {
    @Test
    fun `updates editable fields`() {
      val botanicalCountryCode = insertBotanicalCountry()
      clock.instant = Instant.ofEpochSecond(123)
      val currentUserId = user.userId

      val before = projectsDao.fetchOneById(projectId)!!

      store.update(projectId) {
        ExistingProjectModel(
            botanicalCountryCode = botanicalCountryCode,
            countryCode = "AU",
            description = "New description",
            id = ProjectId(-1),
            name = "New name",
            organizationId = OrganizationId(-1),
        )
      }

      val expected =
          before.copy(
              botanicalCountryCode = botanicalCountryCode,
              countryCode = "AU",
              createdBy = currentUserId,
              createdTime = clock.instant,
              description = "New description",
              modifiedBy = currentUserId,
              modifiedTime = clock.instant,
              name = "New name",
          )
      val actual = projectsDao.fetchOneById(projectId)

      assertEquals(expected, actual)

      eventPublisher.assertEventPublished(
          ProjectRenamedEvent(
              changedFrom = ProjectRenamedEventValues(name = "Project 1"),
              changedTo = ProjectRenamedEventValues(name = "New name"),
              organizationId = organizationId,
              projectId = projectId,
          ),
      )

      eventPublisher.assertEventPublished(
          ProjectUpdatedEvent(
              changedFrom = ProjectUpdatedEventValues(description = "Description 1"),
              changedTo =
                  ProjectUpdatedEventValues(
                      botanicalCountryCode = botanicalCountryCode,
                      countryCode = "AU",
                      description = "New description",
                  ),
              organizationId = organizationId,
              projectId = projectId,
          ),
      )
    }

    @Test
    fun `does not publish ProjectRenamedEvent if name does not change`() {
      store.update(projectId) { it.copy(description = "New description") }

      eventPublisher.assertEventNotPublished<ProjectRenamedEvent>()
    }

    @Test
    fun `does not publish ProjectUpdatedEvent if non-name information does not change`() {
      store.update(projectId) { it.copy(name = "New name") }

      eventPublisher.assertEventNotPublished<ProjectUpdatedEvent>()
    }

    @Test
    fun `throws exception if no permission`() {
      insertOrganizationUser(role = Role.Contributor)

      assertThrows<AccessDeniedException> { store.update(projectId) { it } }
    }

    @Test
    fun `throws exception on duplicate name`() {
      insertProject(name = "Existing name")
      val projectId2 = insertProject()

      assertThrows<ProjectNameInUseException> {
        store.update(projectId2) { it.copy(name = "Existing name") }
      }
    }

    @Test
    fun `throws exception on bad botanical country code`() {
      val projectId = insertProject()

      assertThrows<IllegalArgumentException> {
        store.update(projectId) { it.copy(botanicalCountryCode = "XXX") }
      }
    }
  }

  @Nested
  inner class AddInternalUsers {
    @Test
    fun `throws exception if no permission`() {
      deleteOrganizationUser()
      assertThrows<ProjectNotFoundException> {
        store.addInternalUsers(
            projectId,
            listOf(ProjectInternalUserModel(user.userId, ProjectInternalRole.ProjectLead)),
        )
      }
    }

    @Test
    fun `throws exception if no project`() {
      assertThrows<ProjectNotFoundException> {
        store.addInternalUsers(
            ProjectId(Long.MAX_VALUE),
            listOf(ProjectInternalUserModel(user.userId, ProjectInternalRole.ProjectLead)),
        )
      }
    }

    @Test
    fun `throws exception if role and roleName are specified`() {
      insertUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
      assertThrows<DataIntegrityViolationException> {
        store.addInternalUsers(
            projectId,
            listOf(
                ProjectInternalUserModel(user.userId, ProjectInternalRole.ProjectLead, "SomeRole"),
            ),
        )
      }
    }

    @Test
    fun `throws exception if neither role or roleName are specified`() {
      insertUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
      assertThrows<IllegalArgumentException> {
        store.addInternalUsers(projectId, listOf(ProjectInternalUserModel(user.userId, null, null)))
      }
    }

    @Test
    fun `adds internal user with role`() {
      insertUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
      insertUser() // other user doesn't get added

      store.addInternalUsers(
          projectId,
          listOf(ProjectInternalUserModel(user.userId, ProjectInternalRole.ProjectLead)),
      )

      assertEquals(
          listOf(createProjectInternalRow(role = ProjectInternalRole.ProjectLead)),
          store.fetchInternalUsers(projectId),
          "Should have added user to internal users",
      )

      eventPublisher.assertEventPublished(
          ProjectInternalUserAddedEvent(
              projectId,
              organizationId,
              user.userId,
              role = ProjectInternalRole.ProjectLead,
          ),
      )
    }

    @Test
    fun `adds internal users with roleName`() {
      insertUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
      val userId2 = insertUser()
      insertUserGlobalRole(role = GlobalRole.ReadOnly)
      insertUser() // other user doesn't get added

      store.addInternalUsers(
          projectId,
          listOf(
              ProjectInternalUserModel(user.userId, roleName = "TheBestRole"),
              ProjectInternalUserModel(userId2, roleName = "AnotherRole"),
          ),
      )

      assertEquals(
          listOf(
              createProjectInternalRow(roleName = "TheBestRole"),
              createProjectInternalRow(userId = userId2, roleName = "AnotherRole"),
          ),
          store.fetchInternalUsers(projectId),
          "Should have added user to internal users",
      )
      eventPublisher.assertEventsPublished(
          listOf(
              ProjectInternalUserAddedEvent(
                  projectId,
                  organizationId,
                  user.userId,
                  roleName = "TheBestRole",
              ),
              ProjectInternalUserAddedEvent(
                  projectId,
                  organizationId,
                  userId2,
                  roleName = "AnotherRole",
              ),
          ),
      )
    }

    @Test
    fun `updates role if called more than once for the same user`() {
      insertUserGlobalRole(role = GlobalRole.AcceleratorAdmin)

      store.addInternalUsers(
          projectId,
          listOf(ProjectInternalUserModel(user.userId, ProjectInternalRole.ProjectLead)),
      )
      // diff role
      store.addInternalUsers(
          projectId,
          listOf(ProjectInternalUserModel(user.userId, ProjectInternalRole.Consultant)),
      )

      assertTableEquals(createProjectInternalRecord(role = ProjectInternalRole.Consultant))

      // roleName instead of role
      store.addInternalUsers(
          projectId,
          listOf(ProjectInternalUserModel(user.userId, roleName = "A Different Role")),
      )

      assertTableEquals(createProjectInternalRecord(role = null, roleName = "A Different Role"))
      eventPublisher.assertExactEventsPublished(
          listOf(
              ProjectInternalUserAddedEvent(
                  projectId,
                  organizationId,
                  user.userId,
                  role = ProjectInternalRole.ProjectLead,
              ),
              ProjectInternalUserAddedEvent(
                  projectId,
                  organizationId,
                  user.userId,
                  role = ProjectInternalRole.Consultant,
              ),
              ProjectInternalUserAddedEvent(
                  projectId,
                  organizationId,
                  user.userId,
                  roleName = "A Different Role",
              ),
          ),
          "Should have published events in specific order",
      )
    }
  }

  @Nested
  inner class RemoveInternalUsers {
    @Test
    fun `throws exception if no permission`() {
      deleteOrganizationUser()
      assertThrows<ProjectNotFoundException> {
        store.removeInternalUsers(projectId, listOf(user.userId))
      }
    }

    @Test
    fun `throws exception if no project`() {
      assertThrows<ProjectNotFoundException> {
        store.removeInternalUsers(ProjectId(Long.MAX_VALUE), listOf(user.userId))
      }
    }

    @Test
    fun `removes internal users with role, doesn't remove TF Contact`() {
      insertUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
      deleteOrganizationUser()
      insertOrganizationUser(role = Role.TerraformationContact)
      insertProjectInternalUser(projectId = projectId, role = ProjectInternalRole.ProjectLead)
      val userId2 = insertUser()
      insertProjectInternalUser(role = ProjectInternalRole.SocialLead)

      store.removeInternalUsers(projectId, listOf(user.userId, userId2))

      assertTableEmpty(PROJECT_INTERNAL_USERS, "Should have no internal users")

      eventPublisher.assertEventsPublished(
          listOf(
              ProjectInternalUserRemovedEvent(projectId, organizationId, user.userId),
              ProjectInternalUserRemovedEvent(projectId, organizationId, userId2),
          ),
      )

      assertTableEquals(
          OrganizationUsersRecord(
              userId = user.userId,
              organizationId = organizationId,
              roleId = Role.TerraformationContact,
              createdTime = clock.instant,
              modifiedTime = clock.instant,
              createdBy = user.userId,
              modifiedBy = user.userId,
          ),
      )
    }

    @Test
    fun `removes internal users with roleName`() {
      insertUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
      insertProjectInternalUser(projectId = projectId, roleName = "TheBestRole")
      val userId2 = insertUser()
      insertProjectInternalUser(roleName = "AnotherRole")

      store.removeInternalUsers(projectId, listOf(user.userId, userId2))

      assertEquals(
          emptyList<ProjectInternalUsersRow>(),
          store.fetchInternalUsers(projectId),
          "Should have no internal users",
      )
      eventPublisher.assertEventsPublished(
          listOf(
              ProjectInternalUserRemovedEvent(projectId, organizationId, user.userId),
              ProjectInternalUserRemovedEvent(projectId, organizationId, userId2),
          ),
      )
    }

    @Test
    fun `no event published if user wasn't already on project`() {
      insertUserGlobalRole(role = GlobalRole.AcceleratorAdmin)

      store.removeInternalUsers(projectId, listOf(user.userId))

      assertEquals(
          emptyList<ProjectInternalUsersRow>(),
          store.fetchInternalUsers(projectId),
          "Should still have no internal users",
      )
      eventPublisher.assertEventNotPublished<ProjectInternalUserRemovedEvent>()
    }
  }

  @Nested
  inner class FetchInternalUsers {
    @Test
    fun `throws exception if no permission`() {
      deleteOrganizationUser()
      assertThrows<ProjectNotFoundException> { store.fetchInternalUsers(projectId) }
    }

    @Test
    fun `returns internal users`() {
      insertProjectInternalUser(projectId = projectId, role = ProjectInternalRole.ProjectLead)
      val userId2 = insertUser()
      insertProjectInternalUser(roleName = "Rock Star")

      assertEquals(
          listOf(
              createProjectInternalRow(role = ProjectInternalRole.ProjectLead),
              createProjectInternalRow(
                  userId = userId2,
                  roleName = "Rock Star",
                  createdBy = userId2,
              ),
          ),
          store.fetchInternalUsers(projectId),
          "Should have 2 internal users",
      )
    }

    @Test
    fun `filters internal users by role`() {
      insertProjectInternalUser(projectId = projectId, role = ProjectInternalRole.ProjectLead)
      val userId2 = insertUser()
      insertProjectInternalUser(projectId = projectId, role = ProjectInternalRole.CarbonLead)
      insertUser()
      insertProjectInternalUser(roleName = "Rock Star")

      assertEquals(
          listOf(
              createProjectInternalRow(
                  userId = userId2,
                  role = ProjectInternalRole.CarbonLead,
                  createdBy = userId2,
              ),
          ),
          store.fetchInternalUsers(projectId, ProjectInternalRole.CarbonLead),
      )
    }
  }

  @Nested
  inner class Delete {
    @Test
    fun `publishes events`() {
      val projectId = insertProject()

      store.delete(projectId)

      eventPublisher.assertEventPublished(ProjectDeletionStartedEvent(projectId))
      eventPublisher.assertEventPublished(ProjectDeletedEvent(organizationId, projectId))
    }

    @Test
    fun `clears project ID on draft planting sites`() {
      val projectId = insertProject()
      val draftPlantingSiteId = insertDraftPlantingSite(projectId = projectId)

      store.delete(projectId)

      val draft = draftPlantingSitesDao.fetchOneById(draftPlantingSiteId)!!
      assertEquals(organizationId, draft.organizationId, "Organization ID")
      assertNull(draft.projectId, "Project ID")
    }
  }

  private fun createProjectInternalRow(
      role: ProjectInternalRole? = null,
      roleName: String? = null,
      userId: UserId = user.userId,
      createdBy: UserId = user.userId,
      modifiedBy: UserId = createdBy,
  ) =
      ProjectInternalUsersRow(
          projectId = projectId,
          projectInternalRoleId = role,
          roleName = roleName,
          userId = userId,
          createdBy = createdBy,
          createdTime = clock.instant,
          modifiedBy = modifiedBy,
          modifiedTime = clock.instant,
      )

  private fun createProjectInternalRecord(
      role: ProjectInternalRole? = null,
      roleName: String? = null,
  ) =
      ProjectInternalUsersRecord(
          projectId = projectId,
          projectInternalRoleId = role,
          roleName = roleName,
          userId = user.userId,
          createdBy = user.userId,
          createdTime = clock.instant,
          modifiedBy = user.userId,
          modifiedTime = clock.instant,
      )
}
