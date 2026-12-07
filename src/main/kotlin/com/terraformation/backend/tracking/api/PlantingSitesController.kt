package com.terraformation.backend.tracking.api

import com.fasterxml.jackson.annotation.JsonInclude
import com.terraformation.backend.api.ApiResponse200
import com.terraformation.backend.api.ApiResponse200Svg
import com.terraformation.backend.api.ApiResponse400
import com.terraformation.backend.api.ApiResponse404
import com.terraformation.backend.api.ApiResponse409
import com.terraformation.backend.api.SimpleSuccessResponsePayload
import com.terraformation.backend.api.SuccessResponsePayload
import com.terraformation.backend.api.TrackingEndpoint
import com.terraformation.backend.api.toResponseEntity
import com.terraformation.backend.db.PlantingSiteHasNoBoundaryException
import com.terraformation.backend.db.UnvalidatedGeometryDeserializer
import com.terraformation.backend.db.default_schema.OrganizationId
import com.terraformation.backend.db.default_schema.ProjectId
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.default_schema.UserId
import com.terraformation.backend.db.tracking.MonitoringPlotHistoryId
import com.terraformation.backend.db.tracking.MonitoringPlotId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.ObservationState
import com.terraformation.backend.db.tracking.ObservationType
import com.terraformation.backend.db.tracking.PlantingSiteHistoryId
import com.terraformation.backend.db.tracking.PlantingSiteId
import com.terraformation.backend.db.tracking.PlotPrecisionLevel
import com.terraformation.backend.db.tracking.StratumHistoryId
import com.terraformation.backend.db.tracking.StratumId
import com.terraformation.backend.db.tracking.SubstratumHistoryId
import com.terraformation.backend.db.tracking.SubstratumId
import com.terraformation.backend.file.MEDIA_TYPE_SVG
import com.terraformation.backend.file.SizedInputStream
import com.terraformation.backend.tracking.ObservationResultsRecalculator
import com.terraformation.backend.tracking.PlantingSiteMapEditService
import com.terraformation.backend.tracking.PlantingSiteMapExportService
import com.terraformation.backend.tracking.PlantingSiteMapFormat
import com.terraformation.backend.tracking.PlantingSiteMapLayer
import com.terraformation.backend.tracking.PlantingSiteService
import com.terraformation.backend.tracking.db.ObservationStore
import com.terraformation.backend.tracking.db.PlantingSiteMapInvalidException
import com.terraformation.backend.tracking.db.PlantingSiteStore
import com.terraformation.backend.tracking.model.ExistingPlantingSiteModel
import com.terraformation.backend.tracking.model.ExistingStratumModel
import com.terraformation.backend.tracking.model.ExistingSubstratumModel
import com.terraformation.backend.tracking.model.MonitoringPlotHistoryModel
import com.terraformation.backend.tracking.model.MonitoringPlotModel
import com.terraformation.backend.tracking.model.NewPlantingSiteModel
import com.terraformation.backend.tracking.model.NewStratumModel
import com.terraformation.backend.tracking.model.NewSubstratumModel
import com.terraformation.backend.tracking.model.PlantingSiteDepth
import com.terraformation.backend.tracking.model.PlantingSiteHistoryEventModel
import com.terraformation.backend.tracking.model.PlantingSiteHistoryEventType
import com.terraformation.backend.tracking.model.PlantingSiteHistoryModel
import com.terraformation.backend.tracking.model.PlantingSiteMapEditModel
import com.terraformation.backend.tracking.model.PlantingSiteModel
import com.terraformation.backend.tracking.model.PlantingSiteReportedPlantTotals
import com.terraformation.backend.tracking.model.PlantingSiteValidationFailure
import com.terraformation.backend.tracking.model.PlantingSiteValidationFailureType
import com.terraformation.backend.tracking.model.StratumHistoryModel
import com.terraformation.backend.tracking.model.StratumMapEditModel
import com.terraformation.backend.tracking.model.StratumModel
import com.terraformation.backend.tracking.model.StratumPlotCounts
import com.terraformation.backend.tracking.model.SubstratumHistoryModel
import com.terraformation.backend.tracking.model.SubstratumMapEditModel
import com.terraformation.backend.tracking.model.SubstratumModel
import com.terraformation.backend.util.GeometrySvgRenderer
import com.terraformation.backend.util.fixIfNeeded
import com.terraformation.backend.util.requirePolygonal
import com.terraformation.backend.util.toMultiPolygon
import com.terraformation.backend.util.toValidatedMultiPolygon
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import jakarta.ws.rs.BadRequestException
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.MultiPolygon
import org.locationtech.jts.geom.Polygon
import org.springframework.core.io.InputStreamResource
import org.springframework.http.ContentDisposition
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.annotation.JsonDeserialize

/** Largest thumbnail canvas the server will render, to keep a single request cheap. */
private const val MAX_THUMBNAIL_SIZE = 4096

/**
 * Repairs an invalid geometry, or returns null if nothing is left once it's repaired, e.g., a
 * polygon whose vertices are all on the same line.
 */
private fun Geometry.fixIfNeededOrNull(): Geometry? = fixIfNeeded().takeUnless { it.isEmpty }

