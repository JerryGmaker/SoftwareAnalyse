-- Earlier inbox records deliberately stay in the private inbox. A URL alone cannot prove access.
ALTER TABLE desk_message ADD COLUMN event_object VARCHAR(200);
ALTER TABLE desk_message ADD COLUMN event_dataset VARCHAR(4);
CREATE INDEX desk_activity_lookup ON desk_message(user_id,event_dataset,created_at,id);
