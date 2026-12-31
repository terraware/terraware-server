package com.terraformation.backend.admin

import com.terraformation.backend.api.RequireGlobalRole
import com.terraformation.backend.customer.model.SystemUser
import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.log.perClassLogger
import com.terraformation.backend.tracking.ObservationService
import com.terraformation.backend.tracking.db.ObservationPlotStore
import org.jooq.DSLContext
import org.springframework.stereotype.Controller
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.servlet.mvc.support.RedirectAttributes

@Controller
@RequestMapping("/admin")
@RequireGlobalRole([GlobalRole.SuperAdmin])
@Validated
class AdminObservationsController(
    private val dslContext: DSLContext,
    private val observationService: ObservationService,
    private val observationPlotStore: ObservationPlotStore,
    private val systemUser: SystemUser,
) {
  private val log = perClassLogger()

  @GetMapping("/observations")
  fun getAdminObservationsHome(): String {
    return "/admin/observations"
  }

  @PostMapping("/deleteObservation")
  fun adminDeleteObservation(
      @RequestParam observationId: ObservationId,
      redirectAttributes: RedirectAttributes,
  ): String {
    try {
      observationService.deleteObservation(observationId)
      redirectAttributes.successMessage = "Deleted observation $observationId."
    } catch (e: Exception) {
      log.error("Failed to delete observation $observationId", e)
      redirectAttributes.failureMessage = "Failed to delete observation: $e"
    }

    return redirectToObservationsHome()
  }

  @PostMapping("/deleteIncompletePlots")
  fun adminDeleteIncompletePlots(
      @RequestParam observationId: ObservationId,
      @RequestParam retainObservationIds: List<ObservationId>?,
      @RequestParam dryRun: Boolean,
      redirectAttributes: RedirectAttributes,
  ): String {
    try {
      val (retainedPlotIds, deletedPlotIds) =
          observationPlotStore.deleteIncompletePlots(
              observationId,
              retainObservationIds ?: emptyList(),
              dryRun,
          )

      val plotNumbersById =
          with(MONITORING_PLOTS) {
            dslContext
                .select(ID, PLOT_NUMBER)
                .from(MONITORING_PLOTS)
                .where(ID.`in`(retainedPlotIds + deletedPlotIds))
                .fetchMap(ID.asNonNullable(), PLOT_NUMBER.asNonNullable())
          }

      fun sortedPlotNumberList(ids: List<MonitoringPlotId>) =
          ids.map { plotNumbersById[it] ?: -1 }.sorted().joinToString()

      redirectAttributes.successMessage =
          if (dryRun) {
            "Dry run results for observation $observationId"
          } else {
            "Deleted incomplete plots from observation $observationId"
          }
      redirectAttributes.successDetails =
          listOf(
              "Retain plots: " + sortedPlotNumberList(retainedPlotIds),
              "Delete plots: " + sortedPlotNumberList(deletedPlotIds),
          )
    } catch (e: Exception) {
      log.error("Failed to delete incomplete plots from observation $observationId", e)
      redirectAttributes.failureMessage = "Failed to delete incomplete plots from observation: $e"
    }

    return redirectToObservationsHome()
  }

  @PostMapping("/assignPlotsToUpcomingObservations")
  fun adminAssignPlotsToUpcomingObservations(redirectAttributes: RedirectAttributes): String {
    try {
      val result = systemUser.run { observationService.assignPlotsToUpcomingObservations() }
      redirectAttributes.successMessage =
          "Assigned plots to ${result.assigned} observations; skipped ${result.skipped} " +
              "that had started or already had plots; failed: ${result.failed}"
    } catch (e: Exception) {
      log.error("Failed to assign plots to upcoming observations", e)
      redirectAttributes.failureMessage = "Failed to assign plots to upcoming observations: $e"
    }

    return redirectToObservationsHome()
  }

  @PostMapping("/reassignPlotsForUpcomingNonAcceleratorObservations")
  fun adminReassignPlotsForUpcomingNonAcceleratorObservations(
      redirectAttributes: RedirectAttributes
  ): String {
    try {
      val result = observationService.reassignPlotsForUpcomingNonAcceleratorObservations()
      val summary =
          "Reassigned plots for ${result.assigned} observations; skipped ${result.skipped}; " +
              "failed: ${result.failed.size}."
      if (result.failed.isEmpty()) {
        redirectAttributes.successMessage = summary
      } else {
        redirectAttributes.failureMessage = summary
        redirectAttributes.failureDetails = result.failed.map { "Observation $it" }
      }
    } catch (e: Exception) {
      log.error("Failed to reassign plots for upcoming non-accelerator observations", e)
      redirectAttributes.failureMessage =
          "Failed to reassign plots for upcoming non-accelerator observations: ${e.message}"
    }

    return redirectToObservationsHome()
  }

  private fun redirectToObservationsHome() = "redirect:/admin/observations"
}
