package com.terraformation.backend.email.model

import com.terraformation.backend.accelerator.model.DeliverableSubmissionModel
import com.terraformation.backend.config.TerrawareServerConfig
import com.terraformation.backend.customer.model.FacilityModel
import com.terraformation.backend.customer.model.IndividualUser
import com.terraformation.backend.customer.model.OrganizationModel
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.LocalizableEnum
import com.terraformation.backend.db.accelerator.ActivityType
import com.terraformation.backend.db.default_schema.EmailNotificationCategory
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.i18n.FormattingResourceBundleModel
import com.terraformation.backend.i18n.NotificationMessage
import com.terraformation.backend.i18n.currentLocale
import com.terraformation.backend.i18n.observationStringsPrefix
import com.terraformation.backend.tracking.event.ObservationPlotsUnderallocatedEvent
import com.terraformation.backend.tracking.model.DensityChangedEventModel
import com.terraformation.backend.tracking.model.PlotT0DensityChangedEventModel
import com.terraformation.backend.tracking.model.ReplacementDuration
import com.terraformation.backend.tracking.model.StratumT0DensityChangedEventModel
import freemarker.core.HTMLOutputFormat
import freemarker.ext.beans.ResourceBundleModel
import freemarker.template.Configuration
import freemarker.template.DefaultObjectWrapperBuilder
import freemarker.template.TemplateModel
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.ResourceBundle

/**
 * Common attributes for classes that can be passed as models when rendering email templates. This
 * includes all the values that are used by the generic header and footer sections but aren't
 * related to the main content of the email.
 */
abstract class EmailTemplateModel(config: TerrawareServerConfig) {
  val webAppUrl: String = "${config.webAppUrl}".trimEnd('/')
  val manageSettingsUrl: String = "$webAppUrl/myaccount"

  private val bundlesByLocale = mutableMapOf<Locale, ResourceBundle>()
  private val stringsByLocale = mutableMapOf<Locale, ResourceBundleModel>()

  /**
   * Localized strings for the current locale.
   *
   * This isn't directly accessible from template files; use [strings] instead.
   */
  private val bundle: ResourceBundle
    get() {
      return bundlesByLocale.computeIfAbsent(currentLocale()) { locale ->
        ResourceBundle.getBundle("i18n.Messages", locale)
      }
    }

  /**
   * Localized strings for the current locale, wrapped in Freemarker template models that handle
   * escaping. This is callable as `${strings("stringKey")}` in template files.
   */
  val strings: ResourceBundleModel
    get() {
      return stringsByLocale.computeIfAbsent(currentLocale()) { _ ->
        FormattingResourceBundleModel(
            bundle,
            DefaultObjectWrapperBuilder(Configuration.VERSION_2_3_31).build(),
        )
      }
    }

  /**
   * Subdirectory of `src/main/resources/templates/email` containing the Freemarker templates to
   * render.
   */
  abstract val templateDir: String

  /**
   * Categories of email notifications; opting into any one enables this email. Empty if the email
   * is only subject to the user's overall email notification setting.
   */
  open val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = emptySet()

  /** Renders a localizable string that contains embedded links. */
  fun link(key: String, vararg urls: String): TemplateModel {
    val htmlWithLeftBrackets =
        bundle
            .getString(key)
            .let { HTMLOutputFormat.INSTANCE.escapePlainText(it) }
            .replace("]", "</a>")

    val htmlWithLinks =
        urls.toList().fold(htmlWithLeftBrackets) { html, url ->
          html.replaceFirst("[", """<a href="$url" class="text-link">""")
        }

    return htmlWithLinks.let { HTMLOutputFormat.INSTANCE.fromMarkup(it) }
  }

  fun dateString(date: LocalDate): String =
      DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(currentLocale()).format(date)

  /** Returns the display name of a localizable enum in the current locale. */
  fun enumString(value: LocalizableEnum<*>): String {
    return value.getDisplayName(currentLocale())
  }
}

