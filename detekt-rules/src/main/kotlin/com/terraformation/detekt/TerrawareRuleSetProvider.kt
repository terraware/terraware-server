package com.terraformation.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.RequiresAnalysisApi
import dev.detekt.api.Rule
import dev.detekt.api.RuleSet
import dev.detekt.api.RuleSetId
import dev.detekt.api.RuleSetProvider
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.expressions.isUsedAsExpression
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulSymbol
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.containingSymbol
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression

class TerrawareRuleSetProvider : RuleSetProvider {
  override val ruleSetId = RuleSetId("terraware")

  override fun instance() = RuleSet(ruleSetId, listOf(::DistantImplicitParameter, ::IfBranchBraces))
}

internal class DistantImplicitParameter(config: Config) :
    Rule(config, "Name lambda parameters referenced more than one line below the opening brace."),
    RequiresAnalysisApi {
  @OptIn(KaExperimentalApi::class)
  override fun visitSimpleNameExpression(expression: KtSimpleNameExpression) {
    super.visitSimpleNameExpression(expression)
    if (expression.getReferencedName() != "it") {
      return
    }

    val owner =
        analyze(expression) {
          val parameter = expression.resolveSuccessfulSymbol() as? KaValueParameterSymbol
          if (parameter?.isImplicitLambdaParameter == true) {
            parameter.containingSymbol?.psi
          } else {
            null
          }
        } ?: return
    val document = expression.containingFile.viewProvider.document ?: return
    if (
        document.getLineNumber(expression.textOffset) >
            document.getLineNumber(owner.textRange.startOffset) + 1
    ) {
      report(Finding(Entity.from(expression), description))
    }
  }
}

internal class IfBranchBraces(config: Config) :
    Rule(config, "Use braces on every branch of if statements and multiline if expressions."),
    RequiresAnalysisApi {
  override fun visitIfExpression(expression: KtIfExpression) {
    super.visitIfExpression(expression)
    val parent = expression.parent.parent as? KtIfExpression
    if (parent?.`else` == expression) {
      return
    }

    if (
        !expression.textContains('\n') &&
            expression.`else` != null &&
            analyze(expression) { expression.isUsedAsExpression }
    ) {
      return
    }

    var branch: KtIfExpression? = expression
    while (branch != null) {
      val otherwise = branch.`else`
      if (
          branch.then !is KtBlockExpression ||
              (otherwise != null && otherwise !is KtIfExpression && otherwise !is KtBlockExpression)
      ) {
        report(Finding(Entity.from(branch.ifKeyword), description))
      }
      branch = otherwise as? KtIfExpression
    }
  }
}
