package com.terraformation.backend.nursery

import com.terraformation.backend.RunsAsUser
import com.terraformation.backend.assertJsonEquals
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.default_schema.FacilityId
import com.terraformation.backend.db.default_schema.FacilityType
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.default_schema.SubLocationId
import com.terraformation.backend.db.nursery.BatchId
import com.terraformation.backend.db.nursery.BatchStage
import com.terraformation.backend.db.nursery.WithdrawalId
import com.terraformation.backend.db.nursery.WithdrawalPurpose
import com.terraformation.backend.db.tracking.PlantingType
import com.terraformation.backend.mockUser
import com.terraformation.backend.point
import com.terraformation.backend.search.AndNode
import com.terraformation.backend.search.FieldNode
import com.terraformation.backend.search.NoConditionNode
import com.terraformation.backend.search.OrNode
import com.terraformation.backend.search.SearchFieldPrefix
import com.terraformation.backend.search.SearchFilterType
import com.terraformation.backend.search.SearchResults
import com.terraformation.backend.search.SearchService
import com.terraformation.backend.search.SearchSortField
import com.terraformation.backend.search.table.SearchTables
import io.mockk.every
import java.text.NumberFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import org.junit.jupiter.api.assertThrows

internal class NurserySearchTest : DatabaseTest(), RunsAsUser {
  override val user = mockUser()

  private val searchService: SearchService by lazy { SearchService(dslContext) }
  private val searchTables: SearchTables by lazy { SearchTables(clock) }
  private val numberFormat = NumberFormat.getIntegerInstance()

  private lateinit var facilityId: FacilityId
  private lateinit var organizationId: OrganizationId

  @BeforeEach
  fun setUp() {
    organizationId = insertOrganization()
    insertOrganizationUser(user.userId, organizationId, Role.Manager)
    facilityId = insertFacility(name = "Nursery", type = FacilityType.Nursery)
  }

