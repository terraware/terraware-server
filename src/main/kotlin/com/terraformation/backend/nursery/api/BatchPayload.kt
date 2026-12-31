package com.terraformation.backend.nursery.api

import com.fasterxml.jackson.annotation.JsonInclude
import com.terraformation.backend.db.default_schema.FacilityId
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.SeedTreatment
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.default_schema.SubLocationId
import com.terraformation.backend.db.nursery.BatchId
import com.terraformation.backend.db.nursery.BatchStage
import com.terraformation.backend.db.nursery.BatchSubstrate
import com.terraformation.backend.db.seedbank.AccessionId
import com.terraformation.backend.nursery.model.ExistingBatchModel
import com.terraformation.backend.nursery.model.StageTimeStats
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

data class BatchAccessionPayload(
    val accessionId: AccessionId?,
    val accessionNumber: String?,
)

data class BatchStageTimePayload(
    @Schema(
        description =
            "True if a manual quantity edit changed this stage's quantity, so its time in stage " +
                "can't be calculated."
    )
    val cleared: Boolean,
    @Schema(description = "Number of seedlings that contributed to the calculation of \"days\".")
    val countedQuantity: Int,
    @Schema(
        description =
            "Average number of days seedlings have spent in this stage, rounded to the nearest " +
                "day. 0 means less than one day. Null if no seedlings have been in this stage or " +
                "if a manual quantity edit made the time unknown."
    )
    val days: Int?,
    @Schema(
        description =
            "True if seedlings are currently in this stage, so the average will keep increasing."
    )
    val inProgress: Boolean,
) {
  constructor(
      now: Instant,
      stats: StageTimeStats,
  ) : this(
      cleared = stats.cleared,
      countedQuantity = stats.countedQuantity,
      days = stats.roundedDays(now),
      inProgress = stats.inProgress,
  )
}

data class BatchTimeInStagePayload(
    val germinating: BatchStageTimePayload,
    val activeGrowth: BatchStageTimePayload,
    val hardeningOff: BatchStageTimePayload,
    val ready: BatchStageTimePayload,
) {
  companion object {
    fun of(stats: Map<BatchStage, StageTimeStats>, now: Instant): BatchTimeInStagePayload? {
      if (stats.isEmpty()) {
        return null
      }

      fun payload(stage: BatchStage) =
          BatchStageTimePayload(now = now, stats = stats.getValue(stage))

      return BatchTimeInStagePayload(
          activeGrowth = payload(BatchStage.ActiveGrowth),
          germinating = payload(BatchStage.Germinating),
          hardeningOff = payload(BatchStage.HardeningOff),
          ready = payload(BatchStage.Ready),
      )
    }
  }
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class BatchPayload(
    @Schema(
        deprecated = true,
        description =
            "If this batch was created via a seed withdrawal, the ID of the seed accession it " +
                "came from. Use \"accessions\" instead of this.",
    )
    val accessionId: AccessionId?,
    @Schema(
        deprecated = true,
        description =
            "If this batch was created via a seed withdrawal, the accession number associated to " +
                "the seed accession it came from. Use \"accessions\" instead of this.",
    )
    val accessionNumber: String?,
    @Schema(
        description =
            "If this batch was created via a seed withdrawal, the list of accessions it came from."
    )
    val accessions: List<BatchAccessionPayload>,
    val activeGrowthQuantity: Int,
    val addedDate: LocalDate,
    val batchNumber: String,
    val facilityId: FacilityId,
    val germinatingQuantity: Int,
    val germinationRate: Int?,
    val germinationStartedDate: LocalDate?,
    val hardeningOffQuantity: Int,
    val id: BatchId,
    @Schema(
        description =
            "If this batch was created via a nursery transfer from another batch, the ID of the " +
                "batch it came from."
    )
    val initialBatchId: BatchId?,
    val latestObservedTime: Instant,
    val lossRate: Int?,
    val notes: String?,
    val projectId: ProjectId?,
    val readyByDate: LocalDate?,
    val readyQuantity: Int,
    val seedsSownDate: LocalDate?,
    val speciesId: SpeciesId,
    val subLocationIds: Set<SubLocationId>,
    val substrate: BatchSubstrate?,
    val substrateNotes: String?,
    @Schema(
        description =
            "How long seedlings have spent in each stage. Absent if the batch's history predates " +
                "time-in-stage tracking."
    )
    val timeInStage: BatchTimeInStagePayload?,
    val totalWithdrawn: Int,
    val treatment: SeedTreatment?,
    val treatmentNotes: String?,
    @Schema(
        description =
            "Increases every time a batch is updated. Must be passed as a parameter for certain " +
                "kinds of write operations to detect when a batch has changed since the client " +
                "last retrieved it."
    )
    val version: Int,
) {
  constructor(
      model: ExistingBatchModel,
      now: Instant,
  ) : this(
      accessionId = model.accessionNumbers.keys.firstOrNull(),
      accessionNumber = model.accessionNumbers.values.firstOrNull(),
      accessions = model.accessionNumbers.map { BatchAccessionPayload(it.key, it.value) },
      activeGrowthQuantity = model.activeGrowthQuantity,
      addedDate = model.addedDate,
      batchNumber = model.batchNumber,
      facilityId = model.facilityId,
      germinatingQuantity = model.germinatingQuantity,
      germinationRate = model.germinationRate,
      germinationStartedDate = model.germinationStartedDate,
      hardeningOffQuantity = model.hardeningOffQuantity,
      id = model.id,
      initialBatchId = model.initialBatchId,
      latestObservedTime = model.latestObservedTime.truncatedTo(ChronoUnit.SECONDS),
      lossRate = model.lossRate,
      notes = model.notes,
      projectId = model.projectId,
      readyByDate = model.readyByDate,
      readyQuantity = model.readyQuantity,
      seedsSownDate = model.seedsSownDate,
      speciesId = model.speciesId,
      subLocationIds = model.subLocationIds,
      substrate = model.substrate,
      substrateNotes = model.substrateNotes,
      timeInStage = BatchTimeInStagePayload.of(model.timeInStage, now),
      totalWithdrawn = model.totalWithdrawn,
      treatment = model.treatment,
      treatmentNotes = model.treatmentNotes,
      version = model.version,
  )
}
