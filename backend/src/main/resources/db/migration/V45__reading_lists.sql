CREATE TABLE reading_list (
    id VARCHAR(36) PRIMARY KEY,
    owner_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
    title VARCHAR(120) NOT NULL, introduction TEXT NOT NULL,
    dataset VARCHAR(4) NOT NULL CHECK (dataset IN ('demo','real')),
    catalog_revision BIGINT NOT NULL, updated_at BIGINT NOT NULL,
    version BIGINT NOT NULL DEFAULT 1,
    visibility VARCHAR(10) NOT NULL DEFAULT 'PRIVATE' CHECK (visibility IN ('PRIVATE','LINK','PUBLIC'))
);
CREATE INDEX list_owner_idx ON reading_list(owner_id,updated_at);
CREATE INDEX list_catalog_idx ON reading_list(dataset,visibility,updated_at);
CREATE TABLE reading_list_item (
    list_id VARCHAR(36) NOT NULL REFERENCES reading_list(id) ON DELETE CASCADE,
    work_id VARCHAR(36) NOT NULL REFERENCES work(id),
    ordinal INTEGER NOT NULL, recommendation VARCHAR(500) NOT NULL,
    PRIMARY KEY(list_id,work_id), UNIQUE(list_id,ordinal)
);
CREATE TABLE reading_list_grant (
    list_id VARCHAR(36) PRIMARY KEY REFERENCES reading_list(id) ON DELETE CASCADE,
    token_hash VARCHAR(64) NOT NULL UNIQUE, issued_at BIGINT NOT NULL
);
CREATE TABLE reading_list_follow (
    list_id VARCHAR(36) NOT NULL REFERENCES reading_list(id) ON DELETE CASCADE,
    user_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
    PRIMARY KEY(list_id,user_id)
);
