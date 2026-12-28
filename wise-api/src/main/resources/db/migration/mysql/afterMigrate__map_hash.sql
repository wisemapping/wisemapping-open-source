-- Flyway runs this at every start, after the scripts that are pending. A map has no hash when the version
-- before the hash made it, after a rollback. To delete once a script makes map_hash NOT NULL.
UPDATE mindmap SET map_hash = LOWER(HEX(RANDOM_BYTES(16))) WHERE map_hash IS NULL;
