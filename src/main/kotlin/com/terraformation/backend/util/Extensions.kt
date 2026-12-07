package com.terraformation.backend.util

import com.terraformation.backend.db.SRID
import com.terraformation.backend.tracking.model.HECTARES_SCALE
import freemarker.template.Template
import java.io.StringWriter
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Optional
import kotlin.math.absoluteValue
import kotlin.math.ceil
import kotlin.math.log10
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import net.sf.geographiclib.Geodesic
import net.sf.geographiclib.PolygonArea
import org.geotools.api.referencing.FactoryException
import org.geotools.geometry.jts.JTS
import org.geotools.referencing.CRS
import org.geotools.referencing.crs.DefaultGeographicCRS
import org.jooq.Field
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryCollection
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.LinearRing
import org.locationtech.jts.geom.MultiPolygon
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.util.GeometryFixer

// One-off extension functions for third-party classes. Extensions that are only useful in the
// context of a specific bit of application code should live alongside that code, but functions that
// are generally useful and that can't be logically grouped together can go here.

/** Transforms a Collection to null if it is empty. */
fun <T : Collection<*>> T.orNull(): T? = ifEmpty { null }

/**
 * Applies a transformation to a value if a condition is true, or returns the value unchanged if the
 * condition is false. Useful for conditionally adding clauses to jOOQ queries.
 */
inline fun <T> T.letIf(condition: Boolean, block: (T) -> T): T =
    if (condition) block(this) else this

/**
 * Applies a transformation to a value and a non-null value, or returns the value unchanged if the
 * value is null. Useful for conditionally adding clauses to jOOQ queries.
 */
inline fun <T, V : Any> T.letIfNotNull(value: V?, block: (T, V) -> T): T =
    if (value != null) block(this, value) else this

/** Returns null if this value is equal to another value, or this value if they differ. */
fun <T : Any?> T.nullIfEquals(other: T): T? = if (this == other) null else this

/** Tests two nullable BigDecimal values for equality ignoring their scale. */
fun BigDecimal?.equalsIgnoreScale(other: BigDecimal?) =
    this == null && other == null || this != null && other != null && compareTo(other) == 0

/** Converts a BigDecimal in plants per plot to plants per hectare. */
fun BigDecimal.toPlantsPerHectare(scale: Int = 10): BigDecimal =
    this.divide(HECTARES_PER_PLOT.toBigDecimal(), scale, RoundingMode.HALF_UP)

/**
 * Generates an equality condition for a jOOQ field if the value is non-null, or an IS NULL if the
 * value is null.
 */
fun <T> Field<T>.eqOrIsNull(value: T) = if (value != null) eq(value) else isNull

/** Compares two comparable values, treating null values as greater than non-null ones. */
fun <T : Comparable<T>> T?.compareNullsLast(other: T?): Int {
  return when {
    this != null && other != null -> this.compareTo(other)
    this != null && other == null -> -1
    this == null && other != null -> 1
    else -> 0
  }
}

/** Renders a FreeMarker template to a string given the values in a model object. */
fun Template.processToString(model: Any): String {
  return StringWriter().use { writer ->
    process(model, writer)
    writer.toString()
  }
}

/**
 * Appends a path element to a URI. Unlike [URI.resolve], returns the same result whether or not the
 * existing URI's path has a trailing slash. That is, `URI("http://x/y").appendPath("z") ==
 * URI("http://x/y/").appendPath("z")`. Preserves other URI elements such as query string as-is.
 */
fun URI.appendPath(additionalPath: String): URI {
  return if (path.endsWith('/')) {
    URI(scheme, userInfo, host, port, "$path$additionalPath", query, fragment)
  } else {
    URI(scheme, userInfo, host, port, "$path/$additionalPath", query, fragment)
  }
}

/**
 * Calls a function on a chunk of elements from a sequence, then returns the sequence in its
 * original unchunked form for further processing of individual elements. Each element is only
 * consumed from the original sequence once. This is operation is _intermediate_ and _stateful_.
 */
fun <T> Sequence<T>.onChunk(chunkSize: Int, func: (List<T>) -> Unit): Sequence<T> {
  return chunked(chunkSize).onEach { func(it) }.flatten()
}

/**
 * Reduces a collection by applying [reducer] to adjacent pairs of elements in parallel, then
 * repeating on the results until a single value remains. The reducer should be associative.
 *
 * @throws IllegalArgumentException The collection is empty.
 */
