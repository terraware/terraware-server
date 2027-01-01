package com.terraformation.backend.tracking

import com.terraformation.backend.RunsAsUser
import com.terraformation.backend.assertJsonEquals
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.default_schema.FacilityType
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.nursery.WithdrawalPurpose
import com.terraformation.backend.db.tracking.BiomassForestType
import com.terraformation.backend.db.tracking.MangroveTide
import com.terraformation.backend.db.tracking.ObservableCondition
import com.terraformation.backend.db.tracking.ObservationPlotPosition
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantOrigin
import com.terraformation.backend.db.tracking.PlantingDateRequestStatus
import com.terraformation.backend.db.tracking.PlantingSeasonStatus
import com.terraformation.backend.db.tracking.PlantingType
import com.terraformation.backend.db.tracking.SoilType
import com.terraformation.backend.db.tracking.TreeGrowthForm
import com.terraformation.backend.mockUser
import com.terraformation.backend.multiPolygon
import com.terraformation.backend.point
import com.terraformation.backend.polygon
import com.terraformation.backend.search.AndNode
import com.terraformation.backend.search.FieldNode
import com.terraformation.backend.search.NoConditionNode
import com.terraformation.backend.search.SearchFieldPrefix
import com.terraformation.backend.search.SearchResults
import com.terraformation.backend.search.SearchService
import com.terraformation.backend.search.table.SearchTables
import io.mockk.every
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.locationtech.jts.geom.Geometry

class TrackingSearchTest : DatabaseTest(), RunsAsUser {
  override val user = mockUser()

  private val searchService: SearchService by lazy { SearchService(dslContext) }
  private val searchTables: SearchTables by lazy { SearchTables(clock) }

  @BeforeEach
  fun setUp() {
    val organizationId = insertOrganization()
    insertOrganizationUser()

    every { user.organizationRoles } returns mapOf(organizationId to Role.Contributor)
  }

