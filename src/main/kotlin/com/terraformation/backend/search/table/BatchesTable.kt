package com.terraformation.backend.search.table

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.db.default_schema.tables.references.FACILITIES
import com.terraformation.backend.db.default_schema.tables.references.PROJECTS
import com.terraformation.backend.db.default_schema.tables.references.SPECIES
import com.terraformation.backend.db.nursery.BatchId
import com.terraformation.backend.db.nursery.BatchStage
import com.terraformation.backend.db.nursery.tables.references.BATCHES
import com.terraformation.backend.db.nursery.tables.references.BATCH_STAGE_DETAILS
import com.terraformation.backend.db.nursery.tables.references.BATCH_SUB_LOCATIONS
import com.terraformation.backend.db.nursery.tables.references.BATCH_WITHDRAWALS
import com.terraformation.backend.db.seedbank.tables.references.ACCESSIONS
import com.terraformation.backend.search.SearchTable
import com.terraformation.backend.search.SublistField
import com.terraformation.backend.search.field.SearchField
import com.terraformation.backend.search.field.column
import org.jooq.Condition
import org.jooq.Field
import org.jooq.OrderField
import org.jooq.Record
import org.jooq.Table
import org.jooq.TableField
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType

class BatchesTable(private val tables: SearchTables) : SearchTable() {
  override val primaryKey: TableField<out Record, out Any?>
    get() = BATCHES.ID

  override val sublists: List<SublistField> by lazy {
    with(tables) {
      listOf(
          accessions.asSingleValueSublist("accession", BATCHES.ACCESSION_ID, ACCESSIONS.ID),
          facilities.asSingleValueSublist("facility", BATCHES.FACILITY_ID, FACILITIES.ID),
          projects.asSingleValueSublist("project", BATCHES.PROJECT_ID, PROJECTS.ID),
          species.asSingleValueSublist("species", BATCHES.SPECIES_ID, SPECIES.ID),
          batchSubLocations.asMultiValueSublist(
              "subLocations",
              BATCHES.ID,
              BATCH_SUB_LOCATIONS.BATCH_ID,
          ),
          batchStageDetails.asMultiValueSublist(
              "stageDetails",
              BATCHES.ID,
              BATCH_STAGE_DETAILS.BATCH_ID,
          ),
          batchWithdrawals.asMultiValueSublist(
              "withdrawals",
              BATCHES.ID,
              BATCH_WITHDRAWALS.BATCH_ID,
          ),
      )
    }
  }

  private fun totalQuantityWithdrawnField(table: Table<*>): Field<Long?> =
      DSL.coalesce(
          DSL.field(
                  DSL.select(
                          DSL.sum(
                              BATCH_WITHDRAWALS.READY_QUANTITY_WITHDRAWN.plus(
                                      BATCH_WITHDRAWALS.ACTIVE_GROWTH_QUANTITY_WITHDRAWN,
                                  )
                                  .plus(BATCH_WITHDRAWALS.HARDENING_OFF_QUANTITY_WITHDRAWN),
                          ),
                      )
                      .from(BATCH_WITHDRAWALS)
                      .where(BATCH_WITHDRAWALS.BATCH_ID.eq(table.column(BATCHES.ID))),
              )
              .cast(SQLDataType.BIGINT),
          DSL.value(0),
      )

  private fun quantityField(table: Table<*>, stage: BatchStage): Field<Int?> =
      DSL.field(
          DSL.select(BATCH_STAGE_DETAILS.QUANTITY)
              .from(BATCH_STAGE_DETAILS)
              .where(BATCH_STAGE_DETAILS.BATCH_ID.eq(table.column(BATCHES.ID)))
              .and(BATCH_STAGE_DETAILS.STAGE_ID.eq(stage)),
      )

  // This needs to be lazy-initialized because aliasField() references the list of sublists
  override val fields: List<SearchField> by lazy {
    listOf(
        integerField("activeGrowthQuantity") { table ->
          quantityField(table, BatchStage.ActiveGrowth)
        },
        dateField("addedDate", BATCHES.ADDED_DATE),
        upperCaseTextField("batchNumber", BATCHES.BATCH_NUMBER),
        integerField("germinatingQuantity") { table ->
          quantityField(table, BatchStage.Germinating)
        },
        integerField("germinationRate", BATCHES.GERMINATION_RATE),
        dateField("germinationStartedDate", BATCHES.GERMINATION_STARTED_DATE),
        integerField("hardeningOffQuantity") { table ->
          quantityField(table, BatchStage.HardeningOff)
        },
        idWrapperField("id", BATCHES.ID, ::BatchId),
        idWrapperField("initialBatchId", BATCHES.INITIAL_BATCH_ID, ::BatchId),
        integerField("lossRate", BATCHES.LOSS_RATE),
        textField("notes", BATCHES.NOTES),
        integerField("notReadyQuantity") { table ->
          quantityField(table, BatchStage.ActiveGrowth)
        },
        dateField("readyByDate", BATCHES.READY_BY_DATE),
        integerField("readyQuantity") { table ->
          quantityField(table, BatchStage.Ready)
        },
        dateField("seedsSownDate", BATCHES.SEEDS_SOWN_DATE),
        enumField("substrate", BATCHES.SUBSTRATE_ID),
        textField("substrateNotes", BATCHES.SUBSTRATE_NOTES),
        integerField("totalQuantity") { table ->
          quantityField(table, BatchStage.Ready)
              .plus(quantityField(table, BatchStage.ActiveGrowth))
              .plus(quantityField(table, BatchStage.HardeningOff))
        },
        enumField("treatment", BATCHES.TREATMENT_ID),
        textField("treatmentNotes", BATCHES.TREATMENT_NOTES),
        longField("totalQuantityWithdrawn", ::totalQuantityWithdrawnField),
        integerField("version", BATCHES.VERSION, localize = false),
    )
  }

  override fun conditionForVisibility(table: Table<*>): Condition {
    return table.column(BATCHES.FACILITY_ID).`in`(currentUser().facilityRoles.keys)
  }

  override val defaultOrderFields: List<OrderField<*>>
    get() = listOf(BATCHES.BATCH_NUMBER, BATCHES.ID)
}
