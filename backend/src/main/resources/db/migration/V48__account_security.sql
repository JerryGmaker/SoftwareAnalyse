ALTER TABLE app_user ADD COLUMN closed_at BIGINT;
ALTER TABLE auth_session ADD COLUMN device VARCHAR(180) NOT NULL DEFAULT '';
ALTER TABLE auth_session ADD COLUMN issued_at BIGINT;
CREATE INDEX account_sessions_user ON auth_session(user_id,expires_at);
CREATE TABLE desk_contact (
 user_id VARCHAR(36) PRIMARY KEY REFERENCES app_user(id),
 email VARCHAR(254) NOT NULL UNIQUE, verified_at BIGINT NOT NULL, digest VARCHAR(12) NOT NULL DEFAULT 'OFF'
);
CREATE TABLE desk_challenge (
 token_hash VARCHAR(64) PRIMARY KEY, user_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 purpose VARCHAR(16) NOT NULL, destination VARCHAR(254) NOT NULL, issued_at BIGINT NOT NULL, expires_at BIGINT NOT NULL,
 UNIQUE(user_id,purpose)
);
CREATE TABLE desk_identity (
 user_id VARCHAR(36) PRIMARY KEY REFERENCES app_user(id), orcid VARCHAR(19) NOT NULL UNIQUE, bound_at BIGINT NOT NULL
);
CREATE TABLE desk_resume (
 user_id VARCHAR(36) PRIMARY KEY REFERENCES app_user(id),
 published BOOLEAN NOT NULL DEFAULT FALSE, fields_json TEXT NOT NULL, public_json TEXT NOT NULL,
 public_aliases TEXT NOT NULL DEFAULT '', pinned_json TEXT NOT NULL, updated_at BIGINT NOT NULL
);