  @Nested
  inner class SummaryTables {
    private lateinit var organizationId2: OrganizationId
    private lateinit var speciesId1: SpeciesId
    private lateinit var speciesId2: SpeciesId
    private lateinit var org2SpeciesId: SpeciesId
    private lateinit var facilityId2: FacilityId
    private lateinit var org2FacilityId: FacilityId
    private lateinit var subLocationId: SubLocationId
    private lateinit var batchId1: BatchId
    private lateinit var batchId2: BatchId
    private lateinit var batchId3: BatchId
    private lateinit var batchId4: BatchId
    private lateinit var org2BatchId: BatchId

    @BeforeEach
    fun insertBatches() {
      speciesId1 = insertSpecies()
      speciesId2 = insertSpecies()
      subLocationId = insertSubLocation()

      facilityId2 = insertFacility(name = "Other Nursery", type = FacilityType.Nursery)

      organizationId2 = insertOrganization()
      insertOrganizationUser(user.userId, role = Role.Contributor)
      org2FacilityId = insertFacility(name = "Other Org Nursery", type = FacilityType.Nursery)

      org2SpeciesId = insertSpecies()

      every { user.facilityRoles } returns
          mapOf(
              facilityId to Role.Manager,
              facilityId2 to Role.Manager,
              org2FacilityId to Role.Contributor,
          )
      every { user.organizationRoles } returns
          mapOf(organizationId to Role.Manager, organizationId2 to Role.Contributor)

      batchId1 =
          insertBatch(
              activeGrowthQuantity = 2,
              addedDate = LocalDate.of(2021, 3, 4),
              facilityId = facilityId,
              germinatingQuantity = 1,
              hardeningOffQuantity = 8,
              insertStageDetails = false,
              organizationId = organizationId,
              readyQuantity = 4,
              speciesId = speciesId1,
          )
      insertBatchStageDetails(
          batchId = batchId1,
          countedQuantity = 4,
          countedSeedlingDays = 6.0,
          quantity = 1,
          stage = BatchStage.Germinating,
          timeInStageAsOf = clock.instant().minusSeconds(86_400),
          timeInStageCleared = false,
      )
      insertBatchStageDetails(
          batchId = batchId1,
          countedQuantity = 3,
          countedSeedlingDays = 1.5,
          quantity = 2,
          stage = BatchStage.ActiveGrowth,
          timeInStageAsOf = clock.instant(),
          timeInStageCleared = false,
      )
      insertBatchStageDetails(
          batchId = batchId1,
          countedQuantity = 1,
          countedSeedlingDays = 0.0,
          quantity = 8,
          stage = BatchStage.HardeningOff,
          timeInStageAsOf = clock.instant(),
          timeInStageCleared = true,
      )
      insertBatchStageDetails(
          batchId = batchId1,
          countedQuantity = 2,
          countedSeedlingDays = 5.0,
          quantity = 4,
          stage = BatchStage.Ready,
          timeInStageAsOf = clock.instant(),
          timeInStageCleared = false,
      )
      insertBatchSubLocation()
      batchId2 =
          insertBatch(
              addedDate = LocalDate.of(2022, 9, 2),
              organizationId = organizationId,
              facilityId = facilityId,
              germinatingQuantity = 8,
              activeGrowthQuantity = 16,
              readyQuantity = 32,
              hardeningOffQuantity = 64,
              speciesId = speciesId1,
              version = 2,
          )
      batchId3 =
          insertBatch(
              germinationStartedDate = LocalDate.of(2022, 9, 15),
              readyByDate = LocalDate.of(2022, 10, 2),
              seedsSownDate = LocalDate.of(2022, 9, 10),
              addedDate = LocalDate.of(2022, 9, 3),
              organizationId = organizationId,
              facilityId = facilityId2,
              germinatingQuantity = 64,
              activeGrowthQuantity = 128,
              readyQuantity = 256,
              hardeningOffQuantity = 512,
              speciesId = speciesId1,
          )
      batchId4 =
          insertBatch(
              addedDate = LocalDate.of(2022, 9, 4),
              organizationId = organizationId,
              facilityId = facilityId,
              germinatingQuantity = 512,
              activeGrowthQuantity = 1024,
              readyQuantity = 2048,
              hardeningOffQuantity = 4096,
              speciesId = speciesId2,
          )
      org2BatchId =
          insertBatch(
              addedDate = LocalDate.of(2022, 11, 15),
              organizationId = organizationId2,
              facilityId = org2FacilityId,
              germinatingQuantity = 4096,
              activeGrowthQuantity = 8192,
              readyQuantity = 16384,
              hardeningOffQuantity = 32768,
              speciesId = org2SpeciesId,
          )
    }

    @Test
    fun `inventory tables return correct totals`() {
      val prefix = SearchFieldPrefix(root = searchTables.inventories)
      val results =
          searchService.search(
              prefix,
              listOf(
                  prefix.resolve("species_id"),
                  prefix.resolve("germinatingQuantity"),
                  prefix.resolve("hardeningOffQuantity"),
                  prefix.resolve("activeGrowthQuantity"),
                  prefix.resolve("readyQuantity"),
                  prefix.resolve("totalQuantity"),
                  prefix.resolve("facilityInventories.facility_id"),
                  prefix.resolve("facilityInventories.facility_name"),
                  prefix.resolve("facilityInventories.germinatingQuantity"),
                  prefix.resolve("facilityInventories.hardeningOffQuantity"),
                  prefix.resolve("facilityInventories.activeGrowthQuantity"),
                  prefix.resolve("facilityInventories.readyQuantity"),
                  prefix.resolve("facilityInventories.totalQuantity"),
              ),
              mapOf(
                  prefix to FieldNode(prefix.resolve("organization_id"), listOf("$organizationId")),
              ),
              listOf(
                  SearchSortField(prefix.resolve("species_id")),
                  SearchSortField(prefix.resolve("facilityInventories.facility_id")),
              ),
          )

      assertEquals(
          SearchResults(
              listOf(
                  mapOf(
                      "species_id" to "$speciesId1",
                      "germinatingQuantity" to number(1 + 8 + 64),
                      "hardeningOffQuantity" to number(8 + 64 + 512),
                      "activeGrowthQuantity" to number(2 + 16 + 128),
                      "readyQuantity" to number(4 + 32 + 256),
                      "totalQuantity" to number(2 + 4 + 8 + 16 + 32 + 64 + 128 + 256 + 512),
                      "facilityInventories" to
                          listOf(
                              mapOf(
                                  "facility_id" to "$facilityId",
                                  "facility_name" to "Nursery",
                                  "germinatingQuantity" to number(1 + 8),
                                  "hardeningOffQuantity" to number(8 + 64),
                                  "activeGrowthQuantity" to number(2 + 16),
                                  "readyQuantity" to number(4 + 32),
                                  "totalQuantity" to number(2 + 4 + 8 + 16 + 32 + 64),
                              ),
                              mapOf(
                                  "facility_id" to "$facilityId2",
                                  "facility_name" to "Other Nursery",
                                  "germinatingQuantity" to number(64),
                                  "hardeningOffQuantity" to number(512),
                                  "activeGrowthQuantity" to number(128),
                                  "readyQuantity" to number(256),
                                  "totalQuantity" to number(128 + 256 + 512),
                              ),
                          ),
                  ),
                  mapOf(
                      "species_id" to "$speciesId2",
                      "germinatingQuantity" to number(512),
                      "hardeningOffQuantity" to number(4096),
                      "activeGrowthQuantity" to number(1024),
                      "readyQuantity" to number(2048),
                      "totalQuantity" to number(1024 + 2048 + 4096),
                      "facilityInventories" to
                          listOf(
                              mapOf(
                                  "facility_id" to "$facilityId",
                                  "facility_name" to "Nursery",
                                  "germinatingQuantity" to number(512),
                                  "hardeningOffQuantity" to number(4096),
                                  "activeGrowthQuantity" to number(1024),
                                  "readyQuantity" to number(2048),
                                  "totalQuantity" to number(1024 + 2048 + 4096),
                              ),
                          ),
                  ),
              ),
          ),
          results,
      )
    }

    @Test
    fun `facility inventory totals table returns correct totals`() {
      // Empty batch should be included in total species.
      insertBatch(organizationId = organizationId, facilityId = facilityId2, speciesId = speciesId2)

      val prefix = SearchFieldPrefix(root = searchTables.facilityInventoryTotals)
      val results =
          searchService.search(
              prefix,
              listOf(
                  prefix.resolve("facility_id"),
                  prefix.resolve("facility_name"),
                  prefix.resolve("facilityInventories.species_id"),
                  prefix.resolve("facilityInventories.species_scientificName"),
                  prefix.resolve("germinatingQuantity"),
                  prefix.resolve("hardeningOffQuantity"),
                  prefix.resolve("activeGrowthQuantity"),
                  prefix.resolve("readyQuantity"),
                  prefix.resolve("totalQuantity"),
                  prefix.resolve("totalSpecies"),
              ),
              mapOf(
                  prefix to FieldNode(prefix.resolve("organization_id"), listOf("$organizationId")),
              ),
              listOf(SearchSortField(prefix.resolve("facility_id"))),
          )

      assertEquals(
          SearchResults(
              listOf(
                  mapOf(
                      "facility_id" to "$facilityId",
                      "facility_name" to "Nursery",
                      "germinatingQuantity" to number(1 + 8 + 512),
                      "hardeningOffQuantity" to number(8 + 64 + 4096),
                      "activeGrowthQuantity" to number(2 + 16 + 1024),
                      "readyQuantity" to number(4 + 32 + 2048),
                      "facilityInventories" to
                          listOf(
                              mapOf(
                                  "species_id" to "$speciesId1",
                                  "species_scientificName" to "Species 1",
                              ),
                              mapOf(
                                  "species_id" to "$speciesId2",
                                  "species_scientificName" to "Species 2",
                              ),
                          ),
                      "totalQuantity" to number(2 + 4 + 8 + 16 + 32 + 64 + 1024 + 2048 + 4096),
                      "totalSpecies" to number(2),
                  ),
                  mapOf(
                      "facility_id" to "$facilityId2",
                      "facility_name" to "Other Nursery",
                      "germinatingQuantity" to number(64),
                      "hardeningOffQuantity" to number(512),
                      "activeGrowthQuantity" to number(128),
                      "readyQuantity" to number(256),
                      "facilityInventories" to
                          listOf(
                              mapOf(
                                  "species_id" to "$speciesId1",
                                  "species_scientificName" to "Species 1",
                              ),
                          ),
                      "totalQuantity" to number(128 + 256 + 512),
                      "totalSpecies" to number(2),
                  ),
              ),
          ),
          results,
      )
    }

    @Test
    fun `facility inventories table can be searched by facility`() {
      val prefix = SearchFieldPrefix(root = searchTables.facilityInventories)
      val results =
          searchService.search(
              prefix,
              listOf(
                  prefix.resolve("species_id"),
                  prefix.resolve("facility_id"),
                  prefix.resolve("facility_name"),
                  prefix.resolve("germinatingQuantity"),
                  prefix.resolve("hardeningOffQuantity"),
                  prefix.resolve("activeGrowthQuantity"),
                  prefix.resolve("readyQuantity"),
                  prefix.resolve("totalQuantity"),
              ),
              mapOf(prefix to FieldNode(prefix.resolve("facility_id"), listOf("$facilityId2"))),
          )

      assertEquals(
          SearchResults(
              listOf(
                  mapOf(
                      "species_id" to "$speciesId1",
                      "facility_id" to "$facilityId2",
                      "facility_name" to "Other Nursery",
                      "germinatingQuantity" to number(64),
                      "hardeningOffQuantity" to number(512),
                      "activeGrowthQuantity" to number(128),
                      "readyQuantity" to number(256),
                      "totalQuantity" to number(128 + 256 + 512),
                  ),
              ),
          ),
          results,
      )
    }

    @Test
    fun `batches table returns correct totals`() {
      insertNurseryWithdrawal(facilityId = facilityId)
      insertBatchWithdrawal(
          batchId = batchId1,
          germinatingQuantityWithdrawn = 512,
          activeGrowthQuantityWithdrawn = 1024,
          readyQuantityWithdrawn = 2048,
          hardeningOffQuantityWithdrawn = 4096,
      )
      insertBatchWithdrawal(
          batchId = batchId2,
          germinatingQuantityWithdrawn = 4096,
          activeGrowthQuantityWithdrawn = 8192,
          readyQuantityWithdrawn = 16384,
          hardeningOffQuantityWithdrawn = 32768,
      )

      insertNurseryWithdrawal(facilityId = facilityId)
      insertBatchWithdrawal(
          batchId = batchId2,
          germinatingQuantityWithdrawn = 32768,
          activeGrowthQuantityWithdrawn = 65536,
          readyQuantityWithdrawn = 131072,
          hardeningOffQuantityWithdrawn = 262144,
      )
      insertBatchWithdrawal(
          batchId =
              batchId4, // different species in same withdrawal; shouldn't be included in total
          germinatingQuantityWithdrawn = 262144,
          activeGrowthQuantityWithdrawn = 524288,
          readyQuantityWithdrawn = 1048576,
          hardeningOffQuantityWithdrawn = 2097152,
      )

      val prefix = SearchFieldPrefix(root = searchTables.batches)
      val results =
          searchService.search(
              prefix,
              listOf(
                  prefix.resolve("id"),
                  prefix.resolve("batchNumber"),
                  prefix.resolve("germinatingQuantity"),
                  prefix.resolve("hardeningOffQuantity"),
                  prefix.resolve("activeGrowthQuantity"),
                  prefix.resolve("readyQuantity"),
                  prefix.resolve("stageDetails.stage"),
                  prefix.resolve("stageDetails.days"),
                  prefix.resolve("stageDetails.cleared"),
                  prefix.resolve("stageDetails.quantity"),
                  prefix.resolve("totalQuantity"),
                  prefix.resolve("totalQuantityWithdrawn"),
                  prefix.resolve("facility_name"),
                  prefix.resolve("addedDate"),
                  prefix.resolve("germinationStartedDate"),
                  prefix.resolve("readyByDate"),
                  prefix.resolve("seedsSownDate"),
                  prefix.resolve("subLocations.subLocation_id"),
                  prefix.resolve("version"),
              ),
              mapOf(prefix to FieldNode(prefix.resolve("species_id"), listOf("$speciesId1"))),
          )

      assertEquals(
          SearchResults(
              listOf(
                  mapOf(
                      "id" to "$batchId1",
                      "batchNumber" to "1",
                      "germinatingQuantity" to number(1),
                      "hardeningOffQuantity" to number(8),
                      "activeGrowthQuantity" to number(2),
                      "readyQuantity" to number(4),
                      "stageDetails" to
                          listOf(
                              mapOf(
                                  "stage" to "Germinating",
                                  "days" to number(2),
                                  "cleared" to "false",
                                  "quantity" to number(1),
                              ),
                              mapOf(
                                  "stage" to "Active Growth",
                                  "days" to number(0),
                                  "cleared" to "false",
                                  "quantity" to number(2),
                              ),
                              mapOf(
                                  "stage" to "Hardening Off",
                                  "cleared" to "true",
                                  "quantity" to number(8),
                              ),
                              mapOf(
                                  "stage" to "Ready",
                                  "days" to number(3),
                                  "cleared" to "false",
                                  "quantity" to number(4),
                              ),
                          ),
                      "totalQuantity" to number(2 + 4 + 8),
                      "totalQuantityWithdrawn" to number(1024 + 2048 + 4096),
                      "facility_name" to "Nursery",
                      "addedDate" to "2021-03-04",
                      "subLocations" to
                          listOf(
                              mapOf(
                                  "subLocation_id" to "$subLocationId",
                              ),
                          ),
                      "version" to number(1),
                  ),
                  mapOf(
                      "id" to "$batchId2",
                      "batchNumber" to "2",
                      "germinatingQuantity" to number(8),
                      "hardeningOffQuantity" to number(64),
                      "activeGrowthQuantity" to number(16),
                      "readyQuantity" to number(32),
                      "stageDetails" to
                          listOf(
                              mapOf(
                                  "stage" to "Germinating",
                                  "quantity" to number(8),
                              ),
                              mapOf(
                                  "stage" to "Active Growth",
                                  "quantity" to number(16),
                              ),
                              mapOf(
                                  "stage" to "Hardening Off",
                                  "quantity" to number(64),
                              ),
                              mapOf(
                                  "stage" to "Ready",
                                  "quantity" to number(32),
                              ),
                          ),
                      "totalQuantity" to number(16 + 32 + 64),
                      "totalQuantityWithdrawn" to
                          number(8192 + 16384 + 32768 + 65536 + 131072 + 262144),
                      "facility_name" to "Nursery",
                      "addedDate" to "2022-09-02",
                      "version" to number(2),
                  ),
                  mapOf(
                      "id" to "$batchId3",
                      "batchNumber" to "3",
                      "germinatingQuantity" to number(64),
                      "hardeningOffQuantity" to number(512),
                      "activeGrowthQuantity" to number(128),
                      "readyQuantity" to number(256),
                      "stageDetails" to
                          listOf(
                              mapOf(
                                  "stage" to "Germinating",
                                  "quantity" to number(64),
                              ),
                              mapOf(
                                  "stage" to "Active Growth",
                                  "quantity" to number(128),
                              ),
                              mapOf(
                                  "stage" to "Hardening Off",
                                  "quantity" to number(512),
                              ),
                              mapOf(
                                  "stage" to "Ready",
                                  "quantity" to number(256),
                              ),
                          ),
                      "totalQuantity" to number(128 + 256 + 512),
                      "totalQuantityWithdrawn" to number(0),
                      "facility_name" to "Other Nursery",
                      "addedDate" to "2022-09-03",
                      "germinationStartedDate" to "2022-09-15",
                      "readyByDate" to "2022-10-02",
                      "seedsSownDate" to "2022-09-10",
                      "version" to number(1),
                  ),
              ),
          ),
          results,
      )
    }

    @Test
    fun `can search for batches without projects`() {
      insertProject(name = "Project")
      batchesDao.update(batchesDao.findAll().map { it.copy(projectId = inserted.projectId) })
      val nonProjectBatchId = insertBatch(facilityId = facilityId)

      val prefix = SearchFieldPrefix(root = searchTables.batches)
      val results =
          searchService.search(
              prefix,
              listOf(
                  prefix.resolve("id"),
                  prefix.resolve("project_name"),
              ),
              mapOf(
                  prefix to
                      AndNode(
                          listOf(
                              FieldNode(
                                  prefix.resolve("facility_organization_id"),
                                  listOf("$organizationId"),
                              ),
                              FieldNode(prefix.resolve("project_id"), listOf(null)),
                          ),
                      ),
              ),
          )

      assertEquals(
          SearchResults(
              listOf(
                  mapOf(
                      "id" to "$nonProjectBatchId",
                  ),
              ),
          ),
          results,
      )
    }

    @Test
    fun `can search for both source and destination batch projects`() {
      val projectId1 = insertProject(name = "Project 1")
      val projectId2 = insertProject(name = "Project 2")
      val projectId3 = insertProject(name = "Project 3")
      val project1Batch =
          insertBatch(
              facilityId = facilityId,
              germinatingQuantity = 1,
              speciesId = speciesId1,
              projectId = projectId1,
          )
      val project2Batch =
          insertBatch(
              facilityId = facilityId2,
              germinatingQuantity = 1,
              speciesId = speciesId1,
              projectId = projectId2,
          )
      insertBatch(
          facilityId = facilityId,
          germinatingQuantity = 1,
          speciesId = speciesId1,
          projectId = projectId3,
      )
      val withdrawalId =
          insertNurseryWithdrawal(
              facilityId = facilityId,
              purpose = WithdrawalPurpose.NurseryTransfer,
              destinationFacilityId = facilityId2,
              withdrawnDate = LocalDate.of(2021, 1, 1),
          )
      insertBatchWithdrawal(
          batchId = project1Batch,
          destinationBatchId = project2Batch,
          germinatingQuantityWithdrawn = 1,
      )

      val prefix = SearchFieldPrefix(root = searchTables.nurseryWithdrawals)
      val fields =
          listOf(
                  "id",
                  "batchWithdrawals.batch.project_name",
                  "batchWithdrawals.destinationBatch.project_name",
              )
              .map { prefix.resolve(it) }
      val filter =
          OrNode(
              listOf(
                  FieldNode(
                      prefix.resolve("batchWithdrawals.batch.project_name"),
                      listOf("Project 2"),
                  ),
                  FieldNode(
                      prefix.resolve("batchWithdrawals.destinationBatch.project_name"),
                      listOf("Project 2"),
                  ),
              ),
          )
      val orderBy = listOf(SearchSortField(prefix.resolve("id")))

      val expected =
          SearchResults(
              listOf(
                  mapOf(
                      "id" to "$withdrawalId",
                      "batchWithdrawals" to
                          listOf(
                              mapOf(
                                  "batch" to mapOf("project_name" to "Project 1"),
                                  "destinationBatch" to mapOf("project_name" to "Project 2"),
                              ),
                          ),
                  ),
              ),
          )

      val actual = searchService.search(prefix, fields, mapOf(prefix to filter), orderBy)

      assertJsonEquals(expected, actual)
    }

    @Test
    fun `withdrawals expose custom purposes`() {
      val salePurposeId =
          insertWithdrawalCustomPurpose(name = "Sále", organizationId = organizationId)
      val giftPurposeId =
          insertWithdrawalCustomPurpose(name = "Gift", organizationId = organizationId)
      val saleWithdrawalId =
          insertNurseryWithdrawal(customPurposeId = salePurposeId, facilityId = facilityId)
      insertBatchWithdrawal(batchId = batchId1, germinatingQuantityWithdrawn = 1)
      insertNurseryWithdrawal(customPurposeId = giftPurposeId, facilityId = facilityId)
      insertNurseryWithdrawal(facilityId = facilityId, purpose = WithdrawalPurpose.Dead)

      val prefix = SearchFieldPrefix(root = searchTables.nurseryWithdrawals)
      val fields = listOf("id", "customPurpose").map { prefix.resolve(it) }
      val saleResult =
          SearchResults(listOf(mapOf("id" to "$saleWithdrawalId", "customPurpose" to "Sále")))

      assertAll(
          *listOf(
                  FieldNode(
                      prefix.resolve("customPurpose"),
                      listOf("SALE"),
                      SearchFilterType.Exact,
                  ),
                  FieldNode(
                      prefix.resolve("customPurpose"),
                      listOf("sale"),
                      SearchFilterType.Fuzzy,
                  ),
                  FieldNode(prefix.resolve("customPurpose"), listOf("S"), SearchFilterType.Fuzzy),
              )
              .map { filter ->
                {
                  assertEquals(
                      saleResult,
                      searchService.search(prefix, fields, mapOf(prefix to filter)),
                      "Custom purpose filter $filter",
                  )
                }
              }
              .toTypedArray(),
      )
    }

    @Test
    fun `withdrawals include correct calculated values`() {
      insertPlantingSite()
      insertStratum()
      val facility1Species1BatchId = batchId1
      val facility1Species2BatchId = batchId4
      val facility2Species2BatchId =
          insertBatch(
              facilityId = facilityId2,
              germinatingQuantity = 1,
              activeGrowthQuantity = 2,
              readyQuantity = 4,
              speciesId = speciesId2,
          )

      val nurseryTransferWithdrawalId =
          insertNurseryWithdrawal(
              facilityId = facilityId,
              purpose = WithdrawalPurpose.NurseryTransfer,
              destinationFacilityId = facilityId2,
              withdrawnDate = LocalDate.of(2021, 1, 1),
          )

      insertBatchWithdrawal(
          batchId = facility1Species1BatchId,
          destinationBatchId = batchId3,
          readyQuantityWithdrawn = 1,
          hardeningOffQuantityWithdrawn = 3,
      )
      insertBatchWithdrawal(
          batchId = facility1Species2BatchId,
          destinationBatchId = facility2Species2BatchId,
          activeGrowthQuantityWithdrawn = 2,
      )

      val otherWithdrawalId =
          insertNurseryWithdrawal(facilityId = facilityId, withdrawnDate = LocalDate.of(2022, 2, 2))

      insertBatchWithdrawal(
          batchId = facility1Species1BatchId,
          readyQuantityWithdrawn = 4,
      )

      val plantingSeasonId1 = insertPlantingSeason()
      val scheduledPlantingDateId = insertPlantingSeasonScheduledDate()
      insertPlantingDateRequest(notes = "some notes")
      val outplantWithdrawalId =
          insertNurseryWithdrawal(
              facilityId = facilityId,
              purpose = WithdrawalPurpose.OutPlant,
              withdrawnDate = LocalDate.of(2023, 3, 3),
              plantingSeasonId = plantingSeasonId1,
              scheduledPlantingDateRequestId = scheduledPlantingDateId,
          )

      insertBatchWithdrawal(
          batchId = facility1Species1BatchId,
          readyQuantityWithdrawn = 8,
      )
      insertBatchWithdrawal(
          batchId = facility1Species2BatchId,
          readyQuantityWithdrawn = 16,
      )

      val deliveryId = insertDelivery()
      insertSubstratum()
      insertPlanting(numPlants = 8, speciesId = speciesId1)
      insertPlanting(numPlants = 16, speciesId = speciesId2)
      insertPlanting(
          numPlants = -1,
          plantingTypeId = PlantingType.ReassignmentFrom,
          speciesId = speciesId1,
      )
      insertPlanting(
          numPlants = -3,
          plantingTypeId = PlantingType.ReassignmentFrom,
          speciesId = speciesId2,
      )

      insertSubstratum()
      insertPlanting(
          numPlants = 1,
          plantingTypeId = PlantingType.ReassignmentTo,
          speciesId = speciesId1,
      )

      insertStratum()
      insertSubstratum()
      insertPlanting(
          numPlants = 3,
          plantingTypeId = PlantingType.ReassignmentTo,
          speciesId = speciesId2,
      )

      // Withdrawal for another organization shouldn't be visible.
      insertOrganization()
      insertFacility()
      insertNurseryWithdrawal()

      val prefix = SearchFieldPrefix(root = searchTables.nurseryWithdrawals)
      val fields =
          listOf(
                  "batchWithdrawals.batch_species_scientificName",
                  "deliveries.id",
                  "destinationFacilityId",
                  "destinationName",
                  "facility_name",
                  "hasReassignments",
                  "id",
                  "stratumNames",
                  "substratumShortNames",
                  "substratumNames",
                  "plantingSeason_name",
                  "plantingDateRequest_notes",
                  "purpose",
                  "totalWithdrawn",
                  "withdrawnDate",
              )
              .map { prefix.resolve(it) }
      val orderBy =
          listOf(
              SearchSortField(prefix.resolve("id")),
              SearchSortField(prefix.resolve("batchWithdrawals.batch_species_scientificName")),
          )

      val expected =
          SearchResults(
              listOf(
                  mapOf(
                      "batchWithdrawals" to
                          listOf(
                              mapOf(
                                  "batch_species_scientificName" to "Species 1",
                              ),
                              mapOf(
                                  "batch_species_scientificName" to "Species 2",
                              ),
                          ),
                      "destinationFacilityId" to "$facilityId2",
                      "destinationName" to "Other Nursery",
                      "facility_name" to "Nursery",
                      "hasReassignments" to "false",
                      "id" to "$nurseryTransferWithdrawalId",
                      "purpose" to WithdrawalPurpose.NurseryTransfer.getDisplayName(Locale.ENGLISH),
                      "totalWithdrawn" to number(6),
                      "withdrawnDate" to "2021-01-01",
                  ),
                  mapOf(
                      "batchWithdrawals" to
                          listOf(
                              mapOf(
                                  "batch_species_scientificName" to "Species 1",
                              ),
                          ),
                      "facility_name" to "Nursery",
                      "hasReassignments" to "false",
                      "id" to "$otherWithdrawalId",
                      "purpose" to WithdrawalPurpose.Other.getDisplayName(Locale.ENGLISH),
                      "totalWithdrawn" to number(4),
                      "withdrawnDate" to "2022-02-02",
                  ),
                  mapOf(
                      "batchWithdrawals" to
                          listOf(
                              mapOf(
                                  "batch_species_scientificName" to "Species 1",
                              ),
                              mapOf(
                                  "batch_species_scientificName" to "Species 2",
                              ),
                          ),
                      "deliveries" to
                          listOf(
                              mapOf("id" to "$deliveryId"),
                          ),
                      "destinationName" to "Site 1",
                      "facility_name" to "Nursery",
                      "hasReassignments" to "true",
                      "id" to "$outplantWithdrawalId",
                      "stratumNames" to "S1 (S1, S2)",
                      "substratumNames" to "S1-1 (S1-2, S2-3)",
                      "substratumShortNames" to "1 (2, 3)",
                      "plantingSeason_name" to "Season 1",
                      "plantingDateRequest_notes" to "some notes",
                      "purpose" to WithdrawalPurpose.OutPlant.getDisplayName(Locale.ENGLISH),
                      "totalWithdrawn" to number(24),
                      "withdrawnDate" to "2023-03-03",
                  ),
              ),
          )

      val actual = searchService.search(prefix, fields, mapOf(prefix to NoConditionNode()), orderBy)

      assertJsonEquals(expected, actual)
    }

    @Test
    fun `withdrawals show only the first stratum name when reassignments were in the same stratum`() {
      insertPlantingSite()
      insertStratum()
      val facility1Species1BatchId = batchId1

      val nurseryTransferWithdrawalId =
          insertNurseryWithdrawal(
              facilityId = facilityId,
              purpose = WithdrawalPurpose.NurseryTransfer,
              destinationFacilityId = facilityId2,
              withdrawnDate = LocalDate.of(2021, 1, 1),
          )

      insertBatchWithdrawal(
          batchId = facility1Species1BatchId,
          destinationBatchId = batchId3,
          readyQuantityWithdrawn = 1,
          hardeningOffQuantityWithdrawn = 3,
      )

      //      insertBatchWithdrawal(
      //          batchId = facility1Species1BatchId,
      //          readyQuantityWithdrawn = 4,
      //      )

      val outplantWithdrawalId =
          insertNurseryWithdrawal(
              facilityId = facilityId,
              purpose = WithdrawalPurpose.OutPlant,
              withdrawnDate = LocalDate.of(2023, 3, 3),
          )

      insertBatchWithdrawal(
          batchId = facility1Species1BatchId,
          readyQuantityWithdrawn = 8,
      )

      val deliveryId = insertDelivery()
      insertSubstratum()
      insertPlanting(numPlants = 8, speciesId = speciesId1)
      insertPlanting(numPlants = 16, speciesId = speciesId2)
      insertPlanting(
          numPlants = -1,
          plantingTypeId = PlantingType.ReassignmentFrom,
          speciesId = speciesId1,
      )
      insertPlanting(
          numPlants = -3,
          plantingTypeId = PlantingType.ReassignmentFrom,
          speciesId = speciesId2,
      )

      insertSubstratum()
      insertPlanting(
          numPlants = 1,
          plantingTypeId = PlantingType.ReassignmentTo,
          speciesId = speciesId1,
      )

      val prefix = SearchFieldPrefix(root = searchTables.nurseryWithdrawals)
      val fields =
          listOf(
                  "batchWithdrawals.batch_species_scientificName",
                  "delivery_id",
                  "destinationFacilityId",
                  "destinationName",
                  "facility_name",
                  "hasReassignments",
                  "id",
                  "stratumNames",
                  "substratumShortNames",
                  "substratumNames",
                  "purpose",
                  "totalWithdrawn",
                  "withdrawnDate",
              )
              .map { prefix.resolve(it) }
      val orderBy =
          listOf(
              SearchSortField(prefix.resolve("id")),
              SearchSortField(prefix.resolve("batchWithdrawals.batch_species_scientificName")),
          )

      val expected =
          SearchResults(
              listOf(
                  mapOf(
                      "batchWithdrawals" to
                          listOf(
                              mapOf(
                                  "batch_species_scientificName" to "Species 1",
                              ),
                          ),
                      "destinationFacilityId" to "$facilityId2",
                      "destinationName" to "Other Nursery",
                      "facility_name" to "Nursery",
                      "hasReassignments" to "false",
                      "id" to "$nurseryTransferWithdrawalId",
                      "purpose" to WithdrawalPurpose.NurseryTransfer.getDisplayName(Locale.ENGLISH),
                      "totalWithdrawn" to number(4),
                      "withdrawnDate" to "2021-01-01",
                  ),
                  mapOf(
                      "batchWithdrawals" to
                          listOf(
                              mapOf(
                                  "batch_species_scientificName" to "Species 1",
                              ),
                          ),
                      "delivery_id" to "$deliveryId",
                      "destinationName" to "Site 1",
                      "facility_name" to "Nursery",
                      "hasReassignments" to "true",
                      "id" to "$outplantWithdrawalId",
                      "stratumNames" to "S1",
                      "substratumNames" to "S1-1 (S1-2)",
                      "substratumShortNames" to "1 (2)",
                      "purpose" to WithdrawalPurpose.OutPlant.getDisplayName(Locale.ENGLISH),
                      "totalWithdrawn" to number(8),
                      "withdrawnDate" to "2023-03-03",
                  ),
              ),
          )

      val actual = searchService.search(prefix, fields, mapOf(prefix to NoConditionNode()), orderBy)

      assertJsonEquals(expected, actual)
    }

    @Test
    fun `undo relationships can be queried from both directions`() {
      insertBatch()
      val withdrawalId =
          insertNurseryWithdrawal(
              facilityId = facilityId,
              withdrawnDate = LocalDate.of(2024, 1, 15),
          )
      insertBatchWithdrawal(germinatingQuantityWithdrawn = 1)
      val undoWithdrawalId =
          insertNurseryWithdrawal(
              facilityId = facilityId,
              purpose = WithdrawalPurpose.Undo,
              undoesWithdrawalId = withdrawalId,
              withdrawnDate = LocalDate.of(2024, 2, 5),
          )
      insertBatchWithdrawal(germinatingQuantityWithdrawn = -1)

      val prefix = SearchFieldPrefix(searchTables.nurseryWithdrawals)
      val fields =
          listOf(
                  "id",
                  "totalWithdrawn",
                  "undoesWithdrawalDate",
                  "undoesWithdrawalId",
                  "undoneByWithdrawalDate",
                  "undoneByWithdrawalId",
              )
              .map { prefix.resolve(it) }

      val orderBy = listOf(SearchSortField(prefix.resolve("id")))

      val expected =
          SearchResults(
              listOf(
                  mapOf(
                      "id" to "$withdrawalId",
                      "totalWithdrawn" to "1",
                      "undoneByWithdrawalDate" to "2024-02-05",
                      "undoneByWithdrawalId" to "$undoWithdrawalId",
                  ),
                  mapOf(
                      "id" to "$undoWithdrawalId",
                      "totalWithdrawn" to "-1",
                      "undoesWithdrawalDate" to "2024-01-15",
                      "undoesWithdrawalId" to "$withdrawalId",
                  ),
              ),
          )

      val actual = searchService.search(prefix, fields, mapOf(prefix to NoConditionNode()), orderBy)

      assertJsonEquals(expected, actual)
    }

    @Test
    fun `withdrawal delivery resolves the original delivery when a withdrawal spans two sites`() {
      insertBatch()
      val withdrawalId =
          insertNurseryWithdrawal(
              facilityId = facilityId,
              purpose = WithdrawalPurpose.OutPlant,
              withdrawnDate = LocalDate.of(2024, 1, 15),
          )
      insertBatchWithdrawal(readyQuantityWithdrawn = 1)

      val originPlantingSiteId = insertPlantingSite()
      val deliveryId =
          insertDelivery(plantingSiteId = originPlantingSiteId, withdrawalId = withdrawalId)
      insertPlantingSite()
      insertDelivery(reassignedFromDeliveryId = deliveryId)

      val prefix = SearchFieldPrefix(searchTables.nurseryWithdrawals)
      val fields = listOf("id", "delivery_id").map { prefix.resolve(it) }
      val orderBy = listOf(SearchSortField(prefix.resolve("id")))

      val expected =
          SearchResults(listOf(mapOf("id" to "$withdrawalId", "delivery_id" to "$deliveryId")))

      val actual = searchService.search(prefix, fields, mapOf(prefix to NoConditionNode()), orderBy)

      assertJsonEquals(expected, actual)
    }

    @Test
    fun `species projects table returns projects for nonempty batches`() {
      val projectId1 = insertProject(name = "Project 1")
      val projectId2 = insertProject(name = "Project 2")
      val projectId3 = insertProject(name = "Project 3")
      val projectIdWithOtherSpecies = insertProject(name = "Other Species")
      val projectIdWithEmptyBatch = insertProject(name = "Empty Project")

      // Two batches in project 1 to check that projects are distinct
      insertBatch(germinatingQuantity = 1, speciesId = speciesId1, projectId = projectId1)
      insertBatch(germinatingQuantity = 1, speciesId = speciesId1, projectId = projectId1)
      insertBatch(activeGrowthQuantity = 1, speciesId = speciesId1, projectId = projectId2)
      insertBatch(readyQuantity = 1, speciesId = speciesId1, projectId = projectId3)

      insertBatch(readyQuantity = 1, speciesId = speciesId2, projectId = projectIdWithOtherSpecies)
      insertBatch(speciesId = speciesId1, projectId = projectIdWithEmptyBatch)

      val prefix = SearchFieldPrefix(root = searchTables.nurserySpeciesProjects)
      val fields = listOf(prefix.resolve("project_name"))
      val orderBy = listOf(SearchSortField(prefix.resolve("project_name")))

      val expected =
          SearchResults(
              listOf(
                  mapOf("project_name" to "Project 1"),
                  mapOf("project_name" to "Project 2"),
                  mapOf("project_name" to "Project 3"),
              ),
          )

      val actual =
          searchService.search(
              prefix,
              fields,
              mapOf(prefix to FieldNode(prefix.resolve("species_id"), listOf("$speciesId1"))),
              orderBy,
          )

      assertJsonEquals(expected, actual)
    }

    @Test
    fun `species projects table does not include batches without projects`() {
      val prefix = SearchFieldPrefix(root = searchTables.species)
      val fields =
          listOf(
                  "id",
                  "nurseryProjects.project_id",
              )
              .map { prefix.resolve(it) }
      val orderBy = listOf(SearchSortField(prefix.resolve("id")))

      val expected =
          SearchResults(
              listOf(
                  mapOf("id" to "$speciesId1"),
                  mapOf("id" to "$speciesId2"),
              ),
          )

      val actual =
          searchService.search(
              prefix,
              fields,
              mapOf(
                  prefix to FieldNode(prefix.resolve("organization_id"), listOf("$organizationId")),
              ),
              orderBy,
          )

      assertJsonEquals(expected, actual)
    }
  }

