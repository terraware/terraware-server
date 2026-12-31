package com.terraformation.backend.notification

import com.terraformation.backend.RunsAsUser
import com.terraformation.backend.TestEventPublisher
import com.terraformation.backend.TestSingletons
import com.terraformation.backend.accelerator.PartnerReportingNotifier
import com.terraformation.backend.accelerator.ProjectAcceleratorDetailsService
import com.terraformation.backend.accelerator.db.ActivityStore
import com.terraformation.backend.accelerator.db.DeliverableStore
import com.terraformation.backend.accelerator.db.ModuleEventStore
import com.terraformation.backend.accelerator.db.ModuleStore
import com.terraformation.backend.accelerator.db.ProjectAcceleratorDetailsStore
import com.terraformation.backend.accelerator.db.ReportStore
import com.terraformation.backend.accelerator.event.AcceleratorReportPublishedEvent
import com.terraformation.backend.accelerator.event.AcceleratorReportUpcomingEvent
import com.terraformation.backend.accelerator.event.ActivityCreatedEvent
import com.terraformation.backend.accelerator.event.ApplicationSubmittedEvent
import com.terraformation.backend.accelerator.event.DeliverableReadyForReviewEvent
import com.terraformation.backend.accelerator.event.DeliverableStatusUpdatedEvent
import com.terraformation.backend.accelerator.event.ModuleEventStartingEvent
import com.terraformation.backend.accelerator.event.ParticipantProjectSpeciesAddedToProjectNotificationDueEvent
import com.terraformation.backend.accelerator.event.ParticipantProjectSpeciesApprovedSpeciesEditedNotificationDueEvent
import com.terraformation.backend.accelerator.event.PartnerProjectIndicatorAddedEvent
import com.terraformation.backend.accelerator.event.PartnerProjectIndicatorUpdatedEvent
import com.terraformation.backend.accelerator.event.PartnerReportSettingsUpdatedEvent
import com.terraformation.backend.accelerator.event.RateLimitedAcceleratorReportSubmittedEvent
import com.terraformation.backend.accelerator.model.ReportingChange
import com.terraformation.backend.accelerator.model.ReportingField
import com.terraformation.backend.accelerator.variables.AcceleratorProjectVariableValuesService
import com.terraformation.backend.assertIsEventListener
import com.terraformation.backend.auth.InMemoryKeycloakAdminClient
import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.config.TerrawareServerConfig
import com.terraformation.backend.customer.db.FacilityStore
import com.terraformation.backend.customer.db.NotificationStore
import com.terraformation.backend.customer.db.OrganizationStore
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.db.PermissionStore
import com.terraformation.backend.customer.db.ProjectStore
import com.terraformation.backend.customer.db.UserInternalInterestsStore
import com.terraformation.backend.customer.db.UserStore
import com.terraformation.backend.customer.db.WithdrawalCustomPurposeHelper
import com.terraformation.backend.customer.event.FacilityIdleEvent
import com.terraformation.backend.customer.event.TerraformationContactMissingEvent
import com.terraformation.backend.customer.event.UserAddedToOrganizationEvent
import com.terraformation.backend.customer.event.UserAddedToTerrawareEvent
import com.terraformation.backend.customer.model.SystemUser
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.EntityLocker
import com.terraformation.backend.db.IdentifierGenerator
import com.terraformation.backend.db.accelerator.AcceleratorPhase
import com.terraformation.backend.db.accelerator.ActivityType
import com.terraformation.backend.db.accelerator.DeliverableCategory
import com.terraformation.backend.db.accelerator.DeliverableId
import com.terraformation.backend.db.accelerator.EventType
import com.terraformation.backend.db.accelerator.InternalInterest
import com.terraformation.backend.db.accelerator.ReportStatus
import com.terraformation.backend.db.accelerator.SubmissionId
import com.terraformation.backend.db.accelerator.SubmissionStatus
import com.terraformation.backend.db.default_schema.FacilityId
import com.terraformation.backend.db.default_schema.FacilityType
import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.default_schema.NotificationType
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.ProjectInternalRole
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.default_schema.SeedFundReportId
import com.terraformation.backend.db.default_schema.SeedFundReportStatus
import com.terraformation.backend.db.default_schema.UserId
import com.terraformation.backend.db.default_schema.UserType
import com.terraformation.backend.db.default_schema.tables.pojos.NotificationsRow
import com.terraformation.backend.db.default_schema.tables.references.NOTIFICATIONS
import com.terraformation.backend.db.docprod.VariableType
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.documentproducer.db.DocumentStore
import com.terraformation.backend.documentproducer.db.VariableOwnerStore
import com.terraformation.backend.documentproducer.db.VariableStore
import com.terraformation.backend.documentproducer.db.VariableValueStore
import com.terraformation.backend.documentproducer.event.CompletedSectionVariableUpdatedEvent
import com.terraformation.backend.documentproducer.event.QuestionsDeliverableStatusUpdatedEvent
import com.terraformation.backend.documentproducer.model.StableIds
import com.terraformation.backend.dummyKeycloakInfo
import com.terraformation.backend.email.EmailService
import com.terraformation.backend.email.WebAppUrls
import com.terraformation.backend.funder.db.FundingEntityStore
import com.terraformation.backend.i18n.Messages
import com.terraformation.backend.i18n.currentLocale
import com.terraformation.backend.mockUser
import com.terraformation.backend.nursery.event.NurserySeedlingBatchReadyEvent
import com.terraformation.backend.plantingmanagement.db.PlantingSeasonAllocatedSpeciesStore
import com.terraformation.backend.plantingmanagement.db.PlantingSeasonScheduledDatesStore
import com.terraformation.backend.plantingmanagement.db.PlantingSeasonSpeciesTargetsStore
import com.terraformation.backend.plantingmanagement.db.PlantingSeasonStore
import com.terraformation.backend.report.event.SeedFundReportCreatedEvent
import com.terraformation.backend.report.model.SeedFundReportMetadata
import com.terraformation.backend.seedbank.db.AccessionHelper
import com.terraformation.backend.seedbank.db.AccessionStore
import com.terraformation.backend.seedbank.db.BagStore
import com.terraformation.backend.seedbank.db.GeolocationStore
import com.terraformation.backend.seedbank.db.ViabilityTestStore
import com.terraformation.backend.seedbank.db.WithdrawalStore
import com.terraformation.backend.seedbank.event.AccessionDryingEndEvent
import com.terraformation.backend.seedbank.model.AccessionModel
import com.terraformation.backend.species.db.SpeciesStore
import com.terraformation.backend.splat.event.SplatGenerationCompletedEvent
import com.terraformation.backend.splat.event.SplatGenerationFailedEvent
import com.terraformation.backend.splat.event.SplatMarkedNeedsAttentionEvent
import com.terraformation.backend.tracking.db.ObservationStore
import com.terraformation.backend.tracking.db.PlantingSiteStore
import com.terraformation.backend.tracking.event.ObservationNotScheduledNotificationEvent
import com.terraformation.backend.tracking.event.ObservationStartedEvent
import com.terraformation.backend.tracking.event.ObservationUpcomingNotificationDueEvent
import com.terraformation.backend.tracking.event.PlantingSeasonStartedEvent
import com.terraformation.backend.tracking.event.ScheduleObservationNotificationEvent
import com.terraformation.backend.tracking.event.ScheduleObservationReminderNotificationEvent
import com.terraformation.backend.tracking.model.ExistingObservationModel
import com.terraformation.backend.util.GeometrySimplifier
import com.terraformation.backend.util.mockDeliverable
import freemarker.template.Configuration
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired

