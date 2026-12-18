package com.terraformation.backend.admin

import com.terraformation.backend.api.ControllerIntegrationTest
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.default_schema.tables.references.APP_MESSAGES
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.post

class AdminAppMessagesControllerTest : ControllerIntegrationTest() {
  @BeforeEach
  fun setUp() {
    insertUserGlobalRole(role = GlobalRole.SuperAdmin)
  }

  @Test
  fun `returns to the create form with a validation error when the action URL is missing`() {
    mockMvc
        .post("/admin/appMessages/create") {
          contentType = MediaType.APPLICATION_FORM_URLENCODED
          param("title", "Maintenance")
          param("body", "Sync may be delayed.")
          param("actionType", "Open URL")
          param("actionText", "See details")
        }
        .andExpect {
          redirectedUrl("/admin/appMessages/new")
          flash { attribute("failureMessage", "Create failed: Open URL requires an action URL.") }
        }

    assertTableEmpty(APP_MESSAGES)
  }
}
