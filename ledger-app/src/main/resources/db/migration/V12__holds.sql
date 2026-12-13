-- Holds: money set aside in an account for a payment that is not decided yet.
-- A hold is not a movement of money, so it writes no entries: it adds to accounts.held, and an account may spend only
-- its available amount, balance - held.

ALTER TABLE accounts ADD COLUMN held BIGINT NOT NULL DEFAULT 0;
ALTER TABLE accounts ADD CONSTRAINT held_non_negative CHECK (held >= 0);
-- Last line of defense against spending held money if the Java code has a bug.
ALTER TABLE accounts ADD CONSTRAINT available_non_negative CHECK (allow_negative OR balance - held >= 0);

-- The account a merchant's captured payments collect in until they are settled.
ALTER TABLE accounts DROP CONSTRAINT accounts_type_check;
ALTER TABLE accounts ADD CONSTRAINT accounts_type_check
    CHECK (type IN ('USER_WALLET', 'SYSTEM', 'MERCHANT_PAYOUT', 'CLEARING'));

CREATE TABLE holds (
    id         UUID        PRIMARY KEY DEFAULT uuidv7(),
    account_id UUID        NOT NULL REFERENCES accounts (id),
    reference  UUID        NOT NULL UNIQUE,                -- id of the business object the money is held for
    amount     BIGINT      NOT NULL CHECK (amount > 0),
    status     TEXT        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'CAPTURED', 'RELEASED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    closed_at  TIMESTAMPTZ,
    CONSTRAINT closed_exactly_when_not_active CHECK ((status = 'ACTIVE') = (closed_at IS NULL))
);
-- What an account holds right now: invariant H1 sums these.
CREATE INDEX holds_active_account_id ON holds (account_id) WHERE status = 'ACTIVE';
