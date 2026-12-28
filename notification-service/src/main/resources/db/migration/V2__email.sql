-- Email (ADR-033). The address a customer registered with, from UserRegistered. Personal data: never logged or returned.
CREATE TABLE customer_contacts (
    user_id UUID PRIMARY KEY,
    email   VARCHAR(254) NOT NULL
);

-- At most one email per notification. Rows exist only for notifications written while email was turned on.
CREATE TABLE email_deliveries (
    notification_id   UUID PRIMARY KEY REFERENCES notification_log (id),
    recipient_user_id UUID NOT NULL,
    status            VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'SENT', 'EXPIRED')),
    attempts          INTEGER NOT NULL DEFAULT 0,
    next_attempt_at   TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at        TIMESTAMP WITH TIME ZONE NOT NULL,
    sent_at           TIMESTAMP WITH TIME ZONE
);

CREATE INDEX email_deliveries_pending ON email_deliveries (next_attempt_at) WHERE status = 'PENDING';
