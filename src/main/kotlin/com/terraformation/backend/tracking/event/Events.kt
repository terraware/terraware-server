package com.terraformation.backend.tracking.event

import com.fasterxml.jackson.annotation.JsonAlias
import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.db.default_schema.EventLogId
import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.BiomassForestType
import com.terraformation.backend.db.tracking.BiomassSpeciesId
import com.terraformation.backend.db.tracking.MangroveTide
import com.terraformation.backend.db.tracking.MonitoringPlotHistoryId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservableCondition
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationMediaType
import com.terraformation.backend.db.tracking.ObservationPlotPosition
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.PlantingSeasonId
import com.terraformation.backend.db.tracking.PlantingSiteHistoryId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.RecordedPlantStatus
import com.terraformation.backend.db.tracking.RecordedSpeciesCertainty
import com.terraformation.backend.db.tracking.RecordedTreeId
import com.terraformation.backend.db.tracking.SoilType
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.eventlog.EntityCreatedPersistentEvent
import com.terraformation.backend.eventlog.EntityDeletedPersistentEvent
import com.terraformation.backend.eventlog.FieldsCreatedPersistentEvent
import com.terraformation.backend.eventlog.FieldsUpdatedPersistentEvent
import com.terraformation.backend.eventlog.PersistentEvent
import com.terraformation.backend.eventlog.UpgradableEvent
import com.terraformation.backend.eventlog.db.EventUpgradeUtils
import com.terraformation.backend.i18n.Messages
import com.terraformation.backend.i18n.currentLocale
import com.terraformation.backend.ratelimit.RateLimitedEvent
import com.terraformation.backend.tracking.edit.PlantingSiteEdit
import com.terraformation.backend.tracking.model.DensityChangedEventModel
import com.terraformation.backend.tracking.model.ExistingObservationModel
import com.terraformation.backend.tracking.model.ExistingPlantingSiteModel
import com.terraformation.backend.tracking.model.PlotT0DensityChangedEventModel
import com.terraformation.backend.tracking.model.ReplacementDuration
import com.terraformation.backend.tracking.model.ReplacementResult
import com.terraformation.backend.tracking.model.SpeciesDensityChangedEventModel
import com.terraformation.backend.tracking.model.StratumT0DensityChangedEventModel
import com.terraformation.backend.util.equalsIgnoreScale
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import org.locationtech.jts.geom.Point

/** Published when an organization requests that a monitoring plot be replaced in an observation. */
data class ObservationPlotReplacedEvent(
    val duration: ReplacementDuration,
    val justification: String,
    val observation: ExistingObservationModel,
    val monitoringPlotId: MonitoringPlotId,
)

/** Published when an observation has just started. */
data class ObservationStartedEvent(
    val observation: ExistingObservationModel,
)

/**
 * Published when an observation is scheduled to start in 1 month o less and no notification has
 * been sent about it yet.
 */
data class ObservationUpcomingNotificationDueEvent(
    val observation: ExistingObservationModel,
)

/** Published when an observation is scheduled by an end user in Terraware. */
data class ObservationScheduledEvent(
    val observation: ExistingObservationModel,
)

/** Published when an observation is rescheduled by an end user in Terraware. */
data class ObservationRescheduledEvent(
    val originalObservation: ExistingObservationModel,
    val rescheduledObservation: ExistingObservationModel,
)

/** Published when an observation is completed. */
data class ObservationCompletedEvent(
    val observationId: ObservationId,
)

interface ObservationSchedulingNotificationEvent

/** Published when a site is ready to have observations scheduled */
data class ScheduleObservationNotificationEvent(
    val plantingSiteId: PlantingSiteId,
) : ObservationSchedulingNotificationEvent

/** Published when a site is reminded to schedule observations */
data class ScheduleObservationReminderNotificationEvent(
    val plantingSiteId: PlantingSiteId,
) : ObservationSchedulingNotificationEvent

/** Published when a site has not had observations scheduled */
data class ObservationNotScheduledNotificationEvent(
    val plantingSiteId: PlantingSiteId,
) : ObservationSchedulingNotificationEvent

/** Published when we're unable to start a scheduled observation. */
data class ObservationNotStartedEvent(
    val observationId: ObservationId,
    val observationType: ObservationType,
    val plantingSiteId: PlantingSiteId,
) : ObservationSchedulingNotificationEvent

/**
 * Published when an observation's plots in some strata were replaced because the strata's maps or
 * plot counts changed. Not published if the observation couldn't be given new plots; that publishes
 * [ObservationNotStartedEvent] instead.
 */
data class ObservationPlotsReassignedEvent(
    val observationId: ObservationId,
    val observationType: ObservationType,
    val plantingSiteId: PlantingSiteId,
)

/**
 * Published when an observation started with fewer monitoring plots than its strata are configured
 * for because the strata didn't have room for all of them. Only strata that fell short are
 * included.
 */
data class ObservationPlotsUnderallocatedEvent(
    val observationId: ObservationId,
    val observationType: ObservationType,
    val plantingSiteId: PlantingSiteId,
    val shortfalls: List<Shortfall>,
) {
  /**
   * How many monitoring plots a stratum was configured for and how many it had room for. Both
   * counts cover the whole stratum and don't take requested substrata into account.
   */
  data class Shortfall(
      val numAllocated: Int,
      val numConfigured: Int,
      val stratumId: StratumId,
      val stratumName: String,
  )
}

data class ObservationStateUpdatedEvent(
    val observationId: ObservationId,
    val newState: ObservationState,
)

data class PlantingSiteDeletionStartedEvent(val plantingSiteId: PlantingSiteId)

data class SubstratumDeletionStartedEvent(val substratumId: SubstratumId)

