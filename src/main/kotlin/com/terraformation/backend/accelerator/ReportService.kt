package com.terraformation.backend.accelerator

import com.terraformation.backend.accelerator.db.ReportStore
import com.terraformation.backend.accelerator.model.PublishedReportComparedProps
import com.terraformation.backend.accelerator.model.ReportIndicatorEntryModel
import com.terraformation.backend.accelerator.model.ReportModel
import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.model.SystemUser
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.daily.DailyTaskTimeArrivedEvent
import com.terraformation.backend.db.FileNotFoundException
import com.terraformation.backend.db.accelerator.ReportId
import com.terraformation.backend.db.accelerator.tables.daos.ReportPhotosDao
import com.terraformation.backend.db.accelerator.tables.pojos.ReportPhotosRow
import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.funder.tables.daos.PublishedReportPhotosDao
import com.terraformation.backend.db.funder.tables.pojos.PublishedReportPhotosRow
import com.terraformation.backend.file.FileService
import com.terraformation.backend.file.SizedInputStream
import com.terraformation.backend.file.ThumbnailService
import com.terraformation.backend.file.event.FileReferenceDeletedEvent
import com.terraformation.backend.file.model.NewFileMetadata
import com.terraformation.backend.funder.db.PublishedReportStore
import com.terraformation.backend.funder.model.PublishedReportIndicatorModel
import com.terraformation.backend.log.perClassLogger
import jakarta.inject.Named
import java.io.InputStream
import java.math.BigDecimal
import java.net.URI
import org.jobrunr.jobs.annotations.Recurring
import org.jooq.DSLContext
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.event.EventListener

