plugins { kotlin("jvm") }

repositories { mavenCentral() }

val detektVersion = providers.gradleProperty("detektVersion").get()

dependencies {
  compileOnly("dev.detekt:detekt-api:$detektVersion")
  testImplementation("dev.detekt:detekt-test:$detektVersion")
  testImplementation("dev.detekt:detekt-test-junit:$detektVersion")
  testImplementation(kotlin("test-junit5"))
  testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
}

tasks.test {
  useJUnitPlatform()
  // Root test filters usually select only server tests.
  filter.isFailOnNoMatchingTests = false
}
