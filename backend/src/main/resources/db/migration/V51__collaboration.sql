CREATE TABLE research_team (
 id VARCHAR(36) PRIMARY KEY, owner_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 title VARCHAR(120) NOT NULL, summary VARCHAR(600) NOT NULL, discoverable BOOLEAN NOT NULL,
 dataset VARCHAR(4) NOT NULL, created_at BIGINT NOT NULL, version BIGINT NOT NULL DEFAULT 1
);
CREATE TABLE team_member (
 team_id VARCHAR(36) NOT NULL REFERENCES research_team(id) ON DELETE CASCADE,
 user_id VARCHAR(36) NOT NULL REFERENCES app_user(id), access_role VARCHAR(10) NOT NULL,
 state VARCHAR(12) NOT NULL, PRIMARY KEY(team_id,user_id)
);
CREATE INDEX team_membership_lookup ON team_member(user_id,state,team_id);
CREATE TABLE team_work (
 team_id VARCHAR(36) NOT NULL REFERENCES research_team(id) ON DELETE CASCADE,
 work_id VARCHAR(36) NOT NULL REFERENCES work(id), section_name VARCHAR(100) NOT NULL,
 added_at BIGINT NOT NULL, PRIMARY KEY(team_id,work_id)
);
CREATE TABLE team_entry (
 id VARCHAR(36) PRIMARY KEY, team_id VARCHAR(36) NOT NULL REFERENCES research_team(id) ON DELETE CASCADE,
 actor_id VARCHAR(36) NOT NULL REFERENCES app_user(id), entry_kind VARCHAR(12) NOT NULL,
 work_id VARCHAR(36) REFERENCES work(id), assignee VARCHAR(36) REFERENCES app_user(id),
 content TEXT NOT NULL, due_date VARCHAR(10), completed BOOLEAN NOT NULL DEFAULT FALSE, created_at BIGINT NOT NULL
);
CREATE INDEX team_activity ON team_entry(team_id,created_at);
CREATE TABLE forum_post (
 id VARCHAR(36) PRIMARY KEY, author_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 parent_id VARCHAR(36) REFERENCES forum_post(id), work_id VARCHAR(36) REFERENCES work(id),
 dataset VARCHAR(4) NOT NULL, topic VARCHAR(120) NOT NULL, body TEXT NOT NULL,
 answer_id VARCHAR(36), state VARCHAR(12) NOT NULL, created_at BIGINT NOT NULL, edited_at BIGINT NOT NULL
);
CREATE INDEX forum_feed ON forum_post(dataset,created_at);
CREATE TABLE forum_vote (
 post_id VARCHAR(36) NOT NULL REFERENCES forum_post(id), voter_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 PRIMARY KEY(post_id,voter_id)
);
CREATE TABLE interaction_block (
 owner_id VARCHAR(36) NOT NULL REFERENCES app_user(id), target_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 PRIMARY KEY(owner_id,target_id)
);
CREATE TABLE moderation_case (
 id VARCHAR(36) PRIMARY KEY, post_id VARCHAR(36) NOT NULL REFERENCES forum_post(id),
 reporter_id VARCHAR(36) NOT NULL REFERENCES app_user(id), reason TEXT NOT NULL, evidence TEXT NOT NULL,
 state VARCHAR(16) NOT NULL, filed_at BIGINT NOT NULL, resolution TEXT NOT NULL, appeal TEXT NOT NULL
);
CREATE TABLE moderation_log (
 id VARCHAR(36) PRIMARY KEY, case_id VARCHAR(36) NOT NULL REFERENCES moderation_case(id),
 actor_id VARCHAR(36) NOT NULL REFERENCES app_user(id), decision VARCHAR(16) NOT NULL,
 basis TEXT NOT NULL, happened_at BIGINT NOT NULL
);
CREATE INDEX moderation_subject ON moderation_case(post_id,state);
CREATE TABLE research_file (
 id VARCHAR(36) PRIMARY KEY, owner_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
 team_id VARCHAR(36) REFERENCES research_team(id) ON DELETE CASCADE, work_id VARCHAR(36) NOT NULL REFERENCES work(id),
 revision INTEGER NOT NULL, file_name VARCHAR(150) NOT NULL, permission_note VARCHAR(600) NOT NULL,
 active BOOLEAN NOT NULL, checksum VARCHAR(64) NOT NULL, blob_data BYTEA NOT NULL, created_at BIGINT NOT NULL
);
CREATE INDEX file_scope ON research_file(owner_id,team_id,work_id,active);
