package com.terraformation.backend.nursery.model

import com.terraformation.backend.db.default_schema.FacilityId
import com.terraformation.backend.db.nursery.BatchId
import com.terraformation.backend.db.nursery.WithdrawalId
import com.terraformation.backend.db.nursery.WithdrawalPurpose
import com.terraformation.backend.db.nursery.tables.pojos.BatchWithdrawalsRow
import com.terraformation.backend.db.nursery.tables.pojos.WithdrawalsRow
import com.terraformation.backend.db.tracking.DeliveryId
import com.terraformation.backend.db.tracking.PlantingSeasonId
import com.terraformation.backend.db.tracking.ScheduledPlantingDateId
import java.time.LocalDate

/**
 * The number of seedlings of each type that came from a single batch as part of a withdrawal. There
 * can be more than one of these per withdrawal.
 */
data class BatchWithdrawalModel(
    val batchId: BatchId,
    val destinationBatchId: BatchId? = null,
    val germinatingQuantityWithdrawn: Int = 0,
    val activeGrowthQuantityWithdrawn: Int = 0,
    val hardeningOffQuantityWithdrawn: Int = 0,
    val readyQuantityWithdrawn: Int = 0,
) {
  val totalWithdrawn: Int
    get() =
        germinatingQuantityWithdrawn +
            activeGrowthQuantityWithdrawn +
            hardeningOffQuantityWithdrawn +
            readyQuantityWithdrawn
}

/**
 * Information about a withdrawal as a whole.
 *
 * @param ID This class can represent a withdrawal we loaded from the database (in which case [ID]
 *   will be non-nullable) or a new withdrawal we want to insert (in which case [ID] will be a
 *   null-only type). Use [ExistingWithdrawalModel] and [NewWithdrawalModel] rather than specifying
 *   a type parameter at usage sites.
 */
data class WithdrawalModel<ID : WithdrawalId?>(
    val batchWithdrawals: List<BatchWithdrawalModel>,
    val customPurpose: String? = null,
    val deliveryId: DeliveryId? = null,
    val destinationFacilityId: FacilityId? = null,
    val facilityId: FacilityId,
    val id: ID,
    val notes: String? = null,
    val scheduledPlantingDateRequestId: ScheduledPlantingDateId? = null,
    val plantingSeasonId: PlantingSeasonId? = null,
    val purpose: WithdrawalPurpose,
    val withdrawnDate: LocalDate,
    val undoesWithdrawalId: WithdrawalId? = null,
    val undoneByWithdrawalId: WithdrawalId? = null,
) {
  init {
    require(customPurpose == null || purpose == WithdrawalPurpose.Other) {
      "Custom purpose is only allowed for Other withdrawals"
    }
    require((customPurpose?.trim()?.length ?: 0) <= 50) {
      "Custom purpose must be at most 50 characters"
    }
    if (batchWithdrawals.isEmpty()) {
      throw IllegalArgumentException("Withdrawals must come from at least one batch")
    }

    if (
        undoesWithdrawalId != null && purpose != WithdrawalPurpose.Undo ||
            undoesWithdrawalId == null && purpose == WithdrawalPurpose.Undo
    ) {
      throw IllegalArgumentException("Must specify original withdrawal ID if purpose is Undo")
    }

    if (
        plantingSeasonId != null &&
            purpose != WithdrawalPurpose.OutPlant &&
            purpose != WithdrawalPurpose.Undo
    ) {
      throw IllegalArgumentException(
          "Planting season may only be specified for out-plant or undo withdrawals",
      )
    }

    if (scheduledPlantingDateRequestId != null && plantingSeasonId == null) {
      throw IllegalArgumentException(
          "Must specify planting season ID if planting date request ID is specified",
      )
    }
  }
}

/** A withdrawal that hasn't been inserted into the database yet. */
typealias NewWithdrawalModel = WithdrawalModel<Nothing?>

/** A withdrawal that was loaded from the database. */
typealias ExistingWithdrawalModel = WithdrawalModel<WithdrawalId>

fun BatchWithdrawalsRow.toModel(): BatchWithdrawalModel =
    BatchWithdrawalModel(
        batchId = batchId!!,
        destinationBatchId = destinationBatchId,
        germinatingQuantityWithdrawn = germinatingQuantityWithdrawn!!,
        activeGrowthQuantityWithdrawn = activeGrowthQuantityWithdrawn!!,
        hardeningOffQuantityWithdrawn = hardeningOffQuantityWithdrawn!!,
        readyQuantityWithdrawn = readyQuantityWithdrawn!!,
    )

fun WithdrawalsRow.toModel(
    batchWithdrawals: List<BatchWithdrawalsRow>,
    undoneByWithdrawalId: WithdrawalId? = null,
    customPurpose: String? = null,
): ExistingWithdrawalModel =
    ExistingWithdrawalModel(
        batchWithdrawals = batchWithdrawals.map { it.toModel() },
        customPurpose = customPurpose,
        destinationFacilityId = destinationFacilityId,
        facilityId = facilityId!!,
        id = id!!,
        notes = notes,
        scheduledPlantingDateRequestId = scheduledPlantingDateRequestId,
        plantingSeasonId = plantingSeasonId,
        purpose = purposeId!!,
        withdrawnDate = withdrawnDate!!,
        undoesWithdrawalId = undoesWithdrawalId,
        undoneByWithdrawalId = undoneByWithdrawalId,
    )