@RequestMapping("/api/v1/tracking/sites")
@RestController
@TrackingEndpoint
class PlantingSitesController(
    private val geometrySvgRenderer: GeometrySvgRenderer,
    private val observationResultsRecalculator: ObservationResultsRecalculator,
    private val observationStore: ObservationStore,
    private val plantingSiteMapEditService: PlantingSiteMapEditService,
    private val plantingSiteMapExportService: PlantingSiteMapExportService,
    private val plantingSiteStore: PlantingSiteStore,
    private val plantingSiteService: PlantingSiteService,
) {
  @GetMapping
  @Operation(
      summary = "Gets a list of an organization's planting sites.",
      description = "The list can optionally contain information about strata and substrata.",
  )
  fun listPlantingSites(
      @RequestParam //
      organizationId: OrganizationId? = null,
      @RequestParam //
      projectId: ProjectId? = null,
      @RequestParam
      @Schema(
          description = "If true, include strata and substrata for each site.",
          defaultValue = "false",
      )
      full: Boolean?,
      @RequestParam
      @Schema(
          description =
              "include the plantingZones variable in the response. Only used for backwards compatibility; should be false in all new calls of it.",
      )
      includeZones: Boolean? = true,
      @RequestParam(defaultValue = "true") simplified: Boolean? = true,
  ): ListPlantingSitesResponsePayload {
    val depth = if (full == true) PlantingSiteDepth.Plot else PlantingSiteDepth.Site
    val models =
        if (projectId != null) {
          plantingSiteStore.fetchSitesByProjectId(projectId, depth, simplified ?: true)
        } else if (organizationId != null) {
          plantingSiteStore.fetchSitesByOrganizationId(organizationId, depth, simplified ?: true)
        } else {
          throw BadRequestException("One of organizationId or projectId must be specified")
        }
    val payloads = models.map { PlantingSitePayload(it, includeZones ?: true) }
    return ListPlantingSitesResponsePayload(payloads)
  }

  @GetMapping("/{id}")
  @Operation(
      summary = "Gets information about a specific planting site.",
      description = "Includes information about the site's strata and substrata.",
  )
  fun getPlantingSite(
      @PathVariable id: PlantingSiteId,
      @RequestParam
      @Schema(
          description =
              "include the plantingZones variable in the response. Only used for backwards compatibility; should be false in all new calls of it.",
      )
      includeZones: Boolean? = true,
      @RequestParam(defaultValue = "true") simplified: Boolean? = true,
  ): GetPlantingSiteResponsePayload {
    val model = plantingSiteStore.fetchSiteById(id, PlantingSiteDepth.Plot, simplified ?: true)
    return GetPlantingSiteResponsePayload(PlantingSitePayload(model, includeZones ?: true))
  }

  @Operation(
      summary = "Get whether a survival rate recalculation is in progress for a planting site",
  )
  @GetMapping("/{id}/calculationInProgress")
  fun getSurvivalRateCalculationInProgress(
      @PathVariable id: PlantingSiteId,
  ): GetSurvivalRateCalculationInProgressResponsePayload {
    val calculationInProgress = observationStore.fetchSurvivalRateCalculationInProgress(id)

    return GetSurvivalRateCalculationInProgressResponsePayload(calculationInProgress)
  }

  @Operation(
      summary = "Completes any pending survival rate recalculation for a planting site",
      description =
          "Recalculates all of the planting site's observation results that are pending " +
              "recalculation, and waits for the recalculation to finish. If a recalculation is " +
              "already running, waits for it and then recalculates anything still pending. " +
              "This can take a while for large planting sites.",
  )
  @PostMapping("/{id}/completeSurvivalRateCalculation")
  fun completeSurvivalRateCalculation(
      @PathVariable id: PlantingSiteId,
      @Parameter(
          description =
              "Maximum number of seconds to wait for the recalculation to finish. Defaults to 600.",
      )
      @RequestParam
      maxWaitSeconds: Int? = null,
  ): GetSurvivalRateCalculationInProgressResponsePayload {
    if (maxWaitSeconds != null && maxWaitSeconds <= 0) {
      throw IllegalArgumentException("maxWaitSeconds must be greater than 0")
    }

    observationResultsRecalculator.completeSiteRecalculation(
        id,
        maxWaitSeconds?.let { Duration.ofSeconds(it.toLong()) },
    )

    return GetSurvivalRateCalculationInProgressResponsePayload(
        observationStore.fetchSurvivalRateCalculationInProgress(id),
    )
  }

  @GetMapping("/{id}/history")
  @Operation(
      summary = "Lists the changes to a planting site's map.",
      description =
          "The earliest version of the map is reported as the site's creation; later versions " +
              "are reported as edits. Events are returned newest first. Sites that have never " +
              "had a map have no events.",
  )
  fun listPlantingSiteHistoryEvents(
      @PathVariable id: PlantingSiteId,
  ): ListPlantingSiteHistoryEventsResponsePayload {
    val events = plantingSiteStore.fetchSiteHistoryEvents(id)
    return ListPlantingSiteHistoryEventsResponsePayload(
        events.map { PlantingSiteHistoryEventPayload(it) },
    )
  }

  @GetMapping("/{id}/history/{historyId}")
  @Operation(summary = "Gets information about an older version of a planting site.")
  fun getPlantingSiteHistory(
      @PathVariable id: PlantingSiteId,
      @PathVariable historyId: PlantingSiteHistoryId,
      @RequestParam(defaultValue = "true") simplified: Boolean? = true,
  ): GetPlantingSiteHistoryResponsePayload {
    val model =
        plantingSiteStore.fetchSiteHistoryById(
            id,
            historyId,
            PlantingSiteDepth.Plot,
            simplified ?: true,
        )
    return GetPlantingSiteHistoryResponsePayload(PlantingSiteHistoryPayload(model))
  }

  @ApiResponse(
      content =
          [
              Content(
                  mediaType = "application/zip",
                  schema = Schema(format = "binary", type = "string"),
              ),
              Content(
                  mediaType = "application/vnd.google-earth.kml+xml",
                  schema = Schema(format = "binary", type = "string"),
              ),
          ],
      responseCode = "200",
  )
  @GetMapping("/{id}/history/{historyId}/download")
  @ApiResponse409("The planting site map version is incomplete.")
  @Operation(summary = "Downloads a planting site map version.")
  fun downloadPlantingSiteMap(
      @PathVariable id: PlantingSiteId,
      @PathVariable historyId: PlantingSiteHistoryId,
      @RequestParam format: PlantingSiteMapFormat,
  ): ResponseEntity<InputStreamResource> =
      plantingSiteMapDownload(
          "planting-site-$id-version-$historyId",
          format,
          plantingSiteMapExportService.fetchLayers(id, historyId),
      )

  @ApiResponse(
      content =
          [
              Content(
                  mediaType = "application/zip",
                  schema = Schema(format = "binary", type = "string"),
              ),
              Content(
                  mediaType = "application/vnd.google-earth.kml+xml",
                  schema = Schema(format = "binary", type = "string"),
              ),
          ],
      responseCode = "200",
  )
  @GetMapping("/{id}/download")
  @ApiResponse409("The current planting site map is incomplete.")
  @Operation(summary = "Downloads the current planting site map.")
  fun downloadCurrentPlantingSiteMap(
      @PathVariable id: PlantingSiteId,
      @RequestParam format: PlantingSiteMapFormat,
  ): ResponseEntity<InputStreamResource> =
      plantingSiteMapDownload(
          "planting-site-$id",
          format,
          plantingSiteMapExportService.fetchCurrentLayers(id),
      )

  private fun plantingSiteMapDownload(
      basename: String,
      format: PlantingSiteMapFormat,
      layers: List<PlantingSiteMapLayer>,
  ): ResponseEntity<InputStreamResource> {
    val filename = "$basename.${format.extension}"
    val contentType = MediaType.parseMediaType(format.mediaType)
    val output = ByteArrayOutputStream()
    plantingSiteMapExportService.write(format, layers, output)
    val bytes = output.toByteArray()
    return SizedInputStream(bytes.inputStream(), bytes.size.toLong(), contentType)
        .toResponseEntity {
          contentDisposition = ContentDisposition.attachment().filename(filename).build()
        }
  }

  @ApiResponse200Svg
  @ApiResponse409("The planting site does not have a boundary.")
  @GetMapping("/{id}/thumbnail", produces = [MEDIA_TYPE_SVG])
  @Operation(
      summary = "Renders the outline of a planting site's boundary as an SVG image.",
      description =
          "The boundary is scaled to fit the requested canvas size with its aspect ratio " +
              "preserved, so a site that is wider than it is tall will not fill the full height.",
  )
  @ResponseBody
  fun getPlantingSiteThumbnail(
      @PathVariable id: PlantingSiteId,
      @RequestParam @Schema(minimum = "1", maximum = "4096") width: Int? = null,
      @RequestParam @Schema(minimum = "1", maximum = "4096") height: Int? = null,
  ): ResponseEntity<String> {
    val canvasWidth = width ?: GeometrySvgRenderer.DEFAULT_SIZE
    val canvasHeight = height ?: GeometrySvgRenderer.DEFAULT_SIZE

    if (canvasWidth !in 1..MAX_THUMBNAIL_SIZE || canvasHeight !in 1..MAX_THUMBNAIL_SIZE) {
      throw BadRequestException("Width and height must be between 1 and $MAX_THUMBNAIL_SIZE")
    }

    val site = plantingSiteStore.fetchSiteById(id, PlantingSiteDepth.Site, simplified = true)
    val boundary = site.boundary ?: throw PlantingSiteHasNoBoundaryException(id)

    return ResponseEntity.ok()
        .contentType(MediaType.valueOf(MEDIA_TYPE_SVG))
        .body(geometrySvgRenderer.render(boundary, canvasWidth, canvasHeight))
  }

  @GetMapping("/reportedPlants")
  @Operation(
      summary = "Lists the total number of plants planted at a planting site and in each stratum.",
      description = "The totals are based on nursery withdrawals.",
  )
  fun listPlantingSiteReportedPlants(
      @RequestParam //
      organizationId: OrganizationId?,
      @RequestParam //
      projectId: ProjectId?,
  ): ListPlantingSiteReportedPlantsResponsePayload {
    val totals =
        if (organizationId != null) {
          plantingSiteStore.countReportedPlantsForOrganization(organizationId)
        } else if (projectId != null) {
          plantingSiteStore.countReportedPlantsForProject(projectId)
        } else {
          throw IllegalArgumentException("One of organizationId or projectId must be provided.")
        }

    return ListPlantingSiteReportedPlantsResponsePayload(
        totals.map { PlantingSiteReportedPlantsPayload(it) },
    )
  }

  @GetMapping("/{id}/reportedPlants")
  @Operation(
      summary = "Gets the total number of plants planted at a planting site and in each stratum.",
      description = "The totals are based on nursery withdrawals.",
  )
  fun getPlantingSiteReportedPlants(
      @PathVariable id: PlantingSiteId,
  ): GetPlantingSiteReportedPlantsResponsePayload {
    val totals = plantingSiteStore.countReportedPlants(id)

    return GetPlantingSiteReportedPlantsResponsePayload(PlantingSiteReportedPlantsPayload(totals))
  }

  @Operation(summary = "Creates a new planting site.")
  @PostMapping
  fun createPlantingSite(
      @RequestBody payload: CreatePlantingSiteRequestPayload,
  ): CreatePlantingSiteResponsePayload {
    payload.validate()

    val geometryProblems = payload.findInvalidGeometries()
    if (geometryProblems.isNotEmpty()) {
      throw PlantingSiteMapInvalidException(geometryProblems)
    }

    val model = plantingSiteStore.createPlantingSite(payload.toModel())
    return CreatePlantingSiteResponsePayload(model.id)
  }

  @Operation(summary = "Validates the definition of a new planting site.")
  @PostMapping("/validate")
  fun validatePlantingSite(
      @RequestBody payload: CreatePlantingSiteRequestPayload,
  ): ValidatePlantingSiteResponsePayload {
    payload.validate()

    val problemPayloads = payload.findMapProblems().map { PlantingSiteValidationProblemPayload(it) }

    return ValidatePlantingSiteResponsePayload(
        isValid = problemPayloads.isEmpty(),
        problems = problemPayloads,
    )
  }

  @Operation(summary = "Updates information about an existing planting site.")
  @PutMapping("/{id}")
  fun updatePlantingSite(
      @PathVariable id: PlantingSiteId,
      @RequestBody payload: UpdatePlantingSiteRequestPayload,
  ): SimpleSuccessResponsePayload {
    plantingSiteStore.updatePlantingSite(id, payload::applyTo)

    return SimpleSuccessResponsePayload()
  }

  @ApiResponse200
  @ApiResponse400(
      description = "The edited map was malformed, e.g., it listed a stratum ID more than once.",
  )
  @ApiResponse404(description = "The site, or a stratum or substratum in the edit, was not found.")
  @ApiResponse(
      responseCode = "409",
      description =
          "The edited map failed validation; nothing was changed. The problems list describes " +
              "what is wrong.",
      content =
          [
              Content(
                  mediaType = MediaType.APPLICATION_JSON_VALUE,
                  schema = Schema(implementation = PlantingSiteMapInvalidResponsePayload::class),
              ),
          ],
  )
  @Operation(
      summary = "Edits the map of an existing planting site.",
      description =
          "The request contains the site's full desired map. Existing strata and substrata are " +
              "matched by ID; those that are omitted are deleted, and those without IDs are " +
              "created.",
  )
  @PutMapping("/{id}/map")
  fun updatePlantingSiteMap(
      @PathVariable id: PlantingSiteId,
      @RequestBody payload: UpdatePlantingSiteMapRequestPayload,
  ): SimpleSuccessResponsePayload {
    plantingSiteMapEditService.applyEdit(
        id,
        payload.toModel(),
        payload.substratumIdsToMarkIncomplete ?: emptySet(),
    )

    return SimpleSuccessResponsePayload()
  }

  @ApiResponse200
  @ApiResponse400(
      description = "The edited map was malformed, e.g., it listed a stratum ID more than once.",
  )
  @ApiResponse404(description = "The site, or a stratum or substratum in the edit, was not found.")
  @ApiResponse(
      responseCode = "409",
      description =
          "The edited map failed validation; nothing was changed. The problems list describes " +
              "what is wrong.",
      content =
          [
              Content(
                  mediaType = MediaType.APPLICATION_JSON_VALUE,
                  schema = Schema(implementation = PlantingSiteMapInvalidResponsePayload::class),
              ),
          ],
  )
  @Operation(
      summary = "Summarizes the changes an edit to a planting site's map would make.",
      description =
          "Takes the same map as the edit endpoint, but does not change the site. Use this to " +
              "show the user the effects of an edit before applying it.",
  )
  @PostMapping("/{id}/map/summary")
  fun summarizePlantingSiteMapEdit(
      @PathVariable id: PlantingSiteId,
      @RequestParam
      @Schema(
          description = "How much detail to include in the summary.",
          defaultValue = "Substratum",
      )
      depth: PlantingSiteDepth? = null,
      @RequestBody payload: UpdatePlantingSiteMapRequestPayload,
  ): SummarizePlantingSiteMapEditResponsePayload {
    val edit = plantingSiteMapEditService.calculateEdit(id, payload.toModel())
    val summary =
        plantingSiteMapEditService.summarizeEdit(edit, depth ?: PlantingSiteDepth.Substratum)

    return SummarizePlantingSiteMapEditResponsePayload(
        summary.map { PlantingSiteEditSummaryItemPayload.of(it) },
    )
  }

  @ApiResponse200
  @ApiResponse409(
      description = "The planting site is in use, e.g., there are plantings allocated to the site.",
  )
  @Operation(
      summary = "Deletes a planting site.",
      description = "Planting site should not have any plantings.",
  )
  @DeleteMapping("/{id}")
  fun deletePlantingSite(@PathVariable id: PlantingSiteId): SimpleSuccessResponsePayload {
    plantingSiteService.deletePlantingSite(id)
    return SimpleSuccessResponsePayload()
  }
}

