-- Gives every map the hash it is known by outside the API.
-- Can be rolled back: the version before this one works on the result. It does not write these columns,
-- so map_hash allows null (afterMigrate gives a hash to the maps it made), and legacy_id is true unless
-- told otherwise, as its links have the id. A later script makes map_hash NOT NULL.
ALTER TABLE mindmap ADD COLUMN map_hash VARCHAR(32);
-- Whether the links with the id of the map still open it: those of the maps from before the hash.
ALTER TABLE mindmap ADD COLUMN legacy_id BOOLEAN DEFAULT TRUE NOT NULL;

-- 122 random bits, from the cryptographic generator of Java.
UPDATE mindmap SET map_hash = REPLACE(CAST(UUID() AS VARCHAR(36)), '-', '');

ALTER TABLE mindmap ADD CONSTRAINT mindmap_map_hash_key UNIQUE (map_hash);

ALTER TABLE mindmap_inactive_user ADD COLUMN map_hash VARCHAR(32);
