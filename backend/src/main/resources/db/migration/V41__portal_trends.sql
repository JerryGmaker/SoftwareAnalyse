-- One vote per subject and network address per Shanghai calendar day.
-- Public trends keep no free-text queries, raw addresses, timestamps or account IDs.
CREATE TABLE portal_trend (
    simulated BOOLEAN NOT NULL,
    activity VARCHAR(8) NOT NULL CHECK (activity IN ('SEARCH','DOWNLOAD')),
    event_day DATE NOT NULL,
    subject_key VARCHAR(100) NOT NULL,
    visitor_hash VARCHAR(64) NOT NULL,
    PRIMARY KEY (simulated, activity, event_day, subject_key, visitor_hash)
);
CREATE INDEX portal_trend_expiry_idx ON portal_trend(event_day);

-- All API replicas need the same installation-specific salt across restarts.
CREATE TABLE portal_trend_config (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    visitor_salt VARCHAR(36)
);
INSERT INTO portal_trend_config(id) VALUES (1);
