-- Refunds: money a merchant gives back on a captured payment, from its clearing account to the customer's wallet.
-- A payment may be refunded several times in part; payments.refunded_amount, raised by a conditional UPDATE, keeps
-- the total within the amount paid.

CREATE TABLE refunds (
    id                UUID        PRIMARY KEY DEFAULT uuidv7(),
    payment_id        UUID        NOT NULL REFERENCES payments (id),
    amount            BIGINT      NOT NULL CHECK (amount > 0),
    transaction_id    UUID        NOT NULL UNIQUE REFERENCES ledger_transactions (id),
    requested_by_user UUID        REFERENCES users (id),       -- a member of the merchant, or an operator
    requested_by_key  UUID        REFERENCES api_keys (id),    -- or one of the merchant's API keys
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT requested_by_one CHECK ((requested_by_user IS NULL) <> (requested_by_key IS NULL))
);
CREATE INDEX refunds_payment_id ON refunds (payment_id);
