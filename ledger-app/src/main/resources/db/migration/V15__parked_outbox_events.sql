-- Parked events: events Kafka refuses for good, such as one larger than the broker accepts. Retrying one would fail
-- the same way forever and hold back every event behind it, so the relay sets it aside with the reason and goes on.
-- Once the cause is fixed, clearing parked_at and park_reason sends the event again.
ALTER TABLE outbox_events
    ADD COLUMN parked_at   TIMESTAMPTZ,
    ADD COLUMN park_reason TEXT,
    ADD CONSTRAINT parked_with_reason CHECK ((parked_at IS NULL) = (park_reason IS NULL));

-- The relay's poll skips parked events.
DROP INDEX outbox_events_unpublished;
CREATE INDEX outbox_events_unpublished ON outbox_events (created_at, id)
    WHERE published_at IS NULL AND parked_at IS NULL;

-- The parked events, for the gauge that counts them: a handful of rows, if any.
CREATE INDEX outbox_events_parked ON outbox_events (parked_at) WHERE parked_at IS NOT NULL AND published_at IS NULL;
