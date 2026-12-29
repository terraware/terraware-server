package com.terraformation.backend

// IDE builds may skip Gradle's resource processing.
val VERSION =
    Application::class.java.getResource("/terraware-version.txt")?.readText()?.trim() ?: "unknown"
