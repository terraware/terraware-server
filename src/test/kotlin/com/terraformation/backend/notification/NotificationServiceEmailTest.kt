package com.terraformation.backend.notification

import com.terraformation.backend.TestEventPublisher
import com.terraformation.backend.accelerator.ProjectAcceleratorDetailsService
import com.terraformation.backend.accelerator.db.ActivityStore
import com.terraformation.backend.accelerator.db.DeliverableStore
import com.terraformation.backend.accelerator.db.ModuleEventStore
import com.terraformation.backend.accelerator.db.ModuleStore
import com.terraformation.backend.accelerator.db.ReportStore
import com.terraformation.backend.accelerator.event.AcceleratorReportPublishedEvent
import com.terraformation.backend.accelerator.event.AcceleratorReportUpcomingEvent
import com.terraformation.backend.accelerator.event.ActivityCreatedEvent
import com.terraformation.backend.accelerator.event.ApplicationSubmittedEvent
import com.terraformation.backend.accelerator.event.DeliverableReadyForReviewEvent
import com.terraformation.backend.accelerator.event.DeliverableStatusUpdatedEvent
import com.terraformation.backend.accelerator.event.ParticipantProjectSpeciesAddedToProjectNotificationDueEvent
import com.terraformation.backend.accelerator.event.ParticipantProjectSpeciesApprovedSpeciesEditedNotificationDueEvent
import com.terraformation.backend.accelerator.event.PartnerProjectIndicatorAddedEvent
import com.terraformation.backend.accelerator.event.PartnerProjectIndicatorUpdatedEvent
import com.terraformation.backend.accelerator.event.PartnerReportSettingsUpdatedEvent
import com.terraformation.backend.accelerator.event.RateLimitedAcceleratorReportSubmittedEvent
import com.terraformation.backend.accelerator.model.DeliverableSubmissionModel
import com.terraformation.backend.accelerator.model.ExistingActivityModel
import com.terraformation.backend.accelerator.model.ProjectAcceleratorDetailsModel
import com.terraformation.backend.accelerator.model.ReportModel
import com.terraformation.backend.accelerator.model.ReportingChange
import com.terraformation.backend.accelerator.model.ReportingField
import com.terraformation.backend.assertIsEventListener
import com.terraformation.backend.assertSetEquals
import com.terraformation.backend.config.TerrawareServerConfig
import com.terraformation.backend.customer.db.EmailNotificationSettingsStore
import com.terraformation.backend.customer.db.FacilityStore
import com.terraformation.backend.customer.db.NotificationStore
import com.terraformation.backend.customer.db.OrganizationStore
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.db.ProjectStore
import com.terraformation.backend.customer.db.UserInternalInterestsStore
import com.terraformation.backend.customer.db.UserStore
import com.terraformation.backend.customer.event.AcceleratorAdminInvitedEvent
import com.terraformation.backend.customer.event.FacilityAlertRequestedEvent
import com.terraformation.backend.customer.event.FacilityIdleEvent
import com.terraformation.backend.customer.event.TerraformationContactMissingEvent
import com.terraformation.backend.customer.event.UserAddedToOrganizationEvent
import com.terraformation.backend.customer.event.UserAddedToTerrawareEvent
import com.terraformation.backend.customer.event.UserRegisteredEvent
import com.terraformation.backend.customer.model.AutomationModel
import com.terraformation.backend.customer.model.ExistingProjectModel
import com.terraformation.backend.customer.model.FacilityModel
import com.terraformation.backend.customer.model.FunderUser
import com.terraformation.backend.customer.model.IndividualUser
import com.terraformation.backend.customer.model.OrganizationModel
import com.terraformation.backend.customer.model.SimpleUserModel
import com.terraformation.backend.customer.model.SystemUser
import com.terraformation.backend.daily.NotificationJobFinishedEvent
import com.terraformation.backend.daily.NotificationJobSucceededEvent
import com.terraformation.backend.db.StableId
import com.terraformation.backend.db.accelerator.AcceleratorPhase
import com.terraformation.backend.db.accelerator.ActivityId
import com.terraformation.backend.db.accelerator.ActivityStatus
import com.terraformation.backend.db.accelerator.ActivityType
import com.terraformation.backend.db.accelerator.ApplicationId
import com.terraformation.backend.db.accelerator.DeliverableCategory
import com.terraformation.backend.db.accelerator.DeliverableId
import com.terraformation.backend.db.accelerator.DeliverableType
import com.terraformation.backend.db.accelerator.ModuleId
import com.terraformation.backend.db.accelerator.ProjectReportConfigId
import com.terraformation.backend.db.accelerator.ReportId
import com.terraformation.backend.db.accelerator.ReportQuarter
import com.terraformation.backend.db.accelerator.ReportStatus
import com.terraformation.backend.db.accelerator.SubmissionId
import com.terraformation.backend.db.accelerator.SubmissionStatus
import com.terraformation.backend.db.default_schema.AutomationId
import com.terraformation.backend.db.default_schema.DeviceId
import com.terraformation.backend.db.default_schema.EmailNotificationCategory
import com.terraformation.backend.db.default_schema.FacilityConnectionState
import com.terraformation.backend.db.default_schema.FacilityId
import com.terraformation.backend.db.default_schema.FacilityType
import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.ProjectInternalRole
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.default_schema.SeedFundReportId
import com.terraformation.backend.db.default_schema.SeedFundReportStatus
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.default_schema.UserId
import com.terraformation.backend.db.default_schema.tables.pojos.DevicesRow
import com.terraformation.backend.db.default_schema.tables.pojos.ProjectInternalUsersRow
import com.terraformation.backend.db.docprod.DocumentId
import com.terraformation.backend.db.docprod.DocumentStatus
import com.terraformation.backend.db.docprod.DocumentTemplateId
import com.terraformation.backend.db.docprod.VariableId
import com.terraformation.backend.db.docprod.VariableManifestId
import com.terraformation.backend.db.funder.FundingEntityId
import com.terraformation.backend.db.seedbank.AccessionId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantingSeasonId
import com.terraformation.backend.db.tracking.PlantingSeasonStatus
import com.terraformation.backend.db.tracking.PlantingSiteHistoryId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.ScheduledPlantingDateId
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.documentproducer.db.DocumentStore
import com.terraformation.backend.documentproducer.db.VariableOwnerStore
import com.terraformation.backend.documentproducer.db.VariableStore
import com.terraformation.backend.documentproducer.event.CompletedSectionVariableUpdatedEvent
import com.terraformation.backend.documentproducer.model.BaseVariableProperties
import com.terraformation.backend.documentproducer.model.ExistingDocumentModel
import com.terraformation.backend.documentproducer.model.SectionVariable
import com.terraformation.backend.dummyKeycloakInfo
import com.terraformation.backend.email.EmailSender
import com.terraformation.backend.email.EmailService
import com.terraformation.backend.email.WebAppUrls
import com.terraformation.backend.email.getRecipientsString
import com.terraformation.backend.email.model.FacilityIdle
import com.terraformation.backend.email.model.ObservationNotScheduled
import com.terraformation.backend.funder.db.FundingEntityStore
import com.terraformation.backend.funder.event.FunderInvitedToFundingEntityEvent
import com.terraformation.backend.funder.model.FundingEntityModel
import com.terraformation.backend.i18n.Locales
import com.terraformation.backend.i18n.Messages
import com.terraformation.backend.i18n.toGibberish
import com.terraformation.backend.i18n.use
import com.terraformation.backend.multiPolygon
import com.terraformation.backend.plantingmanagement.ExistingPlantingSeasonModel
import com.terraformation.backend.plantingmanagement.ExistingPlantingSeasonScheduledDateModel
import com.terraformation.backend.plantingmanagement.PlantingSeasonSpeciesTargetModel
import com.terraformation.backend.plantingmanagement.db.PlantingSeasonAllocatedSpeciesStore
import com.terraformation.backend.plantingmanagement.db.PlantingSeasonScheduledDateNotFoundException
import com.terraformation.backend.plantingmanagement.db.PlantingSeasonScheduledDatesStore
import com.terraformation.backend.plantingmanagement.db.PlantingSeasonSpeciesTargetsStore
import com.terraformation.backend.plantingmanagement.db.PlantingSeasonStore
import com.terraformation.backend.plantingmanagement.event.RateLimitedPlantingDateRequestSubmittedEvent
import com.terraformation.backend.plantingmanagement.event.RateLimitedPlantingSeasonAllocationQuantitiesChangedEvent
import com.terraformation.backend.plantingmanagement.event.RateLimitedPlantingSeasonTargetQuantitiesChangedEvent
import com.terraformation.backend.polygon
import com.terraformation.backend.report.event.SeedFundReportCreatedEvent
import com.terraformation.backend.report.model.SeedFundReportMetadata
import com.terraformation.backend.seedbank.event.AccessionDryingEndEvent
import com.terraformation.backend.species.db.SpeciesStore
import com.terraformation.backend.species.model.ExistingSpeciesModel
import com.terraformation.backend.splat.event.SplatGenerationCompletedEvent
import com.terraformation.backend.splat.event.SplatGenerationFailedEvent
import com.terraformation.backend.splat.event.SplatMarkedNeedsAttentionEvent
import com.terraformation.backend.tracking.db.ObservationStore
import com.terraformation.backend.tracking.db.PlantingSiteStore
import com.terraformation.backend.tracking.edit.PlantingSiteEdit
import com.terraformation.backend.tracking.event.ObservationNotScheduledNotificationEvent
import com.terraformation.backend.tracking.event.ObservationNotStartedEvent
import com.terraformation.backend.tracking.event.ObservationPlotReplacedEvent
import com.terraformation.backend.tracking.event.ObservationPlotsReassignedEvent
import com.terraformation.backend.tracking.event.ObservationPlotsUnderallocatedEvent
import com.terraformation.backend.tracking.event.ObservationRescheduledEvent
import com.terraformation.backend.tracking.event.ObservationScheduledEvent
import com.terraformation.backend.tracking.event.ObservationStartedEvent
import com.terraformation.backend.tracking.event.ObservationUpcomingNotificationDueEvent
import com.terraformation.backend.tracking.event.PlantingSeasonNotScheduledNotificationEvent
import com.terraformation.backend.tracking.event.PlantingSeasonNotScheduledSupportNotificationEvent
import com.terraformation.backend.tracking.event.PlantingSeasonRescheduledEvent
import com.terraformation.backend.tracking.event.PlantingSeasonScheduledEvent
import com.terraformation.backend.tracking.event.PlantingSeasonStartedEvent
import com.terraformation.backend.tracking.event.PlantingSiteMapEditedEvent
import com.terraformation.backend.tracking.event.RateLimitedMonitoringSpeciesTotalsEditedEvent
import com.terraformation.backend.tracking.event.RateLimitedT0DataAssignedEvent
import com.terraformation.backend.tracking.event.ScheduleObservationNotificationEvent
import com.terraformation.backend.tracking.event.ScheduleObservationReminderNotificationEvent
import com.terraformation.backend.tracking.event.StratumDensityUpdatedEvent
import com.terraformation.backend.tracking.model.DensityChangedEventModel
import com.terraformation.backend.tracking.model.ExistingObservationModel
import com.terraformation.backend.tracking.model.ExistingPlantingSiteModel
import com.terraformation.backend.tracking.model.MonitoringPlotModel
import com.terraformation.backend.tracking.model.PlantingSiteBuilder
import com.terraformation.backend.tracking.model.PlotT0DensityChangedEventModel
import com.terraformation.backend.tracking.model.ReplacementDuration
import com.terraformation.backend.tracking.model.ReplacementResult
import com.terraformation.backend.tracking.model.SpeciesDensityChangedEventModel
import com.terraformation.backend.tracking.model.StratumModel
import com.terraformation.backend.tracking.model.StratumT0DensityChangedEventModel
import com.terraformation.backend.tracking.model.SubstratumModel
import freemarker.template.Configuration
import io.mockk.CapturingSlot
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.spyk
import io.mockk.verify
import jakarta.mail.Message
import jakarta.mail.Multipart
import jakarta.mail.Part
import jakarta.mail.internet.MimeMessage
import jakarta.ws.rs.core.MediaType
import java.math.BigDecimal
import java.net.URI
import java.time.Instant
import java.time.InstantSource
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.jooq.Configuration as JooqConfiguration
import org.jooq.DSLContext
import org.jooq.TransactionalRunnable
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.mail.javamail.JavaMailSenderImpl

internal class NotificationServiceEmailTest {
  private val acceleratorUser: IndividualUser = mockk()
  private val activityStore: ActivityStore = mockk()
  private val adminUser: IndividualUser = mockk()
  private val clock: InstantSource = mockk()
  private val config: TerrawareServerConfig = mockk()
  private val deliverableStore: DeliverableStore = mockk()
  private val documentStore: DocumentStore = mockk()
  private val emailNotificationSettingsStore: EmailNotificationSettingsStore = mockk()
  private val facilityStore: FacilityStore = mockk()
  private val fundingEntityStore: FundingEntityStore = mockk()
  private val observationStore: ObservationStore = mockk()
  private val organizationStore: OrganizationStore = mockk()
  private val parentFetcher: ParentFetcher = mockk()
  private val plantingSeasonAllocatedSpeciesStore: PlantingSeasonAllocatedSpeciesStore = mockk()
  private val plantingSeasonScheduledDatesStore: PlantingSeasonScheduledDatesStore = mockk()
  private val plantingSeasonSpeciesTargetsStore: PlantingSeasonSpeciesTargetsStore = mockk()
  private val plantingSeasonStore: PlantingSeasonStore = mockk()
  private val plantingSiteStore: PlantingSiteStore = mockk()
  private val projectAcceleratorDetailsService: ProjectAcceleratorDetailsService = mockk()
  private val projectStore: ProjectStore = mockk()
  private val reportStore: ReportStore = mockk()
  private val sender: EmailSender = mockk()
  private val speciesStore: SpeciesStore = mockk()
  private val systemUser: SystemUser = SystemUser(mockk())
  private val user: IndividualUser = mockk()
  private val userInternalInterestsStore: UserInternalInterestsStore = mockk()
  private val userStore: UserStore = mockk()
  private val variableOwnerStore: VariableOwnerStore = mockk()
  private val variableStore: VariableStore = mockk()

