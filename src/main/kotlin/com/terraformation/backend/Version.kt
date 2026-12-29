package com.terraformation.backend

val VERSION = Application::class.java.getResource("/terraware-version.txt")!!.readText().trim()
