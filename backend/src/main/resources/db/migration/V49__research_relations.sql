-- Reviewed public assertions are visible only within their catalog release interval.
CREATE TABLE research_record (
 id VARCHAR(36) PRIMARY KEY,
 work_id VARCHAR(36) NOT NULL REFERENCES work(id),
 target_id VARCHAR(36) REFERENCES work(id),
 institution_id VARCHAR(80) REFERENCES institution(id),
 kind VARCHAR(30) NOT NULL,
 label VARCHAR(300) NOT NULL,
 resource_url VARCHAR(2048) NOT NULL,
 version_label VARCHAR(120) NOT NULL,
 license_text VARCHAR(200) NOT NULL,
 access_state VARCHAR(20) NOT NULL,
 version_date VARCHAR(10) NOT NULL,
 evidence_url VARCHAR(2048) NOT NULL,
 evidence VARCHAR(1500) NOT NULL,
 applicant_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 submitted_revision BIGINT NOT NULL,
 state VARCHAR(20) NOT NULL CHECK (state IN ('PENDING','NEEDS_INFO','APPROVED','REJECTED','REVOKED')),
 version INTEGER NOT NULL,
 active_key VARCHAR(64) UNIQUE,
 published_revision BIGINT,
 withdrawn_revision BIGINT,
 verified_at BIGINT,
 updated_at BIGINT NOT NULL
);
CREATE INDEX research_record_source ON research_record(work_id,published_revision,withdrawn_revision);
CREATE INDEX research_record_target ON research_record(target_id,published_revision,withdrawn_revision);
CREATE INDEX research_record_claim ON research_record(institution_id,state,work_id);
CREATE INDEX research_record_applicant ON research_record(applicant_id,updated_at);
CREATE INDEX research_record_queue ON research_record(state,updated_at);
CREATE TABLE research_record_event (
 record_id VARCHAR(36) NOT NULL REFERENCES research_record(id),
 version INTEGER NOT NULL, actor_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 action VARCHAR(24) NOT NULL, reason VARCHAR(1500) NOT NULL, evidence_url VARCHAR(2048) NOT NULL,
 revision BIGINT NOT NULL, created_at BIGINT NOT NULL, PRIMARY KEY(record_id,version)
);
CREATE TABLE research_fulltext_request (
 id VARCHAR(36) PRIMARY KEY, work_id VARCHAR(36) NOT NULL REFERENCES work(id),
 reader_id VARCHAR(36) NOT NULL REFERENCES app_user(id), author_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 binding_id BIGINT NOT NULL, state VARCHAR(16) NOT NULL, active_key VARCHAR(64) UNIQUE,
 response_url VARCHAR(2048) NOT NULL, version INTEGER NOT NULL, created_at BIGINT NOT NULL, updated_at BIGINT NOT NULL
);
CREATE INDEX research_request_reader ON research_fulltext_request(reader_id,updated_at);
CREATE INDEX research_request_author ON research_fulltext_request(author_id,reader_id,state);
