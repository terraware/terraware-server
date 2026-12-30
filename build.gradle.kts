import com.github.gradle.node.npm.task.NpmTask
import com.github.gradle.node.task.NodeTask
import com.github.jk1.license.filter.LicenseBundleNormalizer
import com.github.jk1.license.render.InventoryHtmlReportRenderer
import com.terraformation.gradle.PostgresDockerConfigTask
import com.terraformation.gradle.VersionFileTask
import com.terraformation.gradle.computeGitVersion
import org.apache.tools.ant.filters.FixCrLfFilter
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.springframework.boot.gradle.tasks.bundling.BootJar

plugins {
  kotlin("jvm")
  kotlin("plugin.spring")
  `jvm-test-suite`

  // kapt is required to build the metadata for application.yaml autocomplete of our
  // config settings, but slows the build down significantly; disable it by default.
  // Uncomment the kapt line in the dependencies block if you enable this.
  // kotlin("kapt")

  id("com.diffplug.spotless") version "8.12.0"
  id("org.springframework.boot") version "4.2.1"
  id("io.spring.dependency-management") version "1.1.7"

  // Add the build target to generate Swagger docs
  id("com.github.johnrengelman.processes") version "0.5.0"
  id("org.springdoc.openapi-gradle-plugin") version "2.1.0"

  id("com.github.jk1.dependency-license-report") version "3.1.6"
}

buildscript {
  // The MJML -> HTML translator for email messages is a Node.js utility. This plugin is a
  // dependency of buildSrc, but we need it here as well so we can configure it.
  apply(plugin = "com.github.node-gradle.node")
}

group = "com.terraformation"

version = computeGitVersion("0.1")

