CREATE TABLE certification_sync (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 batch uuid NOT NULL,
 agent_id uuid NOT NULL,
 app_id uuid NOT NULL,
 enrollment_id uuid NOT NULL,
 client text NOT NULL,
 attempts integer NOT NULL DEFAULT 0,
 next_attempt timestamptz DEFAULT clock_timestamp(),
 last_attempt timestamptz,
 completed_at timestamptz,
 FOREIGN KEY(batch,agent_id) REFERENCES binding_decision(batch,agent_id),
 UNIQUE(batch,enrollment_id)
);
CREATE INDEX certification_due ON certification_sync(next_attempt,id) WHERE next_attempt IS NOT NULL;
CREATE INDEX certification_open ON certification_sync(app_id) WHERE completed_at IS NULL;
