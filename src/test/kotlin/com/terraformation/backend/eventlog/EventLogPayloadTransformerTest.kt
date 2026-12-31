package com.terraformation.backend.eventlog

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.customer.db.SimpleUserStore
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.default_schema.EventLogId
import com.terraformation.backend.db.default_schema.FacilityId
import com.terraformation.backend.db.default_schema.FileId
import com.terraformation.backend.db.default_schema.OperationId
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.SeedTreatment
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.default_schema.UserId
import com.terraformation.backend.db.seedbank.AccessionId
import com.terraformation.backend.db.seedbank.DataSource
import com.terraformation.backend.db.seedbank.SeedQuantityUnits
import com.terraformation.backend.db.seedbank.ViabilityTestId
import com.terraformation.backend.db.seedbank.ViabilityTestSubstrate
import com.terraformation.backend.db.seedbank.ViabilityTestType
import com.terraformation.backend.db.seedbank.WithdrawalId
import com.terraformation.backend.db.seedbank.WithdrawalPurpose
import com.terraformation.backend.db.tracking.BiomassSpeciesId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationMediaType
import com.terraformation.backend.db.tracking.ObservationPlotPosition
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantingSeasonId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.PlotPrecisionLevel
import com.terraformation.backend.db.tracking.PlotSelectionMode
import com.terraformation.backend.db.tracking.RecordedTreeId
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.eventlog.api.AccessionPhotoSubjectPayload
import com.terraformation.backend.eventlog.api.AccessionSubjectPayload
import com.terraformation.backend.eventlog.api.BiomassAdditionalSpeciesSubjectPayload
import com.terraformation.backend.eventlog.api.BiomassQuadratSpeciesSubjectPayload
import com.terraformation.backend.eventlog.api.BiomassSpeciesSubjectPayload
import com.terraformation.backend.eventlog.api.CalculatedValuePayload
import com.terraformation.backend.eventlog.api.CreatedActionPayload
import com.terraformation.backend.eventlog.api.CreatedFieldPayload
import com.terraformation.backend.eventlog.api.DeletedActionPayload
import com.terraformation.backend.eventlog.api.EventLogEntryPayload
import com.terraformation.backend.eventlog.api.FieldUpdatedActionPayload
import com.terraformation.backend.eventlog.api.ObservationPlotMediaSubjectPayload
import com.terraformation.backend.eventlog.api.ObservationPlotSubjectPayload
import com.terraformation.backend.eventlog.api.PlantingSeasonAllocatedSpeciesSubjectPayload
import com.terraformation.backend.eventlog.api.PlantingSiteSubjectPayload
import com.terraformation.backend.eventlog.api.PlotT0DensitySubjectPayload
import com.terraformation.backend.eventlog.api.PlotT0ObservationSubjectPayload
import com.terraformation.backend.eventlog.api.StratumPlotSelectionSettingsSubjectPayload
import com.terraformation.backend.eventlog.api.StratumT0DensitySubjectPayload
import com.terraformation.backend.eventlog.api.ViabilityTestSubjectPayload
import com.terraformation.backend.eventlog.api.WithdrawalSubjectPayload
import com.terraformation.backend.eventlog.model.EventLogEntry
import com.terraformation.backend.file.api.MediaKind
import com.terraformation.backend.i18n.Locales
import com.terraformation.backend.i18n.Messages
import com.terraformation.backend.i18n.use
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonAllocatedSpeciesCreatedEventV1
import com.terraformation.backend.seedbank.event.AccessionCreatedEvent
import com.terraformation.backend.seedbank.event.AccessionDeletedEvent
import com.terraformation.backend.seedbank.event.AccessionPhotoAddedEvent
import com.terraformation.backend.seedbank.event.AccessionPhotoDeletedEvent
import com.terraformation.backend.seedbank.event.AccessionPhotoReplacedEvent
import com.terraformation.backend.seedbank.event.AccessionQuantityUpdatedEvent
import com.terraformation.backend.seedbank.event.AccessionQuantityUpdatedEventValues
import com.terraformation.backend.seedbank.event.AccessionUpdatedEvent
import com.terraformation.backend.seedbank.event.AccessionUpdatedEventValues
import com.terraformation.backend.seedbank.event.AccessionUploadedEvent
import com.terraformation.backend.seedbank.event.ViabilityTestCreatedEvent
import com.terraformation.backend.seedbank.event.ViabilityTestDeletedEvent
import com.terraformation.backend.seedbank.event.ViabilityTestUpdatedEvent
import com.terraformation.backend.seedbank.event.ViabilityTestUpdatedEventValues
import com.terraformation.backend.seedbank.event.WithdrawalCreatedEvent
import com.terraformation.backend.seedbank.event.WithdrawalDeletedEvent
import com.terraformation.backend.seedbank.event.WithdrawalUpdatedEvent
import com.terraformation.backend.seedbank.event.WithdrawalUpdatedEventValues
import com.terraformation.backend.seedbank.model.SeedQuantityModel
import com.terraformation.backend.tracking.event.BiomassAdditionalSpeciesCreatedEvent
import com.terraformation.backend.tracking.event.BiomassAdditionalSpeciesDeletedEvent
import com.terraformation.backend.tracking.event.BiomassQuadratSpeciesCreatedEvent
import com.terraformation.backend.tracking.event.BiomassSpeciesDeletedEvent
import com.terraformation.backend.tracking.event.DefaultPlotPrecisionLevelChangedEvent
import com.terraformation.backend.tracking.event.DefaultPlotPrecisionLevelChangedEventValues
import com.terraformation.backend.tracking.event.ObservationMediaFileDeletedEvent
import com.terraformation.backend.tracking.event.ObservationMediaFileEditedEvent
import com.terraformation.backend.tracking.event.ObservationMediaFileEditedEventValues
import com.terraformation.backend.tracking.event.ObservationMediaFileUploadedEvent
import com.terraformation.backend.tracking.event.PlotT0DensityCreatedEvent
import com.terraformation.backend.tracking.event.PlotT0DensityUpdatedEvent
import com.terraformation.backend.tracking.event.PlotT0DensityUpdatedEventValues
import com.terraformation.backend.tracking.event.PlotT0ObservationUpdatedEvent
import com.terraformation.backend.tracking.event.PlotT0ObservationUpdatedEventValues
import com.terraformation.backend.tracking.event.RecordedTreeCreatedEvent
import com.terraformation.backend.tracking.event.RecordedTreeUpdatedEvent
import com.terraformation.backend.tracking.event.RecordedTreeUpdatedEventValues
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEvent
import com.terraformation.backend.tracking.event.StratumPlotSelectionSettingsChangedEventSource
import com.terraformation.backend.tracking.event.StratumT0DensityCreatedEvent
import com.terraformation.backend.tracking.event.StratumT0DensityUpdatedEvent
import com.terraformation.backend.tracking.event.StratumT0DensityUpdatedEventValues
import com.terraformation.backend.tracking.event.SurvivalRateIncludesTempPlotsChangedEvent
import com.terraformation.backend.tracking.event.SurvivalRateIncludesTempPlotsChangedEventValues
import com.terraformation.backend.tracking.model.StratumPlotCounts
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import tools.jackson.module.kotlin.jacksonObjectMapper

class EventLogPayloadTransformerTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser

  private val messages = Messages()
  private val simpleUserStore: SimpleUserStore by lazy { SimpleUserStore(dslContext, messages) }
  private val transformer: EventLogPayloadTransformer by lazy {
    EventLogPayloadTransformer(dslContext, messages, simpleUserStore)
  }

  private val fileId = FileId(1)
  private val deletedFileId = FileId(7)
  private val monitoringPlotId = MonitoringPlotId(2)
  private val observationId = ObservationId(3)
  private val organizationId = OrganizationId(4)
  private val plantingSeasonId = PlantingSeasonId(5)
  private val plantingSiteId = PlantingSiteId(6)
  private lateinit var deletedUserId: UserId
  private lateinit var knownUserId: UserId

  @BeforeEach
  fun setUp() {
    deletedUserId = insertUser(firstName = "X", lastName = "Y", deletedTime = Instant.EPOCH)
    knownUserId = insertUser(firstName = "Known", lastName = "User")

    insertOrganization()
    insertOrganizationUser(userId = user.userId)
    insertOrganizationUser(userId = knownUserId)
  }

  @Test
  fun `maps create, update, and delete events to payloads`() {
    val uploadEntry = eventLogEntry(knownUserId, uploadedEvent())
    val editEntry =
        eventLogEntry(
            deletedUserId,
            ObservationMediaFileEditedEvent(
                changedFrom = ObservationMediaFileEditedEventValues(caption = "before"),
                changedTo = ObservationMediaFileEditedEventValues(caption = "after"),
                fileId = fileId,
                monitoringPlotId = monitoringPlotId,
                observationId = observationId,
                organizationId = organizationId,
                plantingSiteId = plantingSiteId,
            ),
        )
    val uploadDeletedEntry = eventLogEntry(knownUserId, uploadedEvent(deletedFileId))
    val deleteEntry =
        eventLogEntry(
            deletedUserId,
            ObservationMediaFileDeletedEvent(
                fileId = deletedFileId,
                monitoringPlotId = monitoringPlotId,
                observationId = observationId,
                organizationId = organizationId,
                plantingSiteId = plantingSiteId,
            ),
        )

    fun subject(subjectFileId: FileId, deleted: Boolean?) =
        ObservationPlotMediaSubjectPayload(
            deleted = deleted,
            fileId = subjectFileId,
            fullText = "Photo $subjectFileId",
            isOriginal = true,
            mediaKind = MediaKind.Photo,
            monitoringPlotId = monitoringPlotId,
            observationId = observationId,
            plantingSiteId = plantingSiteId,
            shortText = "Photo",
        )

    val expected =
        listOf(
            EventLogEntryPayload(
                action = CreatedActionPayload(),
                subject = subject(fileId, null),
                eventId = uploadEntry.id,
                timestamp = uploadEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "caption",
                        fieldName = "caption",
                        changedFrom = listOf("before"),
                        changedTo = listOf("after"),
                    ),
                subject = subject(fileId, null),
                eventId = editEntry.id,
                timestamp = editEntry.createdTime,
                userId = deletedUserId,
                userName = "Former User",
            ),
            EventLogEntryPayload(
                action = CreatedActionPayload(),
                subject = subject(deletedFileId, true),
                eventId = uploadDeletedEntry.id,
                timestamp = uploadDeletedEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action = DeletedActionPayload(),
                subject = subject(deletedFileId, true),
                eventId = deleteEntry.id,
                timestamp = deleteEntry.createdTime,
                userId = deletedUserId,
                userName = "Former User",
            ),
        )

    val actual =
        transformer.eventsToPayloads(
            listOf(uploadEntry, editEntry, uploadDeletedEntry, deleteEntry)
        )

    assertEquals(expected, actual)
  }

  @Test
  fun `localizes field names and special usernames`() {
    val uploadEntry = eventLogEntry(knownUserId, uploadedEvent())
    val editEntry =
        eventLogEntry(
            deletedUserId,
            ObservationMediaFileEditedEvent(
                changedFrom = ObservationMediaFileEditedEventValues(caption = "a"),
                changedTo = ObservationMediaFileEditedEventValues(caption = "b"),
                fileId = fileId,
                monitoringPlotId = monitoringPlotId,
                observationId = observationId,
                organizationId = organizationId,
                plantingSiteId = plantingSiteId,
            ),
        )

    val payloads =
        Locales.SPANISH.use { transformer.eventsToPayloads(listOf(uploadEntry, editEntry)) }

    assertEquals(2, payloads.size, "Number of payloads")
    assertEquals(
        "leyenda",
        (payloads[1].action as FieldUpdatedActionPayload).fieldName,
        "Field name",
    )
    assertEquals("Usuario anterior", payloads[1].userName, "Username of deleted user")
  }

  @Test
  fun `keeps calculated values with their field change and localizes both labels`() {
    val subject =
        ObservationPlotSubjectPayload(
            "Observation plot 1",
            monitoringPlotId,
            observationId,
            plantingSiteId,
            "Observation plot",
        )
    val field =
        FieldsUpdatedPersistentEvent.UpdatedField(
            fieldName = "notes",
            changedFrom = listOf("before"),
            changedTo = listOf("after"),
            calculatedValues =
                listOf(FieldsUpdatedPersistentEvent.CalculatedValue("conditions", listOf("4"))),
        )

    val action = Locales.SPANISH.use { transformer.toFieldUpdatedAction(subject, field) }
    assertEquals(
        FieldUpdatedActionPayload(
            fieldKey = "notes",
            fieldName = "notas de campo",
            changedFrom = listOf("before"),
            changedTo = listOf("after"),
            calculatedValues =
                listOf(
                    CalculatedValuePayload("conditions", "condiciones de la parcela", listOf("4"))
                ),
        ),
        action,
    )
  }

  @Test
  fun `FieldsCreatedPersistentEvent includes initial field values in CreatedActionPayload`() {
    val speciesId = insertSpecies(scientificName = "Quercus robur")

    val entry =
        eventLogEntry(
            knownUserId,
            PlantingSeasonAllocatedSpeciesCreatedEventV1(
                organizationId = inserted.organizationId,
                plantingSeasonId = plantingSeasonId,
                plantingSiteId = plantingSiteId,
                quantity = 42,
                speciesId = speciesId,
            ),
        )

    val expected =
        listOf(
            EventLogEntryPayload(
                action =
                    CreatedActionPayload(listOf(CreatedFieldPayload("quantity", listOf("42")))),
                subject =
                    PlantingSeasonAllocatedSpeciesSubjectPayload(
                        fullText = "Allocated species Quercus robur",
                        plantingSeasonId = plantingSeasonId,
                        plantingSiteId = plantingSiteId,
                        scientificName = "Quercus robur",
                        shortText = "Allocated species",
                        speciesId = speciesId,
                    ),
                eventId = entry.id,
                timestamp = entry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            )
        )

    assertEquals(expected, transformer.eventsToPayloads(listOf(entry)))
  }

  @Test
  fun `maps Accession created and updated events to payloads`() {
    val accessionId = AccessionId(10)
    val facilityId = FacilityId(11)

    val createEntry =
        eventLogEntry(
            knownUserId,
            AccessionCreatedEvent(
                accessionNumber = "XYZ-1",
                dataSource = DataSource.Web,
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )
    val updateEntry =
        eventLogEntry(
            knownUserId,
            AccessionUpdatedEvent(
                changedFrom =
                    AccessionUpdatedEventValues(
                        collectionSiteName = "old",
                        subsetWeightQuantity =
                            SeedQuantityModel(BigDecimal.ONE, SeedQuantityUnits.Grams),
                    ),
                changedTo =
                    AccessionUpdatedEventValues(
                        collectionSiteName = "new",
                        subsetWeightQuantity =
                            SeedQuantityModel(BigDecimal("1234.5"), SeedQuantityUnits.Grams),
                    ),
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )

    val subject =
        AccessionSubjectPayload(
            accessionId = accessionId,
            deleted = null,
            facilityId = facilityId,
            fullText = "Accession XYZ-1",
            shortText = "Accession",
        )

    val expected =
        listOf(
            EventLogEntryPayload(
                action = CreatedActionPayload(),
                subject = subject,
                eventId = createEntry.id,
                timestamp = createEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "collectionSiteName",
                        fieldName = "collection site name",
                        changedFrom = listOf("old"),
                        changedTo = listOf("new"),
                    ),
                subject = subject,
                eventId = updateEntry.id,
                timestamp = updateEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "subsetWeightQuantity",
                        fieldName = "subset weight",
                        changedFrom = listOf("1 gram"),
                        changedTo = listOf("1,234.5 grams"),
                    ),
                subject = subject,
                eventId = updateEntry.id,
                timestamp = updateEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
        )

    val actual =
        Locales.ENGLISH.use { transformer.eventsToPayloads(listOf(createEntry, updateEntry)) }

    assertEquals(expected, actual)
  }

  @Test
  fun `renders and localizes AccessionQuantityUpdatedEvent`() {
    val accessionId = AccessionId(10)
    val facilityId = FacilityId(11)

    val entry =
        eventLogEntry(
            knownUserId,
            AccessionQuantityUpdatedEvent(
                changedFrom =
                    AccessionQuantityUpdatedEventValues(
                        quantity = SeedQuantityModel(BigDecimal(10), SeedQuantityUnits.Seeds)
                    ),
                changedTo =
                    AccessionQuantityUpdatedEventValues(
                        quantity = SeedQuantityModel(BigDecimal.ONE, SeedQuantityUnits.Seeds)
                    ),
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )

    assertEquals(
        listOf(
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "quantity",
                        fieldName = "quantity",
                        changedFrom = listOf("10 seeds"),
                        changedTo = listOf("1 seed"),
                    ),
                subject =
                    AccessionSubjectPayload(
                        accessionId = accessionId,
                        deleted = null,
                        facilityId = facilityId,
                        fullText = "Accession 10",
                        shortText = "Accession",
                    ),
                eventId = entry.id,
                timestamp = entry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            )
        ),
        Locales.ENGLISH.use { transformer.eventsToPayloads(listOf(entry)) },
        "English",
    )

    assertEquals(
        FieldUpdatedActionPayload(
            fieldKey = "quantity",
            fieldName = "cantidad",
            changedFrom = listOf("10 semillas"),
            changedTo = listOf("1 semilla"),
        ),
        Locales.SPANISH.use { transformer.eventsToPayloads(listOf(entry)) }.single().action,
        "Spanish",
    )
  }

  @Test
  fun `maps Accession uploaded and deleted events and marks subject deleted`() {
    val accessionId = AccessionId(10)
    val facilityId = FacilityId(11)

    val uploadEntry =
        eventLogEntry(
            knownUserId,
            AccessionUploadedEvent(
                accessionNumber = "XYZ-2",
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )
    val deleteEntry =
        eventLogEntry(
            knownUserId,
            AccessionDeletedEvent(
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )

    val subject =
        AccessionSubjectPayload(
            accessionId = accessionId,
            deleted = true,
            facilityId = facilityId,
            fullText = "Accession XYZ-2",
            shortText = "Accession",
        )

    val expected =
        listOf(
            EventLogEntryPayload(
                action = CreatedActionPayload(),
                subject = subject,
                eventId = uploadEntry.id,
                timestamp = uploadEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action = DeletedActionPayload(),
                subject = subject,
                eventId = deleteEntry.id,
                timestamp = deleteEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
        )

    assertEquals(expected, transformer.eventsToPayloads(listOf(uploadEntry, deleteEntry)))
  }

  @Test
  fun `maps Withdrawal events to payloads`() {
    val accessionId = AccessionId(10)
    val facilityId = FacilityId(11)
    val withdrawalId = WithdrawalId(20)

    val createEntry =
        eventLogEntry(
            knownUserId,
            WithdrawalCreatedEvent(
                purpose = WithdrawalPurpose.ViabilityTesting,
                customPurpose = "Sále",
                date = LocalDate.of(2021, 1, 1),
                withdrawnQuantity = SeedQuantityModel(BigDecimal(300), SeedQuantityUnits.Seeds),
                notes = "initial notes",
                staffResponsible = "Some Person",
                destination = "Lab",
                estimatedCount = 13,
                estimatedWeight = SeedQuantityModel(BigDecimal(2), SeedQuantityUnits.Grams),
                viabilityTestId = ViabilityTestId(30),
                withdrawnByUserId = knownUserId,
                withdrawalId = withdrawalId,
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )
    val updateEntry =
        eventLogEntry(
            knownUserId,
            WithdrawalUpdatedEvent(
                changedFrom =
                    WithdrawalUpdatedEventValues(
                        notes = "a",
                        withdrawnQuantity =
                            SeedQuantityModel(BigDecimal(300), SeedQuantityUnits.Seeds),
                    ),
                changedTo =
                    WithdrawalUpdatedEventValues(
                        customPurpose = "Sále",
                        notes = "b",
                        withdrawnQuantity =
                            SeedQuantityModel(BigDecimal(250), SeedQuantityUnits.Seeds),
                    ),
                withdrawalId = withdrawalId,
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )
    val deleteEntry =
        eventLogEntry(
            knownUserId,
            WithdrawalDeletedEvent(
                withdrawalId = withdrawalId,
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )

    val subject =
        WithdrawalSubjectPayload(
            accessionId = accessionId,
            deleted = true,
            facilityId = facilityId,
            fullText = "Withdrawal 20",
            shortText = "Withdrawal",
            withdrawalId = withdrawalId,
        )

    val expected =
        listOf(
            EventLogEntryPayload(
                action =
                    CreatedActionPayload(
                        listOf(
                            CreatedFieldPayload("customPurpose", listOf("Sále")),
                            CreatedFieldPayload("date", listOf("2021-01-01")),
                            CreatedFieldPayload("destination", listOf("Lab")),
                            CreatedFieldPayload("estimatedCount", listOf("13 seeds")),
                            CreatedFieldPayload("estimatedWeight", listOf("2 grams")),
                            CreatedFieldPayload("notes", listOf("initial notes")),
                            CreatedFieldPayload("purpose", listOf("Viability Testing")),
                            CreatedFieldPayload("staffResponsible", listOf("Some Person")),
                            CreatedFieldPayload("viabilityTestId", listOf("30")),
                            CreatedFieldPayload("withdrawnByUserId", listOf("$knownUserId")),
                            CreatedFieldPayload("withdrawnQuantity", listOf("300 seeds")),
                        )
                    ),
                subject = subject,
                eventId = createEntry.id,
                timestamp = createEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "customPurpose",
                        fieldName = "custom purpose",
                        changedFrom = null,
                        changedTo = listOf("Sále"),
                    ),
                subject = subject,
                eventId = updateEntry.id,
                timestamp = updateEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "notes",
                        fieldName = "notes",
                        changedFrom = listOf("a"),
                        changedTo = listOf("b"),
                    ),
                subject = subject,
                eventId = updateEntry.id,
                timestamp = updateEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "withdrawnQuantity",
                        fieldName = "withdrawn quantity",
                        changedFrom = listOf("300 seeds"),
                        changedTo = listOf("250 seeds"),
                    ),
                subject = subject,
                eventId = updateEntry.id,
                timestamp = updateEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action = DeletedActionPayload(),
                subject = subject,
                eventId = deleteEntry.id,
                timestamp = deleteEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
        )

    assertEquals(
        expected,
        transformer.eventsToPayloads(listOf(createEntry, updateEntry, deleteEntry)),
    )
  }

  @Test
  fun `maps ViabilityTest events to payloads`() {
    val accessionId = AccessionId(10)
    val facilityId = FacilityId(11)
    val viabilityTestId = ViabilityTestId(30)

    val createEntry =
        eventLogEntry(
            knownUserId,
            ViabilityTestCreatedEvent(
                testType = ViabilityTestType.Lab,
                seedsTested = 1,
                substrate = ViabilityTestSubstrate.Agar,
                substrateNotes = "Very sticky",
                treatment = SeedTreatment.Soak,
                startDate = LocalDate.of(2021, 1, 1),
                notes = "initial notes",
                staffResponsible = "Some Person",
                viabilityTestId = viabilityTestId,
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )
    val updateEntry =
        eventLogEntry(
            knownUserId,
            ViabilityTestUpdatedEvent(
                changedFrom =
                    ViabilityTestUpdatedEventValues(
                        seedsTested = 1,
                        substrateNotes = "Very sticky",
                    ),
                changedTo =
                    ViabilityTestUpdatedEventValues(
                        seedsTested = 2,
                        substrateNotes = "Still sticky",
                    ),
                viabilityTestId = viabilityTestId,
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )
    val deleteEntry =
        eventLogEntry(
            knownUserId,
            ViabilityTestDeletedEvent(
                viabilityTestId = viabilityTestId,
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )

    val subject =
        ViabilityTestSubjectPayload(
            accessionId = accessionId,
            deleted = true,
            facilityId = facilityId,
            fullText = "Viability test 30",
            shortText = "Viability test",
            viabilityTestId = viabilityTestId,
        )

    val expected =
        listOf(
            EventLogEntryPayload(
                action =
                    CreatedActionPayload(
                        listOf(
                            CreatedFieldPayload("notes", listOf("initial notes")),
                            CreatedFieldPayload("seedsTested", listOf("1")),
                            CreatedFieldPayload("staffResponsible", listOf("Some Person")),
                            CreatedFieldPayload("startDate", listOf("2021-01-01")),
                            CreatedFieldPayload("substrate", listOf("Agar")),
                            CreatedFieldPayload("substrateNotes", listOf("Very sticky")),
                            CreatedFieldPayload("testType", listOf("Lab")),
                            CreatedFieldPayload("treatment", listOf("Soak")),
                        )
                    ),
                subject = subject,
                eventId = createEntry.id,
                timestamp = createEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "seedsTested",
                        fieldName = "seeds tested",
                        changedFrom = listOf("1"),
                        changedTo = listOf("2"),
                    ),
                subject = subject,
                eventId = updateEntry.id,
                timestamp = updateEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "substrateNotes",
                        fieldName = "substrate notes",
                        changedFrom = listOf("Very sticky"),
                        changedTo = listOf("Still sticky"),
                    ),
                subject = subject,
                eventId = updateEntry.id,
                timestamp = updateEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action = DeletedActionPayload(),
                subject = subject,
                eventId = deleteEntry.id,
                timestamp = deleteEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
        )

    assertEquals(
        expected,
        transformer.eventsToPayloads(listOf(createEntry, updateEntry, deleteEntry)),
    )
  }

  @Test
  fun `maps AccessionPhoto events to payloads`() {
    val accessionId = AccessionId(10)
    val facilityId = FacilityId(11)
    val photoFileId = FileId(60)
    val newFileId = FileId(50)
    val replacedFileId = FileId(49)

    val addEntry =
        eventLogEntry(
            knownUserId,
            AccessionPhotoAddedEvent(
                filename = "new.jpg",
                contentType = "image/jpeg",
                fileId = photoFileId,
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )
    val deleteEntry =
        eventLogEntry(
            knownUserId,
            AccessionPhotoDeletedEvent(
                filename = "new.jpg",
                fileId = photoFileId,
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )
    val replacedEntry =
        eventLogEntry(
            knownUserId,
            AccessionPhotoReplacedEvent(
                filename = "pic.jpg",
                replacedFileId = replacedFileId,
                fileId = newFileId,
                accessionId = accessionId,
                facilityId = facilityId,
                organizationId = organizationId,
            ),
        )

    fun subject(subjectFileId: FileId, filename: String, deleted: Boolean?) =
        AccessionPhotoSubjectPayload(
            accessionId = accessionId,
            deleted = deleted,
            facilityId = facilityId,
            fileId = subjectFileId,
            fullText = "Photo $filename",
            shortText = "Photo",
        )

    val expected =
        listOf(
            EventLogEntryPayload(
                action = CreatedActionPayload(),
                subject = subject(photoFileId, "new.jpg", true),
                eventId = addEntry.id,
                timestamp = addEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action = DeletedActionPayload(),
                subject = subject(photoFileId, "new.jpg", true),
                eventId = deleteEntry.id,
                timestamp = deleteEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "photo",
                        fieldName = "photo",
                        changedFrom = listOf(replacedFileId.toString()),
                        changedTo = listOf(newFileId.toString()),
                    ),
                subject = subject(newFileId, "pic.jpg", null),
                eventId = replacedEntry.id,
                timestamp = replacedEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
        )

    assertEquals(
        expected,
        transformer.eventsToPayloads(listOf(addEntry, deleteEntry, replacedEntry)),
    )
  }

  @Test
  fun `maps biomass deletion events to payloads`() {
    val payload =
        transformer
            .eventsToPayloads(
                listOf(
                    eventLogEntry(
                        knownUserId,
                        BiomassSpeciesDeletedEvent(
                            biomassSpeciesId = BiomassSpeciesId(1),
                            monitoringPlotId = monitoringPlotId,
                            observationId = observationId,
                            organizationId = organizationId,
                            plantingSiteId = plantingSiteId,
                            scientificName = "Scientific name",
                            speciesId = null,
                            speciesName = "Species name",
                        ),
                    ),
                )
            )
            .single()

    assertEquals(DeletedActionPayload(), payload.action)
    assertEquals(true, payload.subject.deleted)
    val subject = payload.subject as BiomassSpeciesSubjectPayload
    assertNull(subject.speciesId)
    assertEquals("Scientific name", subject.scientificName)
  }

  @Test
  fun `maps additional species events to payloads`() {
    val knownBiomassSpeciesId = BiomassSpeciesId(10)
    val otherBiomassSpeciesId = BiomassSpeciesId(12)
    val speciesId = SpeciesId(11)
    val knownCreatedEvent =
        BiomassAdditionalSpeciesCreatedEvent(
            biomassSpeciesId = knownBiomassSpeciesId,
            monitoringPlotId = monitoringPlotId,
            observationId = observationId,
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            speciesId = speciesId,
            speciesName = "Species name",
        )
    val payloads =
        transformer.eventsToPayloads(
            listOf(
                eventLogEntry(knownUserId, knownCreatedEvent),
                eventLogEntry(
                    knownUserId,
                    BiomassAdditionalSpeciesCreatedEvent(
                        biomassSpeciesId = otherBiomassSpeciesId,
                        monitoringPlotId = monitoringPlotId,
                        observationId = observationId,
                        organizationId = organizationId,
                        plantingSiteId = plantingSiteId,
                        speciesId = null,
                        speciesName = "Other name",
                    ),
                ),
                eventLogEntry(
                    knownUserId,
                    BiomassAdditionalSpeciesDeletedEvent(
                        biomassSpeciesId = knownBiomassSpeciesId,
                        monitoringPlotId = monitoringPlotId,
                        observationId = observationId,
                        organizationId = organizationId,
                        plantingSiteId = plantingSiteId,
                        speciesId = speciesId,
                        speciesName = "Species name",
                    ),
                ),
            )
        )

    val deletedKnownSubject =
        BiomassAdditionalSpeciesSubjectPayload(
            deleted = true,
            fullText = "Additional species Species name",
            monitoringPlotId = monitoringPlotId,
            observationId = observationId,
            plantingSiteId = plantingSiteId,
            scientificName = null,
            shortText = "Additional species",
            speciesId = speciesId,
        )
    assertEquals(
        listOf(
            CreatedActionPayload(emptyList()) to deletedKnownSubject,
            CreatedActionPayload(emptyList()) to
                BiomassAdditionalSpeciesSubjectPayload(
                    deleted = null,
                    fullText = "Additional species Other name",
                    monitoringPlotId = monitoringPlotId,
                    observationId = observationId,
                    plantingSiteId = plantingSiteId,
                    scientificName = "Other name",
                    shortText = "Additional species",
                    speciesId = null,
                ),
            DeletedActionPayload() to deletedKnownSubject,
        ),
        payloads.map { it.action to it.subject },
    )
  }

  @Test
  fun `maps quadrat species events to payloads`() {
    val biomassSpeciesId = BiomassSpeciesId(10)
    val speciesId = SpeciesId(11)
    val payload =
        transformer
            .eventsToPayloads(
                listOf(
                    eventLogEntry(
                        knownUserId,
                        BiomassQuadratSpeciesCreatedEvent(
                            abundance = 4,
                            biomassSpeciesId = biomassSpeciesId,
                            monitoringPlotId = monitoringPlotId,
                            observationId = observationId,
                            organizationId = organizationId,
                            plantingSiteId = plantingSiteId,
                            position = ObservationPlotPosition.SouthwestCorner,
                            speciesId = speciesId,
                            speciesName = "Species name",
                        ),
                    ),
                )
            )
            .single()

    assertEquals(
        CreatedActionPayload(listOf(CreatedFieldPayload("abundance", listOf("4")))),
        payload.action,
        "Action",
    )
    val subject = payload.subject as BiomassQuadratSpeciesSubjectPayload
    assertEquals(speciesId, subject.speciesId, "Species ID")
  }

  @Test
  fun `lists recorded tree species changes as species name updates`() {
    val biomassSpeciesId = BiomassSpeciesId(10)
    val recordedTreeId = RecordedTreeId(12)
    val createdEvent =
        RecordedTreeCreatedEvent(
            biomassSpeciesId = biomassSpeciesId,
            isDead = false,
            monitoringPlotId = monitoringPlotId,
            observationId = observationId,
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            recordedTreeId = recordedTreeId,
            stemNumber = 1,
            treeGrowthForm = TreeGrowthForm.Tree,
            treeNumber = 1,
        )
    val updatedEvent =
        RecordedTreeUpdatedEvent(
            changedFrom = RecordedTreeUpdatedEventValues(speciesName = "Old name"),
            changedTo = RecordedTreeUpdatedEventValues(speciesName = "New name"),
            monitoringPlotId = monitoringPlotId,
            observationId = observationId,
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            recordedTreeId = recordedTreeId,
        )
    val payloads =
        transformer.eventsToPayloads(
            listOf(
                eventLogEntry(knownUserId, createdEvent),
                eventLogEntry(knownUserId, updatedEvent),
            )
        )

    assertEquals(
        FieldUpdatedActionPayload(
            fieldKey = "speciesName",
            fieldName = "species name",
            changedFrom = listOf("Old name"),
            changedTo = listOf("New name"),
        ),
        payloads.last().action,
        "Action",
    )
  }

  @Test
  fun `maps PlantingSite survival rate setting event to payload`() {
    val event =
        SurvivalRateIncludesTempPlotsChangedEvent(
            changedFrom =
                SurvivalRateIncludesTempPlotsChangedEventValues(
                    survivalRateIncludesTempPlots = false
                ),
            changedTo =
                SurvivalRateIncludesTempPlotsChangedEventValues(
                    survivalRateIncludesTempPlots = true
                ),
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            plantingSiteName = "Example site",
        )

    val entry = eventLogEntry(knownUserId, event)
    val expected =
        EventLogEntryPayload(
            action =
                FieldUpdatedActionPayload(
                    fieldKey = "survivalRateIncludesTempPlots",
                    fieldName = "include temporary plots in survival rates",
                    changedFrom = listOf("false"),
                    changedTo = listOf("true"),
                ),
            subject =
                PlantingSiteSubjectPayload(
                    fullText = "Planting site Example site",
                    plantingSiteId = plantingSiteId,
                    shortText = "Planting site",
                ),
            eventId = entry.id,
            timestamp = entry.createdTime,
            userId = knownUserId,
            userName = "Known User",
        )

    assertEquals(expected, transformer.eventsToPayloads(listOf(entry)).single())
  }

  @Test
  fun `maps site-wide default precision change to a planting site field update`() {
    val operationId = OperationId(123)
    val event =
        DefaultPlotPrecisionLevelChangedEvent(
            changedFrom = DefaultPlotPrecisionLevelChangedEventValues(PlotPrecisionLevel.Medium),
            changedTo = DefaultPlotPrecisionLevelChangedEventValues(PlotPrecisionLevel.High),
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            plantingSiteName = "Example site",
            operationId = operationId,
        )

    val payload = transformer.eventsToPayloads(listOf(eventLogEntry(knownUserId, event))).single()
    assertEquals(operationId, payload.operationId, "Operation ID")
    val objectMapper = jacksonObjectMapper()
    val json = objectMapper.readTree(objectMapper.writeValueAsString(payload))
    assertEquals("123", json["operationId"].toString(), "Numeric operation ID in the API payload")
    assertEquals(
        PlantingSiteSubjectPayload(
            fullText = "Planting site Example site",
            plantingSiteId = plantingSiteId,
            shortText = "Planting site",
        ),
        payload.subject,
        "Subject",
    )
    assertEquals(
        FieldUpdatedActionPayload(
            fieldKey = "defaultPlotPrecisionLevel",
            fieldName = "site-wide default precision level",
            changedFrom = listOf("Medium"),
            changedTo = listOf("High"),
        ),
        payload.action,
        "Action",
    )
  }

  @Test
  fun `maps PlotT0Observation event to payload`() {
    val event =
        PlotT0ObservationUpdatedEvent(
            changedFrom =
                PlotT0ObservationUpdatedEventValues(
                    observationId = observationId,
                    observationStartDate = LocalDate.of(2024, 1, 1),
                ),
            changedTo = PlotT0ObservationUpdatedEventValues(),
            monitoringPlotId = monitoringPlotId,
            observationId = null,
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            plotNumber = 7,
        )

    val entry = eventLogEntry(knownUserId, event)
    val expected =
        EventLogEntryPayload(
            action =
                FieldUpdatedActionPayload(
                    fieldKey = "observationStartDate",
                    fieldName = "observation",
                    changedFrom = listOf("2024-01-01"),
                    changedTo = null,
                ),
            subject =
                PlotT0ObservationSubjectPayload(
                    fullText = "Plot 7 T0 observation",
                    monitoringPlotId = monitoringPlotId,
                    plantingSiteId = plantingSiteId,
                    plotNumber = 7,
                    shortText = "T0 observation",
                ),
            eventId = entry.id,
            timestamp = entry.createdTime,
            userId = knownUserId,
            userName = "Known User",
        )

    assertEquals(expected, transformer.eventsToPayloads(listOf(entry)).single())
  }

  @Test
  fun `maps same-date T0 observation changes with observation ID`() {
    val startDate = LocalDate.of(2024, 1, 1)
    val event =
        PlotT0ObservationUpdatedEvent(
            changedFrom =
                PlotT0ObservationUpdatedEventValues(
                    observationId = observationId,
                    observationStartDate = startDate,
                ),
            changedTo =
                PlotT0ObservationUpdatedEventValues(
                    observationId = ObservationId(4),
                    observationStartDate = startDate,
                ),
            monitoringPlotId = monitoringPlotId,
            observationId = ObservationId(4),
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            plotNumber = 7,
        )

    val entry = eventLogEntry(knownUserId, event)
    val subject =
        PlotT0ObservationSubjectPayload(
            fullText = "Plot 7 T0 observation",
            monitoringPlotId = monitoringPlotId,
            plantingSiteId = plantingSiteId,
            plotNumber = 7,
            shortText = "T0 observation",
        )
    val expected =
        listOf(
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "observationStartDate",
                        fieldName = "observation",
                        changedFrom = listOf("2024-01-01"),
                        changedTo = listOf("2024-01-01"),
                    ),
                subject = subject,
                eventId = entry.id,
                timestamp = entry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "observationId",
                        fieldName = "observation ID",
                        changedFrom = listOf("3"),
                        changedTo = listOf("4"),
                    ),
                subject = subject,
                eventId = entry.id,
                timestamp = entry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
        )

    assertEquals(expected, transformer.eventsToPayloads(listOf(entry)))
  }

  @Test
  fun `maps PlotT0Density events to payloads`() {
    val scientificName = "Quercus alba"
    val speciesId = insertSpecies(scientificName = scientificName)
    val createdEvent =
        PlotT0DensityCreatedEvent(
            density = BigDecimal("12.5"),
            monitoringPlotId = monitoringPlotId,
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            plotNumber = 7,
            speciesId = speciesId,
        )
    val updatedEvent =
        PlotT0DensityUpdatedEvent(
            changedFrom = PlotT0DensityUpdatedEventValues(density = BigDecimal("12.5")),
            changedTo = PlotT0DensityUpdatedEventValues(),
            monitoringPlotId = monitoringPlotId,
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            plotNumber = 7,
            speciesId = speciesId,
        )

    val createdEntry = eventLogEntry(knownUserId, createdEvent)
    val updatedEntry = eventLogEntry(knownUserId, updatedEvent)
    val payloads = transformer.eventsToPayloads(listOf(createdEntry, updatedEntry))
    val subject =
        PlotT0DensitySubjectPayload(
            fullText = "Plot 7 T0 density for $scientificName",
            monitoringPlotId = monitoringPlotId,
            plantingSiteId = plantingSiteId,
            plotNumber = 7,
            scientificName = scientificName,
            shortText = "T0 density",
            speciesId = speciesId,
        )
    val expected =
        listOf(
            EventLogEntryPayload(
                action =
                    CreatedActionPayload(listOf(CreatedFieldPayload("density", listOf("12.5")))),
                subject = subject,
                eventId = createdEntry.id,
                timestamp = createdEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "density",
                        fieldName = "density",
                        changedFrom = listOf("12.5"),
                        changedTo = null,
                    ),
                subject = subject,
                eventId = updatedEntry.id,
                timestamp = updatedEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
        )

    assertEquals(expected, payloads)

    val frenchEntry = eventLogEntry(knownUserId, createdEvent)
    val frenchPayloads = Locales.FRENCH.use { transformer.eventsToPayloads(listOf(frenchEntry)) }
    val frenchSubject =
        PlotT0DensitySubjectPayload(
            fullText = "Densité T0 de la parcelle 7 pour $scientificName",
            monitoringPlotId = monitoringPlotId,
            plantingSiteId = plantingSiteId,
            plotNumber = 7,
            scientificName = scientificName,
            shortText = "Densité T0",
            speciesId = speciesId,
        )
    assertEquals(
        EventLogEntryPayload(
            action = CreatedActionPayload(listOf(CreatedFieldPayload("density", listOf("12,5")))),
            subject = frenchSubject,
            eventId = frenchEntry.id,
            timestamp = frenchEntry.createdTime,
            userId = knownUserId,
            userName = "Known User",
        ),
        frenchPayloads.single(),
    )

    val highPrecisionEvent =
        PlotT0DensityCreatedEvent(
            density = BigDecimal("1.0001"),
            monitoringPlotId = monitoringPlotId,
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            plotNumber = 7,
            speciesId = speciesId,
        )
    val highPrecisionEntry = eventLogEntry(knownUserId, highPrecisionEvent)
    assertEquals(
        EventLogEntryPayload(
            action = CreatedActionPayload(listOf(CreatedFieldPayload("density", listOf("1.0001")))),
            subject = subject,
            eventId = highPrecisionEntry.id,
            timestamp = highPrecisionEntry.createdTime,
            userId = knownUserId,
            userName = "Known User",
        ),
        transformer.eventsToPayloads(listOf(highPrecisionEntry)).single(),
    )
  }

  @Test
  fun `maps StratumT0Density events to payloads`() {
    val scientificName = "Quercus alba"
    val speciesId = insertSpecies(scientificName = scientificName)
    val stratumName = "Stratum 2"
    val stratumId = StratumId(7)
    val createdEvent =
        StratumT0DensityCreatedEvent(
            density = BigDecimal("12.500"),
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            speciesId = speciesId,
            stratumId = stratumId,
            stratumName = stratumName,
        )
    val updatedEvent =
        StratumT0DensityUpdatedEvent(
            changedFrom = StratumT0DensityUpdatedEventValues(density = BigDecimal("12.500")),
            changedTo = StratumT0DensityUpdatedEventValues(),
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            speciesId = speciesId,
            stratumId = stratumId,
            stratumName = stratumName,
        )

    val createdEntry = eventLogEntry(knownUserId, createdEvent)
    val updatedEntry = eventLogEntry(knownUserId, updatedEvent)
    val payloads = transformer.eventsToPayloads(listOf(createdEntry, updatedEntry))
    val subject =
        StratumT0DensitySubjectPayload(
            fullText = "Stratum $stratumName temporary plot T0 density for $scientificName",
            plantingSiteId = plantingSiteId,
            scientificName = scientificName,
            shortText = "T0 density",
            speciesId = speciesId,
            stratumId = stratumId,
            stratumName = stratumName,
        )
    val expected =
        listOf(
            EventLogEntryPayload(
                action =
                    CreatedActionPayload(listOf(CreatedFieldPayload("density", listOf("12.5")))),
                subject = subject,
                eventId = createdEntry.id,
                timestamp = createdEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "density",
                        fieldName = "density",
                        changedFrom = listOf("12.5"),
                        changedTo = null,
                    ),
                subject = subject,
                eventId = updatedEntry.id,
                timestamp = updatedEntry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            ),
        )

    assertEquals(expected, payloads)
  }

  @ParameterizedTest
  @CsvSource(
      "Monitoring,8,3,en,Monitoring",
      "BiomassMeasurements,8,3,en,Biomass Measurements",
      "BaselineSurvey,0,11,en,Baseline Survey",
      "Monitoring,8,3,es,Seguimiento",
      "BiomassMeasurements,8,3,es,Mediciones de biomasa",
      "BaselineSurvey,0,11,es,Encuesta de Línea Base",
  )
  fun `maps plot selection history with localized observation types and calculated plot counts`(
      observationType: ObservationType,
      numPermanentPlots: Int,
      numTemporaryPlots: Int,
      locale: String,
      observationTypeName: String,
  ) {
    val counts =
        StratumPlotCounts(
            mode = PlotSelectionMode.PrecisionLevel,
            plotPrecisionLevel = PlotPrecisionLevel.Medium,
            errorMargin = BigDecimal(21),
            numPermanentPlots = numPermanentPlots,
            numTemporaryPlots = numTemporaryPlots,
        )
    fun historyEvent(previous: StratumPlotCounts?) =
        StratumPlotSelectionSettingsChangedEvent.of(
            organizationId = organizationId,
            plantingSiteId = plantingSiteId,
            stratumId = StratumId(7),
            stratumName = "S1",
            source = StratumPlotSelectionSettingsChangedEventSource.AcceptedRecommendation,
            observationType = observationType,
            counts = counts,
            previous = previous,
            observationId = observationId,
            measuredVariability = BigDecimal("32.5"),
        )
    val previous =
        counts.copy(
            plotPrecisionLevel = PlotPrecisionLevel.Low,
            numPermanentPlots = 1,
            numTemporaryPlots = 1,
        )
    val event = historyEvent(previous)
    val entry = eventLogEntry(knownUserId, event)

    val payloads = Locale.forLanguageTag(locale).use { transformer.eventsToPayloads(listOf(entry)) }

    assertEquals(
        listOf(
            EventLogEntryPayload(
                action =
                    FieldUpdatedActionPayload(
                        fieldKey = "plotPrecisionLevel",
                        fieldName = if (locale == "es") "nivel de precisión" else "precision level",
                        changedFrom = listOf(if (locale == "es") "Baja" else "Low"),
                        changedTo = listOf(if (locale == "es") "Media" else "Medium"),
                        calculatedValues =
                            listOf(
                                CalculatedValuePayload(
                                    "numPermanentPlots",
                                    if (locale == "es") {
                                      "parcelas permanentes"
                                    } else {
                                      "permanent plots"
                                    },
                                    listOf(numPermanentPlots.toString()),
                                ),
                                CalculatedValuePayload(
                                    "numTemporaryPlots",
                                    if (locale == "es") {
                                      "parcelas temporales"
                                    } else {
                                      "temporary plots"
                                    },
                                    listOf(numTemporaryPlots.toString()),
                                ),
                            ),
                    ),
                subject =
                    StratumPlotSelectionSettingsSubjectPayload(
                        fullText =
                            if (locale == "es") {
                              "Configuración de selección de parcelas del estrato S1 ($observationTypeName)"
                            } else {
                              "Stratum S1 plot selection settings ($observationTypeName)"
                            },
                        shortText =
                            if (locale == "es") {
                              "Configuración de selección de parcelas"
                            } else {
                              "Plot selection settings"
                            },
                        plantingSiteId = plantingSiteId,
                        stratumId = event.stratumId,
                        stratumName = "S1",
                        source = event.source,
                        observationType = observationType,
                        observationId = observationId,
                        measuredVariability = BigDecimal("32.5"),
                    ),
                eventId = entry.id,
                timestamp = entry.createdTime,
                userId = knownUserId,
                userName = "Known User",
            )
        ),
        payloads.take(1),
    )
    val precisionAction =
        (payloads.first().action as FieldUpdatedActionPayload).copy(
            fieldKey = "expectedPrecision",
            fieldName = if (locale == "es") "precisión esperada" else "expected precision",
            changedFrom = listOf(if (locale == "es") "133,9%" else "133.9%"),
            changedTo = listOf(if (locale == "es") "16,4%" else "16.4%"),
        )
    assertEquals(listOf(payloads.first().copy(action = precisionAction)), payloads.drop(1))

    Locale.forLanguageTag(locale).use {
      val created = entry.copy(event = historyEvent(null))
      val unchanged =
          entry.copy(event = historyEvent(counts.copy(plotPrecisionLevel = PlotPrecisionLevel.Low)))

      assertEquals(
          payloads.first().copy(action = precisionAction.copy(changedFrom = null)),
          transformer.eventsToPayloads(listOf(created)).single {
            (it.action as FieldUpdatedActionPayload).fieldKey == "expectedPrecision"
          },
      )
      assertEquals(payloads.take(1), transformer.eventsToPayloads(listOf(unchanged)))
    }
  }

  private fun uploadedEvent(fileId: FileId = this.fileId): ObservationMediaFileUploadedEvent =
      ObservationMediaFileUploadedEvent(
          caption = "caption",
          contentType = "image/png",
          fileId = fileId,
          geolocation = null,
          isOriginal = true,
          monitoringPlotId = monitoringPlotId,
          observationId = observationId,
          organizationId = organizationId,
          plantingSiteId = plantingSiteId,
          position = ObservationPlotPosition.SouthwestCorner,
          type = ObservationMediaType.Plot,
      )

  private var nextEventLogId: Long = 1

  private fun eventLogEntry(
      userId: UserId,
      event: PersistentEvent,
  ): EventLogEntry<PersistentEvent> =
      EventLogEntry(
          createdBy = userId,
          createdTime = Instant.ofEpochSecond(nextEventLogId),
          event = event,
          id = EventLogId(nextEventLogId++),
      )
}