internal class NotificationServiceAppTest : DatabaseTest(), RunsAsUser {
  override val user: TerrawareUser = mockUser()
  val deliverable = mockDeliverable()

  @Autowired private lateinit var config: TerrawareServerConfig

  private lateinit var facilityId: FacilityId
  private lateinit var organizationId: OrganizationId
  private lateinit var otherUserId: UserId

  private val messages: Messages = Messages()
  private val publisher = TestEventPublisher()

  private lateinit var accessionStore: AccessionStore
  private lateinit var activityStore: ActivityStore
  private lateinit var deliverableStore: DeliverableStore
  private lateinit var documentStore: DocumentStore
  private lateinit var facilityStore: FacilityStore
  private lateinit var moduleEventStore: ModuleEventStore
  private lateinit var moduleStore: ModuleStore
  private lateinit var notificationStore: NotificationStore
  private lateinit var organizationStore: OrganizationStore
  private lateinit var parentFetcher: ParentFetcher
  private val plantingSeasonAllocatedSpeciesStore: PlantingSeasonAllocatedSpeciesStore = mockk()
  private val plantingSeasonScheduledDatesStore: PlantingSeasonScheduledDatesStore = mockk()
  private val plantingSeasonSpeciesTargetsStore: PlantingSeasonSpeciesTargetsStore = mockk()
  private val plantingSeasonStore: PlantingSeasonStore = mockk()
  private lateinit var plantingSiteStore: PlantingSiteStore
  private lateinit var projectAcceleratorDetailsService: ProjectAcceleratorDetailsService
  private lateinit var projectStore: ProjectStore
  private lateinit var reportStore: ReportStore
  private lateinit var speciesStore: SpeciesStore
  private lateinit var userInternalInterestsStore: UserInternalInterestsStore
  private lateinit var userStore: UserStore
  private lateinit var variableOwnerStore: VariableOwnerStore
  private lateinit var variableStore: VariableStore
  private lateinit var webAppUrls: WebAppUrls
  private val emailService: EmailService = mockk(relaxed = true)
  private val fundingEntityStore: FundingEntityStore = mockk(relaxed = true)
  private val mockGeometrySimplifier = mockk<GeometrySimplifier>()
  private val observationStore: ObservationStore = mockk(relaxed = true)
  private lateinit var service: NotificationService

  @BeforeEach
  fun setUp() {
    every { mockGeometrySimplifier.simplify(any(), any()) } answers { firstArg() }

    organizationId = insertOrganization()
    facilityId = insertFacility()

    parentFetcher = ParentFetcher(dslContext)

    accessionStore =
        AccessionStore(
            AccessionHelper(parentFetcher),
            dslContext,
            BagStore(dslContext),
            facilitiesDao,
            GeolocationStore(dslContext, clock),
            ViabilityTestStore(dslContext, parentFetcher, publisher),
            parentFetcher,
            WithdrawalStore(
                dslContext,
                clock,
                mockk(),
                parentFetcher,
                publisher,
                WithdrawalCustomPurposeHelper(clock, dslContext, parentFetcher),
            ),
            clock,
            publisher,
            mockk(),
            IdentifierGenerator(clock, dslContext),
        )
    activityStore = ActivityStore(clock, dslContext, publisher, parentFetcher)
    deliverableStore = DeliverableStore(dslContext)
    documentStore =
        DocumentStore(
            clock,
            documentSavedVersionsDao,
            documentsDao,
            dslContext,
            documentTemplatesDao,
        )
    facilityStore =
        FacilityStore(
            clock,
            mockk(),
            dslContext,
            publisher,
            facilitiesDao,
            messages,
            organizationsDao,
            subLocationsDao,
        )
    moduleEventStore = ModuleEventStore(clock, dslContext, publisher, eventsDao)
    moduleStore = ModuleStore(dslContext)
    notificationStore = NotificationStore(dslContext, clock)
    organizationStore = OrganizationStore(clock, dslContext, organizationsDao, publisher)
    plantingSiteStore =
        PlantingSiteStore(
            clock,
            TestSingletons.countryDetector,
            dslContext,
            EntityLocker(dslContext),
            publisher,
            mockGeometrySimplifier,
            IdentifierGenerator(clock, dslContext),
            monitoringPlotsDao,
            parentFetcher,
            plantingSitesDao,
            publisher,
            strataDao,
            substrataDao,
        )
    projectStore = ProjectStore(clock, dslContext, publisher, parentFetcher, projectsDao)
    reportStore =
        ReportStore(
            clock,
            dslContext,
            publisher,
            messages,
            ParentFetcher(dslContext),
            PartnerReportingNotifier(publisher, parentFetcher),
            reportsDao,
            SystemUser(usersDao),
        )
    speciesStore =
        SpeciesStore(
            clock,
            dslContext,
            publisher,
            speciesDao,
            speciesEcosystemTypesDao,
            speciesGrowthFormsDao,
            speciesProblemsDao,
        )
    userInternalInterestsStore = UserInternalInterestsStore(clock, dslContext)
    userStore =
        UserStore(
            clock,
            config,
            dslContext,
            mockk(),
            InMemoryKeycloakAdminClient(),
            dummyKeycloakInfo(),
            organizationStore,
            ParentFetcher(dslContext),
            PermissionStore(dslContext),
            publisher,
            usersDao,
        )
    variableOwnerStore = VariableOwnerStore(dslContext)
    variableStore =
        VariableStore(
            dslContext,
            variableNumbersDao,
            variablesDao,
            variableSectionDefaultValuesDao,
            variableSectionRecommendationsDao,
            variableSectionsDao,
            variableSelectsDao,
            variableSelectOptionsDao,
            variableTablesDao,
            variableTableColumnsDao,
            variableTextsDao,
        )
    projectAcceleratorDetailsService =
        ProjectAcceleratorDetailsService(
            AcceleratorProjectVariableValuesService(
                countriesDao,
                variableStore,
                VariableValueStore(
                    clock,
                    dslContext,
                    mockk(),
                    variableImageValuesDao,
                    variableLinkValuesDao,
                    variablesDao,
                    variableSectionValuesDao,
                    variableSelectOptionValuesDao,
                    variableValuesDao,
                    variableValueTableRowsDao,
                ),
                SystemUser(usersDao),
            ),
            ProjectAcceleratorDetailsStore(clock, dslContext, publisher, ParentFetcher(dslContext)),
        )

    webAppUrls = WebAppUrls(config, dummyKeycloakInfo())
    service =
        NotificationService(
            activityStore,
            clock,
            config,
            deliverableStore,
            documentStore,
            dslContext,
            emailService,
            publisher,
            facilityStore,
            Configuration(Configuration.VERSION_2_3_31).apply {
              setClassLoaderForTemplateLoading(javaClass.classLoader, "templates")
            },
            fundingEntityStore,
            messages,
            moduleEventStore,
            moduleStore,
            notificationStore,
            observationStore,
            organizationStore,
            parentFetcher,
            plantingSeasonAllocatedSpeciesStore,
            plantingSeasonScheduledDatesStore,
            plantingSeasonSpeciesTargetsStore,
            plantingSeasonStore,
            plantingSiteStore,
            projectAcceleratorDetailsService,
            projectStore,
            reportStore,
            speciesStore,
            SystemUser(usersDao),
            userInternalInterestsStore,
            userStore,
            variableOwnerStore,
            variableStore,
            webAppUrls,
        )

    every { user.canCreateAccession(facilityId) } returns true
    every { user.canCreateAutomation(any()) } returns true
    every { user.canCreateNotification(any()) } returns true
    every { user.canListOrganizationUsers(any()) } returns true
    every { user.canReadAccession(any()) } returns true
    every { user.canReadAllDeliverables() } returns true
    every { user.canReadAutomation(any()) } returns true
    every { user.canReadDevice(any()) } returns true
    every { user.canReadFacility(any()) } returns true
    every { user.canReadGlobalRoles() } returns true
    every { user.canReadModule(any()) } returns true
    every { user.canReadModuleEvent(any()) } returns true
    every { user.canReadModuleEventParticipants() } returns true
    every { user.canReadOrganization(organizationId) } returns true
    every { user.canReadPlantingSite(any()) } returns true
    every { user.canReadProject(any()) } returns true
    every { user.canReadProjectModules(any()) } returns true
    every { user.canReadSpecies(any()) } returns true
    every { user.locale } returns Locale.ENGLISH
    every { user.organizationRoles } returns mapOf(organizationId to Role.Admin)

    otherUserId = insertUser()
  }