suspend fun <T> Collection<T>.parallelReduce(reducer: (T, T) -> T): T = coroutineScope {
  require(isNotEmpty()) { "Cannot reduce an empty collection" }

  if (size == 1) {
    first()
  } else {
    chunked(2)
        .map { pair -> async { if (pair.size == 1) pair[0] else reducer(pair[0], pair[1]) } }
        .awaitAll()
        .parallelReduce(reducer)
  }
}

private val multipleWhitespaceRegex = Regex("\\p{IsWhite_Space}+")

/**
 * Strips leading and trailing whitespace and replaces stretches of adjacent whitespace characters
 * with single ASCII spaces.
 */
fun String.normalizeWhitespace(): String {
  return replace(multipleWhitespaceRegex, " ").trim()
}

/**
 * Strips leading and trailing whitespace and replaces stretches of adjacent whitespace characters
 * with single ASCII spaces. If the resulting string is empty, returns null.
 */
fun String.normalizeWhitespaceOrNull(): String? {
  return normalizeWhitespace().nullIfEquals("")
}

private val combiningMarksRegex = Regex("[\\u0000\\p{Mn}]+")

/** Removes accents and other diacritics from characters in a string. */
fun String.removeDiacritics(): String {
  // First, decompose characters into combining forms: "á" gets turned into a two-character sequence
  // of "a" followed by a combining character that modifies the previous character to add an accent
  // mark.
  val normalized = Normalizer.normalize(this, Normalizer.Form.NFD)

  // Now remove all the combining characters, resulting in a string without diacritics.
  return normalized.replace(combiningMarksRegex, "")
}

/** Returns the Instant for a time of day on the date in a particular time zone. */
fun LocalDate.toInstant(timeZone: ZoneId, time: LocalTime = LocalTime.MIDNIGHT): Instant =
    ZonedDateTime.of(this, time, timeZone).toInstant()

/**
 * Returns true if this geometry is the same as the other geometry within a certain tolerance level,
 * or if both this and other are null.
 */
fun Geometry?.equalsOrBothNull(other: Geometry?, tolerance: Double = 0.00001): Boolean {
  return this == null && other == null ||
      (this != null && other != null && equalsExact(other, tolerance))
}

/** Returns a rectangular grid-aligned polygon with edges at the specified positions. */
fun GeometryFactory.createRectangle(
    west: Double,
    south: Double,
    east: Double,
    north: Double,
): Polygon {
  return createPolygon(
      arrayOf(
          Coordinate(west, south),
          Coordinate(east, south),
          Coordinate(east, north),
          Coordinate(west, north),
          Coordinate(west, south),
      )
  )
}

/**
 * Returns a MultiPolygon version of a polygonal geometry. If the geometry is already a
 * MultiPolygon, returns it as-is. If the geometry is a GeometryCollection, discards any Point
 * members of the collection.
 */
fun Geometry.toMultiPolygon(): MultiPolygon {
  fun extractPolygonsFromCollection(collection: GeometryCollection): List<Polygon> {
    val polygons = mutableListOf<Polygon>()
    for (n in 0..<collection.numGeometries) {
      when (val element = collection.getGeometryN(n)) {
        is Polygon -> polygons.add(element)
        is GeometryCollection -> polygons.addAll(extractPolygonsFromCollection(element))
      }
    }
    return polygons
  }

  return when (this) {
    is MultiPolygon -> this
    is Polygon -> factory.createMultiPolygon(arrayOf(this))
    is GeometryCollection ->
        factory.createMultiPolygon(extractPolygonsFromCollection(this).toTypedArray())
    else -> throw IllegalArgumentException("Cannot convert $geometryType to MultiPolygon")
  }
}

/**
 * Returns this geometry if it is a Polygon or MultiPolygon.
 *
 * @param description What the geometry is, for the error message, e.g., "Exclusion area".
 * @throws IllegalArgumentException The geometry is some other type.
 */
fun Geometry.requirePolygonal(description: String): Geometry {
  if (this !is MultiPolygon && this !is Polygon) {
    throw IllegalArgumentException("$description must be Polygon or MultiPolygon")
  }
  return this
}

/**
 * Returns a MultiPolygon version of a Polygon or MultiPolygon.
 *
 * @param description What the geometry is, for the error message, e.g., "Exclusion area".
 * @throws IllegalArgumentException The geometry is some other type.
 */