data class MonitoringPlotPayload(
    val boundary: Polygon,
    val elevationMeters: BigDecimal?,
    val id: MonitoringPlotId,
    val isAdHoc: Boolean,
    val isAvailable: Boolean,
    val plotNumber: Long,
    val sizeMeters: Int,
) {
  constructor(
      model: MonitoringPlotModel,
  ) : this(
      boundary = model.boundary,
      elevationMeters = model.elevationMeters,
      id = model.id,
      isAdHoc = model.isAdHoc,
      isAvailable = model.isAvailable,
      plotNumber = model.plotNumber,
      sizeMeters = model.sizeMeters,
  )
}

data class MonitoringPlotHistoryPayload(
    val boundary: Polygon,
    val id: MonitoringPlotHistoryId,
    val monitoringPlotId: MonitoringPlotId,
    val sizeMeters: Int,
) {
  constructor(
      model: MonitoringPlotHistoryModel,
  ) : this(
      boundary = model.boundary,
      id = model.id,
      monitoringPlotId = model.monitoringPlotId,
      sizeMeters = model.sizeMeters,
  )
}

// response payload
@Schema(description = "Use SubstratumResponsePayload instead", deprecated = true)
data class PlantingSubzonePayload(
    val areaHa: BigDecimal,
    val boundary: MultiPolygon,
    val fullName: String,
    val id: SubstratumId,
    val latestObservationCompletedTime: Instant?,
    val latestObservationId: ObservationId?,
    val monitoringPlots: List<MonitoringPlotPayload>,
    val name: String,
    val observedTime: Instant?,
    val plantingCompleted: Boolean,
    val plantingCompletedTime: Instant?,
) {
  constructor(
      model: ExistingSubstratumModel,
  ) : this(
      areaHa = model.areaHa,
      boundary = model.boundary,
      fullName = model.fullName,
      id = model.id,
      latestObservationCompletedTime = model.latestObservationCompletedTime,
      latestObservationId = model.latestObservationId,
      monitoringPlots = model.monitoringPlots.map { MonitoringPlotPayload(it) },
      name = model.name,
      observedTime = model.observedTime,
      plantingCompleted = model.plantingCompletedTime != null,
      plantingCompletedTime = model.plantingCompletedTime,
  )
}

