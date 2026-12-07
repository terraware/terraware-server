package com.terraformation.backend.tracking.db

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationPlotStatus
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_REQUESTED_SUBSTRATA
import com.terraformation.backend.db.tracking.tables.references.OBSERVED_PLOT_SPECIES_TOTALS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SITES
import com.terraformation.backend.db.tracking.tables.references.PLOT_T0_DENSITIES
import com.terraformation.backend.db.tracking.tables.references.PLOT_T0_OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.STRATA
import com.terraformation.backend.db.tracking.tables.references.STRATUM_T0_TEMP_DENSITIES
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATA
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATUM_POPULATIONS
import com.terraformation.backend.tracking.event.MonitoringSpeciesTotalsEditedEvent
import com.terraformation.backend.tracking.event.ObservationStateUpdatedEvent
import com.terraformation.backend.tracking.event.PlotT0DensityCreatedEvent
import com.terraformation.backend.tracking.event.PlotT0DensityUpdatedEvent
import com.terraformation.backend.tracking.event.PlotT0DensityUpdatedEventValues
import com.terraformation.backend.tracking.event.PlotT0ObservationUpdatedEvent
import com.terraformation.backend.tracking.event.PlotT0ObservationUpdatedEventValues
import com.terraformation.backend.tracking.event.StratumT0DensityCreatedEvent
import com.terraformation.backend.tracking.event.StratumT0DensityUpdatedEvent
import com.terraformation.backend.tracking.event.StratumT0DensityUpdatedEventValues
import com.terraformation.backend.tracking.event.T0PlotDataAssignedEvent
import com.terraformation.backend.tracking.event.T0StratumDataAssignedEvent
import com.terraformation.backend.tracking.model.MonitoringPlotT0StatusModel
import com.terraformation.backend.tracking.model.ObservationSpeciesDensityModel
import com.terraformation.backend.tracking.model.OptionalSpeciesDensityModel
import com.terraformation.backend.tracking.model.PlotObservationSpeciesDensityModel
import com.terraformation.backend.tracking.model.PlotSpeciesModel
import com.terraformation.backend.tracking.model.PlotT0DataModel
import com.terraformation.backend.tracking.model.PlotT0DensityChangedModel
import com.terraformation.backend.tracking.model.SiteT0DataModel
import com.terraformation.backend.tracking.model.SpeciesDensityChangedModel
import com.terraformation.backend.tracking.model.SpeciesDensityModel
import com.terraformation.backend.tracking.model.StratumT0TempDataModel
import com.terraformation.backend.tracking.model.StratumT0TempDensityChangedModel
import com.terraformation.backend.util.toPlantsPerHectare
import jakarta.inject.Named
import java.math.BigDecimal
import java.time.InstantSource
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.event.EventListener

