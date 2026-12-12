CREATE TABLE study_project (
 id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 question VARCHAR(500) NOT NULL, plan TEXT NOT NULL, dataset VARCHAR(4) NOT NULL,
 catalog_revision BIGINT NOT NULL, selected_json TEXT NOT NULL, excluded_json TEXT NOT NULL,
 mode VARCHAR(15) NOT NULL, engine VARCHAR(120) NOT NULL, model_calls INTEGER NOT NULL DEFAULT 0,
 state VARCHAR(20) NOT NULL, started_at BIGINT NOT NULL, updated_at BIGINT NOT NULL,
 next_item INTEGER NOT NULL DEFAULT 0, version BIGINT NOT NULL DEFAULT 1,
 last_error VARCHAR(300) NOT NULL DEFAULT '', report_text TEXT NOT NULL DEFAULT ''
);
CREATE INDEX study_owner ON study_project(user_id,updated_at);
CREATE TABLE study_evidence (
 project_id VARCHAR(36) NOT NULL REFERENCES study_project(id) ON DELETE CASCADE,
 ordinal INTEGER NOT NULL, work_id VARCHAR(36) NOT NULL REFERENCES work(id),
 evidence_json TEXT NOT NULL, PRIMARY KEY(project_id,ordinal), UNIQUE(project_id,work_id)
);
