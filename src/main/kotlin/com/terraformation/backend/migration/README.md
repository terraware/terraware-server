# Post-startup code migrations

Add a Kotlin class in this package, annotate it with `@Component`, and extend
`CodeMigration`. Use constructor injection for any Spring beans the migration needs,
and implement `migrate(context: Context)`.

Use a timestamped Flyway version, `V<year><month><day>.<hour><minute>__<Title>`.
Write the version separator as an underscore in the Kotlin class name, for example
`V20260711_1156__BackfillSomething`. Flyway interprets it as version `20260711.1156`.

Code migrations run on `ApplicationReadyEvent`, after the SQL schema migrations,
and are tracked separately in `flyway_code_migration_history`.
