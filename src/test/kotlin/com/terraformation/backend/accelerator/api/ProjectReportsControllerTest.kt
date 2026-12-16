package com.terraformation.backend.accelerator.api

import com.terraformation.backend.api.ControllerIntegrationTest
import com.terraformation.backend.db.accelerator.tables.references.PROJECT_REPORT_CONFIGS
import com.terraformation.backend.db.default_schema.Role
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put

class ProjectReportsControllerTest : ControllerIntegrationTest() {
  @Test
  fun `rejects report config writes without a target planning method`() {
    insertOrganization()
    insertOrganizationUser(role = Role.Owner)
    insertProject()
    val path = "/api/v1/accelerator/projects/${inserted.projectId}/reports/configs"
    val payload =
        """
        {
          "config": {
            "reportingStartDate": "2026-01-01",
            "reportingEndDate": "2026-12-31"
          }
        }
        """
            .trimIndent()

    mockMvc.put(path) { content = payload }.andExpect { status { isBadRequest() } }
    mockMvc.post(path) { content = payload }.andExpect { status { isBadRequest() } }

    assertTableEmpty(PROJECT_REPORT_CONFIGS)
  }
}
