package com.terraformation.backend.seedbank.api

import com.terraformation.backend.api.ControllerIntegrationTest
import com.terraformation.backend.db.default_schema.Role
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

class SeedBankDashboardControllerTest : ControllerIntegrationTest() {
  @Test
  fun `activity uses withdrawal purpose display names as JSON keys`() {
    insertOrganization()
    insertOrganizationUser(role = Role.Admin)

    mockMvc
        .get("/api/v1/seedbank/dashboard/activity?organizationId=${inserted.organizationId}")
        .andExpect {
          status { isOk() }
          jsonPath("$.months[0].seedsWithdrawnByPurpose") {
            value(
                mapOf("Nursery" to 0, "Out-planting" to 0, "Viability Testing" to 0, "Other" to 0)
            )
          }
        }
  }

  @Test
  fun `validates inventory query parameters before calling the store`() {
    insertOrganization()
    insertOrganizationUser(role = Role.Admin)
    val url =
        "/api/v1/seedbank/dashboard/speciesInventory?organizationId=${inserted.organizationId}"

    mockMvc.perform(get("$url&order=fewest")).andExpect(status().isOk)

    val badOrder =
        mockMvc.perform(get("$url&order=invalid")).andExpect(status().isBadRequest).andReturn()
    assertInstanceOf<MethodArgumentTypeMismatchException>(badOrder.resolvedException)

    val badLimit = mockMvc.perform(get("$url&limit=6")).andExpect(status().isBadRequest).andReturn()
    assertInstanceOf<HandlerMethodValidationException>(badLimit.resolvedException)
  }
}