data class SubstratumResponsePayload(
    @Schema(description = "Area of substratum in hectares.") //
    val areaHa: BigDecimal,
    val boundary: MultiPolygon,
    val fullName: String,
    val id: SubstratumId,
    val latestBaselineSurveyDate: LocalDate?,
    val latestBaselineSurveyId: ObservationId?,
    val latestBaselineSurveyStatus: ObservationState?,
    val latestObservationCompletedTime: Instant?,
    val latestObservationId: ObservationId?,
    val latestObservationNumPlots: Int?,
    val monitoringPlots: List<MonitoringPlotPayload>,
    val name: String,
    @Schema(description = "When any monitoring plot in the substratum was most recently observed.")
    val observedTime: Instant?,
    val plantingCompleted: Boolean,
    @Schema(description = "When planting of the substratum was marked as completed.")
    val plantingCompletedTime: Instant?,
) {
  constructor(
      model: ExistingSubstratumModel,
  ) : this(
      areaHa = model.areaHa,
      boundary = model.boundary,
      fullName = model.fullName,
      id = model.id,
      latestBaselineSurveyDate = model.latestBaselineSurveyDate,
      latestBaselineSurveyId = model.latestBaselineSurveyId,
      latestBaselineSurveyStatus = model.latestBaselineSurveyStatus,
      latestObservationCompletedTime = model.latestObservationCompletedTime,
      latestObservationId = model.latestObservationId,
      latestObservationNumPlots = model.latestObservationNumPlots,
      monitoringPlots = model.monitoringPlots.map { MonitoringPlotPayload(it) },
      name = model.name,
      observedTime = model.observedTime,
      plantingCompleted = model.plantingCompletedTime != null,
      plantingCompletedTime = model.plantingCompletedTime,
  )
}