data class PlantingSeasonRescheduledEvent(
    val plantingSeasonId: PlantingSeasonId,
    val plantingSiteId: PlantingSiteId,
    val oldStartDate: LocalDate,
    val oldEndDate: LocalDate,
    val newStartDate: LocalDate,
    val newEndDate: LocalDate,
)

data class PlantingSeasonScheduledEvent(
    val plantingSeasonId: PlantingSeasonId,
    val plantingSiteId: PlantingSiteId,
    val startDate: LocalDate,
    val endDate: LocalDate,
)

data class PlantingSeasonStartedEvent(
    val plantingSiteId: PlantingSiteId,
    val plantingSeasonId: PlantingSeasonId,
)

data class PlantingSeasonPastEndDateEvent(
    val plantingSiteId: PlantingSiteId,
    val plantingSeasonId: PlantingSeasonId,
)

interface PlantingSeasonSchedulingNotificationEvent {
  val plantingSiteId: PlantingSiteId
  val notificationNumber: Int
}

data class PlantingSeasonNotScheduledNotificationEvent(
    override val plantingSiteId: PlantingSiteId,
    override val notificationNumber: Int,
) : PlantingSeasonSchedulingNotificationEvent

data class PlantingSeasonNotScheduledSupportNotificationEvent(
    override val plantingSiteId: PlantingSiteId,
    override val notificationNumber: Int,
) : PlantingSeasonSchedulingNotificationEvent

data class PlantingSiteMapEditedEvent(
    val edited: ExistingPlantingSiteModel,
    val plantingSiteEdit: PlantingSiteEdit,
    val monitoringPlotReplacements: ReplacementResult,
)

data class PlantingSiteHistoryCreatedEvent(
    val plantingSiteId: PlantingSiteId,
    val plantingSiteHistoryId: PlantingSiteHistoryId,
)

/**
 * Published when the number of permanent or temporary plots a stratum is configured for changes.
 * Listeners run in the transaction that updated the stratum.
 */
data class StratumPlotCountsUpdatedEvent(
    val plantingSiteId: PlantingSiteId,
    val stratumId: StratumId,
    /**
     * Types of observations whose plot counts changed: [ObservationType.Monitoring] for plant plot
     * counts and [ObservationType.BiomassMeasurements] for biomass plot counts.
     */
    val observationTypes: Set<ObservationType>,
    val upcomingOnly: Boolean = false,
)

data class PlantingSitePlotCountsUpdatedEvent(
    val plantingSiteId: PlantingSiteId,
    val observationTypesByStratum: Map<StratumId, Set<ObservationType>>,
)

/**
 * Published when a stratum's initial planting density or target plant density is changed to a
 * different value. The change fields are null for densities that didn't change.
 */
data class StratumDensityUpdatedEvent(
    val densityChanges: List<DensityChangedEventModel>,
    val plantingSiteId: PlantingSiteId,
) : RateLimitedEvent<StratumDensityUpdatedEvent> {
  override fun getMinimumInterval(): Duration = Duration.ofHours(24)

  override fun getInitialDelay(): Duration = Duration.ofMinutes(15)

  override fun getRateLimitKey() = plantingSiteId

  override fun combine(existing: StratumDensityUpdatedEvent): StratumDensityUpdatedEvent {
    val combinedChanges =
        existing.densityChanges.associateBy { it.stratumId to it.densityType }.toMutableMap()
    densityChanges.forEach { change ->
      val key = change.stratumId to change.densityType
      val existingChange = combinedChanges[key]

      combinedChanges[key] =
          DensityChangedEventModel(
              densityType = change.densityType,
              previousDensity =
                  if (existingChange != null) {
                    existingChange.previousDensity
                  } else {
                    change.previousDensity
                  },
              newDensity = change.newDensity,
              stratumId = change.stratumId,
              stratumName = change.stratumName,
          )
    }

    return StratumDensityUpdatedEvent(
        combinedChanges.values.filterNot { it.previousDensity.equalsIgnoreScale(it.newDensity) },
        plantingSiteId,
    )
  }
}

data class T0PlotDataAssignedEvent(
    val monitoringPlotId: MonitoringPlotId,
    val observationId: ObservationId? = null,
)

data class T0StratumDataAssignedEvent(val stratumId: StratumId)

