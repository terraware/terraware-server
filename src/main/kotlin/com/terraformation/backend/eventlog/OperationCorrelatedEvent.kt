package com.terraformation.backend.eventlog

import com.terraformation.backend.db.default_schema.OperationId

interface OperationCorrelatedEvent : PersistentEvent {
  val operationId: OperationId?
}
