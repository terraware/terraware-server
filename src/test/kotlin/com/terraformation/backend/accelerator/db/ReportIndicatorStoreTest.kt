package com.terraformation.backend.accelerator.db

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.TestEventPublisher
import com.terraformation.backend.accelerator.PartnerReportingNotifier
import com.terraformation.backend.accelerator.event.PartnerProjectIndicatorAddedEvent
import com.terraformation.backend.accelerator.event.PartnerProjectIndicatorUpdatedEvent
import com.terraformation.backend.accelerator.model.CommonIndicatorModel
import com.terraformation.backend.accelerator.model.ExistingCommonIndicatorModel
import com.terraformation.backend.accelerator.model.ExistingProjectIndicatorModel
import com.terraformation.backend.accelerator.model.NewCommonIndicatorModel
import com.terraformation.backend.accelerator.model.NewProjectIndicatorModel
import com.terraformation.backend.accelerator.model.ProjectAutoCalculatedIndicatorModel
import com.terraformation.backend.accelerator.model.ReportingChange
import com.terraformation.backend.accelerator.model.ReportingField
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.CommonIndicatorNotFoundException
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.ProjectIndicatorNotFoundException
import com.terraformation.backend.db.ProjectNotFoundException
import com.terraformation.backend.db.accelerator.AcceleratorPhase
import com.terraformation.backend.db.accelerator.AutoCalculatedIndicator
import com.terraformation.backend.db.accelerator.CommonIndicatorId
import com.terraformation.backend.db.accelerator.IndicatorCategory
import com.terraformation.backend.db.accelerator.IndicatorClass
import com.terraformation.backend.db.accelerator.IndicatorFrequency
import com.terraformation.backend.db.accelerator.IndicatorLevel
import com.terraformation.backend.db.accelerator.ProjectIndicatorId
import com.terraformation.backend.db.accelerator.tables.records.CommonIndicatorsRecord
import com.terraformation.backend.db.accelerator.tables.records.ProjectAutoCalculatedIndicatorsRecord
import com.terraformation.backend.db.accelerator.tables.records.ProjectCommonIndicatorsRecord
import com.terraformation.backend.db.accelerator.tables.records.ProjectIndicatorsRecord
import com.terraformation.backend.db.accelerator.tables.references.AUTO_CALCULATED_INDICATORS
import com.terraformation.backend.db.accelerator.tables.references.COMMON_INDICATORS
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_INDICATORS
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.Role
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.security.access.AccessDeniedException

class ReportIndicatorStoreTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser

  private val eventPublisher = TestEventPublisher()
  private val store: ReportIndicatorStore by lazy {
    ReportIndicatorStore(
        dslContext,
        PartnerReportingNotifier(eventPublisher, ParentFetcher(dslContext)),
    )
  }

  @BeforeEach
  fun setup() {
    insertUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
  }

  @Nested
  inner class Fetch {

    @Nested
    inner class FetchOneCommonIndicator {
      @Test
      fun `returns one common indicator`() {
        val indicatorId =
            insertCommonIndicator(
                category = IndicatorCategory.Climate,
                classId = IndicatorClass.LifetimeCumulative,
                description = "Climate common indicator description",
                frequency = IndicatorFrequency.Annual,
                isPublishable = true,
                level = IndicatorLevel.Process,
                name = "Climate Common Indicator",
                notes = "Some notes",
                primaryDataSource = "Primary source",
                refId = "3.0",
                unit = "degrees",
            )

        assertEquals(
            ExistingCommonIndicatorModel(
                id = indicatorId,
                active = true,
                category = IndicatorCategory.Climate,
                classId = IndicatorClass.LifetimeCumulative,
                description = "Climate common indicator description",
                frequency = IndicatorFrequency.Annual,
                isPublishable = true,
                level = IndicatorLevel.Process,
                name = "Climate Common Indicator",
                notes = "Some notes",
                precision = 0,
                primaryDataSource = "Primary source",
                refId = "3.0",
                tfOwner = "Carbon",
                unit = "degrees",
            ),
            store.fetchOneCommonIndicator(indicatorId),
        )
      }

      @Test
      fun `throws not found exception if no indicator found`() {
        assertThrows<CommonIndicatorNotFoundException> {
          store.fetchOneCommonIndicator(CommonIndicatorId(-1))
        }
      }
    }

    @Nested
    inner class FetchAllCommonIndicators {
      @Test
      fun `returns all common indicators`() {
        val commonIndicatorId1 =
            insertCommonIndicator(
                category = IndicatorCategory.Climate,
                description = "Climate common indicator description",
                level = IndicatorLevel.Process,
                name = "Climate Common Indicator",
                refId = "3.0",
                unit = "%",
            )

        val commonIndicatorId2 =
            insertCommonIndicator(
                category = IndicatorCategory.Community,
                description = "Community indicator description",
                level = IndicatorLevel.Outcome,
                name = "Community Indicator",
                refId = "5.0",
                unit = "meters",
            )

        val commonIndicatorId3 =
            insertCommonIndicator(
                category = IndicatorCategory.ProjectObjectives,
                description = "Project objectives indicator description",
                isPublishable = false,
                level = IndicatorLevel.Goal,
                name = "Project Objectives Indicator",
                precision = 2,
                refId = "3.0",
                unit = "cm",
            )

        assertEquals(
            listOf(
                // Ordered by reference then ID
                ExistingCommonIndicatorModel(
                    id = commonIndicatorId1,
                    category = IndicatorCategory.Climate,
                    classId = IndicatorClass.NotCumulative,
                    description = "Climate common indicator description",
                    isPublishable = true,
                    level = IndicatorLevel.Process,
                    name = "Climate Common Indicator",
                    precision = 0,
                    refId = "3.0",
                    tfOwner = "Carbon",
                    unit = "%",
                ),
                ExistingCommonIndicatorModel(
                    id = commonIndicatorId3,
                    category = IndicatorCategory.ProjectObjectives,
                    classId = IndicatorClass.NotCumulative,
                    description = "Project objectives indicator description",
                    isPublishable = false,
                    level = IndicatorLevel.Goal,
                    name = "Project Objectives Indicator",
                    precision = 2,
                    refId = "3.0",
                    tfOwner = "Carbon",
                    unit = "cm",
                ),
                ExistingCommonIndicatorModel(
                    id = commonIndicatorId2,
                    category = IndicatorCategory.Community,
                    classId = IndicatorClass.NotCumulative,
                    description = "Community indicator description",
                    isPublishable = true,
                    level = IndicatorLevel.Outcome,
                    name = "Community Indicator",
                    precision = 0,
                    refId = "5.0",
                    tfOwner = "Carbon",
                    unit = "meters",
                ),
            ),
            store.fetchAllCommonIndicators(),
        )
      }

      @Test
      fun `sorted by reference correctly`() {
        val nullId1 = insertCommonIndicator(refId = null)
        val indicatorId1 = insertCommonIndicator(refId = "2.0.2")
        val nullId2 = insertCommonIndicator(refId = null)
        val duplicateId = insertCommonIndicator(refId = "1.0")
        val indicatorId2 = insertCommonIndicator(refId = "10.0")
        val indicatorId3 = insertCommonIndicator(refId = "1.0")
        val indicatorId4 = insertCommonIndicator(refId = "2.0")
        val indicatorId5 = insertCommonIndicator(refId = "1.1")
        val indicatorId6 = insertCommonIndicator(refId = "1.1.1")
        val indicatorId7 = insertCommonIndicator(refId = "1.2")

        assertEquals(
            listOf(
                duplicateId, // 1.0
                indicatorId3, // 1.0
                indicatorId5, // 1.1
                indicatorId6, // 1.1.1
                indicatorId7, // 1.2
                indicatorId4, // 2.0
                indicatorId1, // 2.0.2
                indicatorId2, // 10.0
                nullId1,
                nullId2,
            ),
            store.fetchAllCommonIndicators().map { it.id },
        )
      }
    }

    @Nested
    inner class FetchOneProjectIndicator {
      @Test
      fun `returns one project indicator`() {
        insertOrganization()
        val projectId = insertProject()
        val indicatorId =
            insertProjectIndicator(
                category = IndicatorCategory.Climate,
                classId = IndicatorClass.NotCumulative,
                description = "Climate project indicator description",
                frequency = IndicatorFrequency.BiAnnual,
                isPublishable = false,
                level = IndicatorLevel.Process,
                name = "Climate Project Indicator",
                notes = "Project notes",
                precision = 2,
                primaryDataSource = "Project source",
                projectId = projectId,
                refId = "3.0",
                unit = "degrees",
            )

        assertEquals(
            ExistingProjectIndicatorModel(
                id = indicatorId,
                active = true,
                projectId = projectId,
                category = IndicatorCategory.Climate,
                classId = IndicatorClass.NotCumulative,
                description = "Climate project indicator description",
                frequency = IndicatorFrequency.BiAnnual,
                isPublishable = false,
                level = IndicatorLevel.Process,
                name = "Climate Project Indicator",
                notes = "Project notes",
                precision = 2,
                primaryDataSource = "Project source",
                refId = "3.0",
                tfOwner = "Carbon",
                unit = "degrees",
            ),
            store.fetchOneProjectIndicator(indicatorId),
        )
      }

      @Test
      fun `throws not found exception if no indicator found`() {
        assertThrows<ProjectIndicatorNotFoundException> {
          store.fetchOneProjectIndicator(ProjectIndicatorId(-1))
        }
      }

      @Test
      fun `sorted by reference correctly`() {
        insertOrganization()
        val projectId = insertProject()

        val nullId1 = insertProjectIndicator(refId = null)
        val indicatorId1 = insertProjectIndicator(refId = "2.0.2")
        val nullId2 = insertProjectIndicator(refId = null)
        val duplicateId = insertProjectIndicator(refId = "1.0")
        val indicatorId2 = insertProjectIndicator(refId = "10.0")
        val indicatorId3 = insertProjectIndicator(refId = "1.0")
        val indicatorId4 = insertProjectIndicator(refId = "2.0")
        val indicatorId5 = insertProjectIndicator(refId = "1.1")
        val indicatorId6 = insertProjectIndicator(refId = "1.1.1")
        val indicatorId7 = insertProjectIndicator(refId = "1.2")

        assertEquals(
            listOf(
                duplicateId, // 1.0
                indicatorId3, // 1.0
                indicatorId5, // 1.1
                indicatorId6, // 1.1.1
                indicatorId7, // 1.2
                indicatorId4, // 2.0
                indicatorId1, // 2.0.2
                indicatorId2, // 10.0
                nullId1,
                nullId2,
            ),
            store.fetchProjectIndicatorsForProject(projectId).map { it.id },
        )
      }

      @Test
      fun `throws access denied exception for non-global role users and non-admins`() {
        insertOrganization()
        insertOrganizationUser(role = Role.Contributor)
        val projectId = insertProject()
        val indicatorId =
            insertProjectIndicator(
                category = IndicatorCategory.Climate,
                description = "Climate common indicator description",
                name = "Climate Common Indicator",
                projectId = projectId,
                refId = "3.0",
                level = IndicatorLevel.Process,
            )

        deleteUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
        assertThrows<AccessDeniedException> { store.fetchOneProjectIndicator(indicatorId) }

        deleteOrganizationUser()
        insertOrganizationUser(role = Role.Admin)
        assertDoesNotThrow { store.fetchOneProjectIndicator(indicatorId) }

        deleteOrganizationUser()
        insertUserGlobalRole(role = GlobalRole.ReadOnly)
        assertDoesNotThrow { store.fetchOneProjectIndicator(indicatorId) }
      }
    }

    @Nested
    inner class FetchProjectIndicatorsForProject {
      @Test
      fun `returns all project indicators for one project`() {
        insertOrganization()
        val projectId = insertProject()
        val indicatorId1 =
            insertProjectIndicator(
                category = IndicatorCategory.Climate,
                description = "Climate common indicator description",
                level = IndicatorLevel.Process,
                name = "Climate Common Indicator",
                projectId = projectId,
                refId = "3.0",
                unit = "%",
            )

        val indicatorId2 =
            insertProjectIndicator(
                category = IndicatorCategory.Community,
                description = "Community indicator description",
                isPublishable = false,
                level = IndicatorLevel.Outcome,
                name = "Community Indicator",
                projectId = projectId,
                refId = "5.0",
                unit = "meters",
            )

        val indicatorId3 =
            insertProjectIndicator(
                category = IndicatorCategory.ProjectObjectives,
                description = "Project objectives indicator description",
                level = IndicatorLevel.Goal,
                name = "Project Objectives Indicator",
                precision = 2,
                projectId = projectId,
                refId = "3.0",
                unit = "cm",
            )

        // Other project indicators will not be returned
        val otherProjectId = insertProject()
        insertProjectIndicator(projectId = otherProjectId)

        assertEquals(
            listOf(
                // Ordered by reference then ID
                ExistingProjectIndicatorModel(
                    id = indicatorId1,
                    projectId = projectId,
                    category = IndicatorCategory.Climate,
                    classId = IndicatorClass.NotCumulative,
                    description = "Climate common indicator description",
                    isPublishable = true,
                    level = IndicatorLevel.Process,
                    name = "Climate Common Indicator",
                    precision = 0,
                    refId = "3.0",
                    tfOwner = "Carbon",
                    unit = "%",
                ),
                ExistingProjectIndicatorModel(
                    id = indicatorId3,
                    projectId = projectId,
                    category = IndicatorCategory.ProjectObjectives,
                    classId = IndicatorClass.NotCumulative,
                    description = "Project objectives indicator description",
                    isPublishable = true,
                    level = IndicatorLevel.Goal,
                    name = "Project Objectives Indicator",
                    precision = 2,
                    refId = "3.0",
                    tfOwner = "Carbon",
                    unit = "cm",
                ),
                ExistingProjectIndicatorModel(
                    id = indicatorId2,
                    projectId = projectId,
                    category = IndicatorCategory.Community,
                    classId = IndicatorClass.NotCumulative,
                    description = "Community indicator description",
                    isPublishable = false,
                    level = IndicatorLevel.Outcome,
                    name = "Community Indicator",
                    precision = 0,
                    refId = "5.0",
                    tfOwner = "Carbon",
                    unit = "meters",
                ),
            ),
            store.fetchProjectIndicatorsForProject(projectId),
        )
      }

      @Test
      fun `throws access denied exception for non-global role users and non-admins`() {
        insertOrganization()
        insertOrganizationUser(role = Role.Contributor)
        val projectId = insertProject()

        deleteUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
        assertThrows<AccessDeniedException> { store.fetchProjectIndicatorsForProject(projectId) }

        deleteOrganizationUser()
        insertOrganizationUser(role = Role.Admin)
        assertDoesNotThrow { store.fetchProjectIndicatorsForProject(projectId) }

        insertUserGlobalRole(role = GlobalRole.ReadOnly)
        assertDoesNotThrow { store.fetchProjectIndicatorsForProject(projectId) }
      }
    }

    @Nested
    inner class FetchAutoCalculatedIndicators {
      @Test
      fun `returns all auto calculated indicators, ordered by reference`() {
        val sortedAutoCalculatedIndicators =
            AutoCalculatedIndicator.entries.sortedWith { indicator1, indicator2 ->
              val indicator1Parts = indicator1.refId.split(".").map { it.toInt() }
              val indicator2Parts = indicator2.refId.split(".").map { it.toInt() }

              val size = maxOf(indicator1Parts.size, indicator2Parts.size)
              for (i in 0 until size) {
                val part1 = indicator1Parts.getOrElse(i) { 0 }
                val part2 = indicator2Parts.getOrElse(i) { 0 }
                if (part1 != part2) {
                  return@sortedWith part1.compareTo(part2)
                }
              }
              return@sortedWith 0
            }

        assertEquals(sortedAutoCalculatedIndicators, store.fetchAutoCalculatedIndicators())
      }
    }
  }

  @Nested
  inner class Create {
    @Nested
    inner class CommonIndicators {
      @Test
      fun `inserts new record`() {
        insertOrganization()
        val configuredProjects =
            List(2) {
              val projectId = insertProject()
              insertProjectReportConfig()
              projectId
            }
        insertProject()

        val existingIndicatorId =
            insertCommonIndicator(
                category = IndicatorCategory.Climate,
                description = "Climate common indicator description",
                level = IndicatorLevel.Process,
                name = "Climate Common Indicator",
                precision = 2,
                refId = "3.0",
                unit = "%",
            )

        val model =
            NewCommonIndicatorModel(
                id = null,
                active = false,
                category = IndicatorCategory.ProjectObjectives,
                classId = IndicatorClass.NotCumulative,
                description = "Project objectives indicator description",
                frequency = IndicatorFrequency.MRVCycle,
                isPublishable = true,
                level = IndicatorLevel.Goal,
                name = "Project Objectives Indicator",
                notes = "Creation notes",
                precision = 2,
                primaryDataSource = "Creation source",
                refId = "creation",
                tfOwner = "Biodiversity",
                unit = "meters",
            )

        val newIndicatorId = store.createCommonIndicator(model)
        assertTableEquals(
            configuredProjects.map { projectId ->
              ProjectCommonIndicatorsRecord(
                  active = false,
                  commonIndicatorId = newIndicatorId,
                  isPublishable = true,
                  notes = "Creation notes",
                  primaryDataSource = "Creation source",
                  projectId = projectId,
                  refId = "creation",
              )
            }
        )

        assertTableEquals(
            listOf(
                CommonIndicatorsRecord(
                    id = existingIndicatorId,
                    active = true,
                    categoryId = IndicatorCategory.Climate,
                    classId = IndicatorClass.NotCumulative,
                    description = "Climate common indicator description",
                    isPublishable = true,
                    levelId = IndicatorLevel.Process,
                    name = "Climate Common Indicator",
                    precision = 2,
                    refId = "3.0",
                    tfOwner = "Carbon",
                    unit = "%",
                ),
                CommonIndicatorsRecord(
                    active = false,
                    categoryId = IndicatorCategory.ProjectObjectives,
                    classId = IndicatorClass.NotCumulative,
                    description = "Project objectives indicator description",
                    frequencyId = IndicatorFrequency.MRVCycle,
                    id = newIndicatorId,
                    isPublishable = true,
                    levelId = IndicatorLevel.Goal,
                    name = "Project Objectives Indicator",
                    notes = "Creation notes",
                    precision = 2,
                    primaryDataSource = "Creation source",
                    refId = "creation",
                    tfOwner = "Biodiversity",
                    unit = "meters",
                ),
            )
        )
      }

      @Test
      fun `persists active = false when explicitly set`() {
        val model =
            NewCommonIndicatorModel(
                id = null,
                active = false,
                category = IndicatorCategory.ProjectObjectives,
                classId = IndicatorClass.NotCumulative,
                description = "Inactive indicator description",
                isPublishable = false,
                level = IndicatorLevel.Goal,
                name = "Inactive Common Indicator",
                precision = 0,
                refId = "9.9",
                unit = "%",
            )

        val newIndicatorId = store.createCommonIndicator(model)

        assertTableEquals(
            listOf(
                CommonIndicatorsRecord(
                    id = newIndicatorId,
                    active = false,
                    categoryId = IndicatorCategory.ProjectObjectives,
                    classId = IndicatorClass.NotCumulative,
                    description = "Inactive indicator description",
                    isPublishable = false,
                    levelId = IndicatorLevel.Goal,
                    name = "Inactive Common Indicator",
                    precision = 0,
                    refId = "9.9",
                    tfOwner = null,
                    unit = "%",
                )
            )
        )
      }

      @Test
      fun `throws access denied exception for non-accelerator admin`() {
        val model =
            NewCommonIndicatorModel(
                id = null,
                category = IndicatorCategory.ProjectObjectives,
                classId = IndicatorClass.NotCumulative,
                description = "Project objectives indicator description",
                isPublishable = true,
                name = "Project Objectives Indicator",
                precision = 2,
                refId = "1.0",
                level = IndicatorLevel.Goal,
                unit = "%",
            )

        deleteUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
        insertUserGlobalRole(role = GlobalRole.TFExpert)
        assertThrows<AccessDeniedException> { store.createCommonIndicator(model) }
        deleteUserGlobalRole(role = GlobalRole.TFExpert)
        insertOrganization()
        insertOrganizationUser(role = Role.Admin)
        assertThrows<AccessDeniedException> { store.createCommonIndicator(model) }
      }
    }

    @Nested
    inner class ProjectIndicator {
      @ParameterizedTest
      @ValueSource(booleans = [false, true])
      fun `inserts new record and restricts staff fields to accelerator admins`(orgAdmin: Boolean) {
        insertOrganization()
        val projectId = insertProject(phase = AcceleratorPhase.Phase1FeasibilityStudy)
        insertOrganizationUser(role = Role.Admin)
        if (orgAdmin) {
          deleteUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
        }
        val existingIndicatorId =
            insertProjectIndicator(
                category = IndicatorCategory.Climate,
                description = "Climate common indicator description",
                level = IndicatorLevel.Process,
                name = "Climate Common Indicator",
                precision = 0,
                projectId = projectId,
                refId = "3.0",
                unit = "meters",
            )

        val model =
            NewProjectIndicatorModel(
                id = null,
                projectId = projectId,
                category = IndicatorCategory.ProjectObjectives,
                classId = IndicatorClass.LifetimeCumulative,
                description = "Project objectives indicator description",
                frequency = IndicatorFrequency.Annual,
                isPublishable = true,
                level = IndicatorLevel.Goal,
                name = "Project Objectives Indicator",
                notes = "Project creation notes",
                precision = 2,
                primaryDataSource = "Project creation source",
                refId = null,
                tfOwner = "Biodiversity",
                unit = "%",
            )

        val newIndicatorId = store.createProjectIndicator(model)

        if (orgAdmin) {
          eventPublisher.assertEventPublished(
              PartnerProjectIndicatorAddedEvent(
                  user.fullName ?: user.email,
                  model.name,
                  projectId,
                  user.userId,
              )
          )
        } else {
          eventPublisher.assertNoEventsPublished("Accelerator admin is also an organization admin")
        }
        assertTableEquals(
            listOf(
                ProjectIndicatorsRecord(
                    id = existingIndicatorId,
                    active = true,
                    categoryId = IndicatorCategory.Climate,
                    classId = IndicatorClass.NotCumulative,
                    description = "Climate common indicator description",
                    isPublishable = true,
                    levelId = IndicatorLevel.Process,
                    name = "Climate Common Indicator",
                    precision = 0,
                    projectId = projectId,
                    refId = "3.0",
                    tfOwner = "Carbon",
                    unit = "meters",
                ),
                ProjectIndicatorsRecord(
                    id = newIndicatorId,
                    active = true,
                    categoryId = IndicatorCategory.ProjectObjectives,
                    classId = IndicatorClass.LifetimeCumulative,
                    description = "Project objectives indicator description",
                    frequencyId = IndicatorFrequency.Annual,
                    isPublishable = !orgAdmin,
                    levelId = IndicatorLevel.Goal,
                    name = "Project Objectives Indicator",
                    notes = "Project creation notes",
                    precision = 2,
                    primaryDataSource = "Project creation source",
                    projectId = projectId,
                    refId = null,
                    tfOwner = if (orgAdmin) null else "Biodiversity",
                    unit = "%",
                ),
            )
        )
      }

      @Test
      fun `persists active = false when explicitly set`() {
        insertOrganization()
        val projectId = insertProject(phase = AcceleratorPhase.Application)
        deleteUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
        insertOrganizationUser(role = Role.Owner)
        val model =
            NewProjectIndicatorModel(
                id = null,
                active = false,
                projectId = projectId,
                category = IndicatorCategory.ProjectObjectives,
                classId = IndicatorClass.NotCumulative,
                description = "Inactive project indicator description",
                isPublishable = false,
                level = IndicatorLevel.Goal,
                name = "Inactive Project Indicator",
                precision = 0,
                refId = "9.9",
                unit = "kg",
            )

        val newIndicatorId = store.createProjectIndicator(model)

        eventPublisher.assertNoEventsPublished("Project is not in an Accelerator phase")
        assertTableEquals(
            listOf(
                ProjectIndicatorsRecord(
                    id = newIndicatorId,
                    active = false,
                    categoryId = IndicatorCategory.ProjectObjectives,
                    classId = IndicatorClass.NotCumulative,
                    description = "Inactive project indicator description",
                    isPublishable = false,
                    levelId = IndicatorLevel.Goal,
                    name = "Inactive Project Indicator",
                    precision = 0,
                    projectId = projectId,
                    refId = "9.9",
                    tfOwner = null,
                    unit = "kg",
                )
            )
        )
      }

      @Test
      fun `throws access denied exception for non-accelerator admin`() {
        insertOrganization()
        val projectId = insertProject()
        val model =
            NewProjectIndicatorModel(
                id = null,
                category = IndicatorCategory.ProjectObjectives,
                classId = IndicatorClass.NotCumulative,
                description = "Project objectives indicator description",
                isPublishable = true,
                name = "Project Objectives Indicator",
                precision = 2,
                projectId = projectId,
                refId = "1.0",
                level = IndicatorLevel.Goal,
            )

        deleteUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
        insertUserGlobalRole(role = GlobalRole.TFExpert)
        insertOrganizationUser(role = Role.Contributor)
        assertThrows<AccessDeniedException> { store.createProjectIndicator(model) }
        insertOrganizationUser(role = Role.Admin)
        insertOrganization()
        val outsideProjectId = insertProject()
        assertThrows<ProjectNotFoundException> {
          store.createProjectIndicator(model.copy(projectId = outsideProjectId))
        }
        eventPublisher.assertNoEventsPublished("Failed indicator creations")
      }
    }
  }

  @Nested
  inner class Update {
    @Nested
    inner class CommonIndicators {
      @Test
      fun `updates existing record`() {
        val existingIndicatorId =
            insertCommonIndicator(
                category = IndicatorCategory.Climate,
                description = "Climate common indicator description",
                level = IndicatorLevel.Process,
                name = "Climate Common Indicator",
                precision = 0,
                refId = "3.0",
                unit = "%",
            )

        val updated =
            ExistingCommonIndicatorModel(
                id = CommonIndicatorId(99), // this field is ignored
                category = IndicatorCategory.ProjectObjectives,
                classId = IndicatorClass.LifetimeCumulative,
                description = "Project objectives indicator description",
                frequency = IndicatorFrequency.BiAnnual,
                isPublishable = false,
                level = IndicatorLevel.Goal,
                name = "Project Objectives Indicator",
                notes = "Updated notes",
                precision = 2,
                primaryDataSource = "Updated source",
                refId = null,
                tfOwner = "Biodiversity",
                unit = "meters",
            )

        store.updateCommonIndicator(existingIndicatorId) { updated }

        assertTableEquals(
            listOf(
                CommonIndicatorsRecord(
                    id = existingIndicatorId,
                    active = true,
                    categoryId = IndicatorCategory.ProjectObjectives,
                    classId = IndicatorClass.LifetimeCumulative,
                    description = "Project objectives indicator description",
                    frequencyId = IndicatorFrequency.BiAnnual,
                    isPublishable = false,
                    levelId = IndicatorLevel.Goal,
                    name = "Project Objectives Indicator",
                    notes = "Updated notes",
                    precision = 2,
                    primaryDataSource = "Updated source",
                    refId = null,
                    tfOwner = "Biodiversity",
                    unit = "meters",
                )
            )
        )
        insertOrganization()
        val otherIndicatorId = insertCommonIndicator()
        val projectIds =
            List(2) {
              val projectId = insertProject()
              insertProjectCommonIndicator(commonIndicatorId = existingIndicatorId, refId = "old")
              projectId
            }
        insertProjectCommonIndicator(commonIndicatorId = otherIndicatorId, refId = "other")

        val expected =
            projectIds.map { projectId ->
              ProjectCommonIndicatorsRecord(
                  active = false,
                  commonIndicatorId = existingIndicatorId,
                  isPublishable = true,
                  notes = "Notes",
                  primaryDataSource = "Source",
                  projectId = projectId,
                  refId = "2.0",
              )
            } +
                ProjectCommonIndicatorsRecord(
                    active = true,
                    commonIndicatorId = otherIndicatorId,
                    isPublishable = false,
                    projectId = inserted.projectId,
                    refId = "other",
                )
        store.updateCommonIndicator(existingIndicatorId) {
          it.copy(
              active = false,
              isPublishable = true,
              notes = "Notes",
              primaryDataSource = "Source",
              refId = "2.0",
          )
        }
        assertTableEquals(expected)
        store.updateCommonIndicator(existingIndicatorId) {
          it.copy(
              active = true,
              isPublishable = false,
              notes = null,
              primaryDataSource = null,
              refId = null,
          )
        }
        expected
            .filter { it.commonIndicatorId == existingIndicatorId }
            .forEach { record ->
              record.active = true
              record.isPublishable = false
              record.notes = null
              record.primaryDataSource = null
              record.refId = null
            }
        assertTableEquals(expected)
      }

      @Test
      fun `persists active change from true to false`() {
        val existingIndicatorId =
            insertCommonIndicator(
                active = true,
                category = IndicatorCategory.Climate,
                description = "Climate common indicator description",
                level = IndicatorLevel.Process,
                name = "Climate Common Indicator",
                refId = "3.0",
                unit = "%",
            )

        store.updateCommonIndicator(existingIndicatorId) { it.copy(active = false) }

        assertTableEquals(
            listOf(
                CommonIndicatorsRecord(
                    id = existingIndicatorId,
                    active = false,
                    categoryId = IndicatorCategory.Climate,
                    classId = IndicatorClass.NotCumulative,
                    description = "Climate common indicator description",
                    isPublishable = true,
                    levelId = IndicatorLevel.Process,
                    name = "Climate Common Indicator",
                    precision = 0,
                    refId = "3.0",
                    tfOwner = "Carbon",
                    unit = "%",
                )
            )
        )
      }

      @Test
      fun `throws access denied exception for non-accelerator admin`() {
        val existingIndicatorId =
            insertCommonIndicator(
                category = IndicatorCategory.Climate,
                description = "Climate common indicator description",
                name = "Climate Common Indicator",
                refId = "3.0",
                level = IndicatorLevel.Process,
                unit = "%",
            )

        deleteUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
        insertUserGlobalRole(role = GlobalRole.TFExpert)
        assertThrows<AccessDeniedException> {
          store.updateCommonIndicator(existingIndicatorId) { it.copy(refId = "1.0") }
        }
      }
    }
  }

  @Nested
  inner class ProjectIndicators {
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `updates existing record and preserves staff fields for org owners`(orgOwner: Boolean) {
      insertOrganization()
      val projectId = insertProject()
      if (orgOwner) {
        deleteUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
        insertOrganizationUser(role = Role.Owner)
      }
      val existingIndicatorId =
          insertProjectIndicator(
              category = IndicatorCategory.Climate,
              description = "Climate common indicator description",
              isPublishable = false,
              level = IndicatorLevel.Process,
              name = "Climate Common Indicator",
              precision = 0,
              projectId = projectId,
              refId = "3.0",
              unit = "feet",
          )

      val updated =
          ExistingProjectIndicatorModel(
              id = ProjectIndicatorId(99), // this field is ignored
              category = IndicatorCategory.ProjectObjectives,
              classId = IndicatorClass.NotCumulative,
              description = "Project objectives indicator description",
              frequency = IndicatorFrequency.MRVCycle,
              isPublishable = true,
              level = IndicatorLevel.Goal,
              name = "Project Objectives Indicator",
              notes = "Project updated notes",
              precision = 2,
              primaryDataSource = "Project updated source",
              projectId = ProjectId(99), // this field is ignored
              refId = null,
              tfOwner = "Biodiversity",
              unit = "inches",
          )

      val original = dslContext.selectFrom(PROJECT_INDICATORS).fetchSingle()
      val otherProjectId = insertProject()
      assertThrows<ProjectIndicatorNotFoundException> {
        store.updateProjectIndicator(existingIndicatorId, otherProjectId) { updated }
      }
      assertTableEquals(listOf(original))

      assertThrows<ProjectIndicatorNotFoundException> {
        store.updateProjectIndicator(ProjectIndicatorId(-1), projectId) { updated }
      }
      store.updateProjectIndicator(existingIndicatorId, projectId) { updated }

      assertTableEquals(
          listOf(
              ProjectIndicatorsRecord(
                  active = true,
                  categoryId = IndicatorCategory.ProjectObjectives,
                  classId = IndicatorClass.NotCumulative,
                  description = "Project objectives indicator description",
                  frequencyId = IndicatorFrequency.MRVCycle,
                  id = existingIndicatorId,
                  isPublishable = !orgOwner,
                  levelId = IndicatorLevel.Goal,
                  name = "Project Objectives Indicator",
                  notes = "Project updated notes",
                  precision = 2,
                  primaryDataSource = "Project updated source",
                  projectId = projectId,
                  refId = null,
                  tfOwner = if (orgOwner) original.tfOwner else "Biodiversity",
                  unit = "inches",
              )
          )
      )
    }

    @Test
    fun `persists active change from true to false`() {
      insertOrganization()
      val projectId = insertProject()
      val existingIndicatorId =
          insertProjectIndicator(
              active = true,
              category = IndicatorCategory.Climate,
              description = "Climate project indicator description",
              level = IndicatorLevel.Process,
              name = "Climate Project Indicator",
              projectId = projectId,
              refId = "3.0",
              unit = "feet",
          )

      store.updateProjectIndicator(existingIndicatorId) { it.copy(active = false) }

      assertTableEquals(
          listOf(
              ProjectIndicatorsRecord(
                  id = existingIndicatorId,
                  active = false,
                  categoryId = IndicatorCategory.Climate,
                  classId = IndicatorClass.NotCumulative,
                  description = "Climate project indicator description",
                  isPublishable = true,
                  levelId = IndicatorLevel.Process,
                  name = "Climate Project Indicator",
                  precision = 0,
                  projectId = projectId,
                  refId = "3.0",
                  tfOwner = "Carbon",
                  unit = "feet",
              )
          )
      )
    }

    @Test
    fun `throws access denied exception for non-accelerator admin`() {
      insertOrganization()
      val projectId = insertProject()
      val existingIndicatorId =
          insertProjectIndicator(
              category = IndicatorCategory.Climate,
              description = "Climate common indicator description",
              name = "Climate Common Indicator",
              projectId = projectId,
              refId = "3.0",
              level = IndicatorLevel.Process,
          )

      deleteUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
      insertUserGlobalRole(role = GlobalRole.TFExpert)
      assertThrows<AccessDeniedException> {
        store.updateProjectIndicator(existingIndicatorId) { it.copy(refId = "1.0") }
      }
      insertOrganizationUser(role = Role.Contributor)
      assertThrows<AccessDeniedException> {
        store.updateProjectIndicator(existingIndicatorId, projectId) { it.copy(refId = "1.0") }
      }
    }
  }

  @Nested
  inner class ProjectSettings {

    private lateinit var projectId: ProjectId
    private lateinit var otherProjectId: ProjectId

    @Test
    fun `notifies on effective edits to each type of partner indicator`() {
      deleteUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
      val partner = insertProject(phase = AcceleratorPhase.Phase1FeasibilityStudy)
      val custom = insertProjectIndicator(projectId = partner, name = "Custom")
      val common = insertCommonIndicator(name = "Common")
      insertProjectCommonIndicator(projectId = partner, commonIndicatorId = common)
      val auto = AutoCalculatedIndicator.SeedsCollected
      insertProjectAutoCalculatedIndicator(projectId = partner, autoCalculatedIndicatorId = auto)
      val commonModel = store.fetchCommonIndicatorsForProject(partner).single()
      val autoModel = store.fetchAutoCalculatedIndicatorsForProject(partner).single()

      store.updateProjectIndicator(custom, partner) { it.copy(isPublishable = !it.isPublishable) }
      store.updateCommonIndicatorForProject(partner, common, commonModel.copy(name = "Ignored"))
      store.updateAutoCalculatedIndicatorForProject(
          partner,
          auto,
          autoModel.active,
          !autoModel.isPublishable,
          autoModel.notes,
          autoModel.refId,
      )
      eventPublisher.assertNoEventsPublished("No persisted fields changed")

      val actor = user.fullName ?: user.email
      store.updateProjectIndicator(custom, partner) { it.copy(name = "Renamed custom indicator") }
      eventPublisher.assertEventPublished(
          PartnerProjectIndicatorUpdatedEvent(
              actor,
              listOf(ReportingChange(ReportingField.Name, "Custom", "Renamed custom indicator")),
              "Custom",
              partner,
              user.userId,
          )
      )
      store.updateProjectIndicator(custom, partner) { it.copy(description = "New definition") }
      eventPublisher.assertEventPublished(
          PartnerProjectIndicatorUpdatedEvent(
              actor,
              listOf(ReportingChange(ReportingField.Definition)),
              "Renamed custom indicator",
              partner,
              user.userId,
          )
      )
      store.updateCommonIndicatorForProject(partner, common, commonModel.copy(refId = "new"))
      eventPublisher.assertEventPublished(
          PartnerProjectIndicatorUpdatedEvent(
              actor,
              listOf(ReportingChange(ReportingField.RefId, commonModel.refId, "new")),
              "Common",
              partner,
              user.userId,
          )
      )
      store.updateAutoCalculatedIndicatorForProject(
          partner,
          auto,
          autoModel.active,
          autoModel.isPublishable,
          "New notes",
          autoModel.refId,
      )
      eventPublisher.assertEventPublished(
          PartnerProjectIndicatorUpdatedEvent(
              actor,
              listOf(ReportingChange(ReportingField.Notes)),
              auto.jsonValue,
              partner,
              user.userId,
          )
      )
    }

    @BeforeEach
    fun setup() {
      insertOrganization()
      projectId = insertProject(phase = AcceleratorPhase.Phase1FeasibilityStudy)
      otherProjectId = insertProject(phase = AcceleratorPhase.Phase1FeasibilityStudy)
      insertOrganizationUser(role = Role.Admin)
    }

    @Test
    fun `lists common settings for only the selected project including inactive rows`() {
      insertCommonIndicator()
      assertEquals(emptyList<Any>(), store.fetchCommonIndicatorsForProject(projectId))
      val applicantId = insertProject(phase = AcceleratorPhase.Application)
      insertProjectCommonIndicator(projectId = applicantId)
      val refs = listOf(null, "1", "1")
      val models = refs.map { refId ->
        val id =
            insertCommonIndicator(
                notes = "global",
                primaryDataSource = "global",
                refId = "global",
            )
        insertProjectCommonIndicator(
            active = false,
            commonIndicatorId = id,
            isPublishable = true,
            notes = "project",
            primaryDataSource = "source",
            projectId = projectId,
            refId = refId,
        )
        insertProjectCommonIndicator(
            commonIndicatorId = id,
            projectId = otherProjectId,
            refId = "other",
        )
        ExistingCommonIndicatorModel(
            active = false,
            category = IndicatorCategory.ProjectObjectives,
            classId = IndicatorClass.NotCumulative,
            description = null,
            id = id,
            isPublishable = true,
            level = IndicatorLevel.Goal,
            name = "Indicator name",
            notes = "project",
            precision = 0,
            primaryDataSource = "source",
            refId = refId,
            tfOwner = "Carbon",
        )
      }
      assertEquals(
          listOf(models[1], models[2], models[0]),
          store.fetchCommonIndicatorsForProject(projectId),
      )
      assertEquals(
          models.map {
            it.copy(
                active = true,
                isPublishable = false,
                notes = null,
                primaryDataSource = null,
                refId = "other",
            )
          },
          store.fetchCommonIndicatorsForProject(otherProjectId),
      )
      assertEquals(
          emptyList<ExistingCommonIndicatorModel>(),
          store.fetchCommonIndicatorsForProject(applicantId),
      )
    }

    @Test
    fun `lists auto-calculated settings ordered by project reference and indicator ID`() {
      assertEquals(emptyList<Any>(), store.fetchAutoCalculatedIndicatorsForProject(projectId))
      val indicators =
          listOf(
              AutoCalculatedIndicator.SeedsCollected,
              AutoCalculatedIndicator.Seedlings,
              AutoCalculatedIndicator.TreesPlanted,
          )
      val models = indicators.mapIndexed { index, indicator ->
        val refId = if (index == 0) null else "1"
        insertProjectAutoCalculatedIndicator(
            active = false,
            autoCalculatedIndicatorId = indicator,
            isPublishable = true,
            notes = "project",
            primaryDataSource = "source",
            projectId = projectId,
            refId = refId,
        )
        ProjectAutoCalculatedIndicatorModel(
            active = false,
            indicator = indicator,
            isPublishable = true,
            notes = "project",
            primaryDataSource = "source",
            refId = refId,
        )
      }
      insertProjectAutoCalculatedIndicator(
          autoCalculatedIndicatorId = AutoCalculatedIndicator.HectaresPlanted,
          projectId = otherProjectId,
      )
      assertEquals(
          listOf(models[1], models[2], models[0]),
          store.fetchAutoCalculatedIndicatorsForProject(projectId),
      )
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `updates one project's common settings and restricts shared changes to staff`(
        orgAdmin: Boolean
    ) {
      if (orgAdmin) {
        deleteUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
      }
      insertCommonIndicator(
          active = false,
          isPublishable = true,
          notes = "global",
          primaryDataSource = "global",
          refId = "global",
      )
      insertProjectCommonIndicator(
          active = false,
          commonIndicatorId = inserted.commonIndicatorId,
          isPublishable = true,
          projectId = projectId,
          refId = "old",
      )
      insertProjectCommonIndicator(
          commonIndicatorId = inserted.commonIndicatorId,
          projectId = otherProjectId,
          refId = "other",
      )
      val expectedGlobal =
          dslContext
              .selectFrom(COMMON_INDICATORS)
              .where(COMMON_INDICATORS.ID.eq(inserted.commonIndicatorId))
              .fetchSingle()
      val model =
          ExistingCommonIndicatorModel(
              active = true,
              category = IndicatorCategory.Climate,
              classId = IndicatorClass.LifetimeCumulative,
              description = "New description",
              frequency = IndicatorFrequency.Annual,
              id = inserted.commonIndicatorId,
              isPublishable = false,
              level = IndicatorLevel.Output,
              name = "New name",
              notes = "New notes",
              precision = 2,
              primaryDataSource = "New source",
              refId = null,
              tfOwner = "Owner",
              unit = "%",
          )
      store.updateCommonIndicatorForProject(projectId, inserted.commonIndicatorId, model)
      val unconfiguredProjectId = insertProject()
      listOf(inserted.commonIndicatorId, CommonIndicatorId(-1)).forEach { missingId ->
        assertThrows<CommonIndicatorNotFoundException> {
          store.updateCommonIndicatorForProject(
              unconfiguredProjectId,
              missingId,
              model.copy(name = "Must not change"),
          )
        }
      }

      if (!orgAdmin) {
        expectedGlobal.apply {
          categoryId = model.category
          classId = model.classId
          description = model.description
          frequencyId = model.frequency
          levelId = model.level
          name = model.name
          precision = model.precision
          tfOwner = model.tfOwner
          unit = model.unit
        }
      }
      assertTableEquals(expectedGlobal)
      assertTableEquals(
          listOf(
              ProjectCommonIndicatorsRecord(
                  active = true,
                  commonIndicatorId = inserted.commonIndicatorId,
                  isPublishable = orgAdmin,
                  notes = "New notes",
                  primaryDataSource = "New source",
                  projectId = projectId,
                  refId = null,
              ),
              ProjectCommonIndicatorsRecord(
                  active = true,
                  commonIndicatorId = inserted.commonIndicatorId,
                  isPublishable = false,
                  projectId = otherProjectId,
                  refId = "other",
              ),
          )
      )
      val shared = CommonIndicatorModel.of(expectedGlobal)
      assertEquals(
          listOf(
              shared.copy(
                  active = true,
                  isPublishable = orgAdmin,
                  notes = "New notes",
                  primaryDataSource = "New source",
                  refId = null,
              )
          ),
          store.fetchCommonIndicatorsForProject(projectId),
      )
      assertEquals(
          listOf(
              shared.copy(
                  active = true,
                  isPublishable = false,
                  notes = null,
                  primaryDataSource = null,
                  refId = "other",
              )
          ),
          store.fetchCommonIndicatorsForProject(otherProjectId),
      )
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `updates one project's auto-calculated settings and restricts publishing to staff`(
        orgAdmin: Boolean
    ) {
      if (orgAdmin) {
        deleteUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
      }
      val indicator = AutoCalculatedIndicator.SeedsCollected
      insertProjectAutoCalculatedIndicator(
          autoCalculatedIndicatorId = indicator,
          primaryDataSource = "Manual source",
          projectId = projectId,
          refId = "old",
      )
      insertProjectAutoCalculatedIndicator(
          autoCalculatedIndicatorId = indicator,
          primaryDataSource = "Other source",
          projectId = otherProjectId,
          refId = "other",
      )
      val expectedGlobal = dslContext.selectFrom(AUTO_CALCULATED_INDICATORS).fetch()
      listOf(null to null, "2.0" to "2.0").forEach { (refId, expectedRefId) ->
        store.updateAutoCalculatedIndicatorForProject(
            projectId,
            indicator,
            active = false,
            isPublishable = true,
            notes = "New notes",
            refId = refId,
        )
        assertTableEquals(
            listOf(
                ProjectAutoCalculatedIndicatorsRecord(
                    active = false,
                    autoCalculatedIndicatorId = indicator,
                    isPublishable = !orgAdmin,
                    notes = "New notes",
                    primaryDataSource = "Manual source",
                    projectId = projectId,
                    refId = expectedRefId,
                ),
                ProjectAutoCalculatedIndicatorsRecord(
                    active = true,
                    autoCalculatedIndicatorId = indicator,
                    isPublishable = false,
                    primaryDataSource = "Other source",
                    projectId = otherProjectId,
                    refId = "other",
                ),
            )
        )
      }
      assertTableEquals(expectedGlobal)
      assertThrows<ProjectAutoCalculatedIndicatorNotFoundException> {
        store.updateAutoCalculatedIndicatorForProject(
            projectId,
            AutoCalculatedIndicator.Seedlings,
            active = true,
            isPublishable = false,
            notes = null,
            refId = null,
        )
      }
    }

    @Test
    fun `requires read permission for project lists and manage permission for updates`() {
      insertCommonIndicator()
      val model = store.fetchOneCommonIndicator(inserted.commonIndicatorId)
      deleteUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
      deleteOrganizationUser()
      insertOrganizationUser(role = Role.Contributor)
      assertThrows<AccessDeniedException> { store.fetchCommonIndicatorsForProject(projectId) }
      assertThrows<AccessDeniedException> {
        store.fetchAutoCalculatedIndicatorsForProject(projectId)
      }
      assertThrows<AccessDeniedException> {
        store.updateCommonIndicatorForProject(projectId, inserted.commonIndicatorId, model)
      }
      assertThrows<AccessDeniedException> {
        store.updateAutoCalculatedIndicatorForProject(
            projectId,
            AutoCalculatedIndicator.SeedsCollected,
            active = true,
            isPublishable = false,
            notes = null,
            refId = null,
        )
      }
      deleteOrganizationUser()
      insertOrganizationUser(role = Role.Admin)
      assertEquals(emptyList<Any>(), store.fetchCommonIndicatorsForProject(projectId))
      assertEquals(emptyList<Any>(), store.fetchAutoCalculatedIndicatorsForProject(projectId))
      insertOrganization()
      val outsideProjectId = insertProject()
      assertThrows<ProjectNotFoundException> {
        store.updateCommonIndicatorForProject(outsideProjectId, inserted.commonIndicatorId, model)
      }
      assertThrows<ProjectNotFoundException> {
        store.updateAutoCalculatedIndicatorForProject(
            outsideProjectId,
            AutoCalculatedIndicator.SeedsCollected,
            active = true,
            isPublishable = false,
            notes = null,
            refId = null,
        )
      }
    }
  }
}
