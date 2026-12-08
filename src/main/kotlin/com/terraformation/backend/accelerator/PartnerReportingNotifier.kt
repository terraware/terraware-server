package com.terraformation.backend.accelerator

import com.terraformation.backend.accelerator.event.PartnerProjectIndicatorAddedEvent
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

  fun indicatorAdded(projectId: ProjectId, indicatorName: String) {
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
      eventPublisher.publishEvent(
          PartnerProjectIndicatorAddedEvent(
              user.fullName ?: user.email,
              indicatorName,
              projectId,
              user.userId,
          )
      )
    } catch (e: Exception) {
      log.error(
          "Failed to notify project TF contacts of an indicator added to project $projectId",
          e,
      )
    }
  }

  companion object {
    private val acceleratorAdminRoles = setOf(GlobalRole.AcceleratorAdmin, GlobalRole.SuperAdmin)
  }
}