// response payload
@Schema(description = "Use StratumResponsePayload instead", deprecated = true)
data class PlantingZonePayload(
    val areaHa: BigDecimal,
    val boundary: MultiPolygon,
    val boundaryModifiedTime: Instant,
    val id: StratumId,
    val latestObservationCompletedTime: Instant?,
    val latestObservationId: ObservationId?,
    val name: String,
    val numPermanentPlots: Int,
    val numTemporaryPlots: Int,
    val plantingSubzones: List<PlantingSubzonePayload>,
    val targetPlantingDensity: BigDecimal,
) {
  constructor(
      model: ExistingStratumModel,
  ) : this(
      model.areaHa,
      model.boundary,
      model.boundaryModifiedTime,
      model.id,
      latestObservationCompletedTime = model.latestObservationCompletedTime,
      latestObservationId = model.latestObservationId,
      model.name,
      model.plantPlotCounts.numPermanentPlots,
      model.plantPlotCounts.numTemporaryPlots,
      model.substrata.map { PlantingSubzonePayload(it) },
      model.initialPlantingDensity,
  )
}

data class StratumPlotCountsResponsePayload(
    val numPermanentPlots: Int,
    val numTemporaryPlots: Int,
    val observationType: ObservationType,
) {
  constructor(
      observationType: ObservationType,
      stratumPlotCounts: StratumPlotCounts,
  ) : this(
      numPermanentPlots = stratumPlotCounts.numPermanentPlots,
      numTemporaryPlots = stratumPlotCounts.numTemporaryPlots,
      observationType = observationType,
  )
}

data class StratumResponsePayload(
    @Schema(description = "Area of stratum in hectares.") //
    val areaHa: BigDecimal,
    val boundary: MultiPolygon,
    @Schema(
        description =
            "When the boundary of this stratum was last modified. Modifications of other " +
                "attributes of the stratum do not cause this timestamp to change.",
    )
    val boundaryModifiedTime: Instant,
    val id: StratumId,
    val initialPlantingDensity: BigDecimal,
    val latestObservationCompletedTime: Instant?,
    val latestObservationId: ObservationId?,
    val name: String,
    @Schema(deprecated = true, description = "Use plotCounts instead.") //
    val numPermanentPlots: Int,
    @Schema(deprecated = true, description = "Use plotCounts instead.") //
    val numTemporaryPlots: Int,
    @ArraySchema(
        arraySchema =
            Schema(
                description =
                    "Number of plots that will be assigned in observations of specific types.",
            ),
    )
    val plotCounts: List<StratumPlotCountsResponsePayload>,
    val substrata: List<SubstratumResponsePayload>,
    @Schema(
        description =
            "Number of plants per hectare that the stratum should have after planting is completed.",
    )
    val targetPlantDensity: BigDecimal?,
    @Schema(
        description =
            "Variability snapshot from the most recent completed observation that recorded one.",
    )
    val latestObservationVariability: ObservationStratumVariabilityPayload? = null,
) {
  constructor(
      model: ExistingStratumModel,
  ) : this(
      areaHa = model.areaHa,
      boundary = model.boundary,
      boundaryModifiedTime = model.boundaryModifiedTime,
      id = model.id,
      initialPlantingDensity = model.initialPlantingDensity,
      latestObservationCompletedTime = model.latestObservationCompletedTime,
      latestObservationId = model.latestObservationId,
      name = model.name,
      numPermanentPlots = model.plantPlotCounts.numPermanentPlots,
      numTemporaryPlots = model.plantPlotCounts.numTemporaryPlots,
      plotCounts =
          listOf(
              StratumPlotCountsResponsePayload(
                  ObservationType.BaselineSurvey,
                  model.baselinePlotCounts,
              ),
              StratumPlotCountsResponsePayload(
                  ObservationType.BiomassMeasurements,
                  model.biomassPlotCounts,
              ),
              StratumPlotCountsResponsePayload(ObservationType.Monitoring, model.plantPlotCounts),
          ),
      substrata = model.substrata.map { SubstratumResponsePayload(it) },
      targetPlantDensity = model.targetPlantDensity,
      latestObservationVariability =
          model.latestObservationVariability?.let(::ObservationStratumVariabilityPayload),
  )
}

// response payload
@JsonInclude(JsonInclude.Include.NON_EMPTY)
data class PlantingSitePayload(
    val adHocPlots: List<MonitoringPlotPayload>,
    @Schema(description = "Area of planting site in hectares. Only present if the site has strata.")
    val areaHa: BigDecimal?,
    val boundary: MultiPolygon?,
    val countryCode: String?,
    val defaultPlotPrecisionLevel: PlotPrecisionLevel,
    val description: String?,
    val exclusion: MultiPolygon?,
    val id: PlantingSiteId,
    val latestObservationCompletedTime: Instant?,
    val latestObservationId: ObservationId?,
    val name: String,
    val organizationId: OrganizationId,
    @Schema(description = "Use strata instead", deprecated = true)
    val plantingZones: List<PlantingZonePayload>?,
    val projectId: ProjectId? = null,
    val strata: List<StratumResponsePayload>?,
    val survivalRateIncludesTempPlots: Boolean?,
    val timeZone: ZoneId?,
) {
  constructor(
      model: ExistingPlantingSiteModel,
      includeZones: Boolean = true,
  ) : this(
      adHocPlots = model.adHocPlots.map { MonitoringPlotPayload(it) },
      areaHa = model.areaHa,
      boundary = model.boundary,
      countryCode = model.countryCode,
      defaultPlotPrecisionLevel = model.defaultPlotPrecisionLevel,
      description = model.description,
      exclusion = model.exclusion,
      id = model.id,
      latestObservationCompletedTime = model.latestObservationCompletedTime,
      latestObservationId = model.latestObservationId,
      name = model.name,
      organizationId = model.organizationId,
      plantingZones = if (includeZones) model.strata.map { PlantingZonePayload(it) } else null,
      projectId = model.projectId,
      strata = model.strata.map { StratumResponsePayload(it) },
      survivalRateIncludesTempPlots = model.survivalRateIncludesTempPlots,
      timeZone = model.timeZone,
  )
}