  private val messages: Messages = Messages()
  private val moduleEventStore: ModuleEventStore = mockk(relaxed = true)
  private val moduleStore: ModuleStore = mockk(relaxed = true)
  private val notificationStore: NotificationStore = mockk(relaxed = true)
  private val dslContext: DSLContext =
      mockk<DSLContext>().apply {
        // Execute the transaction block synchronously so app-side app-notification inserts run.
        every { transaction(any<TransactionalRunnable>()) } answers
            {
              firstArg<TransactionalRunnable>().run(mockk<JooqConfiguration>(relaxed = true))
            }
      }

  private val webAppUrls = WebAppUrls(config, dummyKeycloakInfo())

  private val freeMarkerConfig =
      Configuration(Configuration.VERSION_2_3_31).apply {
        // Load the email template files from the templates folder in the build output.
        setClassLoaderForTemplateLoading(
            NotificationServiceEmailTest::class.java.classLoader,
            "templates",
        )
      }

  private val eventPublisher = TestEventPublisher()

  private val emailService =
      spyk(
          EmailService(
              config,
              emailNotificationSettingsStore,
              freeMarkerConfig,
              parentFetcher,
              sender,
              userStore,
          )
      )

  private val service =
      NotificationService(
          activityStore,
          clock,
          config,
          deliverableStore,
          documentStore,
          dslContext,
          emailService,
          eventPublisher,
          facilityStore,
          freeMarkerConfig,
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
          systemUser,
          userInternalInterestsStore,
          userStore,
          variableOwnerStore,
          variableStore,
          webAppUrls,
      )

  private val organization =
      OrganizationModel(
          OrganizationId(99),
          "Test Organization",
          createdTime = Instant.EPOCH,
          totalUsers = 1,
      )
  private val nonAcceleratorOrganization =
      OrganizationModel(
          OrganizationId(100),
          "Test Organization",
          createdTime = Instant.EPOCH,
          internalTags = emptySet(),
          totalUsers = 1,
      )
  private val facility: FacilityModel =
      FacilityModel(
          connectionState = FacilityConnectionState.Configured,
          createdTime = Instant.EPOCH,
          description = null,
          facilityNumber = 1,
          id = FacilityId(123),
          modifiedTime = Instant.EPOCH,
          name = "Test Facility",
          organizationId = organization.id,
          lastTimeseriesTime = Instant.EPOCH,
          maxIdleMinutes = 15,
          nextNotificationTime = Instant.EPOCH,
          type = FacilityType.SeedBank,
      )
  private val devicesRow =
      DevicesRow(
          id = DeviceId(8),
          facilityId = facility.id,
          name = "Test Device",
          deviceType = "sensor",
      )
  private val automation =
      AutomationModel(
          createdTime = Instant.EPOCH,
          description = null,
          deviceId = devicesRow.id!!,
          facilityId = facility.id,
          id = AutomationId(9),
          lowerThreshold = 1.0,
          modifiedTime = Instant.EPOCH,
          name = "Test Automation",
          settings = null,
          timeseriesName = "Test Timeseries",
          type = AutomationModel.SENSOR_BOUNDS_TYPE,
          upperThreshold = 2.0,
          verbosity = 0,
      )
  private val accessionId = AccessionId(13)
  private val accessionNumber = "202201010001"
  private val acceleratorReportId = ReportId(1)
  private val acceleratorUserId = UserId(3)
  private val applicationId = ApplicationId(1)
  private val monitoringPlot =
      MonitoringPlotModel(
          id = MonitoringPlotId(1),
          boundary = polygon(1),
          isAdHoc = false,
          isAvailable = false,
          plotNumber = 5432L,
          sizeMeters = 30,
          elevationMeters = BigDecimal.ONE,
      )
  private val substratum =
      SubstratumModel(
          id = SubstratumId(1),
          areaHa = BigDecimal.ONE,
          boundary = multiPolygon(1),
          name = "My Stratum",
          fullName = "My Stratum",
          stableId = StableId("stableSubstratum"),
          monitoringPlots = listOf(monitoringPlot),
      )
  private val stratum =
      StratumModel(
          id = StratumId(1),
          areaHa = BigDecimal.ONE,
          boundary = multiPolygon(1),
          boundaryModifiedTime = Instant.EPOCH,
          name = "My Stratum",
          stableId = StableId("stableStratum"),
          substrata = listOf(substratum),
      )

  private val plantingSite =
      ExistingPlantingSiteModel(
          boundary = multiPolygon(1),
          description = null,
          id = PlantingSiteId(1),
          organizationId = organization.id,
          name = "My Site",
          strata = listOf(stratum),
          timeZone = ZoneId.of("Asia/Tokyo"),
      )
  private val project =
      ExistingProjectModel(
          id = ProjectId(1),
          name = "My Project",
          organizationId = organization.id,
          phase = AcceleratorPhase.Phase1FeasibilityStudy,
      )
  private val plantingSeason =
      ExistingPlantingSeasonModel(
          endDate = LocalDate.of(2026, 6, 30),
          id = PlantingSeasonId(1),
          name = "Spring Season",
          plantingSiteId = PlantingSiteId(1),
          startDate = LocalDate.of(2026, 3, 1),
          status = PlantingSeasonStatus.Upcoming,
      )

  private val species =
      ExistingSpeciesModel(
          createdTime = Instant.EPOCH,
          id = SpeciesId(1),
          modifiedTime = Instant.EPOCH,
          organizationId = organization.id,
          scientificName = "A Species",
      )
  private val upcomingObservation =
      ExistingObservationModel(
          endDate = LocalDate.of(2023, 9, 30),
          id = ObservationId(1),
          isAdHoc = false,
          observationType = ObservationType.Monitoring,
          plantingSiteId = plantingSite.id,
          startDate = LocalDate.of(2023, 9, 1),
          state = ObservationState.Upcoming,
      )

  private val activity =
      ExistingActivityModel(
          activityDate = LocalDate.of(2025, 1, 2),
          activityStatus = ActivityStatus.Verified,
          activityType = ActivityType.SeedCollection,
          createdBy = acceleratorUserId,
          createdTime = Instant.EPOCH,
          description = "description",
          id = ActivityId(1),
          isHighlight = false,
          media = emptyList(),
          modifiedBy = acceleratorUserId,
          modifiedTime = Instant.EPOCH,
          projectId = project.id,
      )

  private val observation =
      ExistingObservationModel(
          completedTime =
              ZonedDateTime.of(2026, 1, 6, 1, 2, 3, 0, plantingSite.timeZone!!).toInstant(),
          endDate = LocalDate.of(2026, 1, 7),
          id = ObservationId(1),
          isAdHoc = false,
          observationType = ObservationType.Monitoring,
          plantingSiteHistoryId = PlantingSiteHistoryId(1),
          plantingSiteId = plantingSite.id,
          requestedSubstratumIds = setOf(SubstratumId(1)),
          startDate = LocalDate.of(2026, 1, 2),
          state = ObservationState.Completed,
          upcomingNotificationSentTime = null,
      )

  private val projectAcceleratorDetails =
      ProjectAcceleratorDetailsModel(
          dealName = "XXX_DealName",
          projectId = project.id,
      )

  private val deliverableCategory = DeliverableCategory.Compliance
  private val deliverable =
      DeliverableSubmissionModel(
          category = deliverableCategory,
          deliverableId = DeliverableId(1),
          descriptionHtml = null,
          documents = emptyList(),
          dueDate = null,
          feedback = null,
          internalComment = null,
          modifiedTime = null,
          moduleId = ModuleId(1),
          moduleName = "Module",
          moduleTitle = null,
          name = "Deliverable name",
          organizationId = organization.id,
          organizationName = organization.name,
          position = 1,
          projectDealName = null,
          projectId = project.id,
          projectName = project.name,
          required = false,
          sensitive = false,
          status = SubmissionStatus.Completed,
          submissionId = SubmissionId(1),
          templateUrl = null,
          type = DeliverableType.Questions,
      )

  private val document =
      ExistingDocumentModel(
          createdBy = UserId(1),
          createdTime = Instant.EPOCH,
          documentTemplateId = DocumentTemplateId(1),
          documentTemplateName = "Template Name",
          id = DocumentId(1),
          modifiedBy = UserId(1),
          modifiedTime = Instant.EPOCH,
          name = "My Document",
          ownedBy = UserId(1),
          projectDealName = null,
          projectId = project.id,
          projectName = project.name,
          status = DocumentStatus.Ready,
          variableManifestId = VariableManifestId(1),
      )

  private val sectionVariable =
      SectionVariable(
          BaseVariableProperties(
              id = VariableId(1),
              name = "Overview",
              manifestId = VariableManifestId(1),
              position = 0,
              stableId = StableId("stable"),
          ),
          renderHeading = false,
      )

  private val fundingEntity =
      FundingEntityModel(
          id = FundingEntityId(1),
          name = "My Funding Entity",
          createdTime = Instant.EPOCH,
          modifiedTime = Instant.EPOCH,
      )

  private val report =
      ReportModel(
          id = acceleratorReportId,
          configId = ProjectReportConfigId(1),
          projectId = project.id,
          projectDealName = "Deal name",
          quarter = ReportQuarter.Q1,
          status = ReportStatus.Submitted,
          startDate = LocalDate.of(2025, Month.JANUARY, 1),
          endDate = LocalDate.of(2025, Month.MARCH, 31),
          createdBy = UserId(1),
          createdByUser = SimpleUserModel(UserId(1), "First Last"),
          createdTime = Instant.EPOCH,
          modifiedBy = UserId(1),
          modifiedByUser = SimpleUserModel(UserId(1), "First Last"),
          modifiedTime = Instant.EPOCH,
          submittedBy = UserId(1),
          submittedTime = Instant.EPOCH,
      )

  private val organizationRecipients = setOf("org1@terraware.io", "org2@terraware.io")

  private val tfContactUserId1 = UserId(5)
  private val tfContactUserId2 = UserId(50)
  private val tfContactEmail1 = "tfcontact1@terraformation.com"
  private val tfContactEmail2 = "tfcontact2@terraformation.com"
  private val tfContactUser1 = userForEmail(tfContactEmail1, tfContactUserId1)
  private val tfContactUser2 = userForEmail(tfContactEmail2, tfContactUserId2)

  private val sectionOwnerUserId = UserId(6)
  private val sectionOwnerEmail = "owner@terraformation.com"
  private val sectionOwnerUser = userForEmail(sectionOwnerEmail)

  private val funderUserId = UserId(7)
  private val funderEmail = "funder@terraformation.com"
  private val funderUser = funderUserForEmail(funderEmail)

  private val supportContactEmail = "support@terraformation.com"

  private val mimeMessageSlot = slot<MimeMessage>()
  private val sentMessages = mutableMapOf<String, MutableList<MimeMessage>>()

