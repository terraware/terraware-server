package com.terraformation.backend.customer.db

import com.terraformation.backend.RunsAsDatabaseUser
import com.terraformation.backend.customer.model.EmailNotificationSettingsModel
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.db.DatabaseTest
import com.terraformation.backend.db.accelerator.AcceleratorPhase
import com.terraformation.backend.db.default_schema.EmailNotificationCategory
import com.terraformation.backend.db.default_schema.GlobalRole
import com.terraformation.backend.db.default_schema.UserType
import com.terraformation.backend.db.default_schema.tables.records.UserEmailNotificationCategoriesRecord
import com.terraformation.backend.db.default_schema.tables.references.USER_EMAIL_NOTIFICATION_CATEGORIES
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class EmailNotificationSettingsStoreTest : DatabaseTest(), RunsAsDatabaseUser {
  override lateinit var user: TerrawareUser

  private val store: EmailNotificationSettingsStore by lazy {
    EmailNotificationSettingsStore(dslContext)
  }

  @Nested
  inner class FetchForCurrentUser {
    @Test
    fun `returns opt-in status of non-accelerator categories for non-accelerator users`() {
      insertOrganization()
      insertOrganizationUser()
      insertProject()
      insertUserEmailNotificationCategory(EmailNotificationCategory.Nursery)
      insertUserEmailNotificationCategory(EmailNotificationCategory.Accelerator)

      assertEquals(
          EmailNotificationSettingsModel(
              categories =
                  mapOf(
                      EmailNotificationCategory.SeedBank to false,
                      EmailNotificationCategory.Nursery to true,
                      EmailNotificationCategory.PlantingAndObservations to false,
                  ),
              emailNotificationsEnabled = false,
          ),
          store.fetchForCurrentUser(),
      )
    }

    @Test
    fun `includes accelerator category for members of organizations with accelerator projects`() {
      insertOrganization()
      insertOrganizationUser()
      insertProject(phase = AcceleratorPhase.Phase1FeasibilityStudy)
      insertUserEmailNotificationCategory(EmailNotificationCategory.Accelerator)

      assertEquals(
          EmailNotificationSettingsModel(
              categories =
                  mapOf(
                      EmailNotificationCategory.SeedBank to false,
                      EmailNotificationCategory.Nursery to false,
                      EmailNotificationCategory.PlantingAndObservations to false,
                      EmailNotificationCategory.Accelerator to true,
                  ),
              emailNotificationsEnabled = false,
          ),
          store.fetchForCurrentUser(),
      )
    }

    @Test
    fun `includes accelerator category for members of organizations with application projects`() {
      insertOrganization()
      insertOrganizationUser()
      insertProject()
      insertApplication()

      assertEquals(
          setOf(
              EmailNotificationCategory.SeedBank,
              EmailNotificationCategory.Nursery,
              EmailNotificationCategory.PlantingAndObservations,
              EmailNotificationCategory.Accelerator,
          ),
          store.fetchForCurrentUser().categories.keys,
      )
    }

    @Test
    fun `global accelerator admins can opt in without membership in an accelerator organization`() {
      insertOrganization()
      insertProject(phase = AcceleratorPhase.Phase1FeasibilityStudy)

      assertEquals(
          setOf(
              EmailNotificationCategory.SeedBank,
              EmailNotificationCategory.Nursery,
              EmailNotificationCategory.PlantingAndObservations,
          ),
          store.fetchForCurrentUser().categories.keys,
      )

      insertUserGlobalRole(role = GlobalRole.AcceleratorAdmin)
      store.updateForCurrentUser(emptyMap(), emailNotificationsEnabled = true)
      val category = EmailNotificationCategory.Accelerator

      assertEquals(false, store.fetchForCurrentUser().categories[category], "Default opt-in")
      assertFalse(store.isOptedIn(user.userId, setOf(category)), "Before opting in")

      store.updateForCurrentUser(mapOf(category to true))

      assertTrue(store.isOptedIn(user.userId, setOf(category)), "After opting in")
    }

    @Test
    fun `only returns the master switch for funders regardless of saved categories`() {
      switchToUser(insertUser(type = UserType.Funder))
      insertUserEmailNotificationCategory(EmailNotificationCategory.Accelerator)
      insertUserEmailNotificationCategory(EmailNotificationCategory.SeedBank)

      assertEquals(
          EmailNotificationSettingsModel(
              categories = emptyMap(),
              emailNotificationsEnabled = false,
          ),
          store.fetchForCurrentUser(),
      )
    }

    @Test
    fun `returns email notifications master switch`() {
      switchToUser(insertUser(emailNotificationsEnabled = true))

      assertTrue(store.fetchForCurrentUser().emailNotificationsEnabled)
    }
  }

  @Nested
  inner class UpdateForCurrentUser {
    @Test
    fun `opts into and out of specified categories and leaves others as-is`() {
      val otherUserId = insertUser()
      insertUserEmailNotificationCategory(EmailNotificationCategory.SeedBank, otherUserId)

      insertUserEmailNotificationCategory(EmailNotificationCategory.SeedBank, user.userId)
      insertUserEmailNotificationCategory(EmailNotificationCategory.Nursery, user.userId)

      store.updateForCurrentUser(
          mapOf(
              EmailNotificationCategory.SeedBank to false,
              EmailNotificationCategory.Nursery to true,
              EmailNotificationCategory.PlantingAndObservations to true,
          )
      )

      assertTableEquals(
          listOf(
              UserEmailNotificationCategoriesRecord(
                  otherUserId,
                  EmailNotificationCategory.SeedBank,
              ),
              UserEmailNotificationCategoriesRecord(user.userId, EmailNotificationCategory.Nursery),
              UserEmailNotificationCategoriesRecord(
                  user.userId,
                  EmailNotificationCategory.PlantingAndObservations,
              ),
          )
      )
    }

    @Test
    fun `updates email notifications master switch`() {
      store.updateForCurrentUser(emptyMap(), emailNotificationsEnabled = true)

      assertTrue(store.fetchForCurrentUser().emailNotificationsEnabled, "After enabling")

      store.updateForCurrentUser(emptyMap(), emailNotificationsEnabled = false)

      assertFalse(store.fetchForCurrentUser().emailNotificationsEnabled, "After disabling")

      switchToUser(insertUser(type = UserType.Funder))
      store.updateForCurrentUser(
          mapOf(EmailNotificationCategory.Accelerator to true),
          emailNotificationsEnabled = true,
      )

      assertTrue(store.fetchForCurrentUser().emailNotificationsEnabled, "After enabling for funder")
      assertTableEmpty(USER_EMAIL_NOTIFICATION_CATEGORIES)
    }

    @Test
    fun `leaves email notifications master switch as-is if not specified`() {
      switchToUser(insertUser(emailNotificationsEnabled = true))

      store.updateForCurrentUser(mapOf(EmailNotificationCategory.SeedBank to true))

      assertTrue(store.fetchForCurrentUser().emailNotificationsEnabled)
    }
  }

  @Nested
  inner class IsOptedIn {
    @Test
    fun `returns true only for categories the user opted into`() {
      val userId = insertUser(emailNotificationsEnabled = true)
      val otherUserId = insertUser(emailNotificationsEnabled = true)
      insertUserEmailNotificationCategory(EmailNotificationCategory.SeedBank, otherUserId)
      insertUserEmailNotificationCategory(EmailNotificationCategory.Nursery, userId)

      val categories =
          setOf(
              EmailNotificationCategory.Nursery,
              EmailNotificationCategory.PlantingAndObservations,
          )
      assertTrue(store.isOptedIn(userId, categories), "Nursery only")
      assertFalse(store.isOptedIn(otherUserId, categories), "Neither category")
      insertUserEmailNotificationCategory(
          EmailNotificationCategory.PlantingAndObservations,
          otherUserId,
      )
      assertTrue(store.isOptedIn(otherUserId, categories), "Planting only")
      insertUserEmailNotificationCategory(EmailNotificationCategory.PlantingAndObservations, userId)
      assertTrue(store.isOptedIn(userId, categories), "Both categories")

      assertEquals(
          mapOf(
              EmailNotificationCategory.SeedBank to false,
              EmailNotificationCategory.Nursery to true,
              EmailNotificationCategory.PlantingAndObservations to true,
              EmailNotificationCategory.Accelerator to false,
          ),
          EmailNotificationCategory.entries.associateWith { store.isOptedIn(userId, setOf(it)) },
      )
    }

    @Test
    fun `returns false if user disabled email notifications`() {
      val userId = insertUser(emailNotificationsEnabled = false)
      insertUserEmailNotificationCategory(EmailNotificationCategory.Nursery, userId)

      assertFalse(store.isOptedIn(userId, setOf(EmailNotificationCategory.Nursery)), "Categorized")
      assertFalse(store.isOptedIn(userId, emptySet()), "Uncategorized")
      assertFalse(
          store.isOptedIn(
              userId,
              setOf(
                  EmailNotificationCategory.Nursery,
                  EmailNotificationCategory.PlantingAndObservations,
              ),
          ),
          "Multiple categories",
      )

      val funderUserId = insertUser(type = UserType.Funder, emailNotificationsEnabled = false)
      insertUserEmailNotificationCategory(EmailNotificationCategory.Accelerator, funderUserId)
      assertFalse(
          store.isOptedIn(funderUserId, setOf(EmailNotificationCategory.Accelerator)),
          "Funder, categorized",
      )
    }

    @Test
    fun `returns true for uncategorized emails if user enabled email notifications`() {
      val userId = insertUser(emailNotificationsEnabled = true)

      assertTrue(store.isOptedIn(userId, emptySet()))

      val funderUserId = insertUser(type = UserType.Funder, emailNotificationsEnabled = true)
      assertTrue(
          store.isOptedIn(funderUserId, setOf(EmailNotificationCategory.Accelerator)),
          "Funder, categorized",
      )
    }
  }
}
