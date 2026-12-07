package com.terraformation.backend.accelerator.db

import com.terraformation.backend.accelerator.event.ActivityCreatedEvent
import com.terraformation.backend.accelerator.event.ActivityDeletionStartedEvent
import com.terraformation.backend.accelerator.model.ActivityMediaDepth
import com.terraformation.backend.accelerator.model.ActivityMediaModel
import com.terraformation.backend.accelerator.model.ExistingActivityModel
import com.terraformation.backend.accelerator.model.NewActivityModel
import com.terraformation.backend.auth.currentUser
import com.terraformation.backend.customer.db.ParentFetcher
import com.terraformation.backend.customer.model.requirePermissions
import com.terraformation.backend.db.accelerator.ActivityId
import com.terraformation.backend.db.accelerator.ActivityStatus
import com.terraformation.backend.db.accelerator.tables.Activities.Companion.ACTIVITIES
import com.terraformation.backend.db.accelerator.tables.references.ACTIVITY_MEDIA_FILES
import com.terraformation.backend.db.accelerator.tables.references.ACTIVITY_OBSERVATIONS
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.tables.references.FILES
import com.terraformation.backend.db.forMultiset
import com.terraformation.backend.db.funder.tables.references.PUBLISHED_ACTIVITIES
import com.terraformation.backend.db.tracking.tables.references.MONITORING_PLOTS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATIONS
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_MEDIA_FILES
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_PLOTS
import jakarta.inject.Named
import java.time.InstantSource
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.context.ApplicationEventPublisher

