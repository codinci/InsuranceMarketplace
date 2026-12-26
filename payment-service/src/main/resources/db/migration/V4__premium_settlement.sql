-- Premium reconciliation (PLAN 11, ADR-027). Set once policy-service has said what became of a premium's policy:
-- the money is kept for a policy that took effect, or refunded for one that never did. Null means nobody has yet.
ALTER TABLE payments ADD COLUMN settled_at TIMESTAMP WITH TIME ZONE;

-- The reconciliation run pages through unsettled premiums by id. An expired premium needs no answer.
CREATE INDEX payments_unsettled_premiums ON payments (id)
    WHERE reference_type = 'POLICY' AND settled_at IS NULL AND status <> 'EXPIRED';