// Required by ktor 3.5.0; overrides version from Spring Boot 3.5.14
extra["kotlin-coroutines.version"] = "1.11.0"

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
  val awsSdkVersion = providers.gradleProperty("awsSdkVersion").get()
  val flywayVersion = providers.gradleProperty("flywayVersion").get()
  val geoToolsVersion = providers.gradleProperty("geoToolsVersion").get()
  val jooqVersion = providers.gradleProperty("jooqVersion").get()
  val jtsVersion = providers.gradleProperty("jtsVersion").get()
  val ktorVersion = providers.gradleProperty("ktorVersion").get()
  val postgresJdbcVersion = providers.gradleProperty("postgresJdbcVersion").get()
  val springDocVersion = providers.gradleProperty("springDocVersion").get()

  implementation(project(":schema"))

  implementation("org.springframework.boot:spring-boot-starter-actuator")
  implementation("org.springframework.boot:spring-boot-starter-flyway")
  implementation("org.springframework.boot:spring-boot-starter-freemarker")
  implementation("org.springframework.boot:spring-boot-starter-jooq")
  implementation("org.springframework.boot:spring-boot-starter-mail")
  implementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")
  implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
  implementation("org.springframework.boot:spring-boot-starter-security")
  implementation("org.springframework.boot:spring-boot-starter-session-jdbc")
  implementation("org.springframework.boot:spring-boot-starter-thymeleaf")
  implementation("org.springframework.boot:spring-boot-starter-validation")
  implementation("org.springframework.boot:spring-boot-starter-webflux")
  implementation("org.springframework.boot:spring-boot-starter-webmvc")

  implementation(platform("io.awspring.cloud:spring-cloud-aws-dependencies:4.2.2"))
  implementation("io.awspring.cloud:spring-cloud-aws-starter-sqs")

  implementation("ch.qos.logback.access:logback-access-tomcat:2.0.16")
  implementation("com.drewnoakes:metadata-extractor:2.22.0")
  implementation("com.dropbox.core:dropbox-core-sdk:8.0.2")
  implementation("com.google.api-client:google-api-client:2.9.4")
  implementation("com.google.auth:google-auth-library-oauth2-http:1.61.0")
  implementation("com.google.apis:google-api-services-drive:v3-rev20261211-2.9.4")
  implementation("com.opencsv:opencsv:5.12.0")
  implementation("com.squarespace.cldr-engine:cldr-engine:1.16.0")
  implementation("commons-codec:commons-codec:1.23.0")
  implementation("com.webauthn4j:webauthn4j-core:0.32.1.RELEASE")
  implementation("commons-validator:commons-validator:1.11.0")
  implementation("dev.akkinoc.spring.boot:logback-access-spring-boot-starter:5.2.0")
  implementation("io.ktor:ktor-client-auth:$ktorVersion")
  implementation("io.ktor:ktor-client-content-negotiation:$ktorVersion")
  implementation("io.ktor:ktor-client-java:$ktorVersion")
  implementation("io.ktor:ktor-serialization-jackson3:$ktorVersion")
  implementation("io.swagger.core.v3:swagger-annotations:3.0.0")
  implementation("jakarta.inject:jakarta.inject-api:2.0.1")
  implementation("jakarta.ws.rs:jakarta.ws.rs-api:4.0.0")
  implementation("net.coobird:thumbnailator:0.4.21")
  implementation("net.sf.geographiclib:GeographicLib-Java:2.1")
  implementation("org.apache.commons:commons-statistics-distribution:1.3")
  implementation("org.apache.tika:tika-core:4.3.0")
  implementation("org.apache.tika:tika-parser-audiovideo-module:4.3.0")
  implementation("org.bouncycastle:bcpkix-jdk18on:1.87")
  implementation("org.flywaydb:flyway-core:$flywayVersion")
  implementation("org.flywaydb:flyway-database-postgresql:$flywayVersion")
  implementation("org.geotools:gt-epsg-hsql:$geoToolsVersion")
  implementation("org.geotools:gt-geojson:$geoToolsVersion")
  implementation("org.geotools:gt-shapefile:$geoToolsVersion")
  implementation("org.geotools:gt-xml:$geoToolsVersion")
  implementation("org.geotools.xsd:gt-xsd-core:$geoToolsVersion")
  implementation("org.geotools.xsd:gt-xsd-kml:$geoToolsVersion")
  implementation("org.glassfish.jersey.core:jersey-common:4.0.3")
  implementation("org.jobrunr:jobrunr-spring-boot-4-starter:9.1.1")
  implementation("org.jooq:jooq:$jooqVersion")
  implementation("org.locationtech.jts:jts-core:$jtsVersion")
  implementation("org.locationtech.jts.io:jts-io-common:$jtsVersion")
  implementation("net.logstash.logback:logstash-logback-encoder:9.0")
  implementation(kotlin("reflect"))
  implementation("org.postgresql:postgresql:$postgresJdbcVersion")
  implementation(platform("software.amazon.awssdk:bom:$awsSdkVersion"))
  implementation("software.amazon.awssdk:sesv2")
  implementation("software.amazon.awssdk:rds")
  implementation("software.amazon.awssdk:s3")
  implementation("software.amazon.awssdk:sts")
  implementation("software.amazon.jdbc:aws-advanced-jdbc-wrapper:4.8.0")
  implementation("tools.jackson.dataformat:jackson-dataformat-xml")

  implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:$springDocVersion")

  testImplementation("com.webauthn4j:webauthn4j-test:0.32.1.RELEASE")
  testImplementation("io.ktor:ktor-client-mock:$ktorVersion")
  testImplementation("io.mockk:mockk:1.14.13")
  testImplementation("org.geotools:gt-epsg-hsql:$geoToolsVersion")
  testImplementation("org.hsqldb:hsqldb:2.7.4")
  testImplementation("org.junit.platform:junit-platform-launcher")
  testImplementation("org.springframework.boot:spring-boot-starter-jooq-test")
  testImplementation("org.springframework.boot:spring-boot-starter-security-test")
  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
  testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
  testImplementation("org.springframework.security:spring-security-test")
  testImplementation(platform("org.testcontainers:testcontainers-bom:2.0.5"))
  testImplementation("org.testcontainers:testcontainers-junit-jupiter")
  testImplementation("org.testcontainers:testcontainers-postgresql")

  developmentOnly("org.springframework.boot:spring-boot-devtools")
  developmentOnly("com.h2database:h2")
}

