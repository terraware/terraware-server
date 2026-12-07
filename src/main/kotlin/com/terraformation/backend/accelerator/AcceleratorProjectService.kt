package com.terraformation.backend.accelerator

import com.terraformation.backend.accelerator.model.AcceleratorProjectModel
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_VOTE_DECISIONS
import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.tables.references.PROJECTS
import jakarta.inject.Named
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL

@Named
class AcceleratorProjectService(
    private val dslContext: DSLContext,
) {
  fun fetchByIds(projectIds: Collection<ProjectId>): Map<ProjectId, AcceleratorProjectModel> {
    requirePermissions {
      projectIds.forEach { readProjectAcceleratorDetails(it) }
    }

    return if (projectIds.isEmpty()) {
      emptyMap()
    } else {
      fetch(PROJECTS.ID.`in`(projectIds)).associateBy { it.projectId }
    }
  }

  fun listAcceleratorProjects(): List<AcceleratorProjectModel> {
    requirePermissions { readAllAcceleratorDetails() }

    return fetch(DSL.trueCondition())
  }

  private fun fetch(condition: Condition): List<AcceleratorProjectModel> {
    val decisionsMultiset =
        DSL.multiset(
                DSL.select(
                        PROJECT_VOTE_DECISIONS.PHASE_ID.asNonNullable(),
                        PROJECT_VOTE_DECISIONS.VOTE_OPTION_ID.asNonNullable(),
                    )
                    .from(PROJECT_VOTE_DECISIONS)
                    .where(PROJECT_VOTE_DECISIONS.PROJECT_ID.eq(PROJECTS.ID))
                    .and(PROJECT_VOTE_DECISIONS.VOTE_OPTION_ID.isNotNull),
            )
            .convertFrom { result -> result.associate { it.value1() to it.value2() } }

    return dslContext
        .select(
            PROJECTS.ID,
            PROJECTS.NAME,
            PROJECTS.PHASE_ID,
            decisionsMultiset,
        )
        .from(PROJECTS)
        .where(condition)
        .and(PROJECTS.PHASE_ID.isNotNull)
        .orderBy(PROJECTS.ID)
        .fetch { AcceleratorProjectModel.of(it, decisionsMultiset) }
  }
}
