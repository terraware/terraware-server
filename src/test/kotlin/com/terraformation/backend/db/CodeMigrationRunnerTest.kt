package com.terraformation.backend.db

import java.sql.DriverManager
import java.util.UUID
import javax.sql.DataSource
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.flywaydb.core.api.migration.Context
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.boot.test.context.TestComponent
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate

class CodeMigrationRunnerTest {
  @Test
  fun `startup records injected code migrations only in the code history and does not rerun them`() {
    withDatabase { url, username, password ->
      SpringApplicationBuilder(
              StartupConfig::class.java,
              V20260711_1156__Test_migration::class.java,
              R__Test_repeatable::class.java,
          )
          .web(WebApplicationType.NONE)
          .run(
              "--spring.datasource.url=$url",
              "--spring.datasource.username=$username",
              "--spring.datasource.password=$password",
          )
          .use { context ->
            val jdbc = JdbcTemplate(context.getBean(DataSource::class.java))
            val migrationCalls = context.getBean(MigrationCalls::class.java)

            assertEquals(
                listOf("Test migration", "Test repeatable"),
                jdbc.queryForList(
                    "SELECT description FROM flyway_code_migration_history WHERE type = 'JDBC' AND success ORDER BY installed_rank",
                    String::class.java,
                ),
            )
            assertEquals(
                emptyList<String>(),
                jdbc.queryForList(
                    "SELECT description FROM flyway_schema_history WHERE type = 'JDBC'",
                    String::class.java,
                ),
            )
            assertEquals(2, migrationCalls.count, "Migration calls after application startup")

            context.getBean(CodeMigrationRunner::class.java).runMigrations()

            assertEquals(2, migrationCalls.count, "Migration calls after rerun")
          }
    }
  }

  @Test
  fun `starts without code migrations when no migration beans exist`() {
    withDatabase { url, username, password ->
      SpringApplicationBuilder(StartupConfig::class.java)
          .web(WebApplicationType.NONE)
          .run(
              "--spring.datasource.url=$url",
              "--spring.datasource.username=$username",
              "--spring.datasource.password=$password",
          )
          .use { context ->
            val dataSource = context.getBean(DataSource::class.java)
            val codeHistory =
                Flyway.configure()
                    .dataSource(dataSource)
                    .table("flyway_code_migration_history")
                    .locations(*emptyArray<String>())
                    .load()
                    .info()

            assertEquals(
                emptyList<String>(),
                codeHistory.applied().filter { it.type.isSynthetic.not() }.map { it.description },
            )
          }
    }
  }

  @Test
  fun `rejects a code migration without a Flyway class name`() {
    assertThrows<FlywayException> { CodeMigrationAdapter(InvalidNameMigration()) }
  }

  private fun withDatabase(test: (String, String, String) -> Unit) {
    TestDatabaseContainer.start()
    val container = TestDatabaseContainer.container
    val databaseName = "code_migration_${UUID.randomUUID().toString().replace("-", "")}"
    val adminUrl = TestDatabaseContainer.jdbcUrl("postgres")

    DriverManager.getConnection(adminUrl, container.username, container.password).use { connection
      ->
      connection.createStatement().use { statement ->
        statement.execute("CREATE DATABASE $databaseName TEMPLATE template_postgis")
        try {
          test(TestDatabaseContainer.jdbcUrl(databaseName), container.username, container.password)
        } finally {
          statement.execute("DROP DATABASE $databaseName")
        }
      }
    }
  }

  @TestConfiguration
  @ImportAutoConfiguration(DataSourceAutoConfiguration::class, FlywayAutoConfiguration::class)
  @Import(CodeMigrationRunner::class, MigrationCalls::class)
  class StartupConfig

  @TestComponent
  class MigrationCalls {
    var count = 0
  }

  @TestComponent
  class V20260711_1156__Test_migration(private val migrationCalls: MigrationCalls) :
      CodeMigration() {
    override fun migrate(context: Context) {
      migrationCalls.count++
    }
  }

  @TestComponent
  class R__Test_repeatable(private val migrationCalls: MigrationCalls) : CodeMigration() {
    override fun migrate(context: Context) {
      migrationCalls.count++
    }
  }

  private class InvalidNameMigration : CodeMigration() {
    override fun migrate(context: Context) {}
  }
}