fun Geometry.toValidatedMultiPolygon(description: String): MultiPolygon {
  return requirePolygonal(description).toMultiPolygon()
}

fun MultiPolygon.orEmpty(): MultiPolygon = if (isEmpty) factory.createMultiPolygon() else this

fun Geometry.toNormalizedMultiPolygon() = norm().toMultiPolygon().orEmpty()

/**
 * Fixes problems with invalid geometries if possible. Geometries that are calculated using
 * operations like intersections and unions can suffer from floating-point inaccuracy which causes
 * things like self-intersecting polygon edges. Subsequent calculations on those geometries will
 * throw exceptions.
 *
 * Note that this should only be used to fix geometries that are derived from valid geometries, not
 * as a way to avoid having to validate user-supplied geometries.
 */
fun Geometry.fixIfNeeded(): Geometry {
  return if (isValid) {
    this
  } else {
    GeometryFixer(this).result
  }
}

/**
 * Returns the area of a geometry in square meters. The geometry must already be in the WGS84
 * coordinate system.
 */
private fun Geometry.calculateAreaSquareMeters(): Double {
  return when (this) {
    is MultiPolygon -> {
      (0..<numGeometries).map { getGeometryN(it) }.sumOf { it.calculateAreaSquareMeters() }
    }
    is Polygon -> {
      val holesTotal =
          (0..<numInteriorRing)
              .map { getInteriorRingN(it) }
              .sumOf { it.calculateAreaSquareMeters() }
      exteriorRing.calculateAreaSquareMeters() - holesTotal
    }
    is LinearRing -> {
      val polygonArea = PolygonArea(Geodesic.WGS84, false)
      coordinates.forEach { coord -> polygonArea.AddPoint(coord.y, coord.x) }

      // absoluteValue is because Compute() returns negative areas for counterclockwise polygons.
      polygonArea.Compute().area.absoluteValue
    }
    else -> {
      throw IllegalArgumentException("Area calculation not supported for ${javaClass.simpleName}")
    }
  }
}

/**
 * Calculates the approximate area of a geometry in hectares.
 *
 * @throws FactoryException The geometry couldn't be converted to WGS84.
 */
fun Geometry.calculateAreaHectares(): BigDecimal {
  if (isEmpty) {
    return BigDecimal.ZERO.setScale(HECTARES_SCALE)
  }

  val wgs84Geometry =
      if (srid == SRID.LONG_LAT) {
        this
      } else {
        JTS.transform(
            this,
            CRS.findMathTransform(
                CRS.decode("EPSG:${this.srid}", true),
                DefaultGeographicCRS.WGS84,
            ),
        )
      }

  val hectares = wgs84Geometry.calculateAreaSquareMeters() / SQUARE_METERS_PER_HECTARE

  val scale =
      if (hectares > 0 && hectares < 0.1) {
        ceil(-log10(hectares)).toInt()
      } else {
        HECTARES_SCALE
      }

  return BigDecimal(hectares).setScale(scale, RoundingMode.HALF_EVEN)
}

/** Returns the percentage of this geometry that is covered by another one. */
fun Geometry.coveragePercent(other: Geometry): Double {
  return if (coveredBy(other)) {
    100.0
  } else {
    intersection(other).area / area * 100.0
  }
}

/**
 * Determines whether this geometry is nearly covered by another one. This differs from `coveredBy`
 * in that it allows a small margin of error to account for floating-point inaccuracy.
 *
 * @param minCoveragePercent Minimum percentage of this geometry's area that needs to be covered by
 *   the other geometry. Default is 99.9%.
 */
fun Geometry.nearlyCoveredBy(other: Geometry, minCoveragePercent: Double = 99.9): Boolean {
  return coveredBy(other) || coveragePercent(other) >= minCoveragePercent
}

/** Implementation of [intersects] that's optimized for matching pairs of MultiPolygons. */
fun Geometry.intersectsFast(other: Geometry): Boolean {
  val geometries =
      if (this is MultiPolygon) {
        (0..<numGeometries).map { getGeometryN(it) }
      } else {
        listOf(this)
      }

  val otherGeometries =
      if (other is MultiPolygon) {
        (0..<other.numGeometries).map { other.getGeometryN(it) }
      } else {
        listOf(other)
      }

  return geometries
      .asSequence()
      .flatMap { ourPolygon ->
        otherGeometries.asSequence().map { otherPolygon -> ourPolygon to otherPolygon }
      }
      .any { (ourPolygon, otherPolygon) -> ourPolygon.intersects(otherPolygon) }
}