  @Test
  fun `can search for all fields`() {
    val projectId = insertProject(name = "Project 1", description = "Project 1 description")
    val plantingSiteGeometry = multiPolygon(3.0)
    val exclusionGeometry = multiPolygon(0.5)
    val stratumGeometry = multiPolygon(2.0)
    val substratumGeometry3 = multiPolygon(1.0)
    val substratumGeometry4 = multiPolygon(1.0)
    val monitoringPlotGeometry5 = polygon(5, 6, 7, 8)
    val monitoringPlotGeometry6 = polygon(6, 7, 8, 9)
    val monitoringPlotGeometry7 = polygon(7, 8, 9, 10)
    val monitoringPlotGeometry8 = polygon(8, 9, 10, BigDecimal("11.0123456789"))
    val exteriorPlotGeometry9 = polygon(9, 10, 11, 12)
    val plantingSiteId =
        insertPlantingSite(
            boundary = plantingSiteGeometry,
            countryCode = "CI",
            exclusion = exclusionGeometry,
            projectId = projectId,
        )
    val plantingSiteHistoryId = inserted.plantingSiteHistoryId

    val stratumId2 = insertStratum(boundary = stratumGeometry, name = "S2")
    val stratumHistoryId2 = inserted.stratumHistoryId

    val substratumId3 =
        insertSubstratum(
            boundary = substratumGeometry3,
            name = "3",
            observedTime = Instant.ofEpochSecond(1),
            stableId = "3",
        )
    val substratumHistoryId3 = inserted.substratumHistoryId

    val monitoringPlotId5 = insertMonitoringPlot(boundary = monitoringPlotGeometry5)
    val monitoringPlotHistoryId5 = inserted.monitoringPlotHistoryId

    val monitoringPlotId6 = insertMonitoringPlot(boundary = monitoringPlotGeometry6)
    val monitoringPlotHistoryId6 = inserted.monitoringPlotHistoryId

    val substratumId4 =
        insertSubstratum(
            boundary = substratumGeometry4,
            plantingCompletedTime = Instant.ofEpochSecond(1),
            name = "4",
            stableId = "4",
        )
    val substratumHistoryId4 = inserted.substratumHistoryId

    val monitoringPlotId7 = insertMonitoringPlot(boundary = monitoringPlotGeometry7)
    val monitoringPlotHistoryId7 = inserted.monitoringPlotHistoryId
    val monitoringPlotId8 =
        insertMonitoringPlot(boundary = monitoringPlotGeometry8, sizeMeters = 25)
    val monitoringPlotHistoryId8 = inserted.monitoringPlotHistoryId

    val exteriorPlotId9 =
        insertMonitoringPlot(boundary = exteriorPlotGeometry9, substratumId = null)
    val exteriorPlotHistoryId9 = inserted.monitoringPlotHistoryId

    val speciesId1 = insertSpecies()
    val speciesId2 = insertSpecies()

    val plantingSeasonId1 =
        insertPlantingSeason(
            endDate = LocalDate.of(1970, 2, 15),
            name = "Season 1",
            startDate = LocalDate.of(1970, 1, 1),
            status = PlantingSeasonStatus.Active,
        )
    insertPlantingSeasonSpeciesTarget(quantity = 11)
    insertPlantingSeasonScheduledDate(date = LocalDate.of(1970, 1, 10))
    insertScheduledPlantingDateSpecies(speciesId = speciesId1, quantity = 12)
    insertScheduledPlantingDateSpecies(speciesId = speciesId2, quantity = 13)
    insertPlantingSeasonScheduledDate(date = LocalDate.of(1970, 1, 20))
    insertScheduledPlantingDateSpecies(
        speciesId = speciesId1,
        substratumId = substratumId3,
        quantity = 14,
    )
    insertPlantingSeasonAllocatedSpecies(speciesId = speciesId1, quantity = 15)
    insertPlantingSeasonAllocatedSpecies(speciesId = speciesId2, quantity = 16)

    val plantingSeasonId2 =
        insertPlantingSeason(
            endDate = LocalDate.of(1970, 6, 5),
            name = "Season 2",
            startDate = LocalDate.of(1970, 3, 1),
            status = PlantingSeasonStatus.Upcoming,
        )
    insertPlantingSeasonSpeciesTarget(quantity = 12)
    insertPlantingSeasonAllocatedSpecies(speciesId = speciesId1, quantity = 17)

    insertPlantingDateRequest(
        date = LocalDate.of(1970, 1, 19),
        notes = "some notes",
        status = PlantingDateRequestStatus.Partial,
    )
    insertPlantingDateRequestSpecies(speciesId = speciesId1, quantity = 18)

    insertPlantingSiteSpeciesTarget(targetPlants = 101)
    insertStratumSpeciesTarget()

    insertFacility(type = FacilityType.Nursery)

    val withdrawalId1 =
        insertNurseryWithdrawal(
            purpose = WithdrawalPurpose.OutPlant,
            plantingSeasonId = plantingSeasonId1,
            scheduledPlantingDateRequestId = inserted.scheduledPlantingDateId,
        )
    val deliveryId1 = insertDelivery(plantingSiteId = plantingSiteId)
    val withdrawalId2 =
        insertNurseryWithdrawal(
            purpose = WithdrawalPurpose.OutPlant,
            plantingSeasonId = plantingSeasonId1,
        )

    val plantingId1 =
        insertPlanting(
            numPlants = 1,
            substratumId = substratumId3,
            speciesId = speciesId1,
        )

    val plantingId3 =
        insertPlanting(
            numPlants = -2,
            plantingTypeId = PlantingType.ReassignmentFrom,
            substratumId = substratumId3,
            speciesId = speciesId1,
        )
    val plantingId4 =
        insertPlanting(
            numPlants = 2,
            plantingTypeId = PlantingType.ReassignmentTo,
            substratumId = substratumId4,
            speciesId = speciesId1,
        )
    val plantingId5 =
        insertPlanting(
            numPlants = 8,
            substratumId = substratumId4,
            speciesId = speciesId2,
        )
    val deliveryId2 = insertDelivery(plantingSiteId = plantingSiteId)
    val plantingId2 =
        insertPlanting(
            numPlants = 4,
            substratumId = substratumId3,
            speciesId = speciesId1,
        )

    // These population numbers are arbitrary; we just need them to be unique to test that the
    // searches are querying the right columns from the right tables.
    insertPlantingSitePopulation(plantingSiteId, speciesId1, 2)
    insertPlantingSitePopulation(plantingSiteId, speciesId2, 4)
    insertStratumPopulation(stratumId2, speciesId1, 6)
    insertStratumPopulation(stratumId2, speciesId2, 8)
    insertSubstratumPopulation(substratumId3, speciesId1, 10)
    insertSubstratumPopulation(substratumId4, speciesId1, 12)
    insertSubstratumPopulation(substratumId4, speciesId2, 14)

    val observationId1 =
        insertObservation(
            completedTime = Instant.ofEpochSecond(2),
            createdTime = Instant.ofEpochSecond(1),
            endDate = LocalDate.of(2023, 1, 30),
            plantingSiteId = plantingSiteId,
            startDate = LocalDate.of(2023, 1, 1),
        )
    insertObservationPlot(
        notes = "Plot notes",
        claimedTime = Instant.ofEpochSecond(5),
        completedTime = Instant.ofEpochSecond(6),
        monitoringPlotId = monitoringPlotId5,
        isPermanent = true,
    )
    insertObservationBiomassSpecies(isInvasive = null, isThreatened = null)
    insertRecordedTree(
        monitoringPlotId = monitoringPlotId5,
        treeGrowthForm = null,
        plantOrigin = PlantOrigin.Planted,
        gpsCoordinates = point(1),
    )
    insertObservationPlot(monitoringPlotId = monitoringPlotId6)
    val observationId2 =
        insertObservation(
            plantingSiteId = plantingSiteId,
            startDate = LocalDate.of(2024, 2, 2),
            endDate = LocalDate.of(2024, 2, 28),
        )
    insertObservationPlot(monitoringPlotId = monitoringPlotId5, isPermanent = true)

    val observationId3 =
        insertObservation(
            plantingSiteId = plantingSiteId,
            startDate = LocalDate.of(2025, 2, 1),
            endDate = LocalDate.of(2025, 2, 1),
            observationType = ObservationType.BiomassMeasurements,
            completedTime = Instant.ofEpochSecond(7),
        )
    insertObservationPlot(
        description = "Biomass description",
        isPermanent = false,
        monitoringPlotId = exteriorPlotId9,
        soilAssessment = "Looks like dirt to me",
        soilType = SoilType.LoamySand,
    )
    insertObservationBiomassDetails(
        forestType = BiomassForestType.Mangrove,
        herbaceousCoverPercent = 33,
        monitoringPlotId = exteriorPlotId9,
        ph = BigDecimal("0.8"),
        salinityPpt = BigDecimal(15),
        smallTreesCountHigh = 50,
        smallTreesCountLow = 11,
        tideId = MangroveTide.Low,
        tideTime = Instant.ofEpochSecond(1),
        waterDepthCm = 11,
    )
    insertObservationPlotCondition(condition = ObservableCondition.AnimalDamage)
    insertObservationPlotCondition(condition = ObservableCondition.Pests)
    insertObservationBiomassSpecies(isInvasive = true, scientificName = "Species 2")
    insertRecordedTree(
        boleHeightM = BigDecimal("18.31"),
        description = "Tree description",
        diameterAtBreastHeightCm = BigDecimal("30.1"),
        heightM = BigDecimal("13.1"),
        plantOrigin = PlantOrigin.PreExisting,
        pointOfMeasurementM = BigDecimal("1.3"),
        treeGrowthForm = TreeGrowthForm.Tree,
        treeNumber = 1,
    )
    insertRecordedTree(
        description = "Stem description",
        diameterAtBreastHeightCm = BigDecimal("25.7"),
        heightM = BigDecimal("10.2"),
        pointOfMeasurementM = BigDecimal("1.3"),
        stemNumber = 2,
        treeGrowthForm = TreeGrowthForm.Stem,
        treeNumber = 1,
    )
    insertObservationBiomassQuadratDetails(
        position = ObservationPlotPosition.NorthwestCorner,
    )
    insertObservationBiomassQuadratSpecies(
        abundanceCount = 8,
        biomassSpeciesId = inserted.biomassSpeciesId,
        position = ObservationPlotPosition.NorthwestCorner,
    )

    insertObservationSiteResult(
        observationId = observationId1,
        plantingSiteId = plantingSiteId,
        plantingSiteHistoryId = plantingSiteHistoryId,
        totalLive = 10,
        totalDead = 1,
        totalExisting = 2,
        permanentLive = 5,
        survivalRate = 85,
        survivalRateStdDev = 3,
        plantDensity = 100,
        plantDensityStdDev = 4,
    )
    insertObservationStratumResult(
        observationId = observationId1,
        stratumId = stratumId2,
        stratumHistoryId = stratumHistoryId2,
        totalLive = 11,
        totalDead = 2,
        totalExisting = 3,
        permanentLive = 6,
        survivalRate = 80,
        survivalRateStdDev = 4,
        plantDensity = 110,
        plantDensityStdDev = 5,
        maxTreeDbhCm = BigDecimal("71.5"),
        maxTreeHeightM = BigDecimal("11.5"),
        meanHerbaceousCoverPercent = BigDecimal("32.5"),
        meanTreeDbhCm = BigDecimal("41.05"),
        meanTreeHeightM = BigDecimal("6.55"),
        minTreeDbhCm = BigDecimal("10.2"),
        minTreeHeightM = BigDecimal("1.1"),
        numLargeTrees = 2,
        numPlotsObserved = 2,
        numShrubSpecies = 2,
        numShrubs = 3,
        numTreeSpecies = 3,
        numTrees = 7,
        shrubsPerHectare = BigDecimal("30.25"),
        treesPerHectare = BigDecimal("60.5"),
    )
    insertObservationSubstratumResult(
        observationId = observationId1,
        substratumId = substratumId3,
        substratumHistoryId = substratumHistoryId3,
        totalLive = 7,
        totalDead = 1,
        totalExisting = 2,
        permanentLive = 4,
        survivalRate = 75,
        survivalRateStdDev = 2,
        plantDensity = 90,
        plantDensityStdDev = 3,
    )
    insertObservationPlotResult(
        observationId = observationId1,
        monitoringPlotId = monitoringPlotId5,
        monitoringPlotHistoryId = monitoringPlotHistoryId5,
        totalLive = 5,
        totalDead = 1,
        totalExisting = 1,
        permanentLive = 3,
        survivalRate = 70,
        plantDensity = 80,
        maxTreeDbhCm = BigDecimal("70.5"),
        maxTreeHeightM = BigDecimal("10.5"),
        meanTreeDbhCm = BigDecimal("40.05"),
        meanTreeHeightM = BigDecimal("5.55"),
        minTreeDbhCm = BigDecimal("10.1"),
        minTreeHeightM = BigDecimal("1.2"),
        numLargeTrees = 1,
        numShrubSpecies = 1,
        numShrubs = 2,
        numTreeSpecies = 2,
        numTrees = 4,
        shrubsPerHectare = BigDecimal("20.25"),
        treesPerHectare = BigDecimal("40.5"),
    )

    val expected =
        SearchResults(
            listOf(
                mapOf(
                    "boundary" to postgisRenderGeoJson(plantingSiteGeometry),
                    "country_code" to "CI",
                    "createdTime" to "1970-01-01T00:00:00Z",
                    "deliveries" to
                        listOf(
                            mapOf(
                                "createdTime" to "1970-01-01T00:00:00Z",
                                "id" to "$deliveryId1",
                                "plantings" to
                                    listOf(
                                        mapOf(
                                            "createdTime" to "1970-01-01T00:00:00Z",
                                            "id" to "$plantingId1",
                                            "numPlants" to "1",
                                            "substratum_fullName" to "S2-3",
                                            "species_scientificName" to "Species 1",
                                            "type" to "Delivery",
                                        ),
                                        mapOf(
                                            "createdTime" to "1970-01-01T00:00:00Z",
                                            "id" to "$plantingId3",
                                            "numPlants" to "-2",
                                            "substratum_fullName" to "S2-3",
                                            "species_scientificName" to "Species 1",
                                            "type" to "Reassignment From",
                                        ),
                                        mapOf(
                                            "createdTime" to "1970-01-01T00:00:00Z",
                                            "id" to "$plantingId4",
                                            "numPlants" to "2",
                                            "substratum_fullName" to "S2-4",
                                            "species_scientificName" to "Species 1",
                                            "type" to "Reassignment To",
                                        ),
                                        mapOf(
                                            "createdTime" to "1970-01-01T00:00:00Z",
                                            "id" to "$plantingId5",
                                            "numPlants" to "8",
                                            "substratum_fullName" to "S2-4",
                                            "species_scientificName" to "Species 2",
                                            "type" to "Delivery",
                                        ),
                                    ),
                            ),
                            mapOf(
                                "createdTime" to "1970-01-01T00:00:00Z",
                                "id" to "$deliveryId2",
                                "plantings" to
                                    listOf(
                                        mapOf(
                                            "createdTime" to "1970-01-01T00:00:00Z",
                                            "id" to "$plantingId2",
                                            "numPlants" to "4",
                                            "substratum_fullName" to "S2-3",
                                            "species_scientificName" to "Species 1",
                                            "type" to "Delivery",
                                        ),
                                    ),
                            ),
                        ),
                    "exclusion" to postgisRenderGeoJson(exclusionGeometry),
                    "exteriorPlots" to
                        listOf(
                            mapOf(
                                "histories" to listOf(mapOf("id" to "$exteriorPlotHistoryId9")),
                                "id" to "$exteriorPlotId9",
                            ),
                        ),
                    "histories" to
                        listOf(
                            mapOf(
                                "boundary" to postgisRenderGeoJson(plantingSiteGeometry),
                                "exclusion" to postgisRenderGeoJson(exclusionGeometry),
                                "createdTime" to "1970-01-01T00:00:00Z",
                                "id" to "$plantingSiteHistoryId",
                            ),
                        ),
                    "id" to "$plantingSiteId",
                    "modifiedTime" to "1970-01-01T00:00:00Z",
                    "monitoringPlots" to
                        listOf(
                            mapOf(
                                "id" to "$monitoringPlotId5",
                                "histories" to listOf(mapOf("id" to "$monitoringPlotHistoryId5")),
                            ),
                            mapOf(
                                "id" to "$monitoringPlotId6",
                                "histories" to listOf(mapOf("id" to "$monitoringPlotHistoryId6")),
                            ),
                            mapOf(
                                "id" to "$monitoringPlotId7",
                                "histories" to listOf(mapOf("id" to "$monitoringPlotHistoryId7")),
                            ),
                            mapOf(
                                "id" to "$monitoringPlotId8",
                                "histories" to listOf(mapOf("id" to "$monitoringPlotHistoryId8")),
                            ),
                        ),
                    "name" to "Site 1",
                    "numStrata" to "1",
                    "numSubstrata" to "2",
                    "observations" to
                        listOf(
                            mapOf(
                                "completedTime" to "1970-01-01T00:00:02Z",
                                "createdTime" to "1970-01-01T00:00:01Z",
                                "endDate" to "2023-01-30",
                                "id" to "$observationId1",
                                "plantingSiteHistoryId" to "$plantingSiteHistoryId",
                                "startDate" to "2023-01-01",
                                "observationPlots" to
                                    listOf(
                                        mapOf(
                                            "claimedTime" to "1970-01-01T00:00:05Z",
                                            "completedTime" to "1970-01-01T00:00:06Z",
                                            "isPermanent" to "true",
                                            "monitoringPlot" to
                                                mapOf(
                                                    "id" to "$monitoringPlotId5",
                                                ),
                                            "monitoringPlotHistory" to
                                                mapOf("id" to "$monitoringPlotHistoryId5"),
                                            "notes" to "Plot notes",
                                            "plotResults" to
                                                mapOf(
                                                    "monitoringPlot" to
                                                        mapOf("id" to "$monitoringPlotId5"),
                                                    "numTrees" to "4",
                                                    "treesPerHectare" to "40.5",
                                                ),
                                        ),
                                        mapOf(
                                            "isPermanent" to "false",
                                            "monitoringPlot" to
                                                mapOf(
                                                    "id" to "$monitoringPlotId6",
                                                ),
                                            "monitoringPlotHistory" to
                                                mapOf("id" to "$monitoringPlotHistoryId6"),
                                        ),
                                    ),
                                "plotResults" to
                                    listOf(
                                        mapOf(
                                            "maxTreeDbhCm" to "70.5",
                                            "maxTreeHeightM" to "10.5",
                                            "meanTreeDbhCm" to "40.05",
                                            "meanTreeHeightM" to "5.55",
                                            "minTreeDbhCm" to "10.1",
                                            "minTreeHeightM" to "1.2",
                                            "monitoringPlot" to mapOf("id" to "$monitoringPlotId5"),
                                            "numLargeTrees" to "1",
                                            "numShrubSpecies" to "1",
                                            "numShrubs" to "2",
                                            "numTreeSpecies" to "2",
                                            "numTrees" to "4",
                                            "permanentLive" to "3",
                                            "plantDensity" to "80",
                                            "shrubsPerHectare" to "20.25",
                                            "survivalRate" to "70",
                                            "totalDead" to "1",
                                            "totalExisting" to "1",
                                            "totalLive" to "5",
                                            "treesPerHectare" to "40.5",
                                        ),
                                    ),
                                "siteResult" to
                                    mapOf(
                                        "permanentLive" to "5",
                                        "plantDensity" to "100",
                                        "plantDensityStdDev" to "4",
                                        "stratumResults" to
                                            listOf(
                                                mapOf("totalLive" to "11"),
                                            ),
                                        "survivalRate" to "85",
                                        "survivalRateStdDev" to "3",
                                        "totalDead" to "1",
                                        "totalExisting" to "2",
                                        "totalLive" to "10",
                                    ),
                                "stratumResults" to
                                    listOf(
                                        mapOf(
                                            "maxTreeDbhCm" to "71.5",
                                            "maxTreeHeightM" to "11.5",
                                            "meanHerbaceousCoverPercent" to "32.5",
                                            "meanTreeDbhCm" to "41.05",
                                            "meanTreeHeightM" to "6.55",
                                            "minTreeDbhCm" to "10.2",
                                            "minTreeHeightM" to "1.1",
                                            "numLargeTrees" to "2",
                                            "numPlotsObserved" to "2",
                                            "numShrubSpecies" to "2",
                                            "numShrubs" to "3",
                                            "numTreeSpecies" to "3",
                                            "numTrees" to "7",
                                            "permanentLive" to "6",
                                            "plantDensity" to "110",
                                            "plantDensityStdDev" to "5",
                                            "shrubsPerHectare" to "30.25",
                                            "stratum" to mapOf("id" to "$stratumId2"),
                                            "survivalRate" to "80",
                                            "survivalRateStdDev" to "4",
                                            "totalDead" to "2",
                                            "totalExisting" to "3",
                                            "totalLive" to "11",
                                            "treesPerHectare" to "60.5",
                                        ),
                                    ),
                                "substratumResults" to
                                    listOf(
                                        mapOf(
                                            "permanentLive" to "4",
                                            "plantDensity" to "90",
                                            "plantDensityStdDev" to "3",
                                            "substratum" to mapOf("id" to "$substratumId3"),
                                            "survivalRate" to "75",
                                            "survivalRateStdDev" to "2",
                                            "totalDead" to "1",
                                            "totalExisting" to "2",
                                            "totalLive" to "7",
                                        ),
                                    ),
                            ),
                            mapOf(
                                "createdTime" to "1970-01-01T00:00:00Z",
                                "endDate" to "2024-02-28",
                                "id" to "$observationId2",
                                "plantingSiteHistoryId" to "$plantingSiteHistoryId",
                                "startDate" to "2024-02-02",
                                "observationPlots" to
                                    listOf(
                                        mapOf(
                                            "isPermanent" to "true",
                                            "monitoringPlot" to
                                                mapOf(
                                                    "id" to "$monitoringPlotId5",
                                                ),
                                            "monitoringPlotHistory" to
                                                mapOf("id" to "$monitoringPlotHistoryId5"),
                                        ),
                                    ),
                            ),
                            mapOf(
                                "completedTime" to "1970-01-01T00:00:07Z",
                                "createdTime" to "1970-01-01T00:00:00Z",
                                "endDate" to "2025-02-01",
                                "id" to "$observationId3",
                                "plantingSiteHistoryId" to "$plantingSiteHistoryId",
                                "startDate" to "2025-02-01",
                                "observationPlots" to
                                    listOf(
                                        mapOf(
                                            "biomassDetails" to
                                                mapOf(
                                                    "description" to "Biomass description",
                                                    "forestType" to "Mangrove",
                                                    "herbaceousCoverPercent" to "33",
                                                    "numPlants" to "1",
                                                    "numSpecies" to "1",
                                                    "ph" to "0.8",
                                                    "salinity" to "15",
                                                    "smallTreesCountHigh" to "50",
                                                    "smallTreesCountLow" to "11",
                                                    "soilAssessment" to "Looks like dirt to me",
                                                    "soilType" to "Loamy sand",
                                                    "species" to
                                                        listOf(
                                                            mapOf(
                                                                "isInvasive" to "true",
                                                                "isThreatened" to "false",
                                                                "name" to "Species 2",
                                                                "quadratSpecies" to
                                                                    listOf(
                                                                        mapOf(
                                                                            "abundanceCount" to "8",
                                                                            "abundancePercent" to
                                                                                "32",
                                                                            "position" to
                                                                                "Northwest",
                                                                        ),
                                                                    ),
                                                            ),
                                                        ),
                                                    "tide" to "Low",
                                                    "tideTime" to "1970-01-01T00:00:01Z",
                                                    "waterDepth" to "11",
                                                ),
                                            "conditions" to
                                                listOf(
                                                    mapOf("condition" to "Animal Damage"),
                                                    mapOf("condition" to "Pests"),
                                                ),
                                            "isPermanent" to "false",
                                            "monitoringPlot" to
                                                mapOf(
                                                    "id" to "$exteriorPlotId9",
                                                ),
                                            "monitoringPlotHistory" to
                                                mapOf(
                                                    "id" to "$exteriorPlotHistoryId9",
                                                ),
                                            "recordedTrees" to
                                                listOf(
                                                    mapOf(
                                                        "boleHeight" to "18.31",
                                                        "description" to "Tree description",
                                                        "diameterAtBreastHeight" to "30.1",
                                                        "growthForm" to "Tree",
                                                        "height" to "13.1",
                                                        "isDead" to "false",
                                                        "pointOfMeasurement" to "1.3",
                                                        "stemNumber" to "1",
                                                        "treeNumber" to "1",
                                                        "plantOrigin" to "Pre-existing",
                                                        "trunkNumber" to "1",
                                                    ),
                                                    mapOf(
                                                        "description" to "Stem description",
                                                        "diameterAtBreastHeight" to "25.7",
                                                        "growthForm" to "Tree",
                                                        "height" to "10.2",
                                                        "isDead" to "false",
                                                        "pointOfMeasurement" to "1.3",
                                                        "stemNumber" to "2",
                                                        "treeNumber" to "1",
                                                        "trunkNumber" to "2",
                                                    ),
                                                ),
                                        ),
                                    ),
                            ),
                        ),
                    "plantingSeasons" to
                        listOf(
                            mapOf(
                                "endDate" to "1970-02-15",
                                "id" to "$plantingSeasonId1",
                                "name" to "Season 1",
                                "plantingDateRequests" to
                                    listOf(
                                        mapOf(
                                            "date" to "1970-01-19",
                                            "notes" to "some notes",
                                            "plantingDateRequestSpecies" to
                                                listOf(
                                                    mapOf(
                                                        "quantity" to "18",
                                                        "species_scientificName" to "Species 1",
                                                    )
                                                ),
                                            "status" to "Partial",
                                            "withdrawals" to
                                                listOf(mapOf("id" to "$withdrawalId1")),
                                        )
                                    ),
                                "allocatedSpecies" to
                                    listOf(
                                        mapOf(
                                            "quantity" to "15",
                                            "species" to mapOf("scientificName" to "Species 1"),
                                        ),
                                        mapOf(
                                            "quantity" to "16",
                                            "species" to mapOf("scientificName" to "Species 2"),
                                        ),
                                    ),
                                "scheduledDates" to
                                    listOf(
                                        mapOf(
                                            "date" to "1970-01-20",
                                            "scheduledDateSpecies" to
                                                listOf(
                                                    mapOf(
                                                        "quantity" to "14",
                                                        "species" to
                                                            mapOf("scientificName" to "Species 1"),
                                                        "substratum" to mapOf("name" to "3"),
                                                    ),
                                                ),
                                        ),
                                        mapOf(
                                            "date" to "1970-01-10",
                                            "scheduledDateSpecies" to
                                                listOf(
                                                    mapOf(
                                                        "quantity" to "12",
                                                        "species" to
                                                            mapOf("scientificName" to "Species 1"),
                                                        "substratum" to mapOf("name" to "4"),
                                                    ),
                                                    mapOf(
                                                        "quantity" to "13",
                                                        "species" to
                                                            mapOf("scientificName" to "Species 2"),
                                                        "substratum" to mapOf("name" to "4"),
                                                    ),
                                                ),
                                        ),
                                    ),
                                "speciesTargets" to
                                    listOf(
                                        mapOf(
                                            "quantity" to "11",
                                            "species" to mapOf("scientificName" to "Species 2"),
                                            "substratum" to mapOf("name" to "4"),
                                        )
                                    ),
                                "startDate" to "1970-01-01",
                                "status" to "Active",
                                "withdrawals" to
                                    listOf(
                                        mapOf("id" to "$withdrawalId1"),
                                        mapOf("id" to "$withdrawalId2"),
                                    ),
                            ),
                            mapOf(
                                "endDate" to "1970-06-05",
                                "id" to "$plantingSeasonId2",
                                "name" to "Season 2",
                                "allocatedSpecies" to
                                    listOf(
                                        mapOf(
                                            "quantity" to "17",
                                            "species" to mapOf("scientificName" to "Species 1"),
                                        ),
                                    ),
                                "speciesTargets" to
                                    listOf(
                                        mapOf(
                                            "quantity" to "12",
                                            "species" to mapOf("scientificName" to "Species 2"),
                                            "substratum" to mapOf("name" to "4"),
                                        )
                                    ),
                                "startDate" to "1970-03-01",
                                "status" to "Upcoming",
                            ),
                        ),
                    "speciesTargets" to
                        listOf(
                            mapOf(
                                "speciesId" to "$speciesId2",
                                "stratumSpeciesTargets" to
                                    listOf(
                                        mapOf(
                                            "stratumId" to "$stratumId2",
                                        )
                                    ),
                                "targetPlants" to "101",
                            ),
                        ),
                    "strata" to
                        listOf(
                            mapOf(
                                "boundary" to postgisRenderGeoJson(stratumGeometry),
                                "boundaryModifiedTime" to "1970-01-01T00:00:00Z",
                                "createdTime" to "1970-01-01T00:00:00Z",
                                "histories" to
                                    listOf(
                                        mapOf(
                                            "boundary" to postgisRenderGeoJson(stratumGeometry),
                                            "id" to "$stratumHistoryId2",
                                            "name" to "S2",
                                        ),
                                    ),
                                "id" to "$stratumId2",
                                "modifiedTime" to "1970-01-01T00:00:00Z",
                                "name" to "S2",
                                "substrata" to
                                    listOf(
                                        mapOf(
                                            "boundary" to postgisRenderGeoJson(substratumGeometry3),
                                            "createdTime" to "1970-01-01T00:00:00Z",
                                            "fullName" to "S2-3",
                                            "histories" to
                                                listOf(
                                                    mapOf(
                                                        "boundary" to
                                                            postgisRenderGeoJson(
                                                                substratumGeometry3,
                                                            ),
                                                        "fullName" to "S2-3",
                                                        "id" to "$substratumHistoryId3",
                                                        "name" to "3",
                                                        "stableId" to "3",
                                                    ),
                                                ),
                                            "id" to "$substratumId3",
                                            "modifiedTime" to "1970-01-01T00:00:00Z",
                                            "name" to "3",
                                            "observedTime" to "1970-01-01T00:00:01Z",
                                            "totalPlants" to "10",
                                            "populations" to
                                                listOf(
                                                    mapOf(
                                                        "species_id" to "$speciesId1",
                                                        "totalPlants" to "10",
                                                    ),
                                                ),
                                            "monitoringPlots" to
                                                listOf(
                                                    mapOf(
                                                        "histories" to
                                                            listOf(
                                                                mapOf(
                                                                    "createdTime" to
                                                                        "1970-01-01T00:00:00Z",
                                                                    "id" to
                                                                        "$monitoringPlotHistoryId5",
                                                                )
                                                            ),
                                                        "id" to "$monitoringPlotId5",
                                                        "northeastLatitude" to "8",
                                                        "northeastLongitude" to "7",
                                                        "northwestLatitude" to "8",
                                                        "northwestLongitude" to "5",
                                                        "plotNumber" to "1",
                                                        "sizeMeters" to "30",
                                                        "southeastLatitude" to "6",
                                                        "southeastLongitude" to "7",
                                                        "southwestLatitude" to "6",
                                                        "southwestLongitude" to "5",
                                                    ),
                                                    mapOf(
                                                        "histories" to
                                                            listOf(
                                                                mapOf(
                                                                    "createdTime" to
                                                                        "1970-01-01T00:00:00Z",
                                                                    "id" to
                                                                        "$monitoringPlotHistoryId6",
                                                                )
                                                            ),
                                                        "id" to "$monitoringPlotId6",
                                                        "northeastLatitude" to "9",
                                                        "northeastLongitude" to "8",
                                                        "northwestLatitude" to "9",
                                                        "northwestLongitude" to "6",
                                                        "plotNumber" to "2",
                                                        "sizeMeters" to "30",
                                                        "southeastLatitude" to "7",
                                                        "southeastLongitude" to "8",
                                                        "southwestLatitude" to "7",
                                                        "southwestLongitude" to "6",
                                                    ),
                                                ),
                                        ),
                                        mapOf(
                                            "boundary" to postgisRenderGeoJson(substratumGeometry4),
                                            "createdTime" to "1970-01-01T00:00:00Z",
                                            "fullName" to "S2-4",
                                            "histories" to
                                                listOf(
                                                    mapOf(
                                                        "boundary" to
                                                            postgisRenderGeoJson(
                                                                substratumGeometry4,
                                                            ),
                                                        "fullName" to "S2-4",
                                                        "id" to "$substratumHistoryId4",
                                                        "name" to "4",
                                                        "stableId" to "4",
                                                    ),
                                                ),
                                            "id" to "$substratumId4",
                                            "modifiedTime" to "1970-01-01T00:00:00Z",
                                            "name" to "4",
                                            "plantingCompletedTime" to "1970-01-01T00:00:01Z",
                                            "totalPlants" to "26",
                                            "populations" to
                                                listOf(
                                                    mapOf(
                                                        "species_id" to "$speciesId1",
                                                        "totalPlants" to "12",
                                                    ),
                                                    mapOf(
                                                        "species_id" to "$speciesId2",
                                                        "totalPlants" to "14",
                                                    ),
                                                ),
                                            "monitoringPlots" to
                                                listOf(
                                                    mapOf(
                                                        "histories" to
                                                            listOf(
                                                                mapOf(
                                                                    "createdTime" to
                                                                        "1970-01-01T00:00:00Z",
                                                                    "id" to
                                                                        "$monitoringPlotHistoryId7",
                                                                )
                                                            ),
                                                        "id" to "$monitoringPlotId7",
                                                        "northeastLatitude" to "10",
                                                        "northeastLongitude" to "9",
                                                        "northwestLatitude" to "10",
                                                        "northwestLongitude" to "7",
                                                        "plotNumber" to "3",
                                                        "sizeMeters" to "30",
                                                        "southeastLatitude" to "8",
                                                        "southeastLongitude" to "9",
                                                        "southwestLatitude" to "8",
                                                        "southwestLongitude" to "7",
                                                    ),
                                                    mapOf(
                                                        "histories" to
                                                            listOf(
                                                                mapOf(
                                                                    "createdTime" to
                                                                        "1970-01-01T00:00:00Z",
                                                                    "id" to
                                                                        "$monitoringPlotHistoryId8",
                                                                )
                                                            ),
                                                        "id" to "$monitoringPlotId8",
                                                        "northeastLatitude" to "11.01234568",
                                                        "northeastLongitude" to "10",
                                                        "northwestLatitude" to "11.01234568",
                                                        "northwestLongitude" to "8",
                                                        "plotNumber" to "4",
                                                        "sizeMeters" to "25",
                                                        "southeastLatitude" to "9",
                                                        "southeastLongitude" to "10",
                                                        "southwestLatitude" to "9",
                                                        "southwestLongitude" to "8",
                                                    ),
                                                ),
                                        ),
                                    ),
                                "populations" to
                                    listOf(
                                        mapOf(
                                            "species_id" to "$speciesId1",
                                            "totalPlants" to "6",
                                        ),
                                        mapOf(
                                            "species_id" to "$speciesId2",
                                            "totalPlants" to "8",
                                        ),
                                    ),
                            ),
                        ),
                    "populations" to
                        listOf(
                            mapOf(
                                "species_id" to "$speciesId1",
                                "totalPlants" to "2",
                            ),
                            mapOf(
                                "species_id" to "$speciesId2",
                                "totalPlants" to "4",
                            ),
                        ),
                    "project" to
                        mapOf(
                            "createdTime" to "1970-01-01T00:00:00Z",
                            "description" to "Project 1 description",
                            "id" to "$projectId",
                            "modifiedTime" to "1970-01-01T00:00:00Z",
                            "name" to "Project 1",
                        ),
                    "totalPlants" to "6",
                ),
            ),
        )

    val prefix = SearchFieldPrefix(searchTables.plantingSites)
    val fields =
        listOf(
                "boundary",
                "country_code",
                "createdTime",
                "deliveries.createdTime",
                "deliveries.id",
                "deliveries.plantings.createdTime",
                "deliveries.plantings.id",
                "deliveries.plantings.notes",
                "deliveries.plantings.numPlants",
                "deliveries.plantings.substratum_fullName",
                "deliveries.plantings.species_scientificName",
                "deliveries.plantings.type",
                "deliveries.reassignedTime",
                "deliveries.withdrawal_facility_name",
                "exclusion",
                "exteriorPlots.id",
                "exteriorPlots.histories.id",
                "histories.boundary",
                "histories.exclusion",
                "histories.createdTime",
                "histories.id",
                "id",
                "modifiedTime",
                "monitoringPlots.id",
                "monitoringPlots.histories.id",
                "name",
                "numStrata",
                "numSubstrata",
                "observations.completedTime",
                "observations.createdTime",
                "observations.endDate",
                "observations.id",
                "observations.observationPlots.biomassDetails.description",
                "observations.observationPlots.biomassDetails.forestType",
                "observations.observationPlots.biomassDetails.herbaceousCoverPercent",
                "observations.observationPlots.biomassDetails.numPlants",
                "observations.observationPlots.biomassDetails.numSpecies",
                "observations.observationPlots.biomassDetails.ph",
                "observations.observationPlots.biomassDetails.smallTreesCountHigh",
                "observations.observationPlots.biomassDetails.smallTreesCountLow",
                "observations.observationPlots.biomassDetails.salinity",
                "observations.observationPlots.biomassDetails.soilAssessment",
                "observations.observationPlots.biomassDetails.soilType",
                "observations.observationPlots.biomassDetails.species.isInvasive",
                "observations.observationPlots.biomassDetails.species.isThreatened",
                "observations.observationPlots.biomassDetails.species.name",
                "observations.observationPlots.biomassDetails.species.quadratSpecies.abundanceCount",
                "observations.observationPlots.biomassDetails.species.quadratSpecies.abundancePercent",
                "observations.observationPlots.biomassDetails.species.quadratSpecies.position",
                "observations.observationPlots.biomassDetails.tide",
                "observations.observationPlots.biomassDetails.tideTime",
                "observations.observationPlots.biomassDetails.waterDepth",
                "observations.observationPlots.claimedTime",
                "observations.observationPlots.completedTime",
                "observations.observationPlots.conditions.condition",
                "observations.observationPlots.isPermanent",
                "observations.observationPlots.monitoringPlot.id",
                "observations.observationPlots.monitoringPlotHistory.id",
                "observations.observationPlots.notes",
                "observations.observationPlots.plotResults.monitoringPlot.id",
                "observations.observationPlots.plotResults.numTrees",
                "observations.observationPlots.plotResults.treesPerHectare",
                "observations.observationPlots.recordedTrees.boleHeight",
                "observations.observationPlots.recordedTrees.description",
                "observations.observationPlots.recordedTrees.diameterAtBreastHeight",
                "observations.observationPlots.recordedTrees.growthForm",
                "observations.observationPlots.recordedTrees.height",
                "observations.observationPlots.recordedTrees.isDead",
                "observations.observationPlots.recordedTrees.pointOfMeasurement",
                "observations.observationPlots.recordedTrees.shrubDiameter",
                "observations.observationPlots.recordedTrees.stemNumber",
                "observations.observationPlots.recordedTrees.treeNumber",
                "observations.observationPlots.recordedTrees.plantOrigin",
                "observations.observationPlots.recordedTrees.trunkNumber",
                "observations.plantingSiteHistoryId",
                "observations.plotResults.maxTreeDbhCm",
                "observations.plotResults.maxTreeHeightM",
                "observations.plotResults.meanTreeDbhCm",
                "observations.plotResults.meanTreeHeightM",
                "observations.plotResults.minTreeDbhCm",
                "observations.plotResults.minTreeHeightM",
                "observations.plotResults.monitoringPlot.id",
                "observations.plotResults.numLargeTrees",
                "observations.plotResults.numShrubSpecies",
                "observations.plotResults.numShrubs",
                "observations.plotResults.numTreeSpecies",
                "observations.plotResults.numTrees",
                "observations.plotResults.permanentLive",
                "observations.plotResults.plantDensity",
                "observations.plotResults.shrubsPerHectare",
                "observations.plotResults.survivalRate",
                "observations.plotResults.totalDead",
                "observations.plotResults.totalExisting",
                "observations.plotResults.totalLive",
                "observations.plotResults.treesPerHectare",
                "observations.siteResult.permanentLive",
                "observations.siteResult.plantDensity",
                "observations.siteResult.plantDensityStdDev",
                "observations.siteResult.stratumResults.totalLive",
                "observations.siteResult.survivalRate",
                "observations.siteResult.survivalRateStdDev",
                "observations.siteResult.totalDead",
                "observations.siteResult.totalExisting",
                "observations.siteResult.totalLive",
                "observations.startDate",
                "observations.stratumResults.maxTreeDbhCm",
                "observations.stratumResults.maxTreeHeightM",
                "observations.stratumResults.meanHerbaceousCoverPercent",
                "observations.stratumResults.meanTreeDbhCm",
                "observations.stratumResults.meanTreeHeightM",
                "observations.stratumResults.minTreeDbhCm",
                "observations.stratumResults.minTreeHeightM",
                "observations.stratumResults.numLargeTrees",
                "observations.stratumResults.numPlotsObserved",
                "observations.stratumResults.numShrubSpecies",
                "observations.stratumResults.numShrubs",
                "observations.stratumResults.numTreeSpecies",
                "observations.stratumResults.numTrees",
                "observations.stratumResults.permanentLive",
                "observations.stratumResults.plantDensity",
                "observations.stratumResults.plantDensityStdDev",
                "observations.stratumResults.shrubsPerHectare",
                "observations.stratumResults.stratum.id",
                "observations.stratumResults.survivalRate",
                "observations.stratumResults.survivalRateStdDev",
                "observations.stratumResults.totalDead",
                "observations.stratumResults.totalExisting",
                "observations.stratumResults.totalLive",
                "observations.stratumResults.treesPerHectare",
                "observations.substratumResults.permanentLive",
                "observations.substratumResults.plantDensity",
                "observations.substratumResults.plantDensityStdDev",
                "observations.substratumResults.substratum.id",
                "observations.substratumResults.survivalRate",
                "observations.substratumResults.survivalRateStdDev",
                "observations.substratumResults.totalDead",
                "observations.substratumResults.totalExisting",
                "observations.substratumResults.totalLive",
                "plantingSeasons.endDate",
                "plantingSeasons.id",
                "plantingSeasons.name",
                "plantingSeasons.startDate",
                "plantingSeasons.status",
                "plantingSeasons.allocatedSpecies.quantity",
                "plantingSeasons.allocatedSpecies.species.scientificName",
                "plantingSeasons.speciesTargets.quantity",
                "plantingSeasons.speciesTargets.species.scientificName",
                "plantingSeasons.speciesTargets.substratum.name",
                "plantingSeasons.scheduledDates.date",
                "plantingSeasons.scheduledDates.scheduledDateSpecies.quantity",
                "plantingSeasons.scheduledDates.scheduledDateSpecies.species.scientificName",
                "plantingSeasons.scheduledDates.scheduledDateSpecies.substratum.name",
                "plantingSeasons.withdrawals.id",
                "plantingSeasons.plantingDateRequests.date",
                "plantingSeasons.plantingDateRequests.notes",
                "plantingSeasons.plantingDateRequests.status",
                "plantingSeasons.plantingDateRequests.withdrawals.id",
                "plantingSeasons.plantingDateRequests.plantingDateRequestSpecies.quantity",
                "plantingSeasons.plantingDateRequests.plantingDateRequestSpecies.species_scientificName",
                "speciesTargets.speciesId",
                "speciesTargets.targetPlants",
                "speciesTargets.stratumSpeciesTargets.stratumId",
                "strata.boundary",
                "strata.boundaryModifiedTime",
                "strata.createdTime",
                "strata.histories.boundary",
                "strata.histories.id",
                "strata.histories.name",
                "strata.id",
                "strata.modifiedTime",
                "strata.name",
                "strata.substrata.boundary",
                "strata.substrata.createdTime",
                "strata.substrata.fullName",
                "strata.substrata.histories.boundary",
                "strata.substrata.histories.fullName",
                "strata.substrata.histories.id",
                "strata.substrata.histories.name",
                "strata.substrata.histories.stableId",
                "strata.substrata.id",
                "strata.substrata.modifiedTime",
                "strata.substrata.name",
                "strata.substrata.observedTime",
                "strata.substrata.plantingCompletedTime",
                "strata.substrata.populations.species_id",
                "strata.substrata.populations.totalPlants",
                "strata.substrata.monitoringPlots.histories.createdTime",
                "strata.substrata.monitoringPlots.histories.id",
                "strata.substrata.monitoringPlots.id",
                "strata.substrata.monitoringPlots.northeastLatitude",
                "strata.substrata.monitoringPlots.northeastLongitude",
                "strata.substrata.monitoringPlots.northwestLatitude",
                "strata.substrata.monitoringPlots.northwestLongitude",
                "strata.substrata.monitoringPlots.plotNumber",
                "strata.substrata.monitoringPlots.sizeMeters",
                "strata.substrata.monitoringPlots.southeastLatitude",
                "strata.substrata.monitoringPlots.southeastLongitude",
                "strata.substrata.monitoringPlots.southwestLatitude",
                "strata.substrata.monitoringPlots.southwestLongitude",
                "strata.substrata.totalPlants",
                "strata.populations.species_id",
                "strata.populations.totalPlants",
                "populations.species_id",
                "populations.totalPlants",
                "project.createdTime",
                "project.description",
                "project.id",
                "project.modifiedTime",
                "project.name",
                "totalPlants",
            )
            .map { prefix.resolve(it) }

    val actual = searchService.search(prefix, fields, mapOf(prefix to NoConditionNode()))

    assertJsonEquals(expected, actual)
  }