data class RateLimitedT0DataAssignedEvent(
    val organizationId: OrganizationId,
    val plantingSiteId: PlantingSiteId,
    val previousSiteTempSetting: Boolean? = null,
    val newSiteTempSetting: Boolean? = null,
    val monitoringPlots: List<PlotT0DensityChangedEventModel>? = null,
    val strata: List<StratumT0DensityChangedEventModel>? = null,
) : RateLimitedEvent<RateLimitedT0DataAssignedEvent> {
  companion object {
    private fun combineSpeciesChanges(
        existingSpecies: List<SpeciesDensityChangedEventModel>,
        newSpecies: List<SpeciesDensityChangedEventModel>,
    ): List<SpeciesDensityChangedEventModel> {
      val combinedChanges = mutableMapOf<SpeciesId, SpeciesDensityChangedEventModel>()

      existingSpecies.forEach { change -> combinedChanges[change.speciesId] = change }

      // Use previousDensity from existing and newDensity from current
      newSpecies.forEach { newChange ->
        val existingChange = combinedChanges[newChange.speciesId]
        combinedChanges[newChange.speciesId] =
            if (existingChange == null) {
              newChange
            } else {
              newChange.copy(previousDensity = existingChange.previousDensity)
            }
      }

      return combinedChanges.values.filter { it.previousDensity != it.newDensity }
    }
  }

  override fun getRateLimitKey() =
      mapOf("organizationId" to organizationId, "plantingSiteId" to plantingSiteId)

  override fun getMinimumInterval(): Duration = Duration.ofHours(24)

  override fun getInitialDelay(): Duration = Duration.ofMinutes(15)

  override fun combine(existing: RateLimitedT0DataAssignedEvent): RateLimitedT0DataAssignedEvent {
    require(existing.organizationId == organizationId) {
      "Cannot combine events for different organizationIds"
    }
    require(existing.plantingSiteId == plantingSiteId) {
      "Cannot combine events for different plantingSiteIds"
    }

    val plotsMap = mutableMapOf<MonitoringPlotId, PlotT0DensityChangedEventModel>()
    existing.monitoringPlots?.forEach { plot -> plotsMap[plot.monitoringPlotId] = plot }
    // Merge current plots, combining speciesDensityChanges if plot already exists
    monitoringPlots?.forEach { newPlot ->
      val existingPlot = plotsMap[newPlot.monitoringPlotId]
      if (existingPlot == null) {
        plotsMap[newPlot.monitoringPlotId] = newPlot
      } else {
        plotsMap[newPlot.monitoringPlotId] =
            newPlot.copy(
                speciesDensityChanges =
                    combineSpeciesChanges(
                        existingPlot.speciesDensityChanges,
                        newPlot.speciesDensityChanges,
                    )
            )
      }
    }

    val strataMap = mutableMapOf<StratumId, StratumT0DensityChangedEventModel>()
    existing.strata?.forEach { stratum -> strataMap[stratum.stratumId] = stratum }
    // Merge current strata, combining speciesDensityChanges if stratum already exists
    strata?.forEach { newStratum ->
      val existingStratum = strataMap[newStratum.stratumId]
      if (existingStratum == null) {
        strataMap[newStratum.stratumId] = newStratum
      } else {
        strataMap[newStratum.stratumId] =
            newStratum.copy(
                speciesDensityChanges =
                    combineSpeciesChanges(
                        existingStratum.speciesDensityChanges,
                        newStratum.speciesDensityChanges,
                    )
            )
      }
    }

    return RateLimitedT0DataAssignedEvent(
        organizationId = organizationId,
        plantingSiteId = plantingSiteId,
        previousSiteTempSetting = existing.previousSiteTempSetting ?: previousSiteTempSetting,
        newSiteTempSetting = newSiteTempSetting ?: existing.newSiteTempSetting,
        monitoringPlots =
            if (monitoringPlots != null) plotsMap.values.toList() else existing.monitoringPlots,
        strata = if (strata != null) strataMap.values.toList() else existing.strata,
    )
  }
}

sealed interface ObservationMediaFilePersistentEvent : PersistentEvent {
  val fileId: FileId
  val monitoringPlotId: MonitoringPlotId
  val observationId: ObservationId
  val organizationId: OrganizationId
  val plantingSiteId: PlantingSiteId
}

data class ObservationMediaFileDeletedEventV1(
    override val fileId: FileId,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
) : EntityDeletedPersistentEvent, ObservationMediaFilePersistentEvent

typealias ObservationMediaFileDeletedEvent = ObservationMediaFileDeletedEventV1

data class ObservationMediaFileEditedEventV1(
    val changedFrom: Values,
    val changedTo: Values,
    override val fileId: FileId,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
) : FieldsUpdatedPersistentEvent, ObservationMediaFilePersistentEvent {
  data class Values(
      val caption: String?,
  )

  override fun listUpdatedFields(messages: Messages) =
      listOfNotNull(createUpdatedField("caption", changedFrom.caption, changedTo.caption))
}

typealias ObservationMediaFileEditedEvent = ObservationMediaFileEditedEventV1

typealias ObservationMediaFileEditedEventValues = ObservationMediaFileEditedEventV1.Values

data class ObservationMediaFileUploadedEventV1(
    val caption: String?,
    val contentType: String,
    override val fileId: FileId,
    val geolocation: Point?,
    val isOriginal: Boolean,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    val position: ObservationPlotPosition?,
    val type: ObservationMediaType,
) : EntityCreatedPersistentEvent, ObservationMediaFilePersistentEvent

typealias ObservationMediaFileUploadedEvent = ObservationMediaFileUploadedEventV1

sealed interface ObservationPlotPersistentEvent : PersistentEvent {
  val monitoringPlotId: MonitoringPlotId
  val observationId: ObservationId
  val organizationId: OrganizationId
  val plantingSiteId: PlantingSiteId
}

data class ObservationPlotCreatedEventV1(
    val isPermanent: Boolean,
    val monitoringPlotHistoryId: MonitoringPlotHistoryId,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    val plotNumber: Long,
) : EntityCreatedPersistentEvent, ObservationPlotPersistentEvent

typealias ObservationPlotCreatedEvent = ObservationPlotCreatedEventV1

data class ObservationPlotEditedEventV1(
    val changedFrom: Values,
    val changedTo: Values,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
) : FieldsUpdatedPersistentEvent, ObservationPlotPersistentEvent {
  data class Values(
      val conditions: Set<ObservableCondition>?,
      val notes: String?,
  )

  override fun listUpdatedFields(messages: Messages) =
      listOfNotNull(
          createUpdatedField(
              "conditions",
              changedFrom.conditions?.let { messages.sortedEnumList(it) },
              changedTo.conditions?.let { messages.sortedEnumList(it) },
          ),
          createUpdatedField("notes", changedFrom.notes, changedTo.notes),
      )
}

typealias ObservationPlotEditedEvent = ObservationPlotEditedEventV1

typealias ObservationPlotEditedEventValues = ObservationPlotEditedEventV1.Values

sealed interface ObservationPlotCoordinatesPersistentEvent : PersistentEvent {
  val monitoringPlotId: MonitoringPlotId
  val observationId: ObservationId
  val organizationId: OrganizationId
  val plantingSiteId: PlantingSiteId
  val position: ObservationPlotPosition
}

