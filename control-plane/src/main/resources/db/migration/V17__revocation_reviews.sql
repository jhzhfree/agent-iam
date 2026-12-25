CREATE TABLE revocation_review (
 id uuid PRIMARY KEY,
 agent_id uuid NOT NULL REFERENCES agent(id),
 reference text,
 requested_by text NOT NULL,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 expires_at timestamptz NOT NULL DEFAULT clock_timestamp() + interval '15 minutes',
 state text NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING','EXPIRED','CANCELLED','REJECTED','REVOKED')),
 reviewed_by text,
 reviewed_at timestamptz,
 keycloak_sync text,
 gateway_receipt text,
 CHECK (state NOT IN ('REVOKED','REJECTED') OR (reviewed_by IS NOT NULL AND requested_by<>reviewed_by))
);
CREATE UNIQUE INDEX revocation_pending_agent ON revocation_review(agent_id) WHERE state='PENDING';
CREATE INDEX revocation_recent ON revocation_review(created_at DESC);