@Named
class ActivityStore(
    private val clock: InstantSource,
    private val dslContext: DSLContext,
    private val eventPublisher: ApplicationEventPublisher,
    private val parentFetcher: ParentFetcher,
) {
  fun create(model: NewActivityModel): ExistingActivityModel {
    requirePermissions { createActivity(model.projectId) }

    if (!parentFetcher.isProjectInPhase(model.projectId)) {
      throw ProjectNotInAcceleratorPhaseException(model.projectId)
    }

    val now = clock.instant()
    val userId = currentUser().userId
    val verifiedBy = if (model.activityStatus == ActivityStatus.Verified) userId else null
    val verifiedTime = if (model.activityStatus == ActivityStatus.Verified) now else null

    val activityId =
        dslContext
            .insertInto(ACTIVITIES)
            .set(ACTIVITIES.ACTIVITY_DATE, model.activityDate)
            .set(ACTIVITIES.ACTIVITY_STATUS_ID, model.activityStatus)
            .set(ACTIVITIES.ACTIVITY_TYPE_ID, model.activityType)
            .set(ACTIVITIES.CREATED_BY, userId)
            .set(ACTIVITIES.CREATED_TIME, now)
            .set(ACTIVITIES.DESCRIPTION, model.description)
            .set(ACTIVITIES.IS_HIGHLIGHT, model.isHighlight)
            .set(ACTIVITIES.MODIFIED_BY, userId)
            .set(ACTIVITIES.MODIFIED_TIME, now)
            .set(ACTIVITIES.PROJECT_ID, model.projectId)
            .set(ACTIVITIES.VERIFIED_BY, verifiedBy)
            .set(ACTIVITIES.VERIFIED_TIME, verifiedTime)
            .returningResult(ACTIVITIES.ID)
            .fetchOne(ACTIVITIES.ID)!!

    eventPublisher.publishEvent(ActivityCreatedEvent(activityId))

    return ExistingActivityModel(
        activityDate = model.activityDate,
        activityStatus = model.activityStatus,
        activityType = model.activityType,
        createdBy = userId,
        createdTime = now,
        description = model.description,
        id = activityId,
        isHighlight = false,
        media = emptyList(),
        modifiedBy = userId,
        modifiedTime = now,
        observation = null,
        projectId = model.projectId,
    )
  }

  fun delete(activityId: ActivityId) {
    requirePermissions { deleteActivity(activityId) }

    // Check that the activity exists.
    fetchOneById(activityId)

    if (isPublished(activityId) && !currentUser().canManageActivity(activityId)) {
      throw CannotDeletePublishedActivityException(activityId)
    }

    dslContext.transaction { _ ->
      eventPublisher.publishEvent(ActivityDeletionStartedEvent(activityId))

      dslContext.deleteFrom(ACTIVITIES).where(ACTIVITIES.ID.eq(activityId)).execute()
    }
  }

  fun update(
      activityId: ActivityId,
      applyFunc: (ExistingActivityModel) -> ExistingActivityModel,
  ) {
    requirePermissions { updateActivity(activityId) }

    val existingModel = fetchOneById(activityId)
    val updatedModel = applyFunc(existingModel)
    val now = clock.instant()

    if (isPublished(activityId)) {
      throw CannotUpdatePublishedActivityException(activityId)
    }

    if (updatedModel.description == null) {
      // Only allow null descriptions for observation activities.
      if (!isObservation(activityId)) {
        throw IllegalArgumentException("Description is required for this type of activity")
      }
    }

    if (existingModel != updatedModel) {
      val activitiesRecord = dslContext.fetchSingle(ACTIVITIES, ACTIVITIES.ID.eq(activityId))

      with(activitiesRecord) {
        activityDate = updatedModel.activityDate
        activityTypeId = updatedModel.activityType
        description = updatedModel.description
        modifiedBy = currentUser().userId
        modifiedTime = now

        if (existingModel.activityStatus == ActivityStatus.Verified) {
          activityStatusId = ActivityStatus.NotVerified
        }

        update()
      }
    }
  }

  fun updateForAdmin(
      activityId: ActivityId,
      applyFunc: (ExistingActivityModel) -> ExistingActivityModel,
  ) {
    requirePermissions { manageActivity(activityId) }

    val existingModel = fetchOneById(activityId)
    val updatedModel = applyFunc(existingModel)
    val now = clock.instant()

    if (updatedModel.description == null) {
      // Only allow null descriptions for observation activities.
      if (!isObservation(activityId)) {
        throw IllegalArgumentException("Description is required for this type of activity")
      }
    }

    if (existingModel != updatedModel) {
      val activitiesRecord = dslContext.fetchSingle(ACTIVITIES, ACTIVITIES.ID.eq(activityId))

      with(activitiesRecord) {
        activityDate = updatedModel.activityDate
        activityTypeId = updatedModel.activityType
        description = updatedModel.description
        modifiedBy = currentUser().userId
        modifiedTime = now

        isHighlight = updatedModel.isHighlight
        activityStatusId = updatedModel.activityStatus

        if (existingModel.activityStatus != updatedModel.activityStatus) {
          when (updatedModel.activityStatus) {
            ActivityStatus.DoNotUse,
            ActivityStatus.NotVerified -> {
              verifiedBy = null
              verifiedTime = null
            }

            ActivityStatus.Verified -> {
              verifiedBy = currentUser().userId
              verifiedTime = now
            }
          }
        }

        update()
      }
    }
  }

  fun fetchOneById(
      activityId: ActivityId,
      mediaDepth: ActivityMediaDepth = ActivityMediaDepth.None,
  ): ExistingActivityModel {
    requirePermissions { readActivity(activityId) }

    return fetchByCondition(ACTIVITIES.ID.eq(activityId), mediaDepth).firstOrNull()
        ?: throw ActivityNotFoundException(activityId)
  }

  fun fetchByProjectId(
      projectId: ProjectId,
      mediaDepth: ActivityMediaDepth = ActivityMediaDepth.None,
  ): List<ExistingActivityModel> {
    requirePermissions { listActivities(projectId) }

    return fetchByCondition(ACTIVITIES.PROJECT_ID.eq(projectId), mediaDepth)
  }

  fun <T> withLockedActivity(activityId: ActivityId, func: () -> T): T {
    return dslContext.transactionResult { _ ->
      val exists =
          dslContext
              .selectOne()
              .from(ACTIVITIES)
              .where(ACTIVITIES.ID.eq(activityId))
              .forUpdate()
              .fetchOne() != null

      if (!exists) {
        throw ActivityNotFoundException(activityId)
      }

      func()
    }
  }

  private val geolocationField = FILES.GEOLOCATION.forMultiset()
  private val plotBoundaryField = MONITORING_PLOTS.BOUNDARY.forMultiset()

  private fun mediaMultiset(condition: Condition) =
      DSL.multiset(
              DSL.select(
                      ACTIVITY_MEDIA_FILES.ACTIVITY_MEDIA_TYPE_ID,
                      ACTIVITY_MEDIA_FILES.ACTIVITY_ID,
                      ACTIVITY_MEDIA_FILES.CAPTION,
                      ACTIVITY_MEDIA_FILES.FILE_ID,
                      ACTIVITY_MEDIA_FILES.IS_COVER_PHOTO,
                      ACTIVITY_MEDIA_FILES.IS_HIDDEN_ON_MAP,
                      ACTIVITY_MEDIA_FILES.LIST_POSITION,
                      FILES.CAPTURED_LOCAL_TIME,
                      FILES.CREATED_BY,
                      FILES.CREATED_TIME,
                      FILES.STORAGE_URL,
                      geolocationField,
                      OBSERVATION_MEDIA_FILES.OBSERVATION_ID,
                      OBSERVATION_MEDIA_FILES.POSITION_ID,
                      OBSERVATION_MEDIA_FILES.TYPE_ID,
                      plotBoundaryField,
                      MONITORING_PLOTS.PLOT_NUMBER,
                  )
                  .from(ACTIVITY_MEDIA_FILES)
                  .join(FILES)
                  .on(ACTIVITY_MEDIA_FILES.FILE_ID.eq(FILES.ID))
                  .leftJoin(OBSERVATION_MEDIA_FILES)
                  .on(ACTIVITY_MEDIA_FILES.FILE_ID.eq(OBSERVATION_MEDIA_FILES.FILE_ID))
                  .leftJoin(MONITORING_PLOTS)
                  .on(OBSERVATION_MEDIA_FILES.MONITORING_PLOT_ID.eq(MONITORING_PLOTS.ID))
                  .where(ACTIVITY_MEDIA_FILES.ACTIVITY_ID.eq(ACTIVITIES.ID))
                  .and(condition)
                  .orderBy(ACTIVITY_MEDIA_FILES.LIST_POSITION),
          )
          .convertFrom { result ->
            result.map { ActivityMediaModel.of(it, geolocationField, plotBoundaryField) }
          }

  private fun fetchByCondition(
      condition: Condition,
      mediaDepth: ActivityMediaDepth,
  ): List<ExistingActivityModel> {
    return with(ACTIVITIES) {
      val mediaField =
          if (mediaDepth != ActivityMediaDepth.None) {
            val mediaCondition =
                when (mediaDepth) {
                  ActivityMediaDepth.CoverPhotos -> ACTIVITY_MEDIA_FILES.IS_COVER_PHOTO.isTrue()
                  ActivityMediaDepth.All -> DSL.trueCondition()
                }
            mediaMultiset(mediaCondition)
          } else {
            null
          }

      val monitoringPlotNumberField =
          DSL.field(
              DSL.select(MONITORING_PLOTS.PLOT_NUMBER)
                  .from(MONITORING_PLOTS)
                  .join(OBSERVATION_PLOTS)
                  .on(MONITORING_PLOTS.ID.eq(OBSERVATION_PLOTS.MONITORING_PLOT_ID))
                  .where(OBSERVATIONS.IS_AD_HOC)
                  .and(OBSERVATIONS.ID.eq(OBSERVATION_PLOTS.OBSERVATION_ID))
                  .limit(1),
          )

      dslContext
          .select(
              asterisk(),
              ACTIVITY_OBSERVATIONS.OBSERVATION_ID,
              OBSERVATIONS.IS_AD_HOC,
              OBSERVATIONS.OBSERVATION_TYPE_ID,
              PUBLISHED_ACTIVITIES.PUBLISHED_BY,
              PUBLISHED_ACTIVITIES.PUBLISHED_TIME,
              mediaField ?: DSL.one(),
              monitoringPlotNumberField,
          )
          .from(ACTIVITIES)
          .leftJoin(ACTIVITY_OBSERVATIONS)
          .on(ID.eq(ACTIVITY_OBSERVATIONS.ACTIVITY_ID))
          .leftJoin(OBSERVATIONS)
          .on(ACTIVITY_OBSERVATIONS.OBSERVATION_ID.eq(OBSERVATIONS.ID))
          .leftJoin(PUBLISHED_ACTIVITIES)
          .on(ID.eq(PUBLISHED_ACTIVITIES.ACTIVITY_ID))
          .where(condition)
          .orderBy(ID)
          .fetch { ExistingActivityModel.of(it, mediaField, monitoringPlotNumberField) }
    }
  }

  private fun isPublished(activityId: ActivityId): Boolean {
    return dslContext.fetchExists(
        PUBLISHED_ACTIVITIES,
        PUBLISHED_ACTIVITIES.ACTIVITY_ID.eq(activityId),
    )
  }

  private fun isObservation(activityId: ActivityId): Boolean {
    return dslContext.fetchExists(
        ACTIVITY_OBSERVATIONS,
        ACTIVITY_OBSERVATIONS.ACTIVITY_ID.eq(activityId),
    )
  }
}