data class ObservationPlotCoordinatesEditedEventV1(
    val changedFrom: Values,
    val changedTo: Values,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val position: ObservationPlotPosition,
) : FieldsUpdatedPersistentEvent, ObservationPlotCoordinatesPersistentEvent {
  data class Values(val gpsCoordinates: Point? = null)

  override fun listUpdatedFields(messages: Messages) =
      listOfNotNull(
          createUpdatedField(
              "gpsCoordinates",
              changedFrom.gpsCoordinates?.let { messages.coordinates(it) },
              changedTo.gpsCoordinates?.let { messages.coordinates(it) },
          )
      )
}

typealias ObservationPlotCoordinatesEditedEvent = ObservationPlotCoordinatesEditedEventV1

typealias ObservationPlotCoordinatesEditedEventValues =
    ObservationPlotCoordinatesEditedEventV1.Values

sealed interface BiomassAdditionalSpeciesPersistentEvent : PersistentEvent {
  val biomassSpeciesId: BiomassSpeciesId
  val monitoringPlotId: MonitoringPlotId
  val observationId: ObservationId
  val organizationId: OrganizationId
  val plantingSiteId: PlantingSiteId
  val speciesId: SpeciesId?
  val speciesName: String
}

data class BiomassAdditionalSpeciesCreatedEventV1(
    override val biomassSpeciesId: BiomassSpeciesId,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val speciesId: SpeciesId?,
    override val speciesName: String,
) : BiomassAdditionalSpeciesPersistentEvent, EntityCreatedPersistentEvent

typealias BiomassAdditionalSpeciesCreatedEvent = BiomassAdditionalSpeciesCreatedEventV1

data class BiomassAdditionalSpeciesDeletedEventV1(
    override val biomassSpeciesId: BiomassSpeciesId,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val speciesId: SpeciesId?,
    override val speciesName: String,
) : BiomassAdditionalSpeciesPersistentEvent, EntityDeletedPersistentEvent

typealias BiomassAdditionalSpeciesDeletedEvent = BiomassAdditionalSpeciesDeletedEventV1

sealed interface BiomassDetailsPersistentEvent : PersistentEvent {
  val monitoringPlotId: MonitoringPlotId
  val observationId: ObservationId
  val organizationId: OrganizationId
  val plantingSiteId: PlantingSiteId
}

data class BiomassDetailsCreatedEventV1(
    val description: String? = null,
    val forestType: BiomassForestType,
    val herbaceousCoverPercent: Int,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    val ph: BigDecimal? = null,
    override val plantingSiteId: PlantingSiteId,
    val salinityPpt: BigDecimal? = null,
    val smallTreesCountHigh: Int,
    val smallTreesCountLow: Int,
    val soilAssessment: String,
    val soilType: SoilType? = null,
    val tide: MangroveTide? = null,
    val tideTime: Instant? = null,
    val waterDepthCm: Int? = null,
) : EntityCreatedPersistentEvent, BiomassDetailsPersistentEvent

typealias BiomassDetailsCreatedEvent = BiomassDetailsCreatedEventV1

data class BiomassDetailsUpdatedEventV1(
    val changedFrom: Values,
    val changedTo: Values,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
) : FieldsUpdatedPersistentEvent, BiomassDetailsPersistentEvent {
  data class Values(
      val description: String? = null,
      val forestType: BiomassForestType? = null,
      val herbaceousCoverPercent: Int? = null,
      val ph: BigDecimal? = null,
      val salinity: BigDecimal? = null,
      val smallTreeCountRange: Pair<Int, Int>? = null,
      val soilAssessment: String? = null,
      val soilType: SoilType? = null,
      val tide: MangroveTide? = null,
      val tideTime: Instant? = null,
      val waterDepth: Int? = null,
  )

  override fun listUpdatedFields(messages: Messages) =
      listOfNotNull(
          createUpdatedField("description", changedFrom.description, changedTo.description),
          createUpdatedField(
              "forestType",
              changedFrom.forestType?.getDisplayName(currentLocale()),
              changedTo.forestType?.getDisplayName(currentLocale()),
          ),
          createUpdatedField(
              "herbaceousCoverPercent",
              messages.numericValueOrNull(changedFrom.herbaceousCoverPercent),
              messages.numericValueOrNull(changedTo.herbaceousCoverPercent),
          ),
          createUpdatedField(
              "ph",
              messages.numericValueOrNull(changedFrom.ph),
              messages.numericValueOrNull(changedTo.ph),
          ),
          createUpdatedField(
              "salinity",
              messages.numericValueOrNull(changedFrom.salinity),
              messages.numericValueOrNull(changedTo.salinity),
          ),
          createUpdatedField(
              "smallTreeCountRange",
              renderSmallTreeCountRange(changedFrom, messages),
              renderSmallTreeCountRange(changedTo, messages),
          ),
          createUpdatedField(
              "soilAssessment",
              changedFrom.soilAssessment,
              changedTo.soilAssessment,
          ),
          createUpdatedField(
              "soilType",
              changedFrom.soilType?.getDisplayName(currentLocale()),
              changedTo.soilType?.getDisplayName(currentLocale()),
          ),
          createUpdatedField(
              "tide",
              changedFrom.tide?.getDisplayName(currentLocale()),
              changedTo.tide?.getDisplayName(currentLocale()),
          ),
          // The tide timestamp is shown in the browser's time zone in the web app; we don't have
          // access to that here but we can use the user's selected time zone as a substitute.
          createUpdatedField(
              "tideTime",
              messages.timestampOrNull(changedFrom.tideTime, currentUser().timeZone),
              messages.timestampOrNull(changedTo.tideTime, currentUser().timeZone),
          ),
          createUpdatedField(
              "waterDepth",
              messages.numericValueOrNull(changedFrom.waterDepth),
              messages.numericValueOrNull(changedTo.waterDepth),
          ),
      )

  private fun renderSmallTreeCountRange(values: Values, messages: Messages): String? {
    val (low, high) = values.smallTreeCountRange ?: return null
    val lowString = messages.numericValueOrNull(low)
    val highString = messages.numericValueOrNull(high)

    return if (high > 0) {
      "$lowString-$highString"
    } else {
      "+$lowString"
    }
  }
}

