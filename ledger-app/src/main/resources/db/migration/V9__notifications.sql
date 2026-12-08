-- The tables of the notifications module. They lived in a database of their own while notifications ran as a
-- separate service; the worker role now writes them here. Nothing is copied over: a notification is a message for
-- the user, not a record the ledger depends on.

-- Events the worker has handled. Kafka delivers an event at least once, and the outbox relay may publish it
-- more than once, so the same eventId can arrive many times.
CREATE TABLE processed_events (
    event_id     UUID        PRIMARY KEY,
    event_type   TEXT        NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE notifications (
    id         UUID        PRIMARY KEY DEFAULT uuidv7(),
    account_id UUID        NOT NULL,                       -- the wallet whose owner is told
    message    TEXT        NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
