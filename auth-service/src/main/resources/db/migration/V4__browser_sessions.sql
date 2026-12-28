-- Browser sessions (ADR-032). Set when a browser session rotates a token: if the answer never reached the browser, the
-- old token is accepted again for a short time and this replacement is revoked. Null for tokens of API clients.
-- No foreign key, so a later cleanup job may delete old tokens in any order.
ALTER TABLE refresh_tokens ADD COLUMN replaced_by UUID;