class DocumentsUpdate(
    config: TerrawareServerConfig,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "documentsUpdate"
}

class FacilityAlertRequested(
    config: TerrawareServerConfig,
    val body: String,
    val facility: FacilityModel,
    val requestedBy: TerrawareUser,
    val subject: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "facility/alert"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.SeedBank)
}

class FacilityIdle(
    config: TerrawareServerConfig,
    val facility: FacilityModel,
    val facilityMonitoringUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "facility/idle"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.SeedBank)
}

class UserAddedToOrganization(
    config: TerrawareServerConfig,
    val admin: IndividualUser,
    val learnMoreUrl: String,
    val organization: OrganizationModel,
    val organizationHomeUrl: String,
    val user: IndividualUser,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "user/addedToOrganization"
}

class UserAddedToTerraware(
    config: TerrawareServerConfig,
    val admin: IndividualUser,
    val learnMoreUrl: String,
    val organization: OrganizationModel,
    val terrawareRegistrationUrl: String,
    val user: IndividualUser,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "user/addedToTerraware"
}

class AccessionDryingEnd(
    config: TerrawareServerConfig,
    val accessionNumber: String,
    val facilityName: String,
    val accessionUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "accession/dryingEnd"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.SeedBank)
}

class NurserySeedlingBatchReady(
    config: TerrawareServerConfig,
    val seedlingBatchNumber: String,
    val seedlingBatchUrl: String,
    val nurseryName: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "nursery/seedlingBatchReady"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.Nursery)
}

class SeedFundReportCreated(
    config: TerrawareServerConfig,
    val year: String,
    val quarter: String,
    val reportUrl: String,
) : EmailTemplateModel(config) {
  constructor(
      config: TerrawareServerConfig,
      year: Int,
      quarter: Int,
      reportUrl: String,
  ) : this(config, "$year", "$quarter", reportUrl)

  override val templateDir: String
    get() = "seedFundReport/created"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.SeedBank)
}

class ObservationStarted(
    config: TerrawareServerConfig,
    val observationsUrl: String,
    val observationType: ObservationType,
    val plantingSiteName: String,
) : EmailTemplateModel(config) {
  val stringsPrefix: String
    get() =
        if (observationType == ObservationType.BaselineSurvey) {
          "notification.observation.started.baseline"
        } else {
          "notification.observation.started"
        }

  override val templateDir: String
    get() = "observation/started"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.PlantingAndObservations)
}

class ObservationPlotsReassigned(
    config: TerrawareServerConfig,
    val observationType: ObservationType,
    val observationUrl: String,
    val plantingSiteName: String,
    val startDate: LocalDate,
    /** If false, the observation has already started, so the email uses different wording. */
    val isUpcoming: Boolean,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "observation/plotsReassigned"

  val stringsPrefix: String
    get() =
        observationStringsPrefix(
            if (isUpcoming) {
              "notification.observation.plotsReassigned"
            } else {
              "notification.observation.plotsReassigned.inProgress"
            },
            observationType,
        )

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.PlantingAndObservations)

  val startDateString: String
    get() = dateString(startDate)
}

class ObservationPlotsUnderallocated(
    config: TerrawareServerConfig,
    val observationType: ObservationType,
    val observationUrl: String,
    val plantingSiteName: String,
    val shortfalls: List<ObservationPlotsUnderallocatedEvent.Shortfall>,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "observation/underallocated"

  val stringsPrefix: String
    get() = observationStringsPrefix("notification.observation.underallocated", observationType)

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.PlantingAndObservations)
}

class ObservationUpcoming(
    config: TerrawareServerConfig,
    val observationType: ObservationType,
    val plantingSiteName: String,
    val startDate: LocalDate,
    val observationsUrl: String,
    val appStoreUrl: String,
    val googlePlayUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "observation/upcoming"

  val stringsPrefix: String
    get() = observationStringsPrefix("notification.observation.upcoming", observationType)

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.PlantingAndObservations)

  val startDateString: String
    get() = dateString(startDate)
}

