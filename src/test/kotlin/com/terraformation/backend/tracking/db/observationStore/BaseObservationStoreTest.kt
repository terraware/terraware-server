package com.terraformation.backend.tracking.db.observationStore

import com.terraformation.backend.RunsAsUser
import com.terraformation.backend.TestEventPublisher
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.model.SystemUser
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.EntityLocker
import com.terraformation.backend.db.LockService
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.mockUser
import com.terraformation.backend.tracking.ObservationResultsRecalculator
import com.terraformation.backend.tracking.db.ObservationRecalculationStore
import com.terraformation.backend.tracking.db.ObservationResultsInvalidator
import com.terraformation.backend.tracking.db.ObservationSpeciesResolver
import com.terraformation.backend.tracking.db.ObservationStore
import com.terraformation.backend.tracking.db.ObservationTestHelper
import com.terraformation.backend.tracking.db.RecordedTreeBackfiller
import io.mockk.every
import io.mockk.mockk
import org.jobrunr.scheduling.JobScheduler
import org.junit.jupiter.api.BeforeEach
import org.springframework.transaction.TransactionDefinition

abstract class BaseObservationStoreTest : DatabaseTest(), RunsAsUser {
  override val user: TerrawareUser = mockUser()

  protected val recordedTreeBackfiller: RecordedTreeBackfiller by lazy {
    RecordedTreeBackfiller(
        dslContext,
        EntityLocker(dslContext),
        ObservationSpeciesResolver(dslContext),
    )
  }
  protected val eventPublisher = TestEventPublisher()
  protected val jobScheduler: JobScheduler = mockk()
  protected val systemUser: SystemUser by lazy { SystemUser(usersDao) }
  protected val store: ObservationStore by lazy {
    ObservationStore(
        clock,
        dslContext,
        EntityLocker(dslContext),
        eventPublisher,
        ObservationResultsInvalidator(dslContext),
        observationsDao,
        observationPlotConditionsDao,
        observationPlotsDao,
        observationRequestedSubstrataDao,
        ObservationSpeciesResolver(dslContext),
        ParentFetcher(dslContext),
        recordedTreeBackfiller,
    )
  }
  protected val recalculator: ObservationResultsRecalculator by lazy {
    ObservationResultsRecalculator(
            LockService(dslContext),
            ObservationResultsInvalidator(dslContext),
            ObservationRecalculationStore(dslContext),
            systemUser,
            transactionManager,
        )
        .apply {
          siteTransactionPropagation = TransactionDefinition.PROPAGATION_REQUIRED
        }
  }
  protected val helper: ObservationTestHelper by lazy {
    ObservationTestHelper(this, store, user.userId)
  }

  protected lateinit var organizationId: OrganizationId
  protected lateinit var plantingSiteId: PlantingSiteId

  @BeforeEach
  fun setUp() {
    organizationId = insertOrganization()
    plantingSiteId = insertPlantingSite()

    every { user.canCreateObservation(any()) } returns true
    every { user.canManageObservation(any()) } returns true
    every { user.canReadObservation(any()) } returns true
    every { user.canReadPlantingSite(any()) } returns true
    every { user.canScheduleAdHocObservation(any()) } returns true
    every { user.canUpdateObservation(any()) } returns true
  }
}