  @Nested
  inner class WithdrawalPhotos {
    private val capturedTime1 = LocalDateTime.of(2024, 1, 15, 10, 30, 45)
    private val capturedTime2 = LocalDateTime.of(2024, 6, 1, 14, 0, 0)
    private val capturedTime3 = LocalDateTime.of(2024, 11, 20, 8, 15, 30)

    private lateinit var withdrawalId: WithdrawalId

    @BeforeEach
    fun setUpPhotos() {
      every { user.organizationRoles } returns mapOf(organizationId to Role.Manager)

      insertSpecies()
      insertBatch()
      withdrawalId =
          insertNurseryWithdrawal(
              facilityId = facilityId,
              purpose = WithdrawalPurpose.OutPlant,
              withdrawnDate = LocalDate.of(2024, 1, 1),
          )
    }

    @Test
    fun `can query photo fields including columns reached via the files implicit join`() {
      val fileId = insertFile(capturedLocalTime = capturedTime1, geolocation = point(12, 34))
      insertNurseryWithdrawalPhoto()

      val prefix = SearchFieldPrefix(root = searchTables.nurseryWithdrawalPhotos)
      val fields =
          listOf(
                  "fileId",
                  "capturedLocalTime",
                  "gpsCoordinate",
                  "withdrawal.id",
                  "withdrawal.purpose",
              )
              .map { prefix.resolve(it) }

      val expected =
          SearchResults(
              listOf(
                  mapOf(
                      "fileId" to "$fileId",
                      "capturedLocalTime" to "2024-01-15T10:30:45",
                      "gpsCoordinate" to """{"type":"Point","coordinates":[12,34]}""",
                      "withdrawal" to
                          mapOf(
                              "id" to "$withdrawalId",
                              "purpose" to
                                  WithdrawalPurpose.OutPlant.getDisplayName(Locale.ENGLISH),
                          ),
                  ),
              ),
          )

      val actual = searchService.search(prefix, fields, mapOf(prefix to NoConditionNode()))

      assertJsonEquals(expected, actual)
    }

    @Test
    fun `can query photos as a sublist of withdrawals`() {
      val fileId1 = insertFile(capturedLocalTime = capturedTime1)
      insertNurseryWithdrawalPhoto()
      val fileId2 = insertFile(capturedLocalTime = capturedTime2)
      insertNurseryWithdrawalPhoto()

      val prefix = SearchFieldPrefix(root = searchTables.nurseryWithdrawals)
      val fields =
          listOf("id", "photos.fileId", "photos.capturedLocalTime").map { prefix.resolve(it) }
      val orderBy =
          listOf(
              SearchSortField(prefix.resolve("id")),
              SearchSortField(prefix.resolve("photos.fileId")),
          )

      val expected =
          SearchResults(
              listOf(
                  mapOf(
                      "id" to "$withdrawalId",
                      "photos" to
                          listOf(
                              mapOf(
                                  "fileId" to "$fileId1",
                                  "capturedLocalTime" to "2024-01-15T10:30:45",
                              ),
                              mapOf(
                                  "fileId" to "$fileId2",
                                  "capturedLocalTime" to "2024-06-01T14:00:00",
                              ),
                          ),
                  ),
              ),
          )

      val actual = searchService.search(prefix, fields, mapOf(prefix to NoConditionNode()), orderBy)

      assertJsonEquals(expected, actual)
    }

    @Test
    fun `can filter photos by exact capturedLocalTime`() {
      insertFile(capturedLocalTime = capturedTime1)
      insertNurseryWithdrawalPhoto()
      val matchingFileId = insertFile(capturedLocalTime = capturedTime2)
      insertNurseryWithdrawalPhoto()
      insertFile(capturedLocalTime = capturedTime3)
      insertNurseryWithdrawalPhoto()

      val prefix = SearchFieldPrefix(root = searchTables.nurseryWithdrawalPhotos)
      val fields = listOf(prefix.resolve("fileId"))
      val filter = FieldNode(prefix.resolve("capturedLocalTime"), listOf(capturedTime2.toString()))

      val actual = searchService.search(prefix, fields, mapOf(prefix to filter))

      assertJsonEquals(SearchResults(listOf(mapOf("fileId" to "$matchingFileId"))), actual)
    }

    @Test
    fun `can filter photos by capturedLocalTime range`() {
      insertFile(capturedLocalTime = capturedTime1)
      insertNurseryWithdrawalPhoto()
      val middleFileId = insertFile(capturedLocalTime = capturedTime2)
      insertNurseryWithdrawalPhoto()
      insertFile(capturedLocalTime = capturedTime3)
      insertNurseryWithdrawalPhoto()

      val prefix = SearchFieldPrefix(root = searchTables.nurseryWithdrawalPhotos)
      val fields = listOf(prefix.resolve("fileId"))
      val filter =
          FieldNode(
              prefix.resolve("capturedLocalTime"),
              listOf("2024-03-01T00:00:00", "2024-09-01T00:00:00"),
              SearchFilterType.Range,
          )

      val actual = searchService.search(prefix, fields, mapOf(prefix to filter))

      assertJsonEquals(SearchResults(listOf(mapOf("fileId" to "$middleFileId"))), actual)
    }

    @Test
    fun `rejects unsupported filter types on capturedLocalTime`() {
      insertFile(capturedLocalTime = capturedTime1)
      insertNurseryWithdrawalPhoto()

      val prefix = SearchFieldPrefix(root = searchTables.nurseryWithdrawalPhotos)
      val fields = listOf(prefix.resolve("fileId"))
      val fuzzyFilter =
          FieldNode(
              prefix.resolve("capturedLocalTime"),
              listOf(capturedTime1.toString()),
              SearchFilterType.Fuzzy,
          )

      assertThrows<IllegalArgumentException> {
        searchService.search(prefix, fields, mapOf(prefix to fuzzyFilter))
      }
    }

    @Test
    fun `photos from other organizations are not visible`() {
      val ownFileId = insertFile(capturedLocalTime = capturedTime1)
      insertNurseryWithdrawalPhoto()

      insertOrganization()
      insertFacility(type = FacilityType.Nursery)
      insertSpecies()
      insertBatch()
      insertNurseryWithdrawal(purpose = WithdrawalPurpose.OutPlant)
      insertFile(capturedLocalTime = capturedTime2)
      insertNurseryWithdrawalPhoto()

      val prefix = SearchFieldPrefix(root = searchTables.nurseryWithdrawalPhotos)
      val fields = listOf(prefix.resolve("fileId"))

      val actual = searchService.search(prefix, fields, mapOf(prefix to NoConditionNode()))

      assertJsonEquals(SearchResults(listOf(mapOf("fileId" to "$ownFileId"))), actual)
      assertEquals(
          2,
          withdrawalPhotosDao.findAll().size,
          "Both photos should be persisted; visibility filters at query time, not insert time",
      )
    }
  }

  /**
   * Renders a number using English formatting rules to match the search API's rendering of numeric
   * fields. 1024 becomes "1,024".
   */
  private fun number(value: Int) = numberFormat.format(value)
}
