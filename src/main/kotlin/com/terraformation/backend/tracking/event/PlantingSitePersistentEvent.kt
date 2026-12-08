package com.terraformation.backend.tracking.event

import com.terraformation.backend.db.default_schema.OperationId
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.PlotPrecisionLevel
import com.terraformation.backend.eventlog.FieldsUpdatedPersistentEvent
import com.terraformation.backend.eventlog.OperationCorrelatedEvent
import com.terraformation.backend.eventlog.PersistentEvent
import com.terraformation.backend.i18n.Messages
import com.terraformation.backend.i18n.currentLocale

sealed interface PlantingSitePersistentEvent : PersistentEvent {
  val organizationId: OrganizationId
  val plantingSiteId: PlantingSiteId
  val plantingSiteName: String
}

data class DefaultPlotPrecisionLevelChangedEventV1(
    val changedFrom: Values,
    val changedTo: Values,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val plantingSiteName: String,
    override val operationId: OperationId? = null,
) : FieldsUpdatedPersistentEvent, PlantingSitePersistentEvent, OperationCorrelatedEvent {
  data class Values(val defaultPlotPrecisionLevel: PlotPrecisionLevel)

  override fun listUpdatedFields(messages: Messages) =
      listOfNotNull(
          createUpdatedField(
              "defaultPlotPrecisionLevel",
              changedFrom.defaultPlotPrecisionLevel.getDisplayName(currentLocale()),
              changedTo.defaultPlotPrecisionLevel.getDisplayName(currentLocale()),
          )
      )
}

typealias DefaultPlotPrecisionLevelChangedEvent = DefaultPlotPrecisionLevelChangedEventV1

typealias DefaultPlotPrecisionLevelChangedEventValues =
    DefaultPlotPrecisionLevelChangedEventV1.Values

data class SurvivalRateIncludesTempPlotsChangedEventV1(
    val changedFrom: Values,
    val changedTo: Values,
    override val organizationId: OrganizationId,
    override val plantingSiteId: PlantingSiteId,
    override val plantingSiteName: String,
) : FieldsUpdatedPersistentEvent, PlantingSitePersistentEvent {
  data class Values(val survivalRateIncludesTempPlots: Boolean? = null)

  override fun listUpdatedFields(messages: Messages) =
      listOfNotNull(
          createUpdatedField(
              "survivalRateIncludesTempPlots",
              messages.booleanOrNull(changedFrom.survivalRateIncludesTempPlots),
              messages.booleanOrNull(changedTo.survivalRateIncludesTempPlots),
          )
      )
}

typealias SurvivalRateIncludesTempPlotsChangedEvent = SurvivalRateIncludesTempPlotsChangedEventV1

typealias SurvivalRateIncludesTempPlotsChangedEventValues =
    SurvivalRateIncludesTempPlotsChangedEventV1.Values
