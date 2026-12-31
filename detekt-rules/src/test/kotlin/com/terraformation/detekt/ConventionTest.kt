package com.terraformation.detekt

import dev.detekt.api.Config
import dev.detekt.test.junit.KotlinCoreEnvironmentTest
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.KotlinEnvironmentContainer
import kotlin.test.Test
import kotlin.test.assertEquals

@KotlinCoreEnvironmentTest
class ConventionTest(private val environment: KotlinEnvironmentContainer) {
  @Test
  fun `only distant references to the owning implicit parameter are flagged`() {
    val findings =
        DistantImplicitParameter(Config.empty)
            .lintWithContext(
                environment,
                """
                fun check(values: List<String>) {
                  values.forEach { println(it)
                    println(it)
                    values.forEach { println(it) }
                    values.forEach { name -> println(it + name) }
                    run { println(it) }
                    values.forEach { it ->
                      println("explicit")
                      println(it)
                    }
                    val it = "local"
                    println(it)
                  }
                }
                """
                    .trimIndent(),
            )
    assertEquals(listOf(5, 6), findings.map { it.entity.location.source.line })
  }

  @Test
  fun `only single-line conditions whose result is used may omit braces`() {
    val findings =
        IfBranchBraces(Config.empty)
            .lintWithContext(
                environment,
                """
                fun check(ok: Boolean): String {
                  if (ok) println(1)
                  if (ok) println(1) else println(2)
                  val text = if (ok) "yes" else "no"
                  if (ok) { println(text) } else if (!ok) { println(2) }
                  return if (ok) {
                    text
                  } else if (!ok) "other" else "fallback"
                }
                """
                    .trimIndent(),
            )
    assertEquals(listOf(2, 3, 8), findings.map { it.entity.location.source.line })
  }
}