  @Test
  fun `should store a notification of type User Added To Organization`() {
    testEventNotification(
        UserAddedToOrganizationEvent(otherUserId, organizationId, user.userId),
        type = NotificationType.UserAddedToOrganization,
        userId = otherUserId,
        organizationId = null,
        title = "You've been added to a new organization!",
        body = "You are now a member of Organization 1. Welcome!",
        localUrl = webAppUrls.organizationHome(organizationId),
    )
  }

  @Test
  fun `should store a notification of type User Added To Organization when user is added to Terraware`() {
    testEventNotification(
        UserAddedToTerrawareEvent(otherUserId, organizationId, user.userId),
        type = NotificationType.UserAddedToOrganization,
        userId = otherUserId,
        organizationId = null,
        title = "You've been added to a new organization!",
        body = "You are now a member of Organization 1. Welcome!",
        localUrl = webAppUrls.organizationHome(organizationId),
    )
  }

  @Test
  fun `should store accession drying end date notification`() {
    val accessionModel =
        accessionStore.create(AccessionModel(clock = clock, facilityId = facilityId))
    assertNotNull(accessionModel)

    testEventNotification(
        AccessionDryingEndEvent(accessionModel.accessionNumber!!, accessionModel.id!!),
        type = NotificationType.AccessionScheduledToEndDrying,
        title = "An accession has dried",
        body = "${accessionModel.accessionNumber} has finished drying.",
        localUrl = webAppUrls.accession(accessionModel.id),
    )
  }

  @Test
  fun `should store nursery seedling batch ready notification`() {
    val nurseryName = "my nursery"
    val batchNumber = "22-2-001"

    insertFacility(type = FacilityType.Nursery, name = nurseryName)
    val speciesId = insertSpecies()
    val batchId = insertBatch(batchNumber = batchNumber)

    testEventNotification(
        NurserySeedlingBatchReadyEvent(batchId, batchNumber, speciesId, nurseryName),
        type = NotificationType.NurserySeedlingBatchReady,
        organizationId = organizationId,
        title = "$batchNumber has reached its scheduled ready by date.",
        body =
            "$batchNumber (located in $nurseryName) has reached its scheduled ready by date. " +
                "Check on your plants and update their status if needed.",
        localUrl = webAppUrls.batch(batchId, speciesId),
    )
  }

  @Test
  fun `should store facility idle notification`() {
    testEventNotification(
        FacilityIdleEvent(facilityId),
        type = NotificationType.FacilityIdle,
        organizationId = organizationId,
        title = "Device manager cannot be detected.",
        body = "Device manager is disconnected. Please check on it.",
        localUrl = webAppUrls.facilityMonitoring(facilityId),
    )
  }

  @Test
  fun `should store report created notification for admins and owners`() {
    val admin = insertUser()
    val owner = insertUser()
    val manager = insertUser()
    val contributor = insertUser()

    insertOrganizationUser(admin, role = Role.Admin)
    insertOrganizationUser(owner, role = Role.Owner)
    insertOrganizationUser(manager, role = Role.Manager)
    insertOrganizationUser(contributor, role = Role.Contributor)

    val commonValues =
        NotificationsRow(
            body =
                "Your 2023-Q3 Seed Fund Report is ready to be completed and submitted to Terraformation.",
            localUrl = webAppUrls.seedFundReport(SeedFundReportId(1)),
            notificationTypeId = NotificationType.SeedFundReportCreated,
            organizationId = organizationId,
            title = "Time to Complete Your 2023-Q3 Seed Fund Report",
        )

    testMultipleEventNotifications(
        SeedFundReportCreatedEvent(
            SeedFundReportMetadata(
                SeedFundReportId(1),
                organizationId = organizationId,
                quarter = 3,
                status = SeedFundReportStatus.New,
                year = 2023,
            )
        ),
        listOf(commonValues.copy(userId = admin), commonValues.copy(userId = owner)),
    )
  }

  @Test
  fun `should store splat generation completed notification for admins, owners, and uploader`() {
    val admin = insertUser()
    val owner = insertUser()
    val uploader = insertUser()
    val contributor = insertUser()

    insertOrganizationUser(admin, role = Role.Admin)
    insertOrganizationUser(owner, role = Role.Owner)
    insertOrganizationUser(uploader, role = Role.Contributor)
    insertOrganizationUser(contributor, role = Role.Contributor)

    val commonValues =
        NotificationsRow(
            body = "Your video for a 3D virtual walkthrough has finished processing.",
            localUrl = webAppUrls.virtualWalkthroughs(FileId(1)),
            notificationTypeId = NotificationType.SplatGenerationCompleted,
            organizationId = organizationId,
            title = "Virtual walkthrough processing complete",
        )

    testMultipleEventNotifications(
        SplatGenerationCompletedEvent(
            fileId = FileId(1),
            organizationId = organizationId,
            uploadedByUserId = uploader,
            videoUploadedTime = Instant.EPOCH,
        ),
        listOf(
            commonValues.copy(userId = admin),
            commonValues.copy(userId = owner),
            commonValues.copy(userId = uploader),
        ),
    )
  }

