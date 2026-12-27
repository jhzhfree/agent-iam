CREATE TABLE scope_review (
 id uuid PRIMARY KEY,
 app_id uuid NOT NULL,
 agent_id uuid NOT NULL,
 scope text NOT NULL CHECK(scope ~ '^proxy:(api|mcp):[a-z][a-z0-9_-]{0,62}$'),
 stamp text NOT NULL,
 ticket text NOT NULL,
 requester text NOT NULL,
 requested_at timestamptz NOT NULL DEFAULT statement_timestamp(),
 expires_at timestamptz NOT NULL DEFAULT statement_timestamp()+interval '24 hours',
 state text NOT NULL DEFAULT 'PENDING' CHECK(state IN ('PENDING','REMOVED','CANCELLED','REJECTED','EXPIRED')),
 reviewer text,
 decided_at timestamptz,
 FOREIGN KEY(agent_id,app_id) REFERENCES binding(agent_id,app_id),
 CHECK(state NOT IN ('REMOVED','REJECTED') OR (reviewer IS NOT NULL AND reviewer<>requester))
);
CREATE UNIQUE INDEX pending_scope_review ON scope_review(app_id,agent_id,scope) WHERE state='PENDING';
CREATE INDEX scope_review_history ON scope_review(app_id,requested_at DESC);
