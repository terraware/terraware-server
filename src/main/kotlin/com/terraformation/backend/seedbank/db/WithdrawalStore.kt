package com.terraformation.backend.seedbank.db

import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.db.WithdrawalCustomPurposeHelper
import com.terraformation.backend.customer.model.TerrawareUser
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.AccessionNotFoundException
import com.terraformation.backend.db.WithdrawalNotFoundException
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.WithdrawalCustomPurposeId
import com.terraformation.backend.db.default_schema.WithdrawalCustomPurposeType
import com.terraformation.backend.db.default_schema.tables.references.USERS
import com.terraformation.backend.db.default_schema.tables.references.WITHDRAWAL_CUSTOM_PURPOSES
import com.terraformation.backend.db.seedbank.AccessionId
import com.terraformation.backend.db.seedbank.SeedQuantityUnits
import com.terraformation.backend.db.seedbank.WithdrawalId
import com.terraformation.backend.db.seedbank.WithdrawalPurpose
import com.terraformation.backend.db.seedbank.tables.references.ACCESSIONS
import com.terraformation.backend.db.seedbank.tables.references.WITHDRAWALS
import com.terraformation.backend.i18n.Messages
import com.terraformation.backend.log.perClassLogger
import com.terraformation.backend.seedbank.event.WithdrawalCreatedEvent
import com.terraformation.backend.seedbank.event.WithdrawalDeletedEvent
import com.terraformation.backend.seedbank.event.WithdrawalUpdatedEvent
import com.terraformation.backend.seedbank.event.WithdrawalUpdatedEventValues
import com.terraformation.backend.seedbank.model.AccessionHistoryModel
import com.terraformation.backend.seedbank.model.AccessionHistoryType
import com.terraformation.backend.seedbank.model.SeedQuantityModel
import com.terraformation.backend.seedbank.model.WithdrawalModel
import com.terraformation.backend.util.letIf
import com.terraformation.backend.util.nullIfEquals
import jakarta.inject.Named
import java.time.Clock
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL
import org.springframework.context.ApplicationEventPublisher

