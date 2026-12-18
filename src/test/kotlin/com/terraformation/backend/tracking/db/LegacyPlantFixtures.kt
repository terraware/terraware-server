package com.terraformation.backend.tracking.db

import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservableCondition
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.tables.pojos.RecordedPlantsRow
import com.terraformation.backend.tracking.model.newRecordedPlant
import java.time.Instant
import org.locationtech.jts.geom.Point

/** Adapts remaining row-based fixtures while the observation tests migrate to tree models. */
internal fun ObservationStore.completePlot(
    observationId: ObservationId,
    monitoringPlotId: MonitoringPlotId,
    conditions: Set<ObservableCondition>,
    notes: String?,
    observedTime: Instant,
    plants: Collection<RecordedPlantsRow>,
) {
  completePlot(
      observationId,
      monitoringPlotId,
      conditions,
      notes,
      observedTime,
      plants.mapIndexed { index, row ->
        newRecordedPlant(
            certainty = row.certaintyId!!,
            gpsCoordinates = row.gpsCoordinates as Point,
            speciesId = row.speciesId,
            speciesName = row.speciesName,
            status = row.statusId!!,
            treeNumber = index + 1,
        )
      },
  )
}
