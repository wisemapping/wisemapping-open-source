-- Gives every map the hash it is known by outside the API. MariaDB 10.10 or later (RANDOM_BYTES).
-- Can be rolled back: the version before this one works on the result. It does not write these columns,
-- so map_hash allows null (afterMigrate gives a hash to the maps it made), and legacy_id is true unless
-- told otherwise, as its links have the id. A later script makes map_hash NOT NULL.
ALTER TABLE mindmap ADD COLUMN map_hash VARCHAR(32) CHARACTER SET UTF8MB4;
-- Whether the links with the id of the map still open it: those of the maps from before the hash.
ALTER TABLE mindmap ADD COLUMN legacy_id BOOL NOT NULL DEFAULT TRUE;

-- RANDOM_BYTES, not UUID(): the latter is made from the time and can be guessed.
UPDATE mindmap SET map_hash = LOWER(HEX(RANDOM_BYTES(16)));

ALTER TABLE mindmap ADD CONSTRAINT mindmap_map_hash_key UNIQUE (map_hash);

ALTER TABLE mindmap_inactive_user ADD COLUMN map_hash VARCHAR(32) CHARACTER SET UTF8MB4;
