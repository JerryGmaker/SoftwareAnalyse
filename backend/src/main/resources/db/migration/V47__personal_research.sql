-- Originals without a catalog match live here only; never put them in the public work index.
CREATE TABLE lab_import (
 id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 match_key VARCHAR(64) NOT NULL, title VARCHAR(1000) NOT NULL, doi VARCHAR(300) NOT NULL,
 author_text TEXT NOT NULL, publication_year INTEGER, import_format VARCHAR(12) NOT NULL,
 original_text TEXT NOT NULL, created_at BIGINT NOT NULL, UNIQUE(user_id,match_key)
);
CREATE TABLE lab_topic (
 user_id VARCHAR(36) NOT NULL REFERENCES app_user(id), entry_id VARCHAR(36) NOT NULL,
 topic VARCHAR(80) NOT NULL, PRIMARY KEY(user_id,entry_id,topic)
);
CREATE TABLE lab_merge (
 user_id VARCHAR(36) NOT NULL REFERENCES app_user(id), entry_id VARCHAR(36) NOT NULL,
 target_id VARCHAR(36) NOT NULL, PRIMARY KEY(user_id,entry_id)
);
CREATE TABLE lab_undo (
 user_id VARCHAR(36) PRIMARY KEY REFERENCES app_user(id), prior_json TEXT NOT NULL
);
CREATE TABLE lab_note (
 id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 entry_id VARCHAR(36) NOT NULL, content_revision BIGINT, page_number INTEGER,
 fields_json TEXT NOT NULL, updated_at BIGINT NOT NULL
);
CREATE INDEX lab_note_user_idx ON lab_note(user_id,entry_id,updated_at);
CREATE TABLE lab_plan (
 user_id VARCHAR(36) NOT NULL REFERENCES app_user(id), entry_id VARCHAR(36) NOT NULL,
 due_date VARCHAR(10) NOT NULL, todo VARCHAR(2000) NOT NULL, progress INTEGER NOT NULL CHECK (progress BETWEEN 0 AND 100),
 updated_at BIGINT NOT NULL, PRIMARY KEY(user_id,entry_id)
);
CREATE TABLE lab_comparison (
 id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 name VARCHAR(100) NOT NULL, dataset VARCHAR(8) NOT NULL, revision BIGINT NOT NULL,
 rows_json TEXT NOT NULL, updated_at BIGINT NOT NULL
);
CREATE INDEX lab_comparison_owner ON lab_comparison(user_id,updated_at);
CREATE TABLE desk_subscription (
 id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 name VARCHAR(100) NOT NULL, query_string TEXT NOT NULL, mode VARCHAR(12) NOT NULL,
 paused BOOLEAN NOT NULL DEFAULT FALSE, start_revision BIGINT NOT NULL, last_revision BIGINT NOT NULL,
 attempts INTEGER NOT NULL DEFAULT 0, last_failure VARCHAR(200), created_at BIGINT NOT NULL
);
CREATE INDEX subscription_cursor_idx ON desk_subscription(paused,mode,last_revision);
CREATE INDEX subscription_owner_idx ON desk_subscription(user_id,created_at);
CREATE TABLE desk_message (
 id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 category VARCHAR(16) NOT NULL, event_hash VARCHAR(64) NOT NULL, title VARCHAR(500) NOT NULL,
 href VARCHAR(1000) NOT NULL, reasons TEXT NOT NULL DEFAULT '[]',
 created_at BIGINT NOT NULL, read_at BIGINT, delivery_state VARCHAR(16) NOT NULL DEFAULT 'INBOX',
 attempts INTEGER NOT NULL DEFAULT 0, last_attempt BIGINT, UNIQUE(user_id,event_hash)
);
CREATE INDEX desk_message_owner ON desk_message(user_id,created_at);
CREATE TABLE desk_mute (
 user_id VARCHAR(36) NOT NULL REFERENCES app_user(id), category VARCHAR(16) NOT NULL,
 PRIMARY KEY(user_id,category)
);