  @Test
  fun `search for plots excludes planting sites in other organizations`() {
    insertOrganization()
    insertPlantingSite()
    insertStratum()
    insertSubstratum()

    val prefix = SearchFieldPrefix(root = searchTables.substrata)

    val expected = SearchResults(emptyList())
    val actual =
        searchService.search(
            prefix,
            listOf(prefix.resolve("id")),
            mapOf(prefix to NoConditionNode()),
        )

    assertEquals(expected, actual)
  }

  /**
   * Returns PostGIS's GeoJSON rendering of a geometry. This can differ from the JTS rendering
   * (e.g., one might render a value as "1" and the other as "1.0") and we want to compare against
   * the PostGIS version since that's what the search code returns.
   */
  private fun postgisRenderGeoJson(geometry: Geometry): String {
    return dslContext
        .resultQuery(
            "SELECT ST_AsGeoJSON(?::geometry)",
            DSL.value("SRID=${geometry.srid};${geometry.toText()}"),
        )
        .fetchOne()!!
        .get(0)!!
        .toString()
  }

  @Test
  fun `substratum plot sublists exclude ad-hoc plots`() {
    val plantingSiteId = insertPlantingSite()
    insertStratum()
    val substratumId = insertSubstratum()
    val substratumHistoryId = inserted.substratumHistoryId
    val regularPlotId = insertMonitoringPlot()
    val regularPlotHistoryId = inserted.monitoringPlotHistoryId
    val adHocPlotId = insertMonitoringPlot(isAdHoc = true)
    val exteriorPlotId = insertMonitoringPlot(substratumId = null)

    val sitePrefix = SearchFieldPrefix(searchTables.plantingSites)
    assertEquals(
        SearchResults(
            listOf(
                mapOf(
                    "id" to "$plantingSiteId",
                    "exteriorPlots" to
                        listOf(mapOf("id" to "$adHocPlotId"), mapOf("id" to "$exteriorPlotId")),
                    "monitoringPlots" to listOf(mapOf("id" to "$regularPlotId")),
                )
            )
        ),
        searchService.search(
            sitePrefix,
            listOf("id", "exteriorPlots.id", "monitoringPlots.id").map { sitePrefix.resolve(it) },
            mapOf(sitePrefix to NoConditionNode()),
        ),
        "Planting site plots",
    )

    val substratumPrefix = SearchFieldPrefix(searchTables.substrata)
    assertEquals(
        SearchResults(
            listOf(
                mapOf(
                    "id" to "$substratumId",
                    "monitoringPlots" to listOf(mapOf("id" to "$regularPlotId")),
                )
            )
        ),
        searchService.search(
            substratumPrefix,
            listOf("id", "monitoringPlots.id").map { substratumPrefix.resolve(it) },
            mapOf(substratumPrefix to NoConditionNode()),
        ),
        "Substratum plots",
    )

    val historyPrefix = SearchFieldPrefix(searchTables.substratumHistories)
    assertEquals(
        SearchResults(
            listOf(
                mapOf(
                    "id" to "$substratumHistoryId",
                    "monitoringPlotHistories" to listOf(mapOf("id" to "$regularPlotHistoryId")),
                )
            )
        ),
        searchService.search(
            historyPrefix,
            listOf("id", "monitoringPlotHistories.id").map { historyPrefix.resolve(it) },
            mapOf(historyPrefix to NoConditionNode()),
        ),
        "Substratum history plots",
    )
  }

