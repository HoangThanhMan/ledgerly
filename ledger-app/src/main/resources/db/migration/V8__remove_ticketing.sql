-- Ticket sales are no longer part of the application.
--
-- The ledger keeps the TICKET_PURCHASE transactions and their entries: it is append-only, and the balances of the
-- wallets that bought or sold tickets are the sums of those entries. Only the tables of the sales themselves go.
DROP TABLE ticket_orders, ticket_classes, events;

-- Nothing reads the tickets topic any more, so a ticket event the relay has not sent yet would go to nobody.
-- Events already published stay, as the record of what was sent.
DELETE FROM outbox_events WHERE event_type = 'TicketPurchased' AND published_at IS NULL;

-- One role for every user. A user may only use their own wallets, whatever role they had.
ALTER TABLE users DROP CONSTRAINT users_role_check;
UPDATE users SET role = 'CUSTOMER';
ALTER TABLE users ADD CONSTRAINT users_role_check CHECK (role IN ('CUSTOMER'));
