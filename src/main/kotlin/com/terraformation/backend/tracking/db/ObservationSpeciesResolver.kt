package com.terraformation.backend.tracking.db

import com.terraformation.backend.db.asNonNullable
import com.terraformation.backend.db.default_schema.SpeciesId
import com.terraformation.backend.db.tracking.BiomassSpeciesId
import com.terraformation.backend.db.tracking.ObservationId
import com.terraformation.backend.db.tracking.tables.records.ObservationBiomassSpeciesRecord
import com.terraformation.backend.db.tracking.tables.references.OBSERVATION_BIOMASS_SPECIES
import com.terraformation.backend.db.tracking.tables.references.RECORDED_TREES
import com.terraformation.backend.tracking.model.BiomassSpeciesKey
import jakarta.inject.Named
import org.jooq.DSLContext
import org.jooq.impl.DSL

/**
 * Resolves the species recorded in an observation to rows in `observation_biomass_species`, which
 * has one row per species for the whole observation. A species is identified by its ID or, if it
 * has none, by its exact name. A species with neither is the observation's single Unknown species.
 */
@Named
class ObservationSpeciesResolver(private val dslContext: DSLContext) {
  /**
   * Inserts the species that aren't already in their observation, leaving existing ones alone.
   *
   * @return The newly-inserted species.
   */
  fun insertMissing(
      species: Collection<ObservationBiomassSpeciesRecord>
  ): List<ObservationBiomassSpeciesRecord> {
    if (species.isEmpty()) {
      return emptyList()
    }

    return with(OBSERVATION_BIOMASS_SPECIES) {
      dslContext
          .insertInto(
              this,
              OBSERVATION_ID,
              SPECIES_ID,
              SCIENTIFIC_NAME,
              IS_INVASIVE,
              IS_THREATENED,
          )
          .valuesOfRows(
              species.map { observationSpecies ->
                DSL.row(
                    observationSpecies.observationId,
                    observationSpecies.speciesId,
                    observationSpecies.scientificName,
                    observationSpecies.isInvasive,
                    observationSpecies.isThreatened,
                )
              }
          )
          .onConflictDoNothing()
          .returning()
          .fetch()
    }
  }

  fun fetchIds(observationId: ObservationId): Map<BiomassSpeciesKey, BiomassSpeciesId> {
    return with(OBSERVATION_BIOMASS_SPECIES) {
      dslContext
          .select(ID, SCIENTIFIC_NAME, SPECIES_ID)
          .from(this)
          .where(OBSERVATION_ID.eq(observationId))
          .fetch()
          .associate {
            BiomassSpeciesKey(it[SPECIES_ID], it[SCIENTIFIC_NAME]) to it[ID.asNonNullable()]
          }
    }
  }

  /**
   * Changes an Other species to a known one for all the recorded plants of a plant monitoring
   * observation. Does nothing if the Other species isn't in `observation_biomass_species`, e.g.,
   * because the observation's plants haven't been copied to `recorded_trees` yet.
   */
  fun mergeOtherPlantSpecies(
      observationId: ObservationId,
      otherSpeciesName: String,
      speciesId: SpeciesId,
  ) {
    val ids = fetchIds(observationId)
    val otherId = ids[BiomassSpeciesKey(scientificName = otherSpeciesName)] ?: return
    val targetId = ids[BiomassSpeciesKey(speciesId = speciesId)]

    if (targetId == null) {
      with(OBSERVATION_BIOMASS_SPECIES) {
        dslContext
            .update(this)
            .set(SPECIES_ID, speciesId)
            .setNull(SCIENTIFIC_NAME)
            .where(ID.eq(otherId))
            .execute()
      }
    } else {
      with(RECORDED_TREES) {
        dslContext
            .update(this)
            .set(BIOMASS_SPECIES_ID, targetId)
            .where(OBSERVATION_ID.eq(observationId))
            .and(BIOMASS_SPECIES_ID.eq(otherId))
            .execute()
      }

      dslContext
          .deleteFrom(OBSERVATION_BIOMASS_SPECIES)
          .where(OBSERVATION_BIOMASS_SPECIES.ID.eq(otherId))
          .execute()
    }
  }
}