  @Test
  fun `filters plot notes by a biomass description alias without selecting it`() {
    insertPlantingSite()
    insertObservation(observationType = ObservationType.BiomassMeasurements)
    insertMonitoringPlot()
    insertObservationPlot(description = "Wetland", notes = "First")
    insertObservationBiomassDetails()
    insertMonitoringPlot()
    insertObservationPlot(description = "Grassland", notes = "Second")
    insertObservationBiomassSpecies(scientificName = "Species A", isInvasive = true)
    insertObservationBiomassSpecies(scientificName = "Species B", isInvasive = true)
    insertObservationBiomassDetails()

    val prefix = SearchFieldPrefix(searchTables.observations)
    val plots = prefix.relativeSublistPrefix("observationPlots")!!
    val filter =
        AndNode(
            listOf(
                FieldNode(plots.resolve("biomassDetails_description"), listOf("Wetland")),
                FieldNode(plots.resolve("biomassDetails_species_isInvasive"), listOf("true")),
            )
        )

    assertEquals(
        SearchResults(listOf(mapOf("observationPlots" to listOf(mapOf("notes" to "First"))))),
        searchService.search(prefix, listOf(plots.resolve("notes")), mapOf(plots to filter)),
    )

    val name = plots.resolve("biomassDetails_species_name")
    assertEquals(
        SearchResults(
            listOf(
                mapOf(
                    "observationPlots" to
                        listOf(mapOf("biomassDetails_species_name" to "Species A"))
                )
            )
        ),
        searchService.search(
            prefix,
            listOf(name),
            mapOf(plots to AndNode(listOf(filter, FieldNode(name, listOf("Species A"))))),
        ),
    )
  }

