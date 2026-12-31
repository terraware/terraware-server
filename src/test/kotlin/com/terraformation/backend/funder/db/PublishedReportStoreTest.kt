package com.terraformation.backend.funder.db

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.accelerator.model.ReportChallengeModel
import com.terraformation.backend.accelerator.model.ReportPhotoModel
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.ProjectNotFoundException
import com.terraformation.backend.db.ReportNotFoundException
import com.terraformation.backend.db.accelerator.AutoCalculatedIndicator
import com.terraformation.backend.db.accelerator.CommonIndicatorId
import com.terraformation.backend.db.accelerator.IndicatorCategory
import com.terraformation.backend.db.accelerator.IndicatorClass
import com.terraformation.backend.db.accelerator.IndicatorLevel
import com.terraformation.backend.db.accelerator.ProjectIndicatorId
import com.terraformation.backend.db.accelerator.ReportId
import com.terraformation.backend.db.accelerator.ReportIndicatorStatus
import com.terraformation.backend.db.accelerator.ReportQuarter
import com.terraformation.backend.db.accelerator.ReportTargetPlanningMethod
import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.UserType
import com.terraformation.backend.funder.model.PublishedCumulativeIndicatorProgressModel
import com.terraformation.backend.funder.model.PublishedReportIndicatorModel
import com.terraformation.backend.funder.model.PublishedReportModel
import java.math.BigDecimal
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class PublishedReportStoreTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser
  override val defaultUserType: UserType
    get() = UserType.Funder

  private val store: PublishedReportStore by lazy { PublishedReportStore(dslContext) }

  private lateinit var projectId: ProjectId
  private lateinit var reportId1: ReportId
  private lateinit var reportId2: ReportId
  private lateinit var dealName: String
  private lateinit var commonIndicatorId1: CommonIndicatorId
  private lateinit var commonIndicatorId2: CommonIndicatorId
  private lateinit var projectIndicatorId1: ProjectIndicatorId
  private lateinit var projectIndicatorId2: ProjectIndicatorId
  private lateinit var fileId1: FileId
  private lateinit var fileId2: FileId

  @BeforeEach
  fun setUp() {
    insertFundingEntity()
    insertFundingEntityUser()
    insertOrganization()
    projectId = insertProject()
    AutoCalculatedIndicator.entries.forEach { indicator ->
      insertProjectAutoCalculatedIndicator(
          autoCalculatedIndicatorId = indicator,
          isPublishable = indicator != AutoCalculatedIndicator.SeedsCollected,
          projectId = projectId,
          refId = indicator.refId,
      )
    }

    dealName = UUID.randomUUID().toString()
  }

  @Nested
  inner class FetchPublishedReports {
    @Test
    fun `orders missing reference IDs last with indicator ID tiebreaks`() {
      insertFundingEntityProject()
      insertProjectReportConfig()
      insertReport()
      insertPublishedReport()
      val commonIds =
          listOf(null, "2.0", null, "1.0", "1.0").map { refId ->
            val id = insertCommonIndicatorForProject(projectId = projectId, refId = refId)
            insertPublishedReportCommonIndicator(indicatorId = id)
            id
          }
      val projectIds =
          listOf(null, "2.0", null, "1.0", "1.0").map { refId ->
            val id = insertProjectIndicator(refId = refId)
            insertPublishedReportProjectIndicator(indicatorId = id)
            id
          }
      val report = store.fetchPublishedReports(projectId).single()
      assertEquals(
          listOf(commonIds[3], commonIds[4], commonIds[1], commonIds[0], commonIds[2]),
          report.commonIndicators.map { it.indicatorId },
          "Common indicator order",
      )
      assertEquals(
          listOf(projectIds[3], projectIds[4], projectIds[1], projectIds[0], projectIds[2]),
          report.projectIndicators.map { it.indicatorId },
          "Project indicator order",
      )
    }

    @Test
    fun `uses Ref IDs from the report's project`() {
      val commonId = insertCommonIndicator(refId = "global")
      val autoId = AutoCalculatedIndicator.Seedlings
      insertProjectCommonIndicator(
          commonIndicatorId = commonId,
          projectId = projectId,
          refId = "first-common",
      )
      insertFundingEntityProject()
      insertProjectReportConfig()
      insertReport()
      insertPublishedReport()
      insertPublishedReportCommonIndicator(indicatorId = commonId)
      insertPublishedReportAutoCalculatedIndicator(indicator = autoId)

      val otherProjectId = insertProject()
      insertProjectCommonIndicator(
          commonIndicatorId = commonId,
          projectId = otherProjectId,
          refId = "second-common",
      )
      insertProjectAutoCalculatedIndicator(
          autoCalculatedIndicatorId = autoId,
          projectId = otherProjectId,
          refId = "second-auto",
      )
      insertFundingEntityProject(projectId = otherProjectId)
      insertProjectReportConfig(projectId = otherProjectId)
      val otherReportId = insertReport(projectId = otherProjectId)
      insertPublishedReport(projectId = otherProjectId, reportId = otherReportId)
      insertPublishedReportCommonIndicator(indicatorId = commonId, reportId = otherReportId)
      insertPublishedReportAutoCalculatedIndicator(indicator = autoId, reportId = otherReportId)

      val first = store.fetchPublishedReports(projectId).single()
      val other = store.fetchPublishedReports(otherProjectId).single()
      assertEquals(
          "first-common",
          first.commonIndicators.single().refId,
          "First project common Ref ID",
      )
      assertEquals(
          "second-common",
          other.commonIndicators.single().refId,
          "Second project common Ref ID",
      )
      assertEquals(
          autoId.refId,
          first.autoCalculatedIndicators.single().refId,
          "First project auto Ref ID",
      )
      assertEquals(
          "second-auto",
          other.autoCalculatedIndicators.single().refId,
          "Second project auto Ref ID",
      )
    }

    @Test
    fun `returns all published report data`() {
      insertFullReportData()

      assertEquals(
          listOf(
              expectedReport2(),
              expectedReport1(),
          ),
          store.fetchPublishedReports(projectId).filter {
            listOf(reportId1, reportId2).contains(it.reportId) // ignore previous year's setup data
          },
      )
    }

    @Test
    fun `only includes project indicator targets for the report year and project`() {
      insertFundingEntityProject()
      insertProjectReportConfig()

      val projectIndicatorId =
          insertProjectIndicator(
              category = IndicatorCategory.Biodiversity,
              classId = IndicatorClass.NotCumulative,
              description = "Project Indicator Description",
              name = "Project Indicator",
              refId = "1.2.1",
              level = IndicatorLevel.Output,
          )

      val reportId =
          insertReport(
              startDate = LocalDate.of(2024, 1, 1),
              endDate = LocalDate.of(2024, 12, 31),
          )
      insertPublishedReport(
          reportId = reportId,
          startDate = LocalDate.of(2024, 1, 1),
          endDate = LocalDate.of(2024, 12, 31),
      )
      insertPublishedReportProjectIndicator(
          reportId = reportId,
          indicatorId = projectIndicatorId,
          value = BigDecimal(10),
          status = ReportIndicatorStatus.OnTrack,
          supportingDocumentUrl = URI("https://example.com/project"),
      )

      // Target for the report's year (2024) — should be included
      insertPublishedProjectIndicatorTarget(
          projectIndicatorId = projectIndicatorId,
          year = 2024,
          target = BigDecimal(100),
      )
      // Target for a different year — should not cause a duplicate row
      insertPublishedProjectIndicatorTarget(
          projectIndicatorId = projectIndicatorId,
          year = 2025,
          target = BigDecimal(999),
      )
      // Target for a different project in the same year — should not cause a duplicate row
      val otherProjectId = insertProject()
      insertPublishedProjectIndicatorTarget(
          projectId = otherProjectId,
          projectIndicatorId = projectIndicatorId,
          year = 2024,
          target = BigDecimal(888),
      )

      val reports = store.fetchPublishedReports(projectId)
      val expected =
          PublishedReportIndicatorModel(
              category = IndicatorCategory.Biodiversity,
              classId = IndicatorClass.NotCumulative,
              description = "Project Indicator Description",
              indicatorId = projectIndicatorId,
              level = IndicatorLevel.Output,
              name = "Project Indicator",
              precision = 0,
              progressNotes = null,
              projectsComments = null,
              refId = "1.2.1",
              status = ReportIndicatorStatus.OnTrack,
              supportingDocumentUrl = URI("https://example.com/project"),
              target = BigDecimal(100),
              unit = null,
              value = BigDecimal(10),
          )
      assertEquals(
          listOf(expected),
          reports.single().projectIndicators,
          "Other years and projects don't affect project indicators",
      )
    }

    @Test
    fun `only includes common indicator targets for the report year and project`() {
      insertFundingEntityProject()
      insertProjectReportConfig()

      val commonIndicatorId =
          insertCommonIndicatorForProject(
              category = IndicatorCategory.Climate,
              classId = IndicatorClass.LifetimeCumulative,
              description = "Common Indicator Description",
              level = IndicatorLevel.Output,
              name = "Common Indicator",
              projectId = projectId,
              refId = "1.1.1",
          )

      val reportId =
          insertReport(
              startDate = LocalDate.of(2024, 1, 1),
              endDate = LocalDate.of(2024, 12, 31),
          )
      insertPublishedReport(
          reportId = reportId,
          startDate = LocalDate.of(2024, 1, 1),
          endDate = LocalDate.of(2024, 12, 31),
      )
      insertPublishedReportCommonIndicator(
          reportId = reportId,
          indicatorId = commonIndicatorId,
          value = BigDecimal(20),
          status = ReportIndicatorStatus.Achieved,
          supportingDocumentUrl = URI("https://example.com/common"),
      )

      // Target for the report's year (2024) — should be included
      insertPublishedCommonIndicatorTarget(
          commonIndicatorId = commonIndicatorId,
          year = 2024,
          target = BigDecimal(200),
      )
      // Target for a different year — should not cause a duplicate row
      insertPublishedCommonIndicatorTarget(
          commonIndicatorId = commonIndicatorId,
          year = 2025,
          target = BigDecimal(999),
      )
      // Target for a different project in the same year — should not cause a duplicate row
      val otherProjectId = insertProject()
      insertPublishedCommonIndicatorTarget(
          projectId = otherProjectId,
          commonIndicatorId = commonIndicatorId,
          year = 2024,
          target = BigDecimal(888),
      )

      val reports = store.fetchPublishedReports(projectId)
      val expected =
          PublishedReportIndicatorModel(
              category = IndicatorCategory.Climate,
              classId = IndicatorClass.LifetimeCumulative,
              currentYearProgress =
                  listOf(
                      PublishedCumulativeIndicatorProgressModel(
                          quarter = ReportQuarter.Q1,
                          value = BigDecimal(20),
                      )
                  ),
              description = "Common Indicator Description",
              indicatorId = commonIndicatorId,
              level = IndicatorLevel.Output,
              name = "Common Indicator",
              precision = 0,
              progressNotes = null,
              projectsComments = null,
              refId = "1.1.1",
              status = ReportIndicatorStatus.Achieved,
              supportingDocumentUrl = URI("https://example.com/common"),
              target = BigDecimal(200),
              unit = null,
              value = BigDecimal(20),
          )
      assertEquals(
          listOf(expected),
          reports.single().commonIndicators,
          "Other years and projects don't affect common indicators",
      )
    }

    @Test
    fun `only includes auto-calculated indicator targets for the report year and project`() {
      insertFundingEntityProject()
      insertProjectReportConfig()

      val reportId =
          insertReport(
              startDate = LocalDate.of(2024, 1, 1),
              endDate = LocalDate.of(2024, 12, 31),
          )
      insertPublishedReport(
          reportId = reportId,
          startDate = LocalDate.of(2024, 1, 1),
          endDate = LocalDate.of(2024, 12, 31),
      )
      insertPublishedReportAutoCalculatedIndicator(
          reportId = reportId,
          indicator = AutoCalculatedIndicator.SurvivalRate,
          value = BigDecimal(5),
          status = ReportIndicatorStatus.OnTrack,
          supportingDocumentUrl = URI("https://example.com/auto-calc"),
      )

      // Target for the report's year (2024) — should be included
      insertPublishedAutoCalculatedIndicatorTarget(
          indicator = AutoCalculatedIndicator.SurvivalRate,
          year = 2024,
          target = BigDecimal(300),
      )
      // Target for a different year — should not cause a duplicate row
      insertPublishedAutoCalculatedIndicatorTarget(
          indicator = AutoCalculatedIndicator.SurvivalRate,
          year = 2025,
          target = BigDecimal(999),
      )
      // Target for a different project in the same year — should not cause a duplicate row
      val otherProjectId = insertProject()
      insertPublishedAutoCalculatedIndicatorTarget(
          projectId = otherProjectId,
          indicator = AutoCalculatedIndicator.SurvivalRate,
          year = 2024,
          target = BigDecimal(888),
      )

      val reports = store.fetchPublishedReports(projectId)
      val expected =
          PublishedReportIndicatorModel(
              category = AutoCalculatedIndicator.SurvivalRate.categoryId,
              classId = IndicatorClass.NotCumulative,
              description = AutoCalculatedIndicator.SurvivalRate.description,
              indicatorId = AutoCalculatedIndicator.SurvivalRate,
              level = AutoCalculatedIndicator.SurvivalRate.levelId,
              name = AutoCalculatedIndicator.SurvivalRate.jsonValue,
              precision = AutoCalculatedIndicator.SurvivalRate.precision,
              progressNotes = null,
              projectsComments = null,
              refId = AutoCalculatedIndicator.SurvivalRate.refId,
              status = ReportIndicatorStatus.OnTrack,
              supportingDocumentUrl = URI("https://example.com/auto-calc"),
              target = BigDecimal(300),
              unit = "%",
              value = BigDecimal(5),
          )
      assertEquals(
          listOf(expected),
          reports.single().autoCalculatedIndicators,
          "Other years and projects don't affect auto-calculated indicators",
      )
    }

    @Test
    fun `currentYearProgress contains only same-year quarters with non-null values`() {
      insertFundingEntityProject()
      insertProjectReportConfig()

      val commonIndicatorId =
          insertCommonIndicatorForProject(
              category = IndicatorCategory.Climate,
              classId = IndicatorClass.LifetimeCumulative,
              description = "Cumulative Indicator Description",
              level = IndicatorLevel.Output,
              name = "Cumulative Indicator",
              projectId = projectId,
              refId = "1.1.1",
          )

      // Prior year report — must NOT appear in currentYearProgress
      val priorYearReportId =
          insertReport(
              startDate = LocalDate.of(2024, 10, 1),
              endDate = LocalDate.of(2024, 12, 31),
              quarter = ReportQuarter.Q4,
          )
      insertPublishedReport(
          startDate = LocalDate.of(2024, 10, 1),
          endDate = LocalDate.of(2024, 12, 31),
          quarter = ReportQuarter.Q4,
      )
      insertPublishedReportCommonIndicator(
          reportId = priorYearReportId,
          indicatorId = commonIndicatorId,
          value = BigDecimal(999),
      )

      val q1ReportId =
          insertReport(
              startDate = LocalDate.of(2025, 1, 1),
              endDate = LocalDate.of(2025, 3, 31),
              quarter = ReportQuarter.Q1,
          )
      insertPublishedReport(
          startDate = LocalDate.of(2025, 1, 1),
          endDate = LocalDate.of(2025, 3, 31),
          quarter = ReportQuarter.Q1,
      )
      insertPublishedReportCommonIndicator(
          reportId = q1ReportId,
          indicatorId = commonIndicatorId,
          value = BigDecimal(10),
      )

      val q2ReportId =
          insertReport(
              startDate = LocalDate.of(2025, 4, 1),
              endDate = LocalDate.of(2025, 6, 30),
              quarter = ReportQuarter.Q2,
          )
      insertPublishedReport(
          startDate = LocalDate.of(2025, 4, 1),
          endDate = LocalDate.of(2025, 6, 30),
          quarter = ReportQuarter.Q2,
      )
      insertPublishedReportCommonIndicator(
          reportId = q2ReportId,
          indicatorId = commonIndicatorId,
          value = BigDecimal(20),
      )

      val q3ReportId =
          insertReport(
              startDate = LocalDate.of(2025, 7, 1),
              endDate = LocalDate.of(2025, 9, 30),
              quarter = ReportQuarter.Q3,
          )
      insertPublishedReport(
          startDate = LocalDate.of(2025, 7, 1),
          endDate = LocalDate.of(2025, 9, 30),
          quarter = ReportQuarter.Q3,
      )
      insertReportCommonIndicator(
          reportId = q3ReportId,
          indicatorId = commonIndicatorId,
          // current quarter value is ignored, only published value is used for the current quarter
          value = BigDecimal(29),
      )
      insertPublishedReportCommonIndicator(
          reportId = q3ReportId,
          indicatorId = commonIndicatorId,
          value = BigDecimal(30),
          status = ReportIndicatorStatus.OnTrack,
      )

      // Q4 report (future quarter relative to the published Q3 report - should be excluded)
      val q4ReportId =
          insertReport(
              startDate = LocalDate.of(2025, 10, 1),
              endDate = LocalDate.of(2025, 12, 31),
              quarter = ReportQuarter.Q4,
          )
      insertPublishedReport(
          startDate = LocalDate.of(2025, 10, 1),
          endDate = LocalDate.of(2025, 12, 31),
          quarter = ReportQuarter.Q4,
      )
      insertPublishedReportCommonIndicator(
          reportId = q4ReportId,
          indicatorId = commonIndicatorId,
          value = BigDecimal(40),
      )

      val reports = store.fetchPublishedReports(projectId)
      val indicator = reports.find { it.reportId == q3ReportId }!!.commonIndicators.single()

      assertEquals(
          listOf(
              PublishedCumulativeIndicatorProgressModel(
                  quarter = ReportQuarter.Q1,
                  value = BigDecimal(10),
              ),
              PublishedCumulativeIndicatorProgressModel(
                  quarter = ReportQuarter.Q2,
                  value = BigDecimal(20),
              ),
              PublishedCumulativeIndicatorProgressModel(
                  quarter = ReportQuarter.Q3,
                  value = BigDecimal(30),
              ),
          ),
          indicator.currentYearProgress,
          "currentYearProgress contains all quarters in the current year, excluding future quarters",
      )
    }

    @Test
    fun `currentYearProgress excludes quarters where the indicator value is null`() {
      insertFundingEntityProject()
      insertProjectReportConfig()

      val commonIndicatorId =
          insertCommonIndicatorForProject(
              category = IndicatorCategory.Climate,
              classId = IndicatorClass.LifetimeCumulative,
              description = "Cumulative Indicator Description",
              level = IndicatorLevel.Output,
              name = "Cumulative Indicator",
              projectId = projectId,
              refId = "1.1.1",
          )

      val q1ReportId =
          insertReport(
              startDate = LocalDate.of(2025, 1, 1),
              endDate = LocalDate.of(2025, 3, 31),
              quarter = ReportQuarter.Q1,
          )
      insertPublishedReport(
          startDate = LocalDate.of(2025, 1, 1),
          endDate = LocalDate.of(2025, 3, 31),
          quarter = ReportQuarter.Q1,
      )
      insertPublishedReportCommonIndicator(
          reportId = q1ReportId,
          indicatorId = commonIndicatorId,
          value = BigDecimal(10),
      )

      // Q2 has a null value for this indicator — must be excluded
      val q2ReportId =
          insertReport(
              startDate = LocalDate.of(2025, 4, 1),
              endDate = LocalDate.of(2025, 6, 30),
              quarter = ReportQuarter.Q2,
          )
      insertPublishedReport(
          startDate = LocalDate.of(2025, 4, 1),
          endDate = LocalDate.of(2025, 6, 30),
          quarter = ReportQuarter.Q2,
      )
      insertPublishedReportCommonIndicator(
          reportId = q2ReportId,
          indicatorId = commonIndicatorId,
          value = null,
      )

      val q3ReportId =
          insertReport(
              startDate = LocalDate.of(2025, 7, 1),
              endDate = LocalDate.of(2025, 9, 30),
              quarter = ReportQuarter.Q3,
          )
      insertPublishedReport(
          startDate = LocalDate.of(2025, 7, 1),
          endDate = LocalDate.of(2025, 9, 30),
          quarter = ReportQuarter.Q3,
      )
      insertPublishedReportCommonIndicator(
          reportId = q3ReportId,
          indicatorId = commonIndicatorId,
          value = BigDecimal(30),
      )

      val reports = store.fetchPublishedReports(projectId)
      val indicator = reports.find { it.reportId == q3ReportId }!!.commonIndicators.single()

      assertEquals(
          listOf(
              PublishedCumulativeIndicatorProgressModel(
                  quarter = ReportQuarter.Q1,
                  value = BigDecimal(10),
              ),
              // q2 is excluded because it has a null value
              PublishedCumulativeIndicatorProgressModel(
                  quarter = ReportQuarter.Q3,
                  value = BigDecimal(30),
              ),
          ),
          indicator.currentYearProgress,
          "Quarters with null indicator values must be excluded from currentYearProgress, " +
              "and the current quarter must be excluded if unpublished",
      )
    }

    @Test
    fun `currentYearProgress is null for a non-cumulative indicator`() {
      insertFundingEntityProject()
      insertProjectReportConfig()

      val notCumulativeIndicatorId =
          insertCommonIndicatorForProject(
              category = IndicatorCategory.Climate,
              classId = IndicatorClass.NotCumulative,
              description = "Not Cumulative Indicator Description",
              level = IndicatorLevel.Output,
              name = "Not Cumulative Indicator",
              projectId = projectId,
              refId = "1.1.1",
          )

      val q1ReportId =
          insertReport(
              startDate = LocalDate.of(2025, 1, 1),
              endDate = LocalDate.of(2025, 3, 31),
              quarter = ReportQuarter.Q1,
          )
      insertReportCommonIndicator(
          reportId = q1ReportId,
          indicatorId = notCumulativeIndicatorId,
          value = BigDecimal(50),
      )

      val q2ReportId =
          insertReport(
              startDate = LocalDate.of(2025, 4, 1),
              endDate = LocalDate.of(2025, 6, 30),
              quarter = ReportQuarter.Q2,
          )
      insertReportCommonIndicator(
          reportId = q2ReportId,
          indicatorId = notCumulativeIndicatorId,
          value = BigDecimal(60),
      )

      insertPublishedReport(
          reportId = q2ReportId,
          startDate = LocalDate.of(2025, 4, 1),
          endDate = LocalDate.of(2025, 6, 30),
          quarter = ReportQuarter.Q2,
      )
      insertPublishedReportCommonIndicator(
          reportId = q2ReportId,
          indicatorId = notCumulativeIndicatorId,
          value = BigDecimal(60),
          status = ReportIndicatorStatus.OnTrack,
      )

      val reports = store.fetchPublishedReports(projectId)
      val indicator = reports.single().commonIndicators.single()

      assertEquals(
          IndicatorClass.NotCumulative,
          indicator.classId,
          "Indicator class should be Not Cumulative for this test",
      )
      assertNull(
          indicator.currentYearProgress,
          "currentYearProgress is null for non-cumulative indicators",
      )
    }

    @Test
    fun `yearly cumulative indicator has currentYearProgress but no previousYearCumulativeTotal`() {
      insertFundingEntityProject()
      insertProjectReportConfig()

      val indicatorId =
          insertCommonIndicatorForProject(
              category = IndicatorCategory.Climate,
              classId = IndicatorClass.YearlyCumulative,
              description = "Yearly Cumulative Indicator Description",
              level = IndicatorLevel.Output,
              name = "Yearly Cumulative Indicator",
              projectId = projectId,
              refId = "1.1.1",
          )

      // Previous year's value is only included in previousYearCumulativeTotal for lifetime
      // cumulative indicators.
      val previousYearReportId =
          insertReport(
              startDate = LocalDate.of(2024, 10, 1),
              endDate = LocalDate.of(2024, 12, 31),
              quarter = ReportQuarter.Q4,
          )
      insertReportCommonIndicator(
          reportId = previousYearReportId,
          indicatorId = indicatorId,
          value = BigDecimal(40),
      )
      insertPublishedReport(
          reportId = previousYearReportId,
          startDate = LocalDate.of(2024, 10, 1),
          endDate = LocalDate.of(2024, 12, 31),
          quarter = ReportQuarter.Q4,
      )
      insertPublishedReportCommonIndicator(
          reportId = previousYearReportId,
          indicatorId = indicatorId,
          value = BigDecimal(40),
          status = ReportIndicatorStatus.OnTrack,
      )

      val q1ReportId =
          insertReport(
              startDate = LocalDate.of(2025, 1, 1),
              endDate = LocalDate.of(2025, 3, 31),
              quarter = ReportQuarter.Q1,
          )
      insertReportCommonIndicator(
          reportId = q1ReportId,
          indicatorId = indicatorId,
          value = BigDecimal(50),
      )
      insertPublishedReport(
          reportId = q1ReportId,
          startDate = LocalDate.of(2025, 1, 1),
          endDate = LocalDate.of(2025, 3, 31),
          quarter = ReportQuarter.Q1,
      )
      insertPublishedReportCommonIndicator(
          reportId = q1ReportId,
          indicatorId = indicatorId,
          value = BigDecimal(50),
          status = ReportIndicatorStatus.OnTrack,
      )

      val q2ReportId =
          insertReport(
              startDate = LocalDate.of(2025, 4, 1),
              endDate = LocalDate.of(2025, 6, 30),
              quarter = ReportQuarter.Q2,
          )
      insertReportCommonIndicator(
          reportId = q2ReportId,
          indicatorId = indicatorId,
          value = BigDecimal(60),
      )
      insertPublishedReport(
          reportId = q2ReportId,
          startDate = LocalDate.of(2025, 4, 1),
          endDate = LocalDate.of(2025, 6, 30),
          quarter = ReportQuarter.Q2,
      )
      insertPublishedReportCommonIndicator(
          reportId = q2ReportId,
          indicatorId = indicatorId,
          value = BigDecimal(60),
          status = ReportIndicatorStatus.OnTrack,
      )

      val indicator =
          store
              .fetchPublishedReports(projectId)
              .single { it.quarter == ReportQuarter.Q2 }
              .commonIndicators
              .single()

      assertNull(indicator.previousYearCumulativeTotal, "previousYearCumulativeTotal")
      assertEquals(
          listOf(
              PublishedCumulativeIndicatorProgressModel(ReportQuarter.Q1, BigDecimal(50)),
              PublishedCumulativeIndicatorProgressModel(ReportQuarter.Q2, BigDecimal(60)),
          ),
          indicator.currentYearProgress,
          "currentYearProgress",
      )
    }

    @Test
    fun `throws exception if no permission to read project reports`() {
      val projectId = insertProject()

      assertThrows<ProjectNotFoundException> { store.fetchPublishedReports(projectId) }
    }
  }

  @Nested
  inner class FetchOneById {
    @Test
    fun `returns all published report data`() {
      insertFullReportData()

      assertEquals(expectedReport1(), store.fetchOneById(reportId1))
    }

    @Test
    fun `throws exception if report has not been published`() {
      insertFundingEntityProject()
      insertProjectReportConfig()

      val reportId = insertReport()

      assertThrows<ReportNotFoundException> { store.fetchOneById(reportId) }
    }

    @Test
    fun `throws exception if no permission to read published report`() {
      val otherProjectId = insertProject()
      insertProjectReportConfig(projectId = otherProjectId)
      val reportId = insertReport(projectId = otherProjectId)
      insertPublishedReport(reportId = reportId, projectId = otherProjectId)

      assertThrows<ReportNotFoundException> { store.fetchOneById(reportId) }
    }
  }

  @Nested
  inner class FetchPublishedReportsByIds {
    @Test
    fun `fetches one report by id`() {
      insertFullReportData()

      assertEquals(
          mapOf(
              reportId1 to expectedReport1(),
          ),
          store.fetchPublishedReportsByIds(listOf(reportId1)),
      )
    }

    @Test
    fun `fetches multiple reports by id`() {
      insertFullReportData()

      assertEquals(
          mapOf(
              reportId2 to expectedReport2(),
              reportId1 to expectedReport1(),
          ),
          store.fetchPublishedReportsByIds(listOf(reportId1, reportId2)),
      )
    }
  }

  private fun insertFullReportData() {

    insertFundingEntityProject()

    commonIndicatorId1 =
        insertCommonIndicatorForProject(
            category = IndicatorCategory.Climate,
            classId = IndicatorClass.LifetimeCumulative,
            description = "Common Indicator Description 1",
            level = IndicatorLevel.Output,
            name = "Common Indicator 1",
            projectId = projectId,
            refId = "1.1.2",
        )

    commonIndicatorId2 =
        insertCommonIndicatorForProject(
            category = IndicatorCategory.Community,
            classId = IndicatorClass.LifetimeCumulative,
            description = "Common Indicator Description 2",
            level = IndicatorLevel.Outcome,
            name = "Common Indicator 2",
            projectId = projectId,
            refId = "1.1.1",
        )

    projectIndicatorId1 =
        insertProjectIndicator(
            category = IndicatorCategory.Biodiversity,
            classId = IndicatorClass.LifetimeCumulative,
            description = "Project Indicator Description 1",
            name = "Project Indicator 1",
            refId = "1.2.1",
            level = IndicatorLevel.Output,
            unit = "%",
        )

    projectIndicatorId2 =
        insertProjectIndicator(
            category = IndicatorCategory.ProjectObjectives,
            classId = IndicatorClass.LifetimeCumulative,
            description = "Project Indicator Description 2",
            name = "Project Indicator 2",
            refId = "1.2.11",
            level = IndicatorLevel.Outcome,
            unit = "USD",
        )

    insertProjectAcceleratorDetails(dealName = dealName)
    insertProjectReportConfig()

    // oldReport1
    insertReport(
        quarter = ReportQuarter.Q3,
        startDate = LocalDate.of(2024, 7, 1),
        endDate = LocalDate.of(2024, 9, 30),
    )
    insertReportProjectIndicator(indicatorId = projectIndicatorId1, value = BigDecimal(10))
    insertReportProjectIndicator(indicatorId = projectIndicatorId2, value = BigDecimal(11))
    insertReportCommonIndicator(indicatorId = commonIndicatorId1, value = BigDecimal(20))
    insertReportCommonIndicator(indicatorId = commonIndicatorId2, value = BigDecimal(21))
    insertReportAutoCalculatedIndicator(
        indicator = AutoCalculatedIndicator.SeedsCollected,
        systemValue = BigDecimal(30),
    )
    insertPublishedReport(
        quarter = ReportQuarter.Q3,
        startDate = LocalDate.of(2024, 7, 1),
        endDate = LocalDate.of(2024, 9, 30),
    )
    insertPublishedReportProjectIndicator(
        indicatorId = projectIndicatorId1,
        value = BigDecimal(10),
    )
    insertPublishedReportProjectIndicator(
        indicatorId = projectIndicatorId2,
        value = BigDecimal(11),
    )
    insertPublishedReportCommonIndicator(indicatorId = commonIndicatorId1, value = BigDecimal(20))
    insertPublishedReportCommonIndicator(indicatorId = commonIndicatorId2, value = BigDecimal(21))
    insertPublishedReportAutoCalculatedIndicator(
        indicator = AutoCalculatedIndicator.SeedsCollected,
        value = BigDecimal(30),
    )

    // oldReport2
    insertReport(
        quarter = ReportQuarter.Q4,
        startDate = LocalDate.of(2024, 10, 1),
        endDate = LocalDate.of(2024, 12, 31),
    )
    insertReportProjectIndicator(indicatorId = projectIndicatorId1, value = BigDecimal(100))
    insertReportProjectIndicator(indicatorId = projectIndicatorId2, value = BigDecimal(101))
    insertReportCommonIndicator(indicatorId = commonIndicatorId1, value = BigDecimal(200))
    insertReportCommonIndicator(indicatorId = commonIndicatorId2, value = BigDecimal(201))
    insertReportAutoCalculatedIndicator(
        indicator = AutoCalculatedIndicator.SeedsCollected,
        systemValue = BigDecimal(29),
        overrideValue = BigDecimal(31),
    )
    insertPublishedReport(
        quarter = ReportQuarter.Q4,
        startDate = LocalDate.of(2024, 10, 1),
        endDate = LocalDate.of(2024, 12, 31),
    )
    insertPublishedReportProjectIndicator(
        indicatorId = projectIndicatorId1,
        value = BigDecimal(100),
    )
    insertPublishedReportProjectIndicator(
        indicatorId = projectIndicatorId2,
        value = BigDecimal(101),
    )
    insertPublishedReportCommonIndicator(
        indicatorId = commonIndicatorId1,
        value = BigDecimal(200),
    )
    insertPublishedReportCommonIndicator(
        indicatorId = commonIndicatorId2,
        value = BigDecimal(201),
    )
    insertPublishedReportAutoCalculatedIndicator(
        indicator = AutoCalculatedIndicator.SeedsCollected,
        value = BigDecimal(31),
    )

    reportId1 =
        insertReport(
            startDate = LocalDate.of(2025, 1, 1),
            endDate = LocalDate.of(2025, 3, 31),
            quarter = ReportQuarter.Q1,
        )
    insertPublishedReport(
        startDate = LocalDate.of(2025, 1, 1),
        endDate = LocalDate.of(2025, 3, 31),
        quarter = ReportQuarter.Q1,
        highlights = "highlights",
        additionalComments = "additional comments",
        financialSummaries = "financial summaries",
    )
    insertPublishedReportAchievement(achievement = "achievement 2", position = 2)
    insertPublishedReportAchievement(achievement = "achievement 1", position = 1)
    insertPublishedReportChallenge(
        challenge = "challenge 2",
        mitigationPlan = "mitigation 2",
        position = 2,
    )
    insertPublishedReportChallenge(
        challenge = "challenge 1",
        mitigationPlan = "mitigation 1",
        position = 1,
    )

    fileId1 = insertFile()
    insertReportPhoto(caption = "photo caption 1")
    insertPublishedReportPhoto(caption = "photo caption 1")

    fileId2 = insertFile()
    insertReportPhoto(caption = "photo caption 2")
    insertPublishedReportPhoto(caption = "photo caption 2")

    insertPublishedCommonIndicatorTarget(
        commonIndicatorId = commonIndicatorId1,
        year = 2025,
        target = BigDecimal(100),
    )
    insertPublishedReportCommonIndicator(
        reportId = reportId1,
        indicatorId = commonIndicatorId1,
        value = BigDecimal(120),
        projectsComments = null,
        status = ReportIndicatorStatus.Achieved,
    )

    insertPublishedCommonIndicatorTarget(
        commonIndicatorId = commonIndicatorId2,
        year = 2025,
        target = BigDecimal(200),
    )
    insertPublishedReportCommonIndicator(
        reportId = reportId1,
        indicatorId = commonIndicatorId2,
        value = BigDecimal(180),
        progressNotes = "progress notes 2",
        projectsComments = "Underperformance justification 2",
        status = ReportIndicatorStatus.AtRisk,
    )

    insertPublishedProjectIndicatorTarget(
        projectIndicatorId = projectIndicatorId1,
        year = 2025,
        target = null,
    )
    insertPublishedReportProjectIndicator(
        reportId = reportId1,
        indicatorId = projectIndicatorId1,
        value = BigDecimal(40),
        progressNotes = "progress notes 1",
        projectsComments = null,
        status = ReportIndicatorStatus.OnTrack,
    )

    insertPublishedProjectIndicatorTarget(
        projectIndicatorId = projectIndicatorId2,
        year = 2025,
        target = null,
    )
    insertPublishedReportProjectIndicator(
        reportId = reportId1,
        indicatorId = projectIndicatorId2,
        value = null,
        projectsComments = null,
        status = null,
    )

    insertPublishedAutoCalculatedIndicatorTarget(
        indicator = AutoCalculatedIndicator.SeedsCollected,
        year = 2025,
        target = BigDecimal(6),
    )
    insertPublishedReportAutoCalculatedIndicator(
        reportId = reportId1,
        indicator = AutoCalculatedIndicator.SeedsCollected,
        value = BigDecimal(6),
        projectsComments = null,
        status = ReportIndicatorStatus.OffTrack,
    )

    insertPublishedCommonIndicatorBaseline(
        commonIndicatorId = commonIndicatorId2,
        baseline = 200,
        endTarget = BigDecimal(250),
    )

    insertPublishedProjectIndicatorBaseline(
        projectIndicatorId = projectIndicatorId2,
        baseline = 210,
        endTarget = BigDecimal(220),
    )

    insertPublishedAutoCalculatedIndicatorBaseline(
        indicator = AutoCalculatedIndicator.SeedsCollected,
        baseline = 300,
        endTarget = BigDecimal(400),
    )

    reportId2 =
        insertReport(
            startDate = LocalDate.of(2025, 4, 1),
            endDate = LocalDate.of(2025, 6, 30),
            quarter = ReportQuarter.Q2,
        )
    insertPublishedReport(
        startDate = LocalDate.of(2025, 4, 1),
        endDate = LocalDate.of(2025, 6, 30),
        quarter = ReportQuarter.Q2,
        publishedTime = Instant.ofEpochSecond(1),
        targetPlanningMethod = ReportTargetPlanningMethod.YearByYear,
    )
  }

  private fun expectedReport1() =
      PublishedReportModel(
          achievements = listOf("achievement 1", "achievement 2"),
          additionalComments = "additional comments",
          autoCalculatedIndicators =
              listOf(
                  PublishedReportIndicatorModel(
                      baseline = BigDecimal.valueOf(300),
                      classId = IndicatorClass.LifetimeCumulative,
                      category = AutoCalculatedIndicator.SeedsCollected.categoryId,
                      currentYearProgress =
                          listOf(
                              PublishedCumulativeIndicatorProgressModel(
                                  quarter = ReportQuarter.Q1,
                                  value = BigDecimal(6),
                              )
                          ),
                      description = AutoCalculatedIndicator.SeedsCollected.description,
                      endOfProjectTarget = BigDecimal.valueOf(400),
                      indicatorId = AutoCalculatedIndicator.SeedsCollected,
                      level = AutoCalculatedIndicator.SeedsCollected.levelId,
                      name = AutoCalculatedIndicator.SeedsCollected.jsonValue,
                      precision = AutoCalculatedIndicator.SeedsCollected.precision,
                      refId = AutoCalculatedIndicator.SeedsCollected.refId,
                      previousYearCumulativeTotal = BigDecimal("61"),
                      progressNotes = null,
                      projectsComments = null,
                      status = ReportIndicatorStatus.OffTrack,
                      target = BigDecimal(6),
                      unit = "Seeds",
                      value = BigDecimal(6),
                  ),
              ),
          challenges =
              listOf(
                  ReportChallengeModel("challenge 1", "mitigation 1"),
                  ReportChallengeModel("challenge 2", "mitigation 2"),
              ),
          commonIndicators =
              listOf(
                  PublishedReportIndicatorModel(
                      baseline = BigDecimal.valueOf(200),
                      category = IndicatorCategory.Community,
                      classId = IndicatorClass.LifetimeCumulative,
                      currentYearProgress =
                          listOf(
                              PublishedCumulativeIndicatorProgressModel(
                                  quarter = ReportQuarter.Q1,
                                  value = BigDecimal(180),
                              )
                          ),
                      description = "Common Indicator Description 2",
                      endOfProjectTarget = BigDecimal.valueOf(250),
                      indicatorId = commonIndicatorId2,
                      level = IndicatorLevel.Outcome,
                      name = "Common Indicator 2",
                      precision = 0,
                      previousYearCumulativeTotal = BigDecimal("222"),
                      progressNotes = "progress notes 2",
                      projectsComments = "Underperformance justification 2",
                      refId = "1.1.1",
                      status = ReportIndicatorStatus.AtRisk,
                      target = BigDecimal(200),
                      unit = null,
                      value = BigDecimal(180),
                  ),
                  PublishedReportIndicatorModel(
                      category = IndicatorCategory.Climate,
                      classId = IndicatorClass.LifetimeCumulative,
                      currentYearProgress =
                          listOf(
                              PublishedCumulativeIndicatorProgressModel(
                                  quarter = ReportQuarter.Q1,
                                  value = BigDecimal(120),
                              )
                          ),
                      description = "Common Indicator Description 1",
                      endOfProjectTarget = null,
                      indicatorId = commonIndicatorId1,
                      level = IndicatorLevel.Output,
                      name = "Common Indicator 1",
                      precision = 0,
                      previousYearCumulativeTotal = BigDecimal("220"),
                      progressNotes = null,
                      projectsComments = null,
                      refId = "1.1.2",
                      status = ReportIndicatorStatus.Achieved,
                      target = BigDecimal(100),
                      unit = null,
                      value = BigDecimal(120),
                  ),
              ),
          endDate = LocalDate.of(2025, 3, 31),
          financialSummaries = "financial summaries",
          highlights = "highlights",
          photos =
              listOf(
                  ReportPhotoModel(fileId = fileId1, caption = "photo caption 1"),
                  ReportPhotoModel(fileId = fileId2, caption = "photo caption 2"),
              ),
          projectId = projectId,
          projectIndicators =
              listOf(
                  PublishedReportIndicatorModel(
                      baseline = null,
                      category = IndicatorCategory.Biodiversity,
                      classId = IndicatorClass.LifetimeCumulative,
                      currentYearProgress =
                          listOf(
                              PublishedCumulativeIndicatorProgressModel(
                                  quarter = ReportQuarter.Q1,
                                  value = BigDecimal(40),
                              )
                          ),
                      description = "Project Indicator Description 1",
                      endOfProjectTarget = null,
                      indicatorId = projectIndicatorId1,
                      level = IndicatorLevel.Output,
                      name = "Project Indicator 1",
                      precision = 0,
                      previousYearCumulativeTotal = BigDecimal("110"),
                      progressNotes = "progress notes 1",
                      projectsComments = null,
                      refId = "1.2.1",
                      status = ReportIndicatorStatus.OnTrack,
                      target = null,
                      unit = "%",
                      value = BigDecimal(40),
                  ),
                  PublishedReportIndicatorModel(
                      baseline = BigDecimal.valueOf(210),
                      category = IndicatorCategory.ProjectObjectives,
                      classId = IndicatorClass.LifetimeCumulative,
                      currentYearProgress = emptyList(),
                      description = "Project Indicator Description 2",
                      endOfProjectTarget = BigDecimal.valueOf(220),
                      indicatorId = projectIndicatorId2,
                      level = IndicatorLevel.Outcome,
                      name = "Project Indicator 2",
                      precision = 0,
                      previousYearCumulativeTotal = BigDecimal("112"),
                      progressNotes = null,
                      projectsComments = null,
                      refId = "1.2.11",
                      status = null,
                      target = null,
                      unit = "USD",
                      value = null,
                  ),
              ),
          projectName = dealName,
          publishedBy = user.userId,
          publishedTime = Instant.EPOCH,
          quarter = ReportQuarter.Q1,
          reportId = reportId1,
          startDate = LocalDate.of(2025, 1, 1),
          targetPlanningMethod = ReportTargetPlanningMethod.EndDate,
      )

  private fun expectedReport2() =
      PublishedReportModel(
          achievements = emptyList(),
          additionalComments = null,
          // indicators are only included in current quarter if they have a published value
          autoCalculatedIndicators = emptyList(),
          challenges = emptyList(),
          commonIndicators = emptyList(),
          endDate = LocalDate.of(2025, 6, 30),
          financialSummaries = null,
          highlights = null,
          photos = emptyList(),
          projectId = projectId,
          projectIndicators = emptyList(),
          projectName = dealName,
          publishedBy = user.userId,
          publishedTime = Instant.ofEpochSecond(1),
          quarter = ReportQuarter.Q2,
          reportId = reportId2,
          startDate = LocalDate.of(2025, 4, 1),
          targetPlanningMethod = ReportTargetPlanningMethod.YearByYear,
      )
}