@Named
class T0Store(
    private val clock: InstantSource,
    private val dslContext: DSLContext,
    private val eventPublisher: ApplicationEventPublisher,
) {
  fun fetchT0SiteData(plantingSiteId: PlantingSiteId): SiteT0DataModel {
    requirePermissions { readPlantingSite(plantingSiteId) }

    val plotMultiset = plotT0Multiset(plantingSiteId)
    val stratumMultiset = stratumT0TempMultiset(plantingSiteId)

    return with(PLANTING_SITES) {
      dslContext
          .select(
              SURVIVAL_RATE_INCLUDES_TEMP_PLOTS,
              plotMultiset,
              stratumMultiset,
          )
          .from(this)
          .where(ID.eq(plantingSiteId))
          .fetchOne { record ->
            SiteT0DataModel(
                plantingSiteId = plantingSiteId,
                survivalRateIncludesTempPlots = record[SURVIVAL_RATE_INCLUDES_TEMP_PLOTS]!!,
                plots = record[plotMultiset]!!,
                strata = record[stratumMultiset]!!,
            )
          }
    } ?: throw PlantingSiteNotFoundException(plantingSiteId)
  }

  fun fetchAllT0SiteDataSet(plantingSiteId: PlantingSiteId): Boolean {
    requirePermissions { readPlantingSite(plantingSiteId) }

    return isAllPermT0DataSet(plantingSiteId) &&
        (!survivalRateIncludesTempPlots(plantingSiteId) || isAllTempT0DataSet(plantingSiteId))
  }

  fun fetchMonitoringPlotsT0Status(
      plantingSiteId: PlantingSiteId,
  ): List<MonitoringPlotT0StatusModel> {
    requirePermissions { readPlantingSite(plantingSiteId) }

    val observed =
        DSL.exists(
            DSL.selectOne()
                .from(OBSERVATION_PLOTS)
                .join(OBSERVATIONS)
                .on(OBSERVATIONS.ID.eq(OBSERVATION_PLOTS.OBSERVATION_ID))
                .where(OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
                .and(completedObservationsCondition)
                .and(OBSERVATION_PLOTS.STATUS_ID.eq(ObservationPlotStatus.Completed)),
        )

    val substratumObserved =
        DSL.exists(
            DSL.selectOne()
                .from(OBSERVATION_REQUESTED_SUBSTRATA)
                .join(OBSERVATIONS)
                .on(OBSERVATIONS.ID.eq(OBSERVATION_REQUESTED_SUBSTRATA.OBSERVATION_ID))
                .where(
                    OBSERVATION_REQUESTED_SUBSTRATA.SUBSTRATUM_ID.eq(
                        MONITORING_PLOTS.SUBSTRATUM_ID,
                    ),
                )
                .and(completedObservationsCondition),
        )

    val plotSpecies = permanentPlotSpecies(plantingSiteId, requireObservations = false)
    val plotSpeciesPlotId = plotSpecies.field("plot_id", MONITORING_PLOTS.ID.dataType)!!
    val plotSpeciesSpeciesId =
        plotSpecies.field("species_id", PLOT_T0_DENSITIES.SPECIES_ID.dataType)!!

    val t0set =
        DSL.notExists(
            DSL.selectOne()
                .from(plotSpecies)
                .leftJoin(PLOT_T0_DENSITIES)
                .on(
                    PLOT_T0_DENSITIES.MONITORING_PLOT_ID.eq(plotSpeciesPlotId)
                        .and(PLOT_T0_DENSITIES.SPECIES_ID.eq(plotSpeciesSpeciesId)),
                )
                .where(plotSpeciesPlotId.eq(MONITORING_PLOTS.ID))
                .and(PLOT_T0_DENSITIES.PLOT_DENSITY.isNull),
        )

    return with(MONITORING_PLOTS) {
      dslContext
          .select(ID, observed, substratumObserved, t0set)
          .from(MONITORING_PLOTS)
          .where(PLANTING_SITE_ID.eq(plantingSiteId))
          .and(PERMANENT_INDEX.isNotNull)
          .and(IS_AD_HOC.eq(false))
          .fetch { record ->
            MonitoringPlotT0StatusModel(
                monitoringPlotId = record[ID]!!,
                observed = record[observed],
                substratumObserved = record[substratumObserved],
                t0set = record[t0set],
            )
          }
    }
  }

  /** Fetch Plots with observations and the species densities of each observation */
  fun fetchPlotObservationSpeciesDensities(
      plantingSiteId: PlantingSiteId,
  ): List<PlotObservationSpeciesDensityModel> {
    requirePermissions { readPlantingSite(plantingSiteId) }

    return with(OBSERVED_PLOT_SPECIES_TOTALS) {
      dslContext
          .select(
              MONITORING_PLOT_ID,
              OBSERVATION_ID,
              OBSERVATIONS.START_DATE,
              OBSERVATIONS.COMPLETED_TIME,
              SPECIES_ID,
              TOTAL_LIVE.plus(TOTAL_DEAD),
          )
          .from(OBSERVED_PLOT_SPECIES_TOTALS)
          .join(OBSERVATION_PLOTS)
          .on(
              OBSERVATION_PLOTS.OBSERVATION_ID.eq(OBSERVATION_ID)
                  .and(OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(MONITORING_PLOT_ID)),
          )
          .join(OBSERVATIONS)
          .on(OBSERVATIONS.ID.eq(OBSERVATION_ID))
          .join(MONITORING_PLOTS)
          .on(MONITORING_PLOTS.ID.eq(MONITORING_PLOT_ID))
          .where(OBSERVATIONS.PLANTING_SITE_ID.eq(plantingSiteId))
          .and(completedObservationsCondition)
          .and(OBSERVED_PLOT_SPECIES_TOTALS.CERTAINTY_ID.eq(RecordedSpeciesCertainty.Known))
          .and(MONITORING_PLOTS.SUBSTRATUM_ID.isNotNull)
          // currently permanent:
          .and(MONITORING_PLOTS.PERMANENT_INDEX.isNotNull)
          // has been observed at least once while it was permanent:
          .and(
              DSL.exists(
                  DSL.selectOne()
                      .from(OBSERVATION_PLOTS)
                      .join(OBSERVATIONS)
                      .on(OBSERVATION_PLOTS.OBSERVATION_ID.eq(OBSERVATIONS.ID))
                      .where(OBSERVATION_PLOTS.IS_PERMANENT.isTrue)
                      .and(OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(MONITORING_PLOT_ID))
                      .and(completedObservationsCondition),
              ),
          )
          .and(
              DSL.or(
                  OBSERVED_PLOT_SPECIES_TOTALS.TOTAL_LIVE.gt(0),
                  OBSERVED_PLOT_SPECIES_TOTALS.TOTAL_DEAD.gt(0),
              ),
          )
          .orderBy(MONITORING_PLOT_ID, OBSERVATION_ID, SPECIES_ID)
          .fetchGroups(MONITORING_PLOT_ID.asNonNullable())
          .map { (monitoringPlotId, plotRecords) ->
            PlotObservationSpeciesDensityModel(
                monitoringPlotId = monitoringPlotId,
                observations =
                    plotRecords
                        .groupBy { it[OBSERVATION_ID.asNonNullable()] }
                        .map { (observationId, observationRecords) ->
                          ObservationSpeciesDensityModel(
                              observationId = observationId,
                              observationStartDate =
                                  observationRecords.first()[OBSERVATIONS.START_DATE]!!,
                              observationCompletedTime =
                                  observationRecords.first()[OBSERVATIONS.COMPLETED_TIME]!!,
                              species =
                                  observationRecords.map { record ->
                                    SpeciesDensityModel(
                                        speciesId = record[SPECIES_ID]!!,
                                        density =
                                            record[TOTAL_LIVE.plus(TOTAL_DEAD)]!!
                                                .toBigDecimal()
                                                .toPlantsPerHectare(),
                                    )
                                  },
                          )
                        },
            )
          }
    }
  }

  fun fetchSiteSpeciesByPlot(plantingSiteId: PlantingSiteId): List<PlotSpeciesModel> {
    requirePermissions { readPlantingSite(plantingSiteId) }

    val densityField =
        DSL.round(
            SUBSTRATUM_POPULATIONS.TOTAL_PLANTS.cast(SQLDataType.NUMERIC) / SUBSTRATA.AREA_HA,
            1,
        )

    val withdrawnSpecies =
        DSL.select(
                MONITORING_PLOTS.ID,
                SUBSTRATUM_POPULATIONS.SPECIES_ID.`as`("species_id"),
                densityField.`as`("density"),
            )
            .from(MONITORING_PLOTS)
            .join(SUBSTRATUM_POPULATIONS)
            .on(MONITORING_PLOTS.SUBSTRATUM_ID.eq(SUBSTRATUM_POPULATIONS.SUBSTRATUM_ID))
            .join(SUBSTRATA)
            .on(SUBSTRATUM_POPULATIONS.SUBSTRATUM_ID.eq(SUBSTRATA.ID))
            .where(SUBSTRATA.PLANTING_SITE_ID.eq(plantingSiteId))
            .and(MONITORING_PLOTS.IS_AD_HOC.isFalse)
            .and(densityField.ge(BigDecimal.valueOf(0.05)))

    val observedNotWithdrawnSpecies =
        DSL.selectDistinct(
                MONITORING_PLOTS.ID,
                OBSERVED_PLOT_SPECIES_TOTALS.SPECIES_ID.`as`("species_id"),
                DSL.castNull(SQLDataType.NUMERIC).`as`("density"),
            )
            .from(MONITORING_PLOTS)
            .join(OBSERVED_PLOT_SPECIES_TOTALS)
            .on(OBSERVED_PLOT_SPECIES_TOTALS.MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
            .join(OBSERVATIONS)
            .on(OBSERVATIONS.ID.eq(OBSERVED_PLOT_SPECIES_TOTALS.OBSERVATION_ID))
            .where(MONITORING_PLOTS.PLANTING_SITE_ID.eq(plantingSiteId))
            .and(completedObservationsCondition)
            .and(
                DSL.or(
                    OBSERVED_PLOT_SPECIES_TOTALS.TOTAL_LIVE.gt(0),
                    OBSERVED_PLOT_SPECIES_TOTALS.TOTAL_DEAD.gt(0),
                ),
            )
            .and(OBSERVED_PLOT_SPECIES_TOTALS.CERTAINTY_ID.eq(RecordedSpeciesCertainty.Known))
            .andNotExists(
                DSL.selectOne()
                    .from(SUBSTRATUM_POPULATIONS)
                    .join(SUBSTRATA)
                    .on(SUBSTRATA.ID.eq(SUBSTRATUM_POPULATIONS.SUBSTRATUM_ID))
                    .where(
                        SUBSTRATUM_POPULATIONS.SUBSTRATUM_ID.eq(MONITORING_PLOTS.SUBSTRATUM_ID)
                            .and(
                                SUBSTRATUM_POPULATIONS.SPECIES_ID.eq(
                                    OBSERVED_PLOT_SPECIES_TOTALS.SPECIES_ID,
                                ),
                            )
                            .and(
                                DSL.round(
                                        SUBSTRATUM_POPULATIONS.TOTAL_PLANTS.cast(
                                            SQLDataType.NUMERIC,
                                        ) / SUBSTRATA.AREA_HA,
                                        1,
                                    )
                                    .ge(BigDecimal.valueOf(0.05)),
                            ),
                    ),
            )

    val combined =
        withdrawnSpecies
            .unionAll(observedNotWithdrawnSpecies)
            .orderBy(MONITORING_PLOTS.ID, DSL.field("species_id"))
            .asTable("combined")

    val plotIdField = combined.field(MONITORING_PLOTS.ID)
    val speciesIdField = combined.field("species_id")!!
    val densityResultField = combined.field("density")

    return dslContext.selectFrom(combined).fetchGroups(plotIdField).map { (plotId, records) ->
      PlotSpeciesModel(
          monitoringPlotId = plotId as MonitoringPlotId,
          species =
              records.map { record ->
                OptionalSpeciesDensityModel(
                    speciesId = record[speciesIdField] as SpeciesId,
                    density = record[densityResultField] as BigDecimal?,
                )
              },
      )
    }
  }

  fun assignT0PlotObservation(
      monitoringPlotId: MonitoringPlotId,
      observationId: ObservationId,
  ): PlotT0DensityChangedModel {
    requirePermissions { updateT0(monitoringPlotId) }

    if (!wasMonitoringPlotInObservation(monitoringPlotId, observationId)) {
      throw PlotNotInObservationException(observationId, monitoringPlotId)
    }

    if (isAdHocObservation(observationId)) {
      throw AdHocPlotNotAllowedException("Cannot use ad-hoc plot as T0 observation")
    }

    val now = clock.instant()
    val currentUserId = currentUser().userId

    val observationDensities: Map<SpeciesId, Int> =
        with(OBSERVED_PLOT_SPECIES_TOTALS) {
          dslContext
              .select(
                  SPECIES_ID,
                  TOTAL_LIVE.plus(TOTAL_DEAD),
              )
              .from(this)
              .where(
                  OBSERVATION_ID.eq(observationId)
                      .and(MONITORING_PLOT_ID.eq(monitoringPlotId))
                      .and(SPECIES_ID.isNotNull),
              )
              .fetchMap(SPECIES_ID.asNonNullable(), TOTAL_LIVE.plus(TOTAL_DEAD).asNonNullable())
        }

    // Get species withdrawn to this monitoring plot's substratum that weren't in the observation
    val withdrawnSpeciesNotInObservation: Set<SpeciesId> =
        with(SUBSTRATUM_POPULATIONS) {
          dslContext
              .select(SPECIES_ID)
              .from(this)
              .join(MONITORING_PLOTS)
              .on(SUBSTRATUM_ID.eq(MONITORING_PLOTS.SUBSTRATUM_ID))
              .where(MONITORING_PLOTS.ID.eq(monitoringPlotId))
              .and(TOTAL_PLANTS.gt(0))
              .and(SPECIES_ID.notIn(observationDensities.keys))
              .fetchSet(SPECIES_ID.asNonNullable())
        }
    // Get species from later observation that were not included in the first observation
    val observedSpeciesNotInObservation: Set<SpeciesId> =
        with(OBSERVED_PLOT_SPECIES_TOTALS) {
          dslContext
              .select(SPECIES_ID)
              .from(this)
              .join(MONITORING_PLOTS)
              .on(MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
              .join(OBSERVATIONS)
              .on(OBSERVATIONS.ID.eq(OBSERVED_PLOT_SPECIES_TOTALS.OBSERVATION_ID))
              .where(MONITORING_PLOTS.ID.eq(monitoringPlotId))
              .and(OBSERVATION_ID.ne(observationId))
              .and(completedObservationsCondition)
              .and(SPECIES_ID.notIn(observationDensities.keys))
              .and(DSL.or(TOTAL_LIVE.gt(0), TOTAL_DEAD.gt(0)))
              .fetchSet(SPECIES_ID.asNonNullable())
        }
    val speciesNotInObservation =
        withdrawnSpeciesNotInObservation.plus(observedSpeciesNotInObservation)

    val newDensities =
        observationDensities.mapValues { it.value.toBigDecimal().toPlantsPerHectare() } +
            speciesNotInObservation.associateWith { BigDecimal.ZERO }

    val speciesDensityChanges = dslContext.transactionResult { _ ->
      lockMonitoringPlot(monitoringPlotId)
      val previousT0Observation = fetchT0Observation(monitoringPlotId)
      val existingDensities = fetchExistingDensities(monitoringPlotId)

      with(PLOT_T0_OBSERVATIONS) {
        dslContext
            .insertInto(this)
            .set(MONITORING_PLOT_ID, monitoringPlotId)
            .set(OBSERVATION_ID, observationId)
            .set(CREATED_BY, currentUserId)
            .set(CREATED_TIME, now)
            .set(MODIFIED_BY, currentUserId)
            .set(MODIFIED_TIME, now)
            .onDuplicateKeyUpdate()
            .set(OBSERVATION_ID, observationId)
            .set(MODIFIED_BY, currentUserId)
            .set(MODIFIED_TIME, now)
            .execute()
      }

      with(PLOT_T0_DENSITIES) {
        // ensure no leftover densities for species that are not in this observation
        dslContext
            .deleteFrom(this)
            .where(MONITORING_PLOT_ID.eq(monitoringPlotId))
            .and(
                SPECIES_ID.notIn(
                    DSL.select(OBSERVED_PLOT_SPECIES_TOTALS.SPECIES_ID)
                        .from(OBSERVED_PLOT_SPECIES_TOTALS)
                        .where(OBSERVED_PLOT_SPECIES_TOTALS.OBSERVATION_ID.eq(observationId))
                        .and(OBSERVED_PLOT_SPECIES_TOTALS.MONITORING_PLOT_ID.eq(monitoringPlotId))
                        .and(OBSERVED_PLOT_SPECIES_TOTALS.SPECIES_ID.isNotNull),
                ),
            )
            .execute()

        var insertQuery =
            dslContext.insertInto(
                this,
                MONITORING_PLOT_ID,
                SPECIES_ID,
                PLOT_DENSITY,
                CREATED_BY,
                CREATED_TIME,
                MODIFIED_BY,
                MODIFIED_TIME,
            )

        observationDensities.forEach { (speciesId, observationDensity) ->
          insertQuery =
              insertQuery.values(
                  monitoringPlotId,
                  speciesId,
                  observationDensity.toBigDecimal().toPlantsPerHectare(),
                  currentUserId,
                  now,
                  currentUserId,
                  now,
              )
        }

        // Any species withdrawn to the substratum that aren't in the observation need a density of
        // 0
        speciesNotInObservation.forEach { speciesId ->
          insertQuery =
              insertQuery.values(
                  monitoringPlotId,
                  speciesId,
                  BigDecimal.ZERO,
                  currentUserId,
                  now,
                  currentUserId,
                  now,
              )
        }

        insertQuery
            .onDuplicateKeyUpdate()
            .set(PLOT_DENSITY, DSL.excluded(PLOT_DENSITY))
            .set(MODIFIED_BY, currentUserId)
            .set(MODIFIED_TIME, now)
            .execute()

        eventPublisher.publishEvent(
            T0PlotDataAssignedEvent(
                monitoringPlotId = monitoringPlotId,
                observationId = observationId,
            ),
        )

        if (previousT0Observation?.observationId != observationId) {
          val plotEventInfo = fetchPlotEventInfo(monitoringPlotId)

          eventPublisher.publishEvent(
              PlotT0ObservationUpdatedEvent(
                  changedFrom = previousT0Observation ?: PlotT0ObservationUpdatedEventValues(),
                  changedTo = fetchT0Observation(monitoringPlotId)!!,
                  monitoringPlotId = monitoringPlotId,
                  observationId = observationId,
                  organizationId = plotEventInfo.organizationId,
                  plantingSiteId = plotEventInfo.plantingSiteId,
                  plotNumber = plotEventInfo.plotNumber,
              ),
          )
        }
      }

      buildSpeciesDensityChangeList(existingDensities, newDensities)
    }

    return PlotT0DensityChangedModel(
        monitoringPlotId = monitoringPlotId,
        speciesDensityChanges = speciesDensityChanges,
    )
  }

  fun assignT0PlotSpeciesDensities(
      monitoringPlotId: MonitoringPlotId,
      densities: List<SpeciesDensityModel>,
  ): PlotT0DensityChangedModel {
    requirePermissions { updateT0(monitoringPlotId) }

    require(isMonitoringPlotPermanent(monitoringPlotId)) {
      "Cannot assign T0 data to non-permanent plot $monitoringPlotId."
    }

    val now = clock.instant()
    val currentUserId = currentUser().userId

    val newDensities = densities.associate { it.speciesId to it.density }

    val speciesDensityChanges = dslContext.transactionResult { _ ->
      lockMonitoringPlot(monitoringPlotId)
      val previousT0Observation = fetchT0Observation(monitoringPlotId)
      val existingDensities = fetchExistingDensities(monitoringPlotId)
      val densityEventBaseline =
          if (previousT0Observation != null) emptyMap() else existingDensities

      with(PLOT_T0_OBSERVATIONS) {
        // delete t0 observations associated with this plot so that retrieval doesn't return
        // incorrect data
        dslContext.deleteFrom(this).where(MONITORING_PLOT_ID.eq(monitoringPlotId)).execute()
      }

      with(PLOT_T0_DENSITIES) {
        // ensure no leftover densities for species that are not in this request
        dslContext
            .deleteFrom(this)
            .where(MONITORING_PLOT_ID.eq(monitoringPlotId))
            .and(SPECIES_ID.notIn(densities.map { it.speciesId }))
            .execute()

        var insertQuery =
            dslContext.insertInto(
                this,
                MONITORING_PLOT_ID,
                SPECIES_ID,
                PLOT_DENSITY,
                CREATED_BY,
                CREATED_TIME,
                MODIFIED_BY,
                MODIFIED_TIME,
            )

        densities.forEach {
          if (it.density < BigDecimal.ZERO) {
            throw IllegalArgumentException("Plot density must not be negative")
          }
          insertQuery =
              insertQuery.values(
                  monitoringPlotId,
                  it.speciesId,
                  it.density,
                  currentUserId,
                  now,
                  currentUserId,
                  now,
              )
        }

        insertQuery
            .onDuplicateKeyUpdate()
            .set(PLOT_DENSITY, DSL.excluded(PLOT_DENSITY))
            .set(MODIFIED_BY, currentUserId)
            .set(MODIFIED_TIME, now)
            .execute()
      }

      eventPublisher.publishEvent(T0PlotDataAssignedEvent(monitoringPlotId = monitoringPlotId))

      val densityEventChanges =
          buildSpeciesDensityChangeList(
              densityEventBaseline,
              newDensities,
              ignoreScale = true,
          )
      if (previousT0Observation != null || densityEventChanges.isNotEmpty()) {
        val plotEventInfo = fetchPlotEventInfo(monitoringPlotId)

        if (previousT0Observation != null) {
          eventPublisher.publishEvent(
              PlotT0ObservationUpdatedEvent(
                  changedFrom = previousT0Observation,
                  changedTo = PlotT0ObservationUpdatedEventValues(),
                  monitoringPlotId = monitoringPlotId,
                  observationId = null,
                  organizationId = plotEventInfo.organizationId,
                  plantingSiteId = plotEventInfo.plantingSiteId,
                  plotNumber = plotEventInfo.plotNumber,
              ),
          )
        }

        densityEventChanges.forEach { change ->
          if (change.previousDensity == null) {
            eventPublisher.publishEvent(
                PlotT0DensityCreatedEvent(
                    density = change.newDensity!!,
                    monitoringPlotId = monitoringPlotId,
                    organizationId = plotEventInfo.organizationId,
                    plantingSiteId = plotEventInfo.plantingSiteId,
                    plotNumber = plotEventInfo.plotNumber,
                    speciesId = change.speciesId,
                ),
            )
          } else {
            eventPublisher.publishEvent(
                PlotT0DensityUpdatedEvent(
                    changedFrom = PlotT0DensityUpdatedEventValues(density = change.previousDensity),
                    changedTo = PlotT0DensityUpdatedEventValues(density = change.newDensity),
                    monitoringPlotId = monitoringPlotId,
                    organizationId = plotEventInfo.organizationId,
                    plantingSiteId = plotEventInfo.plantingSiteId,
                    plotNumber = plotEventInfo.plotNumber,
                    speciesId = change.speciesId,
                ),
            )
          }
        }
      }

      buildSpeciesDensityChangeList(existingDensities, newDensities)
    }

    return PlotT0DensityChangedModel(
        monitoringPlotId = monitoringPlotId,
        speciesDensityChanges = speciesDensityChanges,
    )
  }

  fun assignT0TempStratumSpeciesDensities(
      stratumId: StratumId,
      densities: List<SpeciesDensityModel>,
  ): StratumT0TempDensityChangedModel {
    requirePermissions { updateT0(stratumId) }

    val now = clock.instant()
    val currentUserId = currentUser().userId

    val newDensities = densities.associate { it.speciesId to it.density }

    val speciesDensityChanges = dslContext.transactionResult { _ ->
      lockStratum(stratumId)
      val existingDensities = fetchExistingDensities(stratumId)

      with(STRATUM_T0_TEMP_DENSITIES) {
        dslContext
            .deleteFrom(this)
            .where(STRATUM_ID.eq(stratumId))
            .and(SPECIES_ID.notIn(densities.map { it.speciesId }))
            .execute()

        var insertQuery =
            dslContext.insertInto(
                STRATUM_T0_TEMP_DENSITIES,
                STRATUM_ID,
                SPECIES_ID,
                STRATUM_DENSITY,
                CREATED_BY,
                CREATED_TIME,
                MODIFIED_BY,
                MODIFIED_TIME,
            )

        densities.forEach { model ->
          if (model.density < BigDecimal.ZERO) {
            throw IllegalArgumentException("Stratum density must not be negative")
          }
          insertQuery =
              insertQuery.values(
                  stratumId,
                  model.speciesId,
                  model.density,
                  currentUserId,
                  now,
                  currentUserId,
                  now,
              )
        }

        insertQuery
            .onDuplicateKeyUpdate()
            .set(STRATUM_DENSITY, DSL.excluded(STRATUM_DENSITY))
            .set(MODIFIED_BY, currentUserId)
            .set(MODIFIED_TIME, now)
            .execute()
      }

      eventPublisher.publishEvent(T0StratumDataAssignedEvent(stratumId = stratumId))

      val densityEventChanges =
          buildSpeciesDensityChangeList(
              existingDensities,
              newDensities,
              ignoreScale = true,
          )
      if (densityEventChanges.isNotEmpty()) {
        val stratumEventInfo = fetchStratumEventInfo(stratumId)

        densityEventChanges.forEach { change ->
          if (change.previousDensity == null) {
            eventPublisher.publishEvent(
                StratumT0DensityCreatedEvent(
                    density = change.newDensity!!,
                    organizationId = stratumEventInfo.organizationId,
                    plantingSiteId = stratumEventInfo.plantingSiteId,
                    speciesId = change.speciesId,
                    stratumId = stratumId,
                    stratumName = stratumEventInfo.stratumName,
                ),
            )
          } else {
            eventPublisher.publishEvent(
                StratumT0DensityUpdatedEvent(
                    changedFrom =
                        StratumT0DensityUpdatedEventValues(density = change.previousDensity),
                    changedTo = StratumT0DensityUpdatedEventValues(density = change.newDensity),
                    organizationId = stratumEventInfo.organizationId,
                    plantingSiteId = stratumEventInfo.plantingSiteId,
                    speciesId = change.speciesId,
                    stratumId = stratumId,
                    stratumName = stratumEventInfo.stratumName,
                ),
            )
          }
        }
      }

      buildSpeciesDensityChangeList(existingDensities, newDensities)
    }

    return StratumT0TempDensityChangedModel(
        stratumId = stratumId,
        speciesDensityChanges = speciesDensityChanges,
    )
  }

  @EventListener
  fun on(event: ObservationStateUpdatedEvent) {
    if (
        event.newState in listOf(ObservationState.Completed, ObservationState.Abandoned) &&
            isScheduledPlantMonitoringObservation(event.observationId)
    ) {
      assignNewObservationSpeciesZero(event.observationId)
    }
  }

  @EventListener
  fun on(event: MonitoringSpeciesTotalsEditedEvent) {
    val isT0Observation =
        dslContext.fetchExists(
            PLOT_T0_OBSERVATIONS,
            PLOT_T0_OBSERVATIONS.OBSERVATION_ID.eq(event.observationId)
                .and(PLOT_T0_OBSERVATIONS.MONITORING_PLOT_ID.eq(event.monitoringPlotId)),
        )

    if (isT0Observation && !isAdHocObservation(event.observationId)) {
      assignT0PlotObservation(event.monitoringPlotId, event.observationId)
    }
  }

  private fun assignNewObservationSpeciesZero(observationId: ObservationId) {
    val currentUserId = currentUser().userId
    val now = clock.instant()

    dslContext
        .insertInto(
            PLOT_T0_DENSITIES,
            PLOT_T0_DENSITIES.MONITORING_PLOT_ID,
            PLOT_T0_DENSITIES.SPECIES_ID,
            PLOT_T0_DENSITIES.PLOT_DENSITY,
            PLOT_T0_DENSITIES.CREATED_BY,
            PLOT_T0_DENSITIES.CREATED_TIME,
            PLOT_T0_DENSITIES.MODIFIED_BY,
            PLOT_T0_DENSITIES.MODIFIED_TIME,
        )
        .select(
            DSL.select(
                    PLOT_T0_OBSERVATIONS.MONITORING_PLOT_ID,
                    OBSERVED_PLOT_SPECIES_TOTALS.SPECIES_ID,
                    DSL.value(BigDecimal.ZERO),
                    DSL.value(currentUserId),
                    DSL.value(now),
                    DSL.value(currentUserId),
                    DSL.value(now),
                )
                .from(PLOT_T0_OBSERVATIONS)
                .join(OBSERVED_PLOT_SPECIES_TOTALS)
                .on(
                    OBSERVED_PLOT_SPECIES_TOTALS.MONITORING_PLOT_ID.eq(
                        PLOT_T0_OBSERVATIONS.MONITORING_PLOT_ID,
                    ),
                )
                .leftJoin(PLOT_T0_DENSITIES)
                .on(
                    PLOT_T0_DENSITIES.MONITORING_PLOT_ID.eq(PLOT_T0_OBSERVATIONS.MONITORING_PLOT_ID)
                        .and(
                            PLOT_T0_DENSITIES.SPECIES_ID.eq(
                                OBSERVED_PLOT_SPECIES_TOTALS.SPECIES_ID,
                            ),
                        ),
                )
                .where(
                    PLOT_T0_OBSERVATIONS.monitoringPlots.PLANTING_SITE_ID.eq(
                        DSL.select(OBSERVATIONS.PLANTING_SITE_ID)
                            .from(OBSERVATIONS)
                            .where(OBSERVATIONS.ID.eq(observationId)),
                    ),
                )
                .and(OBSERVED_PLOT_SPECIES_TOTALS.OBSERVATION_ID.eq(observationId))
                .and(OBSERVED_PLOT_SPECIES_TOTALS.SPECIES_ID.isNotNull)
                .and(PLOT_T0_DENSITIES.SPECIES_ID.isNull),
        )
        .execute()
  }

  private fun plotT0Multiset(plantingSiteId: PlantingSiteId): Field<List<PlotT0DataModel>> {
    return with(PLOT_T0_DENSITIES) {
      DSL.multiset(
              DSL.select(
                      MONITORING_PLOT_ID,
                      SPECIES_ID,
                      PLOT_DENSITY,
                      PLOT_T0_OBSERVATIONS.OBSERVATION_ID,
                  )
                  .from(this)
                  .leftJoin(PLOT_T0_OBSERVATIONS)
                  .on(MONITORING_PLOT_ID.eq(PLOT_T0_OBSERVATIONS.MONITORING_PLOT_ID))
                  .where(monitoringPlots.PLANTING_SITE_ID.eq(plantingSiteId))
                  .orderBy(monitoringPlots.PLOT_NUMBER, SPECIES_ID),
          )
          .convertFrom { records ->
            records
                .groupBy { it[MONITORING_PLOT_ID.asNonNullable()] }
                .map { (monitoringPlotId, results) ->
                  PlotT0DataModel(
                      monitoringPlotId = monitoringPlotId,
                      observationId = results.first()[PLOT_T0_OBSERVATIONS.OBSERVATION_ID],
                      densityData =
                          results.map { record ->
                            SpeciesDensityModel(
                                speciesId = record[SPECIES_ID]!!,
                                density = record[PLOT_DENSITY]!!,
                            )
                          },
                  )
                }
          }
    }
  }

  private fun stratumT0TempMultiset(
      plantingSiteId: PlantingSiteId,
  ): Field<List<StratumT0TempDataModel>> {
    return with(STRATUM_T0_TEMP_DENSITIES) {
      DSL.multiset(
              DSL.select(STRATUM_ID, SPECIES_ID, STRATUM_DENSITY)
                  .from(this)
                  .where(strata.PLANTING_SITE_ID.eq(plantingSiteId))
                  .orderBy(strata.NAME, SPECIES_ID),
          )
          .convertFrom { records ->
            records
                .groupBy { it[STRATUM_ID.asNonNullable()] }
                .map { (stratumId, results) ->
                  StratumT0TempDataModel(
                      stratumId = stratumId,
                      densityData =
                          results.map { record ->
                            SpeciesDensityModel(
                                speciesId = record[SPECIES_ID]!!,
                                density = record[STRATUM_DENSITY]!!,
                            )
                          },
                  )
                }
          }
    }
  }

  private fun fetchExistingDensities(
      monitoringPlotId: MonitoringPlotId,
  ): Map<SpeciesId, BigDecimal> =
      with(PLOT_T0_DENSITIES) {
        dslContext
            .select(SPECIES_ID, PLOT_DENSITY)
            .from(this)
            .where(MONITORING_PLOT_ID.eq(monitoringPlotId))
            .fetchMap(SPECIES_ID.asNonNullable(), PLOT_DENSITY.asNonNullable())
      }

  private fun fetchExistingDensities(stratumId: StratumId): Map<SpeciesId, BigDecimal> =
      with(STRATUM_T0_TEMP_DENSITIES) {
        dslContext
            .select(SPECIES_ID, STRATUM_DENSITY)
            .from(this)
            .where(STRATUM_ID.eq(stratumId))
            .fetchMap(SPECIES_ID.asNonNullable(), STRATUM_DENSITY.asNonNullable())
      }

  private fun buildSpeciesDensityChangeList(
      existingDensities: Map<SpeciesId, BigDecimal>,
      newDensities: Map<SpeciesId, BigDecimal>,
      ignoreScale: Boolean = false,
  ): Set<SpeciesDensityChangedModel> {
    val changeList = mutableMapOf<SpeciesId, SpeciesDensityChangedModel>()
    for ((speciesId, newDensity) in newDensities) {
      val previous = existingDensities[speciesId]
      val changed =
          if (ignoreScale) {
            previous == null || previous.compareTo(newDensity) != 0
          } else {
            previous != newDensity
          }
      if (changed) {
        changeList[speciesId] =
            SpeciesDensityChangedModel(
                speciesId,
                previousDensity = previous,
                newDensity = newDensity,
            )
      }
    }

    existingDensities.keys
        .filter { it !in newDensities }
        .forEach { speciesId ->
          changeList[speciesId] =
              SpeciesDensityChangedModel(
                  speciesId,
                  previousDensity = existingDensities[speciesId],
              )
        }

    return changeList.values.toSet()
  }

  private data class PlotEventInfo(
      val organizationId: OrganizationId,
      val plantingSiteId: PlantingSiteId,
      val plotNumber: Long,
  )

  private fun fetchPlotEventInfo(monitoringPlotId: MonitoringPlotId): PlotEventInfo =
      dslContext
          .select(
              MONITORING_PLOTS.ORGANIZATION_ID,
              MONITORING_PLOTS.PLANTING_SITE_ID,
              MONITORING_PLOTS.PLOT_NUMBER,
          )
          .from(MONITORING_PLOTS)
          .where(MONITORING_PLOTS.ID.eq(monitoringPlotId))
          .fetchOne { record ->
            PlotEventInfo(
                organizationId = record[MONITORING_PLOTS.ORGANIZATION_ID]!!,
                plantingSiteId = record[MONITORING_PLOTS.PLANTING_SITE_ID]!!,
                plotNumber = record[MONITORING_PLOTS.PLOT_NUMBER]!!,
            )
          }!!

  private data class StratumEventInfo(
      val organizationId: OrganizationId,
      val plantingSiteId: PlantingSiteId,
      val stratumName: String,
  )

  private fun fetchStratumEventInfo(stratumId: StratumId): StratumEventInfo =
      dslContext
          .select(
              PLANTING_SITES.ORGANIZATION_ID,
              STRATA.PLANTING_SITE_ID,
              STRATA.NAME,
          )
          .from(STRATA)
          .join(PLANTING_SITES)
          .on(PLANTING_SITES.ID.eq(STRATA.PLANTING_SITE_ID))
          .where(STRATA.ID.eq(stratumId))
          .fetchOne { record ->
            StratumEventInfo(
                organizationId = record[PLANTING_SITES.ORGANIZATION_ID]!!,
                plantingSiteId = record[STRATA.PLANTING_SITE_ID]!!,
                stratumName = record[STRATA.NAME]!!,
            )
          }!!

  private fun fetchT0Observation(
      monitoringPlotId: MonitoringPlotId,
  ): PlotT0ObservationUpdatedEventValues? =
      dslContext
          .select(PLOT_T0_OBSERVATIONS.OBSERVATION_ID, OBSERVATIONS.START_DATE)
          .from(PLOT_T0_OBSERVATIONS)
          .join(OBSERVATIONS)
          .on(OBSERVATIONS.ID.eq(PLOT_T0_OBSERVATIONS.OBSERVATION_ID))
          .where(PLOT_T0_OBSERVATIONS.MONITORING_PLOT_ID.eq(monitoringPlotId))
          .fetchOne { record ->
            PlotT0ObservationUpdatedEventValues(
                observationId = record[PLOT_T0_OBSERVATIONS.OBSERVATION_ID]!!,
                observationStartDate = record[OBSERVATIONS.START_DATE]!!,
            )
          }

  private fun lockMonitoringPlot(monitoringPlotId: MonitoringPlotId) {
    // Serializes concurrent T0 updates so the prior state used for event-log diffs isn't stale.
    dslContext
        .selectOne()
        .from(MONITORING_PLOTS)
        .where(MONITORING_PLOTS.ID.eq(monitoringPlotId))
        .forUpdate()
        .execute()
  }

  private fun lockStratum(stratumId: StratumId) {
    dslContext.selectOne().from(STRATA).where(STRATA.ID.eq(stratumId)).forUpdate().execute()
  }

  private fun isMonitoringPlotPermanent(monitoringPlotId: MonitoringPlotId): Boolean {
    return with(MONITORING_PLOTS) {
      dslContext.fetchExists(
          this,
          ID.eq(monitoringPlotId).and(PERMANENT_INDEX.isNotNull),
      )
    }
  }

  private fun isAdHocObservation(observationId: ObservationId): Boolean =
      dslContext.fetchExists(
          OBSERVATIONS,
          OBSERVATIONS.ID.eq(observationId).and(OBSERVATIONS.IS_AD_HOC.isTrue),
      )

  private fun isScheduledPlantMonitoringObservation(observationId: ObservationId): Boolean =
      dslContext.fetchExists(
          OBSERVATIONS,
          OBSERVATIONS.ID.eq(observationId)
              .and(OBSERVATIONS.IS_AD_HOC.isFalse)
              .and(OBSERVATIONS.OBSERVATION_TYPE_ID.eq(ObservationType.Monitoring)),
      )

  private fun wasMonitoringPlotInObservation(
      monitoringPlotId: MonitoringPlotId,
      observationId: ObservationId,
  ): Boolean {
    return with(OBSERVATION_PLOTS) {
      dslContext.fetchExists(
          this,
          MONITORING_PLOT_ID.eq(monitoringPlotId).and(OBSERVATION_ID.eq(observationId)),
      )
    }
  }

  /**
   * Returns a derived table of (plot_id, species_id) pairs for all permanent monitoring plots in
   * the site that have relevant species. Includes withdrawn species, observed species, and species
   * with T0 densities already recorded.
   *
   * @param requireObservations If true, withdrawn species are only included for plots that have
   *   been in a completed observation. Set to false when the observation check is handled
   *   elsewhere.
   */
  private fun permanentPlotSpecies(
      plantingSiteId: PlantingSiteId,
      requireObservations: Boolean = true,
  ) =
      with(MONITORING_PLOTS) {
        val withdrawnSpecies =
            if (requireObservations) {
              plotSpeciesWithObservations(plantingSiteId)
            } else {
              DSL.selectDistinct(
                      ID.`as`("plot_id"),
                      SUBSTRATUM_POPULATIONS.SPECIES_ID.`as`("species_id"),
                  )
                  .from(MONITORING_PLOTS)
                  .join(SUBSTRATUM_POPULATIONS)
                  .on(SUBSTRATUM_ID.eq(SUBSTRATUM_POPULATIONS.SUBSTRATUM_ID))
                  .where(PLANTING_SITE_ID.eq(plantingSiteId))
            }

        withdrawnSpecies
            .unionAll(recordedObservationSpecies(plantingSiteId))
            .unionAll(
                DSL.selectDistinct(
                        ID.`as`("plot_id"),
                        PLOT_T0_DENSITIES.SPECIES_ID.`as`("species_id"),
                    )
                    .from(MONITORING_PLOTS)
                    .join(PLOT_T0_DENSITIES)
                    .on(ID.eq(PLOT_T0_DENSITIES.MONITORING_PLOT_ID))
                    .where(PLANTING_SITE_ID.eq(plantingSiteId)),
            )
            .asTable("permanent_plot_species")
      }

  private fun isAllPermT0DataSet(plantingSiteId: PlantingSiteId): Boolean {

    val permanentPlotSpecies = permanentPlotSpecies(plantingSiteId)

    val permPlotIdField = permanentPlotSpecies.field("plot_id", MONITORING_PLOTS.ID.dataType)
    val permSpeciesIdField =
        permanentPlotSpecies.field("species_id", PLOT_T0_DENSITIES.SPECIES_ID.dataType)!!

    return !with(MONITORING_PLOTS) {
      dslContext.fetchExists(
          DSL.selectOne()
              .from(MONITORING_PLOTS)
              .leftJoin(permanentPlotSpecies)
              .on(ID.eq(permPlotIdField))
              .leftJoin(PLOT_T0_DENSITIES)
              .on(
                  ID.eq(PLOT_T0_DENSITIES.MONITORING_PLOT_ID)
                      .and(permSpeciesIdField.eq(PLOT_T0_DENSITIES.SPECIES_ID)),
              )
              .leftJoin(SUBSTRATUM_POPULATIONS)
              .on(
                  SUBSTRATUM_ID.eq(SUBSTRATUM_POPULATIONS.SUBSTRATUM_ID)
                      .and(permSpeciesIdField.eq(SUBSTRATUM_POPULATIONS.SPECIES_ID)),
              )
              .leftJoin(SUBSTRATA)
              .on(SUBSTRATUM_POPULATIONS.SUBSTRATUM_ID.eq(SUBSTRATA.ID))
              .join(OBSERVATION_PLOTS)
              .on(OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(ID))
              .join(OBSERVATIONS)
              .on(OBSERVATIONS.ID.eq(OBSERVATION_PLOTS.OBSERVATION_ID))
              .where(PLANTING_SITE_ID.eq(plantingSiteId))
              .and(SUBSTRATUM_ID.isNotNull)
              .and(IS_AD_HOC.eq(false))
              .and(PERMANENT_INDEX.isNotNull)
              .and(OBSERVATION_PLOTS.IS_PERMANENT.eq(true))
              .and(PLOT_T0_DENSITIES.PLOT_DENSITY.isNull)
              .and(completedObservationsCondition),
      )
    }
  }

  private fun isAllTempT0DataSet(plantingSiteId: PlantingSiteId): Boolean {
    val tempPlotSpecies =
        with(MONITORING_PLOTS) {
          plotSpeciesWithObservations(plantingSiteId)
              .unionAll(recordedObservationSpecies(plantingSiteId))
              .unionAll(
                  DSL.selectDistinct(
                          ID.`as`("plot_id"),
                          STRATUM_T0_TEMP_DENSITIES.SPECIES_ID.`as`("species_id"),
                      )
                      .from(MONITORING_PLOTS)
                      .join(substrata)
                      .on(SUBSTRATUM_ID.eq(substrata.ID))
                      .join(STRATUM_T0_TEMP_DENSITIES)
                      .on(substrata.STRATUM_ID.eq(STRATUM_T0_TEMP_DENSITIES.STRATUM_ID))
                      .join(OBSERVATION_PLOTS)
                      .on(OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(ID))
                      .join(OBSERVATIONS)
                      .on(OBSERVATIONS.ID.eq(OBSERVATION_PLOTS.OBSERVATION_ID))
                      .where(PLANTING_SITE_ID.eq(plantingSiteId))
                      .and(completedObservationsCondition),
              )
              .asTable("plot_species")
        }

    val tempPlotIdField = tempPlotSpecies.field("plot_id", MONITORING_PLOTS.ID.dataType)
    val tempSpeciesIdField =
        tempPlotSpecies.field("species_id", PLOT_T0_DENSITIES.SPECIES_ID.dataType)!!

    return !with(MONITORING_PLOTS) {
      dslContext.fetchExists(
          DSL.selectOne()
              .from(MONITORING_PLOTS)
              .leftJoin(tempPlotSpecies)
              .on(ID.eq(tempPlotIdField))
              .leftJoin(STRATUM_T0_TEMP_DENSITIES)
              .on(
                  substrata.STRATUM_ID.eq(STRATUM_T0_TEMP_DENSITIES.STRATUM_ID)
                      .and(tempSpeciesIdField.eq(STRATUM_T0_TEMP_DENSITIES.SPECIES_ID)),
              )
              .leftJoin(SUBSTRATUM_POPULATIONS)
              .on(
                  SUBSTRATUM_ID.eq(SUBSTRATUM_POPULATIONS.SUBSTRATUM_ID)
                      .and(tempSpeciesIdField.eq(SUBSTRATUM_POPULATIONS.SPECIES_ID)),
              )
              .leftJoin(SUBSTRATA)
              .on(SUBSTRATUM_POPULATIONS.SUBSTRATUM_ID.eq(SUBSTRATA.ID))
              .leftJoin(OBSERVATION_PLOTS)
              .on(OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(ID))
              .leftJoin(OBSERVATIONS)
              .on(OBSERVATIONS.ID.eq(OBSERVATION_PLOTS.OBSERVATION_ID))
              .where(PLANTING_SITE_ID.eq(plantingSiteId))
              .and(SUBSTRATUM_ID.isNotNull)
              .and(IS_AD_HOC.eq(false))
              .and(PERMANENT_INDEX.isNull)
              .and(OBSERVATION_PLOTS.IS_PERMANENT.eq(false))
              .and(STRATUM_T0_TEMP_DENSITIES.STRATUM_DENSITY.isNull)
              .and(completedObservationsCondition),
      )
    }
  }

  private fun plotSpeciesWithObservations(plantingSiteId: PlantingSiteId) =
      with(MONITORING_PLOTS) {
        DSL.selectDistinct(
                ID.`as`("plot_id"),
                SUBSTRATUM_POPULATIONS.SPECIES_ID.`as`("species_id"),
            )
            .from(MONITORING_PLOTS)
            .join(SUBSTRATUM_POPULATIONS)
            .on(SUBSTRATUM_ID.eq(SUBSTRATUM_POPULATIONS.SUBSTRATUM_ID))
            .where(PLANTING_SITE_ID.eq(plantingSiteId))
            .and(
                DSL.exists(
                    DSL.selectOne()
                        .from(MONITORING_PLOTS)
                        .join(OBSERVATION_PLOTS)
                        .on(OBSERVATION_PLOTS.MONITORING_PLOT_ID.eq(ID))
                        .join(OBSERVATIONS)
                        .on(OBSERVATIONS.ID.eq(OBSERVATION_PLOTS.OBSERVATION_ID))
                        .where(completedObservationsCondition),
                ),
            )
      }

  private fun recordedObservationSpecies(plantingSiteId: PlantingSiteId) =
      with(MONITORING_PLOTS) {
        DSL.selectDistinct(
                ID.`as`("plot_id"),
                OBSERVED_PLOT_SPECIES_TOTALS.SPECIES_ID.`as`("species_id"),
            )
            .from(MONITORING_PLOTS)
            .join(OBSERVED_PLOT_SPECIES_TOTALS)
            .on(OBSERVED_PLOT_SPECIES_TOTALS.MONITORING_PLOT_ID.eq(ID))
            .join(OBSERVATIONS)
            .on(OBSERVATIONS.ID.eq(OBSERVED_PLOT_SPECIES_TOTALS.OBSERVATION_ID))
            .where(PLANTING_SITE_ID.eq(plantingSiteId))
            .and(OBSERVED_PLOT_SPECIES_TOTALS.CERTAINTY_ID.eq(RecordedSpeciesCertainty.Known))
            .and(completedObservationsCondition)
            .and(
                DSL.or(
                    OBSERVED_PLOT_SPECIES_TOTALS.TOTAL_LIVE.gt(0),
                    OBSERVED_PLOT_SPECIES_TOTALS.TOTAL_DEAD.gt(0),
                ),
            )
      }

  private fun survivalRateIncludesTempPlots(plantingSiteId: PlantingSiteId): Boolean =
      dslContext
          .select(PLANTING_SITES.SURVIVAL_RATE_INCLUDES_TEMP_PLOTS)
          .from(PLANTING_SITES)
          .where(PLANTING_SITES.ID.eq(plantingSiteId))
          .fetchOne(PLANTING_SITES.SURVIVAL_RATE_INCLUDES_TEMP_PLOTS.asNonNullable())!!

  private val completedObservationsCondition =
      OBSERVATIONS.STATE_ID.`in`(listOf(ObservationState.Completed, ObservationState.Abandoned))
          .and(OBSERVATIONS.IS_AD_HOC.isFalse)
          .and(OBSERVATIONS.OBSERVATION_TYPE_ID.eq(ObservationType.Monitoring))
}
