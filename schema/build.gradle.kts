import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.jooq.meta.jaxb.Strategy
import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
  kotlin("jvm")
  kotlin("plugin.spring")
  `java-library`
  id("dev.monosoul.jooq-docker") version "9.0.14"
  id("terraware-jooq")
}

buildscript {
  // Force the jOOQ codegen plugin to use the same jOOQ version we use in the application code.
  val jooqVersion = providers.gradleProperty("jooqVersion").get()
  configurations.classpath {
    resolutionStrategy {
      setForcedModules(
          "org.jooq:jooq-codegen:$jooqVersion",
      )
    }
  }
}

group = "com.terraformation"

repositories {
  mavenCentral()

  maven("https://repo.osgeo.org/repository/geotools-releases/") {
    content {
      includeGroup("it.geosolutions.jgridshift")
      includeGroup("org.apache.xml")
      includeGroupAndSubgroups("org.geotools")
    }
  }
}

dependencies {
  val geoToolsVersion = providers.gradleProperty("geoToolsVersion").get()
  val jooqVersion = providers.gradleProperty("jooqVersion").get()
  val jtsVersion = providers.gradleProperty("jtsVersion").get()
  val postgresJdbcVersion = providers.gradleProperty("postgresJdbcVersion").get()

  jooqCodegen("org.postgresql:postgresql:$postgresJdbcVersion")

  api("org.geotools:gt-api:$geoToolsVersion")
  api("org.jooq:jooq:$jooqVersion")
  api("org.locationtech.jts:jts-core:$jtsVersion")
  implementation(platform(SpringBootPlugin.BOM_COORDINATES))
  implementation("com.fasterxml.jackson.core:jackson-annotations")
  implementation("org.springframework:spring-context")
}

tasks {
  generateJooqClasses {
    migrationLocations.setFromFilesystem(files(rootDir.resolve("src/main/resources/db/migration")))
    basePackageName = "com.terraformation.backend.db"
    schemas =
        listOf("public", "docprod", "accelerator", "nursery", "seedbank", "tracking", "funder")
    outputSchemaToDefault.add("public")

    usingJavaConfig {
      val generator = com.terraformation.backend.jooq.TerrawareGenerator()
      val pluralStrategy = com.terraformation.backend.jooq.PluralPojoStrategy()

      name = generator.javaClass.name
      strategy = Strategy().withName(pluralStrategy.javaClass.name)
      database.apply {
        withName("org.jooq.meta.postgres.PostgresDatabase")
        withIncludes(".*")
        withExcludes(generator.excludes())
        withForcedTypes(generator.forcedTypes(basePackageName.get()))
        withEmbeddables(generator.embeddables())
        // Fix compiler warnings for PostGIS functions; see https://github.com/jOOQ/jOOQ/issues/8587
        withTableValuedFunctionsAsTables(false)
      }

      generate.apply {
        isDaos = true
        isEmbeddables = true
        // The configuration hash varies across checkouts and prevents Kotlin build cache hits.
        isGeneratedAnnotationConfigurationHash = false
        isJavaTimeTypes = true
        isKotlinSetterJvmNameAnnotationsOnIsPrefix = false
        isPojos = true
        isPojosAsKotlinDataClasses = true
        isRecords = true
        isRoutines = false
        isSpringAnnotations = true
      }
    }

    flywayProperties.put("flyway.placeholders.jsonColumnType", "JSONB")
    flywayProperties.put("flyway.placeholders.uuidColumnType", "UUID")
  }
}

jooq {
  withContainer {
    image {
      val postgresDockerRepository = providers.gradleProperty("postgresDockerRepository").get()
      val postgresDockerTag = providers.gradleProperty("postgresDockerTag").get()

      name = "$postgresDockerRepository:$postgresDockerTag"
    }
  }
}

java {
  toolchain { languageVersion = JavaLanguageVersion.of(27) }
  targetCompatibility = JavaVersion.VERSION_27
}

tasks.withType<KotlinCompile> {
  compilerOptions {
    // Kotlin and Java target compatibility must be the same.
    jvmTarget = JvmTarget.JVM_27
    allWarningsAsErrors = true
    extraWarnings = true

    // No need to generate code that's binary-compatible with earlier Kotlin versions
    jvmDefault = JvmDefaultMode.NO_COMPATIBILITY

    // jOOQ generated code has redundant modifiers
    freeCompilerArgs.add("-Xwarning-level=REDUNDANT_MODALITY_MODIFIER:disabled")
    freeCompilerArgs.add("-Xwarning-level=REDUNDANT_VISIBILITY_MODIFIER:disabled")
  }
}
