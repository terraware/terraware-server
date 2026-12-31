package com.terraformation.backend.plantingmanagement

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.TestEventPublisher
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.SpeciesNotFoundException
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.PlantingSeasonId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.db.tracking.tables.records.PlantingSeasonSpeciesTargetsRecord
import com.terraformation.backend.db.tracking.tables.references.PLANTING_SEASON_SPECIES_TARGETS
import com.terraformation.backend.plantingmanagement.db.PlantingSeasonScheduledDatesStore
import com.terraformation.backend.plantingmanagement.db.PlantingSeasonSpeciesTargetsStore
import com.terraformation.backend.plantingmanagement.db.PlantingSeasonStore
import com.terraformation.backend.plantingmanagement.db.SeasonHelper
import com.terraformation.backend.plantingmanagement.event.PlantingSeasonSpeciesTargetCreatedEvent
import com.terraformation.backend.tracking.db.SubstratumNotFoundException
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class PlantingSeasonServiceTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser

  private val eventPublisher = TestEventPublisher()
  private val parentFetcher: ParentFetcher by lazy { ParentFetcher(dslContext) }
  private val seasonHelper: SeasonHelper by lazy { SeasonHelper(dslContext) }
  private val plantingSeasonScheduledDatesStore by lazy {
    PlantingSeasonScheduledDatesStore(
        clock,
        dslContext,
        eventPublisher,
        parentFetcher,
        seasonHelper,
    )
  }
  private val plantingSeasonSpeciesTargetsStore: PlantingSeasonSpeciesTargetsStore by lazy {
    PlantingSeasonSpeciesTargetsStore(
        clock,
        dslContext,
        eventPublisher,
        eventPublisher,
        seasonHelper,
    )
  }
  private val plantingSeasonStore: PlantingSeasonStore by lazy {
    PlantingSeasonStore(clock, dslContext, eventPublisher, parentFetcher, seasonHelper)
  }
  private val service: PlantingSeasonService by lazy {
    PlantingSeasonService(
        dslContext,
        plantingSeasonStore,
        plantingSeasonScheduledDatesStore,
        plantingSeasonSpeciesTargetsStore,
    )
  }

  private lateinit var plantingSeasonId: PlantingSeasonId
  private lateinit var plantingSiteId: PlantingSiteId
  private lateinit var substratumId: SubstratumId
  private lateinit var speciesId: SpeciesId

  @BeforeEach
  fun setUp() {
    insertOrganization()
    plantingSiteId = insertPlantingSite()
    insertOrganizationUser(role = Role.Manager)
    insertStratum()
    plantingSeasonId = insertPlantingSeason()
    substratumId = insertSubstratum()
    speciesId = insertSpecies()
  }

  @Nested
  inner class Create {
    private val startDate = LocalDate.of(2025, 1, 1)
    private val endDate = LocalDate.of(2025, 3, 31)

    @Test
    fun `copies species targets from source season when fromPlantingSeasonId is specified`() {
      insertPlantingSeasonSpeciesTarget(speciesId = speciesId, quantity = 5)

      val newSeasonId =
          service.create(
              NewPlantingSeasonModel(
                  endDate = endDate,
                  fromPlantingSeasonId = plantingSeasonId,
                  name = "Spring 2025",
                  plantingSiteId = plantingSiteId,
                  startDate = startDate,
              )
          )

      assertTableEquals(
          listOf(
              PlantingSeasonSpeciesTargetsRecord(
                  plantingSeasonId = plantingSeasonId,
                  substratumId = substratumId,
                  speciesId = speciesId,
                  quantity = 5,
                  createdBy = user.userId,
                  createdTime = Instant.EPOCH,
                  modifiedBy = user.userId,
                  modifiedTime = Instant.EPOCH,
              ),
              PlantingSeasonSpeciesTargetsRecord(
                  plantingSeasonId = newSeasonId,
                  substratumId = substratumId,
                  speciesId = speciesId,
                  quantity = 0,
                  createdBy = user.userId,
                  createdTime = Instant.EPOCH,
                  modifiedBy = user.userId,
                  modifiedTime = Instant.EPOCH,
              ),
          )
      )
    }

    @Test
    fun `does not copy species targets when fromPlantingSeasonId is null`() {
      insertPlantingSeason()
      insertPlantingSeasonSpeciesTarget(speciesId = speciesId, quantity = 5)

      val newSeasonId =
          service.create(
              NewPlantingSeasonModel(
                  endDate = endDate,
                  name = "Spring 2025",
                  plantingSiteId = plantingSiteId,
                  startDate = startDate,
              )
          )

      assertTableEmpty(
          PLANTING_SEASON_SPECIES_TARGETS,
          where = PLANTING_SEASON_SPECIES_TARGETS.PLANTING_SEASON_ID.eq(newSeasonId),
      )
    }

    @Test
    fun `inserts initial species targets and publishes created events`() {
      val otherSpeciesId = insertSpecies()

      val newSeasonId =
          service.create(
              NewPlantingSeasonModel(
                  endDate = endDate,
                  name = "Spring 2025",
                  plantingSiteId = plantingSiteId,
                  speciesTargets =
                      listOf(
                          PlantingSeasonSpeciesTargetModel(10, speciesId, substratumId),
                          PlantingSeasonSpeciesTargetModel(0, otherSpeciesId, substratumId),
                      ),
                  startDate = startDate,
              )
          )

      assertTableEquals(
          listOf(
              PlantingSeasonSpeciesTargetsRecord(
                  createdBy = user.userId,
                  createdTime = Instant.EPOCH,
                  modifiedBy = user.userId,
                  modifiedTime = Instant.EPOCH,
                  plantingSeasonId = newSeasonId,
                  quantity = 10,
                  speciesId = speciesId,
                  substratumId = substratumId,
              ),
              PlantingSeasonSpeciesTargetsRecord(
                  createdBy = user.userId,
                  createdTime = Instant.EPOCH,
                  modifiedBy = user.userId,
                  modifiedTime = Instant.EPOCH,
                  plantingSeasonId = newSeasonId,
                  quantity = 0,
                  speciesId = otherSpeciesId,
                  substratumId = substratumId,
              ),
          )
      )

      eventPublisher.assertEventPublished("Created event for first species") { event ->
        event is PlantingSeasonSpeciesTargetCreatedEvent &&
            event.plantingSeasonId == newSeasonId &&
            event.speciesId == speciesId &&
            event.quantity == 10
      }
      eventPublisher.assertEventPublished("Created event for second species") { event ->
        event is PlantingSeasonSpeciesTargetCreatedEvent &&
            event.plantingSeasonId == newSeasonId &&
            event.speciesId == otherSpeciesId &&
            event.quantity == 0
      }
    }

    @Test
    fun `throws exception if initial species target substratum does not exist`() {
      assertThrows<SubstratumNotFoundException> {
        service.create(
            NewPlantingSeasonModel(
                endDate = endDate,
                name = "Spring 2025",
                plantingSiteId = plantingSiteId,
                speciesTargets =
                    listOf(PlantingSeasonSpeciesTargetModel(10, speciesId, SubstratumId(-1))),
                startDate = startDate,
            )
        )
      }
    }

    @Test
    fun `throws exception if initial species target substratum is in another planting site`() {
      insertPlantingSite()
      insertStratum()
      val otherSubstratumId = insertSubstratum()

      assertThrows<SubstratumNotFoundException> {
        service.create(
            NewPlantingSeasonModel(
                endDate = endDate,
                name = "Spring 2025",
                plantingSiteId = plantingSiteId,
                speciesTargets =
                    listOf(PlantingSeasonSpeciesTargetModel(10, speciesId, otherSubstratumId)),
                startDate = startDate,
            )
        )
      }
    }

    @Test
    fun `throws exception if initial species target species is in another organization`() {
      val otherSpeciesId = insertSpecies(organizationId = insertOrganization())

      assertThrows<SpeciesNotFoundException> {
        service.create(
            NewPlantingSeasonModel(
                endDate = endDate,
                name = "Spring 2025",
                plantingSiteId = plantingSiteId,
                speciesTargets =
                    listOf(PlantingSeasonSpeciesTargetModel(10, otherSpeciesId, substratumId)),
                startDate = startDate,
            )
        )
      }
    }

    @Test
    fun `throws exception if both fromPlantingSeasonId and initial species targets are specified`() {
      assertThrows<IllegalArgumentException> {
        NewPlantingSeasonModel(
            endDate = endDate,
            fromPlantingSeasonId = plantingSeasonId,
            name = "Spring 2025",
            plantingSiteId = plantingSiteId,
            speciesTargets = listOf(PlantingSeasonSpeciesTargetModel(10, speciesId, substratumId)),
            startDate = startDate,
        )
      }
    }
  }
}
