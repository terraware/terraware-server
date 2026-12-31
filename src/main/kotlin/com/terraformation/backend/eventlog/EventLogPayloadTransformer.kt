package com.terraformation.backend.eventlog

import com.terraformation.backend.customer.db.SimpleUserStore
import com.terraformation.backend.customer.event.OrganizationPersistentEvent
import com.terraformation.backend.customer.event.ProjectPersistentEvent
import com.terraformation.backend.eventlog.api.AccessionPhotoSubjectPayload
import com.terraformation.backend.eventlog.api.AccessionSubjectPayload
import com.terraformation.backend.eventlog.api.BiomassAdditionalSpeciesSubjectPayload
import com.terraformation.backend.eventlog.api.BiomassDetailsSubjectPayload
import com.terraformation.backend.eventlog.api.BiomassQuadratSpeciesSubjectPayload
import com.terraformation.backend.eventlog.api.BiomassQuadratSubjectPayload
import com.terraformation.backend.eventlog.api.BiomassSpeciesSubjectPayload
import com.terraformation.backend.eventlog.api.CalculatedValuePayload
import com.terraformation.backend.eventlog.api.CreatedActionPayload
import com.terraformation.backend.eventlog.api.CreatedFieldPayload
import com.terraformation.backend.eventlog.api.DeletedActionPayload
import com.terraformation.backend.eventlog.api.EventActionPayload
import com.terraformation.backend.eventlog.api.EventLogEntryPayload
import com.terraformation.backend.eventlog.api.EventSubjectName
import com.terraformation.backend.eventlog.api.EventSubjectPayload
import com.terraformation.backend.eventlog.api.FieldUpdatedActionPayload
import com.terraformation.backend.eventlog.api.MonitoringSpeciesSubjectPayload
import com.terraformation.backend.eventlog.api.ObservationPlotCoordinatesSubjectPayload
import com.terraformation.backend.eventlog.api.ObservationPlotMediaSubjectPayload
import com.terraformation.backend.eventlog.api.ObservationPlotSubjectPayload
import com.terraformation.backend.eventlog.api.OrganizationSubjectPayload
import com.terraformation.backend.eventlog.api.PlantingDateRequestSpeciesSubjectPayload
import com.terraformation.backend.eventlog.api.PlantingDateRequestSubjectPayload
import com.terraformation.backend.eventlog.api.PlantingSeasonAllocatedSpeciesSubjectPayload
import com.terraformation.backend.eventlog.api.PlantingSeasonScheduledDateSpeciesSubjectPayload
import com.terraformation.backend.eventlog.api.PlantingSeasonScheduledDateSubjectPayload
import com.terraformation.backend.eventlog.api.PlantingSeasonSpeciesTargetSubjectPayload
import com.terraformation.backend.eventlog.api.PlantingSeasonSubjectPayload
import com.terraformation.backend.eventlog.api.PlantingSeasonWithdrawalSubjectPayload
import com.terraformation.backend.eventlog.api.PlantingSiteSubjectPayload
import com.terraformation.backend.eventlog.api.PlotT0DensitySubjectPayload
import com.terraformation.backend.eventlog.api.PlotT0ObservationSubjectPayload
import com.terraformation.backend.eventlog.api.ProjectSubjectPayload
import com.terraformation.backend.eventlog.api.RecordedTreeSubjectPayload
import com.terraformation.backend.eventlog.api.StratumPlotSelectionSettingsSubjectPayload
import com.terraformation.backend.eventlog.api.StratumT0DensitySubjectPayload
import com.terraformation.backend.eventlog.api.ViabilityTestSubjectPayload
import com.terraformation.backend.eventlog.api.WithdrawalSubjectPayload
import com.terraformation.backend.eventlog.db.EventLogStore
import com.terraformation.backend.eventlog.model.EventLogEntry
import com.terraformation.backend.i18n.Messages
import com.terraformation.backend.log.perClassLogger
import com.terraformation.backend.plantingmanagement.event.PlantingDateRequestPersistentEvent
import com.terraformation.backend.plantingmanagement.event.PlantingDateRequestSpeciesPersistentEvent
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonAllocatedSpeciesPersistentEvent
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonPersistentEvent
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonScheduledDatePersistentEvent
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonScheduledDateSpeciesPersistentEvent
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonSpeciesTargetPersistentEvent
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonWithdrawalCreatedEvent
import com.terraformation.backend.seedbank.event.AccessionPersistentEvent
import com.terraformation.backend.seedbank.event.AccessionPhotoPersistentEvent
import com.terraformation.backend.seedbank.event.AccessionPhotoReplacedEvent
import com.terraformation.backend.seedbank.event.ViabilityTestPersistentEvent
import com.terraformation.backend.seedbank.event.WithdrawalPersistentEvent
import com.terraformation.backend.tracking.event.BiomassAdditionalSpeciesPersistentEvent
import com.terraformation.backend.tracking.event.BiomassDetailsPersistentEvent
import com.terraformation.backend.tracking.event.BiomassQuadratPersistentEvent
import com.terraformation.backend.tracking.event.BiomassQuadratSpeciesPersistentEvent
import com.terraformation.backend.tracking.event.BiomassSpeciesPersistentEvent
import com.terraformation.backend.tracking.event.MonitoringSpeciesPersistentEvent
import com.terraformation.backend.tracking.event.ObservationMediaFilePersistentEvent
import com.terraformation.backend.tracking.event.ObservationPlotCoordinatesPersistentEvent
import com.terraformation.backend.tracking.event.ObservationPlotPersistentEvent
import com.terraformation.backend.tracking.event.PlantingSitePersistentEvent
import com.terraformation.backend.tracking.event.PlotT0DensityPersistentEvent
import com.terraformation.backend.tracking.event.PlotT0ObservationPersistentEvent
import com.terraformation.backend.tracking.event.RecordedTreePersistentEvent
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEvent
import com.terraformation.backend.tracking.event.StratumT0DensityPersistentEvent
import jakarta.inject.Named
import org.jooq.DSLContext

