CREATE TABLE tracking.tree_origins
(
  id   INTEGER PRIMARY KEY,
  name TEXT NOT NULL
);

ALTER TABLE tracking.recorded_trees
    ADD COLUMN tree_origin_id INTEGER REFERENCES tracking.tree_origins;

-- Growth forms: 1 = tree, 2 = shrub, 3 = stem
ALTER TABLE tracking.recorded_trees ADD CONSTRAINT tree_origin_not_allowed_for_shrubs
    CHECK (
        tree_growth_form_id IN (1, 3)
        OR tree_origin_id IS NULL
    );
