package com.terraformation.gradle

import java.nio.file.Files
import org.gradle.api.DefaultTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

abstract class VersionFileTask : DefaultTask() {
  @get:Input val version: String = "${project.version}"

  @get:OutputFile
  val outputFile = project.layout.buildDirectory.file("generated/terraware-version.txt")

  @TaskAction
  fun generate() {
    val path = outputFile.get().asFile.toPath()
    Files.createDirectories(path.parent)
    Files.writeString(path, "$version\n")
  }
}
