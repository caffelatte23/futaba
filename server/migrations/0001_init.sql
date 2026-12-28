CREATE TABLE users (
  uid TEXT PRIMARY KEY, google_sub TEXT NOT NULL UNIQUE, email TEXT NOT NULL,
  rev INTEGER NOT NULL DEFAULT 0, epoch TEXT NOT NULL, purged_on TEXT NOT NULL DEFAULT ''
) STRICT;
CREATE TABLE sessions (
  token_hash TEXT PRIMARY KEY, uid TEXT NOT NULL REFERENCES users(uid), client TEXT NOT NULL,
  created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL
) STRICT, WITHOUT ROWID;
CREATE TABLE devices (
  uid TEXT NOT NULL, device_id TEXT NOT NULL, seq INTEGER NOT NULL, PRIMARY KEY (uid, device_id)
) STRICT, WITHOUT ROWID;
CREATE TABLE notes (
  uid TEXT NOT NULL, id TEXT NOT NULL, text TEXT NOT NULL, pinned INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, deleted_at INTEGER,
  link_url TEXT, link_title TEXT, purged INTEGER NOT NULL DEFAULT 0, rev INTEGER NOT NULL,
  PRIMARY KEY (uid, id)
) STRICT, WITHOUT ROWID;
CREATE INDEX notes_rev ON notes (uid, rev);
CREATE TABLE note_labels (
  uid TEXT NOT NULL, note_id TEXT NOT NULL, label_id TEXT NOT NULL, PRIMARY KEY (uid, note_id, label_id)
) STRICT, WITHOUT ROWID;
CREATE INDEX note_labels_label ON note_labels (uid, label_id);
CREATE TABLE labels (
  uid TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL, color TEXT NOT NULL, sort INTEGER NOT NULL,
  deleted INTEGER NOT NULL DEFAULT 0, rev INTEGER NOT NULL, PRIMARY KEY (uid, id)
) STRICT, WITHOUT ROWID;
CREATE INDEX labels_rev ON labels (uid, rev);
