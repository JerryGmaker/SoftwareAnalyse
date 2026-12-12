-- Existing canonical institutions remain the source of names, country evidence and aliases.
CREATE TABLE research_unit (
 institution_id VARCHAR(80) NOT NULL REFERENCES institution(id),
 parent_id VARCHAR(80) REFERENCES institution(id),
 unit_kind VARCHAR(16) NOT NULL,
 revision BIGINT NOT NULL, valid_to BIGINT,
 evidence_url VARCHAR(2048) NOT NULL,
 created_by VARCHAR(36) NOT NULL REFERENCES app_user(id),
 PRIMARY KEY(institution_id,revision),
 CHECK(parent_id IS NULL OR parent_id<>institution_id)
);
CREATE INDEX research_unit_parent ON research_unit(parent_id,revision,valid_to);
CREATE TABLE research_steward (
 institution_id VARCHAR(80) NOT NULL REFERENCES institution(id),
 user_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 enabled BOOLEAN NOT NULL, version INTEGER NOT NULL,
 updated_by VARCHAR(36) NOT NULL REFERENCES app_user(id), updated_at BIGINT NOT NULL,
 PRIMARY KEY (institution_id,user_id)
);
CREATE INDEX research_steward_user ON research_steward(user_id,enabled);