  @Test
  fun `should deduplicate splat generation completed notification when uploader is admin`() {
    val admin = insertUser()
    val owner = insertUser()

    insertOrganizationUser(admin, role = Role.Admin)
    insertOrganizationUser(owner, role = Role.Owner)

    val commonValues =
        NotificationsRow(
            body = "Your video for a 3D virtual walkthrough has finished processing.",
            localUrl = webAppUrls.virtualWalkthroughs(FileId(1)),
            notificationTypeId = NotificationType.SplatGenerationCompleted,
            organizationId = organizationId,
            title = "Virtual walkthrough processing complete",
        )

    testMultipleEventNotifications(
        SplatGenerationCompletedEvent(
            fileId = FileId(1),
            organizationId = organizationId,
            uploadedByUserId = admin,
            videoUploadedTime = Instant.EPOCH,
        ),
        listOf(
            commonValues.copy(userId = admin),
            commonValues.copy(userId = owner),
        ),
    )
  }

  @Test
  fun `should store splat generation failed notification for admins, owners, and uploader`() {
    val admin = insertUser()
    val owner = insertUser()
    val uploader = insertUser()

    insertOrganizationUser(admin, role = Role.Admin)
    insertOrganizationUser(owner, role = Role.Owner)
    insertOrganizationUser(uploader, role = Role.Contributor)

    val commonValues =
        NotificationsRow(
            body =
                "We were unable to render the model from the video provided.\n\n" +
                    "Video upload date: 1970-01-01\n\n" +
                    "For tips to improve your video, see the Knowledge Base: " +
                    "https://knowledge.terraformation.com/hc/en-us/articles/48235134762004",
            localUrl = webAppUrls.virtualWalkthroughs(FileId(1)),
            notificationTypeId = NotificationType.SplatGenerationFailed,
            organizationId = organizationId,
            title = "Virtual walkthrough processing failed",
        )

    testMultipleEventNotifications(
        SplatGenerationFailedEvent(
            fileId = FileId(1),
            organizationId = organizationId,
            uploadedByUserId = uploader,
            videoUploadedTime = Instant.EPOCH,
        ),
        listOf(
            commonValues.copy(userId = admin),
            commonValues.copy(userId = owner),
            commonValues.copy(userId = uploader),
        ),
    )
  }

  @Test
  fun `should store splat marked needs attention notification for admins owners and uploader`() {
    val admin = insertUser()
    val owner = insertUser()
    val uploader = insertUser()
    val marker = insertUser(email = "marker@test.com")
    val contributor = insertUser()

    insertOrganizationUser(admin, role = Role.Admin)
    insertOrganizationUser(owner, role = Role.Owner)
    insertOrganizationUser(uploader, role = Role.Contributor)
    insertOrganizationUser(marker, role = Role.Admin)
    insertOrganizationUser(contributor, role = Role.Contributor)

    val commonValues =
        NotificationsRow(
            body =
                "A virtual walkthrough was marked as needing attention by a user in your organization.\n\n" +
                    "Video upload date: 1970-01-01\n\n" +
                    "User who updated the status: marker@test.com",
            localUrl = webAppUrls.virtualWalkthroughs(FileId(1)),
            notificationTypeId = NotificationType.SplatMarkedNeedsAttention,
            organizationId = organizationId,
            title = "Virtual walkthrough needs attention",
        )

    testMultipleEventNotifications(
        SplatMarkedNeedsAttentionEvent(
            fileId = FileId(1),
            markedByUserId = marker,
            organizationId = organizationId,
            uploadedByUserId = uploader,
            videoUploadedTime = Instant.EPOCH,
        ),
        listOf(
            commonValues.copy(userId = admin),
            commonValues.copy(userId = owner),
            commonValues.copy(userId = marker),
            commonValues.copy(userId = uploader),
        ),
    )
  }

  @Test
  fun `should deduplicate splat marked needs attention notification when uploader is admin`() {
    val admin = insertUser()
    val owner = insertUser()
    val marker = insertUser(email = "marker@test.com")

    insertOrganizationUser(admin, role = Role.Admin)
    insertOrganizationUser(owner, role = Role.Owner)
    insertOrganizationUser(marker, role = Role.Admin)

    val commonValues =
        NotificationsRow(
            body =
                "A virtual walkthrough was marked as needing attention by a user in your organization.\n\n" +
                    "Video upload date: 1970-01-01\n\n" +
                    "User who updated the status: marker@test.com",
            localUrl = webAppUrls.virtualWalkthroughs(FileId(1)),
            notificationTypeId = NotificationType.SplatMarkedNeedsAttention,
            organizationId = organizationId,
            title = "Virtual walkthrough needs attention",
        )

    testMultipleEventNotifications(
        SplatMarkedNeedsAttentionEvent(
            fileId = FileId(1),
            markedByUserId = marker,
            organizationId = organizationId,
            uploadedByUserId = admin,
            videoUploadedTime = Instant.EPOCH,
        ),
        listOf(
            commonValues.copy(userId = admin),
            commonValues.copy(userId = owner),
            commonValues.copy(userId = marker),
        ),
    )
  }

  @Test
  fun `should not notify contributor marker who is not an admin owner or uploader`() {
    val admin = insertUser()
    val owner = insertUser()
    val marker = insertUser(email = "marker@test.com")

    insertOrganizationUser(admin, role = Role.Admin)
    insertOrganizationUser(owner, role = Role.Owner)
    insertOrganizationUser(marker, role = Role.Contributor)

    val commonValues =
        NotificationsRow(
            body =
                "A virtual walkthrough was marked as needing attention by a user in your organization.\n\n" +
                    "Video upload date: 1970-01-01\n\n" +
                    "User who updated the status: marker@test.com",
            localUrl = webAppUrls.virtualWalkthroughs(FileId(1)),
            notificationTypeId = NotificationType.SplatMarkedNeedsAttention,
            organizationId = organizationId,
            title = "Virtual walkthrough needs attention",
        )

    testMultipleEventNotifications(
        SplatMarkedNeedsAttentionEvent(
            fileId = FileId(1),
            markedByUserId = marker,
            organizationId = organizationId,
            uploadedByUserId = admin,
            videoUploadedTime = Instant.EPOCH,
        ),
        listOf(
            commonValues.copy(userId = admin),
            commonValues.copy(userId = owner),
        ),
    )
  }

  @ParameterizedTest
  @EnumSource(ObservationType::class, names = ["Monitoring", "BaselineSurvey"])
  fun `should store started observation notification`(observationType: ObservationType) {
    val startDate = LocalDate.of(2023, 3, 1)
    val endDate = startDate.plusDays(1)

    insertPlantingSite(name = "My Site")
    insertObservation(
        endDate = endDate,
        observationType = observationType,
        startDate = startDate,
        state = ObservationState.Upcoming,
    )

    testEventNotification(
        ObservationStartedEvent(
            ExistingObservationModel(
                endDate = endDate,
                id = inserted.observationId,
                isAdHoc = false,
                observationType = observationType,
                plantingSiteId = inserted.plantingSiteId,
                startDate = startDate,
                state = ObservationState.InProgress,
            )
        ),
        type = NotificationType.ObservationStarted,
        title =
            if (observationType == ObservationType.BaselineSurvey) {
              "It is time to conduct the Baseline Survey of your Planting Site!"
            } else {
              "It is time to monitor your plantings!"
            },
        body =
            if (observationType == ObservationType.BaselineSurvey) {
              "A Baseline Survey of Planting Site My Site should be done now."
            } else {
              "Observations of your plantings need to be completed this month."
            },
        localUrl = webAppUrls.observations(organizationId, inserted.plantingSiteId),
    )
  }

