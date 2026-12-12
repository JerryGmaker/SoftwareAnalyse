-- Published editions are immutable. No ranking data is bundled with the application.
CREATE TABLE journal_ranking_release (
    revision BIGINT PRIMARY KEY,
    scheme VARCHAR(3) NOT NULL CHECK (scheme IN ('JCR','CAS')),
    edition_year INTEGER NOT NULL,
    source_name VARCHAR(200) NOT NULL,
    source_url VARCHAR(2048) NOT NULL,
    created_by VARCHAR(36) NOT NULL REFERENCES app_user(id),
    created_at BIGINT NOT NULL
);
CREATE INDEX journal_ranking_release_idx ON journal_ranking_release(scheme,revision);
CREATE TABLE journal_ranking_entry (
    revision BIGINT NOT NULL REFERENCES journal_ranking_release(revision),
    venue_key VARCHAR(300) NOT NULL,
    subject VARCHAR(150) NOT NULL,
    tier VARCHAR(2) NOT NULL,
    PRIMARY KEY (revision,venue_key,subject)
);
CREATE INDEX journal_ranking_tier_idx ON journal_ranking_entry(revision,tier,venue_key);
