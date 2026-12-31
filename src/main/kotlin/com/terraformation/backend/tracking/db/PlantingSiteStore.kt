package com.terraformation.backend.tracking.db

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.event.PlantingSiteTimeZoneChangedEvent
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.EntityLocker
import com.terraformation.backend.db.IdentifierGenerator
import com.terraformation.backend.db.NumericIdentifierType
import com.terraformation.backend.db.ProjectInDifferentOrganizationException
import com.terraformation.backend.db.ProjectNotFoundException
import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.attach
import com.terraformation.backend.db.default_schema.OperationId
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.SpeciesIdConverter
import com.terraformation.backend.db.default_schema.UserType
import com.terraformation.backend.db.default_schema.sequences.EVENT_LOG_OPERATION_ID_SEQ
import com.terraformation.backend.db.default_schema.tables.references.USERS
import com.terraformation.backend.db.forMultiset
import com.terraformation.backend.db.tracking.MonitoringPlotHistoryId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.MonitoringPlotIdConverter
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationPlotStatus
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantingSiteHistoryId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.PlotCountRecommendationResolution
import com.terraformation.backend.db.tracking.PlotPrecisionLevel
import com.terraformation.backend.db.tracking.PlotSelectionMode
import com.terraformation.backend.db.tracking.StratumHistoryId
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.SubstratumHistoryId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.db.tracking.tables.daos.MonitoringPlotsDao
import com.terraformation.backend.db.tracking.tables.daos.PlantingSitesDao
import com.terraformation.backend.db.tracking.tables.daos.StrataDao
import com.terraformation.backend.db.tracking.tables.daos.SubstrataDao
import com.terraformation.backend.db.tracking.tables.pojos.MonitoringPlotsRow
import com.terraformation.backend.db.tracking.tables.pojos.PlantingSitesRow
import com.terraformation.backend.db.tracking.tables.pojos.StrataRow
import com.terraformation.backend.db.tracking.tables.pojos.SubstrataRow
import com.terraformation.backend.db.tracking.tables.records.ObservationStratumVariabilityRecord
import com.terraformation.backend.db.tracking.tables.records.ObservationsRecord
import com.terraformation.backend.db.tracking.tables.records.PlantingSiteHistoriesRecord
import com.terraformation.backend.db.tracking.tables.records.StratumHistoriesRecord
import com.terraformation.backend.db.tracking.tables.records.StratumPlotSelectionParametersRecord
import com.terraformation.backend.db.tracking.tables.records.SubstratumHistoriesRecord
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOT_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_REQUESTED_SUBSTRATA
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_STRATUM_VARIABILITY
import com.terraformation.backend.db.tracking.tables.references.PLANTINGS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITES
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITE_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITE_POPULATIONS
import com.terraformation.backend.db.tracking.tables.references.SIMPLIFIED_PLANTING_SITES
import com.terraformation.backend.db.tracking.tables.references.SIMPLIFIED_PLANTING_SITE_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.SIMPLIFIED_STRATA
import com.terraformation.backend.db.tracking.tables.references.SIMPLIFIED_STRATUM_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.SIMPLIFIED_SUBSTRATA
import com.terraformation.backend.db.tracking.tables.references.SIMPLIFIED_SUBSTRATUM_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.STRATA
import com.terraformation.backend.db.tracking.tables.references.STRATUM_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.STRATUM_PLOT_SELECTION_PARAMETERS
import com.terraformation.backend.db.tracking.tables.references.STRATUM_POPULATIONS
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATA
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATUM_HISTORIES
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATUM_POPULATIONS
import com.terraformation.backend.gis.CountryDetector
import com.terraformation.backend.log.perClassLogger
import com.terraformation.backend.ratelimit.RateLimitedEventPublisher
import com.terraformation.backend.tracking.edit.MonitoringPlotEdit
import com.terraformation.backend.tracking.edit.PlantingSiteEdit
import com.terraformation.backend.tracking.edit.StratumEdit
import com.terraformation.backend.tracking.edit.SubstratumEdit
import com.terraformation.backend.tracking.event.DefaultPlotPrecisionLevelChangedEvent
import com.terraformation.backend.tracking.event.DefaultPlotPrecisionLevelChangedEventValues
import com.terraformation.backend.tracking.event.PlantingSiteDeletionStartedEvent
import com.terraformation.backend.tracking.event.PlantingSiteHistoryCreatedEvent
import com.terraformation.backend.tracking.event.PlantingSiteMapEditedEvent
import com.terraformation.backend.tracking.event.PlantingSitePlotCountsUpdatedEvent
import com.terraformation.backend.tracking.event.StratumDensityUpdatedEvent
import com.terraformation.backend.tracking.event.StratumPlotCountsUpdatedEvent
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEvent
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEventSource
import com.terraformation.backend.tracking.event.SubstratumDeletionStartedEvent
import com.terraformation.backend.tracking.event.SurvivalRateIncludesTempPlotsChangedEvent
import com.terraformation.backend.tracking.event.SurvivalRateIncludesTempPlotsChangedEventValues
import com.terraformation.backend.tracking.model.AnyPlantingSiteModel
import com.terraformation.backend.tracking.model.AnyStratumModel
import com.terraformation.backend.tracking.model.AnySubstratumModel
import com.terraformation.backend.tracking.model.DensityChangedEventModel
import com.terraformation.backend.tracking.model.ExistingPlantingSiteModel
import com.terraformation.backend.tracking.model.ExistingStratumModel
import com.terraformation.backend.tracking.model.ExistingSubstratumModel
import com.terraformation.backend.tracking.model.MONITORING_PLOT_SIZE_INT
import com.terraformation.backend.tracking.model.MonitoringPlotHistoryModel
import com.terraformation.backend.tracking.model.MonitoringPlotModel
import com.terraformation.backend.tracking.model.NewPlantingSiteModel
import com.terraformation.backend.tracking.model.NewStratumModel
import com.terraformation.backend.tracking.model.NewSubstratumModel
import com.terraformation.backend.tracking.model.ObservationModule
import com.terraformation.backend.tracking.model.ObservationStratumVariabilityModel
import com.terraformation.backend.tracking.model.PermanentPlotPlacementRequest
import com.terraformation.backend.tracking.model.PlantingSiteDepth
import com.terraformation.backend.tracking.model.PlantingSiteHistoryEventModel
import com.terraformation.backend.tracking.model.PlantingSiteHistoryEventType
import com.terraformation.backend.tracking.model.PlantingSiteHistoryModel
import com.terraformation.backend.tracking.model.PlantingSiteModel
import com.terraformation.backend.tracking.model.PlantingSiteReportedPlantTotals
import com.terraformation.backend.tracking.model.ReplacementResult
import com.terraformation.backend.tracking.model.StratumHistoryModel
import com.terraformation.backend.tracking.model.StratumPlotCounts
import com.terraformation.backend.tracking.model.SubstratumHistoryModel
import com.terraformation.backend.tracking.model.VariabilityCalculator
import com.terraformation.backend.util.GeometrySimplifier
import com.terraformation.backend.util.Turtle
import com.terraformation.backend.util.calculateAreaHectares
import com.terraformation.backend.util.equalsIgnoreScale
import com.terraformation.backend.util.equalsOrBothNull
import com.terraformation.backend.util.findLargestOverlap
import com.terraformation.backend.util.letIf
import com.terraformation.backend.util.letIfNotNull
import jakarta.inject.Named
import java.math.BigDecimal
import java.time.Instant
import java.time.InstantSource
import java.time.LocalDate
import org.geotools.referencing.CRS
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Record
import org.jooq.TableField
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.MultiPolygon
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.Polygon
import org.springframework.context.ApplicationEventPublisher