  @Test
  fun `does not store started notification for biomass observation`() {
    val startDate = LocalDate.of(2023, 3, 1)
    val endDate = startDate.plusDays(1)

    insertPlantingSite()
    insertObservation(
        endDate = endDate,
        observationType = ObservationType.BiomassMeasurements,
        startDate = startDate,
        state = ObservationState.Upcoming,
    )
    insertOrganizationUser(role = Role.Contributor)

    service.on(
        ObservationStartedEvent(
            ExistingObservationModel(
                endDate = endDate,
                id = inserted.observationId,
                isAdHoc = false,
                observationType = ObservationType.BiomassMeasurements,
                plantingSiteId = inserted.plantingSiteId,
                startDate = startDate,
                state = ObservationState.InProgress,
            )
        )
    )

    assertNotifications(emptyList())
  }

  @Test
  fun `should store upcoming observation notification`() {
    val plantingSiteName = "My Site"
    val startDate = LocalDate.of(2023, 3, 1)
    val endDate = startDate.plusDays(1)

    insertPlantingSite(name = plantingSiteName)
    insertObservation(endDate = endDate, startDate = startDate, state = ObservationState.Upcoming)

    testEventNotification(
        ObservationUpcomingNotificationDueEvent(
            ExistingObservationModel(
                endDate = endDate,
                id = inserted.observationId,
                isAdHoc = false,
                observationType = ObservationType.Monitoring,
                plantingSiteId = inserted.plantingSiteId,
                startDate = startDate,
                state = ObservationState.Upcoming,
            )
        ),
        type = NotificationType.ObservationUpcoming,
        title = "Upcoming Plant Monitoring Observation",
        body =
            "$plantingSiteName has a Plant Monitoring observation event scheduled for ${
          DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
            .withLocale(currentLocale())
            .format(startDate)}.",
        localUrl = webAppUrls.observations(organizationId, inserted.plantingSiteId),
    )
  }

  @Test
  fun `should store upcoming baseline survey notification`() {
    val plantingSiteName = "My Site"
    val startDate = LocalDate.of(2023, 3, 1)
    val endDate = startDate.plusDays(1)

    insertPlantingSite(name = plantingSiteName)
    insertObservation(
        endDate = endDate,
        observationType = ObservationType.BaselineSurvey,
        startDate = startDate,
        state = ObservationState.Upcoming,
    )

    testEventNotification(
        ObservationUpcomingNotificationDueEvent(
            ExistingObservationModel(
                endDate = endDate,
                id = inserted.observationId,
                isAdHoc = false,
                observationType = ObservationType.BaselineSurvey,
                plantingSiteId = inserted.plantingSiteId,
                startDate = startDate,
                state = ObservationState.Upcoming,
            )
        ),
        type = NotificationType.ObservationUpcoming,
        title = "Upcoming Baseline Survey",
        body =
            "$plantingSiteName has a Baseline Survey scheduled for ${
          DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
            .withLocale(currentLocale())
            .format(startDate)}.",
        localUrl = webAppUrls.observations(organizationId, inserted.plantingSiteId),
    )
  }

  @Test
  fun `should store schedule observation notification`() {
    val plantingSiteName = "My Site"

    insertPlantingSite(name = plantingSiteName)

    testEventNotification(
        ScheduleObservationNotificationEvent(inserted.plantingSiteId),
        type = NotificationType.ScheduleObservation,
        title = "Schedule an observation",
        body = "It's time to schedule an observation for your planting site",
        localUrl = webAppUrls.observations(organizationId, inserted.plantingSiteId),
        role = Role.Admin,
    )
  }

  @Test
  fun `should store schedule observation reminder notification`() {
    val plantingSiteName = "My Site"

    insertPlantingSite(name = plantingSiteName)

    testEventNotification(
        ScheduleObservationReminderNotificationEvent(inserted.plantingSiteId),
        type = NotificationType.ScheduleObservationReminder,
        title = "Reminder: Schedule an observation",
        body = "Remember to schedule an observation for your planting site",
        localUrl = webAppUrls.observations(organizationId, inserted.plantingSiteId),
        role = Role.Admin,
    )
  }

  @Test
  fun `should store planting season started notification`() {
    val plantingSiteName = "My Site"

    insertPlantingSite(name = plantingSiteName)
    insertPlantingSeason()

    testEventNotification(
        PlantingSeasonStartedEvent(
            inserted.plantingSiteId,
            inserted.plantingSeasonId,
        ),
        type = NotificationType.PlantingSeasonStarted,
        title = "It's planting season!",
        body =
            "Planting season has begun at planting site $plantingSiteName. To begin planting " +
                "in the field, make sure that your nursery inventory is up-to-date and that you " +
                "log your nursery withdrawals as you begin planting.",
        localUrl = webAppUrls.nurseryInventory(),
        role = Role.Manager,
    )
  }

  @Test
  fun `should store accelerator report upcoming notification for organization admins`() {
    val admin = insertUser()
    val owner = insertUser()

    insertOrganizationUser(admin, role = Role.Admin)
    insertOrganizationUser(owner, role = Role.Owner)

    val projectId = insertProject()
    insertDealNameVariable()
    insertProjectReportConfig()
    val reportId =
        insertReport(
            projectId = projectId,
            status = ReportStatus.Submitted,
            startDate = LocalDate.of(2025, Month.JANUARY, 1),
            endDate = LocalDate.of(2025, Month.MARCH, 31),
        )

    val commonValues =
        NotificationsRow(
            notificationTypeId = NotificationType.AcceleratorReportUpcoming,
            title = "2025 Q1 Report Due",
            body = "Your 2025 Q1 Report is due.",
            localUrl = webAppUrls.acceleratorReport(reportId),
            organizationId = organizationId,
            userId = admin,
        )

    testMultipleEventNotifications(
        AcceleratorReportUpcomingEvent(reportId),
        listOf(commonValues.copy(userId = admin), commonValues.copy(userId = owner)),
    )
  }

  @Test
  fun `should store accelerator report submitted notification for global users`() {
    insertUserGlobalRole(user.userId, GlobalRole.TFExpert)
    val projectId = insertProject()
    insertProjectAcceleratorDetails(dealName = "DEAL_name")
    insertProjectReportConfig()
    val reportId =
        insertReport(
            projectId = projectId,
            status = ReportStatus.Submitted,
            startDate = LocalDate.of(2025, Month.JANUARY, 1),
            endDate = LocalDate.of(2025, Month.MARCH, 31),
        )

    testEventNotification(
        RateLimitedAcceleratorReportSubmittedEvent(reportId),
        type = NotificationType.AcceleratorReportSubmitted,
        title = "2025 Q1 Report Submitted for DEAL_name",
        body = "DEAL_name has submitted their 2025 Q1 Report.",
        localUrl = webAppUrls.acceleratorConsoleReport(reportId, projectId),
        organizationId = null,
    )
  }

  @Test
  fun `should notify only the changed project's TF contacts who can read indicators, excluding the actor`() {
    val projectId = insertProject(name = "Mangrove Restoration")
    val otherProjectId = insertProject()
    val acceleratorAdmin = insertUser()
    insertUserGlobalRole(acceleratorAdmin, GlobalRole.AcceleratorAdmin)
    insertProjectInternalUser(
        projectId = otherProjectId,
        userId = acceleratorAdmin,
        role = ProjectInternalRole.ProjectLead,
    )
    val contactId = insertUser()
    insertOrganizationUser(role = Role.TerraformationContact, userId = contactId)
    val revokedContactId = insertUser()
    val actorId = user.userId
    insertProjectInternalUser(
        projectId = projectId,
        userId = contactId,
        role = ProjectInternalRole.ProjectLead,
    )
    insertProjectInternalUser(
        projectId = projectId,
        userId = revokedContactId,
        role = ProjectInternalRole.RestorationLead,
    )
    insertProjectInternalUser(
        projectId = projectId,
        userId = actorId,
        role = ProjectInternalRole.RestorationLead,
    )
    insertUserGlobalRole(user.userId, GlobalRole.TFExpert)
    insertOrganizationUser(role = Role.TerraformationContact, userId = insertUser())
    val notification =
        NotificationsRow(
            notificationTypeId = NotificationType.PartnerProjectIndicatorAdded,
            title = "New indicator added for Mangrove Restoration",
            body = "Avery added Seedlings Planted.",
            localUrl = URI("/accelerator/projects/${projectId.value}/reports/indicators"),
            userId = contactId,
        )

    testMultipleEventNotifications(
        PartnerProjectIndicatorAddedEvent(
            "Avery",
            "Seedlings Planted",
            otherProjectId,
            acceleratorAdmin,
        ),
        emptyList(),
    )
    testMultipleEventNotifications(
        PartnerProjectIndicatorAddedEvent("Avery", "Seedlings Planted", projectId, actorId),
        listOf(notification),
    )

    dslContext.deleteFrom(NOTIFICATIONS).execute()
    val updated =
        notification.copy(
            notificationTypeId = NotificationType.PartnerProjectIndicatorUpdated,
            title = "Indicator updated for Mangrove Restoration",
            body = "Avery updated Seedlings Planted.",
        )
    testMultipleEventNotifications(
        PartnerProjectIndicatorUpdatedEvent(
            "Avery",
            listOf(ReportingChange(ReportingField.Notes)),
            "Seedlings Planted",
            projectId,
            actorId,
        ),
        listOf(updated),
    )

    dslContext.deleteFrom(NOTIFICATIONS).execute()
    val settings =
        notification.copy(
            notificationTypeId = NotificationType.PartnerReportSettingsUpdated,
            title = "Report Settings updated for Mangrove Restoration",
            body = "Avery updated their report settings.",
        )
    val settingsEvent =
        PartnerReportSettingsUpdatedEvent(
            "Avery",
            listOf(ReportingChange(ReportingField.LogframeUrl, null, "https://example.com")),
            projectId,
            actorId,
        )
    testMultipleEventNotifications(settingsEvent, emptyList())
    insertUserGlobalRole(contactId, GlobalRole.ReadOnly)
    testMultipleEventNotifications(settingsEvent, listOf(settings))
  }

  @Test
  fun `should store activity created notification`() {
    insertProject()
    insertDealNameVariable()

    val projectLead = insertUser()
    insertProjectInternalUser(role = ProjectInternalRole.ProjectLead)

    val activityId =
        insertActivity(
            activityDate = LocalDate.of(2025, Month.JANUARY, 1),
            activityType = ActivityType.SeedCollection,
        )

    testEventNotification(
        ActivityCreatedEvent(activityId),
        type = NotificationType.ActivityCreated,
        title = "New activity logged for DEAL_name",
        body = "New Seed Collection activity created for 2025-01-01.",
        localUrl = webAppUrls.acceleratorConsoleActivity(activityId),
        userId = projectLead,
        organizationId = null,
    )
  }

  @Test
  fun `should store accelerator report published notification for funders`() {
    val fundingEntityIdA = insertFundingEntity()
    val fundingEntityIdB = insertFundingEntity()

    val userIdA1 = insertUser(type = UserType.Funder)
    val userIdA2 = insertUser(type = UserType.Funder)
    val userIdB1 = insertUser(type = UserType.Funder)

    insertFundingEntityUser(fundingEntityIdA, userIdA1)
    insertFundingEntityUser(fundingEntityIdA, userIdA2)
    insertFundingEntityUser(fundingEntityIdB, userIdB1)

    // Not notified
    insertFundingEntity()
    insertUser(type = UserType.Funder)
    insertFundingEntityUser()

    val projectId = insertProject()
    insertProjectAcceleratorDetails(dealName = "DEAL_name")
    insertProjectReportConfig()

    insertFundingEntityProject(fundingEntityIdA, projectId)
    insertFundingEntityProject(fundingEntityIdB, projectId)

    val reportId =
        insertReport(
            projectId = projectId,
            status = ReportStatus.Approved,
            startDate = LocalDate.of(2025, Month.JANUARY, 1),
            endDate = LocalDate.of(2025, Month.MARCH, 31),
        )

    val commonValues =
        NotificationsRow(
            notificationTypeId = NotificationType.AcceleratorReportPublished,
            title = "New Report Available for DEAL_name",
            body = "DEAL_name's 2025 Q1 report is now available in Terraware.",
            localUrl = webAppUrls.funderReport(reportId),
            organizationId = null,
        )

    testMultipleEventNotifications(
        AcceleratorReportPublishedEvent(reportId),
        listOf(
            commonValues.copy(userId = userIdA1),
            commonValues.copy(userId = userIdA2),
            commonValues.copy(userId = userIdB1),
        ),
    )
  }

  @Test
  fun `should store application submitted notification for global users with sourcing`() {
    insertUserGlobalRole(user.userId, GlobalRole.TFExpert)
    val projectId = insertProject()
    val applicationId = insertApplication(projectId = projectId)
    insertUserInternalInterest(InternalInterest.Sourcing, user.userId)

    testEventNotification(
        ApplicationSubmittedEvent(applicationId),
        type = NotificationType.ApplicationSubmitted,
        title = "Application Submitted",
        body = "An Application has been submitted for Organization 1",
        localUrl = webAppUrls.acceleratorConsoleApplication(applicationId),
        organizationId = null,
    )
  }

  @Test
  fun `should store deliverable ready for review notification for admin with correct category`() {
    insertModule()
    insertUserGlobalRole(user.userId, GlobalRole.TFExpert)
    val projectId = insertProject(phase = AcceleratorPhase.Phase0DueDiligence)
    insertDealNameVariable()
    insertProjectModule()

    insertUserInternalInterest(InternalInterest.GIS, user.userId)
    val deliverableId = insertDeliverable(deliverableCategoryId = DeliverableCategory.GIS)

    testEventNotification(
        DeliverableReadyForReviewEvent(deliverableId, projectId),
        type = NotificationType.DeliverableReadyForReview,
        title = "Review a submitted deliverable",
        body = "A deliverable from DEAL_name is ready for review for approval.",
        localUrl = webAppUrls.acceleratorConsoleDeliverable(deliverableId, projectId),
        organizationId = null,
    )
  }

  @Test
  fun `should not store deliverable ready for review notification for admin with wrong category`() {
    insertModule()
    insertUserGlobalRole(user.userId, GlobalRole.TFExpert)

    val projectId = insertProject(phase = AcceleratorPhase.Phase0DueDiligence)
    insertProjectModule()

    insertUserInternalInterest(InternalInterest.Compliance, user.userId)
    val deliverableId = insertDeliverable(deliverableCategoryId = DeliverableCategory.GIS)

    testMultipleEventNotifications(
        DeliverableReadyForReviewEvent(deliverableId, projectId),
        emptyList(),
    )
  }

  @Test
  fun `should store deliverable ready for review notification with TF contact`() {
    insertModule()
    insertUserGlobalRole(user.userId, GlobalRole.TFExpert)
    val tfContact = insertUser(email = "tfcontact@terraformation.com")
    insertOrganizationUser(tfContact, role = Role.TerraformationContact)

    val projectId = insertProject(phase = AcceleratorPhase.Phase0DueDiligence)
    insertProjectModule()

    // TF contact has the wrong deliverable category but we should notify them anyway because
    // being the contact overrides the category filtering.
    insertUserInternalInterest(InternalInterest.Compliance, tfContact)
    insertUserInternalInterest(InternalInterest.GIS, user.userId)
    val deliverableId = insertDeliverable(deliverableCategoryId = DeliverableCategory.GIS)

    val commonValues =
        NotificationsRow(
            notificationTypeId = NotificationType.DeliverableReadyForReview,
            title = "Review a submitted deliverable",
            body = "A deliverable from Project 1 is ready for review for approval.",
            localUrl = webAppUrls.acceleratorConsoleDeliverable(deliverableId, projectId),
            organizationId = null,
        )

    testMultipleEventNotifications(
        DeliverableReadyForReviewEvent(deliverableId, projectId),
        listOf(commonValues.copy(userId = user.userId), commonValues.copy(userId = tfContact)),
    )
  }

  @Test
  fun `should not over-notify deliverable ready for review notification with TF contact that is also an accelerator admin`() {
    insertUserGlobalRole(user.userId, GlobalRole.TFExpert)
    val tfContact = insertUser(email = "tfcontact@terraformation.com")
    insertOrganizationUser(tfContact, role = Role.TerraformationContact)
    insertUserGlobalRole(tfContact, role = GlobalRole.TFExpert)

    val projectId = insertProject(phase = AcceleratorPhase.Phase0DueDiligence)
    insertModule()
    insertProjectModule()
    val deliverableId =
        insertDeliverable(deliverableCategoryId = DeliverableCategory.CarbonEligibility)
    insertUserInternalInterest(InternalInterest.CarbonEligibility, user.userId)

    val commonValues =
        NotificationsRow(
            notificationTypeId = NotificationType.DeliverableReadyForReview,
            title = "Review a submitted deliverable",
            body = "A deliverable from Project 1 is ready for review for approval.",
            localUrl = webAppUrls.acceleratorConsoleDeliverable(deliverableId, projectId),
            organizationId = null,
        )

    testMultipleEventNotifications(
        DeliverableReadyForReviewEvent(deliverableId, projectId),
        listOf(commonValues.copy(userId = user.userId), commonValues.copy(userId = tfContact)),
    )
  }

  @Test
  fun `should store deliverable status updated notification`() {
    val projectId = insertProject()
    val deliverableId = DeliverableId(1)
    val submissionId = SubmissionId(1)

    testEventNotification(
        DeliverableStatusUpdatedEvent(
            deliverableId,
            projectId,
            SubmissionStatus.NotSubmitted,
            SubmissionStatus.InReview,
            submissionId,
        ),
        type = NotificationType.DeliverableStatusUpdated,
        title = "View a deliverable's status",
        body = "A submitted deliverable was reviewed and its status was updated.",
        localUrl = webAppUrls.deliverable(deliverableId, projectId),
        role = Role.Admin,
    )
  }

  @Test
  fun `should not store deliverable status updated notification for internal-only statuses`() {
    val projectId = insertProject()
    val deliverableId = DeliverableId(1)
    val submissionId = SubmissionId(1)

    insertOrganizationUser(role = Role.Admin)
    testMultipleEventNotifications(
        DeliverableStatusUpdatedEvent(
            deliverableId,
            projectId,
            SubmissionStatus.NeedsTranslation,
            SubmissionStatus.InReview,
            submissionId,
        ),
        emptyList(),
    )
  }

  @Test
  fun `should store questions deliverable status updated notification`() {
    val projectId = insertProject()
    val deliverableId = DeliverableId(1)

    testEventNotification(
        QuestionsDeliverableStatusUpdatedEvent(deliverableId, projectId),
        type = NotificationType.DeliverableStatusUpdated,
        title = "View a deliverable's status",
        body = "A submitted deliverable was reviewed and its status was updated.",
        localUrl = webAppUrls.deliverable(deliverableId, projectId),
        role = Role.Admin,
    )
  }

  @Test
  fun `should store species added to project notification for global users with interest`() {
    insertUserGlobalRole(user.userId, GlobalRole.TFExpert)
    val projectId = insertProject(phase = AcceleratorPhase.Phase0DueDiligence)
    insertDealNameVariable()
    val speciesId = insertSpecies()
    insertParticipantProjectSpecies(projectId = projectId, speciesId = speciesId)
    insertModule()
    val deliverableId =
        insertDeliverable(deliverableCategoryId = DeliverableCategory.CarbonEligibility)
    insertUserInternalInterest(InternalInterest.CarbonEligibility, user.userId)

    testEventNotification(
        ParticipantProjectSpeciesAddedToProjectNotificationDueEvent(
            deliverableId,
            projectId,
            speciesId,
        ),
        type = NotificationType.ParticipantProjectSpeciesAddedToProject,
        title = "A species has been added to project DEAL_name.",
        body = "Species 1 has been submitted for use for DEAL_name.",
        localUrl = webAppUrls.acceleratorConsoleDeliverable(deliverableId, projectId),
        userId = user.userId,
        organizationId = null,
    )
  }

  @Test
  fun `should store species approved species edited notification`() {
    insertUserGlobalRole(user.userId, GlobalRole.TFExpert)
    val projectId = insertProject(phase = AcceleratorPhase.Phase0DueDiligence)
    insertDealNameVariable()
    val speciesId = insertSpecies()
    insertParticipantProjectSpecies(projectId = projectId, speciesId = speciesId)
    insertModule()
    val deliverableId =
        insertDeliverable(deliverableCategoryId = DeliverableCategory.CarbonEligibility)
    insertUserInternalInterest(InternalInterest.CarbonEligibility, user.userId)

    testEventNotification(
        ParticipantProjectSpeciesApprovedSpeciesEditedNotificationDueEvent(
            deliverableId,
            projectId,
            speciesId,
        ),
        type = NotificationType.ParticipantProjectSpeciesApprovedSpeciesEdited,
        title = "An approved species has been edited for DEAL_name.",
        body = "Species 1 has been edited and is ready for approval.",
        localUrl = webAppUrls.acceleratorConsoleDeliverable(deliverableId, projectId),
        userId = user.userId,
        organizationId = null,
    )
  }

  @Test
  fun `should store completed section variable updated notification`() {
    insertDocumentTemplate()
    insertVariableManifest()
    val projectId = insertProject()
    val documentId = insertDocument(name = "My Document")
    val sectionVariableId =
        insertVariableManifestEntry(
            insertSectionVariable(insertVariable(type = VariableType.Section, name = "Overview"))
        )
    insertVariableOwner(ownedBy = user.userId)

    testEventNotification(
        CompletedSectionVariableUpdatedEvent(
            documentId,
            projectId,
            sectionVariableId,
            sectionVariableId,
        ),
        type = NotificationType.CompletedSectionVariableUpdated,
        title = "Variable edited in a \"Completed\" document section",
        body = "A variable has been edited in the document My Document in section Overview",
        localUrl = webAppUrls.document(documentId, sectionVariableId),
        userId = user.userId,
        organizationId = null,
    )
  }

  @Test
  fun `is a listener for Module Event Starting event`() {
    assertIsEventListener<ModuleEventStartingEvent>(service)
  }

  @Test
  fun `should store module event starting notification for all projects`() {
    val moduleId = insertModule()
    val eventId = insertEvent(moduleId = moduleId)
    val projectId = insertProject()

    insertOrganizationUser(userId = user.userId, role = Role.Admin)
    // Other user in same org
    insertOrganizationUser(otherUserId, role = Role.Manager)
    // Contributor in same org; shouldn't be notified
    insertOrganizationUser(insertUser(), role = Role.Contributor)

    // Other project in different org
    val thirdUserId = insertUser()
    val otherOrgId = insertOrganization()
    insertOrganizationUser(thirdUserId, otherOrgId, Role.Manager)
    val otherProjectId = insertProject(organizationId = otherOrgId)

    insertEventProject(eventId, projectId)
    insertEventProject(eventId, otherProjectId)

    val commonValues =
        NotificationsRow(
            body = "Click the join Workshop button to join the video call for Module 1",
            localUrl = webAppUrls.moduleEvent(moduleId, eventId, organizationId, projectId),
            notificationTypeId = NotificationType.EventReminder,
            organizationId = organizationId,
            title = "Your Workshop will start in 15 minutes",
        )

    testMultipleEventNotifications(
        ModuleEventStartingEvent(eventId),
        listOf(
            commonValues.copy(userId = currentUser().userId),
            commonValues.copy(userId = otherUserId),
            commonValues.copy(
                userId = thirdUserId,
                localUrl = webAppUrls.moduleEvent(moduleId, eventId, otherOrgId, otherProjectId),
                organizationId = otherOrgId,
            ),
        ),
    )
  }

  @Test
  fun `should use alternate notification text for recorded session events`() {
    val moduleId = insertModule()
    val eventId = insertEvent(moduleId = moduleId, eventType = EventType.RecordedSession)
    val projectId = insertProject()
    insertEventProject(eventId, projectId)

    testEventNotification(
        ModuleEventStartingEvent(eventId),
        type = NotificationType.EventReminder,
        title = "Your Recorded Session is ready to view",
        body = "Click the View button to view the recorded session for Module 1",
        localUrl = webAppUrls.moduleEvent(moduleId, eventId, organizationId, projectId),
        role = Role.Admin,
    )
  }

  @Test
  fun `should render notifications in locale of user`() {
    val gibberishUserId = insertUser(locale = Locale.forLanguageTag("es"))

    testEventNotification(
        UserAddedToOrganizationEvent(gibberishUserId, organizationId, user.userId),
        type = NotificationType.UserAddedToOrganization,
        title = "¡Has sido añadido a una nueva organización!",
        body = "Ahora eres un miembro de Organization 1. ¡Bienvenido!",
        webAppUrls.organizationHome(organizationId),
        organizationId = null,
        userId = gibberishUserId,
    )
  }

  private fun insertDealNameVariable() {
    val dealNameVariableId = insertTextVariable(stableId = StableIds.dealName.value)
    insertValue(dealNameVariableId, textValue = "DEAL_name")
  }

  /**
   * Asserts that only a specific set of notifications exists. Supplies defaults for createdTime,
   * isRead, and userId, and ignores notification IDs.
   */
  private fun assertNotifications(expected: Collection<NotificationsRow>) {
    val expectedWithDefaults = expected.map { notification ->
      notification.copy(
          createdTime = notification.createdTime ?: Instant.EPOCH,
          isRead = notification.isRead ?: false,
          userId = notification.userId ?: user.userId,
      )
    }

    val actual = notificationsDao.findAll().map { it.copy(id = null) }

    assertEquals(expectedWithDefaults.toSet(), actual.toSet())
    assertEquals(expected.size, actual.size, "Number of notifications")
  }

  /** Asserts that only a single notification exists. */
  private fun assertNotification(
      type: NotificationType,
      title: String,
      body: String,
      localUrl: URI,
      organizationId: OrganizationId? = this.organizationId,
      userId: UserId = user.userId,
  ) {
    assertNotifications(
        setOf(
            NotificationsRow(
                body = body,
                notificationTypeId = type,
                localUrl = localUrl,
                organizationId = organizationId,
                title = title,
                userId = userId,
            )
        )
    )
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `non-accelerator organizations do not send TF contact notifications`(hasContact: Boolean) {
    insertPlantingSite()
    insertStratum()
    if (hasContact) {
      insertOrganizationUser(role = Role.TerraformationContact)
    }

    service.on(ObservationNotScheduledNotificationEvent(inserted.plantingSiteId))

    verify { emailService wasNot Called }
    publisher.assertEventNotPublished<TerraformationContactMissingEvent>()
    assertTableEmpty(NOTIFICATIONS)
  }

  private inline fun <reified T> testEventNotification(
      event: T,
      type: NotificationType,
      title: String,
      body: String,
      localUrl: URI,
      organizationId: OrganizationId? = this.organizationId,
      userId: UserId = user.userId,
      role: Role = Role.Contributor,
  ) {
    insertOrganizationUser(
        userId = userId,
        role = role,
    )

    val method =
        service::class.members.find {
          it.name == "on" && it.parameters.size == 2 && it.parameters[1].type.classifier == T::class
        } ?: throw IllegalArgumentException("No matching on() method found for ${T::class}")

    val _ = method.call(service, event)

    assertNotification(type, title, body, localUrl, organizationId, userId)

    assertIsEventListener<T>(service)
  }

  private inline fun <reified T> testMultipleEventNotifications(
      event: T,
      expected: Collection<NotificationsRow>,
  ) {
    val method =
        service::class.members.find {
          it.name == "on" && it.parameters.size == 2 && it.parameters[1].type.classifier == T::class
        } ?: throw IllegalArgumentException("No matching on() method found for ${T::class}")

    val _ = method.call(service, event)

    assertNotifications(expected)

    assertIsEventListener<T>(service)
  }
}