@Named
class EventLogPayloadTransformer(
    private val dslContext: DSLContext,
    private val messages: Messages,
    private val simpleUserStore: SimpleUserStore,
) {
  private val log = perClassLogger()

  /**
   * Returns a list of [EventLogEntryPayload] objects representing a sequence of events. This is not
   * necessarily a 1:1 mapping; a single event can map to multiple payloads, e.g., if the event
   * describes an update of multiple fields.
   *
   * The logic that produces a payload for a given event can refer to earlier events in the list,
   * e.g., to pull an entity's name from its "created" event. Therefore, it's important that
   * [entries] include all the events for each entity whose events are included. This should happen
   * automatically if the list of events is queried using the event interfaces from
   * [EventSubjectName].
   *
   * The list of entries must be in chronological order; the query methods in [EventLogStore] return
   * chronological results, so this usually doesn't require any additional work.
   */
  fun eventsToPayloads(entries: List<EventLogEntry<PersistentEvent>>): List<EventLogEntryPayload> {
    val context = EventLogPayloadContext(dslContext, entries, messages)
    val users = simpleUserStore.fetchSimpleUsersById(entries.map { it.createdBy }.distinct())

    return entries.flatMap { entry ->
      val subject = getSubject(entry.event, context)

      if (subject != null) {
        getActions(entry.event, subject).map { action ->
          EventLogEntryPayload(
              action = action,
              eventId = entry.id,
              operationId = (entry.event as? OperationCorrelatedEvent)?.operationId,
              subject = subject,
              timestamp = entry.createdTime,
              userId = entry.createdBy,
              userName = users[entry.createdBy]?.fullName ?: messages.formerUser(),
          )
        }
      } else {
        emptyList()
      }
    }
  }

  private fun getSubject(
      event: PersistentEvent,
      context: EventLogPayloadContext,
  ): EventSubjectPayload? {
    return when (event) {
      is AccessionPersistentEvent -> AccessionSubjectPayload.forEvent(event, context)
      is AccessionPhotoPersistentEvent -> AccessionPhotoSubjectPayload.forEvent(event, context)
      is BiomassAdditionalSpeciesPersistentEvent ->
          BiomassAdditionalSpeciesSubjectPayload.forEvent(event, context)
      is BiomassDetailsPersistentEvent -> BiomassDetailsSubjectPayload.forEvent(event, context)
      is BiomassQuadratPersistentEvent -> BiomassQuadratSubjectPayload.forEvent(event, context)
      is BiomassQuadratSpeciesPersistentEvent ->
          BiomassQuadratSpeciesSubjectPayload.forEvent(event, context)
      is BiomassSpeciesPersistentEvent -> BiomassSpeciesSubjectPayload.forEvent(event, context)
      is MonitoringSpeciesPersistentEvent ->
          MonitoringSpeciesSubjectPayload.forEvent(event, context)
      is ObservationMediaFilePersistentEvent ->
          ObservationPlotMediaSubjectPayload.forEvent(event, context)
      is ObservationPlotCoordinatesPersistentEvent ->
          ObservationPlotCoordinatesSubjectPayload.forEvent(event, context)
      is ObservationPlotPersistentEvent -> ObservationPlotSubjectPayload.forEvent(event, context)
      is OrganizationPersistentEvent -> OrganizationSubjectPayload.forEvent(event, context)
      is PlantingDateRequestPersistentEvent ->
          PlantingDateRequestSubjectPayload.forEvent(event, context)
      is PlantingDateRequestSpeciesPersistentEvent ->
          PlantingDateRequestSpeciesSubjectPayload.forEvent(event, context)
      is PlantingSeasonPersistentEvent -> PlantingSeasonSubjectPayload.forEvent(event, context)
      is PlantingSeasonAllocatedSpeciesPersistentEvent ->
          PlantingSeasonAllocatedSpeciesSubjectPayload.forEvent(event, context)
      is PlantingSeasonScheduledDatePersistentEvent ->
          PlantingSeasonScheduledDateSubjectPayload.forEvent(event, context)
      is PlantingSeasonScheduledDateSpeciesPersistentEvent ->
          PlantingSeasonScheduledDateSpeciesSubjectPayload.forEvent(event, context)
      is PlantingSeasonSpeciesTargetPersistentEvent ->
          PlantingSeasonSpeciesTargetSubjectPayload.forEvent(event, context)
      is PlantingSeasonWithdrawalCreatedEvent ->
          PlantingSeasonWithdrawalSubjectPayload.forEvent(event, context)
      is PlantingSitePersistentEvent -> PlantingSiteSubjectPayload.forEvent(event, context)
      is PlotT0DensityPersistentEvent -> PlotT0DensitySubjectPayload.forEvent(event, context)
      is PlotT0ObservationPersistentEvent ->
          PlotT0ObservationSubjectPayload.forEvent(event, context)
      is ProjectPersistentEvent -> ProjectSubjectPayload.forEvent(event, context)
      is RecordedTreePersistentEvent -> RecordedTreeSubjectPayload.forEvent(event, context)
      is StratumT0DensityPersistentEvent -> StratumT0DensitySubjectPayload.forEvent(event, context)
      is StratumPlotSelectionSettingsChangedEvent ->
          StratumPlotSelectionSettingsSubjectPayload.forEvent(event, context)
      is ViabilityTestPersistentEvent -> ViabilityTestSubjectPayload.forEvent(event, context)
      is WithdrawalPersistentEvent -> WithdrawalSubjectPayload.forEvent(event, context)
      else -> {
        log.error("Cannot construct subject for event ${event.javaClass.name}")
        null
      }
    }
  }

  private fun getActions(
      event: PersistentEvent,
      subject: EventSubjectPayload,
  ): List<EventActionPayload> {
    return when (event) {
      // Any fields-updated events that don't implement FieldsUpdatedPersistentEvent should be
      // handled here.
      // Replacing a photo creates a new file and deletes the one it replaced, so we render it as an
      // update of the photo from the old file to the new one.
      is AccessionPhotoReplacedEvent ->
          listOf(
              toFieldUpdatedAction(
                  subject,
                  FieldsUpdatedPersistentEvent.UpdatedField(
                      "photo",
                      listOf(event.replacedFileId.toString()),
                      listOf(event.fileId.toString()),
                  ),
              )
          )

      // Events that can self-describe which fields were updated can be transformed generically.
      is FieldsUpdatedPersistentEvent ->
          event.listUpdatedFields(messages).map {
            toFieldUpdatedAction(subject, it)
          }

      // Create and delete actions don't need any event-type-specific arguments because the details
      // are already in the subject. Events that implement FieldsCreatedPersistentEvent also include
      // initial field values in the payload.
      is FieldsCreatedPersistentEvent ->
          listOf(
              CreatedActionPayload(
                  event.listInitialFields(messages).map {
                    CreatedFieldPayload(it.fieldName, it.value)
                  }
              )
          )
      is EntityCreatedPersistentEvent -> listOf(CreatedActionPayload())
      is EntityDeletedPersistentEvent -> listOf(DeletedActionPayload())

      else -> {
        log.error("Cannot construct actions for event ${event.javaClass.name}")
        emptyList()
      }
    }
  }

  internal fun toFieldUpdatedAction(
      subject: EventSubjectPayload,
      field: FieldsUpdatedPersistentEvent.UpdatedField,
  ): FieldUpdatedActionPayload =
      FieldUpdatedActionPayload(
          fieldKey = field.fieldName,
          fieldName = messages.eventSubjectFieldName(subject::class, field.fieldName),
          changedFrom = field.changedFrom,
          changedTo = field.changedTo,
          calculatedValues =
              field.calculatedValues
                  .takeIf { it.isNotEmpty() }
                  ?.map { calculatedValue ->
                    CalculatedValuePayload(
                        fieldKey = calculatedValue.fieldName,
                        fieldName =
                            messages.eventSubjectFieldName(
                                subject::class,
                                calculatedValue.fieldName,
                            ),
                        value = calculatedValue.value,
                    )
                  },
      )
}
