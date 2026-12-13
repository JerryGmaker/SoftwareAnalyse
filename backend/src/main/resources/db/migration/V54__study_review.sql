-- Preserve machine output and private corrections separately.
ALTER TABLE study_evidence ADD COLUMN corrections_json TEXT NOT NULL DEFAULT '{}';
ALTER TABLE study_project ADD COLUMN call_price_fen INTEGER NOT NULL DEFAULT 0;
ALTER TABLE study_project ADD COLUMN budget_fen INTEGER NOT NULL DEFAULT 0;
ALTER TABLE study_project ADD COLUMN call_limit INTEGER NOT NULL DEFAULT 10;
