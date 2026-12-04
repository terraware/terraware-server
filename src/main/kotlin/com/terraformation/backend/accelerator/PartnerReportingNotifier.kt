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
      publishForPartner(projectId) { actor ->
        PartnerProjectIndicatorAddedEvent(actor, indicatorName, projectId)
      }

  fun indicatorUpdated(
      projectId: ProjectId,
      indicatorName: String,
      changes: List<ReportingChange>,
  ) {
    if (changes.isNotEmpty()) {
      publishForPartner(projectId) { actor ->
        PartnerProjectIndicatorUpdatedEvent(actor, changes, indicatorName, projectId)
      }
    }
  }

  fun reportSettingsUpdated(projectId: ProjectId, changes: List<ReportingChange>) {
    if (changes.isNotEmpty()) {
      publishForPartner(projectId) { actor ->
        PartnerReportSettingsUpdatedEvent(actor, changes, projectId)
      }
    }
  }

  private fun publishForPartner(projectId: ProjectId, event: (String) -> Any) {
    val user = currentUser()
    if (user.globalRoles.any { it in acceleratorAdminRoles }) return

    val organizationId = parentFetcher.getOrganizationId(projectId) ?: return
    if (user.organizationRoles[organizationId] !in setOf(Role.Owner, Role.Admin)) return
    if (!parentFetcher.isReportingPartner(projectId)) return

    try {
      eventPublisher.publishEvent(event(user.fullName ?: user.email))
    } catch (e: Exception) {
      log.error(
          "Failed to notify Accelerator admins of a reporting change to project $projectId",
          e,
      )
    }
  }

  companion object {
    val acceleratorAdminRoles = setOf(GlobalRole.AcceleratorAdmin, GlobalRole.SuperAdmin)
  }
}
