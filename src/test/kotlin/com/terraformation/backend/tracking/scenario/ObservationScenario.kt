package com.terraformation.backend.tracking.scenario

import com.terraformation.backend.TestClock
import com.terraformation.backend.TestEventPublisher
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.model.SystemUser
import com.terraformation.backend.db.DatabaseBackedTest
import com.terraformation.backend.db.EntityLocker
import com.terraformation.backend.db.IdentifierGenerator
import com.terraformation.backend.db.LockService
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.default_schema.tables.daos.UsersDao
import com.terraformation.backend.db.tracking.BiomassSpeciesId
import com.terraformation.backend.db.tracking.MonitoringPlotHistoryId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.db.tracking.tables.daos.MonitoringPlotsDao
import com.terraformation.backend.db.tracking.tables.daos.ObservationPlotConditionsDao
import com.terraformation.backend.db.tracking.tables.daos.ObservationPlotsDao
import com.terraformation.backend.db.tracking.tables.daos.ObservationRequestedSubstrataDao
import com.terraformation.backend.db.tracking.tables.daos.ObservationsDao
import com.terraformation.backend.db.tracking.tables.daos.PlantingSitesDao
import com.terraformation.backend.db.tracking.tables.daos.StrataDao
import com.terraformation.backend.db.tracking.tables.daos.SubstrataDao
import com.terraformation.backend.db.tracking.tables.pojos.ObservationBiomassSpeciesRow
import com.terraformation.backend.gis.CountryDetector
import com.terraformation.backend.tracking.ObservationResultsRecalculator
import com.terraformation.backend.tracking.db.ObservationRecalculationStore
import com.terraformation.backend.tracking.db.ObservationResultsInvalidator
import com.terraformation.backend.tracking.db.ObservationResultsStoreV2
import com.terraformation.backend.tracking.db.ObservationSpeciesResolver
import com.terraformation.backend.tracking.db.ObservationStore
import com.terraformation.backend.tracking.db.PlantingSiteStore
import com.terraformation.backend.tracking.db.RecordedTreeBackfiller
import com.terraformation.backend.tracking.db.T0Store
import com.terraformation.backend.tracking.event.MonitoringSpeciesTotalsEditedEvent
import com.terraformation.backend.tracking.event.T0PlotDataAssignedEvent
import com.terraformation.backend.tracking.event.T0StratumDataAssignedEvent
import com.terraformation.backend.tracking.model.ObservationResultsDepth
import com.terraformation.backend.util.GeometrySimplifier
import java.time.temporal.ChronoUnit
import org.jooq.Configuration
import org.springframework.transaction.TransactionDefinition

/**
 * Top-level element of the observation scenario testing DSL. This is intended to make it easy to
 * specify test scenarios in reasonably human-readable form, such that they can be reviewed by
 * someone who doesn't have deep Kotlin knowledge.
 *
 * The DSL structures scenarios as a sequence of top-level steps, each of which can be composed of
 * smaller steps internally. Steps are executed in order, and the implementation tries, whenever
 * possible, to do the requested work (e.g., inserting into the database) synchronously such that
 * failures have meaningful stack traces that indicate which specific step failed.
 *
 * In addition to immediately doing the requested work, the DSL builds up an in-memory data
 * structure that holds IDs and other information about the work that's been done. This allows the
 * current state of the scenario, including the results of previous steps, to be inspected in a
 * debugger or introspected by test code.
 *
 * Though a scenario using this DSL will often look like it's being specified declaratively (and
 * that's one of the DSL's design goals), note that it's actually just Kotlin code. Tests are free
 * to intersperse DSL function calls with other arbitrary code as needed, e.g., if they want to
 * update a value in the database in a way that the DSL doesn't support, or if they want to specify
 * an expected value using an expression rather than a hardwired constant.
 *
 * Nested elements of the DSL are implemented as inner classes, with the nesting mirroring the
 * nesting of elements in scenarios. We do not use Kotlin's `DslMarker` annotation, since that
 * annotation makes it awkward for inner classes to access properties of their enclosing classes.
 */