@Named
class ReportService(
    private val dslContext: DSLContext,
    private val eventPublisher: ApplicationEventPublisher,
    private val fileService: FileService,
    private val reportPhotosDao: ReportPhotosDao,
    private val reportStore: ReportStore,
    private val publishedReportPhotosDao: PublishedReportPhotosDao,
    private val publishedReportStore: PublishedReportStore,
    private val systemUser: SystemUser,
    private val thumbnailService: ThumbnailService,
) {
  private val log = perClassLogger()

  // Run daily at midnight UTC so a later run can create reports missed during downtime.
  // Starting on the 30th of the quarter's last month, create next quarter's reports so they
  // already exist when the quarter begins in time zones up to 14 hours ahead of UTC.
  @Recurring(id = "generateQuarterlyReports", cron = "0 0 * * *", zoneId = "UTC")
  fun generateQuarterlyReports() {
    systemUser.run { reportStore.generateQuarterlyReports() }
  }

  @EventListener
  fun on(@Suppress("UNUSED_PARAMETER") event: DailyTaskTimeArrivedEvent) {
    systemUser.run {
      try {
        val numNotified = reportStore.notifyUpcomingReports()
        log.info("Notified $numNotified upcoming reports.")
      } catch (e: Exception) {
        log.warn("Failed to notify upcoming reports: ${e.message}")
      }
    }
  }

  fun fetch(
      projectId: ProjectId? = null,
      year: Int? = null,
      includeArchived: Boolean = false,
      includeFuture: Boolean = false,
      includeIndicators: Boolean = false,
      computeUnpublishedChanges: Boolean = false,
  ): List<ReportModel> {
    val reports =
        reportStore.fetch(
            projectId = projectId,
            year = year,
            includeArchived = includeArchived,
            includeFuture = includeFuture,
            includeIndicators = includeIndicators,
        )
    if (!computeUnpublishedChanges) {
      return reports
    }
    return applyUnpublishedProperties(reports, includeIndicators)
  }

  fun fetchOne(
      reportId: ReportId,
      includeIndicators: Boolean = false,
      computeUnpublishedChanges: Boolean = false,
  ): ReportModel {
    val report = reportStore.fetchOne(reportId, includeIndicators)
    if (!computeUnpublishedChanges) {
      return report
    }
    val results = applyUnpublishedProperties(listOf(report), includeIndicators)
    return results.first()
  }

  fun deleteReportPhoto(reportId: ReportId, fileId: FileId) {
    requirePermissions { updateReport(reportId) }
    val reportPhotosRow = fetchReportPhotosRow(reportId, fileId)
    val publishedReportsRow = fetchPublishedReportPhotosRow(reportId, fileId)

    if (publishedReportsRow != null) {
      // The photo is already published. Mark the row to be deleted on the next publishing
      reportPhotosDao.update(reportPhotosRow.copy(deleted = true))
    } else {
      reportPhotosDao.delete(reportPhotosRow)
      eventPublisher.publishEvent(FileReferenceDeletedEvent(fileId))
    }
  }

  fun publishReport(reportId: ReportId) {
    dslContext.transaction { _ ->
      reportStore.publishReport(reportId)
      val deletedPhotos = reportPhotosDao.fetchByReportId(reportId).filter { it.deleted == true }
      deletedPhotos.forEach { deletePublishedReportPhoto(reportId, it.fileId!!) }
    }
  }

  fun readReportPhoto(
      reportId: ReportId,
      fileId: FileId,
      maxWidth: Int? = null,
      maxHeight: Int? = null,
  ): SizedInputStream {
    requirePermissions { readReport(reportId) }
    fetchReportPhotosRow(reportId, fileId)
    return thumbnailService.readFile(fileId, maxWidth, maxHeight)
  }

  fun storeReportPhoto(
      caption: String?,
      data: InputStream,
      metadata: NewFileMetadata,
      reportId: ReportId,
  ): FileId {
    requirePermissions { updateReport(reportId) }

    val fileId =
        fileService.storeFile("report", data, metadata) { (fileId) ->
          reportPhotosDao.insert(
              ReportPhotosRow(
                  fileId = fileId,
                  reportId = reportId,
                  caption = caption,
                  deleted = false,
              )
          )
        }

    return fileId
  }

  fun updateReportPhotoCaption(
      caption: String?,
      reportId: ReportId,
      fileId: FileId,
  ) {
    requirePermissions { updateReport(reportId) }
    val reportPhotosRow = fetchReportPhotosRow(reportId, fileId)

    if (reportPhotosRow.deleted == true) {
      throw IllegalStateException("Report ${reportId} photo ${fileId} is deleted.")
    }

    reportPhotosDao.update(reportPhotosRow.copy(caption = caption))
  }

  private fun applyUnpublishedProperties(
      reports: List<ReportModel>,
      includeIndicators: Boolean,
  ): List<ReportModel> {
    if (reports.isEmpty()) {
      return reports
    }

    val allowedToViewPublished = reports.filter { currentUser().canReadPublishedReport(it.id) }

    val publishedByReportId =
        publishedReportStore.fetchPublishedReportsByIds(allowedToViewPublished.map { it.id })

    return reports.map { report ->
      val published = publishedByReportId[report.id] ?: return@map report

      val changed = mutableListOf<PublishedReportComparedProps>()

      if (report.highlights != published.highlights) {
        changed.add(PublishedReportComparedProps.Highlights)
      }
      if (report.financialSummaries != published.financialSummaries) {
        changed.add(PublishedReportComparedProps.FinancialSummaries)
      }
      if (report.additionalComments != published.additionalComments) {
        changed.add(PublishedReportComparedProps.AdditionalComments)
      }

      if (report.achievements.toSet() != published.achievements.toSet()) {
        changed.add(PublishedReportComparedProps.Achievements)
      }

      val currentChallenges = report.challenges.map { it.challenge to it.mitigationPlan }.toSet()
      val pubChallenges = published.challenges.map { it.challenge to it.mitigationPlan }.toSet()
      if (currentChallenges != pubChallenges) {
        changed.add(PublishedReportComparedProps.Challenges)
      }

      val currentPhotos = report.photos.map { it.fileId to it.caption }.toSet()
      val publishedPhotos = published.photos.map { it.fileId to it.caption }.toSet()
      if (currentPhotos != publishedPhotos) {
        changed.add(PublishedReportComparedProps.Photos)
      }

      if (includeIndicators) {
        // For auto calculated indicators, only compare published to current when there is a
        // published row. The current report will always have all publishable auto calc indicators
        // with a value of 0 even if those indicators don't have values in the report. Additionally,
        // we always publish auto calc indicators whether they have a value or not when publishing.
        // Thus we only care about the current indicators if there's no corresponding auto calc.
        val pubAutoCalc =
            published.autoCalculatedIndicators.associate {
              it.indicatorId to ComparedIndicatorValues(it)
            }
        val hasAutoCalcChanged = pubAutoCalc.any { (indicator, pubValues) ->
          val current = report.autoCalculatedIndicators.find { it.indicator == indicator }
          // A missing current indicator compares as all-null values rather than as a missing
          // entry, so build the values even when there's no current indicator.
          ComparedIndicatorValues(
              current?.let { it.entry.overrideValue ?: it.entry.systemValue },
              current?.entry?.progressNotes,
              current?.entry?.supportingDocumentUrl,
          ) != pubValues
        }
        if (hasAutoCalcChanged) {
          changed.add(PublishedReportComparedProps.AutoCalculatedIndicators)
        }
        // only check common and project indicators with a non-null value, since that's all we
        // publish for those
        val pubCommon =
            published.commonIndicators.associate { it.indicatorId to ComparedIndicatorValues(it) }
        val currentCommon =
            report.commonIndicators
                .filter { it.indicator.isPublishable && it.entry.value != null }
                .associate { it.indicator.id to ComparedIndicatorValues(it.entry) }
        if (currentCommon != pubCommon) {
          changed.add(PublishedReportComparedProps.CommonIndicators)
        }

        val pubProject =
            published.projectIndicators.associate { it.indicatorId to ComparedIndicatorValues(it) }
        val currentProject =
            report.projectIndicators
                .filter { it.indicator.isPublishable && it.entry.value != null }
                .associate { it.indicator.id to ComparedIndicatorValues(it.entry) }
        if (currentProject != pubProject) {
          changed.add(PublishedReportComparedProps.ProjectIndicators)
        }
      }
      report.copy(unpublishedProperties = changed)
    }
  }

  private fun deletePublishedReportPhoto(reportId: ReportId, fileId: FileId) {
    val reportPhotosRow = fetchReportPhotosRow(reportId, fileId)
    val publishedReportsRow =
        fetchPublishedReportPhotosRow(reportId, fileId) ?: throw FileNotFoundException(fileId)

    if (reportPhotosRow.deleted == false) {
      log.warn("Skipping deleting photo $fileId from report $reportId.")
    }

    publishedReportPhotosDao.delete(publishedReportsRow)
    reportPhotosDao.delete(reportPhotosRow)

    eventPublisher.publishEvent(FileReferenceDeletedEvent(fileId))
  }

  private fun fetchReportPhotosRow(reportId: ReportId, fileId: FileId): ReportPhotosRow {
    val row = reportPhotosDao.fetchOneByFileId(fileId)
    if (row?.reportId != reportId) {
      throw FileNotFoundException(fileId)
    }

    return row
  }

  private fun fetchPublishedReportPhotosRow(
      reportId: ReportId,
      fileId: FileId,
  ): PublishedReportPhotosRow? {
    val row = publishedReportPhotosDao.fetchOneByFileId(fileId)
    if (row?.reportId != reportId) {
      return null
    }

    return row
  }
}

/** The indicator entry properties that are compared to detect unpublished changes. */
private data class ComparedIndicatorValues(
    val value: BigDecimal?,
    val progressNotes: String?,
    val supportingDocumentUrl: URI?,
) {
  constructor(
      model: PublishedReportIndicatorModel<*>
  ) : this(model.value, model.progressNotes, model.supportingDocumentUrl)

  constructor(
      entry: ReportIndicatorEntryModel
  ) : this(entry.value, entry.progressNotes, entry.supportingDocumentUrl)
}