@Named
class PlantingSiteStore(
    private val clock: InstantSource,
    private val countryDetector: CountryDetector,
    private val dslContext: DSLContext,
    private val entityLocker: EntityLocker,
    private val eventPublisher: ApplicationEventPublisher,
    private val geometrySimplifier: GeometrySimplifier,
    private val identifierGenerator: IdentifierGenerator,
    private val monitoringPlotsDao: MonitoringPlotsDao,
    private val parentFetcher: ParentFetcher,
    private val plantingSitesDao: PlantingSitesDao,
    private val rateLimitedEventPublisher: RateLimitedEventPublisher,
    private val strataDao: StrataDao,
    private val substrataDao: SubstrataDao,
) {
  private val log = perClassLogger()

  private val monitoringPlotBoundaryField = MONITORING_PLOTS.BOUNDARY.forMultiset()

  fun fetchSiteById(
      plantingSiteId: PlantingSiteId,
      depth: PlantingSiteDepth,
      simplified: Boolean = false,
  ): ExistingPlantingSiteModel {
    requirePermissions { readPlantingSite(plantingSiteId) }

    return fetchSitesByCondition(PLANTING_SITES.ID.eq(plantingSiteId), depth, simplified)
        .firstOrNull() ?: throw PlantingSiteNotFoundException(plantingSiteId)
  }

  fun fetchSitesByOrganizationId(
      organizationId: OrganizationId,
      depth: PlantingSiteDepth = PlantingSiteDepth.Site,
      simplified: Boolean = false,
  ): List<ExistingPlantingSiteModel> {
    requirePermissions { readOrganization(organizationId) }

    return fetchSitesByCondition(
        PLANTING_SITES.ORGANIZATION_ID.eq(organizationId),
        depth,
        simplified,
    )
  }

  fun fetchSitesByProjectId(
      projectId: ProjectId,
      depth: PlantingSiteDepth = PlantingSiteDepth.Site,
      simplified: Boolean = false,
  ): List<ExistingPlantingSiteModel> {
    requirePermissions { readProject(projectId) }

    return fetchSitesByCondition(PLANTING_SITES.PROJECT_ID.eq(projectId), depth, simplified)
  }

  fun fetchSiteHistoryById(
      plantingSiteId: PlantingSiteId,
      plantingSiteHistoryId: PlantingSiteHistoryId,
      depth: PlantingSiteDepth,
      simplified: Boolean = false,
  ): PlantingSiteHistoryModel {
    requirePermissions { readPlantingSite(plantingSiteId) }

    return fetchSiteHistoriesByCondition(
            PLANTING_SITE_HISTORIES.PLANTING_SITE_ID.eq(plantingSiteId)
                .and(PLANTING_SITE_HISTORIES.ID.eq(plantingSiteHistoryId)),
            depth,
            simplified,
        )
        .firstOrNull() ?: throw PlantingSiteHistoryNotFoundException(plantingSiteHistoryId)
  }

  /**
   * Returns the list of changes to a planting site's map, newest first. The earliest version of the
   * map is reported as the site's creation; later versions are reported as edits. Sites that have
   * never had a map have no events.
   */
  fun fetchSiteHistoryEvents(plantingSiteId: PlantingSiteId): List<PlantingSiteHistoryEventModel> {
    requirePermissions { readPlantingSite(plantingSiteId) }

    val records =
        with(PLANTING_SITE_HISTORIES) {
          dslContext
              .select(ID, CREATED_BY, CREATED_TIME, USERS.FIRST_NAME, USERS.LAST_NAME)
              .from(PLANTING_SITE_HISTORIES)
              .leftJoin(USERS)
              .on(CREATED_BY.eq(USERS.ID))
              .where(PLANTING_SITE_ID.eq(plantingSiteId))
              .orderBy(CREATED_TIME.desc(), ID.desc())
              .fetch()
        }

    return records.mapIndexed { index, record ->
      PlantingSiteHistoryEventModel(
          createdBy = record[PLANTING_SITE_HISTORIES.CREATED_BY]!!,
          createdByName =
              TerrawareUser.makeFullName(record[USERS.FIRST_NAME], record[USERS.LAST_NAME]),
          createdTime = record[PLANTING_SITE_HISTORIES.CREATED_TIME]!!,
          historyId = record[PLANTING_SITE_HISTORIES.ID]!!,
          type =
              if (index == records.lastIndex) {
                PlantingSiteHistoryEventType.Created
              } else {
                PlantingSiteHistoryEventType.Edited
              },
      )
    }
  }

  /**
   * Returns the plot numbers for a set of monitoring plot IDs at a particular site. This can be
   * used to fetch plot numbers for plots that aren't associated with substrata; those plots aren't
   * included in the hierarchy returned by site-level functions like [fetchSiteById].)
   */
  fun fetchMonitoringPlotNumbers(
      plantingSiteId: PlantingSiteId,
      monitoringPlotIds: Collection<MonitoringPlotId>,
  ): Map<MonitoringPlotId, Long> {
    requirePermissions { readPlantingSite(plantingSiteId) }

    if (monitoringPlotIds.isEmpty()) {
      return emptyMap()
    }

    return with(MONITORING_PLOTS) {
      dslContext
          .select(ID, PLOT_NUMBER)
          .from(MONITORING_PLOTS)
          .where(PLANTING_SITE_ID.eq(plantingSiteId))
          .and(ID.`in`(monitoringPlotIds))
          .fetchMap(ID.asNonNullable(), PLOT_NUMBER.asNonNullable())
    }
  }

  private fun fetchSitesByCondition(
      condition: Condition,
      depth: PlantingSiteDepth,
      simplified: Boolean,
  ): List<ExistingPlantingSiteModel> {
    val boundaryField =
        if (simplified) {
          DSL.coalesce(SIMPLIFIED_PLANTING_SITES.BOUNDARY, PLANTING_SITES.BOUNDARY)
        } else {
          PLANTING_SITES.BOUNDARY
        }

    val exclusionField =
        if (simplified) {
          DSL.coalesce(SIMPLIFIED_PLANTING_SITES.EXCLUSION, PLANTING_SITES.EXCLUSION)
        } else {
          PLANTING_SITES.EXCLUSION
        }

    val strataField =
        if (depth != PlantingSiteDepth.Site) {
          strataMultiset(depth, simplified)
        } else {
          null
        }

    val adHocPlotsField =
        if (depth == PlantingSiteDepth.Plot) {
          monitoringPlotsMultiset(
              PLANTING_SITES.ID.eq(MONITORING_PLOTS.PLANTING_SITE_ID)
                  .and(MONITORING_PLOTS.IS_AD_HOC.isTrue)
          )
        } else {
          null
        }

    val exteriorPlotsField =
        if (depth == PlantingSiteDepth.Plot) {
          monitoringPlotsMultiset(
              PLANTING_SITES.ID.eq(MONITORING_PLOTS.PLANTING_SITE_ID)
                  .and(MONITORING_PLOTS.SUBSTRATUM_ID.isNull)
                  .and(MONITORING_PLOTS.IS_AD_HOC.isFalse)
          )
        } else {
          null
        }

    val observationPlotCondition =
        OBSERVATION_PLOTS.MONITORING_PLOT_ID.`in`(
            DSL.select(MONITORING_PLOTS.ID)
                .from(MONITORING_PLOTS)
                .where(MONITORING_PLOTS.PLANTING_SITE_ID.eq(PLANTING_SITES.ID))
        )
    val latestObservationIdField = latestObservationField(OBSERVATIONS.ID, observationPlotCondition)
    val latestObservationCompletedTimeField =
        latestObservationField(OBSERVATIONS.COMPLETED_TIME, observationPlotCondition)

    return dslContext
        .select(
            PLANTING_SITES.asterisk(),
            adHocPlotsField,
            boundaryField,
            exclusionField,
            exteriorPlotsField,
            latestObservationCompletedTimeField,
            latestObservationIdField,
            strataField,
        )
        .from(PLANTING_SITES)
        .letIf(simplified) {
          it.leftJoin(SIMPLIFIED_PLANTING_SITES)
              .on(PLANTING_SITES.ID.eq(SIMPLIFIED_PLANTING_SITES.PLANTING_SITE_ID))
        }
        .where(condition)
        .orderBy(PLANTING_SITES.ID)
        .fetch { record ->
          PlantingSiteModel.of(
              record,
              adHocPlotsField,
              boundaryField,
              exclusionField,
              exteriorPlotsField,
              latestObservationCompletedTimeField,
              latestObservationIdField,
              strataField,
          )
        }
  }

  private fun fetchSiteHistoriesByCondition(
      condition: Condition,
      depth: PlantingSiteDepth,
      simplified: Boolean,
  ): List<PlantingSiteHistoryModel> {
    val boundaryField =
        if (simplified) {
          DSL.coalesce(
              SIMPLIFIED_PLANTING_SITE_HISTORIES.BOUNDARY,
              PLANTING_SITE_HISTORIES.BOUNDARY,
          )
        } else {
          PLANTING_SITE_HISTORIES.BOUNDARY
        }

    val exclusionField =
        if (simplified) {
          DSL.coalesce(
              SIMPLIFIED_PLANTING_SITE_HISTORIES.EXCLUSION,
              PLANTING_SITE_HISTORIES.EXCLUSION,
          )
        } else {
          PLANTING_SITE_HISTORIES.EXCLUSION
        }

    val gridOriginField = PLANTING_SITE_HISTORIES.GRID_ORIGIN

    val strataField =
        if (depth != PlantingSiteDepth.Site) {
          stratumHistoriesMultiset(depth, simplified)
        } else {
          null
        }

    return dslContext
        .select(
            PLANTING_SITE_HISTORIES.CREATED_TIME,
            PLANTING_SITE_HISTORIES.ID,
            PLANTING_SITE_HISTORIES.PLANTING_SITE_ID,
            PLANTING_SITE_HISTORIES.AREA_HA,
            boundaryField,
            exclusionField,
            gridOriginField,
            strataField,
        )
        .from(PLANTING_SITE_HISTORIES)
        .letIf(simplified) {
          it.leftJoin(SIMPLIFIED_PLANTING_SITE_HISTORIES)
              .on(
                  PLANTING_SITE_HISTORIES.ID.eq(
                      SIMPLIFIED_PLANTING_SITE_HISTORIES.PLANTING_SITE_HISTORY_ID
                  )
              )
        }
        .where(condition)
        .orderBy(PLANTING_SITE_HISTORIES.ID.desc())
        .fetch { record ->
          PlantingSiteHistoryModel(
              areaHa = record[PLANTING_SITE_HISTORIES.AREA_HA],
              boundary = record[boundaryField] as MultiPolygon,
              createdTime = record[PLANTING_SITE_HISTORIES.CREATED_TIME]!!,
              exclusion = record[exclusionField] as? MultiPolygon,
              gridOrigin = record[gridOriginField] as? Point,
              id = record[PLANTING_SITE_HISTORIES.ID]!!,
              plantingSiteId = record[PLANTING_SITE_HISTORIES.PLANTING_SITE_ID]!!,
              strata = strataField?.let { record[it] } ?: emptyList(),
          )
        }
  }

  fun countMonitoringPlots(plantingSiteId: PlantingSiteId): Map<StratumId, Map<SubstratumId, Int>> {
    requirePermissions { readPlantingSite(plantingSiteId) }

    val countBySubstratumField =
        DSL.multiset(
                DSL.select(SUBSTRATA.ID.asNonNullable(), DSL.count())
                    .from(MONITORING_PLOTS)
                    .join(SUBSTRATA)
                    .on(MONITORING_PLOTS.SUBSTRATUM_ID.eq(SUBSTRATA.ID))
                    .where(SUBSTRATA.STRATUM_ID.eq(STRATA.ID))
                    .and(MONITORING_PLOTS.IS_AD_HOC.isFalse)
                    .groupBy(SUBSTRATA.ID)
            )
            .convertFrom { results -> results.associate { it.value1() to it.value2() } }

    return dslContext
        .select(STRATA.ID, countBySubstratumField)
        .from(STRATA)
        .where(STRATA.PLANTING_SITE_ID.eq(plantingSiteId))
        .fetchMap(STRATA.ID.asNonNullable(), countBySubstratumField)
  }

  /**
   * Returns the number of plants currently known to be planted in the substrata at a planting site.
   * Substrata that do not currently have any plants are not included in the return value. If
   * substratum A had a planting but all the plants were late reassigned to substratum B, substratum
   * A will not be included in the return value.
   */
  fun countReportedPlantsInSubstrata(plantingSiteId: PlantingSiteId): Map<SubstratumId, Long> {
    requirePermissions { readPlantingSite(plantingSiteId) }

    val sumField = DSL.sum(PLANTINGS.NUM_PLANTS)
    return dslContext
        .select(SUBSTRATA.ID.asNonNullable(), sumField)
        .from(SUBSTRATA)
        .join(PLANTINGS)
        .on(SUBSTRATA.ID.eq(PLANTINGS.SUBSTRATUM_ID))
        .where(SUBSTRATA.PLANTING_SITE_ID.eq(plantingSiteId))
        .groupBy(SUBSTRATA.ID)
        .having(sumField.gt(BigDecimal.ZERO))
        .fetch()
        .associate { it.value1() to it.value2().toLong() }
  }

  fun countReportedPlants(plantingSiteId: PlantingSiteId): PlantingSiteReportedPlantTotals {
    requirePermissions { readPlantingSite(plantingSiteId) }
    return fetchReportedPlants(PLANTING_SITES.ID.eq(plantingSiteId)).firstOrNull()
        ?: throw PlantingSiteNotFoundException(plantingSiteId)
  }

  fun countReportedPlantsForOrganization(
      organizationId: OrganizationId
  ): List<PlantingSiteReportedPlantTotals> {
    requirePermissions { readOrganization(organizationId) }
    return fetchReportedPlants(PLANTING_SITES.ORGANIZATION_ID.eq(organizationId))
  }

  fun countReportedPlantsForProject(projectId: ProjectId): List<PlantingSiteReportedPlantTotals> {
    requirePermissions { readProject(projectId) }
    return fetchReportedPlants(PLANTING_SITES.PROJECT_ID.eq(projectId))
  }

  fun createPlantingSite(newModel: NewPlantingSiteModel): ExistingPlantingSiteModel {
    requirePermissions {
      createPlantingSite(newModel.organizationId)
      newModel.projectId?.let { readProject(it) }
    }

    if (
        newModel.projectId != null &&
            newModel.organizationId != parentFetcher.getOrganizationId(newModel.projectId)
    ) {
      throw ProjectInDifferentOrganizationException()
    }

    val now = clock.instant()

    val problems = newModel.validate()
    if (problems != null) {
      throw PlantingSiteMapInvalidException(problems)
    }

    val countryCode =
        newModel.boundary?.let { boundary -> countryDetector.getCountries(boundary).singleOrNull() }

    val plantingSitesRow =
        PlantingSitesRow(
            areaHa = newModel.areaHa,
            boundary = newModel.boundary,
            countryCode = countryCode,
            createdBy = currentUser().userId,
            createdTime = now,
            description = newModel.description,
            exclusion = newModel.exclusion,
            gridOrigin = newModel.gridOrigin,
            modifiedBy = currentUser().userId,
            modifiedTime = now,
            name = newModel.name,
            organizationId = newModel.organizationId,
            defaultPlotPrecisionLevelId = newModel.defaultPlotPrecisionLevel,
            projectId = newModel.projectId,
            timeZone = newModel.timeZone,
        )

    return dslContext.transactionResult { _ ->
      plantingSitesDao.insert(plantingSitesRow)
      val plantingSiteId = plantingSitesRow.id!!

      var siteHistoryId: PlantingSiteHistoryId? = null
      if (newModel.boundary != null && newModel.gridOrigin != null) {
        val operationId = nextOperationId()
        siteHistoryId =
            insertPlantingSiteHistory(newModel, newModel.gridOrigin, now, plantingSiteId)

        newModel.strata.forEach { stratum ->
          val stratumId = createStratum(stratum, plantingSiteId, now, operationId)
          val stratumHistoryId = insertStratumHistory(stratum, siteHistoryId, stratumId)
          stratum.substrata.forEach { substratum ->
            val substratumId = createSubstratum(substratum, plantingSiteId, stratumId, now)
            insertSubstratumHistory(substratum, stratumHistoryId, substratumId)
          }
        }

        eventPublisher.publishEvent(PlantingSiteHistoryCreatedEvent(plantingSiteId, siteHistoryId))
      }

      log.info("Created planting site $plantingSiteId for organization ${newModel.organizationId}")

      fetchSiteById(plantingSiteId, PlantingSiteDepth.Substratum).copy(historyId = siteHistoryId)
    }
  }

  fun updatePlantingSite(
      plantingSiteId: PlantingSiteId,
      editFunc: (ExistingPlantingSiteModel) -> ExistingPlantingSiteModel,
  ) {
    requirePermissions { updatePlantingSite(plantingSiteId) }

    entityLocker.withLockedPlantingSite(plantingSiteId) {
      val initial = fetchSiteById(plantingSiteId, PlantingSiteDepth.Stratum)
      val edited = editFunc(initial)

      if (edited.projectId != null) {
        requirePermissions { readProject(edited.projectId) }

        if (initial.organizationId != parentFetcher.getOrganizationId(edited.projectId)) {
          throw ProjectInDifferentOrganizationException()
        }
      }

      val initialTimeZone = initial.timeZone ?: parentFetcher.getEffectiveTimeZone(plantingSiteId)
      val editedTimeZone = edited.timeZone ?: parentFetcher.getEffectiveTimeZone(plantingSiteId)
      val editedArea = edited.boundary?.calculateAreaHectares()

      val now = clock.instant()

      with(PLANTING_SITES) {
        dslContext
            .update(PLANTING_SITES)
            .set(DESCRIPTION, edited.description)
            .set(MODIFIED_BY, currentUser().userId)
            .set(MODIFIED_TIME, now)
            .set(NAME, edited.name)
            .set(PROJECT_ID, edited.projectId)
            .set(DEFAULT_PLOT_PRECISION_LEVEL_ID, edited.defaultPlotPrecisionLevel)
            .set(SURVIVAL_RATE_INCLUDES_TEMP_PLOTS, edited.survivalRateIncludesTempPlots)
            .set(TIME_ZONE, edited.timeZone)
            // Boundaries can only be updated on simple planting sites.
            .letIf(initial.strata.isEmpty()) {
              it.set(AREA_HA, editedArea).set(BOUNDARY, edited.boundary)
            }
            .where(ID.eq(plantingSiteId))
            .execute()
      }

      if (
          initial.strata.isEmpty() &&
              edited.boundary != null &&
              !edited.boundary.equalsOrBothNull(initial.boundary) ||
              !edited.exclusion.equalsOrBothNull(initial.exclusion)
      ) {
        val historiesRecord =
            PlantingSiteHistoriesRecord(
                    areaHa = editedArea,
                    boundary = edited.boundary,
                    createdBy = currentUser().userId,
                    createdTime = now,
                    exclusion = edited.exclusion,
                    gridOrigin = initial.gridOrigin,
                    plantingSiteId = plantingSiteId,
                )
                .attach(dslContext)

        historiesRecord.insert()
        val siteHistoryId = historiesRecord.id!!
        eventPublisher.publishEvent(PlantingSiteHistoryCreatedEvent(plantingSiteId, siteHistoryId))
      }

      if (initialTimeZone != editedTimeZone) {
        eventPublisher.publishEvent(
            PlantingSiteTimeZoneChangedEvent(edited, initialTimeZone, editedTimeZone)
        )
      }

      if (initial.survivalRateIncludesTempPlots != edited.survivalRateIncludesTempPlots) {
        eventPublisher.publishEvent(
            SurvivalRateIncludesTempPlotsChangedEvent(
                changedFrom =
                    SurvivalRateIncludesTempPlotsChangedEventValues(
                        survivalRateIncludesTempPlots = initial.survivalRateIncludesTempPlots
                    ),
                changedTo =
                    SurvivalRateIncludesTempPlotsChangedEventValues(
                        survivalRateIncludesTempPlots = edited.survivalRateIncludesTempPlots
                    ),
                organizationId = edited.organizationId,
                plantingSiteId = edited.id,
                plantingSiteName = edited.name,
            )
        )
      }
    }
  }

  fun applyPlantingSiteEdit(
      plantingSiteEdit: PlantingSiteEdit,
      substrataToMarkIncomplete: Set<SubstratumId> = emptySet(),
  ): ExistingPlantingSiteModel {
    val plantingSiteId = plantingSiteEdit.existingModel.id

    requirePermissions { updatePlantingSite(plantingSiteId) }

    val countryCode =
        plantingSiteEdit.desiredModel.boundary?.let {
          countryDetector.getCountries(it).singleOrNull()
        }

    return entityLocker.withLockedPlantingSite(plantingSiteId) {
      val existing = fetchSiteById(plantingSiteId, PlantingSiteDepth.Plot)
      val gridOrigin = existing.gridOrigin ?: plantingSiteEdit.desiredModel.gridOrigin
      val now = clock.instant()
      val userId = currentUser().userId
      val replacementResults = mutableListOf<ReplacementResult>()

      if (
          plantingSiteEdit.stratumEdits.all { it.isNoOp() } &&
              existing.boundary.equalsOrBothNull(plantingSiteEdit.desiredModel.boundary) &&
              existing.exclusion.equalsOrBothNull(plantingSiteEdit.desiredModel.exclusion)
      ) {
        log.debug("No-op edit for planting site $plantingSiteId")
        return@withLockedPlantingSite existing
      }

      with(PLANTING_SITES) {
        dslContext
            .update(PLANTING_SITES)
            .set(AREA_HA, plantingSiteEdit.desiredModel.areaHa)
            .set(BOUNDARY, plantingSiteEdit.desiredModel.boundary)
            .set(COUNTRY_CODE, countryCode)
            .set(EXCLUSION, plantingSiteEdit.desiredModel.exclusion)
            .set(GRID_ORIGIN, gridOrigin)
            .set(MODIFIED_BY, userId)
            .set(MODIFIED_TIME, now)
            .where(ID.eq(plantingSiteId))
            .execute()
      }

      val plantingSiteHistoryId =
          with(PLANTING_SITE_HISTORIES) {
            dslContext
                .insertInto(PLANTING_SITE_HISTORIES)
                .set(AREA_HA, plantingSiteEdit.desiredModel.areaHa)
                .set(BOUNDARY, plantingSiteEdit.desiredModel.boundary)
                .set(CREATED_BY, userId)
                .set(CREATED_TIME, now)
                .set(EXCLUSION, plantingSiteEdit.desiredModel.exclusion)
                .set(GRID_ORIGIN, gridOrigin)
                .set(PLANTING_SITE_ID, plantingSiteId)
                .returning(ID)
                .fetchOne(ID)!!
          }
      // Publish deletion events here so that listeners can look up the names of substrata now.
      // The substrata will be given temporary names below in order to allow new substrata to have
      // the same names.
      plantingSiteEdit.stratumEdits
          .flatMap { it.substratumEdits }
          .filterIsInstance<SubstratumEdit.Delete>()
          .forEach {
            eventPublisher.publishEvent(SubstratumDeletionStartedEvent(it.existingModel.id))
          }

      useTemporaryNames(plantingSiteEdit)

      val operationId = nextOperationId()
      plantingSiteEdit.stratumEdits.forEach { stratumEdit ->
        replacementResults.add(
            applyStratumEdit(
                stratumEdit,
                plantingSiteId,
                plantingSiteHistoryId,
                substrataToMarkIncomplete,
                now,
                operationId,
            )
        )
      }

      // If any strata weren't edited, we still want to include them and their substrata in the
      // site's map history.
      existing.strata.forEach { stratum ->
        if (plantingSiteEdit.stratumEdits.none { it.existingModel?.id == stratum.id }) {
          val stratumHistoryId = insertStratumHistory(stratum, plantingSiteHistoryId)
          stratum.substrata.forEach { substratum ->
            insertSubstratumHistory(substratum, stratumHistoryId)
          }
        }
      }

      updateAdHocPlotSubstrata(plantingSiteId)

      // If any monitoring plots weren't edited, we still want to include them in the history too.
      dslContext
          .select(MONITORING_PLOTS.ID.asNonNullable(), MONITORING_PLOTS.SUBSTRATUM_ID)
          .from(MONITORING_PLOTS)
          .where(MONITORING_PLOTS.PLANTING_SITE_ID.eq(plantingSiteId))
          .andNotExists(
              DSL.selectOne()
                  .from(MONITORING_PLOT_HISTORIES)
                  .where(
                      MONITORING_PLOT_HISTORIES.PLANTING_SITE_HISTORY_ID.eq(plantingSiteHistoryId)
                  )
                  .and(MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
          )
          .fetch()
          .forEach { (monitoringPlotId, substratumId) ->
            insertMonitoringPlotHistory(monitoringPlotId, plantingSiteId, substratumId)
          }

      sanityCheckAfterEdit(plantingSiteId)

      val edited = fetchSiteById(plantingSiteId, PlantingSiteDepth.Plot)

      eventPublisher.publishEvent(
          PlantingSiteMapEditedEvent(
              edited,
              plantingSiteEdit,
              ReplacementResult.merge(replacementResults),
          )
      )
      eventPublisher.publishEvent(
          PlantingSiteHistoryCreatedEvent(plantingSiteId, plantingSiteHistoryId)
      )

      edited
    }
  }

  fun upsertSimplifiedPlantingSite(
      plantingSiteId: PlantingSiteId,
      tolerance: Double? = null,
  ) {
    requirePermissions { updatePlantingSite(plantingSiteId) }

    val site = fetchSiteById(plantingSiteId, PlantingSiteDepth.Substratum)

    dslContext.transaction { _ ->
      if (site.boundary != null) {
        simplifyAndUpsertRow(
            idField = SIMPLIFIED_PLANTING_SITES.PLANTING_SITE_ID,
            id = plantingSiteId,
            boundary = site.boundary,
            exclusion = site.exclusion,
            tolerance = tolerance,
        )

        site.strata.forEach { stratum ->
          simplifyAndUpsertRow(
              idField = SIMPLIFIED_STRATA.STRATUM_ID,
              id = stratum.id,
              boundary = stratum.boundary,
              tolerance = tolerance,
          )
          stratum.substrata.forEach { substratum ->
            simplifyAndUpsertRow(
                idField = SIMPLIFIED_SUBSTRATA.SUBSTRATUM_ID,
                id = substratum.id,
                boundary = substratum.boundary,
                tolerance = tolerance,
            )
          }
        }
      }
    }
  }

  fun upsertSimplifiedPlantingSiteHistory(
      plantingSiteId: PlantingSiteId,
      plantingSiteHistoryId: PlantingSiteHistoryId,
      tolerance: Double? = null,
  ) {
    requirePermissions { updatePlantingSite(plantingSiteId) }

    val siteHistory =
        fetchSiteHistoryById(plantingSiteId, plantingSiteHistoryId, PlantingSiteDepth.Substratum)

    dslContext.transaction { _ ->
      simplifyAndUpsertRow(
          idField = SIMPLIFIED_PLANTING_SITE_HISTORIES.PLANTING_SITE_HISTORY_ID,
          id = siteHistory.id,
          boundary = siteHistory.boundary,
          exclusion = siteHistory.exclusion,
          tolerance = tolerance,
      )

      siteHistory.strata.forEach { stratumHistory ->
        simplifyAndUpsertRow(
            idField = SIMPLIFIED_STRATUM_HISTORIES.STRATUM_HISTORY_ID,
            id = stratumHistory.id,
            boundary = stratumHistory.boundary,
            tolerance = tolerance,
        )
        stratumHistory.substrata.forEach { substratumHistory ->
          simplifyAndUpsertRow(
              idField = SIMPLIFIED_SUBSTRATUM_HISTORIES.SUBSTRATUM_HISTORY_ID,
              id = substratumHistory.id,
              boundary = substratumHistory.boundary,
              tolerance = tolerance,
          )
        }
      }
    }
  }

  /**
   * Gives unique temporary names to all the strata and substrata that are being updated or deleted.
   * This is done before applying the actual stratum and substratum edits.
   *
   * Using temporary names avoids potential unique constraint violations.
   *
   * Suppose you have a site with strata A and B. You realize you mislabeled them and you really
   * want the strata to be named B and C. Without the temporary names, the system might first try to
   * rename stratum B to "C". That would bomb out with a database constraint violation because
   * stratum names are required to be unique within planting sites.
   *
   * Instead, we do it in two steps. We rename both A and B to random UUID names. Then we apply the
   * edits, which set the names to "B" and "C", neither of which collides with any of the UUIDs no
   * matter which order the updates are applied.
   *
   * Deletions are applied last, so strata and substrata that are being deleted need temporary names
   * too. Otherwise, a new stratum or substratum couldn't use the name of one that's being deleted.
   */
  private fun useTemporaryNames(plantingSiteEdit: PlantingSiteEdit) {
    val stratumIdsToUpdate =
        plantingSiteEdit.stratumEdits.mapNotNull { edit ->
          when (edit) {
            is StratumEdit.Update -> edit.existingModel.id
            is StratumEdit.Delete -> edit.existingModel.id
            is StratumEdit.Create -> null
          }
        }
    if (stratumIdsToUpdate.isNotEmpty()) {
      with(STRATA) {
        dslContext
            .update(STRATA)
            .set(NAME, DSL.uuid().cast(SQLDataType.VARCHAR))
            .where(ID.`in`(stratumIdsToUpdate))
            .execute()
      }
    }

    val substratumIdsToUpdate =
        plantingSiteEdit.stratumEdits
            .flatMap { it.substratumEdits }
            .mapNotNull { edit ->
              when (edit) {
                is SubstratumEdit.Update -> edit.existingModel.id
                is SubstratumEdit.Delete -> edit.existingModel.id
                is SubstratumEdit.Create -> null
              }
            }
    if (substratumIdsToUpdate.isNotEmpty()) {
      with(SUBSTRATA) {
        dslContext
            .update(SUBSTRATA)
            .set(NAME, DSL.uuid().cast(SQLDataType.VARCHAR))
            .where(ID.`in`(substratumIdsToUpdate))
            .execute()
      }
    }
  }

  private fun applyStratumEdit(
      edit: StratumEdit,
      plantingSiteId: PlantingSiteId,
      plantingSiteHistoryId: PlantingSiteHistoryId,
      substrataToMarkIncomplete: Set<SubstratumId>,
      now: Instant,
      operationId: OperationId,
  ): ReplacementResult {
    val replacementResults = mutableListOf<ReplacementResult>()

    when (edit) {
      is StratumEdit.Create -> {
        val stratumId = createStratum(edit.desiredModel.toNew(), plantingSiteId, now, operationId)
        val stratumHistoryId =
            insertStratumHistory(edit.desiredModel, plantingSiteHistoryId, stratumId)
        edit.substratumEdits.forEach { substratumEdit ->
          applySubstratumEdit(
              substratumEdit,
              plantingSiteId,
              stratumId,
              stratumHistoryId,
              emptySet(),
              now,
          )
        }

        replacementResults.addAll(
            applyPermanentPlotCreations(edit.monitoringPlotEdits, plantingSiteId, stratumId)
        )
      }
      is StratumEdit.Delete -> {
        replacementResults.addAll(
            edit.substratumEdits.map { substratumEdit ->
              applySubstratumEdit(
                  edit = substratumEdit,
                  plantingSiteId = plantingSiteId,
                  stratumId = edit.existingModel.id,
                  stratumHistoryId = null,
                  substrataToMarkIncomplete = emptySet(),
                  now = now,
              )
            }
        )

        val rowsDeleted =
            dslContext.deleteFrom(STRATA).where(STRATA.ID.eq(edit.existingModel.id)).execute()
        if (rowsDeleted != 1) {
          throw StratumNotFoundException(edit.existingModel.id)
        }
      }
      is StratumEdit.Update -> {
        val baselinePlotParameters = edit.desiredModel.baselinePlotCounts
        if (baselinePlotParameters.numPermanentPlots != 0) {
          throw IllegalArgumentException("Baseline surveys must have zero permanent plots")
        }
        with(STRATA) {
          val boundaryChanged =
              !edit.existingModel.boundary.equalsOrBothNull(edit.desiredModel.boundary)
          val rowsUpdated =
              dslContext
                  .update(STRATA)
                  .set(AREA_HA, edit.desiredModel.areaHa)
                  .set(BOUNDARY, edit.desiredModel.boundary)
                  .letIf(boundaryChanged) {
                    it.set(BOUNDARY_MODIFIED_BY, currentUser().userId)
                        .set(BOUNDARY_MODIFIED_TIME, now)
                  }
                  .set(INITIAL_PLANTING_DENSITY, edit.desiredModel.initialPlantingDensity)
                  .set(MODIFIED_BY, currentUser().userId)
                  .set(MODIFIED_TIME, now)
                  .set(NAME, edit.desiredModel.name)
                  .where(ID.eq(edit.existingModel.id))
                  .execute()
          if (rowsUpdated != 1) {
            throw StratumNotFoundException(edit.existingModel.id)
          }
        }
        writePlotParameters(
            edit.existingModel.id,
            ObservationType.entries.associateWith { edit.desiredModel.plotCounts(it) },
        )
        publishPlotSelectionSettingsChanged(
            source = StratumPlotSelectionSettingsChangedEventSource.Terraformation,
            edit.existingModel.id,
            plantingSiteId,
            edit.desiredModel.name,
            ObservationType.entries.associateWith { edit.desiredModel.plotCounts(it) },
            ObservationType.entries.associateWith { edit.existingModel.plotCounts(it) },
            operationId = operationId,
        )
        val stratumHistoryId =
            insertStratumHistory(
                edit.desiredModel,
                plantingSiteHistoryId,
                edit.existingModel.id,
            )

        replacementResults.addAll(
            edit.substratumEdits.map { substratumEdit ->
              applySubstratumEdit(
                  edit = substratumEdit,
                  plantingSiteId = plantingSiteId,
                  stratumId = edit.existingModel.id,
                  stratumHistoryId = stratumHistoryId,
                  substrataToMarkIncomplete = substrataToMarkIncomplete,
                  now = now,
              )
            }
        )

        // If any substrata weren't edited, we still want to include them in the site's map history.
        edit.existingModel.substrata.forEach { existingSubstratum ->
          val substratumStillInThisStratum =
              edit.desiredModel.substrata.any { it.name == existingSubstratum.name }
          val noEditForThisSubstratum =
              edit.substratumEdits.none { it.existingModel?.id == existingSubstratum.id }

          if (substratumStillInThisStratum && noEditForThisSubstratum) {
            insertSubstratumHistory(existingSubstratum, stratumHistoryId)
          }
        }

        replacementResults.addAll(
            applyPermanentPlotCreations(
                edit.monitoringPlotEdits,
                plantingSiteId,
                edit.existingModel.id,
            )
        )
      }
    }

    return ReplacementResult.merge(replacementResults)
  }

  private fun applyPermanentPlotCreations(
      edits: List<MonitoringPlotEdit.Create>,
      plantingSiteId: PlantingSiteId,
      stratumId: StratumId,
  ): List<ReplacementResult> {
    val plantingSite = fetchSiteById(plantingSiteId, PlantingSiteDepth.Plot)
    val stratum = plantingSite.strata.single { it.id == stratumId }
    val requests =
        edits
            .filter { it.permanentIndex != null }
            .groupBy { it.region }
            .map { (region, plotEdits) ->
              PermanentPlotPlacementRequest(region, plotEdits.map { it.permanentIndex!! })
            }
    if (requests.isEmpty()) {
      return emptyList()
    }

    val newPlotIds = createPermanentPlots(plantingSite, stratum, requests)
    return listOf(ReplacementResult(newPlotIds.toSet(), emptySet()))
  }

  private fun applySubstratumEdit(
      edit: SubstratumEdit,
      plantingSiteId: PlantingSiteId,
      stratumId: StratumId,
      stratumHistoryId: StratumHistoryId?,
      substrataToMarkIncomplete: Set<SubstratumId>,
      now: Instant,
  ): ReplacementResult {
    val replacementResults = mutableListOf<ReplacementResult>()

    when (edit) {
      is SubstratumEdit.Create -> {
        if (stratumHistoryId == null) {
          throw IllegalArgumentException("Substratum creation requires stratum history ID")
        }

        val substratumId =
            createSubstratum(edit.desiredModel.toNew(), plantingSiteId, stratumId, now)
        insertSubstratumHistory(edit.desiredModel, stratumHistoryId, substratumId)

        edit.monitoringPlotEdits.forEach { plotEdit ->
          replacementResults.add(
              applyMonitoringPlotEdit(plotEdit, plantingSiteId, substratumId, now)
          )
        }
      }
      is SubstratumEdit.Delete -> {
        val substratumIdToDelete = edit.existingModel.id

        // Plots in the substratum will have their substratum IDs set to null by ON DELETE SET
        // NULL. This may legitimately delete 0 rows if the parent stratum has already been deleted.
        dslContext.deleteFrom(SUBSTRATA).where(SUBSTRATA.ID.eq(substratumIdToDelete)).execute()

        replacementResults.add(
            ReplacementResult(emptySet(), edit.existingModel.monitoringPlots.map { it.id }.toSet())
        )
      }
      is SubstratumEdit.Update -> {
        if (stratumHistoryId == null) {
          throw IllegalArgumentException("Substratum update requires stratum history ID")
        }

        val substratumId = edit.existingModel.id
        val markIncomplete = substratumId in substrataToMarkIncomplete

        with(SUBSTRATA) {
          val rowsUpdated =
              dslContext
                  .update(SUBSTRATA)
                  .set(AREA_HA, edit.desiredModel.areaHa)
                  .set(BOUNDARY, edit.desiredModel.boundary)
                  .set(FULL_NAME, edit.desiredModel.fullName)
                  .set(MODIFIED_BY, currentUser().userId)
                  .set(MODIFIED_TIME, now)
                  .set(NAME, edit.desiredModel.name)
                  .let { if (markIncomplete) it.setNull(PLANTING_COMPLETED_TIME) else it }
                  .set(STRATUM_ID, stratumId)
                  .where(ID.eq(substratumId))
                  .execute()
          if (rowsUpdated != 1) {
            throw SubstratumNotFoundException(substratumId)
          }
        }

        insertSubstratumHistory(edit.desiredModel, stratumHistoryId, substratumId)

        edit.monitoringPlotEdits.forEach { plotEdit ->
          replacementResults.add(
              applyMonitoringPlotEdit(plotEdit, plantingSiteId, substratumId, now)
          )
        }
      }
    }

    return ReplacementResult.merge(replacementResults)
  }

  private fun applyMonitoringPlotEdit(
      edit: MonitoringPlotEdit,
      plantingSiteId: PlantingSiteId,
      substratumId: SubstratumId,
      now: Instant,
  ): ReplacementResult {
    return when (edit) {
      is MonitoringPlotEdit.Adopt -> {
        with(MONITORING_PLOTS) {
          dslContext
              .update(MONITORING_PLOTS)
              .set(PERMANENT_INDEX, edit.permanentIndex)
              .set(SUBSTRATUM_ID, substratumId)
              .set(MODIFIED_BY, currentUser().userId)
              .set(MODIFIED_TIME, now)
              .where(ID.eq(edit.monitoringPlotId))
              .execute()
        }

        insertMonitoringPlotHistory(edit.monitoringPlotId, plantingSiteId, substratumId)

        ReplacementResult(emptySet(), emptySet())
      }

      is MonitoringPlotEdit.Create ->
          throw IllegalStateException(
              "BUG! Monitoring plot creation should be handled at stratum level"
          )

      is MonitoringPlotEdit.Eject -> {
        with(MONITORING_PLOTS) {
          dslContext
              .update(MONITORING_PLOTS)
              .setNull(PERMANENT_INDEX)
              .setNull(SUBSTRATUM_ID)
              .set(MODIFIED_BY, currentUser().userId)
              .set(MODIFIED_TIME, now)
              .where(ID.eq(edit.monitoringPlotId))
              .execute()
        }

        insertMonitoringPlotHistory(edit.monitoringPlotId, plantingSiteId, null)

        ReplacementResult(emptySet(), setOf(edit.monitoringPlotId))
      }

      is MonitoringPlotEdit.Accept -> ReplacementResult(emptySet(), emptySet())
    }
  }

  /**
   * Do sanity checks after applying a planting site edit. Edits can be complex and we want to abort
   * them rather than leaving planting sites in inconsistent or invalid states.
   *
   * @throws IllegalStateException A sanity check failed.
   */
  private fun sanityCheckAfterEdit(plantingSiteId: PlantingSiteId) {
    // Make sure we haven't assigned the same permanent index to two plots in a stratum. We don't
    // enforce this with a database constraint because duplicate indexes are a valid intermediate
    // state while a complex edit is being applied.
    val strataWithDuplicatePermanentIndexes =
        dslContext
            .select(STRATA.ID, STRATA.NAME, MONITORING_PLOTS.PERMANENT_INDEX)
            .from(STRATA)
            .join(SUBSTRATA)
            .on(STRATA.ID.eq(SUBSTRATA.STRATUM_ID))
            .join(MONITORING_PLOTS)
            .on(SUBSTRATA.ID.eq(MONITORING_PLOTS.SUBSTRATUM_ID))
            .where(STRATA.PLANTING_SITE_ID.eq(plantingSiteId))
            .and(MONITORING_PLOTS.PERMANENT_INDEX.isNotNull)
            .groupBy(STRATA.ID, STRATA.NAME, MONITORING_PLOTS.PERMANENT_INDEX)
            .having(DSL.count().gt(1))
            .fetch { record ->
              "stratum ${record[STRATA.ID]} (${record[STRATA.NAME]}) " +
                  "index ${record[MONITORING_PLOTS.PERMANENT_INDEX]}"
            }
    if (strataWithDuplicatePermanentIndexes.isNotEmpty()) {
      val details = strataWithDuplicatePermanentIndexes.joinToString()
      throw IllegalStateException("BUG! Edit resulted in duplicate permanent indexes: $details")
    }
  }

  fun requirePlotSettingsEditable(plantingSiteId: PlantingSiteId) {
    requirePermissions { updatePlantingSite(plantingSiteId) }

    val site = fetchSiteById(plantingSiteId, PlantingSiteDepth.Site)
    if (parentFetcher.isProjectInAccelerator(site.projectId)) {
      throw AcceleratorPlotSettingsNotEditableException(plantingSiteId)
    }
  }

  fun updatePlotSelectionSettings(
      plantingSiteId: PlantingSiteId,
      defaultPlotPrecisionLevel: PlotPrecisionLevel,
      settings: Map<StratumId, Map<ObservationType, (StratumPlotCounts) -> StratumPlotCounts>>,
      source: StratumPlotSelectionSettingsChangedEventSource =
          StratumPlotSelectionSettingsChangedEventSource.UserEdit,
      observationId: ObservationId? = null,
      measuredVariability: BigDecimal? = null,
  ) {
    entityLocker.withLockedPlantingSite(plantingSiteId) {
      requirePlotSettingsEditable(plantingSiteId)

      val site = fetchSiteById(plantingSiteId, PlantingSiteDepth.Stratum)
      val strata = site.strata.associateBy { it.id }
      settings.keys.forEach { stratumId ->
        if (stratumId !in strata) {
          throw StratumNotFoundException(stratumId)
        }
      }
      val updated = settings.mapValues { (id, edits) ->
        edits.mapValues { (type, edit) -> edit(strata.getValue(id).plotCounts(type)) }
      }
      val operationId =
          if (source == StratumPlotSelectionSettingsChangedEventSource.UserEdit) {
            nextOperationId()
          } else {
            null
          }

      if (defaultPlotPrecisionLevel != site.defaultPlotPrecisionLevel) {
        with(PLANTING_SITES) {
          dslContext
              .update(PLANTING_SITES)
              .set(DEFAULT_PLOT_PRECISION_LEVEL_ID, defaultPlotPrecisionLevel)
              .set(MODIFIED_BY, currentUser().userId)
              .set(MODIFIED_TIME, clock.instant())
              .where(ID.eq(plantingSiteId))
              .execute()
        }
        eventPublisher.publishEvent(
            DefaultPlotPrecisionLevelChangedEvent(
                changedFrom =
                    DefaultPlotPrecisionLevelChangedEventValues(site.defaultPlotPrecisionLevel),
                changedTo = DefaultPlotPrecisionLevelChangedEventValues(defaultPlotPrecisionLevel),
                operationId = operationId,
                organizationId = site.organizationId,
                plantingSiteId = plantingSiteId,
                plantingSiteName = site.name,
            )
        )
      }
      val changedStrata = mutableMapOf<StratumId, Set<ObservationType>>()
      updated.forEach { (stratumId, parameters) ->
        val stratum = strata.getValue(stratumId)
        val previous = ObservationType.entries.associateWith { stratum.plotCounts(it) }
        val edited = previous + parameters
        writePlotParameters(stratumId, edited)
        clearPlotCountRecommendationOnSettingsChange(stratumId, previous, edited, source)
        publishPlotSelectionSettingsChanged(
            source,
            stratumId,
            plantingSiteId,
            stratum.name,
            edited,
            previous,
            observationId,
            measuredVariability,
            operationId,
        )
        val changedTypes =
            parameters.keys
                .filter { type ->
                  val before = previous.getValue(type)
                  val after = edited.getValue(type)
                  before.numPermanentPlots != after.numPermanentPlots ||
                      before.numTemporaryPlots != after.numTemporaryPlots
                }
                .toSet()
        if (changedTypes.isNotEmpty()) {
          changedStrata[stratumId] = changedTypes
        }
      }
      if (changedStrata.isNotEmpty()) {
        eventPublisher.publishEvent(
            PlantingSitePlotCountsUpdatedEvent(plantingSiteId, changedStrata)
        )
      }
    }
  }

  fun dismissPlotCountRecommendation(
      plantingSiteId: PlantingSiteId,
      stratumId: StratumId,
      observationId: ObservationId,
  ) {
    entityLocker.withLockedPlantingSite(plantingSiteId) {
      requirePlotSettingsEditable(plantingSiteId)

      val snapshot = fetchCurrentPlotCountRecommendation(plantingSiteId, stratumId, observationId)
      resolvePlotCountRecommendation(snapshot, PlotCountRecommendationResolution.Dismissed)
    }
  }

  fun acceptPlotCountRecommendation(
      plantingSiteId: PlantingSiteId,
      stratumId: StratumId,
      observationId: ObservationId,
  ) {
    entityLocker.withLockedPlantingSite(plantingSiteId) {
      requirePlotSettingsEditable(plantingSiteId)

      val snapshot = fetchCurrentPlotCountRecommendation(plantingSiteId, stratumId, observationId)
      val measuredVariability = BigDecimal.valueOf(snapshot.measuredVariability!!)
      val variability =
          VariabilityCalculator.clampRecommendedVariability(
              if (snapshot.recommendedPlotCount!! > snapshot.configuredPlotCountAtCompletion!!) {
                measuredVariability
              } else {
                BigDecimal.valueOf(snapshot.plausibleVariabilityHigh!!)
              },
          )
      val variance = variability.pow(2)
      val site = fetchSiteById(plantingSiteId, PlantingSiteDepth.Site)
      val monitoringSettings =
          mapOf(
              ObservationType.Monitoring to
                  { current: StratumPlotCounts ->
                    if (current.mode == PlotSelectionMode.Direct) {
                      throw PlotCountRecommendationNotAvailableException(stratumId, observationId)
                    }
                    current
                        .copy(
                            customVariance =
                                variance.takeIf { current.mode == PlotSelectionMode.Custom },
                            variance = variance,
                        )
                        .recalculatePlotCounts(ObservationType.Monitoring)
                  }
          )
      val settings = mapOf(stratumId to monitoringSettings)
      updatePlotSelectionSettings(
          plantingSiteId,
          site.defaultPlotPrecisionLevel,
          settings,
          source = StratumPlotSelectionSettingsChangedEventSource.AcceptedRecommendation,
          observationId = observationId,
          measuredVariability = measuredVariability,
      )
      resolvePlotCountRecommendation(snapshot, PlotCountRecommendationResolution.Accepted)
    }
  }

  private fun fetchCurrentPlotCountRecommendation(
      plantingSiteId: PlantingSiteId,
      stratumId: StratumId,
      observationId: ObservationId,
  ): ObservationStratumVariabilityRecord {
    if (
        !dslContext.fetchExists(
            STRATA,
            STRATA.ID.eq(stratumId),
            STRATA.PLANTING_SITE_ID.eq(plantingSiteId),
        )
    ) {
      throw StratumNotFoundException(stratumId)
    }
    val snapshot = fetchLatestStratumVariability(stratumId)
    if (
        snapshot == null ||
            snapshot.observationId != observationId ||
            snapshot.recommendedPlotCount == null ||
            snapshot.recommendationResolutionId != null
    ) {
      throw PlotCountRecommendationNotAvailableException(stratumId, observationId)
    }
    return snapshot
  }

  private fun fetchLatestStratumVariability(
      stratumId: StratumId
  ): ObservationStratumVariabilityRecord? =
      with(OBSERVATION_STRATUM_VARIABILITY) {
        dslContext
            .selectFrom(this)
            .where(stratumHistories.STRATUM_ID.eq(stratumId))
            .orderBy(observations.COMPLETED_TIME.desc(), OBSERVATION_ID.desc())
            .limit(1)
            .fetchOne()
      }

  private fun clearPlotCountRecommendationOnSettingsChange(
      stratumId: StratumId,
      previous: Map<ObservationType, StratumPlotCounts>,
      edited: Map<ObservationType, StratumPlotCounts>,
      source: StratumPlotSelectionSettingsChangedEventSource,
  ) {
    if (
        source != StratumPlotSelectionSettingsChangedEventSource.AcceptedRecommendation &&
            edited[ObservationType.Monitoring] != previous[ObservationType.Monitoring]
    ) {
      fetchLatestStratumVariability(stratumId)?.let { variability ->
        if (
            variability.recommendedPlotCount != null &&
                variability.recommendationResolutionId == null
        ) {
          resolvePlotCountRecommendation(
              variability,
              PlotCountRecommendationResolution.SettingsChanged,
          )
        }
      }
    }
  }

  private fun resolvePlotCountRecommendation(
      snapshot: ObservationStratumVariabilityRecord,
      resolution: PlotCountRecommendationResolution,
  ) {
    with(OBSERVATION_STRATUM_VARIABILITY) {
      dslContext
          .update(this)
          .set(RECOMMENDATION_RESOLUTION_ID, resolution)
          .set(RESOLVED_BY, currentUser().userId)
          .set(RESOLVED_TIME, clock.instant())
          .where(OBSERVATION_ID.eq(snapshot.observationId))
          .and(STRATUM_HISTORY_ID.eq(snapshot.stratumHistoryId))
          .execute()
    }
  }

  fun updateStratum(
      stratumId: StratumId,
      editFunc: (StrataRow) -> StrataRow,
  ) = updateStratum(stratumId, emptyMap(), editFunc)

  fun updateStratum(
      stratumId: StratumId,
      plotParameters: Map<ObservationType, StratumPlotCounts>,
      editFunc: (StrataRow) -> StrataRow,
  ) {
    requirePermissions { updateStratum(stratumId) }

    val initial = strataDao.fetchOneById(stratumId) ?: throw StratumNotFoundException(stratumId)
    val edited = editFunc(initial)

    entityLocker.withLockedPlantingSite(initial.plantingSiteId!!) {
      val plotParametersField = plotParametersMultiset
      val initialPlotParameters =
          dslContext
              .select(plotParametersField)
              .from(STRATA)
              .where(STRATA.ID.eq(stratumId))
              .fetchSingle(plotParametersField)!!
      val editedPlotParameters =
          initialPlotParameters +
              plotParameters.mapValues { (type, submitted) ->
                val current = initialPlotParameters.getValue(type)
                if (submitted.hasSameCountSettings(current)) {
                  current
                } else {
                  submitted.copy(variance = current.variance)
                }
              }

      with(STRATA) {
        dslContext
            .update(STRATA)
            .set(INITIAL_PLANTING_DENSITY, edited.initialPlantingDensity)
            .set(MODIFIED_BY, currentUser().userId)
            .set(MODIFIED_TIME, clock.instant())
            .set(NAME, edited.name)
            .set(TARGET_PLANT_DENSITY, edited.targetPlantDensity)
            .where(ID.eq(stratumId))
            .execute()
      }

      writePlotParameters(stratumId, editedPlotParameters)
      clearPlotCountRecommendationOnSettingsChange(
          stratumId,
          initialPlotParameters,
          editedPlotParameters,
          StratumPlotSelectionSettingsChangedEventSource.Terraformation,
      )
      publishPlotSelectionSettingsChanged(
          source = StratumPlotSelectionSettingsChangedEventSource.Terraformation,
          stratumId,
          initial.plantingSiteId!!,
          edited.name!!,
          editedPlotParameters,
          initialPlotParameters,
      )

      if (initial.name != edited.name) {
        with(SUBSTRATA) {
          dslContext
              .update(SUBSTRATA)
              .set(FULL_NAME, DSL.concat("${edited.name}-", NAME))
              .set(MODIFIED_BY, currentUser().userId)
              .set(MODIFIED_TIME, clock.instant())
              .where(STRATUM_ID.eq(stratumId))
              .execute()
        }

        with(STRATUM_HISTORIES) {
          val stratumHistoryId =
              dslContext
                  .select(ID)
                  .from(STRATUM_HISTORIES)
                  .where(STRATUM_ID.eq(stratumId))
                  .orderBy(ID.desc())
                  .limit(1)
                  .fetchSingle(ID)

          dslContext
              .update(STRATUM_HISTORIES)
              .set(NAME, edited.name)
              .where(ID.eq(stratumHistoryId))
              .execute()

          with(SUBSTRATUM_HISTORIES) {
            dslContext
                .update(SUBSTRATUM_HISTORIES)
                .set(FULL_NAME, DSL.concat("${edited.name}-", NAME))
                .where(STRATUM_HISTORY_ID.eq(stratumHistoryId))
                .execute()
          }
        }
      }

      // Published inside the transaction so that if observations can't be updated to match the
      // new plot counts, the change is rolled back.
      val changedObservationTypes =
          ObservationType.entries
              .filter { type ->
                val before = initialPlotParameters.getValue(type)
                val after = editedPlotParameters.getValue(type)
                before.numPermanentPlots != after.numPermanentPlots ||
                    before.numTemporaryPlots != after.numTemporaryPlots
              }
              .toSet()
      if (changedObservationTypes.isNotEmpty()) {
        eventPublisher.publishEvent(
            StratumPlotCountsUpdatedEvent(
                initial.plantingSiteId!!,
                stratumId,
                changedObservationTypes,
            )
        )
      }
    }

    val stratumName = edited.name!!
    val densityChanges =
        listOfNotNull(
            densityChange(
                DensityChangedEventModel.DensityType.Initial,
                initial.initialPlantingDensity,
                edited.initialPlantingDensity,
                stratumId,
                stratumName,
            ),
            densityChange(
                DensityChangedEventModel.DensityType.Target,
                initial.targetPlantDensity,
                edited.targetPlantDensity,
                stratumId,
                stratumName,
            ),
        )

    if (densityChanges.isNotEmpty()) {
      rateLimitedEventPublisher.publishEvent(
          StratumDensityUpdatedEvent(
              densityChanges = densityChanges,
              plantingSiteId = initial.plantingSiteId!!,
          )
      )
    }
  }

  private fun densityChange(
      type: DensityChangedEventModel.DensityType,
      previousDensity: BigDecimal?,
      newDensity: BigDecimal?,
      stratumId: StratumId,
      stratumName: String,
  ): DensityChangedEventModel? =
      if (previousDensity.equalsIgnoreScale(newDensity)) {
        null
      } else {
        DensityChangedEventModel(type, previousDensity, newDensity, stratumId, stratumName)
      }

  /**
   * Marks a substratum as having completed planting or not. The "planting completed time" value,
   * though it's a timestamp, is treated as a flag:
   * - If the existing planting completed time is null and [completed] is true, the planting
   *   completed time in the database is set to the current time.
   * - If the existing planting completed time is non-null and [completed] is false, the planting
   *   completed time in the database is cleared.
   * - Otherwise, the existing value is left as-is. That is, repeatedly calling this function with
   *   [completed] == true will not cause the planting completed time in the database to change.
   */
  fun updateSubstratumCompleted(substratumId: SubstratumId, completed: Boolean) {
    requirePermissions { updateSubstratumCompleted(substratumId) }

    val initial =
        substrataDao.fetchOneById(substratumId) ?: throw SubstratumNotFoundException(substratumId)

    val plantingCompletedTime =
        if (completed) initial.plantingCompletedTime ?: clock.instant() else null

    if (plantingCompletedTime != initial.plantingCompletedTime) {
      with(SUBSTRATA) {
        dslContext
            .update(SUBSTRATA)
            .set(PLANTING_COMPLETED_TIME, plantingCompletedTime)
            .set(MODIFIED_BY, currentUser().userId)
            .set(MODIFIED_TIME, clock.instant())
            .where(ID.eq(substratumId))
            .execute()
      }
    }
  }

  private fun nextOperationId() = OperationId(dslContext.nextval(EVENT_LOG_OPERATION_ID_SEQ))

  private fun createStratum(
      stratum: NewStratumModel,
      plantingSiteId: PlantingSiteId,
      now: Instant,
      operationId: OperationId,
  ): StratumId {
    val userId = currentUser().userId

    val baselinePlotParameters = stratum.baselinePlotCounts
    if (baselinePlotParameters.numPermanentPlots != 0) {
      throw IllegalArgumentException("Baseline surveys must have zero permanent plots")
    }
    val strataRow =
        StrataRow(
            areaHa = stratum.areaHa,
            boundary = stratum.boundary,
            boundaryModifiedBy = userId,
            boundaryModifiedTime = now,
            createdBy = userId,
            createdTime = now,
            initialPlantingDensity = stratum.initialPlantingDensity,
            modifiedBy = userId,
            modifiedTime = now,
            name = stratum.name,
            plantingSiteId = plantingSiteId,
            stableId = stratum.stableId,
            targetPlantDensity = stratum.targetPlantDensity,
        )

    strataDao.insert(strataRow)
    writePlotParameters(
        strataRow.id!!,
        ObservationType.entries.associateWith { stratum.plotCounts(it) },
    )
    publishPlotSelectionSettingsChanged(
        source = StratumPlotSelectionSettingsChangedEventSource.Terraformation,
        strataRow.id!!,
        plantingSiteId,
        stratum.name,
        ObservationType.entries.associateWith { stratum.plotCounts(it) },
        operationId = operationId,
    )

    return strataRow.id!!
  }

  private fun writePlotParameters(
      stratumId: StratumId,
      plotParameters: Map<ObservationType, StratumPlotCounts>,
  ) {
    dslContext
        .batch(
            plotParameters.map { (type, parameters) ->
              require(type != ObservationType.BaselineSurvey || parameters.numPermanentPlots == 0) {
                "Baseline surveys must have zero permanent plots"
              }
              val record =
                  StratumPlotSelectionParametersRecord(
                      customVariance = parameters.customVariance,
                      stratumId = stratumId,
                      observationTypeId = type,
                      plotSelectionModeId = parameters.mode,
                      plotPrecisionLevelId = parameters.plotPrecisionLevel,
                      errorMargin = parameters.errorMargin,
                      numPermanentPlots = parameters.numPermanentPlots,
                      numTemporaryPlots = parameters.numTemporaryPlots,
                      studentsT = parameters.studentsT,
                      variance = parameters.variance,
                  )
              dslContext
                  .insertInto(STRATUM_PLOT_SELECTION_PARAMETERS)
                  .set(record)
                  .onDuplicateKeyUpdate()
                  .set(record)
            }
        )
        .execute()
  }

  private fun publishPlotSelectionSettingsChanged(
      source: StratumPlotSelectionSettingsChangedEventSource,
      stratumId: StratumId,
      plantingSiteId: PlantingSiteId,
      stratumName: String,
      settings: Map<ObservationType, StratumPlotCounts>,
      previous: Map<ObservationType, StratumPlotCounts> = emptyMap(),
      observationId: ObservationId? = null,
      measuredVariability: BigDecimal? = null,
      operationId: OperationId? = null,
  ) {
    val changed = settings.filter { (type, counts) -> counts != previous[type] }
    if (changed.isEmpty()) {
      return
    }
    val organizationId = parentFetcher.getOrganizationId(plantingSiteId)!!
    changed.entries
        .sortedBy { it.key.id }
        .forEach { (type, counts) ->
          eventPublisher.publishEvent(
              StratumPlotSelectionSettingsChangedEvent.of(
                  organizationId = organizationId,
                  plantingSiteId = plantingSiteId,
                  stratumId = stratumId,
                  stratumName = stratumName,
                  source = source,
                  observationType = type,
                  counts = counts,
                  previous = previous[type],
                  observationId = observationId,
                  measuredVariability = measuredVariability,
                  operationId = operationId,
              )
          )
        }
  }

  private fun createSubstratum(
      substratum: NewSubstratumModel,
      plantingSiteId: PlantingSiteId,
      stratumId: StratumId,
      now: Instant = clock.instant(),
  ): SubstratumId {
    val userId = currentUser().userId

    val substrataRow =
        SubstrataRow(
            areaHa = substratum.areaHa,
            boundary = substratum.boundary,
            createdBy = userId,
            createdTime = now,
            fullName = substratum.fullName,
            modifiedBy = userId,
            modifiedTime = now,
            name = substratum.name,
            plantingCompletedTime = substratum.plantingCompletedTime,
            plantingSiteId = plantingSiteId,
            stratumId = stratumId,
            stableId = substratum.stableId,
        )

    substrataDao.insert(substrataRow)

    return substrataRow.id!!
  }

  private fun setMonitoringPlotPermanentIndex(
      monitoringPlotId: MonitoringPlotId,
      permanentIndex: Int,
  ) {
    with(MONITORING_PLOTS) {
      dslContext
          .update(MONITORING_PLOTS)
          .set(MODIFIED_BY, currentUser().userId)
          .set(MODIFIED_TIME, clock.instant())
          .set(PERMANENT_INDEX, permanentIndex)
          .where(ID.eq(monitoringPlotId))
          .execute()
    }
  }

  fun movePlantingSite(plantingSiteId: PlantingSiteId, organizationId: OrganizationId) {
    requirePermissions { movePlantingSiteToAnyOrg(plantingSiteId) }

    val userId = currentUser().userId

    log.info("User $userId moving planting site $plantingSiteId to organization $organizationId")

    with(PLANTING_SITES) {
      dslContext
          .update(PLANTING_SITES)
          .set(MODIFIED_BY, userId)
          .set(MODIFIED_TIME, clock.instant())
          .set(ORGANIZATION_ID, organizationId)
          .where(ID.eq(plantingSiteId))
          .execute()
    }
  }

  fun deletePlantingSite(plantingSiteId: PlantingSiteId) {
    requirePermissions { deletePlantingSite(plantingSiteId) }

    // Inform the system that we're about to delete the planting site and that any external
    // resources tied to it should be cleaned up.
    //
    // This is not wrapped in a transaction because listeners are expected to delete external
    // resources and then update the database to remove the references to them; if that happened
    // inside an enclosing transaction, then a listener throwing an exception could cause the system
    // to roll back the updates that recorded the successful removal of external resources by an
    // earlier one.
    //
    // There's an unavoidable tradeoff here: if a listener fails, the planting site data will end up
    // partially deleted.
    eventPublisher.publishEvent(PlantingSiteDeletionStartedEvent(plantingSiteId))

    // Deleting the planting site will trigger cascading deletes of all the dependent data. Since
    // there are some foreign-key constraints in the dependent tables that use ON DELETE SET NULL,
    // it's possible for PostgreSQL to apply updates in the wrong order and end up with a dangling
    // foreign-key reference while it's in the middle of deleting everything. To prevent that
    // from causing the delete operation to fail, we need to tell it to defer checking some of the
    // foreign-key constraints until the deletion is completely done.
    dslContext.transaction { _ ->
      dslContext.execute("SET CONSTRAINTS ALL DEFERRED")
      plantingSitesDao.deleteById(plantingSiteId)
    }
  }

  fun assignProject(projectId: ProjectId, plantingSiteIds: Collection<PlantingSiteId>) {
    requirePermissions { readProject(projectId) }

    if (plantingSiteIds.isEmpty()) {
      return
    }

    val projectOrganizationId =
        parentFetcher.getOrganizationId(projectId) ?: throw ProjectNotFoundException(projectId)
    val hasOtherOrganizationIds =
        dslContext
            .selectOne()
            .from(PLANTING_SITES)
            .where(PLANTING_SITES.ID.`in`(plantingSiteIds))
            .and(PLANTING_SITES.ORGANIZATION_ID.ne(projectOrganizationId))
            .limit(1)
            .fetch()
    if (hasOtherOrganizationIds.isNotEmpty) {
      throw ProjectInDifferentOrganizationException()
    }

    requirePermissions {
      // All planting sites are in the same organization, so it's sufficient to check permissions
      // on just one of them.
      updatePlantingSiteProject(plantingSiteIds.first())
    }

    with(PLANTING_SITES) {
      dslContext
          .update(PLANTING_SITES)
          .set(MODIFIED_BY, currentUser().userId)
          .set(MODIFIED_TIME, clock.instant())
          .set(PROJECT_ID, projectId)
          .where(ID.`in`(plantingSiteIds))
          .execute()
    }
  }

  /**
   * Returns true if the ID refers to a detailed planting site, that is, a site with strata and
   * substrata.
   */
  fun isDetailed(plantingSiteId: PlantingSiteId): Boolean {
    requirePermissions { readPlantingSite(plantingSiteId) }

    return dslContext.fetchExists(
        SUBSTRATA,
        SUBSTRATA.PLANTING_SITE_ID.eq(plantingSiteId),
    )
  }

  fun hasSubstratumPlantings(plantingSiteId: PlantingSiteId): Boolean {
    requirePermissions { readPlantingSite(plantingSiteId) }

    return dslContext.fetchExists(
        PLANTINGS,
        PLANTINGS.PLANTING_SITE_ID.eq(plantingSiteId),
        PLANTINGS.SUBSTRATUM_ID.isNotNull,
    )
  }

  fun hasPlantings(plantingSiteId: PlantingSiteId): Boolean {
    requirePermissions { readPlantingSite(plantingSiteId) }

    return dslContext.fetchExists(
        PLANTINGS,
        PLANTINGS.PLANTING_SITE_ID.eq(plantingSiteId),
    )
  }

  fun fetchOldestPlantingTime(plantingSiteId: PlantingSiteId): Instant? {
    return dslContext
        .select(DSL.min(PLANTINGS.CREATED_TIME))
        .from(PLANTINGS)
        .where(PLANTINGS.PLANTING_SITE_ID.eq(plantingSiteId))
        .fetchOne(DSL.min(PLANTINGS.CREATED_TIME))
  }

  fun fetchSitesWithSubstratumPlantings(condition: Condition): List<PlantingSiteId> {
    requirePermissions { manageNotifications() }

    return dslContext
        .select(PLANTING_SITES.ID)
        .from(PLANTING_SITES)
        .where(condition)
        .andExists(
            DSL.selectOne()
                .from(PLANTINGS)
                .where(PLANTINGS.PLANTING_SITE_ID.eq(PLANTING_SITES.ID))
                .and(PLANTINGS.SUBSTRATUM_ID.isNotNull)
        )
        .fetch(PLANTING_SITES.ID.asNonNullable())
  }

  /**
   * Makes a monitoring plot unavailable for inclusion in future observations.
   *
   * The requested plot's "is available" flag is set to false, and its permanent index is cleared.
   * If the plot was permanent, a new one with the removed index will be created next time
   * [ensurePermanentPlotsExist] is called.
   *
   * @return The plots that were modified. This is always either an empty list (if the plot was
   *   already unavailable) or a removed plots list with just the requested plot (if the plot was
   *   available before and we've just marked it as unavailable).
   */
  fun makePlotUnavailable(monitoringPlotId: MonitoringPlotId): ReplacementResult {
    val plotsRow =
        monitoringPlotsDao.fetchOneById(monitoringPlotId)
            ?: throw PlotNotFoundException(monitoringPlotId)

    requirePermissions { updatePlantingSite(plotsRow.plantingSiteId!!) }

    return if (plotsRow.isAvailable == true) {
      dslContext
          .update(MONITORING_PLOTS)
          .set(MONITORING_PLOTS.IS_AVAILABLE, false)
          .set(MONITORING_PLOTS.MODIFIED_BY, currentUser().userId)
          .set(MONITORING_PLOTS.MODIFIED_TIME, clock.instant())
          .setNull(MONITORING_PLOTS.PERMANENT_INDEX)
          .where(MONITORING_PLOTS.ID.eq(monitoringPlotId))
          .execute()

      ReplacementResult(
          addedMonitoringPlotIds = emptySet(),
          removedMonitoringPlotIds = setOf(monitoringPlotId),
      )
    } else {
      ReplacementResult(emptySet(), emptySet())
    }
  }

  /**
   * Replaces a monitoring plot's permanent index with an unused one.
   *
   * If there are existing permanent plots that haven't been used in any observations yet, uses one
   * of them; the existing plot's permanent index will be changed to the index of the plot being
   * replaced.
   *
   * If there are no existing unused permanent plots, tries to create a new one at a random location
   * in the stratum.
   *
   * If the monitoring plot has no permanent index, or there are no available places to put a new
   * permanent plot, does nothing.
   *
   * Plots that are already in the observation, whether permanent or temporary, are never chosen as
   * replacements.
   *
   * @return A result whose "added plots" property has the ID of the replacement monitoring plot and
   *   whose "removed plots" property has the ID of the requested plot, if the replacement
   *   succeeded.
   */
  fun replacePermanentIndex(
      monitoringPlotId: MonitoringPlotId,
      observationId: ObservationId,
  ): ReplacementResult {
    val plantingSiteId =
        parentFetcher.getPlantingSiteId(monitoringPlotId)
            ?: throw PlotNotFoundException(monitoringPlotId)

    requirePermissions {
      readMonitoringPlot(monitoringPlotId)
      updatePlantingSite(plantingSiteId)
    }

    return entityLocker.withLockedPlantingSite(plantingSiteId) {
      val plantingSite = fetchSiteById(plantingSiteId, PlantingSiteDepth.Plot)
      val stratum =
          plantingSite.findStratumWithMonitoringPlot(monitoringPlotId)
              ?: throw PlotNotFoundException(monitoringPlotId)
      val plot =
          stratum
              .findSubstratumWithMonitoringPlot(monitoringPlotId)
              ?.findMonitoringPlot(monitoringPlotId)
              ?: throw PlotNotFoundException(monitoringPlotId)

      if (plot.permanentIndex == null) {
        log.warn("Cannot replace non-permanent plot $monitoringPlotId")
        return@withLockedPlantingSite ReplacementResult(emptySet(), emptySet())
      }

      val observationPlotIds =
          dslContext
              .select(OBSERVATION_PLOTS.MONITORING_PLOT_ID)
              .from(OBSERVATION_PLOTS)
              .where(OBSERVATION_PLOTS.OBSERVATION_ID.eq(observationId))
              .fetch(OBSERVATION_PLOTS.MONITORING_PLOT_ID)
              .filterNotNull()
              .toSet()

      val unusedPermanentIndex = fetchUnusedPermanentIndex(stratum.id, observationId)
      val replacementPlotId =
          fetchPermanentPlotId(stratum.id, unusedPermanentIndex)
              ?: run {
                log.debug("Creating new permanent plot to use as replacement")
                createPermanentPlots(
                        plantingSite,
                        stratum,
                        listOf(
                            PermanentPlotPlacementRequest(
                                stratum.boundary,
                                listOf(unusedPermanentIndex),
                            )
                        ),
                        excludePlotIds = observationPlotIds,
                    )
                    .firstOrNull()
              }

      if (replacementPlotId != null) {
        val now = clock.instant()
        val userId = currentUser().userId

        with(MONITORING_PLOTS) {
          dslContext
              .update(MONITORING_PLOTS)
              .set(MODIFIED_BY, userId)
              .set(MODIFIED_TIME, now)
              .setNull(PERMANENT_INDEX)
              .where(ID.eq(monitoringPlotId))
              .execute()

          dslContext
              .update(MONITORING_PLOTS)
              .set(MODIFIED_BY, userId)
              .set(MODIFIED_TIME, now)
              .set(PERMANENT_INDEX, plot.permanentIndex)
              .where(ID.eq(replacementPlotId))
              .execute()
        }

        ReplacementResult(setOfNotNull(replacementPlotId), setOf(monitoringPlotId))
      } else {
        ReplacementResult(emptySet(), emptySet())
      }
    }
  }

  /**
   * Ensures that the required number of permanent plots exists in each of a planting site's strata.
   * There need to be plots with numbers from 1 to the stratum's permanent plot count.
   *
   * @return The IDs of any newly-created monitoring plots.
   */
  fun ensurePermanentPlotsExist(
      plantingSiteId: PlantingSiteId,
      observationType: ObservationType,
  ): List<MonitoringPlotId> {
    requirePermissions { updatePlantingSite(plantingSiteId) }

    return entityLocker.withLockedPlantingSite(plantingSiteId) {
      val plantingSite = fetchSiteById(plantingSiteId, PlantingSiteDepth.Plot)

      plantingSite.strata.flatMap { stratum ->
        val missingPermanentIndexes: List<Int> =
            (1..stratum.plotCounts(observationType).numPermanentPlots).filterNot {
              stratum.permanentIndexExists(it)
            }

        createPermanentPlots(
            plantingSite,
            stratum,
            listOf(PermanentPlotPlacementRequest(stratum.boundary, missingPermanentIndexes)),
        )
      }
    }
  }

  /** Creates an ad-hoc monitoring plot for a planting site with a user-supplied corner. */
  fun createAdHocMonitoringPlot(
      plantingSiteId: PlantingSiteId,
      swCorner: Point,
  ): MonitoringPlotId {
    requirePermissions { scheduleAdHocObservation(plantingSiteId) }

    val userId = currentUser().userId
    val now = clock.instant()

    val crs = CRS.decode("EPSG:${swCorner.srid}", true)

    val plotBoundary = Turtle(swCorner, crs).makePolygon { square(MONITORING_PLOT_SIZE_INT) }

    val organizationId =
        parentFetcher.getOrganizationId(plantingSiteId)
            ?: throw PlantingSiteNotFoundException(plantingSiteId)
    val plotNumber =
        identifierGenerator.generateNumericIdentifier(
            organizationId,
            NumericIdentifierType.PlotNumber,
        )

    val substratumId = plotBoundary.findLargestOverlap(fetchSubstratumBoundaries(plantingSiteId))

    val monitoringPlotsRow =
        MonitoringPlotsRow(
            boundary = plotBoundary,
            createdBy = userId,
            createdTime = now,
            isAdHoc = true,
            isAvailable = false,
            modifiedBy = userId,
            modifiedTime = now,
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            plotNumber = plotNumber,
            sizeMeters = MONITORING_PLOT_SIZE_INT,
            substratumId = substratumId,
        )
    monitoringPlotsDao.insert(monitoringPlotsRow)

    insertMonitoringPlotHistory(monitoringPlotsRow)

    return monitoringPlotsRow.id!!
  }

  fun fetchMonitoringPlotsWithoutElevation(limit: Int = 50): List<MonitoringPlotModel> {
    return dslContext
        .select(
            MONITORING_PLOTS.BOUNDARY,
            MONITORING_PLOTS.ELEVATION_METERS,
            MONITORING_PLOTS.ID,
            MONITORING_PLOTS.IS_AD_HOC,
            MONITORING_PLOTS.IS_AVAILABLE,
            MONITORING_PLOTS.PERMANENT_INDEX,
            MONITORING_PLOTS.PLOT_NUMBER,
            MONITORING_PLOTS.SIZE_METERS,
        )
        .from(MONITORING_PLOTS)
        .where(MONITORING_PLOTS.ELEVATION_METERS.isNull)
        // For non-system users, check organization memberships
        .and(
            if (currentUser().userType != UserType.System) {
              MONITORING_PLOTS.ORGANIZATION_ID.`in`(currentUser().organizationRoles.keys)
            } else {
              DSL.noCondition()
            }
        )
        .orderBy(MONITORING_PLOTS.ID.desc())
        .limit(limit)
        .fetch { record ->
          MonitoringPlotModel(
              boundary = record[MONITORING_PLOTS.BOUNDARY]!! as Polygon,
              elevationMeters = record[MONITORING_PLOTS.ELEVATION_METERS],
              id = record[MONITORING_PLOTS.ID]!!,
              isAdHoc = record[MONITORING_PLOTS.IS_AD_HOC]!!,
              isAvailable = record[MONITORING_PLOTS.IS_AVAILABLE]!!,
              permanentIndex = record[MONITORING_PLOTS.PERMANENT_INDEX],
              plotNumber = record[MONITORING_PLOTS.PLOT_NUMBER]!!,
              sizeMeters = record[MONITORING_PLOTS.SIZE_METERS]!!,
          )
        }
        .filter { currentUser().canReadMonitoringPlot(it.id) }
  }

  fun updateMonitoringPlotElevation(elevationByPlotId: Map<MonitoringPlotId, BigDecimal>): Int {

    val elevationTable =
        DSL.values(
            *elevationByPlotId
                .filter { currentUser().canUpdateMonitoringPlot(it.key) }
                .ifEmpty {
                  return 0
                }
                .map { (plotId, elevation) -> DSL.row(plotId, elevation) }
                .toTypedArray()
        )

    val plotIdField =
        elevationTable.field(0, SQLDataType.BIGINT.asConvertedDataType(MonitoringPlotIdConverter()))
    val elevationField = elevationTable.field(1, BigDecimal::class.java)

    return dslContext
        .update(MONITORING_PLOTS)
        .set(MONITORING_PLOTS.ELEVATION_METERS, elevationField)
        .from(elevationTable)
        .where(MONITORING_PLOTS.ID.eq(plotIdField))
        .execute()
  }

  /**
   * Creates permanent plots with a specific set of permanent indexes. The permanent plots may
   * include a mix of newly-created monitoring plots and plots that exist already but were only used
   * as temporary plots in the past.
   */
  private fun createPermanentPlots(
      plantingSite: ExistingPlantingSiteModel,
      stratum: ExistingStratumModel,
      requests: List<PermanentPlotPlacementRequest>,
      excludePlotIds: Set<MonitoringPlotId> = emptySet(),
  ): List<MonitoringPlotId> {
    val requestedCount = requests.sumOf { it.permanentIndexes.size }
    if (requestedCount == 0) {
      return emptyList()
    }

    val userId = currentUser().userId
    val now = clock.instant()

    if (plantingSite.gridOrigin == null) {
      throw IllegalStateException("Planting site ${plantingSite.id} has no grid origin")
    }

    val placement =
        stratum.placePermanentPlots(
            gridOrigin = plantingSite.gridOrigin,
            exclusion = plantingSite.exclusion,
            requests = requests,
            excludePlotIds = excludePlotIds,
        )
    log.info(
        "Stratum ${stratum.id}: placed ${placement.plots.size}/$requestedCount " +
            "permanent plots with ${placement.spacingMeters}m spacing"
    )

    return placement.plots.map { (plotBoundary, permanentIndex) ->
      val existingPlot = stratum.findMonitoringPlot(plotBoundary)

      if (existingPlot != null) {
        if (existingPlot.permanentIndex != null) {
          throw IllegalStateException("Cannot place new permanent plot over existing one")
        }

        setMonitoringPlotPermanentIndex(existingPlot.id, permanentIndex)

        existingPlot.id
      } else {
        val substratum =
            stratum.findSubstratum(plotBoundary)
                ?: throw IllegalStateException(
                    "Stratum ${stratum.id} not fully covered by substrata"
                )
        val plotNumber =
            identifierGenerator.generateNumericIdentifier(
                plantingSite.organizationId,
                NumericIdentifierType.PlotNumber,
            )

        val monitoringPlotsRow =
            MonitoringPlotsRow(
                boundary = plotBoundary,
                createdBy = userId,
                createdTime = now,
                isAdHoc = false,
                modifiedBy = userId,
                modifiedTime = now,
                organizationId = plantingSite.organizationId,
                permanentIndex = permanentIndex,
                plantingSiteId = plantingSite.id,
                substratumId = substratum.id,
                plotNumber = plotNumber,
                sizeMeters = MONITORING_PLOT_SIZE_INT,
            )

        monitoringPlotsDao.insert(monitoringPlotsRow)

        insertMonitoringPlotHistory(monitoringPlotsRow)

        monitoringPlotsRow.id!!
      }
    }
  }

  fun createTemporaryPlot(
      plantingSiteId: PlantingSiteId,
      stratumId: StratumId,
      plotBoundary: Polygon,
  ): MonitoringPlotId {
    requirePermissions { updatePlantingSite(plantingSiteId) }

    val userId = currentUser().userId
    val now = clock.instant()

    return entityLocker.withLockedPlantingSite(plantingSiteId) {
      val plantingSite = fetchSiteById(plantingSiteId, PlantingSiteDepth.Plot)
      val stratum =
          plantingSite.strata.singleOrNull { it.id == stratumId }
              ?: throw StratumNotFoundException(stratumId)

      val existingPlotId = stratum.findMonitoringPlot(plotBoundary)?.id
      if (existingPlotId != null) {
        existingPlotId
      } else {
        val plotNumber =
            identifierGenerator.generateNumericIdentifier(
                plantingSite.organizationId,
                NumericIdentifierType.PlotNumber,
            )
        val substratum =
            stratum.findSubstratum(plotBoundary)
                ?: throw IllegalStateException("Stratum $stratumId not fully covered by substrata")

        val monitoringPlotsRow =
            MonitoringPlotsRow(
                boundary = plotBoundary,
                createdBy = userId,
                createdTime = now,
                isAdHoc = false,
                modifiedBy = userId,
                modifiedTime = now,
                organizationId = plantingSite.organizationId,
                plantingSiteId = plantingSiteId,
                substratumId = substratum.id,
                plotNumber = plotNumber,
                sizeMeters = MONITORING_PLOT_SIZE_INT,
            )
        monitoringPlotsDao.insert(monitoringPlotsRow)

        insertMonitoringPlotHistory(monitoringPlotsRow)

        monitoringPlotsRow.id!!
      }
    }
  }

  private fun <T> latestObservationField(
      observationsTableField: TableField<ObservationsRecord, T>,
      observationPlotCondition: Condition,
  ): Field<T?> =
      DSL.field(
          DSL.select(observationsTableField)
              .from(OBSERVATIONS)
              .join(OBSERVATION_PLOTS)
              .on(OBSERVATION_PLOTS.OBSERVATION_ID.eq(OBSERVATIONS.ID))
              .where(OBSERVATIONS.IS_AD_HOC.isFalse)
              .and(OBSERVATIONS.hasModule(ObservationModule.PlantSurvival))
              .and(OBSERVATIONS.COMPLETED_TIME.isNotNull)
              .and(OBSERVATION_PLOTS.STATUS_ID.eq(ObservationPlotStatus.Completed))
              .and(observationPlotCondition)
              .orderBy(OBSERVATIONS.COMPLETED_TIME.desc())
              .limit(1)
      )

  private fun monitoringPlotsMultiset(condition: Condition): Field<List<MonitoringPlotModel>> {
    return DSL.multiset(
            DSL.select(
                    MONITORING_PLOTS.ELEVATION_METERS,
                    MONITORING_PLOTS.ID,
                    MONITORING_PLOTS.IS_AD_HOC,
                    MONITORING_PLOTS.IS_AVAILABLE,
                    MONITORING_PLOTS.PERMANENT_INDEX,
                    MONITORING_PLOTS.PLOT_NUMBER,
                    MONITORING_PLOTS.SIZE_METERS,
                    monitoringPlotBoundaryField,
                )
                .from(MONITORING_PLOTS)
                .where(condition)
                .orderBy(MONITORING_PLOTS.PLOT_NUMBER)
        )
        .convertFrom { result ->
          result.map { record ->
            MonitoringPlotModel(
                boundary = record[monitoringPlotBoundaryField]!! as Polygon,
                elevationMeters = record[MONITORING_PLOTS.ELEVATION_METERS],
                id = record[MONITORING_PLOTS.ID]!!,
                isAdHoc = record[MONITORING_PLOTS.IS_AD_HOC]!!,
                isAvailable = record[MONITORING_PLOTS.IS_AVAILABLE]!!,
                permanentIndex = record[MONITORING_PLOTS.PERMANENT_INDEX],
                plotNumber = record[MONITORING_PLOTS.PLOT_NUMBER]!!,
                sizeMeters = record[MONITORING_PLOTS.SIZE_METERS]!!,
            )
          }
        }
  }

  private val monitoringPlotHistoriesMultiset =
      DSL.multiset(
              DSL.select(
                      MONITORING_PLOT_HISTORIES.CREATED_BY,
                      MONITORING_PLOT_HISTORIES.CREATED_TIME,
                      MONITORING_PLOT_HISTORIES.ID,
                      MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID,
                      MONITORING_PLOTS.SIZE_METERS,
                      monitoringPlotBoundaryField,
                  )
                  .from(MONITORING_PLOT_HISTORIES)
                  .join(MONITORING_PLOTS)
                  .on(MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
                  .where(
                      SUBSTRATUM_HISTORIES.ID.eq(MONITORING_PLOT_HISTORIES.SUBSTRATUM_HISTORY_ID)
                  )
                  .and(MONITORING_PLOTS.IS_AD_HOC.isFalse)
                  .orderBy(MONITORING_PLOTS.PLOT_NUMBER)
          )
          .convertFrom { result ->
            result.map { record ->
              MonitoringPlotHistoryModel(
                  boundary = record[monitoringPlotBoundaryField]!! as Polygon,
                  createdBy = record[MONITORING_PLOT_HISTORIES.CREATED_BY]!!,
                  createdTime = record[MONITORING_PLOT_HISTORIES.CREATED_TIME]!!,
                  id = record[MONITORING_PLOT_HISTORIES.ID]!!,
                  monitoringPlotId = record[MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID]!!,
                  sizeMeters = record[MONITORING_PLOTS.SIZE_METERS]!!,
              )
            }
          }

  private fun substrataMultiset(
      depth: PlantingSiteDepth,
      simplified: Boolean,
  ): Field<List<ExistingSubstratumModel>> {
    val boundaryField =
        if (simplified) {
          DSL.coalesce(SIMPLIFIED_SUBSTRATA.BOUNDARY, SUBSTRATA.BOUNDARY).forMultiset()
        } else {
          SUBSTRATA.BOUNDARY.forMultiset()
        }

    val monitoringPlotsField =
        if (depth == PlantingSiteDepth.Plot) {
          monitoringPlotsMultiset(
              DSL.and(
                  SUBSTRATA.ID.eq(MONITORING_PLOTS.SUBSTRATUM_ID),
                  MONITORING_PLOTS.IS_AD_HOC.isFalse(),
              )
          )
        } else {
          null
        }

    val observationPlotCondition =
        OBSERVATION_PLOTS.MONITORING_PLOT_ID.`in`(
            DSL.select(MONITORING_PLOTS.ID)
                .from(MONITORING_PLOTS)
                .where(MONITORING_PLOTS.SUBSTRATUM_ID.eq(SUBSTRATA.ID))
        )

    val latestObservationCompletedTimeField =
        latestObservationField(OBSERVATIONS.COMPLETED_TIME, observationPlotCondition)
    val latestObservationIdField = latestObservationField(OBSERVATIONS.ID, observationPlotCondition)
    val latestObservationNumPlots =
        DSL.field(
            DSL.selectCount()
                .from(OBSERVATION_PLOTS)
                .where(observationPlotCondition)
                .and(OBSERVATION_PLOTS.OBSERVATION_ID.eq(latestObservationIdField))
                .and(OBSERVATION_PLOTS.STATUS_ID.eq(ObservationPlotStatus.Completed))
        )

    val latestCompletedPlotTimeField =
        DSL.field(
            DSL.select(DSL.max(OBSERVATION_PLOTS.COMPLETED_TIME))
                .from(OBSERVATION_PLOTS)
                .where(OBSERVATION_PLOTS.OBSERVATION_ID.eq(OBSERVATIONS.ID))
                .and(OBSERVATION_PLOTS.STATUS_ID.eq(ObservationPlotStatus.Completed))
                .and(
                    OBSERVATION_PLOTS.monitoringPlotHistories.substratumHistories.SUBSTRATUM_ID.eq(
                        SUBSTRATA.ID
                    )
                )
        )
    val latestCompletedPlotDateField =
        DSL.field(
            "({0} AT TIME ZONE COALESCE({1}, {2}, 'UTC'))::date",
            LocalDate::class.java,
            latestCompletedPlotTimeField,
            OBSERVATIONS.plantingSites.TIME_ZONE,
            OBSERVATIONS.plantingSites.organizations.TIME_ZONE,
        )
    val baselineIsFinished =
        OBSERVATIONS.STATE_ID.`in`(ObservationState.Completed, ObservationState.Abandoned)
    val latestBaselineSurveyDateField =
        DSL.`when`(baselineIsFinished, latestCompletedPlotDateField)
            .otherwise(OBSERVATIONS.START_DATE)
    val latestBaselineSurveyField =
        DSL.multiset(
                DSL.select(
                        OBSERVATIONS.ID,
                        latestBaselineSurveyDateField,
                        OBSERVATIONS.STATE_ID,
                    )
                    .from(OBSERVATIONS)
                    .where(OBSERVATIONS.OBSERVATION_TYPE_ID.eq(ObservationType.BaselineSurvey))
                    .and(
                        DSL.or(
                            DSL.and(baselineIsFinished, latestCompletedPlotTimeField.isNotNull),
                            DSL.and(
                                OBSERVATIONS.STATE_ID.`in`(
                                    ObservationState.Upcoming,
                                    ObservationState.InProgress,
                                    ObservationState.Overdue,
                                ),
                                DSL.exists(
                                    DSL.selectOne()
                                        .from(OBSERVATION_REQUESTED_SUBSTRATA)
                                        .where(
                                            OBSERVATION_REQUESTED_SUBSTRATA.OBSERVATION_ID.eq(
                                                OBSERVATIONS.ID
                                            )
                                        )
                                        .and(
                                            OBSERVATION_REQUESTED_SUBSTRATA.SUBSTRATUM_ID.eq(
                                                SUBSTRATA.ID
                                            )
                                        )
                                ),
                            ),
                        )
                    )
                    .orderBy(latestBaselineSurveyDateField.desc(), OBSERVATIONS.ID.desc())
                    .limit(1)
            )
            .convertFrom { it.firstOrNull() }

    return DSL.multiset(
            DSL.select(
                    SUBSTRATA.AREA_HA,
                    boundaryField,
                    SUBSTRATA.FULL_NAME,
                    SUBSTRATA.ID,
                    latestBaselineSurveyField,
                    latestObservationCompletedTimeField,
                    latestObservationIdField,
                    latestObservationNumPlots,
                    monitoringPlotsField,
                    SUBSTRATA.NAME,
                    SUBSTRATA.OBSERVED_TIME,
                    SUBSTRATA.PLANTING_COMPLETED_TIME,
                    SUBSTRATA.STABLE_ID,
                )
                .from(SUBSTRATA)
                .letIf(simplified) {
                  it.leftJoin(SIMPLIFIED_SUBSTRATA)
                      .on(SUBSTRATA.ID.eq(SIMPLIFIED_SUBSTRATA.SUBSTRATUM_ID))
                }
                .where(STRATA.ID.eq(SUBSTRATA.STRATUM_ID))
                .orderBy(SUBSTRATA.FULL_NAME)
        )
        .convertFrom { result ->
          result.map { record: Record ->
            val latestObservationId = record[latestObservationIdField]
            val latestBaselineSurvey = record[latestBaselineSurveyField]
            ExistingSubstratumModel(
                areaHa = record[SUBSTRATA.AREA_HA]!!,
                boundary = record[boundaryField]!! as MultiPolygon,
                fullName = record[SUBSTRATA.FULL_NAME]!!,
                id = record[SUBSTRATA.ID]!!,
                latestBaselineSurveyDate = latestBaselineSurvey?.get(latestBaselineSurveyDateField),
                latestBaselineSurveyId = latestBaselineSurvey?.get(OBSERVATIONS.ID),
                latestBaselineSurveyStatus = latestBaselineSurvey?.get(OBSERVATIONS.STATE_ID),
                latestObservationCompletedTime = record[latestObservationCompletedTimeField],
                latestObservationId = latestObservationId,
                latestObservationNumPlots =
                    latestObservationId?.let { record[latestObservationNumPlots] },
                monitoringPlots = monitoringPlotsField?.let { record[it] } ?: emptyList(),
                name = record[SUBSTRATA.NAME]!!,
                observedTime = record[SUBSTRATA.OBSERVED_TIME],
                plantingCompletedTime = record[SUBSTRATA.PLANTING_COMPLETED_TIME],
                stableId = record[SUBSTRATA.STABLE_ID]!!,
            )
          }
        }
  }

  private fun substratumHistoriesMultiset(
      depth: PlantingSiteDepth,
      simplified: Boolean,
  ): Field<List<SubstratumHistoryModel>> {
    val plotsField = if (depth == PlantingSiteDepth.Plot) monitoringPlotHistoriesMultiset else null
    val boundaryField =
        if (simplified) {
          DSL.coalesce(SIMPLIFIED_SUBSTRATUM_HISTORIES.BOUNDARY, SUBSTRATUM_HISTORIES.BOUNDARY)
              .forMultiset()
        } else {
          SUBSTRATUM_HISTORIES.BOUNDARY.forMultiset()
        }

    return DSL.multiset(
            DSL.select(
                    SUBSTRATUM_HISTORIES.AREA_HA,
                    SUBSTRATUM_HISTORIES.FULL_NAME,
                    SUBSTRATUM_HISTORIES.ID,
                    SUBSTRATUM_HISTORIES.NAME,
                    SUBSTRATUM_HISTORIES.SUBSTRATUM_ID,
                    SUBSTRATUM_HISTORIES.STABLE_ID,
                    boundaryField,
                    plotsField,
                )
                .from(SUBSTRATUM_HISTORIES)
                .letIf(simplified) {
                  it.leftJoin(SIMPLIFIED_SUBSTRATUM_HISTORIES)
                      .on(
                          SUBSTRATUM_HISTORIES.ID.eq(
                              SIMPLIFIED_SUBSTRATUM_HISTORIES.SUBSTRATUM_HISTORY_ID
                          )
                      )
                }
                .where(STRATUM_HISTORIES.ID.eq(SUBSTRATUM_HISTORIES.STRATUM_HISTORY_ID))
                .orderBy(SUBSTRATUM_HISTORIES.FULL_NAME)
        )
        .convertFrom { result ->
          result.map { record: Record ->
            SubstratumHistoryModel(
                record[SUBSTRATUM_HISTORIES.AREA_HA]!!,
                record[boundaryField] as MultiPolygon,
                record[SUBSTRATUM_HISTORIES.FULL_NAME]!!,
                record[SUBSTRATUM_HISTORIES.ID]!!,
                plotsField?.let { record[it] } ?: emptyList(),
                record[SUBSTRATUM_HISTORIES.NAME]!!,
                record[SUBSTRATUM_HISTORIES.SUBSTRATUM_ID],
                record[SUBSTRATUM_HISTORIES.STABLE_ID]!!,
            )
          }
        }
  }

  private val latestStratumVariabilityField: Field<ObservationStratumVariabilityModel?> =
      with(OBSERVATION_STRATUM_VARIABILITY) {
        DSL.multiset(
                DSL.selectFrom(this)
                    .where(stratumHistories.STRATUM_ID.eq(STRATA.ID))
                    .orderBy(observations.COMPLETED_TIME.desc(), OBSERVATION_ID.desc())
                    .limit(1)
            )
            .convertFrom { it.firstOrNull()?.let(ObservationStratumVariabilityModel::of) }
      }

  private fun strataMultiset(
      depth: PlantingSiteDepth,
      simplified: Boolean,
  ): Field<List<ExistingStratumModel>> {
    val boundaryField =
        if (simplified) {
          DSL.coalesce(SIMPLIFIED_STRATA.BOUNDARY, STRATA.BOUNDARY).forMultiset()
        } else {
          STRATA.BOUNDARY.forMultiset()
        }

    val substrataField =
        if (depth == PlantingSiteDepth.Substratum || depth == PlantingSiteDepth.Plot) {
          substrataMultiset(depth, simplified)
        } else {
          null
        }

    val observationPlotCondition =
        OBSERVATION_PLOTS.MONITORING_PLOT_ID.`in`(
            DSL.select(MONITORING_PLOTS.ID)
                .from(MONITORING_PLOTS)
                .join(SUBSTRATA)
                .on(SUBSTRATA.ID.eq(MONITORING_PLOTS.SUBSTRATUM_ID))
                .where(SUBSTRATA.STRATUM_ID.eq(STRATA.ID))
        )
    val latestObservationIdField = latestObservationField(OBSERVATIONS.ID, observationPlotCondition)
    val latestObservationCompletedTimeField =
        latestObservationField(OBSERVATIONS.COMPLETED_TIME, observationPlotCondition)

    val plotParametersField = plotParametersMultiset
    return DSL.multiset(
            DSL.select(
                    STRATA.AREA_HA,
                    plotParametersField,
                    boundaryField,
                    STRATA.BOUNDARY_MODIFIED_TIME,
                    STRATA.ID,
                    STRATA.INITIAL_PLANTING_DENSITY,
                    latestObservationCompletedTimeField,
                    latestObservationIdField,
                    latestStratumVariabilityField,
                    STRATA.NAME,
                    STRATA.STABLE_ID,
                    substrataField,
                    STRATA.TARGET_PLANT_DENSITY,
                )
                .from(STRATA)
                .letIf(simplified) {
                  it.leftJoin(SIMPLIFIED_STRATA).on(STRATA.ID.eq(SIMPLIFIED_STRATA.STRATUM_ID))
                }
                .where(PLANTING_SITES.ID.eq(STRATA.PLANTING_SITE_ID))
                .orderBy(STRATA.NAME)
        )
        .convertFrom { result ->
          result.map { record: Record ->
            ExistingStratumModel(
                areaHa = record[STRATA.AREA_HA]!!,
                baselinePlotCounts =
                    record[plotParametersField]!!.getValue(ObservationType.BaselineSurvey),
                biomassPlotCounts =
                    record[plotParametersField]!!.getValue(ObservationType.BiomassMeasurements),
                boundary = record[boundaryField]!! as MultiPolygon,
                boundaryModifiedTime = record[STRATA.BOUNDARY_MODIFIED_TIME]!!,
                id = record[STRATA.ID]!!,
                initialPlantingDensity = record[STRATA.INITIAL_PLANTING_DENSITY]!!,
                latestObservationCompletedTime = record[latestObservationCompletedTimeField],
                latestObservationId = record[latestObservationIdField],
                latestObservationVariability = record[latestStratumVariabilityField],
                name = record[STRATA.NAME]!!,
                plantPlotCounts =
                    record[plotParametersField]!!.getValue(ObservationType.Monitoring),
                stableId = record[STRATA.STABLE_ID]!!,
                substrata = substrataField?.let { record[it] } ?: emptyList(),
                targetPlantDensity = record[STRATA.TARGET_PLANT_DENSITY],
            )
          }
        }
  }

  private val plotParametersMultiset: Field<Map<ObservationType, StratumPlotCounts>> =
      with(STRATUM_PLOT_SELECTION_PARAMETERS) {
        DSL.multiset(
                DSL.select(
                        CUSTOM_VARIANCE,
                        ERROR_MARGIN,
                        NUM_PERMANENT_PLOTS,
                        NUM_TEMPORARY_PLOTS,
                        OBSERVATION_TYPE_ID,
                        PLOT_SELECTION_MODE_ID,
                        PLOT_PRECISION_LEVEL_ID,
                        STUDENTS_T,
                        VARIANCE,
                    )
                    .from(STRATUM_PLOT_SELECTION_PARAMETERS)
                    .where(STRATUM_ID.eq(STRATA.ID))
            )
            .convertFrom { result ->
              result.associate { record ->
                record[OBSERVATION_TYPE_ID]!! to
                    StratumPlotCounts(
                        customVariance = record[CUSTOM_VARIANCE],
                        errorMargin = record[ERROR_MARGIN]!!,
                        mode = record[PLOT_SELECTION_MODE_ID]!!,
                        plotPrecisionLevel = record[PLOT_PRECISION_LEVEL_ID],
                        numPermanentPlots = record[NUM_PERMANENT_PLOTS]!!,
                        numTemporaryPlots = record[NUM_TEMPORARY_PLOTS]!!,
                        studentsT = record[STUDENTS_T]!!,
                        variance = record[VARIANCE]!!,
                    )
              }
            }
      }

  private fun stratumHistoriesMultiset(
      depth: PlantingSiteDepth,
      simplified: Boolean,
  ): Field<List<StratumHistoryModel>> {
    val boundaryField =
        if (simplified) {
          DSL.coalesce(SIMPLIFIED_STRATUM_HISTORIES.BOUNDARY, STRATUM_HISTORIES.BOUNDARY)
              .forMultiset()
        } else {
          STRATUM_HISTORIES.BOUNDARY.forMultiset()
        }

    val substrataField =
        if (depth == PlantingSiteDepth.Substratum || depth == PlantingSiteDepth.Plot) {
          substratumHistoriesMultiset(depth, simplified)
        } else {
          null
        }

    return DSL.multiset(
            DSL.select(
                    STRATUM_HISTORIES.AREA_HA,
                    STRATUM_HISTORIES.ID,
                    STRATUM_HISTORIES.NAME,
                    STRATUM_HISTORIES.STRATUM_ID,
                    STRATUM_HISTORIES.STABLE_ID,
                    boundaryField,
                    substrataField,
                )
                .from(STRATUM_HISTORIES)
                .letIf(simplified) {
                  it.leftJoin(SIMPLIFIED_STRATUM_HISTORIES)
                      .on(STRATUM_HISTORIES.ID.eq(SIMPLIFIED_STRATUM_HISTORIES.STRATUM_HISTORY_ID))
                }
                .where(PLANTING_SITE_HISTORIES.ID.eq(STRATUM_HISTORIES.PLANTING_SITE_HISTORY_ID))
                .orderBy(STRATUM_HISTORIES.NAME)
        )
        .convertFrom { result ->
          result.map { record: Record ->
            StratumHistoryModel(
                record[STRATUM_HISTORIES.AREA_HA]!!,
                record[boundaryField] as MultiPolygon,
                record[STRATUM_HISTORIES.ID]!!,
                record[STRATUM_HISTORIES.NAME]!!,
                substrataField?.let { record[it]!! } ?: emptyList(),
                record[STRATUM_HISTORIES.STRATUM_ID],
                record[STRATUM_HISTORIES.STABLE_ID]!!,
            )
          }
        }
  }

  private fun fetchPermanentPlotId(
      stratumId: StratumId,
      permanentIndex: Int,
  ): MonitoringPlotId? {
    return dslContext
        .select(MONITORING_PLOTS.ID)
        .from(MONITORING_PLOTS)
        .join(SUBSTRATA)
        .on(MONITORING_PLOTS.SUBSTRATUM_ID.eq(SUBSTRATA.ID))
        .where(SUBSTRATA.STRATUM_ID.eq(stratumId))
        .and(MONITORING_PLOTS.PERMANENT_INDEX.eq(permanentIndex))
        .fetchOne(MONITORING_PLOTS.ID)
  }

  /**
   * Returns the index of a permanent plot that hasn't been used in any observations yet and isn't
   * in the supplied observation. If all existing permanent indexes have already been used, returns
   * a number 1 greater than the current maximum permanent index; the caller will have to create the
   * plot.
   */
  private fun fetchUnusedPermanentIndex(stratumId: StratumId, observationId: ObservationId): Int {
    val previouslyUsedField =
        DSL.exists(
                DSL.selectOne()
                    .from(OBSERVATION_PLOTS)
                    .where(OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
                    .and(
                        OBSERVATION_PLOTS.IS_PERMANENT.eq(true)
                            .or(OBSERVATION_PLOTS.OBSERVATION_ID.eq(observationId))
                    )
            )
            .asNonNullable()

    val (maxIndex, maxIndexWasPreviouslyUsed) =
        dslContext
            .select(MONITORING_PLOTS.PERMANENT_INDEX.asNonNullable(), previouslyUsedField)
            .from(MONITORING_PLOTS)
            .join(SUBSTRATA)
            .on(MONITORING_PLOTS.SUBSTRATUM_ID.eq(SUBSTRATA.ID))
            .where(SUBSTRATA.STRATUM_ID.eq(stratumId))
            .and(MONITORING_PLOTS.PERMANENT_INDEX.isNotNull)
            .orderBy(MONITORING_PLOTS.PERMANENT_INDEX.desc(), previouslyUsedField.desc())
            .limit(1)
            .fetchOne() ?: throw IllegalStateException("Could not query stratum's permanent plots")

    return if (maxIndexWasPreviouslyUsed) {
      maxIndex + 1
    } else {
      maxIndex
    }
  }

  private fun <ID> speciesCountMultiset(
      scopeIdField: TableField<*, ID?>,
      tableIdField: Field<ID>,
  ): Field<List<PlantingSiteReportedPlantTotals.Species>> {
    val table = scopeIdField.table!!

    val speciesIdField =
        table.field("species_id", SQLDataType.BIGINT.asConvertedDataType(SpeciesIdConverter()))!!
    val totalPlantsField = table.field("total_plants", Int::class.java)!!

    return DSL.multiset(
            DSL.select(
                    speciesIdField,
                    totalPlantsField,
                )
                .from(table)
                .where(tableIdField.eq(scopeIdField))
                .orderBy(speciesIdField)
        )
        .convertFrom { result ->
          result.map { record ->
            PlantingSiteReportedPlantTotals.Species(
                id = record[speciesIdField],
                totalPlants = record[totalPlantsField],
            )
          }
        }
  }

  private fun fetchReportedPlants(condition: Condition): List<PlantingSiteReportedPlantTotals> {
    val substratumSpeciesField =
        speciesCountMultiset(
            SUBSTRATUM_POPULATIONS.SUBSTRATUM_ID,
            SUBSTRATA.ID,
        )

    val substrataField =
        DSL.multiset(
                DSL.select(SUBSTRATA.ID, substratumSpeciesField)
                    .from(SUBSTRATA)
                    .where(SUBSTRATA.STRATUM_ID.eq(STRATA.ID))
                    .orderBy(SUBSTRATA.ID)
            )
            .convertFrom { result ->
              result.map { record ->
                val species = record[substratumSpeciesField]
                val totalPlants = species.sumOf { it.totalPlants }
                val totalSpecies = species.size

                PlantingSiteReportedPlantTotals.Substratum(
                    record[SUBSTRATA.ID]!!,
                    species = species,
                    totalPlants = totalPlants,
                    totalSpecies = totalSpecies,
                )
              }
            }

    val stratumSpeciesField = speciesCountMultiset(STRATUM_POPULATIONS.STRATUM_ID, STRATA.ID)
    val strataField =
        DSL.multiset(
                DSL.select(
                        STRATA.ID,
                        STRATA.AREA_HA,
                        STRATA.INITIAL_PLANTING_DENSITY,
                        stratumSpeciesField,
                        substrataField,
                    )
                    .from(STRATA)
                    .where(STRATA.PLANTING_SITE_ID.eq(PLANTING_SITES.ID))
                    .orderBy(STRATA.ID)
            )
            .convertFrom { result ->
              result.map { record ->
                val targetPlants =
                    record[STRATA.AREA_HA.asNonNullable()] *
                        record[STRATA.INITIAL_PLANTING_DENSITY.asNonNullable()]

                val species = record[stratumSpeciesField]
                val totalPlants = species.sumOf { it.totalPlants }
                val totalSpecies = species.size

                PlantingSiteReportedPlantTotals.Stratum(
                    id = record[STRATA.ID.asNonNullable()],
                    substrata = record[substrataField],
                    species = species,
                    targetPlants = targetPlants.toInt(),
                    totalPlants = totalPlants,
                    totalSpecies = totalSpecies,
                )
              }
            }

    val siteSpeciesField =
        speciesCountMultiset(PLANTING_SITE_POPULATIONS.PLANTING_SITE_ID, PLANTING_SITES.ID)

    return dslContext
        .select(PLANTING_SITES.ID, siteSpeciesField, strataField)
        .from(PLANTING_SITES)
        .where(condition)
        .orderBy(PLANTING_SITES.ID)
        .fetch { record ->
          val species = record[siteSpeciesField]
          PlantingSiteReportedPlantTotals(
              id = record[PLANTING_SITES.ID]!!,
              strata = record[strataField],
              species = record[siteSpeciesField],
              totalPlants = species.sumOf { it.totalPlants },
              totalSpecies = species.size,
          )
        }
  }

  private fun fetchSubstratumBoundaries(
      plantingSiteId: PlantingSiteId
  ): Map<SubstratumId, Geometry> =
      dslContext
          .select(SUBSTRATA.ID, SUBSTRATA.BOUNDARY)
          .from(SUBSTRATA)
          .where(SUBSTRATA.PLANTING_SITE_ID.eq(plantingSiteId))
          .orderBy(SUBSTRATA.ID)
          .fetchMap(SUBSTRATA.ID.asNonNullable(), SUBSTRATA.BOUNDARY.asNonNullable())

  private fun insertPlantingSiteHistory(
      newModel: AnyPlantingSiteModel,
      gridOrigin: Point,
      now: Instant,
      plantingSiteId: PlantingSiteId =
          newModel.id ?: throw IllegalArgumentException("Planting site missing ID"),
  ): PlantingSiteHistoryId {
    val historiesRecord =
        PlantingSiteHistoriesRecord(
                areaHa = newModel.areaHa,
                boundary = newModel.boundary,
                createdBy = currentUser().userId,
                createdTime = now,
                exclusion = newModel.exclusion,
                gridOrigin = gridOrigin,
                plantingSiteId = plantingSiteId,
            )
            .attach(dslContext)

    historiesRecord.insert()

    return historiesRecord.id!!
  }

  private fun insertStratumHistory(
      model: AnyStratumModel,
      plantingSiteHistoryId: PlantingSiteHistoryId,
      stratumId: StratumId = model.id ?: throw IllegalArgumentException("Stratum missing ID"),
  ): StratumHistoryId {
    val historiesRecord =
        StratumHistoriesRecord(
                areaHa = model.areaHa,
                boundary = model.boundary,
                name = model.name,
                plantingSiteHistoryId = plantingSiteHistoryId,
                stratumId = stratumId,
                stableId = model.stableId,
            )
            .attach(dslContext)

    historiesRecord.insert()

    return historiesRecord.id!!
  }

  private fun insertSubstratumHistory(
      model: AnySubstratumModel,
      stratumHistoryId: StratumHistoryId,
      substratumId: SubstratumId =
          model.id ?: throw IllegalArgumentException("Substratum missing ID"),
  ): SubstratumHistoryId {
    val historiesRecord =
        SubstratumHistoriesRecord(
                areaHa = model.areaHa,
                boundary = model.boundary,
                fullName = model.fullName,
                name = model.name,
                substratumId = substratumId,
                stratumHistoryId = stratumHistoryId,
                stableId = model.stableId,
            )
            .attach(dslContext)

    historiesRecord.insert()

    return historiesRecord.id!!
  }

  private fun insertMonitoringPlotHistory(
      monitoringPlotsRow: MonitoringPlotsRow
  ): MonitoringPlotHistoryId {
    return with(monitoringPlotsRow) {
      insertMonitoringPlotHistory(id!!, plantingSiteId!!, substratumId)
    }
  }

  private fun insertMonitoringPlotHistory(
      monitoringPlotId: MonitoringPlotId,
      plantingSiteId: PlantingSiteId,
      substratumId: SubstratumId?,
  ): MonitoringPlotHistoryId {
    return with(MONITORING_PLOT_HISTORIES) {
      dslContext
          .insertInto(MONITORING_PLOT_HISTORIES)
          .set(CREATED_BY, currentUser().userId)
          .set(CREATED_TIME, clock.instant())
          .set(MONITORING_PLOT_ID, monitoringPlotId)
          .set(
              PLANTING_SITE_HISTORY_ID,
              DSL.select(DSL.max(PLANTING_SITE_HISTORIES.ID))
                  .from(PLANTING_SITE_HISTORIES)
                  .where(PLANTING_SITE_HISTORIES.PLANTING_SITE_ID.eq(plantingSiteId)),
          )
          .set(PLANTING_SITE_ID, plantingSiteId)
          .set(
              SUBSTRATUM_HISTORY_ID,
              DSL.select(DSL.max(SUBSTRATUM_HISTORIES.ID))
                  .from(SUBSTRATUM_HISTORIES)
                  .where(SUBSTRATUM_HISTORIES.SUBSTRATUM_ID.eq(substratumId)),
          )
          .set(SUBSTRATUM_ID, substratumId)
          .returning(ID)
          .fetchOne(ID)!!
    }
  }

  private fun <ID : Any> simplifyAndUpsertRow(
      idField: TableField<*, ID?>,
      id: ID,
      boundary: Geometry,
      exclusion: Geometry? = null,
      tolerance: Double? = null,
  ) {
    val table = idField.table!!

    val simplifiedBoundary = geometrySimplifier.simplify(boundary, tolerance)
    val simplifiedExclusion = exclusion?.let { geometrySimplifier.simplify(it, tolerance) }

    val boundaryField = table.field("boundary", Geometry::class.java)!!
    val exclusionField = exclusion?.let { table.field("exclusion", Geometry::class.java)!! }

    dslContext.transaction { _ ->
      dslContext
          .insertInto(table)
          .set(idField, id)
          .set(boundaryField, simplifiedBoundary)
          .letIfNotNull(exclusionField) { query, field ->
            query.set(field, simplifiedExclusion)
          }
          .onConflict()
          .doUpdate()
          .set(boundaryField, simplifiedBoundary)
          .letIfNotNull(exclusionField) { query, field ->
            query.set(field, simplifiedExclusion)
          }
          .execute()
    }
  }

  /**
   * Sets each of a planting site's ad-hoc monitoring plots to be in the substratum it overlaps the
   * most, or in no substratum if it doesn't overlap any. Returns the number of plots whose
   * substratum changed.
   */
  private fun updateAdHocPlotSubstrata(plantingSiteId: PlantingSiteId): Int {
    val substratumBoundaries = fetchSubstratumBoundaries(plantingSiteId)
    val userId = currentUser().userId

    return with(MONITORING_PLOTS) {
      dslContext
          .select(ID.asNonNullable(), BOUNDARY.asNonNullable(), SUBSTRATUM_ID)
          .from(MONITORING_PLOTS)
          .where(PLANTING_SITE_ID.eq(plantingSiteId))
          .and(IS_AD_HOC.isTrue)
          .fetch()
          .count { (monitoringPlotId, boundary, currentSubstratumId) ->
            val substratumId = boundary.findLargestOverlap(substratumBoundaries)
            if (substratumId != currentSubstratumId) {
              dslContext
                  .update(MONITORING_PLOTS)
                  .set(MODIFIED_BY, userId)
                  .set(MODIFIED_TIME, clock.instant())
                  .set(SUBSTRATUM_ID, substratumId)
                  .where(ID.eq(monitoringPlotId))
                  .execute()
              true
            } else {
              false
            }
          }
    }
  }

  /**
   * Sets the substrata of a planting site's ad-hoc monitoring plots based on their locations, both
   * on the current map and on every earlier version of the map. Returns the number of plot and plot
   * history rows that changed.
   */
  fun backfillAdHocPlotSubstrata(plantingSiteId: PlantingSiteId): Int {
    return entityLocker.withLockedPlantingSite(plantingSiteId) {
      updateAdHocPlotSubstrata(plantingSiteId) + updateAdHocPlotHistorySubstrata(plantingSiteId)
    }
  }

  /**
   * Backfills ad-hoc plot substrata for every planting site that has ad-hoc plots. Returns error
   * messages by planting site ID for any sites that failed.
   */
  fun backfillAllAdHocPlotSubstrata(): Map<PlantingSiteId, String?> {
    val plantingSiteIds =
        dslContext
            .selectDistinct(MONITORING_PLOTS.PLANTING_SITE_ID)
            .from(MONITORING_PLOTS)
            .where(MONITORING_PLOTS.IS_AD_HOC.isTrue)
            .orderBy(MONITORING_PLOTS.PLANTING_SITE_ID)
            .fetch(MONITORING_PLOTS.PLANTING_SITE_ID.asNonNullable())

    val failures = mutableMapOf<PlantingSiteId, String?>()

    plantingSiteIds.forEach { plantingSiteId ->
      try {
        backfillAdHocPlotSubstrata(plantingSiteId)
      } catch (e: Exception) {
        log.warn("Failed to backfill ad-hoc plot substrata for planting site $plantingSiteId", e)
        failures[plantingSiteId] = e.message
      }
    }

    return failures
  }

  private fun updateAdHocPlotHistorySubstrata(plantingSiteId: PlantingSiteId): Int {
    val histories =
        dslContext
            .select(
                MONITORING_PLOT_HISTORIES.ID.asNonNullable(),
                MONITORING_PLOT_HISTORIES.PLANTING_SITE_HISTORY_ID.asNonNullable(),
                MONITORING_PLOT_HISTORIES.SUBSTRATUM_HISTORY_ID,
                MONITORING_PLOTS.BOUNDARY.asNonNullable(),
            )
            .from(MONITORING_PLOT_HISTORIES)
            .join(MONITORING_PLOTS)
            .on(MONITORING_PLOT_HISTORIES.MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
            .where(MONITORING_PLOTS.PLANTING_SITE_ID.eq(plantingSiteId))
            .and(MONITORING_PLOTS.IS_AD_HOC.isTrue)
            .fetch()

    val substratumHistoriesBySiteHistory =
        dslContext
            .select(
                STRATUM_HISTORIES.PLANTING_SITE_HISTORY_ID.asNonNullable(),
                SUBSTRATUM_HISTORIES.ID.asNonNullable(),
                SUBSTRATUM_HISTORIES.SUBSTRATUM_ID,
                SUBSTRATUM_HISTORIES.BOUNDARY.asNonNullable(),
            )
            .from(SUBSTRATUM_HISTORIES)
            .join(STRATUM_HISTORIES)
            .on(SUBSTRATUM_HISTORIES.STRATUM_HISTORY_ID.eq(STRATUM_HISTORIES.ID))
            .join(PLANTING_SITE_HISTORIES)
            .on(STRATUM_HISTORIES.PLANTING_SITE_HISTORY_ID.eq(PLANTING_SITE_HISTORIES.ID))
            .where(PLANTING_SITE_HISTORIES.PLANTING_SITE_ID.eq(plantingSiteId))
            .orderBy(SUBSTRATUM_HISTORIES.SUBSTRATUM_ID.asc().nullsLast(), SUBSTRATUM_HISTORIES.ID)
            .fetchGroups(STRATUM_HISTORIES.PLANTING_SITE_HISTORY_ID.asNonNullable())

    return histories.count {
        (historyId, plantingSiteHistoryId, currentSubstratumHistoryId, boundary) ->
      val candidates = substratumHistoriesBySiteHistory[plantingSiteHistoryId].orEmpty()
      val substratumHistoryId =
          boundary.findLargestOverlap(
              candidates.associate { record ->
                record[SUBSTRATUM_HISTORIES.ID.asNonNullable()] to
                    record[SUBSTRATUM_HISTORIES.BOUNDARY.asNonNullable()]
              }
          )

      if (substratumHistoryId != currentSubstratumHistoryId) {
        val substratumId =
            candidates
                .firstOrNull { it[SUBSTRATUM_HISTORIES.ID.asNonNullable()] == substratumHistoryId }
                ?.get(SUBSTRATUM_HISTORIES.SUBSTRATUM_ID)

        dslContext
            .update(MONITORING_PLOT_HISTORIES)
            .set(MONITORING_PLOT_HISTORIES.SUBSTRATUM_HISTORY_ID, substratumHistoryId)
            .set(MONITORING_PLOT_HISTORIES.SUBSTRATUM_ID, substratumId)
            .where(MONITORING_PLOT_HISTORIES.ID.eq(historyId))
            .execute()
        true
      } else {
        false
      }
    }
  }
}