typealias BiomassDetailsUpdatedEvent = BiomassDetailsUpdatedEventV1

typealias BiomassDetailsUpdatedEventValues = BiomassDetailsUpdatedEventV1.Values

sealed interface BiomassQuadratPersistentEvent : PersistentEvent {
  val monitoringPlotId: MonitoringPlotId
  val observationId: ObservationId
  val organizationId: OrganizationId
  val plantingSiteId: PlantingSiteId
  val position: ObservationPlotPosition
}

data class BiomassQuadratCreatedEventV1(
    val description: String?,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val position: ObservationPlotPosition,
) : BiomassQuadratPersistentEvent, EntityCreatedPersistentEvent

typealias BiomassQuadratCreatedEvent = BiomassQuadratCreatedEventV1

data class BiomassQuadratDetailsUpdatedEventV1(
    val changedFrom: Values,
    val changedTo: Values,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val position: ObservationPlotPosition,
) : BiomassQuadratPersistentEvent, FieldsUpdatedPersistentEvent {
  data class Values(
      val description: String?,
  )

  override fun listUpdatedFields(messages: Messages) =
      listOfNotNull(
          createUpdatedField("description", changedFrom.description, changedTo.description),
      )
}

typealias BiomassQuadratDetailsUpdatedEvent = BiomassQuadratDetailsUpdatedEventV1

typealias BiomassQuadratDetailsUpdatedEventValues = BiomassQuadratDetailsUpdatedEventV1.Values

sealed interface BiomassQuadratSpeciesPersistentEvent : PersistentEvent {
  val biomassSpeciesId: BiomassSpeciesId
  val monitoringPlotId: MonitoringPlotId
  val observationId: ObservationId
  val organizationId: OrganizationId
  val plantingSiteId: PlantingSiteId
  val position: ObservationPlotPosition
  val speciesId: SpeciesId?
  val speciesName: String
}

data class BiomassQuadratSpeciesCreatedEventV1(
    override val biomassSpeciesId: BiomassSpeciesId,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val position: ObservationPlotPosition,
    override val speciesId: SpeciesId?,
    override val speciesName: String,
    val abundance: Int,
) : BiomassQuadratSpeciesPersistentEvent, FieldsCreatedPersistentEvent {
  override fun listInitialFields(messages: Messages) =
      listOfNotNull(createInitialField("abundance", abundance.toString()))
}

typealias BiomassQuadratSpeciesCreatedEvent = BiomassQuadratSpeciesCreatedEventV1

data class BiomassQuadratSpeciesDeletedEventV1(
    override val biomassSpeciesId: BiomassSpeciesId,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val position: ObservationPlotPosition,
    override val speciesId: SpeciesId?,
    override val speciesName: String,
) : BiomassQuadratSpeciesPersistentEvent, EntityDeletedPersistentEvent

typealias BiomassQuadratSpeciesDeletedEvent = BiomassQuadratSpeciesDeletedEventV1

data class BiomassQuadratSpeciesUpdatedEventV1(
    val changedFrom: Values,
    val changedTo: Values,
    val biomassSpeciesId: BiomassSpeciesId,
    val monitoringPlotId: MonitoringPlotId,
    val observationId: ObservationId,
    val organizationId: OrganizationId,
    val plantingSiteId: PlantingSiteId,
    val position: ObservationPlotPosition,
) : UpgradableEvent {
  data class Values(
      val abundance: Int?,
  )

  override fun toNextVersion(
      eventLogId: EventLogId,
      eventUpgradeUtils: EventUpgradeUtils,
  ): BiomassQuadratSpeciesUpdatedEventV2 {
    val biomassSpeciesIdentity =
        eventUpgradeUtils.getBiomassSpeciesIdentity(biomassSpeciesId, eventLogId)
    return BiomassQuadratSpeciesUpdatedEventV2(
        changedFrom = BiomassQuadratSpeciesUpdatedEventV2.Values(changedFrom.abundance),
        changedTo = BiomassQuadratSpeciesUpdatedEventV2.Values(changedTo.abundance),
        biomassSpeciesId = biomassSpeciesId,
        monitoringPlotId = monitoringPlotId,
        observationId = observationId,
        organizationId = organizationId,
        plantingSiteId = plantingSiteId,
        position = position,
        speciesId = biomassSpeciesIdentity.speciesId,
        speciesName = biomassSpeciesIdentity.speciesName,
    )
  }
}

data class BiomassQuadratSpeciesUpdatedEventV2(
    val changedFrom: Values,
    val changedTo: Values,
    override val biomassSpeciesId: BiomassSpeciesId,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val position: ObservationPlotPosition,
    override val speciesId: SpeciesId?,
    override val speciesName: String,
) : BiomassQuadratSpeciesPersistentEvent, FieldsUpdatedPersistentEvent {
  data class Values(
      val abundance: Int?,
  )

  override fun listUpdatedFields(messages: Messages) =
      listOfNotNull(
          createUpdatedField(
              "abundance",
              messages.numericValueOrNull(changedFrom.abundance),
              messages.numericValueOrNull(changedTo.abundance),
          ),
      )
}

typealias BiomassQuadratSpeciesUpdatedEvent = BiomassQuadratSpeciesUpdatedEventV2

typealias BiomassQuadratSpeciesUpdatedEventValues = BiomassQuadratSpeciesUpdatedEventV2.Values

sealed interface BiomassSpeciesPersistentEvent : PersistentEvent {
  val biomassSpeciesId: BiomassSpeciesId
  val monitoringPlotId: MonitoringPlotId
  val observationId: ObservationId
  val organizationId: OrganizationId
  val plantingSiteId: PlantingSiteId
  val speciesId: SpeciesId?
  val speciesName: String
}

