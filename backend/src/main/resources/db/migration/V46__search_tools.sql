-- Public concept vectors track the immutable content version, not the viewer.
CREATE TABLE search_concept_vector (
 work_id VARCHAR(36) NOT NULL,
 revision BIGINT NOT NULL,
 model VARCHAR(48) NOT NULL,
 weights VARCHAR(500) NOT NULL,
 PRIMARY KEY (work_id,revision,model),
 FOREIGN KEY (work_id,revision) REFERENCES work_revision(id,revision) ON DELETE CASCADE
);

CREATE TABLE search_preference (
 user_id VARCHAR(36) NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
 simulated BOOLEAN NOT NULL,
 enabled BOOLEAN NOT NULL DEFAULT FALSE,
 interest VARCHAR(100) NOT NULL DEFAULT '',
 muted VARCHAR(2000) NOT NULL DEFAULT '',
 PRIMARY KEY (user_id,simulated)
);