  @BeforeEach
  fun setUp() {
    val emailConfig: TerrawareServerConfig.EmailConfig = mockk(relaxed = true)

    every { clock.instant() } returns Instant.EPOCH
    every { config.email } returns emailConfig
    every { config.support.email } returns supportContactEmail
    every { config.webAppUrl } returns URI("https://test.terraware.io")
    every { emailConfig.enabled } returns true
    every { emailConfig.senderAddress } returns "testsender@terraware.io"

    every { acceleratorUser.email } returns "accelerator@terraformation.com"
    every { acceleratorUser.fullName } returns "Accelerator Expert"
    every { acceleratorUser.locale } returns Locale.ENGLISH
    every { acceleratorUser.userId } returns acceleratorUserId
    every { activityStore.fetchOneById(activity.id) } returns activity
    every { adminUser.canSendAlert(any()) } returns true
    every { adminUser.email } returns "admin@test.com"
    every { adminUser.fullName } returns "Admin Name"
    every { adminUser.userId } returns UserId(1)
    every { deliverableStore.fetchDeliverableCategory(any()) } returns deliverableCategory
    every {
      deliverableStore.fetchDeliverableSubmissions(deliverableId = deliverable.deliverableId)
    } returns listOf(deliverable)
    every {
      deliverableStore.fetchDeliverableSubmissions(
          deliverableId = deliverable.deliverableId,
          projectId = deliverable.projectId,
      )
    } returns listOf(deliverable)
    every { documentStore.fetchOneById(document.id) } returns document
    every { facilityStore.fetchOneById(facility.id) } returns facility
    every { fundingEntityStore.fetchOneById(fundingEntity.id) } returns fundingEntity
    every { observationStore.fetchObservationById(observation.id) } returns observation
    every { organizationStore.fetchOneById(organization.id) } returns organization
    every { organizationStore.fetchOneById(nonAcceleratorOrganization.id) } returns
        nonAcceleratorOrganization
    every { parentFetcher.getFacilityId(accessionId) } returns facility.id
    every { parentFetcher.getFacilityName(accessionId) } returns facility.name
    every { emailNotificationSettingsStore.isOptedIn(any(), any()) } returns true
    every { parentFetcher.getFundingEntityIds(project.id) } returns listOf(fundingEntity.id)
    every { parentFetcher.getOrganizationId(accessionId) } returns organization.id
    every { parentFetcher.getOrganizationId(applicationId) } returns organization.id
    every { parentFetcher.getOrganizationId(facility.id) } returns organization.id
    every { parentFetcher.getOrganizationId(upcomingObservation.id) } returns organization.id
    every { parentFetcher.getOrganizationId(plantingSite.id) } returns organization.id
    every { parentFetcher.getOrganizationId(project.id) } returns organization.id
    every { parentFetcher.hasAcceleratorOrApplicationProjects(any()) } returns false
    every { parentFetcher.hasAcceleratorOrApplicationProjects(organization.id) } returns true
    every { parentFetcher.getPlantingSiteId(monitoringPlot.id) } returns plantingSite.id
    every {
      plantingSiteStore.fetchMonitoringPlotNumbers(plantingSite.id, listOf(monitoringPlot.id))
    } returns mapOf(monitoringPlot.id to monitoringPlot.plotNumber)
    every { plantingSeasonStore.fetchById(plantingSeason.id) } returns plantingSeason
    every { plantingSiteStore.fetchSiteById(plantingSite.id, any()) } returns plantingSite
    every { projectAcceleratorDetailsService.fetchOneById(project.id) } returns
        projectAcceleratorDetails
    every { projectStore.fetchOneById(project.id) } returns project
    every { reportStore.fetchOne(acceleratorReportId) } returns report
    every { sender.createMimeMessage() } answers { JavaMailSenderImpl().createMimeMessage() }
    every { speciesStore.fetchScientificNames(organization.id, any()) } answers
        {
          secondArg<Collection<SpeciesId>>()
              .filter { it == species.id }
              .associateWith { species.scientificName }
        }
    every { speciesStore.fetchSpeciesById(species.id) } returns species
    every { user.email } returns "user@test.com"
    every { user.fullName } returns "Normal User"
    every { user.firstName } returns "Normal"
    every { user.locale } returns Locale.ENGLISH
    every { user.userId } returns UserId(2)
    every { userInternalInterestsStore.conditionForUsers(any()) } returns DSL.trueCondition()
    every { userStore.getTerraformationContactUsers(any()) } returns emptyList()
    every { userStore.fetchByFundingEntityId(fundingEntity.id) } returns listOf(funderUser)
    every { userStore.fetchByOrganizationId(any(), any(), any()) } returns
        organizationRecipients.map { userForEmail(it) }
    every { userStore.fetchManyById(any()) } returns emptyList()
    every {
      userStore.fetchByOrganizationId(organization.id, false, setOf(Role.TerraformationContact))
    } returns listOf(tfContactUser1, tfContactUser2)
    every { userStore.fetchFullNameById(acceleratorUserId) } returns acceleratorUser.fullName
    every { userStore.fetchOneById(adminUser.userId) } returns adminUser
    every { userStore.fetchOneById(user.userId) } returns user
    every { userStore.fetchOneById(tfContactUserId1) } returns tfContactUser1
    every { userStore.fetchOneById(tfContactUserId2) } returns tfContactUser2
    every { userStore.fetchOneById(sectionOwnerUserId) } returns sectionOwnerUser
    every { userStore.fetchOneById(funderUserId) } returns funderUser
    every { userStore.fetchWithGlobalRoles(setOf(GlobalRole.TFExpert), any()) } returns
        listOf(acceleratorUser)
    every { variableStore.fetchOneVariable(sectionVariable.id, sectionVariable.manifestId) } returns
        sectionVariable

    every { sender.send(capture(mimeMessageSlot)) } answers
        { answer ->
          val message = answer.invocation.args[0] as? MimeMessage ?: fail("No message found")
          // The MimeMessage object is reused and mutated, so need to make a copy of it.
          val messageCopy = MimeMessage(message)
          val recipientsString = message.getRecipientsString(Message.RecipientType.TO)
          recipientsString.forEach {
            sentMessages.getOrPut(it) { mutableListOf() }.add(messageCopy)
          }

          "message id"
        }
    every { userStore.fetchByEmail(any()) } answers
        { answer ->
          userForEmail(answer.invocation.args[0] as String)
        }

    listOf(user, adminUser, sectionOwnerUser, tfContactUser1, tfContactUser2).forEach { targetUser
      ->
      val funcSlot = CapturingSlot<() -> Any>()
      every { targetUser.recordPermissionChecks(capture(funcSlot)) } answers { funcSlot.captured() }
    }
  }

  @Test
  fun facilityAlertRequested() {
    val body = "test < body"
    val escapedBody = "test &lt; body"
    val subject = "test subject"

    service.on(FacilityAlertRequestedEvent(facility.id, subject, body, adminUser.userId))

    assertSubjectContains(subject)
    assertBodyContains(escapedBody, "Alert body")
    assertBodyContains(facility.name, "Facility name")
    assertRecipientsEqual(organizationRecipients)
  }

  @Test
  fun facilityIdle() {
    service.on(FacilityIdleEvent(facility.id))

    assertBodyContains(webAppUrls.fullFacilityMonitoring(organization.id, facility.id), "Link URL")
    assertRecipientsEqual(organizationRecipients)
  }

  @Test
  fun userAddedToOrganization() {
    service.on(UserAddedToOrganizationEvent(user.userId, organization.id, adminUser.userId))

    assertBodyContains(organization.name, "Organization name")
    assertBodyContains(adminUser.fullName!!, "Admin name")
    assertBodyContains(webAppUrls.fullOrganizationHome(organization.id), "Link URL")
    assertSubjectContains("You've")
    assertRecipientsEqual(setOf(user.email))
  }

  @Test
  fun userRegistered() {
    service.on(UserRegisteredEvent(user.userId))

    assertBodyContains(user.firstName!!, "First name")
    assertBodyContains(user.email, "Email")
    assertBodyContains(config.webAppUrl, "Link URL")
    assertSubjectContains("Welcome")
    assertRecipientsEqual(setOf(user.email))
  }

  @Test
  fun acceleratorAdminInvited() {
    service.on(
        AcceleratorAdminInvitedEvent(
            userId = user.userId,
            email = user.email,
            invitedBy = adminUser.userId,
        )
    )

    assertBodyContains(
        webAppUrls.acceleratorAdminRegistrationUrl(user.email),
        "Registration URL",
    )
    assertSubjectContains("You've been invited to be an admin on Terraware")
    assertRecipientsEqual(setOf(user.email))
  }

  @Test
  fun funderInvitedToFundingEntity() {
    service.on(FunderInvitedToFundingEntityEvent(user.email, fundingEntity.id))

    assertBodyContains("My Funding Entity", "Funding Entity name")
    assertBodyContains(webAppUrls.funderPortalRegistrationUrl(user.email), "Registration URL")
    assertSubjectContains("You've been invited to the Funder Portal under My Funding Entity")
    assertRecipientsEqual(setOf(user.email))
  }

  @Test
  fun userAddedToTerraware() {
    service.on(UserAddedToTerrawareEvent(user.userId, organization.id, adminUser.userId))

    assertBodyContains(organization.name, "Organization name")
    assertBodyContains(adminUser.fullName!!, "Admin name")
    assertBodyContains(
        webAppUrls.terrawareRegistrationUrl(organization.id, user.email),
        "Registration URL",
    )
    assertSubjectContains("You've")
    assertRecipientsEqual(setOf(user.email))
  }

  @Test
  fun accessionDryingEnd() {
    service.on(AccessionDryingEndEvent(accessionNumber, accessionId))
    service.on(NotificationJobSucceededEvent())

    assertBodyContains(facility.name, "Facility name")
    assertBodyContains(accessionNumber, "Accession number")
    assertBodyContains(webAppUrls.fullAccession(accessionId, organization.id), "Link URL")
    assertRecipientsEqual(organizationRecipients)
  }

  @Test
  fun reportCreated() {
    val admins = listOf("admin1@x.com", "admin2@x.com", "gibberish@x.com")
    every {
      userStore.fetchByOrganizationId(organization.id, true, setOf(Role.Owner, Role.Admin))
    } returns admins.map { userForEmail(it) }

    service.on(
        SeedFundReportCreatedEvent(
            SeedFundReportMetadata(
                SeedFundReportId(1),
                organizationId = organization.id,
                quarter = 3,
                status = SeedFundReportStatus.New,
                year = 2023,
            )
        )
    )

    val englishMessage = sentMessageFor("admin1@x.com")
    val gibberishMessage = sentMessageFor("gibberish@x.com")

    assertBodyContains("2023-Q3", "Year and quarter", message = englishMessage)
    assertBodyContains("Seed Fund Report", "English text", message = englishMessage)
    assertBodyContains(
        "Seed Fund Report".toGibberish(),
        "Gibberish text",
        message = gibberishMessage,
    )
    assertRecipientsEqual(admins.toSet())
  }

  @ParameterizedTest
  @EnumSource(ObservationType::class, names = ["Monitoring", "BaselineSurvey"])
  fun `observation started uses wording for the observation type`(
      observationType: ObservationType
  ) {
    val event =
        ObservationStartedEvent(
            ExistingObservationModel(
                endDate = LocalDate.of(2023, 9, 30),
                id = ObservationId(1),
                isAdHoc = false,
                observationType = observationType,
                plantingSiteId = plantingSite.id,
                startDate = LocalDate.of(2023, 9, 1),
                state = ObservationState.InProgress,
            )
        )

    service.on(event)

    if (observationType == ObservationType.BaselineSurvey) {
      assertSubjectContains("It is time to conduct the Baseline Survey of My Site.")
      assertBodyContains("It is time to conduct the Baseline Survey of Planting Site My Site!")
      assertBodyContains(
          "The Baseline Survey should be done now, ideally before you start planting."
      )
    } else {
      assertSubjectContains("It is time to monitor your plantings!")
      assertBodyContains("It is time to monitor your plantings!")
      assertBodyContains("Observations of your plantings need to be completed this month.")
    }
    assertRecipientsEqual(organizationRecipients)
    assertBodyContains("Go to Terraware", "Button label")
    assertBodyContains(webAppUrls.fullObservations(organization.id, plantingSite.id), "Link URL")
    assertIsEventListener<ObservationStartedEvent>(service)
  }

  @Test
  fun `observationStarted does not notify for biomass observation`() {
    val event =
        ObservationStartedEvent(
            upcomingObservation.copy(
                observationType = ObservationType.BiomassMeasurements,
                state = ObservationState.InProgress,
            )
        )

    service.on(event)

    assertNoMessageSent()
  }

  @Test
  fun observationUpcomingNotificationDue() {
    val recipients = setOf("english@x.com", "gibberish@x.com")
    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns
        recipients.map { userForEmail(it) }

    val event = ObservationUpcomingNotificationDueEvent(upcomingObservation)

    service.on(event)

    val englishMessage = sentMessageFor("english@x.com")
    val gibberishMessage = sentMessageFor("gibberish@x.com")

    assertSubjectContains("Upcoming Plant Monitoring Observation", message = englishMessage)
    assertBodyContains(
        "My Site has a Plant Monitoring observation event",
        message = englishMessage,
    )
    assertBodyContains("September 1, 2023", "Start date", message = englishMessage)
    assertBodyContains(
        webAppUrls.googlePlay.toString(),
        "Google Play URL",
        message = englishMessage,
    )

    assertBodyContains(
        "Observation".toGibberish(),
        "Localized text (gibberish)",
        message = gibberishMessage,
    )
    assertBodyContains("2023 Sep 1", "Start date (gibberish)", message = gibberishMessage)
    assertBodyContains(
        webAppUrls.appStore.toString(),
        "App Store URL (gibberish)",
        message = gibberishMessage,
    )

    assertRecipientsEqual(recipients)
  }

  @Test
  fun `upcoming biomass monitoring email uses biomass wording`() {
    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns
        listOf(userForEmail("english@x.com"))

    val event =
        ObservationUpcomingNotificationDueEvent(
            upcomingObservation.copy(observationType = ObservationType.BiomassMeasurements)
        )

    service.on(event)

    assertSubjectContains("Upcoming Biomass Monitoring Observation")
    assertBodyContains("Upcoming Biomass Monitoring Observation")
    assertBodyContains("My Site has a Biomass Monitoring observation event")
    assertBodyContains("September 1, 2023", "Start date")
  }