data class BiomassSpeciesCreatedEventV1(
    val biomassSpeciesId: BiomassSpeciesId,
    val commonName: String?,
    val isInvasive: Boolean,
    val isThreatened: Boolean,
    val monitoringPlotId: MonitoringPlotId,
    val observationId: ObservationId,
    val organizationId: OrganizationId,
    val plantingSiteId: PlantingSiteId,
    val scientificName: String?,
    val speciesId: SpeciesId?,
) : UpgradableEvent {
  override fun toNextVersion(
      eventLogId: EventLogId,
      eventUpgradeUtils: EventUpgradeUtils,
  ): BiomassSpeciesCreatedEventV2 = eventUpgradeUtils.upgrade(this)
}

data class BiomassSpeciesCreatedEventV2(
    override val biomassSpeciesId: BiomassSpeciesId,
    val isInvasive: Boolean,
    val isThreatened: Boolean,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    val scientificName: String?,
    override val speciesId: SpeciesId?,
    override val speciesName: String,
) : BiomassSpeciesPersistentEvent, EntityCreatedPersistentEvent

typealias BiomassSpeciesCreatedEvent = BiomassSpeciesCreatedEventV2

data class BiomassSpeciesDeletedEventV1(
    override val biomassSpeciesId: BiomassSpeciesId,
    val isImplicit: Boolean = false,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    val scientificName: String?,
    override val speciesId: SpeciesId?,
    override val speciesName: String,
) : BiomassSpeciesPersistentEvent, EntityDeletedPersistentEvent

typealias BiomassSpeciesDeletedEvent = BiomassSpeciesDeletedEventV1

data class BiomassSpeciesUpdatedEventV1(
    val changedFrom: Values,
    val changedTo: Values,
    val biomassSpeciesId: BiomassSpeciesId,
    val monitoringPlotId: MonitoringPlotId,
    val observationId: ObservationId,
    val organizationId: OrganizationId,
    val plantingSiteId: PlantingSiteId,
) : UpgradableEvent {
  data class Values(
      val isInvasive: Boolean?,
      val isThreatened: Boolean?,
  )

  override fun toNextVersion(
      eventLogId: EventLogId,
      eventUpgradeUtils: EventUpgradeUtils,
  ): BiomassSpeciesUpdatedEventV2 {
    val biomassSpeciesIdentity =
        eventUpgradeUtils.getBiomassSpeciesIdentity(biomassSpeciesId, eventLogId)
    return BiomassSpeciesUpdatedEventV2(
        changedFrom =
            BiomassSpeciesUpdatedEventV2.Values(
                isInvasive = changedFrom.isInvasive,
                isThreatened = changedFrom.isThreatened,
            ),
        changedTo =
            BiomassSpeciesUpdatedEventV2.Values(
                isInvasive = changedTo.isInvasive,
                isThreatened = changedTo.isThreatened,
            ),
        biomassSpeciesId = biomassSpeciesId,
        monitoringPlotId = monitoringPlotId,
        observationId = observationId,
        organizationId = organizationId,
        plantingSiteId = plantingSiteId,
        speciesId = biomassSpeciesIdentity.speciesId,
        speciesName = biomassSpeciesIdentity.speciesName,
    )
  }
}

data class BiomassSpeciesUpdatedEventV2(
    val changedFrom: Values,
    val changedTo: Values,
    override val biomassSpeciesId: BiomassSpeciesId,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val speciesId: SpeciesId?,
    override val speciesName: String,
) : BiomassSpeciesPersistentEvent, FieldsUpdatedPersistentEvent {
  data class Values(
      val isInvasive: Boolean?,
      val isThreatened: Boolean?,
  )

  override fun listUpdatedFields(messages: Messages) =
      listOfNotNull(
          createUpdatedField(
              "isInvasive",
              messages.booleanOrNull(changedFrom.isInvasive),
              messages.booleanOrNull(changedTo.isInvasive),
          ),
          createUpdatedField(
              "isThreatened",
              messages.booleanOrNull(changedFrom.isThreatened),
              messages.booleanOrNull(changedTo.isThreatened),
          ),
      )
}

typealias BiomassSpeciesUpdatedEvent = BiomassSpeciesUpdatedEventV2

typealias BiomassSpeciesUpdatedEventValues = BiomassSpeciesUpdatedEventV2.Values

sealed interface MonitoringSpeciesPersistentEvent : PersistentEvent {
  val certainty: RecordedSpeciesCertainty
  val monitoringPlotId: MonitoringPlotId
  val observationId: ObservationId
  val organizationId: OrganizationId
  val plantingSiteId: PlantingSiteId
  val speciesId: SpeciesId?
  val speciesName: String?
}

data class MonitoringSpeciesTotalsEditedEventV1(
    override val certainty: RecordedSpeciesCertainty,
    val changedFrom: Values,
    val changedTo: Values,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val speciesId: SpeciesId?,
    override val speciesName: String?,
) : FieldsUpdatedPersistentEvent, MonitoringSpeciesPersistentEvent {
  data class Values(
      val totalDead: Int? = null,
      val totalExisting: Int? = null,
      val totalLive: Int? = null,
  )

  override fun listUpdatedFields(
      messages: Messages
  ): List<FieldsUpdatedPersistentEvent.UpdatedField> {
    return listOfNotNull(
        createUpdatedField(
            "totalExisting",
            messages.numericValueOrNull(changedFrom.totalExisting),
            messages.numericValueOrNull(changedTo.totalExisting),
        ),
        createUpdatedField(
            "totalLive",
            messages.numericValueOrNull(changedFrom.totalLive),
            messages.numericValueOrNull(changedTo.totalLive),
        ),
        createUpdatedField(
            "totalDead",
            messages.numericValueOrNull(changedFrom.totalDead),
            messages.numericValueOrNull(changedTo.totalDead),
        ),
    )
  }
}