data class SubstratumHistoryResponsePayload(
    val areaHa: BigDecimal,
    val boundary: MultiPolygon,
    val fullName: String,
    val id: SubstratumHistoryId,
    val monitoringPlots: List<MonitoringPlotHistoryPayload>,
    val name: String,
    @Schema(description = "ID of substratum if it exists in the current version of the site.")
    val substratumId: SubstratumId?,
) {
  constructor(
      model: SubstratumHistoryModel,
  ) : this(
      areaHa = model.areaHa,
      boundary = model.boundary,
      fullName = model.fullName,
      id = model.id,
      monitoringPlots = model.monitoringPlots.map { MonitoringPlotHistoryPayload(it) },
      name = model.name,
      substratumId = model.substratumId,
  )
}

data class StratumHistoryResponsePayload(
    val areaHa: BigDecimal,
    val boundary: MultiPolygon,
    val id: StratumHistoryId,
    val name: String,
    val substrata: List<SubstratumHistoryResponsePayload>,
    @Schema(description = "ID of stratum if it exists in the current version of the site.")
    val stratumId: StratumId?,
) {
  constructor(
      model: StratumHistoryModel,
  ) : this(
      areaHa = model.areaHa,
      boundary = model.boundary,
      id = model.id,
      name = model.name,
      substrata = model.substrata.map { SubstratumHistoryResponsePayload(it) },
      stratumId = model.stratumId,
  )
}

data class PlantingSiteHistoryEventPayload(
    val date: Instant,
    val editedByName: String?,
    val editedByUserId: UserId,
    val historyId: PlantingSiteHistoryId,
    val type: PlantingSiteHistoryEventType,
) {
  constructor(
      model: PlantingSiteHistoryEventModel,
  ) : this(
      date = model.createdTime,
      editedByName = model.createdByName,
      editedByUserId = model.createdBy,
      historyId = model.historyId,
      type = model.type,
  )
}

// response payload
data class PlantingSiteHistoryPayload(
    val areaHa: BigDecimal?,
    val boundary: MultiPolygon,
    val createdTime: Instant,
    val exclusion: MultiPolygon? = null,
    val id: PlantingSiteHistoryId,
    val plantingSiteId: PlantingSiteId,
    val strata: List<StratumHistoryResponsePayload>,
) {
  constructor(
      model: PlantingSiteHistoryModel,
  ) : this(
      areaHa = model.areaHa,
      boundary = model.boundary,
      createdTime = model.createdTime,
      exclusion = model.exclusion,
      id = model.id,
      plantingSiteId = model.plantingSiteId,
      strata = model.strata.map { StratumHistoryResponsePayload(it) },
  )
}

data class SubstratumReportedPlantsResponsePayload(
    val id: SubstratumId,
    val species: List<ReportedSpeciesPayload>,
    val totalPlants: Int,
    val totalSpecies: Int,
) {
  constructor(
      substratumTotals: PlantingSiteReportedPlantTotals.Substratum,
  ) : this(
      id = substratumTotals.id,
      species = substratumTotals.species.map { ReportedSpeciesPayload(it) },
      totalPlants = substratumTotals.totalPlants,
      totalSpecies = substratumTotals.totalSpecies,
  )
}

data class StratumReportedPlantsResponsePayload(
    val id: StratumId,
    val substrata: List<SubstratumReportedPlantsResponsePayload>,
    val progressPercent: Int,
    val species: List<ReportedSpeciesPayload>,
    val totalPlants: Int,
    val totalSpecies: Int,
) {
  constructor(
      stratumTotals: PlantingSiteReportedPlantTotals.Stratum,
  ) : this(
      id = stratumTotals.id,
      substrata = stratumTotals.substrata.map { SubstratumReportedPlantsResponsePayload(it) },
      progressPercent = stratumTotals.progressPercent,
      species = stratumTotals.species.map { ReportedSpeciesPayload(it) },
      totalPlants = stratumTotals.totalPlants,
      totalSpecies = stratumTotals.totalSpecies,
  )
}

// response payload
data class PlantingSiteReportedPlantsPayload(
    val id: PlantingSiteId,
    val progressPercent: Int?,
    val species: List<ReportedSpeciesPayload>,
    val strata: List<StratumReportedPlantsResponsePayload>,
    val totalPlants: Int,
) {
  constructor(
      totals: PlantingSiteReportedPlantTotals,
  ) : this(
      id = totals.id,
      progressPercent = totals.progressPercent,
      species = totals.species.map { ReportedSpeciesPayload(it) },
      strata = totals.strata.map { StratumReportedPlantsResponsePayload(it) },
      totalPlants = totals.totalPlants,
  )
}

data class ReportedSpeciesPayload(
    val id: SpeciesId,
    val totalPlants: Int,
) {
  constructor(
      species: PlantingSiteReportedPlantTotals.Species,
  ) : this(
      id = species.id,
      totalPlants = species.totalPlants,
  )
}