class ObservationScenario(
    val clock: TestClock,
    val eventPublisher: TestEventPublisher,
    val observationResultsStoreV2: ObservationResultsStoreV2,
    val observationResultsRecalculator: ObservationResultsRecalculator,
    val observationStore: ObservationStore,
    val plantingSiteStore: PlantingSiteStore,
    val t0Store: T0Store,
    val test: DatabaseBackedTest,
) : NodeWithChildren<ScenarioNode>() {
  companion object {
    fun forTest(
        test: DatabaseBackedTest,
        registerListeners: Boolean = true,
        clock: TestClock = TestClock(),
        entityLocker: EntityLocker = EntityLocker(test.dslContext),
        eventPublisher: TestEventPublisher = TestEventPublisher(),
        geometrySimplifier: GeometrySimplifier = GeometrySimplifier(),
        identifierGenerator: IdentifierGenerator = IdentifierGenerator(clock, test.dslContext),
        observationResultsStoreV2: ObservationResultsStoreV2 =
            ObservationResultsStoreV2(test.dslContext),
        parentFetcher: ParentFetcher = ParentFetcher(test.dslContext),
        configuration: Configuration = test.dslContext.configuration(),
        observationResultsInvalidator: ObservationResultsInvalidator =
            ObservationResultsInvalidator(test.dslContext),
        observationStore: ObservationStore =
            ObservationStore(
                clock,
                test.dslContext,
                entityLocker,
                eventPublisher,
                ObservationResultsInvalidator(test.dslContext),
                ObservationsDao(configuration),
                ObservationPlotConditionsDao(configuration),
                ObservationPlotsDao(configuration),
                ObservationRequestedSubstrataDao(configuration),
                ObservationSpeciesResolver(test.dslContext),
                parentFetcher,
                RecordedTreeBackfiller(
                    test.dslContext,
                    entityLocker,
                    ObservationSpeciesResolver(test.dslContext),
                ),
            ),
        plantingSiteStore: PlantingSiteStore =
            PlantingSiteStore(
                clock,
                CountryDetector(),
                test.dslContext,
                entityLocker,
                eventPublisher,
                geometrySimplifier,
                identifierGenerator,
                MonitoringPlotsDao(configuration),
                parentFetcher,
                PlantingSitesDao(configuration),
                eventPublisher,
                StrataDao(configuration),
                SubstrataDao(configuration),
            ),
        t0Store: T0Store = T0Store(clock, test.dslContext, eventPublisher),
        observationResultsRecalculator: ObservationResultsRecalculator =
            ObservationResultsRecalculator(
                    LockService(test.dslContext),
                    observationResultsInvalidator,
                    ObservationRecalculationStore(test.dslContext),
                    SystemUser(UsersDao(configuration)),
                    test.transactionManager,
                )
                .apply {
                  siteTransactionPropagation = TransactionDefinition.PROPAGATION_REQUIRED
                },
    ): ObservationScenario {
      if (registerListeners) {
        eventPublisher.register<MonitoringSpeciesTotalsEditedEvent> { t0Store.on(it) }
        eventPublisher.register<T0PlotDataAssignedEvent> {
          observationResultsInvalidator.on(it)
          observationResultsRecalculator.recalculateAllSites()
        }
        eventPublisher.register<T0StratumDataAssignedEvent> {
          observationResultsInvalidator.on(it)
          observationResultsRecalculator.recalculateAllSites()
        }
      }

      return ObservationScenario(
          clock,
          eventPublisher,
          observationResultsStoreV2,
          observationResultsRecalculator,
          observationStore,
          plantingSiteStore,
          t0Store,
          test,
      )
    }

    /** Magic species number that causes plants to be recorded with "Other" certainty. */
    const val OTHER = -1
    /** Magic species number that causes plants to be recorded with "Unknown" certainty. */
    const val UNKNOWN = -2
  }

  val monitoringPlotHistoryIds = mutableMapOf<MonitoringPlotId, MonitoringPlotHistoryId>()
  val monitoringPlotIds = mutableMapOf<Long, MonitoringPlotId>()
  val monitoringPlotSubstratumIds = mutableMapOf<MonitoringPlotId, SubstratumId>()
  val observationIds = mutableMapOf<Int, ObservationId>()
  val biomassSpecies = mutableMapOf<Pair<ObservationId, Int>, ObservationBiomassSpeciesRow>()
  val speciesIds = mutableMapOf<Int, SpeciesId>()
  val stratumIds = mutableMapOf<Int, StratumId>()
  val substratumIds = mutableMapOf<Int, SubstratumId>()
  lateinit var plantingSiteId: PlantingSiteId

  fun expectStoredResults(observation: Int, init: ExpectedStoredResultsStep.() -> Unit) =
      initChild(ExpectedStoredResultsStep(this, observation), init)

  fun populatePendingResults(observation: Int) =
      populateStoredResults(observation, pending = true) { populatePendingResults() }

  fun expectResults(
      observation: Int,
      baseline: ExpectedSiteResultStep? = null,
      depth: ObservationResultsDepth = ObservationResultsDepth.Plant,
      init: ExpectedSiteResultStep.() -> Unit,
  ): ExpectedSiteResultStep {
    val observationId =
        observationIds[observation]
            ?: throw IllegalArgumentException(
                "Observation $observation was not declared before being referenced"
            )
    return initChild(
        ExpectedSiteResultStep(
            this,
            observation,
            observationResultsStoreV2.fetchOneById(observationId, depth),
            baseline = baseline,
            depth = depth,
        ),
        init,
    )
  }

  fun expectUnchangedResults(
      observation: Int,
      baseline: ExpectedSiteResultStep,
  ): ExpectedSiteResultStep {
    return expectResults(observation, baseline, depth = baseline.depth) {}
  }

  fun observation(
      number: Int,
      type: ObservationType = ObservationType.Monitoring,
      isAdHoc: Boolean = false,
      recalculate: Boolean = true,
      initialState: ObservationState = ObservationState.InProgress,
      init: ObservationCompletedStep.() -> Unit,
  ) =
      initChild(
              ObservationCompletedStep(this, number, type, isAdHoc, recalculate, initialState),
              init,
          )
          .andAdvanceClock()

  fun observationEdited(number: Int, init: ObservationEditedStep.() -> Unit) =
      initChild(ObservationEditedStep(this, this, number), init).andAdvanceClock()

  fun siteCreated(
      survivalRateIncludesTempPlots: Boolean = false,
      init: SiteCreatedStep.() -> Unit,
  ) = initChild(SiteCreatedStep(this, survivalRateIncludesTempPlots), init).andAdvanceClock()

  fun siteEdited(survivalRateIncludesTempPlots: Boolean = false, init: SiteEditedStep.() -> Unit) =
      initChild(SiteEditedStep(this, survivalRateIncludesTempPlots), init).andAdvanceClock()

  fun t0DensitySet(init: T0DensitySetStep.() -> Unit) =
      initChild(T0DensitySetStep(this), init).andAdvanceClock()

  fun populateStoredResults(
      observation: Int,
      pending: Boolean = false,
      init: PopulateStoredResultsStep.() -> Unit,
  ) = initChild(PopulateStoredResultsStep(this, observation, pending), init)

  fun getOrInsertSpecies(number: Int): SpeciesId {
    return speciesIds.getOrPut(number) { test.insertSpecies("Species $number") }
  }

  fun getBiomassSpeciesId(observation: Int, number: Int): BiomassSpeciesId =
      biomassSpecies.getValue(observationIds.getValue(observation) to number).id!!

  fun getMonitoringPlotId(number: Long): MonitoringPlotId =
      monitoringPlotIds[number]
          ?: throw IllegalArgumentException(
              "Monitoring plot $number was not declared before being referenced"
          )

  private fun <T> T.andAdvanceClock(): T = apply {
    clock.instant = clock.instant.plus(1, ChronoUnit.DAYS)
  }
}
