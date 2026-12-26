-- Callers choose their own Idempotency-Key, so a key this service makes for itself must not share their namespace
-- (ADR-027). Otherwise a caller who used that text before would block a refund after the provider had paid it.
ALTER TABLE payment_transactions ADD COLUMN key_scope VARCHAR(10) NOT NULL DEFAULT 'CLIENT'
    CHECK (key_scope IN ('CLIENT', 'INTERNAL'));

-- Until now this service's own keys were the first attempts of payouts and refunds: their key is the payment's intent key.
UPDATE payment_transactions t SET key_scope = 'INTERNAL'
FROM payments p
WHERE p.id = t.payment_id AND p.reference_type IN ('CLAIM', 'REFUND') AND t.idempotency_key = p.intent_key;

-- Every new row says which scope it is in.
ALTER TABLE payment_transactions ALTER COLUMN key_scope DROP DEFAULT;

ALTER TABLE payment_transactions DROP CONSTRAINT payment_transactions_idempotency_key_key;
ALTER TABLE payment_transactions
    ADD CONSTRAINT payment_transactions_key_per_scope UNIQUE (key_scope, idempotency_key);