data class NewSubstratumPayload(
    @JsonDeserialize(using = UnvalidatedGeometryDeserializer::class)
    @Schema(oneOf = [MultiPolygon::class, Polygon::class])
    val boundary: Geometry,
    @Schema(
        description =
            "Name of this substratum. Two substrata in the same stratum may not have the same name, " +
                "but using the same substratum name in different strata is valid.",
    )
    val name: String,
) {
  fun validate() {
    boundary.requirePolygonal("Substratum boundaries")
  }

  fun findInvalidGeometries(stratumName: String): List<PlantingSiteValidationFailure> {
    return if (boundary.isValid) {
      emptyList()
    } else {
      listOf(PlantingSiteValidationFailure.substratumBoundaryInvalid(name, stratumName))
    }
  }

  /** Returns a copy with a repaired boundary, or null if the boundary has no area once repaired. */
  fun withFixedGeometries(): NewSubstratumPayload? =
      boundary.fixIfNeededOrNull()?.let { copy(boundary = it) }

  fun toModel(stratumName: String, exclusion: MultiPolygon?): NewSubstratumModel {
    return SubstratumModel.create(
        boundary = boundary.toMultiPolygon(),
        exclusion = exclusion,
        fullName = "$stratumName-$name",
        name = name,
    )
  }
}

