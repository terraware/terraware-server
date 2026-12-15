package com.terraformation.backend.admin

import com.terraformation.backend.api.RequireGlobalRole
import com.terraformation.backend.customer.model.SystemUser
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.log.perClassLogger
import com.terraformation.backend.seedbank.db.AccessionStore
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.servlet.mvc.support.RedirectAttributes

@Controller
@RequestMapping("/admin")
@RequireGlobalRole([GlobalRole.SuperAdmin])
class AdminAccessionsController(
    private val accessionStore: AccessionStore,
    private val systemUser: SystemUser,
) {
  private val log = perClassLogger()

  @PostMapping("/backfillAccessionTimeInState")
  fun backfillTimeInState(redirectAttributes: RedirectAttributes): String {
    val candidateAccessionIds = accessionStore.fetchAccessionIdsWithoutStateDetails()

    log.info("Backfilling time in state for ${candidateAccessionIds.size} accessions")

    val errorMessages = mutableListOf<String>()

    systemUser.run {
      candidateAccessionIds.forEach { accessionId ->
        try {
          accessionStore.recalculateStateTimes(accessionId)
        } catch (e: Exception) {
          errorMessages.add("Unable to backfill time in state for $accessionId: $e")
          log.warn("Unable to backfill time in state for $accessionId", e)
        }
      }
    }

    if (errorMessages.isNotEmpty()) {
      redirectAttributes.failureMessage = "Some time-in-state backfills failed"
      redirectAttributes.failureDetails = errorMessages
    } else {
      redirectAttributes.successMessage =
          "Backfilled time in state for ${candidateAccessionIds.size} accessions"
    }

    return "redirect:/admin/"
  }
}
