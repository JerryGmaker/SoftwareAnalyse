ALTER TABLE research_file ADD COLUMN page_count INTEGER;
CREATE TABLE private_pdf_mark (
    id VARCHAR(36) PRIMARY KEY,
    file_id VARCHAR(36) NOT NULL REFERENCES research_file(id) ON DELETE CASCADE,
    user_id VARCHAR(36) NOT NULL REFERENCES app_user(id),
    page_number INTEGER NOT NULL CHECK (page_number BETWEEN 1 AND 250),
    left_pos INTEGER NOT NULL CHECK (left_pos >= 0),
    top_pos INTEGER NOT NULL CHECK (top_pos >= 0),
    rect_width INTEGER NOT NULL CHECK (rect_width > 0),
    rect_height INTEGER NOT NULL CHECK (rect_height > 0),
    note VARCHAR(1000) NOT NULL,
    created_at BIGINT NOT NULL,
    CHECK (left_pos+rect_width <= 1000 AND top_pos+rect_height <= 1000)
);
CREATE INDEX pdf_mark_page ON private_pdf_mark(file_id,user_id,page_number,created_at);
