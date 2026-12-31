package com.terraformation.backend.db

import org.flywaydb.core.api.FlywayException
import org.flywaydb.core.api.MigrationVersion
import org.flywaydb.core.api.migration.Context
import org.flywaydb.core.api.migration.JavaMigration
import org.flywaydb.core.internal.resolver.MigrationInfoHelper

/** A Spring-managed migration run after the application has started. */
abstract class CodeMigration {
  open val checksum: Int? = null

  open fun canExecuteInTransaction(): Boolean = true

  abstract fun migrate(context: Context)
}

internal class CodeMigrationAdapter(private val migration: CodeMigration) : JavaMigration {
  private val name = migration.javaClass.simpleName
  private val versionAndDescription =
      when {
        name.startsWith("V") ->
            MigrationInfoHelper.extractVersionAndDescription(name, "V", "__", arrayOf(""), false)
        name.startsWith("R") ->
            MigrationInfoHelper.extractVersionAndDescription(name, "R", "__", arrayOf(""), true)
        else -> throw FlywayException("Invalid code migration class name: $name")
      }

  override fun getVersion(): MigrationVersion? = versionAndDescription.left

  override fun getDescription(): String = versionAndDescription.right

  override fun getChecksum(): Int? = migration.checksum

  override fun canExecuteInTransaction(): Boolean = migration.canExecuteInTransaction()

  override fun migrate(context: Context) = migration.migrate(context)
}
