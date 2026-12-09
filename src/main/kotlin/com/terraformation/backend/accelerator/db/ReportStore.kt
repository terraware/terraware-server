package com.terraformation.backend.accelerator.db

import com.terraformation.backend.accelerator.PartnerReportingNotifier
import com.terraformation.backend.accelerator.event.AcceleratorReportPublishedEvent
import com.terraformation.backend.accelerator.event.AcceleratorReportSubmittedEvent
import com.terraformation.backend.accelerator.event.AcceleratorReportUpcomingEvent
import com.terraformation.backend.accelerator.model.AutoCalculatedIndicatorTargetsModel
import com.terraformation.backend.accelerator.model.CURRENT_YEAR_PROGRESS_INDICATOR_CLASSES
import com.terraformation.backend.accelerator.model.CommonIndicatorTargetsModel
import com.terraformation.backend.accelerator.model.CumulativeIndicatorProgressModel
import com.terraformation.backend.accelerator.model.ExistingProjectReportConfigModel
import com.terraformation.backend.accelerator.model.IndicatorTargetsModel
import com.terraformation.backend.accelerator.model.ProjectIndicatorTargetsModel
import com.terraformation.backend.accelerator.model.ReportAutoCalculatedIndicatorModel
import com.terraformation.backend.accelerator.model.ReportAutoCalculatedIndicatorTargetModel
import com.terraformation.backend.accelerator.model.ReportChallengeModel
import com.terraformation.backend.accelerator.model.ReportCommonIndicatorModel
import com.terraformation.backend.accelerator.model.ReportCommonIndicatorTargetModel
import com.terraformation.backend.accelerator.model.ReportIndicatorEntryModel
import com.terraformation.backend.accelerator.model.ReportModel
import com.terraformation.backend.accelerator.model.ReportPhotoModel
import com.terraformation.backend.accelerator.model.ReportProjectIndicatorModel
import com.terraformation.backend.accelerator.model.ReportProjectIndicatorTargetModel
import com.terraformation.backend.accelerator.model.ReportingField
import com.terraformation.backend.accelerator.model.YearlyIndicatorTargetModel
import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.model.SimpleUserModel
import com.terraformation.backend.customer.model.SystemUser
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.ProjectNotFoundException
import com.terraformation.backend.db.ReportConfigNotFoundException
import com.terraformation.backend.db.ReportNotFoundException
import com.terraformation.backend.db.accelerator.AutoCalculatedIndicator
import com.terraformation.backend.db.accelerator.CommonIndicatorId
import com.terraformation.backend.db.accelerator.IndicatorClass
import com.terraformation.backend.db.accelerator.ProjectIndicatorId
import com.terraformation.backend.db.accelerator.ProjectReportConfigId
import com.terraformation.backend.db.accelerator.ReportId
import com.terraformation.backend.db.accelerator.ReportIdConverter
import com.terraformation.backend.db.accelerator.ReportIndicatorStatusConverter
import com.terraformation.backend.db.accelerator.ReportQuarter
import com.terraformation.backend.db.accelerator.ReportStatus
import com.terraformation.backend.db.accelerator.ReportTargetPlanningMethod
import com.terraformation.backend.db.accelerator.tables.daos.ReportsDao
import com.terraformation.backend.db.accelerator.tables.pojos.ReportsRow
import com.terraformation.backend.db.accelerator.tables.records.ReportAutoCalculatedIndicatorsRecord
import com.terraformation.backend.db.accelerator.tables.references.AUTO_CALCULATED_INDICATORS
import com.terraformation.backend.db.accelerator.tables.references.AUTO_CALCULATED_INDICATOR_TARGETS
import com.terraformation.backend.db.accelerator.tables.references.COMMON_INDICATORS
import com.terraformation.backend.db.accelerator.tables.references.COMMON_INDICATOR_TARGETS
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_ACCELERATOR_DETAILS
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_AUTO_CALCULATED_INDICATORS
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_COMMON_INDICATORS
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_INDICATORS
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_INDICATOR_TARGETS
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_REPORT_CONFIGS
import com.terraformation.backend.db.accelerator.tables.references.REPORTS
import com.terraformation.backend.db.accelerator.tables.references.REPORT_ACHIEVEMENTS
import com.terraformation.backend.db.accelerator.tables.references.REPORT_AUTO_CALCULATED_INDICATORS
import com.terraformation.backend.db.accelerator.tables.references.REPORT_AUTO_CALCULATED_INDICATOR_TARGETS
import com.terraformation.backend.db.accelerator.tables.references.REPORT_CHALLENGES
import com.terraformation.backend.db.accelerator.tables.references.REPORT_COMMON_INDICATORS
import com.terraformation.backend.db.accelerator.tables.references.REPORT_COMMON_INDICATOR_TARGETS
import com.terraformation.backend.db.accelerator.tables.references.REPORT_PHOTOS
import com.terraformation.backend.db.accelerator.tables.references.REPORT_PROJECT_INDICATORS
import com.terraformation.backend.db.accelerator.tables.references.REPORT_PROJECT_INDICATOR_TARGETS
import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.ProjectIdConverter
import com.terraformation.backend.db.default_schema.UserId
import com.terraformation.backend.db.default_schema.UserIdConverter
import com.terraformation.backend.db.default_schema.UserType
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATIONS
import com.terraformation.backend.db.default_schema.tables.references.ORGANIZATION_USERS
import com.terraformation.backend.db.default_schema.tables.references.PROJECTS
import com.terraformation.backend.db.default_schema.tables.references.USERS
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_AUTO_CALCULATED_INDICATOR_BASELINES
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_AUTO_CALCULATED_INDICATOR_TARGETS
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_COMMON_INDICATOR_BASELINES
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_COMMON_INDICATOR_TARGETS
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_PROJECT_INDICATOR_BASELINES
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_PROJECT_INDICATOR_TARGETS
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_REPORTS
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_REPORT_ACHIEVEMENTS
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_REPORT_AUTO_CALCULATED_INDICATORS
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_REPORT_CHALLENGES
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_REPORT_COMMON_INDICATORS
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_REPORT_PHOTOS
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_REPORT_PROJECT_INDICATORS
import com.terraformation.backend.db.nursery.WithdrawalPurpose
import com.terraformation.backend.db.nursery.tables.references.BATCHES
import com.terraformation.backend.db.nursery.tables.references.BATCH_STAGE_DETAILS
import com.terraformation.backend.db.nursery.tables.references.BATCH_WITHDRAWALS
import com.terraformation.backend.db.nursery.tables.references.WITHDRAWAL_SUMMARIES
import com.terraformation.backend.db.seedbank.tables.references.ACCESSIONS
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.tables.references.DELIVERIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_SITE_RESULTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_STRATUM_RESULTS
import com.terraformation.backend.db.tracking.tables.references.PLANTINGS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITES
import com.terraformation.backend.db.tracking.tables.references.STRATUM_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATA
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATUM_HISTORIES
import com.terraformation.backend.i18n.Messages
import com.terraformation.backend.tracking.db.substratumObservedAtOrBefore
import com.terraformation.backend.util.letIf
import com.terraformation.backend.util.letIfNotNull
import jakarta.inject.Named
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.time.Instant
import java.time.InstantSource
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.InsertSetMoreStep
import org.jooq.Record
import org.jooq.Table
import org.jooq.TableField
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.access.AccessDeniedException

