-- Reading progress and favorites have independent lifecycles.
CREATE TABLE library_favorite (
 user_id VARCHAR(36) NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
 work_id VARCHAR(36) NOT NULL REFERENCES work(id),
 folder VARCHAR(80) NOT NULL DEFAULT '', tags VARCHAR(500) NOT NULL DEFAULT '',
 saved_at BIGINT NOT NULL, PRIMARY KEY(user_id,work_id)
);
CREATE INDEX library_favorite_time_idx ON library_favorite(user_id,saved_at,work_id);
CREATE TABLE library_reading (
 user_id VARCHAR(36) NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
 work_id VARCHAR(36) NOT NULL REFERENCES work(id),
 progress INTEGER NOT NULL DEFAULT 0 CHECK (progress BETWEEN 0 AND 100),
 read_at BIGINT NOT NULL, PRIMARY KEY(user_id,work_id)
);
CREATE INDEX library_reading_time_idx ON library_reading(user_id,read_at,work_id);
CREATE TABLE library_search (
 user_id VARCHAR(36) NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
 query_hash VARCHAR(64) NOT NULL, query_string TEXT NOT NULL, searched_at BIGINT NOT NULL,
 PRIMARY KEY(user_id,query_hash)
);
CREATE INDEX library_search_time_idx ON library_search(user_id,searched_at,query_hash);