tasks.register("downloadDependencies") {
  fun ConfigurationContainer.resolvableFiles() = filter {
    it.isCanBeResolved && !it.name.contains("Metadata")
  }
      .map { config ->
        config.incoming.artifactView { componentFilter { it !is ProjectComponentIdentifier } }.files
      }

  val dependencyFiles =
      files(configurations.resolvableFiles(), buildscript.configurations.resolvableFiles())
  inputs.files(dependencyFiles).withPropertyName("dependencyFiles")
  doLast {}
}

testing {
  suites {
    getByName<JvmTestSuite>("test") {
      useJUnitJupiter()

      targets {
        all {
          testTask.configure {
            jvmArgs(
                "-Dfile.encoding=UTF-8",
                "-Djava.awt.headless=true",
                "-Duser.country=US",
                "-Xmx5120m",
                // For MockK, which needs to stub out final fields.
                "--enable-final-field-mutation=ALL-UNNAMED",
                // Suppress log spew on SQL exceptions with AWS driver wrapper
                "-Daws.jdbc.config.exception.context.enabled=false",
            )
            systemProperty("java.locale.providers", "SPI,CLDR")
            testLogging { exceptionFormat = TestExceptionFormat.FULL }

            // Reuse the test database container across local test runs unless the developer has
            // explicitly configured reuse. CI builds always use a new container.
            if (
                !providers.environmentVariable("CI").isPresent &&
                    !providers.environmentVariable("TESTCONTAINERS_REUSE_ENABLE").isPresent
            ) {
              environment("TESTCONTAINERS_REUSE_ENABLE", "true")
            }
          }
        }
      }
    }
  }
}

val generateVersionFile = tasks.register<VersionFileTask>("generateVersionFile")

val generatePostgresDockerConfig =
    tasks.register<PostgresDockerConfigTask>("generatePostgresDockerConfig")

val renderGibberishTask =
    tasks.register<com.terraformation.gradle.RenderGibberishTask>("renderGibberish")

val corepackDir = layout.buildDirectory.dir("corepack")
val corepackScript = corepackDir.map { it.file("node_modules/corepack/dist/corepack.js") }
val corepackVersion = providers.gradleProperty("corepackVersion").get()
val corepackEnvironment =
    mapOf(
        "COREPACK_HOME" to layout.projectDirectory.dir(".yarn/corepack").asFile.absolutePath,
        "COREPACK_ENABLE_AUTO_PIN" to "0",
        "COREPACK_ENABLE_DOWNLOAD_PROMPT" to "0",
    )
val installCorepack =
    tasks.register<NpmTask>("installCorepack") {
      args.set(
          corepackDir.map {
            listOf(
                "install",
                "--prefix",
                it.asFile.absolutePath,
                "--no-save",
                "--no-package-lock",
                "--ignore-scripts",
                "corepack@$corepackVersion",
            )
          }
      )
      outputs.dir(corepackDir)
    }
val installYarnDependencies =
    tasks.register<NodeTask>("installYarnDependencies") {
      dependsOn(installCorepack)
      script.set(corepackScript)
      args.set(listOf("yarn", "install", "--immutable"))
      environment.putAll(corepackEnvironment)
    }
val renderMjmlTask =
    tasks.register<com.terraformation.gradle.RenderMjmlTask>("renderMjml") {
      dependsOn(installYarnDependencies)
      corepack.set(corepackScript)
      environment.set(corepackEnvironment)
    }

tasks {
  processResources {
    from(generateVersionFile)
    dependsOn(renderGibberishTask)
    dependsOn(renderMjmlTask)
    exclude("**/*.mjml")

    // We want the CSV files we serve to users to have DOS-style line endings. The copySpec
    // structure here is to work around IDEA-296490.
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    with(
        copySpec {
          from("src/main/resources") {
            include("csv/*.csv")
            filter<FixCrLfFilter>("eol" to FixCrLfFilter.CrLf.newInstance("crlf"))
          }
        }
    )
  }
}

