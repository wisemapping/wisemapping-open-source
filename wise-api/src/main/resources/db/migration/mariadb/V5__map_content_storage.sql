-- Where the content of each map is kept: in the database, as until now, or in an S3-compatible bucket
-- (app.storage.map-content). Can be rolled back: the version before this one works on the result, as it does
-- not read these columns. Once maps are kept in a bucket, it would read them empty: see doc/storage/README.md.

-- Where the content of the map and of its history is: database (null for the rows written by a version before
-- this one), s3, or mixed. The storage_key of each row is what the API reads by; this is its summary.
ALTER TABLE mindmap ADD COLUMN content_store VARCHAR(16) CHARACTER SET UTF8MB4;
ALTER TABLE mindmap ADD COLUMN content_store_changed_at DATETIME;

-- The key of the object in the bucket, null while the content is in the xml column, and the version of the
-- content (MapVersion), null in the rows written before this one.
ALTER TABLE mindmap_xml ADD COLUMN storage_key VARCHAR(255) CHARACTER SET UTF8MB4;
ALTER TABLE mindmap_xml ADD COLUMN content_version CHAR(32) CHARACTER SET UTF8MB4;
ALTER TABLE mindmap_history ADD COLUMN storage_key VARCHAR(255) CHARACTER SET UTF8MB4;
ALTER TABLE mindmap_history ADD COLUMN content_version CHAR(32) CHARACTER SET UTF8MB4;
ALTER TABLE mindmap_inactive_user ADD COLUMN storage_key VARCHAR(255) CHARACTER SET UTF8MB4;
ALTER TABLE mindmap_inactive_user ADD COLUMN content_version CHAR(32) CHARACTER SET UTF8MB4;
ALTER TABLE mindmap_inactive_user ADD COLUMN content_store VARCHAR(16) CHARACTER SET UTF8MB4;

-- The objects to delete from the bucket, once no row points to them: a save of the map replaced them, or it
-- was deleted. Written in the transaction that drops them, deleted by the job map-content-sweep.
CREATE TABLE map_content_garbage (
  storage_key VARCHAR(255) NOT NULL PRIMARY KEY,
  since       DATETIME     NOT NULL
)
  CHARACTER SET UTF8MB4;

-- MySQL has no IF NOT EXISTS for an index.
CREATE INDEX idx_mindmap_content_store ON mindmap (content_store);
CREATE INDEX idx_mindmap_xml_storage_key ON mindmap_xml (storage_key);
CREATE INDEX idx_mindmap_history_storage_key ON mindmap_history (storage_key);
CREATE INDEX idx_mindmap_inactive_user_storage_key ON mindmap_inactive_user (storage_key);
