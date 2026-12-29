CREATE INDEX notes_expiry ON notes (uid, deleted_at) WHERE purged=0 AND deleted_at IS NOT NULL;