typealias MonitoringSpeciesTotalsEditedEvent = MonitoringSpeciesTotalsEditedEventV1

typealias MonitoringSpeciesTotalsEditedEventValues = MonitoringSpeciesTotalsEditedEventV1.Values

data class RateLimitedMonitoringSpeciesTotalsEditedEvent(
    val changes: List<PlotChange>,
    val organizationId: OrganizationId,
    val plantingSiteId: PlantingSiteId,
) : RateLimitedEvent<RateLimitedMonitoringSpeciesTotalsEditedEvent> {
  data class PlantCounts(
      val totalDead: Int? = null,
      val totalExisting: Int? = null,
      val totalLive: Int? = null,
  )

  data class PlotChange(
      val certainty: RecordedSpeciesCertainty,
      val changedFrom: Int?,
      val changedTo: Int?,
      val monitoringPlotId: MonitoringPlotId,
      val observationId: ObservationId,
      val speciesId: SpeciesId?,
      val speciesName: String?,
      val plantStatus: RecordedPlantStatus,
  )

  override fun getRateLimitKey() =
      mapOf("organizationId" to organizationId, "plantingSiteId" to plantingSiteId)

  override fun getMinimumInterval(): Duration = Duration.ofHours(24)

  override fun getInitialDelay(): Duration = Duration.ofMinutes(15)

  override fun combine(
      existing: RateLimitedMonitoringSpeciesTotalsEditedEvent
  ): RateLimitedMonitoringSpeciesTotalsEditedEvent {
    require(existing.organizationId == organizationId) {
      "Cannot combine events for different organizationIds"
    }
    require(existing.plantingSiteId == plantingSiteId) {
      "Cannot combine events for different plantingSiteIds"
    }

    return existing.copy(changes = existing.changes + changes)
  }

  companion object {
    fun of(
        event: MonitoringSpeciesTotalsEditedEvent
    ): RateLimitedMonitoringSpeciesTotalsEditedEvent? {
      fun changeForStatus(
          status: RecordedPlantStatus,
          getTotal: (MonitoringSpeciesTotalsEditedEventValues) -> Int?,
      ): PlotChange? {
        val fromTotal = getTotal(event.changedFrom)
        val toTotal = getTotal(event.changedTo)
        return if (fromTotal != toTotal) {
          PlotChange(
              certainty = event.certainty,
              changedFrom = fromTotal,
              changedTo = toTotal,
              monitoringPlotId = event.monitoringPlotId,
              observationId = event.observationId,
              plantStatus = status,
              speciesId = event.speciesId,
              speciesName = event.speciesName,
          )
        } else {
          null
        }
      }

      val changes =
          listOfNotNull(
              changeForStatus(RecordedPlantStatus.Dead) { it.totalDead },
              changeForStatus(RecordedPlantStatus.Existing) { it.totalExisting },
              changeForStatus(RecordedPlantStatus.Live) { it.totalLive },
          )

      return if (changes.isNotEmpty()) {
        return RateLimitedMonitoringSpeciesTotalsEditedEvent(
            changes = changes,
            organizationId = event.organizationId,
            plantingSiteId = event.plantingSiteId,
        )
      } else {
        null
      }
    }
  }
}

sealed interface RecordedTreePersistentEvent : PersistentEvent {
  val monitoringPlotId: MonitoringPlotId
  val observationId: ObservationId
  val organizationId: OrganizationId
  val plantingSiteId: PlantingSiteId
  val recordedTreeId: RecordedTreeId
}

data class RecordedTreeCreatedEventV1(
    val biomassSpeciesId: BiomassSpeciesId,
    val boleHeightM: BigDecimal? = null,
    val description: String? = null,
    val diameterAtBreastHeightCm: BigDecimal? = null,
    val gpsCoordinates: Point? = null,
    val heightM: BigDecimal? = null,
    val isDead: Boolean,
    val monitoringPlotId: MonitoringPlotId,
    val observationId: ObservationId,
    val organizationId: OrganizationId,
    val plantingSiteId: PlantingSiteId,
    val pointOfMeasurementM: BigDecimal? = null,
    val recordedTreeId: RecordedTreeId,
    val shrubDiameterCm: Int? = null,
    val speciesId: SpeciesId? = null,
    val speciesName: String? = null,
    val treeCrownDiameterCm: Int? = null,
    val treeGrowthForm: String,
    val treeNumber: Int,
    val trunkNumber: Int,
) : UpgradableEvent {
  override fun toNextVersion(
      eventLogId: EventLogId,
      eventUpgradeUtils: EventUpgradeUtils,
  ): RecordedTreeCreatedEventV2 =
      RecordedTreeCreatedEventV2(
          biomassSpeciesId = biomassSpeciesId,
          boleHeightM = boleHeightM,
          description = description,
          diameterAtBreastHeightCm = diameterAtBreastHeightCm,
          gpsCoordinates = gpsCoordinates,
          heightM = heightM,
          isDead = isDead,
          monitoringPlotId = monitoringPlotId,
          observationId = observationId,
          organizationId = organizationId,
          plantingSiteId = plantingSiteId,
          pointOfMeasurementM = pointOfMeasurementM,
          recordedTreeId = recordedTreeId,
          shrubDiameterCm = shrubDiameterCm,
          speciesId = speciesId,
          speciesName = speciesName,
          stemNumber = trunkNumber,
          treeCrownDiameterCm = treeCrownDiameterCm,
          treeGrowthForm = treeGrowthFormFromV1(treeGrowthForm),
          treeNumber = treeNumber,
      )
}

