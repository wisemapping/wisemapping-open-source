-- The history of a map, who a map is shared with, and the maps shared with somebody, without reading the whole table.
-- These take the place of the ones it made for the foreign keys.
CREATE INDEX IF NOT EXISTS idx_mindmap_history_mindmap ON mindmap_history (mindmap_id, creation_date DESC);
CREATE INDEX IF NOT EXISTS idx_collaboration_mindmap ON collaboration (mindmap_id, collaborator_id);
CREATE INDEX IF NOT EXISTS idx_collaboration_collaborator ON collaboration (collaborator_id);