class ObservationScheduled(
    config: TerrawareServerConfig,
    val observationType: ObservationType,
    val organizationName: String,
    val plantingSiteName: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "observation/scheduled"

  val stringsPrefix: String
    get() = observationStringsPrefix("notification.observation.scheduled", observationType)

  val startDateString: String
    get() = dateString(startDate)

  val endDateString: String
    get() = dateString(endDate)
}

class ObservationRescheduled(
    config: TerrawareServerConfig,
    val observationType: ObservationType,
    val organizationName: String,
    val plantingSiteName: String,
    val originalStartDate: LocalDate,
    val originalEndDate: LocalDate,
    val newStartDate: LocalDate,
    val newEndDate: LocalDate,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "observation/rescheduled"

  val stringsPrefix: String
    get() = observationStringsPrefix("notification.observation.rescheduled", observationType)

  val originalStartDateString: String
    get() = dateString(originalStartDate)

  val originalEndDateString: String
    get() = dateString(originalEndDate)

  val newStartDateString: String
    get() = dateString(newStartDate)

  val newEndDateString: String
    get() = dateString(newEndDate)
}

class ScheduleObservation(
    config: TerrawareServerConfig,
    val organizationId: OrganizationId,
    val plantingSiteId: PlantingSiteId,
    val plantingSiteName: String,
    val observationsUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "observation/schedule"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.PlantingAndObservations)
}

class ScheduleObservationReminder(
    config: TerrawareServerConfig,
    val organizationId: OrganizationId,
    val plantingSiteId: PlantingSiteId,
    val plantingSiteName: String,
    val observationsUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "observation/scheduleReminder"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.PlantingAndObservations)
}

class ObservationNotScheduled(
    config: TerrawareServerConfig,
    val organizationName: String,
    val plantingSiteName: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "observation/notScheduled"
}

class ObservationNotStarted(
    config: TerrawareServerConfig,
    val observationType: ObservationType,
    val plantingSiteName: String,
    val contactUsUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "observation/notStarted"

  val stringsPrefix: String
    get() = observationStringsPrefix("notification.observation.notStarted", observationType)

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.PlantingAndObservations)
}

class ObservationPlotReplaced(
    config: TerrawareServerConfig,
    val organizationName: String,
    val plantingSiteName: String,
    val justification: String,
    val duration: ReplacementDuration,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "observation/plotReplaced"
}

class MissingContact(
    config: TerrawareServerConfig,
    val organizationId: OrganizationId,
    val organizationName: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "organization/missingContact"
}

class PlantingSeasonRescheduled(
    config: TerrawareServerConfig,
    val organizationName: String,
    val plantingSiteName: String,
    val oldStartDate: LocalDate,
    val oldEndDate: LocalDate,
    val newStartDate: LocalDate,
    val newEndDate: LocalDate,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "plantingSeason/rescheduled"
}

class PlantingSeasonScheduled(
    config: TerrawareServerConfig,
    val organizationName: String,
    val plantingSiteName: String,
    val startDate: LocalDate,
    val endDate: LocalDate,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "plantingSeason/scheduled"
}

class PlantingSeasonStarted(
    config: TerrawareServerConfig,
    val plantingSiteName: String,
    val inventoryUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "plantingSeason/started"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.PlantingAndObservations)
}

class PlantingDateWithdrawalRequested(
    config: TerrawareServerConfig,
    val plantingDate: LocalDate,
    val plantingSeasonName: String,
    val withdrawalRequestsUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "plantingSeason/withdrawalRequested"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() =
        setOf(EmailNotificationCategory.Nursery, EmailNotificationCategory.PlantingAndObservations)
}