data class RecordedTreeCreatedEventV2(
    val biomassSpeciesId: BiomassSpeciesId,
    val boleHeightM: BigDecimal? = null,
    val description: String? = null,
    val diameterAtBreastHeightCm: BigDecimal? = null,
    val gpsCoordinates: Point? = null,
    val heightM: BigDecimal? = null,
    val isDead: Boolean,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    @JsonAlias("treeOrigin") val plantOrigin: PlantOrigin? = null,
    val pointOfMeasurementM: BigDecimal? = null,
    override val recordedTreeId: RecordedTreeId,
    val shrubDiameterCm: Int? = null,
    val speciesId: SpeciesId? = null,
    val speciesName: String? = null,
    val stemNumber: Int,
    val treeCrownDiameterCm: Int? = null,
    val treeGrowthForm: TreeGrowthForm,
    val treeNumber: Int,
) : EntityCreatedPersistentEvent, RecordedTreePersistentEvent

typealias RecordedTreeCreatedEvent = RecordedTreeCreatedEventV2

data class RecordedTreeDeletedEventV1(
    val biomassSpeciesId: BiomassSpeciesId,
    val monitoringPlotId: MonitoringPlotId,
    val observationId: ObservationId,
    val organizationId: OrganizationId,
    val plantingSiteId: PlantingSiteId,
    val recordedTreeId: RecordedTreeId,
    val speciesId: SpeciesId?,
    val speciesName: String,
    val treeGrowthForm: String,
    val treeNumber: Int,
    val trunkNumber: Int,
) : UpgradableEvent {
  override fun toNextVersion(
      eventLogId: EventLogId,
      eventUpgradeUtils: EventUpgradeUtils,
  ): RecordedTreeDeletedEventV2 =
      RecordedTreeDeletedEventV2(
          biomassSpeciesId = biomassSpeciesId,
          monitoringPlotId = monitoringPlotId,
          observationId = observationId,
          organizationId = organizationId,
          plantingSiteId = plantingSiteId,
          recordedTreeId = recordedTreeId,
          speciesId = speciesId,
          speciesName = speciesName,
          stemNumber = trunkNumber,
          treeGrowthForm = treeGrowthFormFromV1(treeGrowthForm),
          treeNumber = treeNumber,
      )
}

data class RecordedTreeDeletedEventV2(
    val biomassSpeciesId: BiomassSpeciesId,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val recordedTreeId: RecordedTreeId,
    val speciesId: SpeciesId?,
    val speciesName: String,
    val stemNumber: Int,
    val treeGrowthForm: TreeGrowthForm,
    val treeNumber: Int,
) : EntityDeletedPersistentEvent, RecordedTreePersistentEvent

typealias RecordedTreeDeletedEvent = RecordedTreeDeletedEventV2

/** V1 events use "Trunk" as the growth form of each stem of a multi-stem tree. */
private fun treeGrowthFormFromV1(value: String): TreeGrowthForm =
    if (value == "Trunk") TreeGrowthForm.Stem else TreeGrowthForm.forJsonValue(value)

data class RecordedTreeUpdatedEventV1(
    val changedFrom: Values,
    val changedTo: Values,
    override val monitoringPlotId: MonitoringPlotId,
    override val observationId: ObservationId,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val recordedTreeId: RecordedTreeId,
) : FieldsUpdatedPersistentEvent, RecordedTreePersistentEvent {
  data class Values(
      val boleHeightM: BigDecimal? = null,
      val biomassSpeciesId: BiomassSpeciesId? = null,
      val description: String? = null,
      val diameterAtBreastHeightCm: BigDecimal? = null,
      val heightM: BigDecimal? = null,
      val isDead: Boolean? = null,
      val plantOrigin: PlantOrigin? = null,
      val pointOfMeasurementM: BigDecimal? = null,
      val speciesId: SpeciesId? = null,
      val speciesName: String? = null,
      val shrubDiameterCm: Int? = null,
      val treeCrownDiameterCm: Int? = null,
  )

  override fun listUpdatedFields(messages: Messages) =
      listOfNotNull(
          createUpdatedField(
              "boleHeightM",
              messages.numericValueOrNull(changedFrom.boleHeightM),
              messages.numericValueOrNull(changedTo.boleHeightM),
          ),
          createUpdatedField("description", changedFrom.description, changedTo.description),
          createUpdatedField(
              "diameterAtBreastHeightCm",
              messages.numericValueOrNull(changedFrom.diameterAtBreastHeightCm),
              messages.numericValueOrNull(changedTo.diameterAtBreastHeightCm),
          ),
          createUpdatedField(
              "heightM",
              messages.numericValueOrNull(changedFrom.heightM),
              messages.numericValueOrNull(changedTo.heightM),
          ),
          createUpdatedField(
              "isDead",
              messages.booleanOrNull(changedFrom.isDead),
              messages.booleanOrNull(changedTo.isDead),
          ),
          createUpdatedField(
              "pointOfMeasurementM",
              messages.numericValueOrNull(changedFrom.pointOfMeasurementM),
              messages.numericValueOrNull(changedTo.pointOfMeasurementM),
          ),
          createUpdatedField(
              "shrubDiameterCm",
              messages.numericValueOrNull(changedFrom.shrubDiameterCm),
              messages.numericValueOrNull(changedTo.shrubDiameterCm),
          ),
          createUpdatedField("speciesName", changedFrom.speciesName, changedTo.speciesName),
          createUpdatedField(
              "treeCrownDiameterCm",
              messages.numericValueOrNull(changedFrom.treeCrownDiameterCm),
              messages.numericValueOrNull(changedTo.treeCrownDiameterCm),
          ),
          createUpdatedField(
              "plantOrigin",
              changedFrom.plantOrigin?.getDisplayName(currentLocale()),
              changedTo.plantOrigin?.getDisplayName(currentLocale()),
          ),
      )
}

typealias RecordedTreeUpdatedEvent = RecordedTreeUpdatedEventV1

typealias RecordedTreeUpdatedEventValues = RecordedTreeUpdatedEventV1.Values
