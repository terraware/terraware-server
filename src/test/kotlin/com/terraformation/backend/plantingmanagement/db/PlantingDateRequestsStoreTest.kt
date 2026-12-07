package com.terraformation.backend.plantingmanagement.db

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.TestEventPublisher
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.nursery.WithdrawalId
import com.terraformation.backend.db.nursery.WithdrawalPurpose
import com.terraformation.backend.db.tracking.PlantingDateRequestStatus
import com.terraformation.backend.db.tracking.PlantingSeasonId
import com.terraformation.backend.db.tracking.PlantingSeasonStatus
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.ScheduledPlantingDateId
import com.terraformation.backend.db.tracking.SubstratumHistoryId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.db.tracking.tables.records.PlantingDateRequestSpeciesRecord
import com.terraformation.backend.db.tracking.tables.records.PlantingDateRequestsRecord
import com.terraformation.backend.db.tracking.tables.references.PLANTING_DATE_REQUESTS
import com.terraformation.backend.db.tracking.tables.references.PLANTING_DATE_REQUEST_SPECIES
import com.terraformation.backend.nursery.event.WithdrawalAssociatedWithPlantingDateRequestEvent
import com.terraformation.backend.plantingmanagement.event.PlantingDateRequestCreatedEvent
import com.terraformation.backend.plantingmanagement.event.PlantingDateRequestSpeciesCreatedEvent
import com.terraformation.backend.plantingmanagement.event.PlantingDateRequestSpeciesDeletedEvent
import com.terraformation.backend.plantingmanagement.event.PlantingDateRequestSpeciesUpdatedEvent
import com.terraformation.backend.plantingmanagement.event.PlantingDateRequestSpeciesUpdatedEventValues
import com.terraformation.backend.plantingmanagement.event.PlantingDateRequestUpdatedEvent
import com.terraformation.backend.plantingmanagement.event.PlantingDateRequestUpdatedEventValues
import com.terraformation.backend.plantingmanagement.event.RateLimitedPlantingDateRequestSubmittedEvent
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.security.access.AccessDeniedException

internal class PlantingDateRequestsStoreTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser
  private val eventPublisher = TestEventPublisher()
  private val store: PlantingDateRequestsStore by lazy {
    PlantingDateRequestsStore(
        clock,
        dslContext,
        eventPublisher,
        eventPublisher,
        SeasonHelper(dslContext),
    )
  }

  private lateinit var organizationId: OrganizationId
  private lateinit var plantingSeasonId: PlantingSeasonId
  private lateinit var plantingSiteId: PlantingSiteId
  private lateinit var substratumId: SubstratumId
  private lateinit var substratumHistoryId: SubstratumHistoryId
  private lateinit var speciesId: SpeciesId

  @BeforeEach
  fun setUp() {
    organizationId = insertOrganization()
    plantingSiteId = insertPlantingSite(x = 0)
    insertOrganizationUser(role = Role.Manager)
    insertStratum()
    plantingSeasonId = insertPlantingSeason()
    substratumId = insertSubstratum()
    substratumHistoryId = inserted.substratumHistoryId
    speciesId = insertSpecies()
  }

  @Nested
  inner class MarkFulfilled {
    @Test
    fun `marks the request fulfilled manually and publishes an event`() {
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      insertPlantingDateRequest()

      val now = Instant.ofEpochSecond(100)
      clock.instant = now
      store.markFulfilled(scheduledPlantingDateId, plantingSeasonId)

      assertTableEquals(
          PlantingDateRequestsRecord(
              createdBy = user.userId,
              createdTime = Instant.EPOCH,
              date = LocalDate.EPOCH,
              manuallyFulfilled = true,
              modifiedBy = user.userId,
              modifiedTime = now,
              scheduledPlantingDateId = scheduledPlantingDateId,
              statusId = PlantingDateRequestStatus.Fulfilled,
          ),
      )
      eventPublisher.assertEventPublished(
          PlantingDateRequestUpdatedEvent(
              changedFrom =
                  PlantingDateRequestUpdatedEventValues(
                      manuallyFulfilled = false,
                      status = PlantingDateRequestStatus.Pending,
                  ),
              changedTo =
                  PlantingDateRequestUpdatedEventValues(
                      manuallyFulfilled = true,
                      status = PlantingDateRequestStatus.Fulfilled,
                  ),
              organizationId = organizationId,
              plantingSeasonId = plantingSeasonId,
              plantingSiteId = plantingSiteId,
              scheduledPlantingDateId = scheduledPlantingDateId,
          ),
      )
    }

    @Test
    fun `rejects a request that is already fulfilled`() {
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      insertPlantingDateRequest(status = PlantingDateRequestStatus.Fulfilled)

      assertThrows<PlantingSeasonDateRequestFulfilledException> {
        store.markFulfilled(scheduledPlantingDateId, plantingSeasonId)
      }
    }

    @Test
    fun `does not fulfill a request from a different season`() {
      val otherSeasonId = insertPlantingSeason()
      val scheduledPlantingDateId =
          insertPlantingSeasonScheduledDate(plantingSeasonId = otherSeasonId)
      insertPlantingDateRequest(scheduledPlantingDateId = scheduledPlantingDateId)

      assertThrows<PlantingSeasonDateRequestNotFoundException> {
        store.markFulfilled(scheduledPlantingDateId, plantingSeasonId)
      }
    }

    @Test
    fun `rejects requests in closed seasons`() {
      val closedSeasonId = insertPlantingSeason(status = PlantingSeasonStatus.Closed)
      val scheduledPlantingDateId =
          insertPlantingSeasonScheduledDate(plantingSeasonId = closedSeasonId)
      insertPlantingDateRequest(scheduledPlantingDateId = scheduledPlantingDateId)

      assertThrows<PlantingSeasonClosedException> {
        store.markFulfilled(scheduledPlantingDateId, closedSeasonId)
      }
    }

    @Test
    fun `rejects users without season update permission`() {
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      insertPlantingDateRequest()
      deleteOrganizationUser()
      insertOrganizationUser(role = Role.Contributor)

      assertThrows<AccessDeniedException> {
        store.markFulfilled(scheduledPlantingDateId, plantingSeasonId)
      }
    }
  }

  @Nested
  inner class Create {
    @Test
    fun `inserts a new request with no species`() {
      val date = LocalDate.of(2026, 1, 1)
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate(date = date)

      store.create(scheduledPlantingDateId, plantingSeasonId)

      assertTableEquals(
          PlantingDateRequestsRecord(
              date = date,
              createdBy = user.userId,
              createdTime = clock.instant,
              manuallyFulfilled = false,
              modifiedBy = user.userId,
              modifiedTime = clock.instant,
              scheduledPlantingDateId = scheduledPlantingDateId,
              statusId = PlantingDateRequestStatus.Pending,
          ),
      )

      assertTableEmpty(PLANTING_DATE_REQUEST_SPECIES)
    }

    @Test
    fun `inserts a new request with species`() {
      val date = LocalDate.of(2026, 1, 2)
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate(date = date)
      insertScheduledPlantingDateSpecies(quantity = 5)
      val speciesId2 = insertSpecies()
      insertScheduledPlantingDateSpecies(quantity = 10)

      store.create(scheduledPlantingDateId, plantingSeasonId)

      assertTableEquals(
          PlantingDateRequestsRecord(
              date = date,
              createdBy = user.userId,
              createdTime = clock.instant,
              manuallyFulfilled = false,
              modifiedBy = user.userId,
              modifiedTime = clock.instant,
              scheduledPlantingDateId = scheduledPlantingDateId,
              statusId = PlantingDateRequestStatus.Pending,
          ),
      )

      assertTableEquals(
          listOf(
              PlantingDateRequestSpeciesRecord(
                  scheduledPlantingDateId = scheduledPlantingDateId,
                  substratumId = substratumId,
                  speciesId = speciesId,
                  quantity = 5,
              ),
              PlantingDateRequestSpeciesRecord(
                  scheduledPlantingDateId = scheduledPlantingDateId,
                  substratumId = substratumId,
                  speciesId = speciesId2,
                  quantity = 10,
              ),
          ),
      )
    }

    @Test
    fun `includes optional notes`() {
      val date = LocalDate.of(2026, 1, 3)
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate(date = date)

      store.create(scheduledPlantingDateId, plantingSeasonId, "notes")

      assertTableEquals(
          PlantingDateRequestsRecord(
              date = date,
              createdBy = user.userId,
              createdTime = clock.instant,
              manuallyFulfilled = false,
              modifiedBy = user.userId,
              modifiedTime = clock.instant,
              notes = "notes",
              scheduledPlantingDateId = scheduledPlantingDateId,
              statusId = PlantingDateRequestStatus.Pending,
          ),
      )

      assertTableEmpty(PLANTING_DATE_REQUEST_SPECIES)
    }

    @Test
    fun `throws PlantingSeasonClosedException if season is closed`() {
      val plantingSeasonId = insertPlantingSeason(status = PlantingSeasonStatus.Closed)
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      assertThrows<PlantingSeasonClosedException> {
        store.create(scheduledPlantingDateId, plantingSeasonId)
      }
    }

    @Test
    fun `throws AccessDeniedException when user lacks permission`() {
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      deleteOrganizationUser()
      insertOrganizationUser(role = Role.Contributor)

      assertThrows<AccessDeniedException> {
        store.create(scheduledPlantingDateId, plantingSeasonId)
      }
    }

    @Test
    fun `publishes created events for the request and its species`() {
      val date = LocalDate.of(2026, 1, 2)
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate(date = date)
      insertScheduledPlantingDateSpecies(quantity = 5)

      store.create(scheduledPlantingDateId, plantingSeasonId, "notes")

      eventPublisher.assertEventPublished(
          PlantingDateRequestCreatedEvent(
              date = date,
              notes = "notes",
              organizationId = organizationId,
              plantingSeasonId = plantingSeasonId,
              plantingSiteId = plantingSiteId,
              scheduledPlantingDateId = scheduledPlantingDateId,
              status = PlantingDateRequestStatus.Pending,
          ),
      )
      eventPublisher.assertEventPublished(
          PlantingDateRequestSpeciesCreatedEvent(
              organizationId = organizationId,
              plantingSeasonId = plantingSeasonId,
              plantingSiteId = plantingSiteId,
              quantity = 5,
              scheduledPlantingDateId = scheduledPlantingDateId,
              speciesId = speciesId,
              stratumName = "S1",
              substratumHistoryId = substratumHistoryId,
              substratumId = substratumId,
              substratumName = "1",
          ),
      )
    }

    @Test
    fun `publishes rate-limited submitted event`() {
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()

      store.create(scheduledPlantingDateId, plantingSeasonId)

      eventPublisher.assertEventPublished(
          RateLimitedPlantingDateRequestSubmittedEvent(
              organizationId = organizationId,
              plantingSeasonId = plantingSeasonId,
              scheduledPlantingDateId = scheduledPlantingDateId,
          ),
      )
    }

    @Test
    fun `throws PlantingSeasonDateRequestExistsException when date already exists`() {
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      insertPlantingDateRequest()

      assertThrows<PlantingSeasonDateRequestExistsException> {
        store.create(
            scheduledPlantingDateId,
            plantingSeasonId,
        )
      }
    }
  }

  @Nested
  inner class Update {
    @Test
    fun `preserves manual fulfillment when request date and notes change`() {
      val newDate = LocalDate.EPOCH.plusDays(1)
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate(date = newDate)
      insertPlantingDateRequest(
          manuallyFulfilled = true,
          status = PlantingDateRequestStatus.Fulfilled,
      )

      store.update(scheduledPlantingDateId, plantingSeasonId, notes = "updated notes")

      assertTableEquals(
          PlantingDateRequestsRecord(
              createdBy = user.userId,
              createdTime = Instant.EPOCH,
              date = newDate,
              manuallyFulfilled = true,
              modifiedBy = user.userId,
              modifiedTime = clock.instant,
              notes = "updated notes",
              scheduledPlantingDateId = scheduledPlantingDateId,
              statusId = PlantingDateRequestStatus.Fulfilled,
          ),
      )
    }

    @Test
    fun `updates the request and species`() {
      val oldDate = LocalDate.EPOCH
      val newDate = LocalDate.EPOCH.plusDays(1)
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate(date = newDate)
      insertScheduledPlantingDateSpecies(quantity = 10)
      insertPlantingDateRequest(date = oldDate, notes = "old notes")
      insertPlantingDateRequestSpecies(quantity = 5)

      clock.instant = Instant.ofEpochSecond(100)
      store.update(scheduledPlantingDateId, plantingSeasonId, "new notes")

      assertTableEquals(
          PlantingDateRequestsRecord(
              date = newDate,
              createdBy = user.userId,
              createdTime = Instant.EPOCH,
              manuallyFulfilled = false,
              modifiedBy = user.userId,
              modifiedTime = clock.instant,
              notes = "new notes",
              scheduledPlantingDateId = scheduledPlantingDateId,
              statusId = PlantingDateRequestStatus.Pending,
          ),
      )

      assertTableEquals(
          PlantingDateRequestSpeciesRecord(
              scheduledPlantingDateId = scheduledPlantingDateId,
              substratumId = substratumId,
              speciesId = speciesId,
              quantity = 10,
          ),
      )

      eventPublisher.assertEventPublished(
          PlantingDateRequestUpdatedEvent(
              changedFrom =
                  PlantingDateRequestUpdatedEventValues(date = oldDate, notes = "old notes"),
              changedTo =
                  PlantingDateRequestUpdatedEventValues(date = newDate, notes = "new notes"),
              organizationId = organizationId,
              plantingSeasonId = plantingSeasonId,
              plantingSiteId = plantingSiteId,
              scheduledPlantingDateId = scheduledPlantingDateId,
          ),
      )
    }

    @Test
    fun `clears manual fulfillment and changes status to Partial when a species is added`() {
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      insertScheduledPlantingDateSpecies(quantity = 5)
      insertPlantingDateRequest(
          manuallyFulfilled = true,
          status = PlantingDateRequestStatus.Fulfilled,
      )
      insertFacility()
      insertBatch()
      insertNurseryWithdrawal(
          plantingSeasonId = plantingSeasonId,
          scheduledPlantingDateRequestId = scheduledPlantingDateId,
          purpose = WithdrawalPurpose.OutPlant,
      )
      insertBatchWithdrawal(readyQuantityWithdrawn = 5)

      val species2 = insertSpecies()
      insertScheduledPlantingDateSpecies(speciesId = species2, quantity = 10)

      store.update(scheduledPlantingDateId, plantingSeasonId)
      assertTableEquals(
          PlantingDateRequestsRecord(
              date = LocalDate.EPOCH,
              createdBy = user.userId,
              createdTime = Instant.EPOCH,
              manuallyFulfilled = false,
              modifiedBy = user.userId,
              modifiedTime = clock.instant,
              scheduledPlantingDateId = scheduledPlantingDateId,
              statusId = PlantingDateRequestStatus.Partial,
          ),
      )
      eventPublisher.assertEventPublished(
          PlantingDateRequestUpdatedEvent(
              changedFrom =
                  PlantingDateRequestUpdatedEventValues(
                      manuallyFulfilled = true,
                      status = PlantingDateRequestStatus.Fulfilled,
                  ),
              changedTo =
                  PlantingDateRequestUpdatedEventValues(
                      manuallyFulfilled = false,
                      status = PlantingDateRequestStatus.Partial,
                  ),
              organizationId = organizationId,
              plantingSeasonId = plantingSeasonId,
              plantingSiteId = plantingSiteId,
              scheduledPlantingDateId = scheduledPlantingDateId,
          ),
      )
    }

    @Test
    fun `deletes species no longer in scheduled planting date`() {
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      insertPlantingDateRequest()
      insertPlantingDateRequestSpecies()

      store.update(scheduledPlantingDateId, plantingSeasonId)

      assertTableEmpty(PLANTING_DATE_REQUEST_SPECIES)
    }

    @Test
    fun `does not publish updated event when nothing changes`() {
      val date = LocalDate.EPOCH
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate(date = date)
      insertPlantingDateRequest(date = date, notes = "same")

      store.update(scheduledPlantingDateId, plantingSeasonId, "same")

      eventPublisher.assertEventNotPublished<PlantingDateRequestUpdatedEvent>()
    }

    @Test
    fun `does not publish species updated event when quantity is unchanged`() {
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      insertScheduledPlantingDateSpecies(speciesId = speciesId, quantity = 5)
      insertPlantingDateRequest()
      insertPlantingDateRequestSpecies(speciesId = speciesId, quantity = 5)

      store.update(scheduledPlantingDateId, plantingSeasonId)

      eventPublisher.assertEventNotPublished<PlantingDateRequestSpeciesUpdatedEvent>()
    }

    @Test
    fun `publishes species created, updated, and deleted events`() {
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      val keptSpeciesId = speciesId
      val removedSpeciesId = insertSpecies()
      val addedSpeciesId = insertSpecies()

      insertPlantingDateRequest()
      insertPlantingDateRequestSpecies(speciesId = keptSpeciesId, quantity = 5)
      insertPlantingDateRequestSpecies(speciesId = removedSpeciesId, quantity = 9)

      insertScheduledPlantingDateSpecies(speciesId = keptSpeciesId, quantity = 7)
      insertScheduledPlantingDateSpecies(speciesId = addedSpeciesId, quantity = 3)

      store.update(scheduledPlantingDateId, plantingSeasonId)

      eventPublisher.assertEventPublished(
          PlantingDateRequestSpeciesCreatedEvent(
              organizationId = organizationId,
              plantingSeasonId = plantingSeasonId,
              plantingSiteId = plantingSiteId,
              quantity = 3,
              scheduledPlantingDateId = scheduledPlantingDateId,
              speciesId = addedSpeciesId,
              stratumName = "S1",
              substratumHistoryId = substratumHistoryId,
              substratumId = substratumId,
              substratumName = "1",
          ),
      )
      eventPublisher.assertEventPublished(
          PlantingDateRequestSpeciesUpdatedEvent(
              changedFrom = PlantingDateRequestSpeciesUpdatedEventValues(quantity = 5),
              changedTo = PlantingDateRequestSpeciesUpdatedEventValues(quantity = 7),
              organizationId = organizationId,
              plantingSeasonId = plantingSeasonId,
              plantingSiteId = plantingSiteId,
              scheduledPlantingDateId = scheduledPlantingDateId,
              speciesId = keptSpeciesId,
              stratumName = "S1",
              substratumHistoryId = substratumHistoryId,
              substratumId = substratumId,
              substratumName = "1",
          ),
      )
      eventPublisher.assertEventPublished(
          PlantingDateRequestSpeciesDeletedEvent(
              organizationId = organizationId,
              plantingSeasonId = plantingSeasonId,
              plantingSiteId = plantingSiteId,
              scheduledPlantingDateId = scheduledPlantingDateId,
              speciesId = removedSpeciesId,
              stratumName = "S1",
              substratumHistoryId = substratumHistoryId,
              substratumId = substratumId,
              substratumName = "1",
          ),
      )
    }

    @Test
    fun `throws PlantingSeasonClosedException if season is closed`() {
      val plantingSeasonId = insertPlantingSeason(status = PlantingSeasonStatus.Closed)
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      insertPlantingDateRequest()

      assertThrows<PlantingSeasonClosedException> {
        store.update(scheduledPlantingDateId, plantingSeasonId)
      }
    }

    @Test
    fun `throws AccessDeniedException when user lacks permission`() {
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      insertPlantingDateRequest()
      deleteOrganizationUser()
      insertOrganizationUser(role = Role.Contributor)

      assertThrows<AccessDeniedException> {
        store.update(scheduledPlantingDateId, plantingSeasonId)
      }
    }

    @Test
    fun `throws PlantingSeasonDateRequestNotFoundException when request doesn't exist`() {
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()

      assertThrows<PlantingSeasonDateRequestNotFoundException> {
        store.update(scheduledPlantingDateId, plantingSeasonId)
      }
    }
  }

  @Nested
  inner class UpdateRequestStatus {
    private lateinit var scheduledPlantingDateId: ScheduledPlantingDateId

    @BeforeEach
    fun setUp() {
      insertFacility()
      scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      insertPlantingDateRequest(status = PlantingDateRequestStatus.Pending)
    }

    @Test
    fun `marks request Fulfilled when every species is fully withdrawn`() {
      val speciesId2 = insertSpecies()
      insertPlantingDateRequestSpecies(speciesId = speciesId, quantity = 5)
      insertPlantingDateRequestSpecies(speciesId = speciesId2, quantity = 10)

      withdraw(species = speciesId, readyQuantity = 5)
      withdraw(species = speciesId2, readyQuantity = 10)

      store.on(withdrawalRequestEvent(isUndo = false))

      assertEquals(PlantingDateRequestStatus.Fulfilled, statusOf())
    }

    @Test
    fun `marks request Pending when no species has positive net withdrawn`() {
      insertPlantingDateRequestSpecies(speciesId = speciesId, quantity = 5)

      store.on(withdrawalRequestEvent(isUndo = false))

      assertEquals(PlantingDateRequestStatus.Pending, statusOf())
    }

    @Test
    fun `marks request Partial when one species is met but another is untouched`() {
      val speciesId2 = insertSpecies()
      insertPlantingDateRequestSpecies(speciesId = speciesId, quantity = 5)
      insertPlantingDateRequestSpecies(speciesId = speciesId2, quantity = 10)

      withdraw(species = speciesId, readyQuantity = 5)

      store.on(withdrawalRequestEvent(isUndo = false))

      assertEquals(PlantingDateRequestStatus.Partial, statusOf())
    }

    @Test
    fun `marks request Partial when a species is partially withdrawn`() {
      insertPlantingDateRequestSpecies(speciesId = speciesId, quantity = 10)

      withdraw(species = speciesId, readyQuantity = 4)

      store.on(withdrawalRequestEvent(isUndo = false))

      assertEquals(PlantingDateRequestStatus.Partial, statusOf())
    }

    @Test
    fun `marks request Fulfilled when a species is over-withdrawn`() {
      insertPlantingDateRequestSpecies(speciesId = speciesId, quantity = 5)

      withdraw(species = speciesId, readyQuantity = 8)

      store.on(withdrawalRequestEvent(isUndo = false))

      assertEquals(PlantingDateRequestStatus.Fulfilled, statusOf())

      eventPublisher.assertEventPublished(
          PlantingDateRequestUpdatedEvent(
              changedFrom =
                  PlantingDateRequestUpdatedEventValues(status = PlantingDateRequestStatus.Pending),
              changedTo =
                  PlantingDateRequestUpdatedEventValues(
                      status = PlantingDateRequestStatus.Fulfilled,
                  ),
              organizationId = organizationId,
              plantingSeasonId = plantingSeasonId,
              plantingSiteId = plantingSiteId,
              scheduledPlantingDateId = scheduledPlantingDateId,
          ),
      )
    }

    @Test
    fun `sums requested quantities across substrata per species`() {
      val substratumId2 = insertSubstratum()
      insertPlantingDateRequestSpecies(
          speciesId = speciesId,
          substratumId = substratumId,
          quantity = 3,
      )
      insertPlantingDateRequestSpecies(
          speciesId = speciesId,
          substratumId = substratumId2,
          quantity = 4,
      )

      withdraw(species = speciesId, readyQuantity = 7)

      store.on(withdrawalRequestEvent(isUndo = false))

      assertEquals(PlantingDateRequestStatus.Fulfilled, statusOf())
    }

    @Test
    fun `treats an undo withdrawal as subtracting from the net withdrawn quantity`() {
      insertPlantingDateRequestSpecies(speciesId = speciesId, quantity = 5)

      val originalWithdrawalId = withdraw(species = speciesId, readyQuantity = 5)
      withdraw(
          species = speciesId,
          readyQuantity = -5,
          purpose = WithdrawalPurpose.Undo,
          undoesWithdrawalId = originalWithdrawalId,
      )

      store.on(withdrawalRequestEvent(isUndo = true))

      assertEquals(PlantingDateRequestStatus.Pending, statusOf())
    }

    @Test
    fun `undoing a withdrawal clears manual fulfillment and recalculates status`() {
      markManuallyFulfilled()
      insertPlantingDateRequestSpecies(speciesId = speciesId, quantity = 5)

      val originalWithdrawalId = withdraw(species = speciesId, readyQuantity = 5)
      withdraw(
          species = speciesId,
          readyQuantity = -5,
          purpose = WithdrawalPurpose.Undo,
          undoesWithdrawalId = originalWithdrawalId,
      )

      val originalModifiedTime = clock.instant
      clock.instant = Instant.ofEpochSecond(100)
      store.on(withdrawalRequestEvent(isUndo = true))

      assertTableEquals(
          PlantingDateRequestsRecord(
              createdBy = user.userId,
              createdTime = Instant.EPOCH,
              date = LocalDate.EPOCH,
              manuallyFulfilled = false,
              modifiedBy = user.userId,
              modifiedTime = originalModifiedTime,
              scheduledPlantingDateId = scheduledPlantingDateId,
              statusId = PlantingDateRequestStatus.Pending,
          ),
      )
      eventPublisher.assertEventPublished(
          PlantingDateRequestUpdatedEvent(
              changedFrom =
                  PlantingDateRequestUpdatedEventValues(
                      manuallyFulfilled = true,
                      status = PlantingDateRequestStatus.Fulfilled,
                  ),
              changedTo =
                  PlantingDateRequestUpdatedEventValues(
                      manuallyFulfilled = false,
                      status = PlantingDateRequestStatus.Pending,
                  ),
              organizationId = organizationId,
              plantingSeasonId = plantingSeasonId,
              plantingSiteId = plantingSiteId,
              scheduledPlantingDateId = scheduledPlantingDateId,
          ),
      )
    }

    @Test
    fun `new withdrawals do not clear manual fulfillment`() {
      markManuallyFulfilled()
      insertPlantingDateRequestSpecies(speciesId = speciesId, quantity = 5)
      withdraw(species = speciesId, readyQuantity = 2)

      store.on(withdrawalRequestEvent(isUndo = false))

      assertTableEquals(
          PlantingDateRequestsRecord(
              createdBy = user.userId,
              createdTime = Instant.EPOCH,
              date = LocalDate.EPOCH,
              manuallyFulfilled = true,
              modifiedBy = user.userId,
              modifiedTime = Instant.EPOCH,
              scheduledPlantingDateId = scheduledPlantingDateId,
              statusId = PlantingDateRequestStatus.Fulfilled,
          ),
      )
    }

    @Test
    fun `ignores withdrawn species that are not part of the request`() {
      val unrequestedSpeciesId = insertSpecies()
      insertPlantingDateRequestSpecies(speciesId = speciesId, quantity = 5)

      withdraw(species = unrequestedSpeciesId, readyQuantity = 5)

      store.on(withdrawalRequestEvent(isUndo = false))

      assertEquals(PlantingDateRequestStatus.Pending, statusOf())
    }

    @Test
    fun `marks a request with no species Pending`() {
      store.on(withdrawalRequestEvent(isUndo = false))

      assertEquals(PlantingDateRequestStatus.Pending, statusOf())
    }

    @Test
    fun `does not publish event when status is unchanged`() {
      insertPlantingDateRequestSpecies(speciesId = speciesId, quantity = 5)

      store.on(withdrawalRequestEvent(isUndo = false))

      eventPublisher.assertEventNotPublished<PlantingDateRequestUpdatedEvent>()
    }

    private fun statusOf(id: ScheduledPlantingDateId = scheduledPlantingDateId) =
        plantingDateRequestsDao.fetchOneByScheduledPlantingDateId(id)!!.statusId

    private fun markManuallyFulfilled() {
      dslContext
          .update(PLANTING_DATE_REQUESTS)
          .set(PLANTING_DATE_REQUESTS.MANUALLY_FULFILLED, true)
          .set(PLANTING_DATE_REQUESTS.STATUS_ID, PlantingDateRequestStatus.Fulfilled)
          .where(PLANTING_DATE_REQUESTS.SCHEDULED_PLANTING_DATE_ID.eq(scheduledPlantingDateId))
          .execute()
    }

    private fun withdrawalRequestEvent(isUndo: Boolean) =
        WithdrawalAssociatedWithPlantingDateRequestEvent(
            isUndo = isUndo,
            scheduledPlantingDateRequestId = scheduledPlantingDateId,
        )

    /** Inserts a batch + withdrawal + batch withdrawal tied to the request under test. */
    private fun withdraw(
        species: SpeciesId,
        readyQuantity: Int,
        purpose: WithdrawalPurpose = WithdrawalPurpose.OutPlant,
        undoesWithdrawalId: WithdrawalId? = null,
    ): WithdrawalId {
      val batchId = insertBatch(speciesId = species)
      val withdrawalId =
          insertNurseryWithdrawal(
              plantingSeasonId = plantingSeasonId,
              scheduledPlantingDateRequestId = scheduledPlantingDateId,
              purpose = purpose,
              undoesWithdrawalId = undoesWithdrawalId,
          )
      insertBatchWithdrawal(
          batchId = batchId,
          withdrawalId = withdrawalId,
          readyQuantityWithdrawn = readyQuantity,
      )
      return withdrawalId
    }
  }
}
