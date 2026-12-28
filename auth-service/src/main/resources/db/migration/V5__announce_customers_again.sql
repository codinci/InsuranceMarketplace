-- notification-service now needs the address of every customer (ADR-033). Kafka may no longer hold old registrations, so
-- the outbox sends them once more. Rows that exist keep their event id, so nobody is welcomed twice.
UPDATE outbox_events
SET published_at = NULL, attempts = 0
WHERE event_type = 'UserRegistered' AND published_at IS NOT NULL;

-- Customers from before auth-service had an outbox were never announced. The event carries their real registration time.
INSERT INTO outbox_events (event_id, topic, message_key, event_type, payload, created_at)
SELECT missing.event_id,
       'user.events',
       missing.id::text,
       'UserRegistered',
       json_build_object(
           'eventId', missing.event_id,
           'type', 'UserRegistered',
           'version', 1,
           'occurredAt', to_char(missing.created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
           'aggregateId', missing.id,
           'insurerId', NULL,
           'correlationId', 'none',
           'payload', json_build_object(
               'userId', missing.id,
               'email', missing.email,
               'firstName', missing.first_name,
               'lastName', missing.last_name))::text,
       missing.created_at
FROM (
    SELECT gen_random_uuid() AS event_id, u.*
    FROM users u
    WHERE EXISTS (SELECT 1 FROM user_roles r WHERE r.user_id = u.id AND r.role = 'CUSTOMER')
      AND NOT EXISTS (
          SELECT 1 FROM outbox_events o WHERE o.event_type = 'UserRegistered' AND o.message_key = u.id::text)
) missing;
