package com.terraformation.backend.eventlog.api

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.annotation.JsonTypeName
import io.swagger.v3.oas.annotations.media.Schema

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
sealed interface EventActionPayload

data class CreatedFieldPayload(
    val fieldName: String,
    val value: List<String>?,
)

@JsonTypeName("Created")
data class CreatedActionPayload(
    @JsonInclude(JsonInclude.Include.NON_EMPTY) val fields: List<CreatedFieldPayload> = emptyList(),
) : EventActionPayload

@JsonTypeName("Deleted")
class DeletedActionPayload : EventActionPayload {
  override fun equals(other: Any?) = other is DeletedActionPayload

  override fun hashCode() = javaClass.hashCode() xor 1
}

@JsonTypeName("FieldUpdated")
data class FieldUpdatedActionPayload(
    @Schema(description = "Stable field key, independent of locale.") //
    val fieldKey: String,
    @Schema(description = "Localized field name.") //
    val fieldName: String,
    val changedFrom: List<String>?,
    val changedTo: List<String>?,
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    val calculatedValues: List<CalculatedValuePayload>? = null,
) : EventActionPayload

data class CalculatedValuePayload(
    @Schema(description = "Stable field key, independent of locale.") //
    val fieldKey: String,
    @Schema(description = "Localized field name.") //
    val fieldName: String,
    val value: List<String>,
)
