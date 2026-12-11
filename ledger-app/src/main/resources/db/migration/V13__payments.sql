-- Payments: a customer pays a merchant from a wallet. The money is held first, then captured into the merchant's
-- clearing account or released, once the payment is decided. Every change of status is a conditional UPDATE on the
-- status it expects, so two deciders racing on one payment cannot both win.

CREATE TABLE payments (
    id                     UUID        PRIMARY KEY,                -- also the reference of the payment's hold
    merchant_id            UUID        NOT NULL REFERENCES merchants (id),
    customer_id            UUID        NOT NULL REFERENCES users (id),
    wallet_id              UUID        NOT NULL REFERENCES accounts (id),
    amount                 BIGINT      NOT NULL CHECK (amount > 0),
    currency               CHAR(3)     NOT NULL,
    refunded_amount        BIGINT      NOT NULL DEFAULT 0,
    merchant_reference     TEXT        CHECK (length(merchant_reference) BETWEEN 1 AND 100),
    status                 TEXT        NOT NULL DEFAULT 'PENDING_RISK'
                                       CHECK (status IN ('PENDING_RISK', 'IN_REVIEW', 'CAPTURED', 'DECLINED')),
    decline_reason         TEXT,
    risk_deadline          TIMESTAMPTZ NOT NULL,                   -- declined as risk-timeout if still pending
    review_deadline        TIMESTAMPTZ,                            -- declined as review-expired if still in review
    capture_transaction_id UUID        REFERENCES ledger_transactions (id),
    created_at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    decided_at             TIMESTAMPTZ,
    CONSTRAINT refunded_within_amount CHECK (refunded_amount BETWEEN 0 AND amount),
    CONSTRAINT refunds_only_when_captured CHECK (status = 'CAPTURED' OR refunded_amount = 0),
    CONSTRAINT captured_with_transaction CHECK ((status = 'CAPTURED') = (capture_transaction_id IS NOT NULL)),
    CONSTRAINT declined_with_reason CHECK ((status = 'DECLINED') = (decline_reason IS NOT NULL)),
    CONSTRAINT in_review_with_deadline CHECK (status <> 'IN_REVIEW' OR review_deadline IS NOT NULL),
    CONSTRAINT decided_when_final CHECK ((status IN ('CAPTURED', 'DECLINED')) = (decided_at IS NOT NULL))
);
-- The payments waiting for a decision, oldest first, and the ones past their deadline.
CREATE INDEX payments_pending_risk ON payments (risk_deadline) WHERE status = 'PENDING_RISK';
CREATE INDEX payments_in_review ON payments (review_deadline) WHERE status = 'IN_REVIEW';
CREATE INDEX payments_merchant_id ON payments (merchant_id, created_at);