@Named
class WithdrawalStore(
    private val dslContext: DSLContext,
    private val clock: Clock,
    private val messages: Messages,
    private val parentFetcher: ParentFetcher,
    private val eventPublisher: ApplicationEventPublisher,
    private val withdrawalCustomPurposeHelper: WithdrawalCustomPurposeHelper,
) {
  private val log = perClassLogger()

  fun fetchOneById(withdrawalId: WithdrawalId): WithdrawalModel {
    val record =
        dslContext
            .select(
                WITHDRAWALS.asterisk(),
                USERS.FIRST_NAME,
                USERS.LAST_NAME,
                WITHDRAWAL_CUSTOM_PURPOSES.NAME,
            )
            .from(WITHDRAWALS)
            .leftJoin(USERS)
            .on(WITHDRAWALS.WITHDRAWN_BY.eq(USERS.ID))
            .leftJoin(WITHDRAWAL_CUSTOM_PURPOSES)
            .on(WITHDRAWAL_CUSTOM_PURPOSES.ID.eq(WITHDRAWALS.CUSTOM_PURPOSE_ID))
            .where(WITHDRAWALS.ID.eq(withdrawalId))
            .fetchOne() ?: throw WithdrawalNotFoundException(withdrawalId)

    requirePermissions { readAccession(record[WITHDRAWALS.ACCESSION_ID]!!) }

    return WithdrawalModel(
        record,
        TerrawareUser.makeFullName(record[USERS.FIRST_NAME], record[USERS.LAST_NAME]),
    )
  }

  fun fetchWithdrawals(accessionId: AccessionId): List<WithdrawalModel> {
    requirePermissions { readAccession(accessionId) }

    return dslContext
        .select(
            WITHDRAWALS.asterisk(),
            USERS.FIRST_NAME,
            USERS.LAST_NAME,
            WITHDRAWAL_CUSTOM_PURPOSES.NAME,
        )
        .from(WITHDRAWALS)
        .leftJoin(USERS)
        .on(WITHDRAWALS.WITHDRAWN_BY.eq(USERS.ID))
        .leftJoin(WITHDRAWAL_CUSTOM_PURPOSES)
        .on(WITHDRAWAL_CUSTOM_PURPOSES.ID.eq(WITHDRAWALS.CUSTOM_PURPOSE_ID))
        .where(WITHDRAWALS.ACCESSION_ID.eq(accessionId))
        .orderBy(WITHDRAWALS.DATE.desc(), WITHDRAWALS.CREATED_TIME.desc())
        .fetch()
        .map { record ->
          WithdrawalModel(
              record,
              TerrawareUser.makeFullName(record[USERS.FIRST_NAME], record[USERS.LAST_NAME]),
          )
        }
  }

  fun fetchHistory(accessionId: AccessionId): List<AccessionHistoryModel> {
    return with(WITHDRAWALS) {
      dslContext
          .select(
              BATCH_ID,
              CREATED_TIME,
              DATE,
              NOTES,
              PURPOSE_ID,
              STAFF_RESPONSIBLE,
              WITHDRAWN_BY,
              WITHDRAWN_QUANTITY,
              WITHDRAWN_UNITS_ID,
              USERS.FIRST_NAME,
              USERS.LAST_NAME,
              WITHDRAWAL_CUSTOM_PURPOSES.NAME,
          )
          .from(WITHDRAWALS)
          .leftJoin(USERS)
          .on(WITHDRAWALS.WITHDRAWN_BY.eq(USERS.ID))
          .leftJoin(WITHDRAWAL_CUSTOM_PURPOSES)
          .on(WITHDRAWAL_CUSTOM_PURPOSES.ID.eq(WITHDRAWALS.CUSTOM_PURPOSE_ID))
          .where(ACCESSION_ID.eq(accessionId))
          .orderBy(DATE, CREATED_TIME, ID)
          .fetch { record ->
            val quantity =
                SeedQuantityModel.of(record[WITHDRAWN_QUANTITY], record[WITHDRAWN_UNITS_ID])
            val purpose = record[PURPOSE_ID]
            val description =
                messages.historyAccessionWithdrawal(
                    quantity,
                    purpose,
                    record[WITHDRAWAL_CUSTOM_PURPOSES.NAME],
                )
            val type =
                if (purpose == WithdrawalPurpose.ViabilityTesting) {
                  AccessionHistoryType.ViabilityTesting
                } else {
                  AccessionHistoryType.Withdrawal
                }

            AccessionHistoryModel(
                batchId = record[BATCH_ID],
                createdTime = record[CREATED_TIME]!!,
                date = record[DATE]!!,
                description = description,
                fullName =
                    TerrawareUser.makeFullName(record[USERS.FIRST_NAME], record[USERS.LAST_NAME])
                        ?: record[STAFF_RESPONSIBLE],
                notes = record[NOTES],
                type = type,
                userId = record[WITHDRAWN_BY],
            )
          }
    }
  }

  fun withdrawalsMultiset(
      idField: Field<AccessionId?> = ACCESSIONS.ID
  ): Field<List<WithdrawalModel>> {
    return DSL.multiset(
            DSL.select(
                    WITHDRAWALS.asterisk(),
                    USERS.FIRST_NAME,
                    USERS.LAST_NAME,
                    WITHDRAWAL_CUSTOM_PURPOSES.NAME,
                )
                .from(WITHDRAWALS)
                .leftJoin(USERS)
                .on(WITHDRAWALS.WITHDRAWN_BY.eq(USERS.ID))
                .leftJoin(WITHDRAWAL_CUSTOM_PURPOSES)
                .on(WITHDRAWAL_CUSTOM_PURPOSES.ID.eq(WITHDRAWALS.CUSTOM_PURPOSE_ID))
                .where(WITHDRAWALS.ACCESSION_ID.eq(idField))
                .orderBy(WITHDRAWALS.DATE.desc(), WITHDRAWALS.CREATED_TIME.desc())
        )
        .convertFrom { result ->
          result.map { record ->
            WithdrawalModel(
                record,
                TerrawareUser.makeFullName(record[USERS.FIRST_NAME], record[USERS.LAST_NAME]),
            )
          }
        }
  }

  fun updateWithdrawals(
      accessionId: AccessionId,
      existingWithdrawals: Collection<WithdrawalModel>?,
      desiredWithdrawals: Collection<WithdrawalModel>?,
  ) {
    desiredWithdrawals?.forEach { it.validate() }

    val existingById = existingWithdrawals?.associateBy { it.id } ?: emptyMap()
    val desiredById =
        desiredWithdrawals?.filter { it.id != null }?.associateBy { it.id } ?: emptyMap()
    val newWithdrawals = desiredWithdrawals?.filter { it.id == null } ?: emptyList()
    val idsToDelete = existingById.keys - desiredById.keys
    val idsToUpdate = existingById.keys.intersect(desiredById.keys)

    val organizationId =
        parentFetcher.getOrganizationId(accessionId)
            ?: throw AccessionNotFoundException(accessionId)
    val facilityId =
        parentFetcher.getFacilityId(accessionId) ?: throw AccessionNotFoundException(accessionId)

    // For any withdrawals where withdrawnByUserId is being changed, the current user must have
    // permission to read the user in question in the organization.
    desiredWithdrawals
        .orEmpty()
        .filter { withdrawal ->
          withdrawal.id == null ||
              withdrawal.id !in existingById ||
              withdrawal.withdrawnByUserId != existingById[withdrawal.id]?.withdrawnByUserId
        }
        .mapNotNull { it.withdrawnByUserId }
        .distinct()
        .forEach { userId -> requirePermissions { readOrganizationUser(organizationId, userId) } }

    idsToUpdate.forEach { id ->
      val existing = existingById[id]!!
      val desired = desiredById[id]!!

      if (
          (existing.purpose == WithdrawalPurpose.ViabilityTesting || existing.purpose == null) xor
              (desired.purpose == WithdrawalPurpose.ViabilityTesting)
      ) {
        throw IllegalArgumentException(
            "Cannot change withdrawal purpose to or from Germination Testing"
        )
      }

      if (existing.viabilityTestId != desired.viabilityTestId) {
        throw IllegalArgumentException("Cannot change test ID of viability testing withdrawal")
      }
    }

    newWithdrawals.forEach { withdrawal ->
      if (
          withdrawal.purpose == WithdrawalPurpose.ViabilityTesting &&
              withdrawal.viabilityTestId == null
      ) {
        throw IllegalArgumentException("Viability testing withdrawals must have test IDs")
      }

      if (
          withdrawal.purpose != WithdrawalPurpose.ViabilityTesting &&
              withdrawal.viabilityTestId != null
      ) {
        throw IllegalArgumentException("Only viability testing withdrawals may have test IDs")
      }
    }

    with(WITHDRAWALS) {
      newWithdrawals.forEach { withdrawal ->
        val withdrawnByUserId =
            if (currentUser().canSetWithdrawalUser(accessionId)) {
              withdrawal.withdrawnByUserId ?: currentUser().userId
            } else {
              currentUser().userId
            }

        val customPurposeId =
            withdrawal.customPurpose?.let { findOrCreateCustomPurpose(organizationId, it) }

        val newId =
            dslContext
                .insertInto(WITHDRAWALS)
                .set(ACCESSION_ID, accessionId)
                .set(BATCH_ID, withdrawal.batchId)
                .set(CREATED_BY, currentUser().userId)
                .set(CREATED_TIME, clock.instant())
                .set(CUSTOM_PURPOSE_ID, customPurposeId)
                .set(DATE, withdrawal.date)
                .set(DESTINATION, withdrawal.destination)
                .set(ESTIMATED_COUNT, withdrawal.estimatedCount)
                .set(ESTIMATED_WEIGHT_QUANTITY, withdrawal.estimatedWeight?.quantity)
                .set(ESTIMATED_WEIGHT_UNITS_ID, withdrawal.estimatedWeight?.units)
                .set(VIABILITY_TEST_ID, withdrawal.viabilityTestId)
                .set(NOTES, withdrawal.notes)
                .set(PURPOSE_ID, withdrawal.purpose)
                .set(STAFF_RESPONSIBLE, withdrawal.staffResponsible)
                .set(UPDATED_TIME, clock.instant())
                .set(WITHDRAWN_BY, withdrawnByUserId)
                .set(WITHDRAWN_GRAMS, withdrawal.withdrawn?.grams)
                .set(WITHDRAWN_QUANTITY, withdrawal.withdrawn?.quantity)
                .set(WITHDRAWN_UNITS_ID, withdrawal.withdrawn?.units)
                .returning(ID)
                .fetchOne()
                ?.id

        log.debug(
            "Inserted withdrawal $newId for accession $accessionId with computed seed " +
                "count ${withdrawal.withdrawn}"
        )

        if (newId != null) {
          eventPublisher.publishEvent(
              WithdrawalCreatedEvent(
                  estimatedCount =
                      if (
                          withdrawal.withdrawn != null &&
                              withdrawal.withdrawn.units != SeedQuantityUnits.Seeds
                      ) {
                        withdrawal.estimatedCount
                      } else {
                        null
                      },
                  estimatedWeight =
                      if (withdrawal.withdrawn?.units == SeedQuantityUnits.Seeds) {
                        withdrawal.estimatedWeight
                      } else {
                        null
                      },
                  purpose = withdrawal.purpose,
                  customPurpose =
                      customPurposeId?.let { withdrawalCustomPurposeHelper.fetchNameById(it) },
                  date = withdrawal.date,
                  withdrawnQuantity = withdrawal.withdrawn,
                  batchId = withdrawal.batchId,
                  notes = withdrawal.notes,
                  staffResponsible = withdrawal.staffResponsible,
                  destination = withdrawal.destination,
                  viabilityTestId = withdrawal.viabilityTestId,
                  withdrawnByUserId = withdrawnByUserId,
                  withdrawalId = newId,
                  accessionId = accessionId,
                  facilityId = facilityId,
                  organizationId = organizationId,
              )
          )
        }
      }

      if (idsToDelete.isNotEmpty()) {
        log.debug("Deleting withdrawals from accession $accessionId with IDs $idsToDelete")
        dslContext
            .deleteFrom(WITHDRAWALS)
            .where(ID.`in`(idsToDelete))
            .and(ACCESSION_ID.eq(accessionId))
            .execute()

        idsToDelete.filterNotNull().forEach { withdrawalId ->
          eventPublisher.publishEvent(
              WithdrawalDeletedEvent(
                  withdrawalId = withdrawalId,
                  accessionId = accessionId,
                  facilityId = facilityId,
                  organizationId = organizationId,
              )
          )
        }
      }

      idsToUpdate.filterNotNull().forEach { withdrawalId ->
        val existing = existingById[withdrawalId]!!
        val desired = desiredById[withdrawalId]!!

        if (!existing.fieldsEqual(desired)) {
          log.debug("Updating withdrawal $withdrawalId for accession $accessionId")

          val withdrawnByUserId =
              if (currentUser().canSetWithdrawalUser(accessionId)) {
                desired.withdrawnByUserId ?: existing.withdrawnByUserId
              } else {
                existing.withdrawnByUserId
              }

          val customPurposeChanged = desired.customPurpose != existing.customPurpose
          val newCustomPurposeId =
              if (customPurposeChanged) {
                desired.customPurpose?.let { findOrCreateCustomPurpose(organizationId, it) }
              } else {
                null
              }
          val newCustomPurposeName =
              if (customPurposeChanged) {
                newCustomPurposeId?.let { withdrawalCustomPurposeHelper.fetchNameById(it) }
              } else {
                existing.customPurpose
              }

          dslContext
              .update(WITHDRAWALS)
              .set(DATE, desired.date)
              .letIf(customPurposeChanged) { it.set(CUSTOM_PURPOSE_ID, newCustomPurposeId) }
              .set(DESTINATION, desired.destination)
              .set(ESTIMATED_COUNT, desired.estimatedCount)
              .set(ESTIMATED_WEIGHT_QUANTITY, desired.estimatedWeight?.quantity)
              .set(ESTIMATED_WEIGHT_UNITS_ID, desired.estimatedWeight?.units)
              .set(NOTES, desired.notes)
              .set(PURPOSE_ID, desired.purpose)
              .set(STAFF_RESPONSIBLE, desired.staffResponsible)
              .set(UPDATED_TIME, clock.instant())
              .set(WITHDRAWN_BY, withdrawnByUserId)
              .set(WITHDRAWN_GRAMS, desired.withdrawn?.grams)
              .set(WITHDRAWN_QUANTITY, desired.withdrawn?.quantity)
              .set(WITHDRAWN_UNITS_ID, desired.withdrawn?.units)
              .where(ID.eq(withdrawalId))
              .and(ACCESSION_ID.eq(accessionId))
              .execute()

          val changedFrom =
              WithdrawalUpdatedEventValues(
                  customPurpose = existing.customPurpose.nullIfEquals(newCustomPurposeName),
                  date = existing.date.nullIfEquals(desired.date),
                  withdrawnQuantity = existing.withdrawn.nullIfEquals(desired.withdrawn),
                  purpose = existing.purpose.nullIfEquals(desired.purpose),
                  destination = existing.destination.nullIfEquals(desired.destination),
                  notes = existing.notes.nullIfEquals(desired.notes),
                  staffResponsible =
                      existing.staffResponsible.nullIfEquals(desired.staffResponsible),
                  withdrawnByUserId = existing.withdrawnByUserId.nullIfEquals(withdrawnByUserId),
              )
          val changedTo =
              WithdrawalUpdatedEventValues(
                  customPurpose = newCustomPurposeName.nullIfEquals(existing.customPurpose),
                  date = desired.date.nullIfEquals(existing.date),
                  withdrawnQuantity = desired.withdrawn.nullIfEquals(existing.withdrawn),
                  purpose = desired.purpose.nullIfEquals(existing.purpose),
                  destination = desired.destination.nullIfEquals(existing.destination),
                  notes = desired.notes.nullIfEquals(existing.notes),
                  staffResponsible =
                      desired.staffResponsible.nullIfEquals(existing.staffResponsible),
                  withdrawnByUserId = withdrawnByUserId.nullIfEquals(existing.withdrawnByUserId),
              )

          // The update path is also triggered by derived fields such as estimated
          // count/weight that aren't represented in the event, so only publish when a
          // user-meaningful field actually changed.
          if (
              changedFrom != WithdrawalUpdatedEventValues() ||
                  changedTo != WithdrawalUpdatedEventValues()
          ) {
            eventPublisher.publishEvent(
                WithdrawalUpdatedEvent(
                    changedFrom = changedFrom,
                    changedTo = changedTo,
                    withdrawalId = withdrawalId,
                    accessionId = accessionId,
                    facilityId = facilityId,
                    organizationId = organizationId,
                )
            )
          }
        }
      }
    }
  }

  private fun findOrCreateCustomPurpose(
      organizationId: OrganizationId,
      name: String,
  ): WithdrawalCustomPurposeId =
      withdrawalCustomPurposeHelper.findOrCreate(
          organizationId,
          WithdrawalCustomPurposeType.SeedBank,
          name,
      )
}
