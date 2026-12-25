ALTER TABLE required_route ADD COLUMN managed boolean NOT NULL DEFAULT false;
CREATE TABLE route_release (
 id uuid PRIMARY KEY,
 app_id uuid NOT NULL, agent_id uuid NOT NULL, scope text NOT NULL,
 FOREIGN KEY(app_id,agent_id,scope) REFERENCES required_route,
 base_revision bigint NOT NULL, old_mode text NOT NULL, old_hash text,
 execution_mode text NOT NULL, route_hash text NOT NULL,
 reference text NOT NULL, proposer text NOT NULL, reviewer text,
 state text NOT NULL DEFAULT 'PENDING' CHECK(state IN ('PENDING','APPROVED','REJECTED','WITHDRAWN')),
 CHECK(reviewer IS NULL OR reviewer<>proposer OR state='WITHDRAWN'),
 created_at timestamptz NOT NULL DEFAULT now(), decided_at timestamptz
);
CREATE UNIQUE INDEX pending_release ON route_release(app_id,agent_id,scope,base_revision) WHERE state='PENDING';
CREATE INDEX release_history ON route_release(app_id,agent_id,scope,created_at DESC);
