-- Published outbox events and the record of handled events are deleted once they are old enough (see the cleanup
-- jobs). These indexes let each run find the oldest rows without reading the whole table.
CREATE INDEX outbox_events_published_at ON outbox_events (published_at) WHERE published_at IS NOT NULL;
CREATE INDEX processed_events_processed_at ON processed_events (processed_at);
