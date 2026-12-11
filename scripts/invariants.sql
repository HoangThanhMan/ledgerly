-- Ledger invariants I1–I4, hold invariants H1–H2 and payment invariants P1–P3.
--
-- Every query lists violations, so a sound ledger returns no rows from any of them.
-- Run by hand after a load test or a chaos scenario:
--
--   psql "postgresql://ledgerly:ledgerly@localhost:5433/ledger" -f scripts/invariants.sql
--
-- The integration tests run these same statements through InvariantChecker, which splits this file on the
-- "-- <letter><n>:" comment lines. Keep one statement per invariant.

-- I1: every ledger transaction is balanced
SELECT transaction_id, sum(amount) AS entries_sum
FROM entries
GROUP BY transaction_id
HAVING sum(amount) <> 0;

-- I2: no account is negative unless it is allowed to be
SELECT id, balance
FROM accounts
WHERE balance < 0 AND NOT allow_negative;

-- I3: each balance equals the sum of the account's entries
SELECT a.id, a.balance, coalesce(sum(e.amount), 0) AS entries_sum
FROM accounts a
LEFT JOIN entries e ON e.account_id = a.id
GROUP BY a.id
HAVING a.balance <> coalesce(sum(e.amount), 0);

-- I4: all balances, system accounts included, sum to zero
SELECT sum(balance) AS total_balance
FROM accounts
HAVING sum(balance) <> 0;

-- H1: what an account holds equals the sum of its active holds
SELECT a.id, a.held, coalesce(sum(h.amount), 0)::bigint AS active_holds
FROM accounts a
LEFT JOIN holds h ON h.account_id = a.id AND h.status = 'ACTIVE'
GROUP BY a.id
HAVING a.held <> coalesce(sum(h.amount), 0);

-- H2: no account holds more than its balance, or a negative amount, unless it may go negative
SELECT id, balance, held
FROM accounts
WHERE NOT allow_negative AND (held < 0 OR balance - held < 0);

-- P1: a captured payment has its hold captured and exactly one capture, which took the amount from the wallet, and
-- its refunds add up to its refunded amount
SELECT p.id, p.amount, p.refunded_amount, h.status AS hold_status
FROM payments p
LEFT JOIN holds h ON h.reference = p.id
WHERE p.status = 'CAPTURED'
  AND (h.status IS DISTINCT FROM 'CAPTURED'
       OR (SELECT count(*) FROM ledger_transactions t
           WHERE t.type = 'PAYMENT_CAPTURE' AND t.reference = p.id::text) <> 1
       OR NOT EXISTS (SELECT 1 FROM entries e
                      WHERE e.transaction_id = p.capture_transaction_id
                        AND e.account_id = p.wallet_id AND e.amount = -p.amount)
       OR p.refunded_amount <> (SELECT coalesce(sum(r.amount), 0) FROM refunds r WHERE r.payment_id = p.id));

-- P2: a payment that is not captured moved no money, and its hold is released if declined, active while waiting
SELECT p.id, p.status, h.status AS hold_status
FROM payments p
LEFT JOIN holds h ON h.reference = p.id
WHERE p.status <> 'CAPTURED'
  AND (h.status IS DISTINCT FROM CASE WHEN p.status = 'DECLINED' THEN 'RELEASED' ELSE 'ACTIVE' END
       OR EXISTS (SELECT 1 FROM ledger_transactions t WHERE t.reference = p.id::text));

-- P3: no payment waits for screening for more than two sweeps (10 seconds) past its deadline
SELECT id, risk_deadline
FROM payments
WHERE status = 'PENDING_RISK' AND risk_deadline < now() - interval '10 seconds';