/**
 * Returns the key of the candidate geometry with the largest intersection area with this one, or
 * null if no candidate overlaps it by a nonzero area. Ties go to the earliest candidate in the
 * map's iteration order.
 */
fun <K> Geometry.findLargestOverlap(candidates: Map<K, Geometry>): K? {
  var bestKey: K? = null
  var bestArea = 0.0

  candidates.forEach { (key, candidate) ->
    if (candidate.intersects(this)) {
      val area = candidate.intersection(this).area
      if (area > bestArea) {
        bestKey = key
        bestArea = area
      }
    }
  }

  return bestKey
}

/**
 * Returns the difference between this geometry and another geometry, or this geometry if the other
 * one is null.
 */
fun Geometry.differenceNullable(other: Geometry?): Geometry =
    if (other != null) difference(other) else this

/**
 * Reprojects this geometry to a different coordinate reference system.
 *
 * @throws FactoryException Either SRID doesn't identify a known coordinate reference system.
 */
fun Geometry.projectTo(targetSrid: Int): Geometry {
  if (srid == targetSrid) {
    return this
  }

  val sourceCrs = CRS.decode("EPSG:$srid", true)
  val targetCrs = CRS.decode("EPSG:$targetSrid", true)

  if (sourceCrs == targetCrs) {
    return this
  }

  val transformed = JTS.transform(this, CRS.findMathTransform(sourceCrs, targetCrs))

  // JTS.transform reuses the source geometry's factory, so the result would otherwise report the
  // source SRID.
  transformed.srid = targetSrid

  return transformed
}

/** Expands a geometry in meters using a local azimuthal equidistant projection. */
fun Geometry.bufferMeters(distanceMeters: Double): Geometry {
  val center = centroid.also { it.srid = srid }.projectTo(SRID.LONG_LAT).coordinate
  val sourceCrs = CRS.decode("EPSG:$srid", true)
  val localCrs =
      CRS.parseWKT(
          """
          PROJCS["Local equidistant",
            GEOGCS["WGS 84", DATUM["WGS_1984", SPHEROID["WGS 84",6378137,298.257223563]],
              PRIMEM["Greenwich",0], UNIT["degree",0.0174532925199433]],
            PROJECTION["Azimuthal_Equidistant"],
            PARAMETER["latitude_of_center",${center.y}],
            PARAMETER["longitude_of_center",${center.x}], UNIT["metre",1]]
          """
              .trimIndent()
      )
  val projected = JTS.transform(this, CRS.findMathTransform(sourceCrs, localCrs))
  val buffered = projected.buffer(distanceMeters)
  return JTS.transform(buffered, CRS.findMathTransform(localCrs, sourceCrs)).also { it.srid = srid }
}

/**
 * Applies this `Optional` as a replacement for an existing value.
 *
 * This is primarily used with payloads for `PATCH` endpoints that can update nullable values. For
 * example, say an entity has a property `notes` of type `String?`. We'd want to handle a `PATCH`
 * request as follows:
 *
 * | JSON               | Desired end result      |
 * |--------------------|-------------------------|
 * | `{}`               | Keep the original notes |
 * | `{"notes": null}`  | Set notes to null       |
 * | `{"notes": "bar"}` | Set notes to "bar"      |
 *
 * If a payload class includes `notes: Optional<String>?`, Jackson (with the JDK8 module enabled)
 * deserializes it as follows:
 *
 * | JSON               | Deserializes to              |
 * |--------------------|------------------------------|
 * | `{}`               | `notes = null`               |
 * | `{"notes": null}`  | `notes = Optional.empty()`   |
 * | `{"notes": "bar"}` | `notes = Optional.of("bar")` |
 *
 * This method implements the patch semantics from the first table. Use it like this:
 * ```kotlin
 * val updatedModel = model.copy(
 *     notes = payload.notes.patchNullable(model.notes),
 * )
 * ```
 *
 * Updates to non-nullable values can be handled by making the PATCH request payload fields nullable
 * and using `payloadField ?: originalValue`; Jackson will set the payload field to null if it's
 * absent. This will have the effect of silently ignoring attempts to set non-nullable values to
 * null, which should be acceptable in most cases.
 */
fun <T> Optional<T>?.patchNullable(original: T?): T? = if (this == null) original else orElse(null)