// Keep the API layer off the core compiler classpath. Both outputs ship in the same jar.
val backend = "com/terraformation/backend"
val endpoints =
    org.gradle.api.tasks.util.PatternSet().apply {
      include("$backend/admin/**/*.kt", "$backend/*/api/**/*.kt")
      exclude(
          "$backend/eventlog/api/**",
          "$backend/file/api/MediaKind.kt",
          "$backend/customer/api/UserSecurityController.kt",
      )
    }
val coreClasses =
    files(tasks.named<KotlinCompile>("compileKotlin").flatMap { it.destinationDirectory })
val web =
    sourceSets.create("web") {
      compileClasspath = configurations.compileClasspath.get() + coreClasses
    }

kotlin.sourceSets.getByName("web").kotlin.apply {
  srcDir("src/main/kotlin")
  include(endpoints.asSpec)
}

kotlin.sourceSets.getByName("main").kotlin.apply {
  val spec = endpoints.asSpec
  exclude { !it.isDirectory && spec.isSatisfiedBy(it) }
}

val webClasses =
    tasks
        .named<KotlinCompile>("compileWebKotlin") {
          friendPaths.from(coreClasses)
        }
        .flatMap { it.destinationDirectory }

sourceSets.main.get().output.dir(webClasses)

tasks.classes { dependsOn(web.classesTaskName) }

// Compile fixtures alongside the controllers, then compile domain tests concurrently.
// Keep one JUnit task, classpath and test selection policy for all groups.
val fixtures =
    listOf(
        "$backend/*.kt",
        "$backend/db/*.kt",
        "$backend/api/ControllerIntegrationTest.kt",
        "$backend/util/*.kt",
        "$backend/auth/InMemoryKeycloakAdminClient.kt",
        "$backend/file/InMemoryFileStore.kt",
        "$backend/tracking/model/PlantingSiteBuilder.kt",
        "$backend/seedbank/db/AccessionImporterTest.kt",
        "$backend/species/db/GbifImporterTest.kt",
        "org/**/*.kt",
    )

fun testGroup(name: String, patterns: List<String>, friends: FileCollection): FileCollection {
  val group =
      sourceSets.create(name) {
        compileClasspath = configurations.testCompileClasspath.get() + friends
      }
  kotlin.sourceSets.getByName(name).kotlin.apply {
    srcDir("src/test/kotlin")
    include(patterns)
    if (name != "fixtures") exclude(fixtures)
  }
  kotlin.sourceSets.getByName("test").kotlin.exclude(patterns)
  val classes =
      tasks
          .named<KotlinCompile>(group.getCompileTaskName("kotlin")) {
            friendPaths.from(friends)
          }
          .flatMap { it.destinationDirectory }
  sourceSets.test.get().output.dir(classes)
  tasks.testClasses { dependsOn(group.classesTaskName) }
  tasks.test { testClassesDirs += files(classes) }
  return files(classes)
}

val fixtureClasses = testGroup("fixtures", fixtures, coreClasses)

sourceSets.getByName("fixtures").java.srcDir("build/generated-test/kotlin")

tasks.named("compileFixturesKotlin") { dependsOn(generatePostgresDockerConfig) }

val testFriends = coreClasses + files(webClasses) + fixtureClasses

testGroup("fieldTests", listOf("$backend/tracking/**", "$backend/nursery/**"), testFriends)

testGroup(
    "projectTests",
    listOf(
        "$backend/customer/**",
        "$backend/accelerator/**",
        "$backend/seedbank/**",
        "$backend/eventlog/db/EventUpgradeUtilsTest.kt",
    ),
    testFriends,
)

sourceSets.test.get().compileClasspath += fixtureClasses

tasks.named<KotlinCompile>("compileTestKotlin") {
  friendPaths.from(fixtureClasses, webClasses)
}

java {
  toolchain { languageVersion = JavaLanguageVersion.of(27) }
  targetCompatibility = JavaVersion.VERSION_27
}

