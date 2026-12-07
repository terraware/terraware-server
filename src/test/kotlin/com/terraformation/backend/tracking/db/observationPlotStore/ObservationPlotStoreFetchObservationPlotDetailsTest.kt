package com.terraformation.backend.tracking.db.observationPlotStore

import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.tables.references.SUBSTRATA
import com.terraformation.backend.polygon
import com.terraformation.backend.tracking.db.ObservationNotFoundException
import com.terraformation.backend.tracking.model.AssignedPlotDetails
import com.terraformation.backend.tracking.model.ObservationPlotModel
import io.mockk.every
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class ObservationPlotStoreFetchObservationPlotDetailsTest : BaseObservationPlotStoreTest() {
  @ParameterizedTest
  @EnumSource(ObservationType::class)
  fun `calculates correct values from related tables`(observationType: ObservationType) {
    val userId1 = insertUser(firstName = "First", lastName = "Person")
    val userId2 = insertUser(firstName = "Second", lastName = "Human")

    insertStratum(name = "S1")
    val substratumId1 = insertSubstratum(fullName = "S1-Sub1", name = "Sub1")

    // A plot that was observed previously and again in this observation
    val monitoringPlotId11 =
        insertMonitoringPlot(boundary = polygon(1), elevationMeters = BigDecimal.TEN)
    insertObservation(observationType = observationType)
    insertObservationPlot()
    val observationId = insertObservation(observationType = observationType)
    insertObservationPlot(isPermanent = observationType != ObservationType.BaselineSurvey)

    // This plot is claimed
    val monitoringPlotId12 = insertMonitoringPlot(boundary = polygon(2))
    val claimedTime12 = Instant.ofEpochSecond(12)
    insertObservationPlot(claimedBy = userId1, claimedTime = claimedTime12)

    val substratumId2 = insertSubstratum(fullName = "S1-Sub2", name = "Sub2")

    // This plot is claimed and completed
    val monitoringPlotId21 = insertMonitoringPlot(boundary = polygon(3))
    val claimedTime21 = Instant.ofEpochSecond(210)
    val completedTime21 = Instant.ofEpochSecond(211)
    val observedTime21 = Instant.ofEpochSecond(212)
    insertObservationPlot(
        claimedBy = userId2,
        claimedTime = claimedTime21,
        completedBy = userId1,
        completedTime = completedTime21,
        notes = "Some notes",
        observedTime = observedTime21,
    )

    val expected =
        listOf(
            AssignedPlotDetails(
                model =
                    ObservationPlotModel(
                        isPermanent = observationType != ObservationType.BaselineSurvey,
                        monitoringPlotId = monitoringPlotId11,
                        observationId = observationId,
                    ),
                boundary = polygon(1),
                claimedByName = null,
                completedByName = null,
                elevationMeters = BigDecimal.TEN,
                isFirstObservation = false,
                substratumId = substratumId1,
                substratumName = "S1-Sub1",
                stratumName = "S1",
                plotNumber = 1,
                sizeMeters = 30,
            ),
            AssignedPlotDetails(
                model =
                    ObservationPlotModel(
                        claimedBy = userId1,
                        claimedTime = claimedTime12,
                        isPermanent = false,
                        monitoringPlotId = monitoringPlotId12,
                        observationId = observationId,
                    ),
                boundary = polygon(2),
                claimedByName = "First Person",
                completedByName = null,
                elevationMeters = null,
                isFirstObservation = true,
                substratumId = substratumId1,
                substratumName = "S1-Sub1",
                stratumName = "S1",
                plotNumber = 2,
                sizeMeters = 30,
            ),
            AssignedPlotDetails(
                model =
                    ObservationPlotModel(
                        claimedBy = userId2,
                        claimedTime = claimedTime21,
                        completedBy = userId1,
                        completedTime = completedTime21,
                        isPermanent = false,
                        monitoringPlotId = monitoringPlotId21,
                        notes = "Some notes",
                        observationId = observationId,
                        observedTime = observedTime21,
                    ),
                boundary = polygon(3),
                claimedByName = "Second Human",
                completedByName = "First Person",
                elevationMeters = null,
                isFirstObservation = true,
                substratumId = substratumId2,
                substratumName = "S1-Sub2",
                stratumName = "S1",
                plotNumber = 3,
                sizeMeters = 30,
            ),
        )

    val actual = store.fetchObservationPlotDetails(observationId)

    assertEquals(expected, actual)
  }

  @Test
  fun `returns substratum and stratum details as they existed at the time of the observation`() {
    insertStratum(name = "S1")
    insertSubstratum(fullName = "S1-Sub1", name = "Sub1")
    val monitoringPlotId = insertMonitoringPlot(boundary = polygon(1))
    val observationId = insertObservation(completedTime = Instant.EPOCH)
    insertObservationPlot(completedBy = user.userId)

    // Now a map edit removes the substratum the plot used to be in
    dslContext.deleteFrom(SUBSTRATA).execute()

    val expected =
        listOf(
            AssignedPlotDetails(
                model =
                    ObservationPlotModel(
                        claimedBy = user.userId,
                        claimedTime = Instant.EPOCH,
                        completedBy = user.userId,
                        completedTime = Instant.EPOCH,
                        isPermanent = false,
                        monitoringPlotId = monitoringPlotId,
                        observationId = observationId,
                    ),
                boundary = polygon(1),
                claimedByName = "First Last",
                completedByName = "First Last",
                elevationMeters = null,
                isFirstObservation = true,
                substratumId = null,
                substratumName = "S1-Sub1",
                stratumName = "S1",
                plotNumber = 1,
                sizeMeters = 30,
            ),
        )

    val actual = store.fetchObservationPlotDetails(observationId)

    assertEquals(expected, actual)
  }

  @Test
  fun `throws exception if no permission to read observation`() {
    every { user.canReadObservation(any()) } returns false

    val observationId = insertObservation()

    assertThrows<ObservationNotFoundException> { store.fetchObservationPlotDetails(observationId) }
  }

  @Test
  fun `returns null substratum and stratum details for plot that was not in a substratum`() {
    val monitoringPlotId =
        insertMonitoringPlot(boundary = polygon(1), isAdHoc = true, substratumId = null)
    val observationId = insertObservation(isAdHoc = true)
    insertObservationPlot()

    val expected =
        listOf(
            AssignedPlotDetails(
                model =
                    ObservationPlotModel(
                        isPermanent = false,
                        monitoringPlotId = monitoringPlotId,
                        observationId = observationId,
                    ),
                boundary = polygon(1),
                claimedByName = null,
                completedByName = null,
                elevationMeters = null,
                isFirstObservation = true,
                substratumId = null,
                substratumName = null,
                stratumName = null,
                plotNumber = 1,
                sizeMeters = 30,
            ),
        )

    assertEquals(expected, store.fetchObservationPlotDetails(observationId))
  }
}
