package com.terraformation.backend.accelerator

import com.terraformation.backend.accelerator.event.PartnerProjectIndicatorAddedEvent
import com.terraformation.backend.accelerator.event.PartnerProjectIndicatorUpdatedEvent
import com.terraformation.backend.accelerator.event.PartnerReportSettingsUpdatedEvent
import com.terraformation.backend.accelerator.model.ReportingChange
import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.Role
import com.terraformation.backend.db.default_schema.UserId
import com.terraformation.backend.log.perClassLogger
import jakarta.inject.Named
import org.springframework.context.ApplicationEventPublisher

@Named
class PartnerReportingNotifier(
    private val eventPublisher: ApplicationEventPublisher,
    private val parentFetcher: ParentFetcher,
) {
  private val log = perClassLogger()

  fun indicatorAdded(projectId: ProjectId, indicatorName: String) =
      publishForPartner(projectId) { actor, actorId ->
        PartnerProjectIndicatorAddedEvent(actor, indicatorName, projectId, actorId)
      }

  fun indicatorUpdated(
      projectId: ProjectId,
      indicatorName: String,
      changes: List<ReportingChange>,
  ) {
    if (changes.isNotEmpty()) {
      publishForPartner(projectId) { actor, actorId ->
        PartnerProjectIndicatorUpdatedEvent(actor, changes, indicatorName, projectId, actorId)
      }
    }
  }

  fun reportSettingsUpdated(projectId: ProjectId, changes: List<ReportingChange>) {
    if (changes.isNotEmpty()) {
      publishForPartner(projectId) { actor, actorId ->
        PartnerReportSettingsUpdatedEvent(actor, changes, projectId, actorId)
      }
    }
  }

  private fun publishForPartner(projectId: ProjectId, event: (String, UserId) -> Any) {
    val user = currentUser()
    if (user.globalRoles.any { it in acceleratorAdminRoles }) {
      return
    }

    val organizationId = parentFetcher.getOrganizationId(projectId) ?: return
    if (user.organizationRoles[organizationId] !in setOf(Role.Owner, Role.Admin)) {
      return
    }
    if (!parentFetcher.isReportingPartner(projectId)) {
      return
    }

    try {
      eventPublisher.publishEvent(event(user.fullName ?: user.email, user.userId))
    } catch (e: Exception) {
      log.error(
          "Failed to notify project TF contacts of a reporting change to project $projectId",
          e,
      )
    }
  }

  companion object {
    private val acceleratorAdminRoles = setOf(GlobalRole.AcceleratorAdmin, GlobalRole.SuperAdmin)
  }
}