data class NewStratumPayload(
    @JsonDeserialize(using = UnvalidatedGeometryDeserializer::class)
    @Schema(oneOf = [MultiPolygon::class, Polygon::class])
    val boundary: Geometry,
    val initialPlantingDensity: BigDecimal?,
    @Schema(
        description =
            "Name of this stratum. Two strata in the same planting site may not have the same name.",
    )
    val name: String,
    val substrata: List<NewSubstratumPayload>?,
    @Schema(
        description =
            "Number of plants per hectare that the stratum should have after planting is completed.",
    )
    val targetPlantDensity: BigDecimal?,
) {
  fun validate() {
    boundary.requirePolygonal("Stratum boundaries")
    substrata?.forEach { it.validate() }
  }

  fun findInvalidGeometries(): List<PlantingSiteValidationFailure> {
    val stratumProblems =
        if (boundary.isValid) {
          emptyList()
        } else {
          listOf(PlantingSiteValidationFailure.stratumBoundaryInvalid(name))
        }

    return stratumProblems + (substrata?.flatMap { it.findInvalidGeometries(name) } ?: emptyList())
  }

  /**
   * Returns a copy with repaired boundaries, or null if the stratum boundary has no area once
   * repaired. Substrata with no area once repaired are omitted.
   */
  fun withFixedGeometries(): NewStratumPayload? =
      boundary.fixIfNeededOrNull()?.let { fixedBoundary ->
        copy(
            boundary = fixedBoundary,
            substrata = substrata?.mapNotNull { it.withFixedGeometries() },
        )
      }

  fun toModel(
      exclusion: MultiPolygon?,
      plotPrecisionLevel: PlotPrecisionLevel = PlotPrecisionLevel.Medium,
  ): NewStratumModel {
    return StratumModel.create(
        plotPrecisionLevel = plotPrecisionLevel,
        boundary = boundary.toMultiPolygon(),
        exclusion = exclusion,
        name = name,
        initialPlantingDensity =
            initialPlantingDensity ?: StratumModel.DEFAULT_INITIAL_PLANTING_DENSITY,
        substrata = substrata?.map { it.toModel(name, exclusion) } ?: emptyList(),
        targetPlantDensity = targetPlantDensity,
    )
  }
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class PlantingSiteValidationProblemPayload(
    @ArraySchema(
        arraySchema =
            Schema(
                description =
                    "If the problem is a conflict between two strata or two substrata, " +
                        "the list of the conflicting stratum or substratum names.",
            ),
    )
    val conflictsWith: Set<String>?,
    @Schema(description = "If the problem relates to a particular stratum, its name.")
    val stratum: String?,
    @Schema(
        description =
            "If the problem relates to a particular substratum, its name. If this is present, " +
                "stratum will also be present and will be the name of the stratum that " +
                "contains this substratum.",
    )
    val substratum: String?,
    val problemType: PlantingSiteValidationFailureType,
) {
  constructor(
      model: PlantingSiteValidationFailure,
  ) : this(model.conflictsWith, model.stratumName, model.substratumName, model.type)
}

data class CreatePlantingSiteRequestPayload(
    @JsonDeserialize(using = UnvalidatedGeometryDeserializer::class)
    @Schema(oneOf = [MultiPolygon::class, Polygon::class])
    val boundary: Geometry? = null,
    val description: String? = null,
    @JsonDeserialize(using = UnvalidatedGeometryDeserializer::class)
    @Schema(oneOf = [MultiPolygon::class, Polygon::class])
    val exclusion: Geometry? = null,
    val name: String,
    val organizationId: OrganizationId,
    val projectId: ProjectId? = null,
    @Schema(
        description =
            "List of strata to create. If present and not empty, \"boundary\" must also " +
                "be specified.",
    )
    val strata: List<NewStratumPayload>? = null,
    val timeZone: ZoneId?,
) {
  fun validate() {
    boundary?.requirePolygonal("Planting site boundary")
    exclusion?.requirePolygonal("Exclusion area")
    strata?.forEach { it.validate() }
  }

  /**
   * Returns problems for geometries with invalid topology, such as self-intersecting rings. These
   * are accepted when the request is parsed so they can be reported along with other problems.
   */
  fun findInvalidGeometries(): List<PlantingSiteValidationFailure> {
    val problems = mutableListOf<PlantingSiteValidationFailure>()

    if (boundary?.isValid == false) {
      problems.add(PlantingSiteValidationFailure.siteBoundaryInvalid())
    }
    if (exclusion?.isValid == false) {
      problems.add(PlantingSiteValidationFailure.exclusionInvalid())
    }
    strata?.forEach { problems.addAll(it.findInvalidGeometries()) }

    return problems
  }

  /** Returns all the problems with the map, including invalid geometries. */
  fun findMapProblems(): List<PlantingSiteValidationFailure> {
    val geometryProblems = findInvalidGeometries()

    // If the site boundary collapses to nothing when it's repaired, there's no meaningful way to
    // check the rest of the map against it.
    val fixedPayload = withFixedGeometries() ?: return geometryProblems

    return geometryProblems + (fixedPayload.toModel().validate() ?: emptyList())
  }

  /**
   * Returns a copy of this payload with invalid geometries repaired, or null if the site boundary
   * has no area once repaired. Exclusions, strata, and substrata with no area once repaired are
   * omitted. Callers must report [findInvalidGeometries] separately.
   */
  private fun withFixedGeometries(): CreatePlantingSiteRequestPayload? {
    val fixedBoundary =
        if (boundary != null) {
          boundary.fixIfNeededOrNull() ?: return null
        } else {
          null
        }

    return copy(
        boundary = fixedBoundary,
        exclusion = exclusion?.fixIfNeededOrNull(),
        strata = strata?.mapNotNull { it.withFixedGeometries() },
    )
  }

  fun toModel(): NewPlantingSiteModel {
    val exclusionMultiPolygon = exclusion?.toMultiPolygon()

    val site =
        PlantingSiteModel.create(
            boundary = boundary?.toMultiPolygon(),
            description = description,
            exclusion = exclusionMultiPolygon,
            name = name,
            organizationId = organizationId,
            projectId = projectId,
            timeZone = timeZone,
        )
    return site.copy(
        strata =
            strata?.map { it.toModel(exclusionMultiPolygon, site.defaultPlotPrecisionLevel) }
                ?: emptyList(),
    )
  }
}

data class CreatePlantingSiteResponsePayload(val id: PlantingSiteId) : SuccessResponsePayload

data class GetPlantingSiteHistoryResponsePayload(val site: PlantingSiteHistoryPayload) :
    SuccessResponsePayload

data class ListPlantingSiteHistoryEventsResponsePayload(
    val events: List<PlantingSiteHistoryEventPayload>,
) : SuccessResponsePayload

data class GetPlantingSiteResponsePayload(val site: PlantingSitePayload) : SuccessResponsePayload

data class GetPlantingSiteReportedPlantsResponsePayload(
    val site: PlantingSiteReportedPlantsPayload,
) : SuccessResponsePayload

data class GetSurvivalRateCalculationInProgressResponsePayload(val calculationInProgress: Boolean) :
    SuccessResponsePayload

data class ListPlantingSitesResponsePayload(val sites: List<PlantingSitePayload>) :
    SuccessResponsePayload

data class ListPlantingSiteReportedPlantsResponsePayload(
    val sites: List<PlantingSiteReportedPlantsPayload>,
) : SuccessResponsePayload

data class UpdatePlantingSiteRequestPayload(
    @Schema(description = "Site boundary. Ignored if this is a detailed planting site.")
    val boundary: MultiPolygon? = null,
    val description: String? = null,
    val name: String,
    val projectId: ProjectId? = null,
    val survivalRateIncludesTempPlots: Boolean? = null,
    val timeZone: ZoneId?,
) {
  fun applyTo(model: ExistingPlantingSiteModel) =
      model.copy(
          boundary = boundary,
          description = description?.ifBlank { null },
          name = name,
          projectId = projectId,
          timeZone = timeZone,
          survivalRateIncludesTempPlots = survivalRateIncludesTempPlots ?: false,
      )
}

data class SubstratumMapEditPayload(
    @Schema(
        description = "ID of the existing substratum this represents. Omit to create a substratum.",
    )
    val id: SubstratumId? = null,
    @Schema(oneOf = [MultiPolygon::class, Polygon::class]) //
    val boundary: Geometry,
    @Schema(
        description =
            "Name of this substratum. Two substrata in the same stratum may not have the same name, " +
                "but using the same substratum name in different strata is valid.",
    )
    val name: String,
) {
  fun toModel(): SubstratumMapEditModel {
    return SubstratumMapEditModel(
        id = id,
        name = name,
        boundary = boundary.toValidatedMultiPolygon("Substratum boundaries"),
    )
  }
}

data class StratumMapEditPayload(
    @Schema(description = "ID of the existing stratum this represents. Omit to create a stratum.")
    val id: StratumId? = null,
    @Schema(
        description =
            "Name of this stratum. Two strata in the same planting site may not have the same name.",
    )
    val name: String,
    @Schema(
        description =
            "Substrata of this stratum. The stratum's boundary is the union of its substrata's " +
                "boundaries. Must not be empty.",
    )
    val substrata: List<SubstratumMapEditPayload>,
) {
  fun toModel(): StratumMapEditModel {
    return StratumMapEditModel(id = id, name = name, substrata = substrata.map { it.toModel() })
  }
}

data class UpdatePlantingSiteMapRequestPayload(
    @Schema(
        description =
            "Site boundary. Required if the site has no strata; ignored otherwise, since the " +
                "boundary of a site with strata is the union of its strata's boundaries.",
        oneOf = [MultiPolygon::class, Polygon::class],
    )
    val boundary: Geometry? = null,
    @Schema(oneOf = [MultiPolygon::class, Polygon::class]) //
    val exclusion: Geometry? = null,
    @Schema(
        description =
            "Strata and substrata. Existing strata and substrata are matched by ID; those that " +
                "are omitted are deleted. Must not be empty if the site already has strata.",
    )
    val strata: List<StratumMapEditPayload>,
    @Schema(
        description =
            "IDs of edited substrata whose planting completed flags should be cleared. Ignored " +
                "when summarizing an edit.",
    )
    val substratumIdsToMarkIncomplete: Set<SubstratumId>? = null,
) {
  fun toModel(): PlantingSiteMapEditModel {
    return PlantingSiteMapEditModel(
        boundary = boundary?.toValidatedMultiPolygon("Planting site boundary"),
        exclusion = exclusion?.toValidatedMultiPolygon("Exclusion area"),
        strata = strata.map { it.toModel() },
    )
  }
}

data class SummarizePlantingSiteMapEditResponsePayload(
    @Schema(
        description =
            "Changes the edit would make. Site-wide items come first, followed by each " +
                "stratum's items.",
    )
    val summary: List<PlantingSiteEditSummaryItemPayload>,
) : SuccessResponsePayload

data class ValidatePlantingSiteResponsePayload(
    @Schema(description = "True if the request was valid.") //
    val isValid: Boolean,
    @ArraySchema(
        arraySchema =
            Schema(
                description =
                    "List of validation problems found, if any. Empty if the request is valid.",
            ),
    )
    val problems: List<PlantingSiteValidationProblemPayload>,
) : SuccessResponsePayload
