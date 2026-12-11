package com.terraformation.backend.accelerator.model

enum class ReportingField(val labelKey: String, val multiline: Boolean = false) {
  Active("active"),
  Category("category"),
  Cumulative("cumulative"),
  Decimal("decimal"),
  Definition("definition", multiline = true),
  Frequency("frequency"),
  Level("level"),
  LogframeUrl("logframeUrl"),
  Name("name"),
  Notes("notes", multiline = true),
  PrimaryDataSource("primaryDataSource"),
  RefId("refId"),
  ReportingEndDate("reportingEndDate"),
  ReportingStartDate("reportingStartDate"),
  TargetPlanningMethod("targetPlanningMethod"),
  Unit("unit"),
  ;

  fun change(from: Any?, to: Any?): ReportingChange? =
      when {
        from == to -> null
        multiline -> ReportingChange(this)
        else -> ReportingChange(this, from, to)
      }
}

data class ReportingChange(
    val field: ReportingField,
    val from: Any? = null,
    val to: Any? = null,
)
