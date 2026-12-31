package com.terraformation.backend.db

import javax.sql.DataSource
import org.flywaydb.core.Flyway
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

@Component
@ConditionalOnProperty(
    name = ["spring.flyway.enabled"],
    havingValue = "true",
    matchIfMissing = true,
)
class CodeMigrationRunner(
    private val dataSource: DataSource,
    private val migrations: List<CodeMigration>,
) {
  @EventListener(ApplicationReadyEvent::class)
  internal fun runMigrations() {
    Flyway.configure()
        .dataSource(dataSource)
        .table(CODE_MIGRATION_HISTORY_TABLE)
        .locations(*emptyArray<String>())
        .javaMigrations(*migrations.map(::CodeMigrationAdapter).toTypedArray())
        .outOfOrder(true)
        .baselineOnMigrate(true)
        .baselineVersion("0")
        .load()
        .migrate()
  }

  companion object {
    private const val CODE_MIGRATION_HISTORY_TABLE = "flyway_code_migration_history"
  }
}