  @Test
  fun `ad-hoc biomass searches return the plot number and exclude recorded plants`() {
    insertPlantingSite()
    val monitoringPlotId = insertMonitoringPlot(isAdHoc = true, plotNumber = 42)
    val observationId =
        insertObservation(isAdHoc = true, observationType = ObservationType.BiomassMeasurements)
    insertObservationPlot(
        monitoringPlotId = monitoringPlotId,
        observationId = observationId,
    )
    insertObservationBiomassDetails(
        monitoringPlotId = monitoringPlotId,
        observationId = observationId,
    )
    insertObservationBiomassSpecies(
        observationId = observationId,
        scientificName = "Other species",
    )

    insertRecordedTree(treeGrowthForm = TreeGrowthForm.Shrub, shrubDiameterCm = 10)
    insertObservation(isAdHoc = true, observationType = ObservationType.Monitoring)
    insertObservationPlot()
    insertObservationBiomassSpecies(
        scientificName = "Plant",
        isInvasive = null,
        isThreatened = null,
    )
    insertRecordedTree(
        treeNumber = 2,
        treeGrowthForm = null,
        plantOrigin = PlantOrigin.Planted,
        gpsCoordinates = point(1),
    )

    val plots = SearchFieldPrefix(searchTables.observationPlots)
    val treeNumber = plots.resolve("recordedTrees.treeNumber")
    assertEquals(
        1L,
        searchService.searchCount(plots, mapOf(plots to FieldNode(treeNumber, listOf("1")))),
        "Measured trees match the plot filter",
    )
    assertEquals(
        0L,
        searchService.searchCount(plots, mapOf(plots to FieldNode(treeNumber, listOf("2")))),
        "Recorded plants must not match a plot filter on recorded trees",
    )

    val trees = SearchFieldPrefix(searchTables.recordedTrees)
    assertEquals(
        SearchResults(listOf(mapOf("treeNumber" to "1"))),
        searchService
            .search(trees, listOf(trees.resolve("treeNumber")), mapOf(trees to NoConditionNode()))
            .flattenForCsv(),
    )

    val prefix = SearchFieldPrefix(searchTables.observationBiomassSpecies)

    assertEquals(
        SearchResults(listOf(mapOf("monitoringPlot_plotNumber" to "42"))),
        searchService.search(
            prefix,
            listOf(prefix.resolve("monitoringPlot_plotNumber")),
            mapOf(prefix to NoConditionNode()),
        ),
        "Ad-hoc biomass species monitoring plot number",
    )
  }
}
