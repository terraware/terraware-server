pluginManagement {
  plugins { id("dev.detekt") version providers.gradleProperty("detektVersion").get() }
  repositories {
    mavenCentral()
    gradlePluginPortal()
  }

  resolutionStrategy {
    eachPlugin {
      if (requested.id.namespace?.startsWith("org.jetbrains.kotlin") == true) {
        useVersion(gradle.rootProject.property("kotlinVersion").toString())
      }
    }
  }

  includeBuild("jooq")
}

plugins {
  // Automatically downloads the correct JDK version if it's not installed locally.
  id("org.gradle.toolchains.foojay-resolver-convention") version ("1.0.0")
  id("com.github.burrunan.s3-build-cache") version "1.9.12"
}

rootProject.name = "terraware-server"

include("detekt-rules")

include("schema")

buildCache {
  local {
    isEnabled = true
  }

  remote<com.github.burrunan.s3cache.AwsS3BuildCache> {
    val isBuildkite = System.getenv("BUILDKITE") == "true"

    region = "us-west-2"
    bucket = "terraformation-buildkite-cache"
    prefix = "repo/terraware-server/build-cache/"
    lookupDefaultAwsCredentials = true

    isEnabled = isBuildkite
    isPush = isBuildkite
  }
}
