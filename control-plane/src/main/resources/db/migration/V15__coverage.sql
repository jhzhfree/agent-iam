CREATE TABLE required_route (
 app_id uuid REFERENCES application,
 agent_id uuid REFERENCES agent,
 scope text NOT NULL,
 execution_mode text NOT NULL CHECK(execution_mode IN ('autonomous','on_behalf_of')),
 route_hash text,
 bypass_risk boolean NOT NULL,
 reference text NOT NULL,
 revision bigint NOT NULL DEFAULT 1,
 updated_by text NOT NULL,
 updated_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(app_id,agent_id,scope)
);
CREATE VIEW route_coverage AS
 SELECT app_id,agent_id,scope,r.agent_id IS NOT NULL AS required,
   r.execution_mode AS expected_mode,r.route_hash AS expected_hash,r.bypass_risk,
   r.reference,r.revision,r.updated_at,s.id,s.execution_mode,s.route_hash,s.evidence,s.valid_until,
   CASE WHEN r.agent_id IS NULL THEN 'EXTRA'
        WHEN r.bypass_risk THEN 'BYPASS'
        WHEN r.route_hash IS NULL THEN 'UNKNOWN_HASH'
        WHEN s.id IS NULL THEN 'MISSING'
        WHEN r.execution_mode<>s.execution_mode THEN 'MODE'
        WHEN r.route_hash<>s.route_hash THEN 'HASH'
        WHEN s.verified_by IS NULL OR s.verified_by=s.registered_by OR s.evidence IS NULL
          OR s.valid_until IS NULL THEN 'PENDING'
        WHEN s.valid_until<=statement_timestamp() THEN 'EXPIRED'
        ELSE 'VERIFIED' END AS finding
 FROM required_route r FULL JOIN protection_scope s USING(app_id,agent_id,scope);
