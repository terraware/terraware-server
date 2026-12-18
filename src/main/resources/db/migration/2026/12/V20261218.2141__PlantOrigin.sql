ALTER TABLE tracking.tree_origins RENAME TO plant_origins;
ALTER TABLE tracking.plant_origins RENAME CONSTRAINT tree_origins_pkey TO plant_origins_pkey;

ALTER TABLE tracking.recorded_trees DROP CONSTRAINT tree_origin_not_allowed_for_shrubs;
ALTER TABLE tracking.recorded_trees RENAME COLUMN tree_origin_id TO plant_origin_id;
ALTER TABLE tracking.recorded_trees RENAME CONSTRAINT recorded_trees_tree_origin_id_fkey TO recorded_trees_plant_origin_id_fkey;