  @Test
  fun observationScheduledNotification() {
    val event = ObservationScheduledEvent(upcomingObservation)

    service.on(event)

    assertSubjectContains("Test Organization")
    assertSubjectContains("My Site")
    assertSubjectContains("has scheduled a Plant Monitoring observation")
    assertBodyContains("Plant Monitoring observation scheduled")
    assertBodyContains("September 1, 2023", "Start date")
    assertBodyContains("September 30, 2023", "End date")

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))
  }

  @Test
  fun observationRescheduledNotification() {
    val event =
        ObservationRescheduledEvent(
            upcomingObservation,
            ExistingObservationModel(
                endDate = LocalDate.of(2023, 10, 31),
                id = ObservationId(1),
                isAdHoc = false,
                observationType = ObservationType.Monitoring,
                plantingSiteId = plantingSite.id,
                startDate = LocalDate.of(2023, 10, 1),
                state = ObservationState.Upcoming,
            ),
        )

    service.on(event)

    assertSubjectContains("Test Organization")
    assertSubjectContains("My Site")
    assertSubjectContains("has rescheduled a Plant Monitoring observation")
    assertBodyContains("Plant Monitoring observation rescheduled")
    assertBodyContains("September 1, 2023", "Original start date")
    assertBodyContains("September 30, 2023", "Original end date")
    assertBodyContains("October 1, 2023", "New start date")
    assertBodyContains("October 31, 2023", "New end date")

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))
  }

  @Test
  fun `scheduled baseline survey email uses baseline wording`() {
    val event =
        ObservationScheduledEvent(
            upcomingObservation.copy(observationType = ObservationType.BaselineSurvey)
        )

    service.on(event)

    assertSubjectContains("has scheduled a Baseline Survey")
    assertBodyContains("Baseline Survey scheduled")
    assertBodyContains("September 1, 2023", "Start date")
    assertBodyContains("September 30, 2023", "End date")

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))
  }

  @Test
  fun `rescheduled biomass monitoring email uses biomass wording`() {
    val originalObservation =
        upcomingObservation.copy(observationType = ObservationType.BiomassMeasurements)
    val event =
        ObservationRescheduledEvent(
            originalObservation,
            originalObservation.copy(
                endDate = LocalDate.of(2023, 10, 31),
                startDate = LocalDate.of(2023, 10, 1),
            ),
        )

    service.on(event)

    assertSubjectContains("has rescheduled a Biomass Monitoring observation")
    assertBodyContains("Biomass Monitoring observation rescheduled")
    assertBodyContains("October 1, 2023", "New start date")

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))
  }

  @Test
  fun scheduleObservationNotification() {
    val recipients = setOf("english@x.com", "gibberish@x.com")
    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns
        recipients.map { userForEmail(it) }

    val event = ScheduleObservationNotificationEvent(PlantingSiteId(1))

    service.on(event)

    val englishMessage = sentMessageFor("english@x.com")
    val gibberishMessage = sentMessageFor("gibberish@x.com")

    assertBodyContains("Schedule an observation", message = englishMessage)

    assertBodyContains(
        "Schedule an observation".toGibberish(),
        "Localized text (gibberish)",
        message = gibberishMessage,
    )

    assertRecipientsEqual(recipients)
  }

  @Test
  fun scheduleObservationReminderNotification() {
    val recipients = setOf("english@x.com", "gibberish@x.com")
    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns
        recipients.map { userForEmail(it) }

    val event = ScheduleObservationReminderNotificationEvent(PlantingSiteId(1))

    service.on(event)

    val englishMessage = sentMessageFor("english@x.com")
    val gibberishMessage = sentMessageFor("gibberish@x.com")

    assertBodyContains("Reminder: Schedule an observation", message = englishMessage)

    assertBodyContains(
        "Reminder: Schedule an observation".toGibberish(),
        "Localized text (gibberish)",
        message = gibberishMessage,
    )

    assertRecipientsEqual(recipients)
  }

  @Test
  fun `observationNotScheduledNotification with TFContact`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)

    val event = ObservationNotScheduledNotificationEvent(PlantingSiteId(1))

    service.on(event)

    assertSubjectContains("Test Organization")
    assertSubjectContains("My Site")
    assertSubjectContains("has not scheduled an observation")
    assertBodyContains("but the organization has not scheduled one")

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))
  }

  @Test
  fun `observationNotScheduledNotification without TFContact`() {
    val event = ObservationNotScheduledNotificationEvent(PlantingSiteId(1))

    service.on(event)

    assertMissingContactEvent(
        "has not scheduled an observation",
        "but the organization has not scheduled one",
    )
  }

  @Test
  fun `observationNotScheduledNotification without TFContact for non-accelerator organization`() {
    every { config.support.email } returns null

    val event = ObservationNotScheduledNotificationEvent(PlantingSiteId(1))
    every { plantingSiteStore.fetchSiteById(plantingSite.id, any()) } returns
        plantingSite.copy(organizationId = nonAcceleratorOrganization.id)

    service.on(event)

    assertNoMessageSent()
  }

  @Test
  fun `missing contact event includes the original notification in English without support email`() {
    every { config.support.email } returns null

    Locales.GIBBERISH.use {
      service.on(ObservationNotScheduledNotificationEvent(PlantingSiteId(1)))
    }

    eventPublisher.assertEventPublished(
        TerraformationContactMissingEvent(
            organization.id,
            organization.name,
            "Organization Test Organization has not scheduled an observation of planting site My Site",
            "Organization Test Organization has not scheduled an observation of planting site My Site\n\n" +
                "Planting site My Site is ready to have its next observation scheduled, but the organization has not scheduled one.",
        )
    )
    assertRecipientsEqual(emptySet())
  }

  @Test
  fun observationNotStarted() {
    val event =
        ObservationNotStartedEvent(ObservationId(1), ObservationType.Monitoring, PlantingSiteId(1))

    service.on(event)

    assertSubjectContains("Scheduled Plant Monitoring Observation for My Site Not Started")
    assertBodyContains("You scheduled a Plant Monitoring Observation for My Site")
    assertBodyContains("Contact Us")

    assertRecipientsEqual(organizationRecipients)
  }

  @Test
  fun `not started email for a deleted baseline survey uses baseline wording`() {
    val event =
        ObservationNotStartedEvent(
            ObservationId(999),
            ObservationType.BaselineSurvey,
            PlantingSiteId(1),
        )

    service.on(event)

    assertSubjectContains("Scheduled Baseline Survey for My Site Not Started")
    assertBodyContains("You scheduled a Baseline Survey for My Site")

    assertRecipientsEqual(organizationRecipients)
  }

  @Test
  fun `observationMonitoringPlotReplaced with Terraformation contact`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)

    val event =
        ObservationPlotReplacedEvent(
            ReplacementDuration.LongTerm,
            "Just because",
            upcomingObservation,
            MonitoringPlotId(1),
        )

    service.on(event)

    assertSubjectContains("Test Organization")
    assertSubjectContains("has requested an observation plot change")
    assertBodyNotContains("no assigned Terraformation primary project")
    assertBodyContains("justification given is: Just because")
    assertBodyContains("duration for the change is: Long-Term/Permanent")

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))
  }

  @Test
  fun `observationMonitoringPlotReplaced does not notify for biomass observation`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)

    val event =
        ObservationPlotReplacedEvent(
            ReplacementDuration.LongTerm,
            "Just because",
            upcomingObservation.copy(observationType = ObservationType.BiomassMeasurements),
            MonitoringPlotId(1),
        )

    service.on(event)

    assertNoMessageSent()
  }

  @Test
  fun `observationMonitoringPlotReplaced without Terraformation contact`() {
    val event =
        ObservationPlotReplacedEvent(
            ReplacementDuration.LongTerm,
            "Just because",
            upcomingObservation,
            MonitoringPlotId(1),
        )

    service.on(event)

    assertMissingContactEvent(
        "has requested an observation plot change",
        "justification given is: Just because",
        "duration for the change is: Long-Term/Permanent",
    )
  }

  @Test
  fun `observationMonitoringPlotReplaced without Terraformation contact for non-accelerator organization`() {
    every { config.support.email } returns null

    val event =
        ObservationPlotReplacedEvent(
            ReplacementDuration.LongTerm,
            "Just because",
            upcomingObservation,
            MonitoringPlotId(1),
        )

    every { plantingSiteStore.fetchSiteById(plantingSite.id, any()) } returns
        plantingSite.copy(organizationId = nonAcceleratorOrganization.id)

    service.on(event)

    assertNoMessageSent()
  }

  @Test
  fun observationPlotsReassigned() {
    val recipients = setOf("english@x.com", "gibberish@x.com")
    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns
        recipients.map { userForEmail(it) }
    every { observationStore.fetchObservationById(observation.id) } returns
        observation.copy(state = ObservationState.Upcoming)

    service.on(
        ObservationPlotsReassignedEvent(
            observation.id,
            ObservationType.Monitoring,
            plantingSite.id,
        )
    )

    val message = sentMessageFor("english@x.com")

    assertSubjectContains(
        "Upcoming Plant Monitoring Observation has new plot locations",
        message = message,
    )
    assertBodyContains(
        "My Site has a Plant Monitoring Observation scheduled for",
        message = message,
    )
    assertBodyContains("Friday, January 2, 2026", "Start date", message = message)
    assertBodyContains(
        webAppUrls.fullObservation(organization.id, plantingSite.id, observation.id).toString(),
        "Observation URL",
        message = message,
    )
    assertBodyContains("See Observation", message = message)
    assertRecipientsEqual(recipients)

    assertIsEventListener<ObservationPlotsReassignedEvent>(service)
  }

  @Test
  fun `plot reassignment email uses upcoming biomass monitoring wording`() {
    every { observationStore.fetchObservationById(observation.id) } returns
        observation.copy(state = ObservationState.Upcoming)

    service.on(
        ObservationPlotsReassignedEvent(
            observation.id,
            ObservationType.BiomassMeasurements,
            plantingSite.id,
        )
    )

    assertSubjectContains("Upcoming Biomass Monitoring Observation has new plot locations")
    assertBodyContains("has a Biomass Monitoring Observation scheduled for")
  }

  @Test
  fun `plot reassignment email uses in-progress plant monitoring wording`() {
    every { observationStore.fetchObservationById(observation.id) } returns
        observation.copy(state = ObservationState.InProgress)

    service.on(
        ObservationPlotsReassignedEvent(
            observation.id,
            ObservationType.Monitoring,
            plantingSite.id,
        )
    )

    assertSubjectContains("In-progress Plant Monitoring Observation has new plot locations")
    assertBodyContains("has a Plant Monitoring Observation that was scheduled to start on")
  }

  @Test
  fun observationPlotsUnderallocated() {
    val event =
        ObservationPlotsUnderallocatedEvent(
            observation.id,
            ObservationType.Monitoring,
            plantingSite.id,
            listOf(
                ObservationPlotsUnderallocatedEvent.Shortfall(
                    numAllocated = 3,
                    numConfigured = 5,
                    stratumId = stratum.id,
                    stratumName = "Stratum 1",
                ),
                ObservationPlotsUnderallocatedEvent.Shortfall(
                    numAllocated = 2,
                    numConfigured = 9,
                    stratumId = stratum.id,
                    stratumName = "Stratum 5",
                ),
            ),
        )

    service.on(event)

    assertSubjectContains(
        "Plant Monitoring observation scheduled with fewer than requested monitoring plots"
    )
    assertBodyContains("scheduled the Plant Monitoring observation for My Site")
    assertBodyContains("stratum Stratum 1")
    assertBodyContains("stratum Stratum 5")
    assertBodyContains(" 5 assigned monitoring plots")
    assertBodyContains("enough space to fit 2 ")

    assertIsEventListener<ObservationPlotsUnderallocatedEvent>(service)
  }

  @Test
  fun `plot underallocation email for a baseline survey uses baseline wording`() {
    val event =
        ObservationPlotsUnderallocatedEvent(
            observation.id,
            ObservationType.BaselineSurvey,
            plantingSite.id,
            listOf(
                ObservationPlotsUnderallocatedEvent.Shortfall(
                    numAllocated = 3,
                    numConfigured = 5,
                    stratumId = stratum.id,
                    stratumName = "Stratum 1",
                )
            ),
        )

    service.on(event)

    assertSubjectContains("Baseline Survey scheduled with fewer than requested monitoring plots")
    assertBodyContains("scheduled the Baseline Survey for My Site")
  }

  @Test
  fun `plantingSeasonScheduled with Terraformation contact`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)

    val event =
        PlantingSeasonScheduledEvent(
            plantingSeasonId = PlantingSeasonId(1),
            plantingSiteId = plantingSite.id,
            startDate = LocalDate.of(2023, 1, 1),
            endDate = LocalDate.of(2023, 3, 3),
        )

    service.on(event)

    assertSubjectContains("Test Organization")
    assertSubjectContains("My Site")
    assertSubjectContains("scheduled")
    assertBodyContains("My Site")
    assertBodyContains("2023-01-01 through 2023-03-03")

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))
  }

  @Test
  fun `plantingSeasonScheduled without Terraformation contact`() {
    val event =
        PlantingSeasonScheduledEvent(
            plantingSeasonId = PlantingSeasonId(1),
            plantingSiteId = plantingSite.id,
            startDate = LocalDate.of(2023, 1, 1),
            endDate = LocalDate.of(2023, 3, 3),
        )

    service.on(event)

    assertNoMessageSent()
  }

  @Test
  fun `plantingSeasonRescheduled with Terraformation contact`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)

    val event =
        PlantingSeasonRescheduledEvent(
            plantingSeasonId = PlantingSeasonId(1),
            plantingSiteId = plantingSite.id,
            oldStartDate = LocalDate.of(2023, 1, 1),
            oldEndDate = LocalDate.of(2023, 3, 3),
            newStartDate = LocalDate.of(2023, 1, 2),
            newEndDate = LocalDate.of(2023, 3, 4),
        )

    service.on(event)

    assertSubjectContains("Test Organization")
    assertSubjectContains("My Site")
    assertSubjectContains("rescheduled")
    assertBodyContains("My Site")
    assertBodyContains("was scheduled for 2023-01-01 through 2023-03-03")
    assertBodyContains("is scheduled for 2023-01-02 through 2023-03-04")

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))
  }

  @Test
  fun `plantingSeasonRescheduled without Terraformation contact`() {
    val event =
        PlantingSeasonRescheduledEvent(
            plantingSeasonId = PlantingSeasonId(1),
            plantingSiteId = plantingSite.id,
            oldStartDate = LocalDate.of(2023, 1, 1),
            oldEndDate = LocalDate.of(2023, 3, 3),
            newStartDate = LocalDate.of(2023, 1, 2),
            newEndDate = LocalDate.of(2023, 3, 4),
        )

    service.on(event)

    assertNoMessageSent()
  }

  @Test
  fun plantingSeasonStarted() {
    val event = PlantingSeasonStartedEvent(plantingSite.id, PlantingSeasonId(1))

    service.on(event)

    assertSubjectContains("planting")
    assertBodyContains("My Site", "Text")
    assertBodyContains("Planting season", "Text")
    assertBodyContains(webAppUrls.fullNurseryInventory(organization.id), "Link URL")
    assertIsEventListener<PlantingSeasonStartedEvent>(service)
  }

  @ParameterizedTest
  @CsvSource("false, false, 0", "true, false, 1", "false, true, 1", "true, true, 1")
  fun `rateLimitedPlantingSeasonTargetQuantitiesChangedEvent lists quantity changes including removed species`(
      nurseryOptIn: Boolean,
      plantingOptIn: Boolean,
      expectedCount: Int,
  ) {
    every { emailNotificationSettingsStore.isOptedIn(any(), any()) } answers
        {
          val categories = secondArg<Set<EmailNotificationCategory>>()
          (nurseryOptIn && EmailNotificationCategory.Nursery in categories) ||
              (plantingOptIn && EmailNotificationCategory.PlantingAndObservations in categories)
        }
    every { speciesStore.fetchScientificNames(organization.id, any()) } returns
        mapOf(species.id to species.scientificName, SpeciesId(2) to "Removed species")
    every { plantingSeasonSpeciesTargetsStore.fetchList(plantingSeason.id) } returns
        listOf(PlantingSeasonSpeciesTargetModel(25, species.id, SubstratumId(1)))

    service.on(
        RateLimitedPlantingSeasonTargetQuantitiesChangedEvent(
            changes =
                listOf(
                    RateLimitedPlantingSeasonTargetQuantitiesChangedEvent.Change(
                        newQuantity = 25,
                        oldQuantity = 12,
                        speciesId = species.id,
                        stratumName = "North",
                        substratumId = SubstratumId(1),
                        substratumName = "North-1",
                    ),
                    RateLimitedPlantingSeasonTargetQuantitiesChangedEvent.Change(
                        newQuantity = 40,
                        oldQuantity = 30,
                        speciesId = SpeciesId(2),
                        stratumName = "South",
                        substratumId = SubstratumId(2),
                        substratumName = "South-1",
                    ),
                ),
            organizationId = organization.id,
            plantingSeasonId = plantingSeason.id,
            plantingSiteId = plantingSite.id,
        )
    )

    for (recipient in organizationRecipients) {
      assertEquals(expectedCount, sentMessages[recipient]?.size ?: 0, "Email count for $recipient")
    }
    if (expectedCount == 0) {
      assertNoMessageSent()
      return
    }

    assertSubjectContains(
        "Species target quantities were changed in ${plantingSeason.name} for ${plantingSite.name}"
    )
    assertBodyContains("Species were updated in ${plantingSeason.name} for ${plantingSite.name}")
    assertBodyContains(species.scientificName, "Species name")
    assertBodyContains("North-1", "Substratum name")
    assertBodyContains(">12<", "Old quantity")
    assertBodyContains(">25<", "New quantity")
    assertBodyContains("South-1", "Substratum of species no longer in season")
    assertBodyContains("Removed species", "Removed species name")
    assertBodyContains(">0<", "Removed target quantity")
    assertBodyContains(
        webAppUrls.fullPlantingSeason(organization.id, plantingSeason.id),
        "Link URL",
    )
    assertRecipientsEqual(organizationRecipients)
    assertIsEventListener<RateLimitedPlantingSeasonTargetQuantitiesChangedEvent>(service)
  }

  @Test
  fun `rateLimitedPlantingSeasonTargetQuantitiesChangedEvent uses current target quantities`() {
    every { plantingSeasonSpeciesTargetsStore.fetchList(plantingSeason.id) } returns
        listOf(
            PlantingSeasonSpeciesTargetModel(31, species.id, SubstratumId(1)),
            PlantingSeasonSpeciesTargetModel(5, species.id, SubstratumId(3)),
        )

    service.on(
        RateLimitedPlantingSeasonTargetQuantitiesChangedEvent(
            changes =
                listOf(
                    RateLimitedPlantingSeasonTargetQuantitiesChangedEvent.Change(
                        newQuantity = 25,
                        oldQuantity = 12,
                        speciesId = species.id,
                        stratumName = "North",
                        substratumId = SubstratumId(1),
                        substratumName = "North-1",
                    ),
                    RateLimitedPlantingSeasonTargetQuantitiesChangedEvent.Change(
                        newQuantity = 20,
                        oldQuantity = 17,
                        speciesId = species.id,
                        stratumName = "North",
                        substratumId = SubstratumId(2),
                        substratumName = "North-2",
                    ),
                    RateLimitedPlantingSeasonTargetQuantitiesChangedEvent.Change(
                        newQuantity = 8,
                        oldQuantity = 5,
                        speciesId = species.id,
                        stratumName = "North",
                        substratumId = SubstratumId(3),
                        substratumName = "North-3",
                    ),
                ),
            organizationId = organization.id,
            plantingSeasonId = plantingSeason.id,
            plantingSiteId = plantingSite.id,
        )
    )

    assertBodyContains(">31<", "Current quantity of changed target")
    assertBodyNotContains(">25<", "Stale quantity of changed target")
    assertBodyContains("North-2", "Substratum of deleted target")
    assertBodyNotContains(">20<", "Stale quantity of deleted target")
    assertBodyNotContains("North-3", "Substratum of target whose quantity was changed back")
  }

  @Test
  fun `rateLimitedPlantingSeasonTargetQuantitiesChangedEvent sends removal email if no species remain in season`() {
    every { plantingSeasonSpeciesTargetsStore.fetchList(plantingSeason.id) } returns emptyList()

    service.on(
        RateLimitedPlantingSeasonTargetQuantitiesChangedEvent(
            changes =
                listOf(
                    RateLimitedPlantingSeasonTargetQuantitiesChangedEvent.Change(
                        newQuantity = 25,
                        oldQuantity = 12,
                        speciesId = species.id,
                        stratumName = "North",
                        substratumId = SubstratumId(1),
                        substratumName = "North-1",
                    )
                ),
            organizationId = organization.id,
            plantingSeasonId = plantingSeason.id,
            plantingSiteId = plantingSite.id,
        )
    )

    assertBodyContains(species.scientificName, "Removed species")
    assertBodyContains(">12<", "Old quantity")
    assertBodyContains(">0<", "Removed target quantity")
    assertRecipientsEqual(organizationRecipients)
  }

  @ParameterizedTest
  @CsvSource("false, false, 0", "true, false, 1", "false, true, 1", "true, true, 1")
  fun `rateLimitedPlantingSeasonAllocationQuantitiesChangedEvent lists changes using current quantities including removed species`(
      nurseryOptIn: Boolean,
      plantingOptIn: Boolean,
      expectedCount: Int,
  ) {
    every { emailNotificationSettingsStore.isOptedIn(any(), any()) } answers
        {
          val categories = secondArg<Set<EmailNotificationCategory>>()
          (nurseryOptIn && EmailNotificationCategory.Nursery in categories) ||
              (plantingOptIn && EmailNotificationCategory.PlantingAndObservations in categories)
        }
    every { speciesStore.fetchScientificNames(organization.id, any()) } returns
        mapOf(
            species.id to species.scientificName,
            SpeciesId(2) to "Removed species",
            SpeciesId(3) to "Unchanged species",
        )
    every { plantingSeasonAllocatedSpeciesStore.fetchQuantities(plantingSeason.id) } returns
        mapOf(species.id to 31, SpeciesId(3) to 7)

    service.on(
        RateLimitedPlantingSeasonAllocationQuantitiesChangedEvent(
            changes =
                listOf(
                    RateLimitedPlantingSeasonAllocationQuantitiesChangedEvent.Change(
                        newQuantity = 25,
                        oldQuantity = 12,
                        speciesId = species.id,
                    ),
                    RateLimitedPlantingSeasonAllocationQuantitiesChangedEvent.Change(
                        newQuantity = 40,
                        oldQuantity = 30,
                        speciesId = SpeciesId(2),
                    ),
                    RateLimitedPlantingSeasonAllocationQuantitiesChangedEvent.Change(
                        newQuantity = 9,
                        oldQuantity = 7,
                        speciesId = SpeciesId(3),
                    ),
                ),
            organizationId = organization.id,
            plantingSeasonId = plantingSeason.id,
            plantingSiteId = plantingSite.id,
        )
    )

    for (recipient in organizationRecipients) {
      assertEquals(expectedCount, sentMessages[recipient]?.size ?: 0, "Email count for $recipient")
    }
    if (expectedCount == 0) {
      assertNoMessageSent()
      return
    }

    assertSubjectContains(
        "Species allocated to ${plantingSeason.name} for ${plantingSite.name} changed"
    )
    assertBodyContains(
        "Species allocated to ${plantingSeason.name} for ${plantingSite.name} were changed."
    )
    assertBodyContains(species.scientificName, "Species name")
    assertBodyContains(">12<", "Old quantity")
    assertBodyContains(">31<", "Current quantity")
    assertBodyNotContains(">25<", "Stale quantity")
    assertBodyContains("Removed species", "Removed species name")
    assertBodyContains(">0<", "Removed allocation quantity")
    assertBodyNotContains("Unchanged species", "Species whose quantity was changed back")
    assertBodyContains(
        webAppUrls.fullPlantingSeason(organization.id, plantingSeason.id),
        "Link URL",
    )
    assertRecipientsEqual(organizationRecipients)
    assertIsEventListener<RateLimitedPlantingSeasonAllocationQuantitiesChangedEvent>(service)
  }

  @Test
  fun `rateLimitedPlantingDateRequestSubmittedEvent does not send email if planting date was deleted`() {
    val scheduledPlantingDateId = ScheduledPlantingDateId(1)
    every {
      plantingSeasonScheduledDatesStore.fetch(plantingSeason.id, scheduledPlantingDateId)
    } throws PlantingSeasonScheduledDateNotFoundException(scheduledPlantingDateId)

    service.on(
        RateLimitedPlantingDateRequestSubmittedEvent(
            organizationId = organization.id,
            plantingSeasonId = plantingSeason.id,
            scheduledPlantingDateId = scheduledPlantingDateId,
        )
    )

    assertNoMessageSent()
  }

  @ParameterizedTest
  @CsvSource("false, false, 0", "true, false, 1", "false, true, 1", "true, true, 1")
  fun `rateLimitedPlantingDateRequestSubmittedEvent links to withdrawal requests`(
      nurseryOptIn: Boolean,
      plantingOptIn: Boolean,
      expectedCount: Int,
  ) {
    every { emailNotificationSettingsStore.isOptedIn(any(), any()) } answers
        {
          val categories = secondArg<Set<EmailNotificationCategory>>()
          (nurseryOptIn && EmailNotificationCategory.Nursery in categories) ||
              (plantingOptIn && EmailNotificationCategory.PlantingAndObservations in categories)
        }
    val date = LocalDate.of(2026, 4, 15)
    val scheduledPlantingDateId = ScheduledPlantingDateId(1)
    every {
      plantingSeasonScheduledDatesStore.fetch(plantingSeason.id, scheduledPlantingDateId)
    } returns
        ExistingPlantingSeasonScheduledDateModel(
            date = date,
            plantingSeasonId = plantingSeason.id,
            scheduledPlantingDateId = scheduledPlantingDateId,
        )

    service.on(
        RateLimitedPlantingDateRequestSubmittedEvent(
            organizationId = organization.id,
            plantingSeasonId = plantingSeason.id,
            scheduledPlantingDateId = scheduledPlantingDateId,
        )
    )

    for (recipient in organizationRecipients) {
      assertEquals(expectedCount, sentMessages[recipient]?.size ?: 0, "Email count for $recipient")
    }
    if (expectedCount == 0) {
      assertNoMessageSent()
      return
    }

    assertSubjectContains("Withdrawal request was submitted for $date for ${plantingSeason.name}")
    assertBodyContains(
        "A Seedling Withdrawal request was submitted for $date for ${plantingSeason.name}."
    )
    assertBodyContains("/nursery/withdrawals?organizationId=${organization.id}", "Link URL")
    assertBodyContains("tab=requests", "Link URL tab")
    assertRecipientsEqual(organizationRecipients)
    assertIsEventListener<RateLimitedPlantingDateRequestSubmittedEvent>(service)
  }

  @Test
  fun `plantingSeasonNotScheduled first email`() {
    val event = PlantingSeasonNotScheduledNotificationEvent(plantingSite.id, 1)
    service.on(event)

    assertSubjectContains("planting")
    assertBodyContains("My Site", "Text")
    assertBodyContains("planting season", "Text")
    assertBodyContains("schedule", "Text")
    assertBodyContains(webAppUrls.fullPlantingSite(organization.id, plantingSite.id), "Link URL")
    assertIsEventListener<PlantingSeasonNotScheduledNotificationEvent>(service)
  }

  @Test
  fun `plantingSeasonNotScheduled second email`() {
    val event = PlantingSeasonNotScheduledNotificationEvent(plantingSite.id, 2)
    service.on(event)

    assertSubjectContains("Reminder")
    assertSubjectContains("planting")
    assertBodyContains("My Site", "Text")
    assertBodyContains("planting season", "Text")
    assertBodyContains("schedule", "Text")
    assertBodyContains(webAppUrls.fullPlantingSite(organization.id, plantingSite.id), "Link URL")
    assertIsEventListener<PlantingSeasonNotScheduledNotificationEvent>(service)
  }

  @Test
  fun `PlantingSeasonNotScheduledSupport with Terraformation contact`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)

    val event = PlantingSeasonNotScheduledSupportNotificationEvent(plantingSite.id, 1)

    service.on(event)

    assertSubjectContains("Test Organization")
    assertSubjectContains("My Site")
    assertSubjectContains("not scheduled")
    assertBodyContains("My Site")
    assertBodyContains("missing a planting season")
    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))
    assertIsEventListener<PlantingSeasonNotScheduledSupportNotificationEvent>(service)
  }

  @Test
  fun `PlantingSeasonNotScheduledSupport without Terraformation contact`() {
    every { userStore.getTerraformationContactUsers(any()) } returns emptyList()

    val event = PlantingSeasonNotScheduledSupportNotificationEvent(plantingSite.id, 1)

    service.on(event)

    assertMissingContactEvent(
        "has not scheduled a planting season for planting site",
        "missing a planting season",
    )
    assertIsEventListener<PlantingSeasonNotScheduledSupportNotificationEvent>(service)
  }

  @Test
  fun `PlantingSeasonNotScheduledSupport without Terraformation contact non-accelerator org`() {
    val event = PlantingSeasonNotScheduledSupportNotificationEvent(plantingSite.id, 1)

    every { plantingSiteStore.fetchSiteById(plantingSite.id, any()) } returns
        plantingSite.copy(organizationId = nonAcceleratorOrganization.id)

    service.on(event)

    assertNoMessageSent()
    assertIsEventListener<PlantingSeasonNotScheduledSupportNotificationEvent>(service)
  }

  @Test
  fun `participantProjectSpeciesAddedToProject without Terraformation contact`() {
    val event =
        ParticipantProjectSpeciesAddedToProjectNotificationDueEvent(
            DeliverableId(1),
            project.id,
            species.id,
        )

    service.on(event)

    val dealName = projectAcceleratorDetails.dealName!!
    val message = sentMessageWithSubject("added to")
    assertSubjectContains(dealName, message = message)
    assertBodyContains(dealName, message = message)
    assertBodyContains(species.scientificName, message = message)
    assertBodyContains("submitted for use", message = message)

    assertRecipientsEqual(setOf(acceleratorUser.email))
  }

  @Test
  fun `participantProjectSpeciesAddedToProject with Terraformation contact`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)

    val event =
        ParticipantProjectSpeciesAddedToProjectNotificationDueEvent(
            DeliverableId(1),
            project.id,
            species.id,
        )

    service.on(event)

    val dealName = projectAcceleratorDetails.dealName!!
    val message = sentMessageWithSubject("added to")
    assertSubjectContains(dealName, message = message)
    assertBodyContains(dealName, message = message)
    assertBodyContains(species.scientificName, message = message)
    assertBodyContains("submitted for use", message = message)

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2, acceleratorUser.email))
  }

  @Test
  fun `participantProjectSpeciesEditedToProject without Terraformation contact`() {
    val event =
        ParticipantProjectSpeciesApprovedSpeciesEditedNotificationDueEvent(
            DeliverableId(1),
            project.id,
            species.id,
        )

    service.on(event)

    val dealName = projectAcceleratorDetails.dealName!!
    val message = sentMessageWithSubject("has been edited")
    assertSubjectContains(dealName, message = message)
    assertBodyContains(dealName, message = message)
    assertBodyContains(species.scientificName, message = message)
    assertBodyContains("has been edited", message = message)

    assertRecipientsEqual(setOf(acceleratorUser.email))
  }

  @Test
  fun `participantProjectSpeciesEditedToProject with Terraformation contact`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)

    val event =
        ParticipantProjectSpeciesApprovedSpeciesEditedNotificationDueEvent(
            DeliverableId(1),
            project.id,
            species.id,
        )

    service.on(event)

    val dealName = projectAcceleratorDetails.dealName!!
    val message = sentMessageWithSubject("has been edited")
    assertSubjectContains(dealName, message = message)
    assertBodyContains(dealName, message = message)
    assertBodyContains(species.scientificName, message = message)
    assertBodyContains("has been edited", message = message)

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2, acceleratorUser.email))
  }

  @Test
  fun `rateLimitedAcceleratorReportSubmittedEvent should notify global role users and TFContact`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)
    every { userStore.fetchWithGlobalRoles() } returns listOf(acceleratorUser, tfContactUser1)
    val event = RateLimitedAcceleratorReportSubmittedEvent(acceleratorReportId)
    service.on(event)
    val message = sentMessageWithSubject("2025 Q1 Report Submitted for")
    assertSubjectContains(report.prefix, message = message)
    assertBodyContains(report.prefix, message = message)
    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2, acceleratorUser.email))
  }

  @Test
  fun `partner indicator added email respects accelerator notification opt out`() {
    val optedOutId = UserId(1234)
    val optedOut = userForEmail("opted-out@example.com", optedOutId)
    every { tfContactUser1.canReadProjectIndicators(project.id) } returns true
    every { optedOut.canReadProjectIndicators(project.id) } returns true
    every { projectStore.fetchInternalUsers(project.id) } returns
        listOf(
            ProjectInternalUsersRow(project.id, tfContactUserId1, ProjectInternalRole.ProjectLead),
            ProjectInternalUsersRow(project.id, optedOutId, ProjectInternalRole.RestorationLead),
        )
    every { userStore.fetchManyById(setOf(tfContactUserId1, optedOutId)) } returns
        listOf(tfContactUser1, optedOut)
    every {
      emailNotificationSettingsStore.isOptedIn(
          optedOutId,
          setOf(EmailNotificationCategory.Accelerator),
      )
    } returns false

    service.on(
        PartnerProjectIndicatorAddedEvent("Avery", "Seedlings Planted", project.id, UserId(1235))
    )

    assertRecipientsEqual(setOf(tfContactEmail1))
    val message = sentMessageFor(tfContactEmail1)
    assertSubjectContains("New indicator added for ${project.name}", message = message)
    assertBodyContains("Avery added Seedlings Planted.", message = message)
    assertBodyContains(
        "https://test.terraware.io/accelerator/projects/${project.id.value}/reports/indicators",
        "Console Indicators link",
        message = message,
    )
  }

  @Test
  fun `partner indicator edit email lists short changes and hides multiline content`() {
    every { tfContactUser1.canReadProjectIndicators(project.id) } returns true
    every { projectStore.fetchInternalUsers(project.id) } returns
        listOf(
            ProjectInternalUsersRow(project.id, tfContactUserId1, ProjectInternalRole.ProjectLead)
        )
    every { userStore.fetchManyById(setOf(tfContactUserId1)) } returns listOf(tfContactUser1)
    service.on(
        PartnerProjectIndicatorUpdatedEvent(
            "Avery",
            listOf(
                ReportingChange(ReportingField.Active, true, false),
                ReportingChange(ReportingField.Decimal, 0, 2),
                ReportingChange(ReportingField.Notes),
            ),
            "Seedlings Planted",
            project.id,
            UserId(1235),
        )
    )

    val message = sentMessageFor(tfContactEmail1)
    assertSubjectContains("Indicator updated for ${project.name}", message = message)
    assertBodyContains("Avery updated Seedlings Planted.", message = message)
    assertBodyContains("Active: Yes → No", message = message)
    assertBodyContains("Decimal Places: 0 → 2", message = message)
    assertBodyContains("Notes updated", message = message)
  }

  @Test
  fun `partner report settings email includes changes and respects opt out`() {
    val optedOutId = UserId(1234)
    val optedOut = userForEmail("opted-out@example.com", optedOutId)
    every { tfContactUser1.canReadProjectReportConfigs(project.id) } returns true
    every { optedOut.canReadProjectReportConfigs(project.id) } returns true
    every { projectStore.fetchInternalUsers(project.id) } returns
        listOf(
            ProjectInternalUsersRow(project.id, tfContactUserId1, ProjectInternalRole.ProjectLead),
            ProjectInternalUsersRow(project.id, optedOutId, ProjectInternalRole.RestorationLead),
        )
    every { userStore.fetchManyById(setOf(tfContactUserId1, optedOutId)) } returns
        listOf(tfContactUser1, optedOut)
    every {
      emailNotificationSettingsStore.isOptedIn(
          optedOutId,
          setOf(EmailNotificationCategory.Accelerator),
      )
    } returns false

    service.on(
        PartnerReportSettingsUpdatedEvent(
            "Avery",
            listOf(
                ReportingChange(ReportingField.LogframeUrl, null, "https://example.com/logframe")
            ),
            project.id,
            UserId(1235),
        )
    )

    assertRecipientsEqual(setOf(tfContactEmail1))
    val message = sentMessageFor(tfContactEmail1)
    assertSubjectContains("Report Settings updated for ${project.name}", message = message)
    assertBodyContains("Avery updated their report settings.", message = message)
    assertBodyContains("→ https://example.com/logframe", message = message)
    assertBodyContains(
        "https://test.terraware.io/accelerator/projects/${project.id.value}/reports/indicators",
        "Console Indicators link",
        message = message,
    )
  }

  @Test
  fun `acceleratorReportUpcomingEvent should notify organization admin and owners`() {
    val admins = listOf("admin1@x.com", "admin2@x.com", "gibberish@x.com")
    every {
      userStore.fetchByOrganizationId(organization.id, true, setOf(Role.Owner, Role.Admin))
    } returns admins.map { userForEmail(it) }

    service.on(AcceleratorReportUpcomingEvent(acceleratorReportId))

    val englishMessage = sentMessageFor("admin1@x.com")
    val gibberishMessage = sentMessageFor("gibberish@x.com")

    assertSubjectContains(report.prefix, message = englishMessage)
    assertBodyContains("Report", "English text", message = englishMessage)
    assertBodyContains("Report".toGibberish(), "Gibberish text", message = gibberishMessage)
    assertRecipientsEqual(admins.toSet())
  }

  @Test
  fun `acceleratorReportPublishedEvent should notify funders`() {
    every { emailNotificationSettingsStore.isOptedIn(funderUser.userId, any()) } returns
        false andThen
        true

    service.on(AcceleratorReportPublishedEvent(acceleratorReportId))
    assertNoMessageSent()

    service.on(AcceleratorReportPublishedEvent(acceleratorReportId))

    val message = sentMessageFor("funder@terraformation.com")

    assertSubjectContains("New Report Available for ${report.projectDealName}", message = message)
    assertBodyContains("${report.prefix} report is now available in Terraware.", message = message)
    assertRecipientsEqual(setOf(funderEmail))
  }

  @Test
  fun `activityCreatedEvent should notify project lead`() {
    every { projectStore.fetchInternalUsers(project.id, ProjectInternalRole.ProjectLead) } returns
        listOf(
            ProjectInternalUsersRow(
                project.id,
                tfContactUser1.userId,
                ProjectInternalRole.ProjectLead,
            )
        )
    every { userStore.fetchManyById(listOf(tfContactUserId1)) } returns listOf(tfContactUser1)

    val event = ActivityCreatedEvent(activity.id)

    service.on(event)

    val message = sentMessageWithSubject("New activity logged")
    assertSubjectContains(projectAcceleratorDetails.dealName!!, message = message)
    assertBodyContains("activity created", message = message)
    assertBodyContains("Seed Collection", message = message)
    assertBodyContains("2025-01-02", message = message)
    assertBodyContains(
        webAppUrls.fullAcceleratorConsoleActivity(activity.id).toString(),
        message = message,
    )

    assertRecipientsEqual(setOf(tfContactEmail1))
  }

  @Test
  fun `rateLimitedT0DataAssignedEvent should notify org TF contacts`() {
    service.on(
        RateLimitedT0DataAssignedEvent(
            organizationId = organization.id,
            plantingSiteId = plantingSite.id,
            monitoringPlots =
                listOf(
                    PlotT0DensityChangedEventModel(
                        monitoringPlot.id,
                        monitoringPlotNumber = monitoringPlot.plotNumber,
                        speciesDensityChanges =
                            listOf(
                                SpeciesDensityChangedEventModel(
                                    species.id,
                                    speciesScientificName = species.scientificName,
                                    previousDensity = BigDecimal.valueOf(10.123),
                                    newDensity = BigDecimal.valueOf(20.456),
                                )
                            ),
                    )
                ),
            strata =
                listOf(
                    StratumT0DensityChangedEventModel(
                        stratum.id,
                        stratumName = "This Stratum",
                        speciesDensityChanges =
                            listOf(
                                SpeciesDensityChangedEventModel(
                                    species.id,
                                    speciesScientificName = "OtherSpecies",
                                    previousDensity = BigDecimal.valueOf(100.5),
                                    newDensity = BigDecimal.valueOf(200.6),
                                )
                            ),
                    )
                ),
        )
    )

    val message = sentMessageWithSubject("Survival Rate settings")
    assertSubjectContains(organization.name, message = message)
    assertSubjectContains(plantingSite.name, message = message)
    assertBodyContains(plantingSite.name, message = message)
    assertBodyContains("Plot ${monitoringPlot.plotNumber}:", message = message)
    assertBodyContains(species.scientificName, message = message)
    assertBodyContains("10.123", message = message)
    assertBodyContains("20.456", message = message)
    assertBodyContains("This Stratum:", message = message)
    assertBodyContains("OtherSpecies", message = message)
    assertBodyContains("100.5", message = message)
    assertBodyContains("200.6", message = message)
    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))
  }

  @Test
  fun `rateLimitedMonitoringSpeciesTotalsEditedEvent should notify org TF contacts`() {
    service.on(
        RateLimitedMonitoringSpeciesTotalsEditedEvent(
            organizationId = organization.id,
            plantingSiteId = plantingSite.id,
            changes =
                listOf(
                    RateLimitedMonitoringSpeciesTotalsEditedEvent.PlotChange(
                        certainty = RecordedSpeciesCertainty.Known,
                        changedFrom = 1,
                        changedTo = 2,
                        monitoringPlotId = monitoringPlot.id,
                        observationId = observation.id,
                        speciesId = species.id,
                        speciesName = null,
                        plantStatus = RecordedPlantStatus.Dead,
                    ),
                    RateLimitedMonitoringSpeciesTotalsEditedEvent.PlotChange(
                        certainty = RecordedSpeciesCertainty.Other,
                        changedFrom = 3,
                        changedTo = 4,
                        monitoringPlotId = monitoringPlot.id,
                        observationId = observation.id,
                        speciesId = null,
                        speciesName = "Other species",
                        plantStatus = RecordedPlantStatus.Existing,
                    ),
                    RateLimitedMonitoringSpeciesTotalsEditedEvent.PlotChange(
                        certainty = RecordedSpeciesCertainty.Unknown,
                        changedFrom = 5,
                        changedTo = 6,
                        monitoringPlotId = monitoringPlot.id,
                        observationId = observation.id,
                        speciesId = null,
                        speciesName = null,
                        plantStatus = RecordedPlantStatus.Live,
                    ),
                ),
        )
    )

    val message = sentMessageWithSubject("has made updates to the plant counts")
    assertSubjectContains(organization.name, message = message)
    assertSubjectContains(plantingSite.name, message = message)
    assertBodyContains(plantingSite.name, message = message)
    assertBodyContains("${monitoringPlot.plotNumber}", message = message)
    assertBodyContains(species.scientificName, message = message)
    assertBodyContains("Other species", message = message)
    assertBodyContains("Unknown", message = message)
    assertBodyContains(">1<", message = message)
    assertBodyContains(">2<", message = message)
    assertBodyContains("2026-01-06", message = message)
    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))
  }

  @Test
  fun `rateLimitedT0DataAssignedEvent sends correctly if only temp setting change`() {
    service.on(
        RateLimitedT0DataAssignedEvent(
            organizationId = organization.id,
            plantingSiteId = plantingSite.id,
            monitoringPlots = emptyList(),
            strata = emptyList(),
            previousSiteTempSetting = false,
            newSiteTempSetting = true,
        )
    )

    val message = sentMessageWithSubject("Survival Rate settings")
    assertSubjectContains(organization.name, message = message)
    assertSubjectContains(plantingSite.name, message = message)
    assertBodyContains(plantingSite.name, message = message)
    assertBodyContains("Survival Rate Calculations Include Temporary Plot Data:", message = message)
    assertBodyContains("Disabled", message = message)
    assertBodyContains("Enabled", message = message)
    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))
  }

  @Test
  fun `rateLimitedT0DataAssignedEvent doesn't send if no species changes in plots or strata`() {
    service.on(
        RateLimitedT0DataAssignedEvent(
            organizationId = organization.id,
            plantingSiteId = plantingSite.id,
            monitoringPlots =
                listOf(
                    PlotT0DensityChangedEventModel(
                        monitoringPlot.id,
                        monitoringPlotNumber = monitoringPlot.plotNumber,
                        speciesDensityChanges = emptyList(),
                    ),
                    PlotT0DensityChangedEventModel(
                        MonitoringPlotId(2),
                        monitoringPlotNumber = 2L,
                        speciesDensityChanges = emptyList(),
                    ),
                ),
            strata =
                listOf(
                    StratumT0DensityChangedEventModel(
                        stratum.id,
                        stratumName = stratum.name,
                        speciesDensityChanges = emptyList(),
                    ),
                    StratumT0DensityChangedEventModel(
                        StratumId(2),
                        stratumName = "S2",
                        speciesDensityChanges = emptyList(),
                    ),
                ),
        )
    )

    assertNoMessageSent()
  }

  @Test
  fun `rateLimitedT0DataAssignedEvent doesn't send if no species changes in strata`() {
    service.on(
        RateLimitedT0DataAssignedEvent(
            organizationId = organization.id,
            plantingSiteId = plantingSite.id,
            monitoringPlots = emptyList(),
            strata =
                listOf(
                    StratumT0DensityChangedEventModel(
                        stratum.id,
                        stratumName = stratum.name,
                        speciesDensityChanges = emptyList(),
                    ),
                    StratumT0DensityChangedEventModel(
                        StratumId(2),
                        stratumName = "S2",
                        speciesDensityChanges = emptyList(),
                    ),
                ),
        )
    )

    assertNoMessageSent()
  }

  @Test
  fun `rateLimitedT0DataAssignedEvent doesn't send if no plots or strata`() {
    service.on(
        RateLimitedT0DataAssignedEvent(
            organizationId = organization.id,
            plantingSiteId = plantingSite.id,
            monitoringPlots = emptyList(),
            strata = emptyList(),
        )
    )

    assertNoMessageSent()
  }

  @Test
  fun `applicationSubmittedEvent should notify global role users and TFContact`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)
    every { userStore.fetchWithGlobalRoles() } returns listOf(acceleratorUser, tfContactUser1)
    val event = ApplicationSubmittedEvent(applicationId)
    service.on(event)
    val message = sentMessageWithSubject("Application submitted for")
    assertSubjectContains(organization.name, message = message)
    assertBodyContains(organization.name, message = message)
    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2, acceleratorUser.email))
  }

  @Test
  fun `deliverableReadyForReview with Terraformation contact`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)

    val event = DeliverableReadyForReviewEvent(deliverable.deliverableId, project.id)

    service.on(event)

    val dealName = projectAcceleratorDetails.dealName!!
    val message = sentMessageWithSubject("is ready for review")
    assertSubjectContains(dealName, message = message)
    assertBodyContains(dealName, message = message)

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2, acceleratorUser.email))
  }

  @Test
  fun `deliverableReadyForReview does not over-notify Terraformation contact that has a global role`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)
    every { userStore.fetchWithGlobalRoles() } returns
        listOf(acceleratorUser, tfContactUser1, tfContactUser2)

    val event = DeliverableReadyForReviewEvent(deliverable.deliverableId, project.id)

    service.on(event)

    val dealName = projectAcceleratorDetails.dealName!!
    val message = sentMessageWithSubject("is ready for review")
    assertSubjectContains(dealName, message = message)
    assertBodyContains(dealName, message = message)

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2, acceleratorUser.email))

    // check that we haven't over-notified the TF contacts
    verify(exactly = 1) { emailService.sendUserNotification(tfContactUser1, any(), any()) }
    verify(exactly = 1) { emailService.sendUserNotification(tfContactUser2, any(), any()) }
  }

  @Test
  fun `deliverableReadyForReview without Terraformation contact`() {
    val event = DeliverableReadyForReviewEvent(deliverable.deliverableId, project.id)

    service.on(event)

    val dealName = projectAcceleratorDetails.dealName!!
    val message = sentMessageWithSubject("is ready for review")
    assertSubjectContains(dealName, message = message)
    assertBodyContains(dealName, message = message)

    assertRecipientsEqual(setOf(acceleratorUser.email))
  }

  @Test
  fun deliverableStatusUpdated() {
    val event =
        DeliverableStatusUpdatedEvent(
            DeliverableId(1),
            project.id,
            SubmissionStatus.NotSubmitted,
            SubmissionStatus.NotNeeded,
            SubmissionId(1),
        )

    service.on(event)

    assertSubjectContains("Deliverable's status was updated")
    assertBodyContains("A submitted deliverable was reviewed and its status was updated")

    assertRecipientsEqual(organizationRecipients)
  }

  @Test
  fun `deliverableStatusUpdated should not notify about internal-only statuses`() {
    val event =
        DeliverableStatusUpdatedEvent(
            DeliverableId(1),
            project.id,
            SubmissionStatus.InReview,
            SubmissionStatus.NeedsTranslation,
            SubmissionId(1),
        )

    service.on(event)

    assertRecipientsEqual(emptySet())
  }

  @Test
  fun `completedSectionVariableUpdated should notify section owner`() {
    every { variableOwnerStore.fetchOwner(any(), any()) } returns sectionOwnerUserId

    val event =
        CompletedSectionVariableUpdatedEvent(
            document.id,
            project.id,
            VariableId(-1),
            sectionVariable.id,
        )

    service.on(event)

    assertSubjectContains("Variable edited")
    assertBodyContains("A variable has been")
    assertBodyContains(projectAcceleratorDetails.dealName!!)

    assertRecipientsEqual(setOf(sectionOwnerEmail))

    assertIsEventListener<CompletedSectionVariableUpdatedEvent>(service)
  }

  @Test
  fun `completedSectionVariableUpdated should not notify if section has no owner`() {
    every { variableOwnerStore.fetchOwner(any(), any()) } returns null

    val event =
        CompletedSectionVariableUpdatedEvent(
            DocumentId(1),
            project.id,
            VariableId(2),
            VariableId(3),
        )

    service.on(event)

    assertRecipientsEqual(emptySet())
  }

  @Test
  fun `plantingSiteMapEdited with Terraformation Contact`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)
    every { userStore.fetchWithGlobalRoles() } returns listOf(acceleratorUser, tfContactUser1)

    val siteName = "Test Site"
    val existingModel = PlantingSiteBuilder.existingSite {
      name = siteName
      organizationId = organization.id
    }

    val event =
        PlantingSiteMapEditedEvent(
            existingModel,
            PlantingSiteEdit(
                areaHaDifference = BigDecimal("-13.2"),
                desiredModel = PlantingSiteBuilder.newSite { name = siteName },
                existingModel = existingModel,
                stratumEdits = emptyList(),
            ),
            ReplacementResult(emptySet(), emptySet()),
        )

    service.on(event)

    val message = sentMessageWithSubject("has had a change to planting site")
    assertSubjectContains(organization.name, message = message)
    assertSubjectContains(siteName, message = message)
    assertBodyContains("Area removed from site: 13.2 hectares", message = message)

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))

    assertIsEventListener<PlantingSiteMapEditedEvent>(service)
  }

  @Test
  fun `plantingSiteMapEdited without Terraformation Contact`() {
    every { userStore.getTerraformationContactUsers(any()) } returns emptyList()
    every { userStore.fetchWithGlobalRoles() } returns listOf(acceleratorUser)

    val siteName = "Test Site"
    val existingModel = PlantingSiteBuilder.existingSite {
      name = siteName
      organizationId = organization.id
    }

    val event =
        PlantingSiteMapEditedEvent(
            existingModel,
            PlantingSiteEdit(
                areaHaDifference = BigDecimal("0.0"),
                desiredModel = PlantingSiteBuilder.newSite { name = siteName },
                existingModel = existingModel,
                stratumEdits = emptyList(),
            ),
            ReplacementResult(emptySet(), emptySet()),
        )

    service.on(event)

    assertMissingContactEvent(
        "has had a change to planting site",
        "there was no resulting change to the total area",
    )
    assertIsEventListener<PlantingSiteMapEditedEvent>(service)
  }

  @Test
  fun `plantingSiteMapEdited without Terraformation Contact for non-accelerator org`() {
    every { userStore.fetchWithGlobalRoles() } returns listOf(acceleratorUser)

    val siteName = "Test Site"
    val existingModel = PlantingSiteBuilder.existingSite {
      name = siteName
      organizationId = organization.id
    }

    every { organizationStore.fetchOneById(organization.id) } returns nonAcceleratorOrganization
    val event =
        PlantingSiteMapEditedEvent(
            existingModel,
            PlantingSiteEdit(
                areaHaDifference = BigDecimal("13.2"),
                desiredModel = PlantingSiteBuilder.newSite { name = siteName },
                existingModel = existingModel,
                stratumEdits = emptyList(),
            ),
            ReplacementResult(emptySet(), emptySet()),
        )

    service.on(event)

    assertNoMessageSent()

    assertIsEventListener<PlantingSiteMapEditedEvent>(service)
  }

  @Test
  fun `stratumDensityUpdated with TF contacts`() {
    every { userStore.getTerraformationContactUsers(any()) } returns
        listOf(tfContactUser1, tfContactUser2)
    every { userStore.fetchWithGlobalRoles() } returns listOf(acceleratorUser, tfContactUser1)
    every { parentFetcher.isProjectInAccelerator(plantingSite.projectId) } returns true

    service.on(
        StratumDensityUpdatedEvent(
            densityChanges =
                listOf(
                    DensityChangedEventModel(
                        densityType = DensityChangedEventModel.DensityType.Initial,
                        newDensity = BigDecimal("1750"),
                        previousDensity = BigDecimal("1500"),
                        stratumId = stratum.id,
                        stratumName = stratum.name,
                    ),
                    DensityChangedEventModel(
                        densityType = DensityChangedEventModel.DensityType.Target,
                        newDensity = BigDecimal("1200"),
                        previousDensity = null,
                        stratumId = stratum.id,
                        stratumName = stratum.name,
                    ),
                ),
            plantingSiteId = plantingSite.id,
        )
    )

    val message = sentMessageWithSubject("has made updates to Plant Density settings")
    assertSubjectContains(organization.name, message = message)
    assertSubjectContains(plantingSite.name, message = message)
    assertBodyContains(plantingSite.name, message = message)
    assertBodyContains(stratum.name, message = message)
    assertBodyContains("Initial Planting Density", message = message)
    assertBodyContains("1,500", message = message)
    assertBodyContains("1,750", message = message)
    assertBodyContains("Target Plant Density", message = message)
    assertBodyContains("Not set", message = message)
    assertBodyContains("1,200", message = message)

    assertRecipientsEqual(setOf(tfContactEmail1, tfContactEmail2))

    assertIsEventListener<StratumDensityUpdatedEvent>(service)
  }

  @Test
  fun `stratumDensityUpdated does not notify anyone for non-accelerator project`() {
    every { parentFetcher.isProjectInAccelerator(plantingSite.projectId) } returns false

    service.on(
        StratumDensityUpdatedEvent(
            densityChanges =
                listOf(
                    DensityChangedEventModel(
                        densityType = DensityChangedEventModel.DensityType.Initial,
                        newDensity = BigDecimal("1750"),
                        previousDensity = BigDecimal("1500"),
                        stratumId = stratum.id,
                        stratumName = stratum.name,
                    ),
                ),
            plantingSiteId = plantingSite.id,
        )
    )

    assertNoMessageSent()
  }

  @Test
  fun `accession daily task emails accumulate until processing is finished`() {
    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns
        listOf(userForEmail("1@test.com"))
    service.on(AccessionDryingEndEvent(accessionNumber, accessionId))
    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns
        listOf(userForEmail("2@test.com"))
    service.on(AccessionDryingEndEvent(accessionNumber, accessionId))

    assertNoMessageSent()

    service.on(NotificationJobSucceededEvent())

    assertSetEquals(setOf("1@test.com", "2@test.com"), sentMessages.keys, "Recipients")
  }

  @Test
  fun `accession daily task emails are discarded if processing fails`() {
    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns
        listOf(userForEmail("1@test.com"))
    service.on(AccessionDryingEndEvent(accessionNumber, accessionId))
    service.on(NotificationJobFinishedEvent())

    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns
        listOf(userForEmail("2@test.com"))
    service.on(AccessionDryingEndEvent(accessionNumber, accessionId))
    service.on(NotificationJobSucceededEvent())

    assertSetEquals(setOf("2@test.com"), sentMessages.keys, "Recipients")
  }

  @Test
  fun `accession messages are rendered using recipient locale`() {
    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns
        listOf(
            userForEmail("english@test.com"),
            userForEmail("gibberish@test.com"),
        )
    service.on(AccessionDryingEndEvent(accessionNumber, accessionId))
    service.on(NotificationJobSucceededEvent())

    val englishMessage = sentMessageFor("english@test.com")
    val gibberishMessage = sentMessageFor("gibberish@test.com")

    assertSubjectContains("accession", englishMessage)
    assertSubjectContains("accession".toGibberish(), gibberishMessage)
    assertBodyContains("accession", "English", message = englishMessage)
    assertBodyContains("accession".toGibberish(), "Gibberish", message = gibberishMessage)
  }

  @Test
  fun `categorized emails are not sent to users who did not opt into the category`() {
    val optedOutUserId = UserId(1001)
    val optedInUser = userForEmail("optedIn@test.com", UserId(1000))
    val optedOutUser = userForEmail("optedOut@test.com", optedOutUserId)
    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns
        listOf(optedInUser, optedOutUser)
    every {
      emailNotificationSettingsStore.isOptedIn(
          optedOutUserId,
          setOf(EmailNotificationCategory.SeedBank),
      )
    } returns false

    service.on(FacilityIdleEvent(facility.id))

    assertRecipientsEqual(setOf(optedInUser.email))
  }

  @Test
  fun `batched categorized emails are not sent to users who did not opt into the category`() {
    val optedOutUserId = UserId(1001)
    val optedInUser = userForEmail("optedIn@test.com", UserId(1000))
    val optedOutUser = userForEmail("optedOut@test.com", optedOutUserId)
    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns
        listOf(optedInUser, optedOutUser)
    every {
      emailNotificationSettingsStore.isOptedIn(
          optedOutUserId,
          setOf(EmailNotificationCategory.SeedBank),
      )
    } returns false

    service.on(AccessionDryingEndEvent(accessionNumber, accessionId))
    service.on(NotificationJobSucceededEvent())

    assertRecipientsEqual(setOf(optedInUser.email))
  }

  @Test
  fun `categorized emails are sent regardless of category opt-ins if opt-in is not required`() {
    every { emailNotificationSettingsStore.isOptedIn(any(), any()) } returns false

    emailService.sendUserNotification(
        user,
        FacilityIdle(config, facility, "https://facility"),
        requireOptIn = false,
    )

    assertRecipientsEqual(setOf(user.email))
  }

  @Test
  fun `uncategorized emails are sent regardless of category opt-ins`() {
    every { emailNotificationSettingsStore.isOptedIn(any(), any()) } returns false
    every { emailNotificationSettingsStore.isOptedIn(any(), emptySet()) } returns true

    emailService.sendUserNotification(user, ObservationNotScheduled(config, "org", "site"))

    assertRecipientsEqual(setOf(user.email))
  }

  @Test
  fun `uncategorized emails are not sent to users who disabled email notifications`() {
    every { emailNotificationSettingsStore.isOptedIn(any(), emptySet()) } returns false

    emailService.sendUserNotification(user, ObservationNotScheduled(config, "org", "site"))

    assertNoMessageSent()
  }

  @Test
  fun `org notification by default fetches recipients for all roles except Terraformation Contact`() {
    val rolesWithoutTerraformationContact =
        Role.entries.filter { it != Role.TerraformationContact }.toSet()
    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns emptyList()

    emailService.sendOrganizationNotification(
        organization.id,
        ObservationNotScheduled(config, "", ""),
        true,
    )

    verify(exactly = 1) {
      userStore.fetchByOrganizationId(organization.id, true, rolesWithoutTerraformationContact)
    }
  }

  @Test
  fun `org notification fetches recipients for the input roles`() {
    val roles = setOf(Role.Admin, Role.TerraformationContact)
    every { userStore.fetchByOrganizationId(organization.id, any(), any()) } returns emptyList()

    emailService.sendOrganizationNotification(
        organization.id,
        ObservationNotScheduled(config, "", ""),
        true,
        roles,
    )

    verify(exactly = 1) { userStore.fetchByOrganizationId(organization.id, true, roles) }
  }

  @Test
  fun `splatGenerationCompleted sends email to org users and uploader`() {
    val uploaderEmail = "uploader@test.com"
    val uploader = userForEmail(uploaderEmail, UserId(10))
    val org1User = userForEmail("org1@terraware.io", UserId(11))
    val org2User = userForEmail("org2@terraware.io", UserId(12))
    every {
      userStore.fetchByOrganizationId(organization.id, true, setOf(Role.Admin, Role.Owner))
    } returns listOf(org1User, org2User)
    every { userStore.fetchManyById(setOf(UserId(10))) } returns listOf(uploader)

    service.on(
        SplatGenerationCompletedEvent(
            fileId = FileId(1),
            organizationId = organization.id,
            uploadedByUserId = UserId(10),
            videoUploadedTime = Instant.EPOCH,
        )
    )

    assertRecipientsEqual(organizationRecipients + uploaderEmail)
    assertSubjectContains("Virtual walkthrough processing complete")
    assertBodyContains("finished processing")
    assertBodyContains(
        "https://test.terraware.io/virtual-walkthroughs?organizationId=${organization.id}&virtualWalkthrough=1",
        "Walkthrough URL",
    )

    assertIsEventListener<SplatGenerationCompletedEvent>(service)
  }

  @Test
  fun `splatGenerationCompleted deduplicates when uploader is org admin`() {
    // org1User is already in organizationRecipients via the default mock
    val org1User = userForEmail("org1@terraware.io", UserId(20))
    every {
      userStore.fetchByOrganizationId(organization.id, true, setOf(Role.Admin, Role.Owner))
    } returns listOf(org1User)

    service.on(
        SplatGenerationCompletedEvent(
            fileId = FileId(1),
            organizationId = organization.id,
            uploadedByUserId = UserId(20),
            videoUploadedTime = Instant.EPOCH,
        )
    )

    assertRecipientsEqual(setOf("org1@terraware.io"))
    assertEquals(1, sentMessages["org1@terraware.io"]?.size, "Should receive exactly one email")
  }

  @Test
  fun `splatGenerationFailed sends email with upload date and knowledge base link`() {
    val uploaderEmail = "uploader@test.com"
    val uploader = userForEmail(uploaderEmail, UserId(10))
    val org1User = userForEmail("org1@terraware.io", UserId(11))
    val org2User = userForEmail("org2@terraware.io", UserId(12))
    every {
      userStore.fetchByOrganizationId(organization.id, true, setOf(Role.Admin, Role.Owner))
    } returns listOf(org1User, org2User)
    every { uploader.timeZone } returns null
    every { userStore.fetchOneById(UserId(10)) } returns uploader
    every { userStore.fetchManyById(setOf(UserId(10))) } returns listOf(uploader)
    every {
      organizationStore.fetchOneById(organization.id, OrganizationStore.FetchDepth.Organization)
    } returns organization

    service.on(
        SplatGenerationFailedEvent(
            fileId = FileId(1),
            organizationId = organization.id,
            uploadedByUserId = UserId(10),
            videoUploadedTime = Instant.EPOCH,
        )
    )

    assertRecipientsEqual(organizationRecipients + uploaderEmail)
    assertSubjectContains("Virtual walkthrough processing failed")
    assertBodyContains("unable to render the model")
    assertBodyContains("1970-01-01", "Upload date")
    assertBodyContains("knowledge.terraformation.com", "Knowledge base link")
    assertBodyContains(
        "https://test.terraware.io/virtual-walkthroughs?organizationId=${organization.id}&virtualWalkthrough=1",
        "Walkthrough URL",
    )

    assertIsEventListener<SplatGenerationFailedEvent>(service)
  }

  @Test
  fun `splatMarkedNeedsAttention sends email to org users and uploader with date and marker email`() {
    val uploaderEmail = "uploader@test.com"
    val markerEmail = "marker@test.com"
    val uploader = userForEmail(uploaderEmail, UserId(30))
    val marker = userForEmail(markerEmail, UserId(31))
    val org1User = userForEmail("org1@terraware.io", UserId(32))
    val org2User = userForEmail("org2@terraware.io", UserId(33))
    every {
      userStore.fetchByOrganizationId(organization.id, true, setOf(Role.Admin, Role.Owner))
    } returns listOf(org1User, org2User)
    every { uploader.timeZone } returns null
    every { userStore.fetchOneById(UserId(30)) } returns uploader
    every { userStore.fetchOneById(UserId(31)) } returns marker
    every { userStore.fetchManyById(setOf(UserId(30))) } returns listOf(uploader)
    every {
      organizationStore.fetchOneById(organization.id, OrganizationStore.FetchDepth.Organization)
    } returns organization

    service.on(
        SplatMarkedNeedsAttentionEvent(
            fileId = FileId(1),
            markedByUserId = UserId(31),
            organizationId = organization.id,
            uploadedByUserId = UserId(30),
            videoUploadedTime = Instant.EPOCH,
        )
    )

    assertRecipientsEqual(organizationRecipients + uploaderEmail)
    assertSubjectContains("Virtual walkthrough needs attention")
    assertBodyContains("marked as needing attention")
    assertBodyContains("1970-01-01", "Upload date")
    assertBodyContains(markerEmail, "Marker email")
    assertBodyContains(
        "https://test.terraware.io/virtual-walkthroughs?organizationId=${organization.id}&virtualWalkthrough=1",
        "Walkthrough URL",
    )

    assertIsEventListener<SplatMarkedNeedsAttentionEvent>(service)
  }

  private fun assertRecipientsEqual(expected: Set<String>) {
    assertEquals(expected, sentMessages.keys, "Recipients")
  }

  private fun assertSubjectContains(
      @Suppress("SameParameterValue") text: String,
      message: MimeMessage = mimeMessageSlot.captured,
  ) {
    assertContains(text, message.subject, "Subject")
  }

  private fun assertBodyContains(
      substring: Any,
      messagePrefix: String = "Localized text",
      message: MimeMessage = mimeMessageSlot.captured,
  ) {
    val substringText = "$substring"
    var foundTextHtml = false

    textParts(message).forEach { part ->
      if (part.dataHandler.contentType.startsWith(MediaType.TEXT_HTML, ignoreCase = true)) {
        foundTextHtml = true
        assertContains(substringText, part.content.toString(), "$messagePrefix: text/html")
      } else {
        fail("$messagePrefix: Unexpected content type: ${part.dataHandler.contentType}")
      }
    }

    assertTrue(foundTextHtml, "$messagePrefix: Has text/html part")
  }

  private fun assertBodyNotContains(
      substring: Any,
      messagePrefix: String = "Localized text",
      message: MimeMessage = mimeMessageSlot.captured,
  ) {
    val substringText = "$substring"
    var foundTextHtml = false

    textParts(message).forEach { part ->
      if (part.dataHandler.contentType.startsWith(MediaType.TEXT_HTML, ignoreCase = true)) {
        foundTextHtml = true
        assertNotContains(substringText, part.content.toString(), "$messagePrefix: text/html")
      } else {
        fail("$messagePrefix: Unexpected content type: ${part.dataHandler.contentType}")
      }
    }

    assertTrue(foundTextHtml, "$messagePrefix: Has text/html part")
  }

  private fun assertContains(needle: String, haystack: String, message: String) {
    if (!haystack.contains(needle)) {
      // This isn't actually checking for equality, just logging the expected and actual text in a
      // tool-friendly form.
      assertEquals(needle, haystack, message)
    }
  }

  private fun assertNoMessageSent() {
    eventPublisher.assertEventNotPublished<TerraformationContactMissingEvent>()
    if (sentMessages.isNotEmpty()) {
      fail<String> {
        val header = "Should not have sent any message. But received the following messages:\n"
        header +
            sentMessages.values.flatten().joinToString("\n=============\n") {
              listOf(
                      "MessageID: ${it.messageID}",
                      "Recipient: ${it.allRecipients.joinToString(", ")}",
                      "Subject: ${it.subject}",
                  )
                  .joinToString("\n")
            }
      }
    }
  }

  private fun assertNotContains(needle: String, haystack: String, message: String) {
    if (haystack.contains(needle)) {
      // This isn't actually checking for equality, just logging the expected and actual text in a
      // tool-friendly form.
      assertNotEquals(needle, haystack, message)
    }
  }

  private fun assertMissingContactEvent(subjectSubstring: String, vararg bodySubstrings: String) {
    eventPublisher.assertEventPublished {
      it is TerraformationContactMissingEvent &&
          it.organizationId == organization.id &&
          it.organizationName == organization.name &&
          it.subject.contains(subjectSubstring) &&
          bodySubstrings.all { substring -> it.body.contains(substring) }
    }
    assertRecipientsEqual(emptySet())
  }

  /** Walks a MIME message of arbitrary structure and returns the text parts. */
  private fun textParts(part: Part): Sequence<Part> = sequence {
    val content = part.content
    if (content is Multipart) {
      yieldAll(
          (0..<content.count)
              .asSequence()
              .map { index -> content.getBodyPart(index) }
              .flatMap { textParts(it) }
      )
    } else if (part.dataHandler.contentType.startsWith("text/", ignoreCase = true)) {
      yield(part)
    }
  }

  private fun userForEmail(email: String, userId: UserId? = null): IndividualUser {
    val mock: IndividualUser = mockk()

    every { mock.email } returns email
    if (email.startsWith("gibberish")) {
      every { mock.locale } returns Locales.GIBBERISH
    } else {
      every { mock.locale } returns Locale.ENGLISH
    }
    every { mock.userId } returns (userId ?: UserId(0))

    return mock
  }

  private fun funderUserForEmail(email: String): FunderUser {
    val mock: FunderUser = mockk()

    every { mock.email } returns email
    if (email.startsWith("gibberish")) {
      every { mock.locale } returns Locales.GIBBERISH
    } else {
      every { mock.locale } returns Locale.ENGLISH
    }
    every { mock.userId } returns UserId(0)

    return mock
  }

  private fun sentMessageFor(recipient: String) =
      sentMessages[recipient]?.single() ?: fail("No messages found for $recipient")

  private fun sentMessageWithSubject(needle: String) =
      sentMessages.values.flatten().firstOrNull { it.subject.contains(needle) }
          ?: fail("No message subject contained substring: $needle")
}
