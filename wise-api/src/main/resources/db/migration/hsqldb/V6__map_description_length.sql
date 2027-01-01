-- The description of a map was VARCHAR(255) before Flyway. V1 makes it unbounded, but it does not run on a database
-- from before Flyway, which refused one of 256 to 512 characters, the most the API accepts. Does nothing where it
-- already is. Can be rolled back: the version before this one works on the result.
ALTER TABLE mindmap ALTER COLUMN description SET DATA TYPE LONGVARCHAR;
ALTER TABLE mindmap_inactive_user ALTER COLUMN description SET DATA TYPE LONGVARCHAR;