/** Store class intended for accelerator-admin to configure reports and indicators. */
@Named
class ReportStore(
    private val clock: InstantSource,
    private val dslContext: DSLContext,
    private val eventPublisher: ApplicationEventPublisher,
    private val messages: Messages,
    private val parentFetcher: ParentFetcher,
    private val partnerReportingNotifier: PartnerReportingNotifier,
    private val reportsDao: ReportsDao,
    private val systemUser: SystemUser,
) {
  fun fetch(
      projectId: ProjectId? = null,
      year: Int? = null,
      includeArchived: Boolean = false,
      includeFuture: Boolean = false,
      includeIndicators: Boolean = false,
  ): List<ReportModel> {
    val today = LocalDate.ofInstant(clock.instant(), ZoneId.systemDefault())

    // By default, omits every report more than 30 days in the future.
    val futureCondition =
        if (!includeFuture) {
          REPORTS.END_DATE.lessOrEqual(today.plusDays(30))
        } else {
          null
        }

    val archivedCondition =
        if (!includeArchived) {
          REPORTS.STATUS_ID.notEqual(ReportStatus.NotNeeded)
        } else {
          null
        }

    return fetchByCondition(
        condition =
            DSL.and(
                listOfNotNull(
                    projectId?.let { REPORTS.PROJECT_ID.eq(it) },
                    year?.let { DSL.year(REPORTS.END_DATE).eq(it) },
                    futureCondition,
                    archivedCondition,
                )
            ),
        includeIndicators = includeIndicators,
    )
  }

  fun fetchOne(
      reportId: ReportId,
      includeIndicators: Boolean = false,
  ): ReportModel {
    requirePermissions { readReport(reportId) }

    return fetchByCondition(
            condition = REPORTS.ID.eq(reportId),
            includeIndicators = includeIndicators,
        )
        .firstOrNull() ?: throw ReportNotFoundException(reportId)
  }

  fun fetchProjectReportYears(projectId: ProjectId): Pair<Int, Int>? {
    requirePermissions { readProjectReports(projectId) }

    return with(PROJECT_REPORT_CONFIGS) {
      val startYearField = DSL.year(DSL.min(REPORTING_START_DATE))
      val openEndedThrough = DSL.greatest(REPORTING_START_DATE, DSL.value(currentQuarterStart()))
      val endYearField = DSL.year(DSL.max(DSL.coalesce(REPORTING_END_DATE, openEndedThrough)))

      dslContext
          .select(startYearField, endYearField)
          .from(this)
          .where(PROJECT_ID.eq(projectId))
          .fetchOne { record ->
            if (record[startYearField] != null && record[endYearField] != null) {
              record[startYearField] to record[endYearField]
            } else {
              null
            }
          }
    }
  }

  fun fetchReportProjectIndicatorTargets(
      projectId: ProjectId
  ): List<ReportProjectIndicatorTargetModel> {
    requirePermissions { readProjectReports(projectId) }

    return with(REPORT_PROJECT_INDICATOR_TARGETS) {
      dslContext
          .select(
              PROJECT_INDICATOR_ID,
              TARGET,
              YEAR,
          )
          .from(this)
          .where(PROJECT_ID.eq(projectId))
          .orderBy(YEAR, PROJECT_INDICATOR_ID)
          .fetch { ReportProjectIndicatorTargetModel.of(it) }
    }
  }

  fun fetchReportCommonIndicatorTargets(
      projectId: ProjectId
  ): List<ReportCommonIndicatorTargetModel> {
    requirePermissions { readProjectReports(projectId) }

    return with(REPORT_COMMON_INDICATOR_TARGETS) {
      dslContext
          .select(
              COMMON_INDICATOR_ID,
              TARGET,
              YEAR,
          )
          .from(this)
          .where(PROJECT_ID.eq(projectId))
          .orderBy(YEAR, COMMON_INDICATOR_ID)
          .fetch { ReportCommonIndicatorTargetModel.of(it) }
    }
  }

  fun fetchReportAutoCalculatedIndicatorTargets(
      projectId: ProjectId
  ): List<ReportAutoCalculatedIndicatorTargetModel> {
    requirePermissions { readProjectReports(projectId) }

    return with(REPORT_AUTO_CALCULATED_INDICATOR_TARGETS) {
      dslContext
          .select(
              AUTO_CALCULATED_INDICATOR_ID,
              TARGET,
              YEAR,
          )
          .from(this)
          .where(PROJECT_ID.eq(projectId))
          .orderBy(YEAR, AUTO_CALCULATED_INDICATOR_ID)
          .fetch { ReportAutoCalculatedIndicatorTargetModel.of(it) }
    }
  }

  fun fetchProjectIndicatorTargets(projectId: ProjectId): List<ProjectIndicatorTargetsModel> {
    requirePermissions { readProjectReports(projectId) }

    return fetchIndicatorTargets(
        projectId,
        REPORT_PROJECT_INDICATOR_TARGETS.PROJECT_INDICATOR_ID,
        PROJECT_INDICATOR_TARGETS.PROJECT_INDICATOR_ID,
    )
  }

  fun fetchCommonIndicatorTargets(projectId: ProjectId): List<CommonIndicatorTargetsModel> {
    requirePermissions { readProjectReports(projectId) }

    return fetchIndicatorTargets(
        projectId,
        REPORT_COMMON_INDICATOR_TARGETS.COMMON_INDICATOR_ID,
        COMMON_INDICATOR_TARGETS.COMMON_INDICATOR_ID,
    )
  }

  fun fetchAutoCalculatedIndicatorTargets(
      projectId: ProjectId
  ): List<AutoCalculatedIndicatorTargetsModel> {
    requirePermissions { readProjectReports(projectId) }

    return fetchIndicatorTargets(
        projectId,
        REPORT_AUTO_CALCULATED_INDICATOR_TARGETS.AUTO_CALCULATED_INDICATOR_ID,
        AUTO_CALCULATED_INDICATOR_TARGETS.AUTO_CALCULATED_INDICATOR_ID,
    )
  }

  private fun <ID : Comparable<ID>> fetchIndicatorTargets(
      projectId: ProjectId,
      yearlyIndicatorIdField: TableField<*, ID?>,
      projectIndicatorIdField: TableField<*, ID?>,
  ): List<IndicatorTargetsModel<ID>> {
    val yearlyTable = yearlyIndicatorIdField.table!!
    val yearlyProjectIdField =
        yearlyTable.field(
            "project_id",
            SQLDataType.BIGINT.asConvertedDataType(ProjectIdConverter()),
        )!!
    val yearField = yearlyTable.field("year", SQLDataType.INTEGER)!!
    val yearlyTargetField = yearlyTable.field("target", SQLDataType.INTEGER)!!

    val yearlyByIndicator =
        dslContext
            .select(yearlyIndicatorIdField, yearlyTargetField, yearField)
            .from(yearlyTable)
            .where(yearlyProjectIdField.eq(projectId))
            .orderBy(yearField)
            .fetch { record ->
              record[yearlyIndicatorIdField]!! to
                  YearlyIndicatorTargetModel(
                      target = record[yearlyTargetField],
                      year = record[yearField]!!,
                  )
            }
            .groupBy({ it.first }, { it.second })

    val projectTargetTable = projectIndicatorIdField.table!!
    val baselineField = projectTargetTable.field("baseline", SQLDataType.NUMERIC)!!
    val endTargetField = projectTargetTable.field("end_target", SQLDataType.NUMERIC)!!
    val projectIdField =
        projectTargetTable.field(
            "project_id",
            SQLDataType.BIGINT.asConvertedDataType(ProjectIdConverter()),
        )!!

    val baselineByIndicator =
        dslContext
            .select(
                projectIndicatorIdField,
                baselineField,
                endTargetField,
            )
            .from(projectTargetTable)
            .where(projectIdField.eq(projectId))
            .fetch()
            .associate {
              it[projectIndicatorIdField]!! to (it[baselineField] to it[endTargetField])
            }

    return (yearlyByIndicator.keys union baselineByIndicator.keys).sorted().map { id ->
      val baseline = baselineByIndicator[id]
      IndicatorTargetsModel(
          indicatorId = id,
          baseline = baseline?.first,
          endOfProjectTarget = baseline?.second,
          yearlyTargets = yearlyByIndicator[id] ?: emptyList(),
      )
    }
  }

  private fun insertProjectReportConfig(
      projectId: ProjectId,
      reportingStartDate: LocalDate,
      reportingEndDate: LocalDate?,
      targetPlanningMethod: ReportTargetPlanningMethod,
  ) {
    val configId =
        with(PROJECT_REPORT_CONFIGS) {
          dslContext
              .insertInto(this)
              .set(PROJECT_ID, projectId)
              .set(REPORTING_START_DATE, reportingStartDate)
              .set(REPORTING_END_DATE, reportingEndDate)
              .set(TARGET_PLANNING_METHOD_ID, targetPlanningMethod)
              .returning(ID.asNonNullable())
              .fetchOne(ID.asNonNullable())
              ?: throw IllegalStateException("Failed to insert project report config.")
        }
    with(PROJECT_COMMON_INDICATORS) {
      dslContext
          .insertInto(this, PROJECT_ID, COMMON_INDICATOR_ID)
          .select(DSL.select(DSL.value(projectId), COMMON_INDICATORS.ID).from(COMMON_INDICATORS))
          .onConflictDoNothing()
          .execute()
    }
    with(PROJECT_AUTO_CALCULATED_INDICATORS) {
      dslContext
          .insertInto(this, PROJECT_ID, AUTO_CALCULATED_INDICATOR_ID, REF_ID)
          .select(
              DSL.select(
                      DSL.value(projectId),
                      AUTO_CALCULATED_INDICATORS.ID,
                      AUTO_CALCULATED_INDICATORS.REF_ID,
                  )
                  .from(AUTO_CALCULATED_INDICATORS)
          )
          .onConflictDoNothing()
          .execute()
    }
    val config =
        ExistingProjectReportConfigModel(
            id = configId,
            projectId = projectId,
            reportingStartDate = reportingStartDate,
            reportingEndDate = reportingEndDate,
            logframeUrl = null,
            targetPlanningMethod = targetPlanningMethod,
        )
    reportsDao.insert(quarterStartsForConfig(config).mapNotNull { createReportRow(config, it) })
  }

  fun updateProjectReportConfig(
      projectId: ProjectId,
      reportingStartDate: LocalDate,
      reportingEndDate: LocalDate?,
      logframeUrl: URI?,
      targetPlanningMethod: ReportTargetPlanningMethod,
  ) {
    requirePermissions { manageProjectReportConfigs(projectId) }
    validateReportingRange(reportingStartDate, reportingEndDate, targetPlanningMethod)

    val changes = dslContext.transactionResult { _ ->
      dslContext
          .select(PROJECTS.ID)
          .from(PROJECTS)
          .where(PROJECTS.ID.eq(projectId))
          .forNoKeyUpdate()
          .fetchOne() ?: throw ProjectNotFoundException(projectId)

      val condition = PROJECT_REPORT_CONFIGS.PROJECT_ID.eq(projectId)
      val previousById = fetchConfigsByCondition(condition).associateBy { it.id }
      val previousLogframeUrl =
          with(PROJECT_ACCELERATOR_DETAILS) {
            dslContext
                .select(LOGFRAME_URL)
                .from(this)
                .where(PROJECT_ID.eq(projectId))
                .fetchOne(LOGFRAME_URL)
          }
      updateProjectLogframeUrl(projectId, logframeUrl)
      val updated =
          updateConfigByCondition(
              condition,
              reportingStartDate,
              reportingEndDate,
              targetPlanningMethod,
          )
      if (updated == 0) {
        insertProjectReportConfig(
            projectId,
            reportingStartDate,
            reportingEndDate,
            targetPlanningMethod,
        )
      }
      fetchConfigsByCondition(condition)
          .flatMap { config ->
            val previous = previousById[config.id]
            listOfNotNull(
                ReportingField.ReportingStartDate.change(
                    previous?.reportingStartDate,
                    config.reportingStartDate,
                ),
                ReportingField.ReportingEndDate.change(
                    previous?.reportingEndDate,
                    config.reportingEndDate,
                ),
                ReportingField.LogframeUrl.change(previousLogframeUrl, config.logframeUrl),
                ReportingField.TargetPlanningMethod.change(
                    previous?.targetPlanningMethod,
                    config.targetPlanningMethod,
                ),
            )
          }
          .distinct()
    }
    partnerReportingNotifier.reportSettingsUpdated(projectId, changes)
  }

  fun updateProjectReportConfig(
      configId: ProjectReportConfigId,
      reportingStartDate: LocalDate,
      reportingEndDate: LocalDate?,
      logframeUrl: URI?,
      targetPlanningMethod: ReportTargetPlanningMethod,
  ) {
    requirePermissions { manageProjectReportConfigs() }
    val projectId =
        dslContext
            .select(PROJECT_REPORT_CONFIGS.PROJECT_ID)
            .from(PROJECT_REPORT_CONFIGS)
            .where(PROJECT_REPORT_CONFIGS.ID.eq(configId))
            .fetchOne(PROJECT_REPORT_CONFIGS.PROJECT_ID)
            ?: throw ReportConfigNotFoundException(configId)

    validateReportingRange(reportingStartDate, reportingEndDate, targetPlanningMethod)
    dslContext.transaction { _ ->
      updateProjectLogframeUrl(projectId, logframeUrl)
      updateConfigByCondition(
          PROJECT_REPORT_CONFIGS.ID.eq(configId),
          reportingStartDate,
          reportingEndDate,
          targetPlanningMethod,
      )
    }
  }

  fun fetchProjectReportConfigs(projectId: ProjectId): List<ExistingProjectReportConfigModel> {
    requirePermissions { readProjectReportConfigs(projectId) }

    return fetchConfigsByCondition(PROJECT_REPORT_CONFIGS.PROJECT_ID.eq(projectId))
  }

  fun generateQuarterlyReports() {
    if (currentUser().userType != UserType.System) {
      throw AccessDeniedException("Quarterly report generation must run as system user")
    }

    val quarterStarts = quarterStartsToGenerate()
    val lastQuarterEnd = quarterStarts.last().plusMonths(3).minusDays(1)
    dslContext.transaction { _ ->
      val configs =
          with(PROJECT_REPORT_CONFIGS) {
            fetchConfigsByCondition(
                REPORTING_START_DATE.le(lastQuarterEnd)
                    .and(
                        REPORTING_END_DATE.isNull.or(REPORTING_END_DATE.ge(quarterStarts.first()))
                    ),
                lockConfigs = true,
            )
          }

      configs
          .flatMap { config ->
            quarterStarts.mapNotNull { createReportRow(config, it) }
          }
          .forEach { report ->
            val hasOverlappingReport =
                dslContext.fetchExists(
                    REPORTS,
                    REPORTS.CONFIG_ID.eq(report.configId)
                        .and(REPORTS.START_DATE.le(report.endDate))
                        .and(REPORTS.END_DATE.ge(report.startDate)),
                )
            if (!hasOverlappingReport) {
              reportsDao.insert(report)
            }
          }
    }
  }

  fun refreshAutoCalculatedIndicatorValues(
      reportId: ReportId,
      indicators: Collection<AutoCalculatedIndicator>,
  ) {
    requirePermissions { reviewReports() }

    fetchOne(reportId)

    dslContext.transaction { _ ->
      updateReportAutoCalculatedIndicatorWithTerrawareData(reportId, indicators)
      updateReportModifiedTime(reportId)
    }
  }

  fun reviewReport(
      reportId: ReportId,
      status: ReportStatus,
      highlights: String? = null,
      achievements: List<String>? = null,
      challenges: List<ReportChallengeModel>? = null,
      feedback: String? = null,
      internalComment: String? = null,
      financialSummaries: String? = null,
      additionalComments: String? = null,
  ) {
    requirePermissions { reviewReports() }

    val report = fetchOne(reportId)
    requirePartnerReport(report)

    if (report.status != status) {
      if (report.status !in ReportModel.submittedStatuses) {
        throw IllegalStateException(
            "Cannot change the status of report $reportId because it has " +
                "not been submitted. Current status: ${report.status.name}."
        )
      }
      if (status !in ReportModel.submittedStatuses) {
        throw IllegalStateException(
            "Cannot update the status of a report to ${status.name} " +
                "because it is not a submitted status."
        )
      }
    }

    dslContext.transaction { _ ->
      achievements?.let { mergeReportAchievements(REPORT_ACHIEVEMENTS, reportId, it) }
      challenges?.let { mergeReportChallenges(REPORT_CHALLENGES, reportId, it) }

      val rowsUpdated =
          with(REPORTS) {
            dslContext
                .update(this)
                .set(ADDITIONAL_COMMENTS, additionalComments)
                .set(FEEDBACK, feedback)
                .set(FINANCIAL_SUMMARIES, financialSummaries)
                .set(HIGHLIGHTS, highlights)
                .set(INTERNAL_COMMENT, internalComment)
                .set(MODIFIED_BY, currentUser().userId)
                .set(MODIFIED_TIME, clock.instant())
                .set(STATUS_ID, status)
                .where(ID.eq(reportId))
                .execute()
          }

      if (rowsUpdated == 0) {
        throw IllegalStateException("Failed to update report $reportId")
      }
    }
  }

  fun reviewReportIndicators(
      reportId: ReportId,
      commonIndicatorEntries: Map<CommonIndicatorId, ReportIndicatorEntryModel> = emptyMap(),
      autoCalculatedIndicatorEntries: Map<AutoCalculatedIndicator, ReportIndicatorEntryModel> =
          emptyMap(),
      projectIndicatorEntries: Map<ProjectIndicatorId, ReportIndicatorEntryModel> = emptyMap(),
  ) {
    requirePermissions { reviewReports() }

    val report = fetchOne(reportId, true)
    requirePartnerReport(report)

    report.validateIndicatorEntries(
        commonIndicatorEntries = commonIndicatorEntries,
        projectIndicatorEntries = projectIndicatorEntries,
    )

    dslContext.transaction { _ ->
      val rowsUpdated =
          upsertReportCommonIndicators(reportId, commonIndicatorEntries, true) +
              upsertReportAutoCalculatedIndicators(reportId, autoCalculatedIndicatorEntries, true) +
              upsertReportProjectIndicators(reportId, projectIndicatorEntries, true)
      if (rowsUpdated > 0) {
        updateReportModifiedTime(reportId)
      }
    }
  }

  fun submitReport(reportId: ReportId) {
    requirePermissions { updateReport(reportId) }

    val report =
        fetchByCondition(REPORTS.ID.eq(reportId), includeIndicators = true).firstOrNull()
            ?: throw ReportNotFoundException(reportId)

    requirePartnerReport(report)
    report.validateForSubmission()

    changeCompletionStatus(reportId, ReportStatus.Submitted, report.status)
    eventPublisher.publishEvent(AcceleratorReportSubmittedEvent(reportId))
  }

  fun markComplete(reportId: ReportId) {
    requirePermissions { markReportComplete(reportId) }
    changeCompletionStatus(
        reportId,
        ReportStatus.Submitted,
        ReportStatus.NotSubmitted,
        ReportStatus.NeedsUpdate,
    )
  }

  fun markIncomplete(reportId: ReportId) {
    requirePermissions { markReportComplete(reportId) }
    changeCompletionStatus(reportId, ReportStatus.NotSubmitted, ReportStatus.Submitted)
  }

  private fun changeCompletionStatus(
      reportId: ReportId,
      newStatus: ReportStatus,
      vararg expectedStatuses: ReportStatus,
  ) {
    val submitted = newStatus == ReportStatus.Submitted
    dslContext.transaction { _ ->
      val rowsUpdated =
          with(REPORTS) {
            dslContext
                .update(this)
                .set(STATUS_ID, newStatus)
                .set(SUBMITTED_BY, currentUser().userId.takeIf { submitted })
                .set(SUBMITTED_TIME, if (submitted) clock.instant() else null)
                .where(ID.eq(reportId))
                .and(STATUS_ID.`in`(*expectedStatuses))
                .execute()
          }

      if (rowsUpdated < 1) {
        throw IllegalArgumentException(
            "Report $reportId is not in an expected status: ${expectedStatuses.joinToString()}"
        )
      }

      if (submitted) {
        updateReportAutoCalculatedIndicatorWithTerrawareData(
            reportId,
            AutoCalculatedIndicator.entries,
        )
      } else {
        with(REPORT_AUTO_CALCULATED_INDICATORS) {
          dslContext
              .update(this)
              .setNull(SYSTEM_VALUE)
              .setNull(SYSTEM_TIME)
              .where(REPORT_ID.eq(reportId))
              .execute()
        }
      }
    }
  }

  private fun requirePartnerReport(report: ReportModel) {
    if (!parentFetcher.isReportingPartner(report.projectId)) {
      throw IllegalArgumentException(
          "Report ${report.id} does not belong to an Accelerator project"
      )
    }
  }

  fun updateReport(
      reportId: ReportId,
      highlights: String?,
      achievements: List<String>,
      challenges: List<ReportChallengeModel>,
      financialSummaries: String? = null,
      additionalComments: String? = null,
      commonIndicatorEntries: Map<CommonIndicatorId, ReportIndicatorEntryModel> = emptyMap(),
      autoCalculatedIndicatorEntries: Map<AutoCalculatedIndicator, ReportIndicatorEntryModel> =
          emptyMap(),
      projectIndicatorEntries: Map<ProjectIndicatorId, ReportIndicatorEntryModel> = emptyMap(),
  ) {
    requirePermissions { updateReport(reportId) }

    val report = fetchOne(reportId, true)

    if (
        !report.isEditable() &&
            (report.status != ReportStatus.Submitted ||
                parentFetcher.isReportingPartner(report.projectId))
    ) {
      throw IllegalStateException(
          "Cannot update values for report $reportId of status ${report.status.name}"
      )
    }

    report.validateIndicatorEntries(
        commonIndicatorEntries = commonIndicatorEntries,
        projectIndicatorEntries = projectIndicatorEntries,
    )

    dslContext.transaction { _ ->
      mergeReportAchievements(REPORT_ACHIEVEMENTS, reportId, achievements)
      mergeReportChallenges(REPORT_CHALLENGES, reportId, challenges)

      upsertReportCommonIndicators(reportId, commonIndicatorEntries, false)
      upsertReportAutoCalculatedIndicators(reportId, autoCalculatedIndicatorEntries, false)
      upsertReportProjectIndicators(reportId, projectIndicatorEntries, false)

      dslContext
          .update(REPORTS)
          .set(REPORTS.ADDITIONAL_COMMENTS, additionalComments)
          .set(REPORTS.FINANCIAL_SUMMARIES, financialSummaries)
          .set(REPORTS.HIGHLIGHTS, highlights)
          .set(REPORTS.MODIFIED_BY, currentUser().userId)
          .set(REPORTS.MODIFIED_TIME, clock.instant())
          .where(REPORTS.ID.eq(reportId))
          .execute()
    }
  }

  fun publishReport(reportId: ReportId) {
    requirePermissions { publishReports() }

    val report = fetchOne(reportId, true)
    val now = clock.instant()
    val userId = currentUser().userId

    if (report.status != ReportStatus.Approved) {
      throw IllegalStateException(
          "Report $reportId cannot be published because the status is ${report.status.name}"
      )
    }

    dslContext.transaction { _ ->
      val targetPlanningMethod =
          dslContext
              .select(PROJECT_REPORT_CONFIGS.TARGET_PLANNING_METHOD_ID)
              .from(PROJECT_REPORT_CONFIGS)
              .where(PROJECT_REPORT_CONFIGS.ID.eq(report.configId))
              .fetchSingle()
              .value1()!!

      // Upsert the published report
      with(PUBLISHED_REPORTS) {
        dslContext
            .insertInto(this)
            .set(ADDITIONAL_COMMENTS, report.additionalComments)
            .set(END_DATE, report.endDate)
            .set(FINANCIAL_SUMMARIES, report.financialSummaries)
            .set(HIGHLIGHTS, report.highlights)
            .set(PROJECT_ID, report.projectId)
            .set(PUBLISHED_BY, userId)
            .set(PUBLISHED_TIME, now)
            .set(REPORT_ID, report.id)
            .set(REPORT_QUARTER_ID, report.quarter)
            .set(START_DATE, report.startDate)
            .set(TARGET_PLANNING_METHOD_ID, targetPlanningMethod)
            .onConflict()
            .doUpdate()
            .set(ADDITIONAL_COMMENTS, report.additionalComments)
            .set(END_DATE, report.endDate)
            .set(FINANCIAL_SUMMARIES, report.financialSummaries)
            .set(HIGHLIGHTS, report.highlights)
            .set(PROJECT_ID, report.projectId)
            .set(PUBLISHED_BY, userId)
            .set(PUBLISHED_TIME, now)
            .set(REPORT_ID, report.id)
            .set(REPORT_QUARTER_ID, report.quarter)
            .set(START_DATE, report.startDate)
            .set(TARGET_PLANNING_METHOD_ID, targetPlanningMethod)
            .execute()
      }

      mergeReportAchievements(PUBLISHED_REPORT_ACHIEVEMENTS, report.id, report.achievements)
      mergeReportChallenges(PUBLISHED_REPORT_CHALLENGES, report.id, report.challenges)
      publishReportPhotos(report.id, report.photos)

      val publishableAutoCalculatedIndicators =
          report.autoCalculatedIndicators
              .filter { it.isPublishable && it.active }
              .associate { (indicator, entry) ->
                indicator to
                    ReportIndicatorEntryModel(
                        target = entry.target,
                        value = entry.overrideValue ?: entry.systemValue,
                        progressNotes = entry.progressNotes,
                        projectsComments = entry.projectsComments,
                        status = entry.status,
                        supportingDocumentUrl = entry.supportingDocumentUrl,
                    )
              }
      val publishableCommonIndicator =
          report.commonIndicators
              .filter {
                it.indicator.isPublishable && it.indicator.active && it.entry.value != null
              }
              .associate { it.indicator.id to it.entry }
      val publishableProjectIndicators =
          report.projectIndicators
              .filter {
                it.indicator.isPublishable && it.indicator.active && it.entry.value != null
              }
              .associate { it.indicator.id to it.entry }

      publishReportIndicators(
          reportId,
          PUBLISHED_REPORT_AUTO_CALCULATED_INDICATORS.AUTO_CALCULATED_INDICATOR_ID,
          publishableAutoCalculatedIndicators,
      )
      publishReportIndicators(
          reportId,
          PUBLISHED_REPORT_COMMON_INDICATORS.COMMON_INDICATOR_ID,
          publishableCommonIndicator,
      )
      publishReportIndicators(
          reportId,
          PUBLISHED_REPORT_PROJECT_INDICATORS.PROJECT_INDICATOR_ID,
          publishableProjectIndicators,
      )

      // Publish indicator baseline and end-of-project targets
      publishIndicatorBaselineTargets(
          report.projectId,
          PUBLISHED_PROJECT_INDICATOR_BASELINES.PROJECT_INDICATOR_ID,
          PROJECT_INDICATOR_TARGETS.PROJECT_INDICATOR_ID,
          PROJECT_INDICATORS.ID,
      )
      publishIndicatorBaselineTargets(
          report.projectId,
          PUBLISHED_COMMON_INDICATOR_BASELINES.COMMON_INDICATOR_ID,
          COMMON_INDICATOR_TARGETS.COMMON_INDICATOR_ID,
          PROJECT_COMMON_INDICATORS.COMMON_INDICATOR_ID,
      )
      publishIndicatorBaselineTargets(
          report.projectId,
          PUBLISHED_AUTO_CALCULATED_INDICATOR_BASELINES.AUTO_CALCULATED_INDICATOR_ID,
          AUTO_CALCULATED_INDICATOR_TARGETS.AUTO_CALCULATED_INDICATOR_ID,
          PROJECT_AUTO_CALCULATED_INDICATORS.AUTO_CALCULATED_INDICATOR_ID,
      )

      // Publish indicator targets for the report year
      val reportYear = report.endDate.year

      val autoCalculatedIndicatorTargets =
          report.autoCalculatedIndicators
              .filter { it.isPublishable && it.active }
              .associate { (indicator, entry) -> indicator to entry.target }
      val commonIndicatorTargets =
          report.commonIndicators
              .filter { (indicator) -> indicator.isPublishable && indicator.active }
              .associate { (indicator, entry) -> indicator.id to entry.target }
      val projectIndicatorTargets =
          report.projectIndicators
              .filter { (indicator) -> indicator.isPublishable && indicator.active }
              .associate { (indicator, entry) -> indicator.id to entry.target }

      publishReportIndicatorTargets(
          report.projectId,
          reportYear,
          PUBLISHED_AUTO_CALCULATED_INDICATOR_TARGETS.AUTO_CALCULATED_INDICATOR_ID,
          autoCalculatedIndicatorTargets,
      )
      publishReportIndicatorTargets(
          report.projectId,
          reportYear,
          PUBLISHED_COMMON_INDICATOR_TARGETS.COMMON_INDICATOR_ID,
          commonIndicatorTargets,
      )
      publishReportIndicatorTargets(
          report.projectId,
          reportYear,
          PUBLISHED_PROJECT_INDICATOR_TARGETS.PROJECT_INDICATOR_ID,
          projectIndicatorTargets,
      )
    }

    eventPublisher.publishEvent(AcceleratorReportPublishedEvent(reportId))
  }

  /**
   * Fetch upcoming reports and notify that they are due. Also marks the report notification time.
   */
  fun notifyUpcomingReports(): Int {
    requirePermissions { notifyUpcomingReports() }

    val today = LocalDate.ofInstant(clock.instant(), ZoneId.systemDefault())

    return with(REPORTS) {
      dslContext.transactionResult { _ ->
        // Lock these rows to prevent multiple notifications being sent per report
        val reportIds =
            dslContext
                .select(ID)
                .from(this)
                .where(STATUS_ID.eq(ReportStatus.NotSubmitted))
                .and(UPCOMING_NOTIFICATION_SENT_TIME.isNull)
                .and(END_DATE.between(today).and(today.plusDays(15)))
                .forUpdate()
                .skipLocked()
                .fetch { it[ID.asNonNullable()] }

        reportIds.forEach { eventPublisher.publishEvent(AcceleratorReportUpcomingEvent(it)) }

        dslContext
            .update(this)
            .set(UPCOMING_NOTIFICATION_SENT_TIME, clock.instant())
            .where(ID.`in`(reportIds))
            .execute()
      }
    }
  }

  fun updateProjectIndicatorTarget(
      projectId: ProjectId,
      year: Int,
      indicatorId: ProjectIndicatorId,
      target: BigDecimal?,
  ) {
    requirePermissions { updateProjectReports(projectId) }

    with(REPORT_PROJECT_INDICATOR_TARGETS) {
      dslContext
          .insertInto(this)
          .set(PROJECT_ID, projectId)
          .set(PROJECT_INDICATOR_ID, indicatorId)
          .set(YEAR, year)
          .set(TARGET, target)
          .onConflict(PROJECT_ID, PROJECT_INDICATOR_ID, YEAR)
          .doUpdate()
          .set(TARGET, target)
          .execute()
    }
  }

  fun updateCommonIndicatorTarget(
      projectId: ProjectId,
      year: Int,
      indicatorId: CommonIndicatorId,
      target: BigDecimal?,
  ) {
    requirePermissions { updateProjectReports(projectId) }

    with(REPORT_COMMON_INDICATOR_TARGETS) {
      dslContext
          .insertInto(this)
          .set(PROJECT_ID, projectId)
          .set(COMMON_INDICATOR_ID, indicatorId)
          .set(YEAR, year)
          .set(TARGET, target)
          .onConflict(PROJECT_ID, COMMON_INDICATOR_ID, YEAR)
          .doUpdate()
          .set(TARGET, target)
          .execute()
    }
  }

  fun updateAutoCalculatedIndicatorTarget(
      projectId: ProjectId,
      year: Int,
      indicatorId: AutoCalculatedIndicator,
      target: BigDecimal?,
  ) {
    requirePermissions { updateProjectReports(projectId) }

    with(REPORT_AUTO_CALCULATED_INDICATOR_TARGETS) {
      dslContext
          .insertInto(this)
          .set(PROJECT_ID, projectId)
          .set(AUTO_CALCULATED_INDICATOR_ID, indicatorId)
          .set(YEAR, year)
          .set(TARGET, target)
          .onConflict(PROJECT_ID, AUTO_CALCULATED_INDICATOR_ID, YEAR)
          .doUpdate()
          .set(TARGET, target)
          .execute()
    }
  }

  fun updateProjectIndicatorBaselineTarget(
      projectId: ProjectId,
      indicatorId: ProjectIndicatorId,
      baseline: BigDecimal?,
      endOfProjectTarget: BigDecimal?,
  ) {
    requirePermissions { updateProjectReports(projectId) }

    with(PROJECT_INDICATOR_TARGETS) {
      dslContext
          .insertInto(this)
          .set(PROJECT_ID, projectId)
          .set(PROJECT_INDICATOR_ID, indicatorId)
          .set(BASELINE, baseline)
          .set(END_TARGET, endOfProjectTarget)
          .onConflict(PROJECT_ID, PROJECT_INDICATOR_ID)
          .doUpdate()
          .set(BASELINE, baseline)
          .set(END_TARGET, endOfProjectTarget)
          .execute()
    }
  }

  fun updateCommonIndicatorBaselineTarget(
      projectId: ProjectId,
      indicatorId: CommonIndicatorId,
      baseline: BigDecimal?,
      endOfProjectTarget: BigDecimal?,
  ) {
    requirePermissions { updateProjectReports(projectId) }

    with(COMMON_INDICATOR_TARGETS) {
      dslContext
          .insertInto(this)
          .set(PROJECT_ID, projectId)
          .set(COMMON_INDICATOR_ID, indicatorId)
          .set(BASELINE, baseline)
          .set(END_TARGET, endOfProjectTarget)
          .onConflict(PROJECT_ID, COMMON_INDICATOR_ID)
          .doUpdate()
          .set(BASELINE, baseline)
          .set(END_TARGET, endOfProjectTarget)
          .execute()
    }
  }

  fun updateAutoCalculatedIndicatorBaselineTarget(
      projectId: ProjectId,
      indicator: AutoCalculatedIndicator,
      baseline: BigDecimal?,
      endOfProjectTarget: BigDecimal?,
  ) {
    requirePermissions { updateProjectReports(projectId) }

    with(AUTO_CALCULATED_INDICATOR_TARGETS) {
      dslContext
          .insertInto(this)
          .set(PROJECT_ID, projectId)
          .set(AUTO_CALCULATED_INDICATOR_ID, indicator)
          .set(BASELINE, baseline)
          .set(END_TARGET, endOfProjectTarget)
          .onConflict(PROJECT_ID, AUTO_CALCULATED_INDICATOR_ID)
          .doUpdate()
          .set(BASELINE, baseline)
          .set(END_TARGET, endOfProjectTarget)
          .execute()
    }
  }

  private fun getStartOfReportingPeriod(date: LocalDate): LocalDate {
    val startYear = date.year
    val startMonth = date.month.firstMonthOfQuarter()

    return LocalDate.of(startYear, startMonth, 1)
  }

  private fun currentQuarterStart(
      today: LocalDate = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC)
  ): LocalDate = getStartOfReportingPeriod(today)

  private fun quarterStartsToGenerate(): List<LocalDate> {
    val today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC)
    val quarterStart = currentQuarterStart(today)
    val nextQuarterStart = quarterStart.plusMonths(3)
    val precreationDate = nextQuarterStart.minusMonths(1).withDayOfMonth(30)
    return if (today >= precreationDate) {
      listOf(quarterStart, nextQuarterStart)
    } else {
      listOf(quarterStart)
    }
  }

  private fun quarterStartsForConfig(config: ExistingProjectReportConfigModel): List<LocalDate> {
    val latestQuarterStart = quarterStartsToGenerate().last()
    val lastDate =
        config.reportingEndDate?.let { minOf(it, latestQuarterStart) } ?: latestQuarterStart
    return generateSequence(getStartOfReportingPeriod(config.reportingStartDate)) {
          it.plusMonths(3)
        }
        .takeWhile { it <= lastDate }
        .toList()
  }

  private fun createReportRow(
      config: ExistingProjectReportConfigModel,
      quarterStart: LocalDate,
  ): ReportsRow? {
    val startDate = maxOf(quarterStart, config.reportingStartDate)
    val quarterEnd = quarterStart.plusMonths(3).minusDays(1)
    val endDate = config.reportingEndDate?.let { minOf(quarterEnd, it) } ?: quarterEnd
    if (!endDate.isAfter(startDate)) {
      return null
    }
    val quarter =
        when (quarterStart.monthValue) {
          1 -> ReportQuarter.Q1
          4 -> ReportQuarter.Q2
          7 -> ReportQuarter.Q3
          else -> ReportQuarter.Q4
        }
    val now = clock.instant()

    return ReportsRow(
        configId = config.id,
        createdBy = systemUser.userId,
        createdTime = now,
        endDate = endDate,
        modifiedBy = systemUser.userId,
        modifiedTime = now,
        projectId = config.projectId,
        reportQuarterId = quarter,
        startDate = startDate,
        statusId = ReportStatus.NotSubmitted,
    )
  }

  private fun validateReportingRange(
      startDate: LocalDate,
      endDate: LocalDate?,
      targetPlanningMethod: ReportTargetPlanningMethod,
  ) {
    if (endDate == null && targetPlanningMethod == ReportTargetPlanningMethod.EndDate) {
      throw IllegalArgumentException("Reporting end date is required for End Date planning.")
    }
    if (endDate != null) {
      if (!endDate.isAfter(startDate)) {
        throw IllegalArgumentException("Reporting end date must be after reporting start date.")
      }
      if (endDate.isAfter(startDate.plusYears(100))) {
        throw IllegalArgumentException(
            "Reporting end date cannot be more than 100 years after the start date."
        )
      }
    }
    if (
        startDate == getStartOfReportingPeriod(startDate).plusMonths(3).minusDays(1) ||
            (endDate != null && endDate == getStartOfReportingPeriod(endDate))
    ) {
      throw IllegalArgumentException("A reporting period must contain at least two days.")
    }
  }

  private fun updateReportRows(
      config: ExistingProjectReportConfigModel,
  ) {
    val existingReports = reportsDao.fetchByConfigId(config.id).sortedBy { it.startDate }
    val quarterStarts =
        existingReports.map { getStartOfReportingPeriod(it.startDate!!) } +
            quarterStartsForConfig(config)
    val newReportRows = quarterStarts.distinct().sorted().mapNotNull { createReportRow(config, it) }

    if (existingReports.isEmpty()) {
      reportsDao.insert(newReportRows)
      return
    }

    if (newReportRows.isEmpty()) {
      reportsDao.update(
          existingReports
              .filter { it.statusId != ReportStatus.NotNeeded }
              .map {
                it.copy(
                    statusId = ReportStatus.NotNeeded,
                    modifiedBy = systemUser.userId,
                    modifiedTime = clock.instant(),
                    submittedBy = null,
                    submittedTime = null,
                )
              }
      )
      return
    }

    // These are the types of updates that may be required
    // 1) Determine the existing reports that need to be archived
    // 2) Determine the existing reports that need to be un-archived
    // 3) Determine report rows that need to be added
    // 4) Determine reports that need dates to be updated

    val existingReportIterator = existingReports.iterator()
    val desiredReportIterator = newReportRows.iterator()

    val reportRowsToAdd = mutableListOf<ReportsRow>()
    val reportRowsToUpdate = mutableListOf<ReportsRow>()

    // Use two pointers to iterate existing reports and the desired reports
    // Both iterators should already be sorted by reporting dates
    var existingReport = existingReportIterator.next()
    var desiredReportRow = desiredReportIterator.next()

    while (true) {
      if (existingReport.endDate!!.isBefore(desiredReportRow.startDate!!)) {
        // If the existing report date is before the new report date, archive it
        if (existingReport.statusId != ReportStatus.NotNeeded) {
          reportRowsToUpdate.add(
              existingReport.copy(
                  statusId = ReportStatus.NotNeeded,
                  modifiedBy = systemUser.userId,
                  modifiedTime = clock.instant(),
                  submittedBy = null,
                  submittedTime = null,
              )
          )
        }

        if (existingReportIterator.hasNext()) {
          existingReport = existingReportIterator.next()
        } else {
          reportRowsToAdd.add(desiredReportRow)
          break
        }
      } else if (desiredReportRow.endDate!!.isBefore(existingReport.startDate)) {
        // If the new report date is before the existing report date, this report needs to be added
        reportRowsToAdd.add(desiredReportRow)
        if (desiredReportIterator.hasNext()) {
          desiredReportRow = desiredReportIterator.next()
        } else {
          reportRowsToUpdate.add(
              existingReport.copy(
                  statusId = ReportStatus.NotNeeded,
                  modifiedBy = systemUser.userId,
                  modifiedTime = clock.instant(),
                  submittedBy = null,
                  submittedTime = null,
              )
          )
          break
        }
      } else {
        // If the report dates overlap, they point to the same reporting period. Update the
        // existing report dates to match the desired report dates, and un-archive. Reset
        // notifications to allow for notifications again.
        if (
            existingReport.startDate != desiredReportRow.startDate!! ||
                existingReport.endDate != desiredReportRow.endDate!! ||
                existingReport.statusId == ReportStatus.NotNeeded
        ) {
          reportRowsToUpdate.add(
              existingReport.copy(
                  statusId = ReportStatus.NotSubmitted,
                  startDate = desiredReportRow.startDate!!,
                  endDate = desiredReportRow.endDate!!,
                  modifiedBy = systemUser.userId,
                  modifiedTime = clock.instant(),
                  submittedBy = null,
                  submittedTime = null,
                  upcomingNotificationSentTime = null,
              )
          )
        }

        if (existingReportIterator.hasNext() && desiredReportIterator.hasNext()) {
          existingReport = existingReportIterator.next()
          desiredReportRow = desiredReportIterator.next()
        } else {
          break
        }
      }
    }

    // Mark any unmatched existing reports to be removed. These are past the last desired report
    reportRowsToUpdate.addAll(
        existingReportIterator
            .asSequence()
            .filter { it.statusId != ReportStatus.NotNeeded }
            .map { it.copy(statusId = ReportStatus.NotNeeded) }
    )

    // Mark any unmatched new reports to be added
    reportRowsToAdd.addAll(desiredReportIterator.asSequence())

    dslContext.transaction { _ ->
      reportsDao.insert(reportRowsToAdd)
      reportsDao.update(reportRowsToUpdate)
    }
  }

  private fun fetchByCondition(
      condition: Condition,
      includeIndicators: Boolean = false,
  ): List<ReportModel> {
    val projectIndicatorsField =
        if (includeIndicators) {
          projectIndicatorsMultiset()
        } else {
          null
        }

    val commonIndicatorsField =
        if (includeIndicators) {
          commonIndicatorsMultiset()
        } else {
          null
        }

    val autoCalculatedIndicatorsField =
        if (includeIndicators) {
          autoCalculatedIndicatorsMultiset()
        } else {
          null
        }

    val usersField = reportUsersMultiset()

    val reports =
        dslContext
            .select(
                REPORTS.asterisk(),
                PROJECT_ACCELERATOR_DETAILS.DEAL_NAME,
                achievementsMultiset,
                challengesMultiset,
                photosMultiset,
                usersField,
                projectIndicatorsField,
                commonIndicatorsField,
                autoCalculatedIndicatorsField,
            )
            .from(REPORTS)
            .leftJoin(PROJECT_ACCELERATOR_DETAILS)
            .on(REPORTS.PROJECT_ID.eq(PROJECT_ACCELERATOR_DETAILS.PROJECT_ID))
            .where(condition)
            .orderBy(REPORTS.START_DATE.desc())
            .fetch {
              ReportModel.of(
                  record = it,
                  achievementsField = achievementsMultiset,
                  challengesField = challengesMultiset,
                  photosField = photosMultiset,
                  usersField = usersField,
                  projectIndicatorsField = projectIndicatorsField,
                  commonIndicatorsField = commonIndicatorsField,
                  autoCalculatedIndicatorsField = autoCalculatedIndicatorsField,
              )
            }
            .filter { currentUser().canReadReport(it.id) }

    // Post-process survival rate indicators
    if (includeIndicators) {
      return reports.map { report ->
        val survivalRateIndicator =
            report.autoCalculatedIndicators.find {
              it.indicator == AutoCalculatedIndicator.SurvivalRate
            }
        // only calculate if systemValue is 0 from the jOOQ
        if (survivalRateIndicator != null && survivalRateIndicator.entry.systemTime == null) {
          val calculatedSurvivalRate = calculateSurvivalRateForReport(report.id)
          val updatedIndicators =
              report.autoCalculatedIndicators.map { indicator ->
                if (indicator.indicator == AutoCalculatedIndicator.SurvivalRate) {
                  indicator.copy(entry = indicator.entry.copy(systemValue = calculatedSurvivalRate))
                } else {
                  indicator
                }
              }
          report.copy(autoCalculatedIndicators = updatedIndicators)
        } else {
          report
        }
      }
    }

    return reports
  }

  private fun fetchConfigsByCondition(
      condition: Condition,
      lockConfigs: Boolean = false,
  ): List<ExistingProjectReportConfigModel> {
    return with(PROJECT_REPORT_CONFIGS) {
      val query =
          dslContext
              .select(asterisk(), PROJECT_ACCELERATOR_DETAILS.LOGFRAME_URL)
              .from(this)
              .leftJoin(PROJECT_ACCELERATOR_DETAILS)
              .on(PROJECT_ACCELERATOR_DETAILS.PROJECT_ID.eq(PROJECT_ID))
              .where(condition)
      val result = if (lockConfigs) query.orderBy(ID).forNoKeyUpdate().of(this) else query
      result.fetch { ExistingProjectReportConfigModel.of(it) }
    }
  }

  private fun updateConfigByCondition(
      condition: Condition,
      startDate: LocalDate,
      endDate: LocalDate?,
      targetPlanningMethod: ReportTargetPlanningMethod,
  ): Int = dslContext.transactionResult { _ ->
    val lastSubmittedEndDate =
        dslContext
            .select(DSL.max(REPORTS.END_DATE))
            .from(REPORTS)
            .where(
                REPORTS.CONFIG_ID.`in`(
                    dslContext
                        .select(PROJECT_REPORT_CONFIGS.ID)
                        .from(PROJECT_REPORT_CONFIGS)
                        .where(condition)
                )
            )
            .and(REPORTS.STATUS_ID.`in`(ReportModel.submittedStatuses))
            .fetchSingle()
            .value1()
    if (endDate != null && lastSubmittedEndDate != null && endDate.isBefore(lastSubmittedEndDate)) {
      throw IllegalArgumentException(
          "End date can't be before $lastSubmittedEndDate, because reports up to that date have already been submitted."
      )
    }

    val updated =
        with(PROJECT_REPORT_CONFIGS) {
          dslContext
              .update(this)
              .set(REPORTING_START_DATE, startDate)
              .set(REPORTING_END_DATE, endDate)
              .set(TARGET_PLANNING_METHOD_ID, targetPlanningMethod)
              .where(condition)
              .execute()
        }

    fetchConfigsByCondition(condition).forEach { updateReportRows(it) }

    updated
  }

  private fun <R : Record> mergeReportAchievements(
      table: Table<R>,
      reportId: ReportId,
      achievements: List<String>,
  ) {
    val reportIdField =
        table.field("report_id", SQLDataType.BIGINT.asConvertedDataType(ReportIdConverter()))!!
    val positionField = table.field("position", Int::class.java)!!
    val achievementField = table.field("achievement", String::class.java)!!

    dslContext.transaction { _ ->
      if (achievements.isNotEmpty()) {
        var insertQuery =
            dslContext.insertInto(table, reportIdField, positionField, achievementField)

        achievements.forEachIndexed { index, achievement ->
          insertQuery = insertQuery.values(reportId, index, achievement)
        }

        insertQuery.onConflict(reportIdField, positionField).doUpdate().setAllToExcluded().execute()
      }

      dslContext
          .deleteFrom(table)
          .where(reportIdField.eq(reportId))
          .and(positionField.ge(achievements.size))
          .execute()
    }
  }

  private fun <R : Record> mergeReportChallenges(
      table: Table<R>,
      reportId: ReportId,
      challenges: List<ReportChallengeModel>,
  ) {
    val reportIdField =
        table.field("report_id", SQLDataType.BIGINT.asConvertedDataType(ReportIdConverter()))!!
    val positionField = table.field("position", Int::class.java)!!
    val challengeField = table.field("challenge", String::class.java)!!
    val mitigationPlanField = table.field("mitigation_plan", String::class.java)!!

    dslContext.transaction { _ ->
      if (challenges.isNotEmpty()) {
        var insertQuery =
            dslContext.insertInto(
                table,
                reportIdField,
                positionField,
                challengeField,
                mitigationPlanField,
            )

        challenges.forEachIndexed { index, model ->
          insertQuery = insertQuery.values(reportId, index, model.challenge, model.mitigationPlan)
        }

        insertQuery.onConflict(reportIdField, positionField).doUpdate().setAllToExcluded().execute()
      }

      dslContext
          .deleteFrom(table)
          .where(reportIdField.eq(reportId))
          .and(positionField.ge(challenges.size))
          .execute()
    }
  }

  private fun updateProjectLogframeUrl(
      projectId: ProjectId,
      logframeUrl: URI?,
  ) {
    with(PROJECT_ACCELERATOR_DETAILS) {
      if (logframeUrl == null || logframeUrl.toString().isBlank()) {
        dslContext.update(this).setNull(LOGFRAME_URL).where(PROJECT_ID.eq(projectId)).execute()
        return
      }

      val isReportingPartner = ParentFetcher.reportingPartnerCondition
      val project =
          dslContext
              .select(isReportingPartner)
              .from(PROJECTS)
              .leftJoin(this)
              .on(PROJECT_ID.eq(PROJECTS.ID))
              .where(PROJECTS.ID.eq(projectId))
              .and(isReportingPartner.or(LOGFRAME_URL.eq(logframeUrl)))
              .fetchOne()
      requireNotNull(project) {
        "A Logframe and M&E Plan URL can only be set for a project in an Accelerator phase."
      }
      if (project.value1() != true) {
        return
      }

      dslContext
          .insertInto(this)
          .set(PROJECT_ID, projectId)
          .set(LOGFRAME_URL, logframeUrl)
          .onConflict(PROJECT_ID)
          .doUpdate()
          .set(LOGFRAME_URL, logframeUrl)
          .execute()
    }
  }

  private fun <ID : Any> upsertReportIndicators(
      reportId: ReportId,
      indicatorIdField: TableField<*, ID?>,
      entries: Map<ID, ReportIndicatorEntryModel>,
      updateProgressNotes: Boolean,
  ): Int {
    if (entries.isEmpty()) {
      return 0
    }

    val table = indicatorIdField.table!!
    val reportIdField =
        table.field("report_id", SQLDataType.BIGINT.asConvertedDataType(ReportIdConverter()))!!
    val valueField = table.field("value", BigDecimal::class.java)!!
    val projectsCommentsField = table.field("projects_comments", String::class.java)!!
    val progressNotesField = table.field("progress_notes", String::class.java)
    val supportingDocumentUrlField =
        table.field(
            "supporting_document_url",
            REPORT_COMMON_INDICATORS.SUPPORTING_DOCUMENT_URL.dataType,
        )!!
    val statusField =
        table.field(
            "status_id",
            SQLDataType.INTEGER.asConvertedDataType(ReportIndicatorStatusConverter()),
        )!!
    val modifiedByField =
        table.field("modified_by", SQLDataType.BIGINT.asConvertedDataType(UserIdConverter()))
    val modifiedTimeField = table.field("modified_time", Instant::class.java)

    val insertQuery =
        entries.entries.fold(null as InsertSetMoreStep<*>?) { q, (indicatorId, entry) ->
          (q?.newRecord() ?: dslContext.insertInto(table))
              .set(reportIdField, reportId)
              .set(indicatorIdField, indicatorId)
              .set(valueField, entry.value)
              .set(projectsCommentsField, entry.projectsComments)
              .set(supportingDocumentUrlField, entry.supportingDocumentUrl)
              .set(statusField, entry.status)
              .letIfNotNull(modifiedByField) { query, field ->
                query.set(field, currentUser().userId)
              }
              .letIfNotNull(modifiedTimeField) { query, field ->
                query.set(field, clock.instant())
              }
              .letIfNotNull(progressNotesField?.takeIf { updateProgressNotes }) { query, field ->
                query.set(field, entry.progressNotes)
              }
        }!!

    val rowsUpdated =
        insertQuery
            .onConflict(reportIdField, indicatorIdField)
            .doUpdate()
            .setAllToExcluded()
            .execute()

    return rowsUpdated
  }

  private fun <ID : Any> publishReportIndicators(
      reportId: ReportId,
      indicatorIdField: TableField<*, ID?>,
      entries: Map<ID, ReportIndicatorEntryModel>,
  ) {
    val table = indicatorIdField.table!!
    val reportIdField =
        table.field("report_id", SQLDataType.BIGINT.asConvertedDataType(ReportIdConverter()))!!

    dslContext.transaction { _ ->
      // Insert all entries
      upsertReportIndicators(reportId, indicatorIdField, entries, true)

      // Delete any entries that are not publishable
      dslContext
          .deleteFrom(table)
          .where(reportIdField.eq(reportId))
          .and(indicatorIdField.notIn(entries.keys))
          .execute()
    }
  }

  private fun <ID : Any> publishIndicatorBaselineTargets(
      projectId: ProjectId,
      publishedIndicatorIdField: TableField<*, ID?>,
      unpublishedIndicatorIdField: TableField<*, ID?>,
      indicatorIdField: TableField<*, ID?>,
  ) {
    val publishedTable = publishedIndicatorIdField.table!!
    val publishedProjectIdField =
        publishedTable.field(
            "project_id",
            SQLDataType.BIGINT.asConvertedDataType(ProjectIdConverter()),
        )!!
    val unpublishedTable = unpublishedIndicatorIdField.table!!
    val unpublishedProjectIdField =
        unpublishedTable.field(
            "project_id",
            SQLDataType.BIGINT.asConvertedDataType(ProjectIdConverter()),
        )!!
    val unpublishedBaselineField = unpublishedTable.field("baseline", SQLDataType.NUMERIC)!!
    val unpublishedEndTargetField = unpublishedTable.field("end_target", SQLDataType.NUMERIC)!!
    val indicatorTable = indicatorIdField.table!!
    val isPublishableField = indicatorTable.field("is_publishable", Boolean::class.java)!!
    val activeField = indicatorTable.field("active", Boolean::class.java)!!
    val indicatorProjectIdField =
        indicatorTable.field("project_id", unpublishedProjectIdField.dataType)!!

    dslContext.transaction { _ ->
      dslContext
          .insertInto(publishedTable)
          .select(
              DSL.select(
                      unpublishedProjectIdField,
                      unpublishedIndicatorIdField,
                      unpublishedBaselineField,
                      unpublishedEndTargetField,
                  )
                  .from(unpublishedTable)
                  .join(indicatorTable)
                  .on(indicatorIdField.eq(unpublishedIndicatorIdField))
                  .where(unpublishedProjectIdField.eq(projectId))
                  .and(isPublishableField.isTrue)
                  .and(activeField.isTrue)
                  .and(indicatorProjectIdField.eq(projectId)),
          )
          .onConflict(publishedProjectIdField, publishedIndicatorIdField)
          .doUpdate()
          .setAllToExcluded()
          .execute()
    }
  }

  private fun <ID : Any> publishReportIndicatorTargets(
      projectId: ProjectId,
      year: Int,
      indicatorIdField: TableField<*, ID?>,
      targets: Map<ID, BigDecimal?>,
  ) {
    if (targets.isEmpty()) {
      return
    }

    val table = indicatorIdField.table!!
    val projectIdField =
        table.field("project_id", SQLDataType.BIGINT.asConvertedDataType(ProjectIdConverter()))!!
    val yearField = table.field("year", Int::class.java)!!
    val targetField = table.field("target", BigDecimal::class.java)!!

    val insertQuery =
        targets.entries.fold(null as InsertSetMoreStep<*>?) { query, (indicatorId, target) ->
          (query?.newRecord() ?: dslContext.insertInto(table))
              .set(projectIdField, projectId)
              .set(indicatorIdField, indicatorId)
              .set(yearField, year)
              .set(targetField, target)
        }!!

    insertQuery
        .onConflict(projectIdField, indicatorIdField, yearField)
        .doUpdate()
        .setAllToExcluded()
        .execute()
  }

  private fun publishReportPhotos(
      reportId: ReportId,
      photos: List<ReportPhotoModel>,
  ) {
    if (photos.isNotEmpty()) {
      var insertQuery =
          dslContext.insertInto(
              PUBLISHED_REPORT_PHOTOS,
              PUBLISHED_REPORT_PHOTOS.REPORT_ID,
              PUBLISHED_REPORT_PHOTOS.FILE_ID,
              PUBLISHED_REPORT_PHOTOS.CAPTION,
          )

      photos.forEach { photo ->
        insertQuery = insertQuery.values(reportId, photo.fileId, photo.caption)
      }

      insertQuery.onConflict().doUpdate().setAllToExcluded().execute()
    }
  }

  private fun updateReportAutoCalculatedIndicatorWithTerrawareData(
      reportId: ReportId,
      indicators: Collection<AutoCalculatedIndicator>,
  ): Int {
    if (indicators.isEmpty()) {
      return 0
    }

    val survivalRate =
        if (indicators.contains(AutoCalculatedIndicator.SurvivalRate)) {
          calculateSurvivalRateForReport(reportId)
        } else {
          null
        }

    // If the report is not submitted, set the system value to null.
    val systemValueField =
        DSL.`when`(
                REPORTS.STATUS_ID.`in`(ReportModel.submittedStatuses),
                DSL.`when`(
                        AUTO_CALCULATED_INDICATORS.ID.eq(AutoCalculatedIndicator.SurvivalRate),
                        survivalRate,
                    )
                    .else_(systemTerrawareValueField),
            )
            .else_(DSL.value(null, REPORT_AUTO_CALCULATED_INDICATORS.SYSTEM_VALUE))
    val systemTimeField =
        DSL.`when`(
                REPORTS.STATUS_ID.`in`(ReportModel.submittedStatuses),
                DSL.value(clock.instant()),
            )
            .else_(DSL.value(null, REPORT_AUTO_CALCULATED_INDICATORS.SYSTEM_TIME))

    return with(REPORT_AUTO_CALCULATED_INDICATORS) {
      dslContext
          .insertInto(
              this,
              REPORT_ID,
              AUTO_CALCULATED_INDICATOR_ID,
              SYSTEM_VALUE,
              SYSTEM_TIME,
              OVERRIDE_VALUE,
              MODIFIED_BY,
              MODIFIED_TIME,
          )
          .select(
              DSL.select(
                      REPORTS.ID,
                      AUTO_CALCULATED_INDICATORS.ID,
                      systemValueField,
                      systemTimeField,
                      DSL.value(null, OVERRIDE_VALUE),
                      DSL.value(currentUser().userId),
                      DSL.value(clock.instant()),
                  )
                  .from(AUTO_CALCULATED_INDICATORS)
                  .join(REPORTS)
                  .on(REPORTS.ID.eq(reportId))
                  .where(AUTO_CALCULATED_INDICATORS.ID.`in`(indicators))
          )
          .onConflict(REPORT_ID, AUTO_CALCULATED_INDICATOR_ID)
          .doUpdate()
          .setAllToExcluded()
          .execute()
    }
  }

  private fun upsertReportCommonIndicators(
      reportId: ReportId,
      entries: Map<CommonIndicatorId, ReportIndicatorEntryModel>,
      updateProgressNotes: Boolean,
  ) =
      upsertReportIndicators(
          reportId = reportId,
          indicatorIdField = REPORT_COMMON_INDICATORS.COMMON_INDICATOR_ID,
          entries = entries,
          updateProgressNotes = updateProgressNotes,
      )

  private fun upsertReportAutoCalculatedIndicators(
      reportId: ReportId,
      entries: Map<AutoCalculatedIndicator, ReportIndicatorEntryModel>,
      updateProgressNotes: Boolean,
  ): Int {
    if (entries.isEmpty()) {
      return 0
    }

    val insertQuery =
        entries.entries.fold(null as InsertSetMoreStep<ReportAutoCalculatedIndicatorsRecord>?) {
            query,
            (indicatorId, entry) ->
          (query?.newRecord() ?: dslContext.insertInto(REPORT_AUTO_CALCULATED_INDICATORS))
              .set(REPORT_AUTO_CALCULATED_INDICATORS.REPORT_ID, reportId)
              .set(REPORT_AUTO_CALCULATED_INDICATORS.AUTO_CALCULATED_INDICATOR_ID, indicatorId)
              .set(
                  REPORT_AUTO_CALCULATED_INDICATORS.PROJECTS_COMMENTS,
                  entry.projectsComments,
              )
              .set(
                  REPORT_AUTO_CALCULATED_INDICATORS.SUPPORTING_DOCUMENT_URL,
                  entry.supportingDocumentUrl,
              )
              .set(REPORT_AUTO_CALCULATED_INDICATORS.STATUS_ID, entry.status)
              .set(REPORT_AUTO_CALCULATED_INDICATORS.MODIFIED_BY, currentUser().userId)
              .set(REPORT_AUTO_CALCULATED_INDICATORS.MODIFIED_TIME, clock.instant())
              .letIf(updateProgressNotes) {
                it.set(REPORT_AUTO_CALCULATED_INDICATORS.OVERRIDE_VALUE, entry.value)
                    .set(REPORT_AUTO_CALCULATED_INDICATORS.PROGRESS_NOTES, entry.progressNotes)
              }
        }!!

    val rowsUpdated =
        insertQuery
            .onConflict(
                REPORT_AUTO_CALCULATED_INDICATORS.REPORT_ID,
                REPORT_AUTO_CALCULATED_INDICATORS.AUTO_CALCULATED_INDICATOR_ID,
            )
            .doUpdate()
            .setAllToExcluded()
            .execute()

    return rowsUpdated
  }

  private fun upsertReportProjectIndicators(
      reportId: ReportId,
      entries: Map<ProjectIndicatorId, ReportIndicatorEntryModel>,
      updateProgressNotes: Boolean,
  ) =
      upsertReportIndicators(
          reportId = reportId,
          indicatorIdField = REPORT_PROJECT_INDICATORS.PROJECT_INDICATOR_ID,
          entries = entries,
          updateProgressNotes = updateProgressNotes,
      )

  private fun updateReportModifiedTime(reportId: ReportId) {
    dslContext
        .update(REPORTS)
        .set(REPORTS.MODIFIED_BY, currentUser().userId)
        .set(REPORTS.MODIFIED_TIME, clock.instant())
        .where(REPORTS.ID.eq(reportId))
        .execute()
  }

  private val achievementsMultiset: Field<List<String>> =
      DSL.multiset(
              DSL.select(REPORT_ACHIEVEMENTS.ACHIEVEMENT)
                  .from(REPORT_ACHIEVEMENTS)
                  .where(REPORT_ACHIEVEMENTS.REPORT_ID.eq(REPORTS.ID))
                  .orderBy(REPORT_ACHIEVEMENTS.POSITION)
          )
          .convertFrom { results ->
            results.map { it[REPORT_ACHIEVEMENTS.ACHIEVEMENT.asNonNullable()] }
          }

  private val challengesMultiset: Field<List<ReportChallengeModel>> =
      DSL.multiset(
              DSL.select(REPORT_CHALLENGES.CHALLENGE, REPORT_CHALLENGES.MITIGATION_PLAN)
                  .from(REPORT_CHALLENGES)
                  .where(REPORT_CHALLENGES.REPORT_ID.eq(REPORTS.ID))
                  .orderBy(REPORT_CHALLENGES.POSITION)
          )
          .convertFrom { results -> results.map { ReportChallengeModel.of(it) } }

  private fun commonIndicatorsMultiset(): Field<List<ReportCommonIndicatorModel>> {
    val reportsForSum = REPORTS.`as`("reportsForSum")
    val sumAtPreviousYearEnd =
        DSL.`when`(
            COMMON_INDICATORS.CLASS_ID.eq(IndicatorClass.LifetimeCumulative),
            DSL.select(DSL.sum(REPORT_COMMON_INDICATORS.VALUE))
                .from(REPORT_COMMON_INDICATORS)
                .join(reportsForSum)
                .on(reportsForSum.ID.eq(REPORT_COMMON_INDICATORS.REPORT_ID))
                .where(DSL.year(reportsForSum.END_DATE).lt(DSL.year(REPORTS.END_DATE)))
                .and(reportsForSum.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                .and(REPORT_COMMON_INDICATORS.COMMON_INDICATOR_ID.eq(COMMON_INDICATORS.ID)),
        )

    val reportsForProgress = REPORTS.`as`("reportsForProgress")
    val rciForProgress = REPORT_COMMON_INDICATORS.`as`("rciForProgress")
    val currentYearProgressField: Field<List<CumulativeIndicatorProgressModel>> =
        DSL.`when`(
            COMMON_INDICATORS.CLASS_ID.`in`(CURRENT_YEAR_PROGRESS_INDICATOR_CLASSES),
            DSL.multiset(
                    DSL.select(
                            reportsForProgress.REPORT_QUARTER_ID,
                            rciForProgress.VALUE,
                        )
                        .from(rciForProgress)
                        .join(reportsForProgress)
                        .on(reportsForProgress.ID.eq(rciForProgress.REPORT_ID))
                        .where(DSL.year(reportsForProgress.END_DATE).eq(DSL.year(REPORTS.END_DATE)))
                        .and(reportsForProgress.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                        .and(rciForProgress.COMMON_INDICATOR_ID.eq(COMMON_INDICATORS.ID))
                        .and(rciForProgress.VALUE.isNotNull)
                        .and(reportsForProgress.REPORT_QUARTER_ID.le(REPORTS.REPORT_QUARTER_ID))
                        .orderBy(reportsForProgress.REPORT_QUARTER_ID)
                )
                .convertFrom { results ->
                  results.map { record ->
                    CumulativeIndicatorProgressModel(
                        quarter = record[reportsForProgress.REPORT_QUARTER_ID]!!,
                        value = record[rciForProgress.VALUE]!!,
                    )
                  }
                },
        )

    return DSL.multiset(
            DSL.select(
                    COMMON_INDICATORS.asterisk(),
                    PROJECT_COMMON_INDICATORS.asterisk(),
                    REPORT_COMMON_INDICATORS.asterisk(),
                    REPORT_COMMON_INDICATOR_TARGETS.TARGET,
                    COMMON_INDICATOR_TARGETS.asterisk(),
                    sumAtPreviousYearEnd,
                    currentYearProgressField,
                )
                .from(COMMON_INDICATORS)
                .join(PROJECT_COMMON_INDICATORS)
                .on(PROJECT_COMMON_INDICATORS.COMMON_INDICATOR_ID.eq(COMMON_INDICATORS.ID))
                .and(PROJECT_COMMON_INDICATORS.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                .leftJoin(REPORT_COMMON_INDICATORS)
                .on(COMMON_INDICATORS.ID.eq(REPORT_COMMON_INDICATORS.COMMON_INDICATOR_ID))
                .and(REPORTS.ID.eq(REPORT_COMMON_INDICATORS.REPORT_ID))
                .leftJoin(REPORT_COMMON_INDICATOR_TARGETS)
                .on(REPORT_COMMON_INDICATOR_TARGETS.COMMON_INDICATOR_ID.eq(COMMON_INDICATORS.ID))
                .and(REPORT_COMMON_INDICATOR_TARGETS.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                .and(REPORT_COMMON_INDICATOR_TARGETS.YEAR.eq(DSL.year(REPORTS.END_DATE)))
                .leftJoin(COMMON_INDICATOR_TARGETS)
                .on(
                    COMMON_INDICATOR_TARGETS.COMMON_INDICATOR_ID.eq(COMMON_INDICATORS.ID)
                        .and(COMMON_INDICATOR_TARGETS.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                )
                .where(PROJECT_COMMON_INDICATORS.ACTIVE.isTrue)
                .orderBy(PROJECT_COMMON_INDICATORS.REF_ID.asc().nullsLast(), COMMON_INDICATORS.ID)
        )
        .convertFrom { results ->
          results.map {
            ReportCommonIndicatorModel.of(it, sumAtPreviousYearEnd, currentYearProgressField)
          }
        }
  }

  private val photosMultiset: Field<List<ReportPhotoModel>> =
      DSL.multiset(
              DSL.select(
                      REPORT_PHOTOS.CAPTION,
                      REPORT_PHOTOS.FILE_ID,
                  )
                  .from(REPORT_PHOTOS)
                  .where(REPORT_PHOTOS.REPORT_ID.eq(REPORTS.ID))
                  .and(REPORT_PHOTOS.DELETED.isFalse)
                  .orderBy(REPORT_PHOTOS.FILE_ID)
          )
          .convertFrom { results -> results.map { ReportPhotoModel.of(it) } }

  private fun projectIndicatorsMultiset(): Field<List<ReportProjectIndicatorModel>> {
    val reportsForSum = REPORTS.`as`("reportsForSum")
    val sumAtPreviousYearEnd =
        DSL.`when`(
            PROJECT_INDICATORS.CLASS_ID.eq(IndicatorClass.LifetimeCumulative),
            DSL.select(DSL.sum(REPORT_PROJECT_INDICATORS.VALUE))
                .from(REPORT_PROJECT_INDICATORS)
                .join(reportsForSum)
                .on(reportsForSum.ID.eq(REPORT_PROJECT_INDICATORS.REPORT_ID))
                .where(DSL.year(reportsForSum.END_DATE).lt(DSL.year(REPORTS.END_DATE)))
                .and(reportsForSum.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                .and(REPORT_PROJECT_INDICATORS.PROJECT_INDICATOR_ID.eq(PROJECT_INDICATORS.ID)),
        )

    val reportsForProgress = REPORTS.`as`("reportsForProgress")
    val rpiForProgress = REPORT_PROJECT_INDICATORS.`as`("rpiForProgress")
    val currentYearProgressField: Field<List<CumulativeIndicatorProgressModel>> =
        DSL.`when`(
            PROJECT_INDICATORS.CLASS_ID.`in`(CURRENT_YEAR_PROGRESS_INDICATOR_CLASSES),
            DSL.multiset(
                    DSL.select(
                            reportsForProgress.REPORT_QUARTER_ID,
                            rpiForProgress.VALUE,
                        )
                        .from(rpiForProgress)
                        .join(reportsForProgress)
                        .on(reportsForProgress.ID.eq(rpiForProgress.REPORT_ID))
                        .where(DSL.year(reportsForProgress.END_DATE).eq(DSL.year(REPORTS.END_DATE)))
                        .and(reportsForProgress.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                        .and(rpiForProgress.PROJECT_INDICATOR_ID.eq(PROJECT_INDICATORS.ID))
                        .and(rpiForProgress.VALUE.isNotNull)
                        .and(reportsForProgress.REPORT_QUARTER_ID.le(REPORTS.REPORT_QUARTER_ID))
                        .orderBy(reportsForProgress.REPORT_QUARTER_ID)
                )
                .convertFrom { results ->
                  results.map { record ->
                    CumulativeIndicatorProgressModel(
                        quarter = record[reportsForProgress.REPORT_QUARTER_ID]!!,
                        value = record[rpiForProgress.VALUE]!!,
                    )
                  }
                },
        )

    return DSL.multiset(
            DSL.select(
                    PROJECT_INDICATORS.asterisk(),
                    REPORT_PROJECT_INDICATORS.asterisk(),
                    REPORT_PROJECT_INDICATOR_TARGETS.TARGET,
                    PROJECT_INDICATOR_TARGETS.asterisk(),
                    sumAtPreviousYearEnd,
                    currentYearProgressField,
                )
                .from(PROJECT_INDICATORS)
                .leftJoin(REPORT_PROJECT_INDICATORS)
                .on(PROJECT_INDICATORS.ID.eq(REPORT_PROJECT_INDICATORS.PROJECT_INDICATOR_ID))
                .and(REPORTS.ID.eq(REPORT_PROJECT_INDICATORS.REPORT_ID))
                .leftJoin(REPORT_PROJECT_INDICATOR_TARGETS)
                .on(REPORT_PROJECT_INDICATOR_TARGETS.PROJECT_INDICATOR_ID.eq(PROJECT_INDICATORS.ID))
                .and(REPORT_PROJECT_INDICATOR_TARGETS.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                .and(REPORT_PROJECT_INDICATOR_TARGETS.YEAR.eq(DSL.year(REPORTS.END_DATE)))
                .leftJoin(PROJECT_INDICATOR_TARGETS)
                .on(
                    PROJECT_INDICATOR_TARGETS.PROJECT_INDICATOR_ID.eq(PROJECT_INDICATORS.ID)
                        .and(PROJECT_INDICATOR_TARGETS.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                )
                .where(PROJECT_INDICATORS.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                .and(PROJECT_INDICATORS.ACTIVE.isTrue)
                .orderBy(PROJECT_INDICATORS.REF_ID.asc().nullsLast(), PROJECT_INDICATORS.ID)
        )
        .convertFrom { results ->
          results.map {
            ReportProjectIndicatorModel.of(it, sumAtPreviousYearEnd, currentYearProgressField)
          }
        }
  }

  private fun userIsInSameOrg() =
      with(ORGANIZATION_USERS) {
        DSL.field(
            if (currentUser() is SystemUser) {
              DSL.falseCondition()
            } else {
              DSL.exists(
                  DSL.selectOne()
                      .from(ORGANIZATION_USERS)
                      .where(USER_ID.eq(USERS.ID))
                      .and(ORGANIZATION_ID.`in`(currentUser().organizationRoles.keys))
              )
            }
        )
      }

  private fun reportUsersMultiset(): Field<Map<UserId, SimpleUserModel>> {
    val sameOrgField = userIsInSameOrg()
    return with(USERS) {
      DSL.multiset(
              DSL.selectDistinct(
                      ID,
                      FIRST_NAME,
                      LAST_NAME,
                      EMAIL,
                      sameOrgField,
                      DELETED_TIME,
                  )
                  .from(USERS)
                  .where(ID.`in`(REPORTS.CREATED_BY, REPORTS.MODIFIED_BY, REPORTS.SUBMITTED_BY))
          )
          .convertFrom { results ->
            results
                .map {
                  SimpleUserModel.create(
                      it[ID.asNonNullable()],
                      it[FIRST_NAME],
                      it[LAST_NAME],
                      it[EMAIL.asNonNullable()],
                      it[sameOrgField],
                      it[DELETED_TIME] != null,
                      messages,
                  )
                }
                .associateBy { it.userId }
          }
    }
  }

  private fun timestampToLocalDateField(
      timestampField: Field<Instant?>,
      timezoneField: Field<ZoneId>,
  ): Field<LocalDate> {
    // https://github.com/jOOQ/jOOQ/issues/7238
    return DSL.field(
        "({0}) AT TIME ZONE ({1})",
        LocalDate::class.java,
        timestampField,
        timezoneField,
    )
  }

  // Timezone for a planting site. Defaults to planting site, then organization, then UTC
  private fun plantingSiteTimeZoneField(
      plantingSiteIdField: Field<PlantingSiteId?>
  ): Field<ZoneId> {
    return DSL.field(
            DSL.select(
                    DSL.coalesce(
                        PLANTING_SITES.TIME_ZONE,
                        ORGANIZATIONS.TIME_ZONE,
                        DSL.value("UTC"),
                    )
                )
                .from(PLANTING_SITES)
                .join(ORGANIZATIONS)
                .on(PLANTING_SITES.ORGANIZATION_ID.eq(ORGANIZATIONS.ID))
                .where(PLANTING_SITES.ID.eq(plantingSiteIdField))
        )
        .asNonNullable()
  }

  private val observationsInReportPeriod =
      DSL.select(OBSERVATIONS.ID)
          .distinctOn(OBSERVATIONS.PLANTING_SITE_ID)
          .from(OBSERVATIONS)
          .where(
              timestampToLocalDateField(
                      OBSERVATIONS.COMPLETED_TIME,
                      plantingSiteTimeZoneField(OBSERVATIONS.PLANTING_SITE_ID),
                  )
                  .le(REPORTS.END_DATE)
          )
          .and(OBSERVATIONS.plantingSites.PROJECT_ID.eq(REPORTS.PROJECT_ID))
          .and(OBSERVATIONS.IS_AD_HOC.isFalse)
          .and(OBSERVATIONS.OBSERVATION_TYPE_ID.eq(ObservationType.Monitoring))
          .orderBy(
              OBSERVATIONS.PLANTING_SITE_ID,
              OBSERVATIONS.COMPLETED_TIME.desc(),
          )

  /**
   * Calculates the area-weighted survival rate for all planting sites in the project within the
   * reporting period.
   *
   * The area-weighted survival rate is calculated from the stratum survival rates in the
   * `observation_stratum_results` table:
   *
   *     sum(observed_substratum_area x stratum_SR) over strata
   *       / sum(observed_substratum_area) over strata
   */
  private fun calculateSurvivalRateForReport(reportId: ReportId): BigDecimal? {
    val result =
        dslContext
            .select(
                DSL.sum(SUBSTRATUM_HISTORIES.AREA_HA.mul(OBSERVATION_STRATUM_RESULTS.SURVIVAL_RATE))
                    .`as`("numerator"),
                DSL.sum(SUBSTRATUM_HISTORIES.AREA_HA).`as`("denominator"),
            )
            .from(OBSERVATION_STRATUM_RESULTS)
            .join(OBSERVATION_SITE_RESULTS)
            .on(
                OBSERVATION_SITE_RESULTS.OBSERVATION_ID.eq(
                        OBSERVATION_STRATUM_RESULTS.OBSERVATION_ID
                    )
                    .and(OBSERVATION_SITE_RESULTS.SURVIVAL_RATE.isNotNull)
            )
            .join(STRATUM_HISTORIES)
            .on(STRATUM_HISTORIES.ID.eq(OBSERVATION_STRATUM_RESULTS.STRATUM_HISTORY_ID))
            .join(SUBSTRATUM_HISTORIES)
            .on(SUBSTRATUM_HISTORIES.STRATUM_HISTORY_ID.eq(STRATUM_HISTORIES.ID))
            .join(REPORTS)
            .on(REPORTS.ID.eq(reportId))
            .where(OBSERVATION_STRATUM_RESULTS.OBSERVATION_ID.`in`(observationsInReportPeriod))
            .and(OBSERVATION_STRATUM_RESULTS.SURVIVAL_RATE.isNotNull)
            .and(
                substratumObservedAtOrBefore(
                    SUBSTRATUM_HISTORIES.SUBSTRATUM_ID,
                    OBSERVATION_STRATUM_RESULTS.OBSERVATION_ID,
                )
            )
            .fetchOne()

    val numerator = result?.get("numerator", BigDecimal::class.java)
    val denominator = result?.get("denominator", BigDecimal::class.java)

    return if (numerator != null && denominator != null && denominator.signum() > 0) {
      numerator.divide(denominator, 0, RoundingMode.HALF_UP)
    } else {
      null
    }
  }

  private val withdrawnSeedlingsField =
      with(BATCH_WITHDRAWALS) {
        DSL.field(
            DSL.select(
                    DSL.sum(READY_QUANTITY_WITHDRAWN) +
                        DSL.sum(GERMINATING_QUANTITY_WITHDRAWN) +
                        DSL.sum(ACTIVE_GROWTH_QUANTITY_WITHDRAWN) +
                        DSL.sum(HARDENING_OFF_QUANTITY_WITHDRAWN)
                )
                .from(this)
                .join(WITHDRAWAL_SUMMARIES)
                .on(WITHDRAWAL_SUMMARIES.ID.eq(BATCH_WITHDRAWALS.WITHDRAWAL_ID))
                .where(BATCH_ID.eq(BATCHES.ID))
                .and(WITHDRAWAL_SUMMARIES.PURPOSE_ID.notEqual(WithdrawalPurpose.NurseryTransfer))
                .and(WITHDRAWAL_SUMMARIES.PURPOSE_ID.notEqual(WithdrawalPurpose.Undo))
                .and(WITHDRAWAL_SUMMARIES.UNDONE_BY_WITHDRAWAL_ID.isNull)
        )
      }

  private val seedlingsField =
      with(BATCHES) {
        DSL.field(
            DSL.select(
                    DSL.sum(
                        DSL.field(
                            DSL.select(DSL.sum(BATCH_STAGE_DETAILS.QUANTITY))
                                .from(BATCH_STAGE_DETAILS)
                                .where(BATCH_STAGE_DETAILS.BATCH_ID.eq(BATCHES.ID))
                        )
                    ) + DSL.coalesce(DSL.sum(withdrawnSeedlingsField), 0)
                )
                .from(this)
                .where(PROJECT_ID.eq(REPORTS.PROJECT_ID))
                .and(ADDED_DATE.between(REPORTS.START_DATE, REPORTS.END_DATE))
        )
      }

  private val seedsCollectedField =
      with(ACCESSIONS) {
        DSL.field(
            DSL.select(DSL.sum(EST_SEED_COUNT) + DSL.sum(TOTAL_WITHDRAWN_COUNT))
                .from(this)
                .where(PROJECT_ID.eq(REPORTS.PROJECT_ID))
                .and(COLLECTED_DATE.between(REPORTS.START_DATE, REPORTS.END_DATE))
        )
      }

  // For species, we total up the number of trees planted per species, and take only ones that are
  // greater than zero, to correctly take account of "Undone" plantings.
  private val speciesPlantedField =
      with(PLANTINGS) {
        DSL.field(
                DSL.select(DSL.count())
                    .from(
                        DSL.select(SPECIES_ID)
                            .from(this)
                            .join(DELIVERIES)
                            .on(DELIVERIES.ID.eq(DELIVERY_ID))
                            .join(WITHDRAWAL_SUMMARIES)
                            .on(WITHDRAWAL_SUMMARIES.ID.eq(DELIVERIES.WITHDRAWAL_ID))
                            .join(PLANTING_SITES)
                            .on(PLANTING_SITES.ID.eq(PLANTING_SITE_ID))
                            .where(
                                WITHDRAWAL_SUMMARIES.WITHDRAWN_DATE.between(
                                    REPORTS.START_DATE,
                                    REPORTS.END_DATE,
                                )
                            )
                            .and(PLANTING_SITES.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                            .and(WITHDRAWAL_SUMMARIES.PURPOSE_ID.notEqual(WithdrawalPurpose.Undo))
                            .and(WITHDRAWAL_SUMMARIES.UNDONE_BY_WITHDRAWAL_ID.isNull)
                            .groupBy(SPECIES_ID)
                            .having(DSL.sum(NUM_PLANTS).ge(BigDecimal.ZERO))
                    )
            )
            .convertFrom { it?.toBigDecimal() }
      }

  private val treesPlantedField =
      with(PLANTINGS) {
        DSL.field(
            DSL.select(DSL.sum(NUM_PLANTS))
                .from(this)
                .join(DELIVERIES)
                .on(DELIVERIES.ID.eq(DELIVERY_ID))
                .join(WITHDRAWAL_SUMMARIES)
                .on(WITHDRAWAL_SUMMARIES.ID.eq(DELIVERIES.WITHDRAWAL_ID))
                .join(PLANTING_SITES)
                .on(PLANTING_SITES.ID.eq(PLANTING_SITE_ID))
                .where(
                    WITHDRAWAL_SUMMARIES.WITHDRAWN_DATE.between(
                        REPORTS.START_DATE,
                        REPORTS.END_DATE,
                    )
                )
                .and(PLANTING_SITES.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                .and(WITHDRAWAL_SUMMARIES.PURPOSE_ID.notEqual(WithdrawalPurpose.Undo))
                .and(WITHDRAWAL_SUMMARIES.UNDONE_BY_WITHDRAWAL_ID.isNull)
        )
      }

  private val hectaresPlantedField =
      with(SUBSTRATA) {
        DSL.field(
            DSL.select(DSL.sum(AREA_HA))
                .from(this)
                .join(PLANTING_SITES)
                .on(PLANTING_SITES.ID.eq(PLANTING_SITE_ID))
                .where(
                    timestampToLocalDateField(
                            PLANTING_COMPLETED_TIME,
                            plantingSiteTimeZoneField(PLANTING_SITE_ID),
                        )
                        .between(REPORTS.START_DATE, REPORTS.END_DATE)
                )
                .and(PLANTING_SITES.PROJECT_ID.eq(REPORTS.PROJECT_ID))
        )
      }

  private val systemTerrawareValueField =
      DSL.coalesce(
          DSL.case_()
              .`when`(
                  AUTO_CALCULATED_INDICATORS.ID.eq(AutoCalculatedIndicator.Seedlings),
                  seedlingsField,
              )
              .`when`(
                  AUTO_CALCULATED_INDICATORS.ID.eq(AutoCalculatedIndicator.SeedsCollected),
                  seedsCollectedField,
              )
              .`when`(
                  AUTO_CALCULATED_INDICATORS.ID.eq(AutoCalculatedIndicator.SpeciesPlanted),
                  speciesPlantedField,
              )
              .`when`(
                  AUTO_CALCULATED_INDICATORS.ID.eq(AutoCalculatedIndicator.TreesPlanted),
                  treesPlantedField,
              )
              .`when`(
                  AUTO_CALCULATED_INDICATORS.ID.eq(AutoCalculatedIndicator.HectaresPlanted),
                  hectaresPlantedField,
              )
              .`when`(
                  AUTO_CALCULATED_INDICATORS.ID.eq(AutoCalculatedIndicator.SurvivalRate),
                  DSL.value(null, REPORT_AUTO_CALCULATED_INDICATORS.SYSTEM_VALUE),
              )
              .else_(BigDecimal.ZERO),
          DSL.value(BigDecimal.ZERO),
      )

  private val systemValueField =
      DSL.case_()
          .`when`(REPORT_AUTO_CALCULATED_INDICATORS.SYSTEM_TIME.isNull(), systemTerrawareValueField)
          .else_(REPORT_AUTO_CALCULATED_INDICATORS.SYSTEM_VALUE)

  private fun autoCalculatedIndicatorsMultiset(): Field<List<ReportAutoCalculatedIndicatorModel>> {
    val reportsForSum = REPORTS.`as`("reportsForSum")
    val sumAtPreviousYearEnd =
        DSL.`when`(
            AUTO_CALCULATED_INDICATORS.CLASS_ID.eq(IndicatorClass.LifetimeCumulative),
            DSL.select(
                    DSL.sum(
                        DSL.coalesce(
                            REPORT_AUTO_CALCULATED_INDICATORS.OVERRIDE_VALUE,
                            REPORT_AUTO_CALCULATED_INDICATORS.SYSTEM_VALUE,
                        )
                    )
                )
                .from(REPORT_AUTO_CALCULATED_INDICATORS)
                .join(reportsForSum)
                .on(reportsForSum.ID.eq(REPORT_AUTO_CALCULATED_INDICATORS.REPORT_ID))
                .where(DSL.year(reportsForSum.END_DATE).lt(DSL.year(REPORTS.END_DATE)))
                .and(reportsForSum.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                .and(
                    REPORT_AUTO_CALCULATED_INDICATORS.AUTO_CALCULATED_INDICATOR_ID.eq(
                        AUTO_CALCULATED_INDICATORS.ID
                    )
                ),
        )

    val reportsForProgress = REPORTS.`as`("reportsForProgress")
    val raciForProgress = REPORT_AUTO_CALCULATED_INDICATORS.`as`("raciForProgress")
    val effectiveValue = DSL.coalesce(raciForProgress.OVERRIDE_VALUE, raciForProgress.SYSTEM_VALUE)
    val currentYearProgressField: Field<List<CumulativeIndicatorProgressModel>> =
        DSL.`when`(
            AUTO_CALCULATED_INDICATORS.CLASS_ID.`in`(CURRENT_YEAR_PROGRESS_INDICATOR_CLASSES),
            DSL.multiset(
                    DSL.select(
                            reportsForProgress.REPORT_QUARTER_ID,
                            effectiveValue,
                        )
                        .from(raciForProgress)
                        .join(reportsForProgress)
                        .on(reportsForProgress.ID.eq(raciForProgress.REPORT_ID))
                        .where(DSL.year(reportsForProgress.END_DATE).eq(DSL.year(REPORTS.END_DATE)))
                        .and(reportsForProgress.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                        .and(
                            raciForProgress.AUTO_CALCULATED_INDICATOR_ID.eq(
                                AUTO_CALCULATED_INDICATORS.ID
                            )
                        )
                        .and(effectiveValue.isNotNull)
                        .and(reportsForProgress.REPORT_QUARTER_ID.le(REPORTS.REPORT_QUARTER_ID))
                        .orderBy(reportsForProgress.REPORT_QUARTER_ID)
                )
                .convertFrom { results ->
                  results.map { record ->
                    CumulativeIndicatorProgressModel(
                        quarter = record[reportsForProgress.REPORT_QUARTER_ID]!!,
                        value = record[effectiveValue]!!,
                    )
                  }
                },
        )

    return DSL.multiset(
            DSL.select(
                    AUTO_CALCULATED_INDICATORS.ID,
                    PROJECT_AUTO_CALCULATED_INDICATORS.asterisk(),
                    REPORT_AUTO_CALCULATED_INDICATORS.asterisk(),
                    systemValueField,
                    REPORT_AUTO_CALCULATED_INDICATOR_TARGETS.TARGET,
                    AUTO_CALCULATED_INDICATOR_TARGETS.asterisk(),
                    sumAtPreviousYearEnd,
                    currentYearProgressField,
                )
                .from(AUTO_CALCULATED_INDICATORS)
                .join(PROJECT_AUTO_CALCULATED_INDICATORS)
                .on(
                    PROJECT_AUTO_CALCULATED_INDICATORS.AUTO_CALCULATED_INDICATOR_ID.eq(
                        AUTO_CALCULATED_INDICATORS.ID
                    )
                )
                .and(PROJECT_AUTO_CALCULATED_INDICATORS.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                .leftJoin(REPORT_AUTO_CALCULATED_INDICATORS)
                .on(
                    AUTO_CALCULATED_INDICATORS.ID.eq(
                        REPORT_AUTO_CALCULATED_INDICATORS.AUTO_CALCULATED_INDICATOR_ID
                    )
                )
                .and(REPORTS.ID.eq(REPORT_AUTO_CALCULATED_INDICATORS.REPORT_ID))
                .leftJoin(REPORT_AUTO_CALCULATED_INDICATOR_TARGETS)
                .on(
                    REPORT_AUTO_CALCULATED_INDICATOR_TARGETS.AUTO_CALCULATED_INDICATOR_ID.eq(
                        AUTO_CALCULATED_INDICATORS.ID
                    )
                )
                .and(REPORT_AUTO_CALCULATED_INDICATOR_TARGETS.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                .and(REPORT_AUTO_CALCULATED_INDICATOR_TARGETS.YEAR.eq(DSL.year(REPORTS.END_DATE)))
                .leftJoin(AUTO_CALCULATED_INDICATOR_TARGETS)
                .on(
                    AUTO_CALCULATED_INDICATOR_TARGETS.AUTO_CALCULATED_INDICATOR_ID.eq(
                            AUTO_CALCULATED_INDICATORS.ID
                        )
                        .and(AUTO_CALCULATED_INDICATOR_TARGETS.PROJECT_ID.eq(REPORTS.PROJECT_ID))
                )
                .where(PROJECT_AUTO_CALCULATED_INDICATORS.ACTIVE.isTrue)
                .orderBy(
                    PROJECT_AUTO_CALCULATED_INDICATORS.REF_ID.asc().nullsLast(),
                    AUTO_CALCULATED_INDICATORS.ID,
                )
        )
        .convertFrom { results ->
          results.map {
            ReportAutoCalculatedIndicatorModel.of(
                it,
                systemValueField,
                sumAtPreviousYearEnd,
                currentYearProgressField,
            )
          }
        }
  }
}