class PlantingSeasonAllocationQuantitiesChanged(
    config: TerrawareServerConfig,
    val changes: List<Change>,
    val plantingSeasonName: String,
    val plantingSeasonUrl: String,
    val plantingSiteName: String,
) : EmailTemplateModel(config) {
  class Change(
      val newQuantity: Int,
      val oldQuantity: Int,
      val speciesName: String,
  )

  override val templateDir: String
    get() = "plantingSeason/allocationQuantitiesChanged"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() =
        setOf(EmailNotificationCategory.Nursery, EmailNotificationCategory.PlantingAndObservations)
}

class PlantingSeasonTargetQuantitiesChanged(
    config: TerrawareServerConfig,
    val changes: List<Change>,
    val plantingSeasonName: String,
    val plantingSeasonUrl: String,
    val plantingSiteName: String,
) : EmailTemplateModel(config) {
  class Change(
      val newQuantity: Int,
      val oldQuantity: Int,
      val speciesName: String,
      val stratumName: String,
      val substratumName: String,
  )

  override val templateDir: String
    get() = "plantingSeason/targetQuantitiesChanged"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() =
        setOf(EmailNotificationCategory.Nursery, EmailNotificationCategory.PlantingAndObservations)
}

class PlantingSeasonNotScheduled(
    config: TerrawareServerConfig,
    val plantingSiteName: String,
    val plantingSiteUrl: String,
    val notificationNumber: Int,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "plantingSeason/notScheduled"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.PlantingAndObservations)
}

class PlantingSeasonNotScheduledSupport(
    config: TerrawareServerConfig,
    val organizationName: String,
    val plantingSiteName: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "plantingSeason/notScheduledSupport"
}

class ParticipantProjectSpeciesAdded(
    config: TerrawareServerConfig,
    val deliverableUrl: String,
    val projectName: String,
    val speciesName: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "participantProjectSpecies/added"
}

class ParticipantProjectSpeciesEdited(
    config: TerrawareServerConfig,
    val deliverableUrl: String,
    val projectName: String,
    val speciesName: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "participantProjectSpecies/edited"
}

class ApplicationSubmitted(
    config: TerrawareServerConfig,
    val applicationUrl: String,
    val organizationName: String,
    val submissionDate: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "application/submitted"
}

class DeliverableReadyForReview(
    config: TerrawareServerConfig,
    val deliverableUrl: String,
    val deliverable: DeliverableSubmissionModel,
    val projectName: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "deliverable/readyForReview"
}

class DeliverableStatusUpdated(
    config: TerrawareServerConfig,
    val deliverableUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "deliverable/statusUpdated"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.Accelerator)
}

class SupportRequestSubmitted(
    config: TerrawareServerConfig,
    val type: String,
    val key: String,
    val summary: String,
    val description: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "support/requestSubmitted"
}

class PlantingSiteMapEdited(
    config: TerrawareServerConfig,
    val areaDifferenceMessage: String,
    val organizationName: String,
    val plantingSiteName: String,
    val plantingSiteUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "plantingSite/mapEdited"
}

class StratumDensityUpdated(
    config: TerrawareServerConfig,
    val densityChanges: List<DensityChangedEventModel>,
    val goalsUrl: String,
    val organizationName: String,
    val plantingSiteName: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "plantingSite/stratumDensityUpdated"
}

class CompletedSectionVariableUpdated(
    config: TerrawareServerConfig,
    val documentName: String,
    val documentUrl: String,
    val projectName: String,
    val sectionName: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "document/completedSectionVariableUpdated"
}

class FunderAddedToFundingEntity(
    config: TerrawareServerConfig,
    val fundingEntityName: String,
    val funderPortalRegistrationUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "funder/addedToFundingEntity"
}

class AcceleratorAdminInvited(
    config: TerrawareServerConfig,
    val acceleratorConsoleRegistrationUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "acceleratorAdmin/invited"
}