node {
  download = true
  version = file(".nvmrc").readText().trim()
}

tasks.withType<KotlinCompile> {
  compilerOptions {
    // Kotlin and Java target compatibility must be the same.
    jvmTarget = JvmTarget.JVM_27
    allWarningsAsErrors = true
    extraWarnings = true

    // No need to generate code that's binary-compatible with earlier Kotlin versions
    jvmDefault = JvmDefaultMode.NO_COMPATIBILITY
  }
}

tasks.getByName<BootJar>("bootJar") {
  // Don't package local development settings in the distribution.
  exclude("application-dev*.yaml")
}

spotless {
  val ktfmtVersion = providers.gradleProperty("ktfmtVersion").get()
  kotlin {
    ktfmt(ktfmtVersion)
    target("src/**/*.kt", "buildSrc/**/*.kt", "jooq/**/*.kt", "schema/src/**/*.kt")
  }
  kotlinGradle {
    ktfmt(ktfmtVersion)
    target("*.gradle.kts", "buildSrc/*.gradle.kts", "jooq/*.gradle.kts", "schema/*.gradle.kts")
  }
  flexmark {
    target("*.md", "buildSrc/*.md", "docs/*.md", "src/**/*.md")
    flexmark()
  }

  format("sql") {
    target("src/**/*.sql")
    // Skip historical SQL files since some of them don't match Spotless formatting rules,
    // but we can't edit them because it would cause their checksums to change.
    targetExclude("src/main/resources/db/migration/numbered/**/*.sql")
    endWithNewline()
    trimTrailingWhitespace()
  }
}

val apiDocsClasspath =
    sourceSets.main.get().runtimeClasspath.filter { "spring-boot-devtools" !in it.name }

// Let CI start the docs server alongside tests without concurrent Gradle invocations.
tasks.register("writeApiDocsClasspath") {
  val classpath = apiDocsClasspath
  val destination = layout.buildDirectory.file("apidoc-classpath")
  inputs.files(classpath)
  doLast { destination.get().asFile.writeText(classpath.asPath) }
}

openApi {
  // Run the server on a port that's unlikely to already be in use.
  val listenPort = 32109

  customBootRun {
    // Use application-apidoc.yaml for application configuration.
    jvmArgs.add("-Dspring.profiles.active=apidoc")

    jvmArgs.add("-Djava.locale.providers=SPI,CLDR")
    jvmArgs.add("-Dserver.port=$listenPort")

    // Spring Boot Devtools aren't useful for a one-shot server run, and they add log output.
    classpath.setFrom(apiDocsClasspath)
  }

  apiDocsUrl = "http://localhost:$listenPort/v3/api-docs.yaml"

  outputDir = projectDir
  outputFileName = "openapi.yaml"
}

// The springdoc plugin's tasks hold references to other tasks, which the configuration cache
// can't serialize.
tasks
    .matching {
      it.name in setOf("generateOpenApiDocs", "forkedSpringBootRun", "forkedSpringBootStop")
    }
    .configureEach { notCompatibleWithConfigurationCache("springdoc OpenAPI plugin") }

tasks.register<JavaExec>("generateFrontEndTestSession") {
  group = "Execution"
  description = "Generates a fake login session for the frontend integration test suite."
  classpath = sourceSets.test.get().runtimeClasspath
  mainClass = "com.terraformation.backend.customer.FrontEndTestSessionGeneratorKt"
}

licenseReport {
  configurations =
      project.configurations.filter { it.isCanBeResolved }.map { it.name }.toTypedArray()
  excludeBoms = true
  excludes =
      arrayOf(
          // Spring Boot has licenses in the individual dependencies, not the umbrella artifact.
          "org.springframework.boot:spring-boot-dependencies",
      )
  filters =
      arrayOf(LicenseBundleNormalizer("$projectDir/src/docs/license-normalizer-bundle.json", true))
  outputDir = "$projectDir/docs/license-report"
  renderers = arrayOf(InventoryHtmlReportRenderer())
}