class AcceleratorReportUpcoming(
    config: TerrawareServerConfig,
    val reportPrefix: String,
    val acceleratorReportUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "acceleratorReport/upcoming"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.Accelerator)
}

class AcceleratorReportSubmitted(
    config: TerrawareServerConfig,
    val projectDealName: String,
    val reportPrefix: String,
    val acceleratorReportConsoleUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "acceleratorReport/submitted"
}

class PartnerProjectIndicatorAdded(
    config: TerrawareServerConfig,
    val actorName: String,
    val indicatorName: String,
    val projectName: String,
    val indicatorsUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "acceleratorReport/indicatorAdded"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.Accelerator)
}

class PartnerReportingUpdated(
    config: TerrawareServerConfig,
    val indicatorsUrl: String,
    private val renderChanges: () -> List<String>,
    private val renderMessage: () -> NotificationMessage,
) : EmailTemplateModel(config) {
  val changes
    get() = renderChanges()

  val message
    get() = renderMessage()

  override val templateDir: String
    get() = "acceleratorReport/updated"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.Accelerator)
}

class AcceleratorReportPublished(
    config: TerrawareServerConfig,
    val projectDealName: String,
    val reportPrefix: String,
    val funderReportUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "acceleratorReport/published"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.Accelerator)
}

class ActivityCreated(
    config: TerrawareServerConfig,
    val activityDate: LocalDate,
    val activityType: ActivityType,
    val createdByName: String,
    val detailsUrl: String,
    val projectDealName: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "accelerator/activity/created"
}

class MonitoringSpeciesTotalsEdited(
    config: TerrawareServerConfig,
    val changes: List<Change>,
    val observationsUrl: String,
    val organizationName: String,
    val plantingSiteId: PlantingSiteId,
    val plantingSiteName: String,
) : EmailTemplateModel(config) {
  class Change(
      val changedFrom: Int?,
      val changedTo: Int?,
      val monitoringPlotId: MonitoringPlotId,
      val monitoringPlotNumber: Long,
      val observationId: ObservationId,
      val observationName: String,
      val plantStatus: RecordedPlantStatus,
      val speciesName: String,
  )

  override val templateDir: String
    get() = "observation/monitoringTotalsEdited"
}

class T0DataSet(
    config: TerrawareServerConfig,
    val monitoringPlots: List<PlotT0DensityChangedEventModel>,
    val newSiteTempSetting: Boolean?,
    val organizationName: String,
    val plantingSiteId: PlantingSiteId,
    val plantingSiteName: String,
    val strata: List<StratumT0DensityChangedEventModel>,
    val previousSiteTempSetting: Boolean?,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "observation/t0Set"

  val manageT0SettingsUrl: String = "$webAppUrl/observations/$plantingSiteId/survival-rate-settings"
}

class GenericEmail(
    config: TerrawareServerConfig,
    val emailBody: String,
    val subject: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "generic"
}

class SplatGenerationCompleted(
    config: TerrawareServerConfig,
    val walkthroughUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "splat/generationCompleted"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.PlantingAndObservations)
}

class SplatGenerationFailed(
    config: TerrawareServerConfig,
    val uploadDate: LocalDate,
    val walkthroughUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "splat/generationFailed"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.PlantingAndObservations)

  val uploadDateString: String
    get() = uploadDate.toString()
}

class SplatMarkedNeedsAttention(
    config: TerrawareServerConfig,
    val uploadDate: LocalDate,
    val markedByEmail: String,
    val walkthroughUrl: String,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "splat/markedNeedsAttention"

  override val emailNotificationCategories: Set<EmailNotificationCategory>
    get() = setOf(EmailNotificationCategory.PlantingAndObservations)

  val uploadDateString: String
    get() = uploadDate.toString()
}

class WelcomeToTerraware(
    config: TerrawareServerConfig,
    val user: IndividualUser,
) : EmailTemplateModel(config) {
  override val templateDir: String
    get() = "user/welcomeToTerraware"
}
