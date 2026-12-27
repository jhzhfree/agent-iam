CREATE TABLE binding_decision (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 batch uuid NOT NULL, app_id uuid NOT NULL, agent_id uuid NOT NULL,
 fingerprint text NOT NULL, reviewer text NOT NULL, ticket text NOT NULL,
 action text NOT NULL CHECK(action IN ('RETAIN','REVOKE')),
 reviewed_at timestamptz NOT NULL DEFAULT statement_timestamp(),
 due_at timestamptz,
 UNIQUE(batch,agent_id)
);
CREATE INDEX binding_decision_latest ON binding_decision(app_id,agent_id,id DESC);

-- Every configured proxy scope is a candidate. A policy alone grants no agent access.
CREATE VIEW discovered_route AS
 WITH declared AS (
   SELECT DISTINCT app_id,agent_id,s.scope FROM binding
   CROSS JOIN LATERAL unnest(string_to_array(scopes,' ')) s(scope)
   WHERE s.scope ~ '^proxy:(llm|agent|api|mcp):[a-z][a-z0-9_-]{0,62}$'
 ), routes AS (
   SELECT * FROM declared
   UNION SELECT app_id,agent_id,scope FROM route_coverage
   UNION SELECT app_id,agent_id,scope FROM connector_profile WHERE NOT archived
 ), all_routes AS (
   SELECT * FROM routes
   UNION ALL SELECT p.app_id,NULL,p.scope FROM gateway_access p
    WHERE NOT EXISTS(SELECT FROM routes r WHERE r.app_id=p.app_id AND r.scope=p.scope)
 )
 SELECT r.app_id,r.agent_id,r.scope,split_part(r.scope,':',2) AS kind,
   d.agent_id IS NOT NULL AS declared,coalesce(p.enabled,false) AS policy_enabled,
   x.target,x.resource,x.revision AS connector_revision,p.revision AS policy_revision,
   coalesce(c.required,false) AS required,c.expected_mode,c.execution_mode,c.expected_hash,
   c.revision AS baseline_revision,c.valid_until AS evidence_until,
   CASE WHEN r.agent_id IS NULL THEN 'UNASSIGNED' ELSE coalesce(c.finding,'UNLISTED') END AS finding
 FROM all_routes r LEFT JOIN declared d USING(app_id,agent_id,scope)
 LEFT JOIN gateway_access p ON p.app_id=r.app_id AND p.scope=r.scope
 LEFT JOIN connector_profile x ON x.app_id=r.app_id AND x.agent_id=r.agent_id AND x.scope=r.scope AND NOT x.archived
 LEFT JOIN route_coverage c ON c.app_id=r.app_id AND c.agent_id=r.agent_id AND c.scope=r.scope;

CREATE VIEW certification_queue AS
 WITH subjects AS (
 SELECT b.app_id,b.agent_id,a.name AS agent,b.enabled,b.scopes,b.valid_until,
   b.owner_id IS NOT NULL AS linked,g.name AS role_name,g.scopes AS role_scopes,
   coalesce(e.eligibility,'UNRESTRICTED') AS eligibility,
   encode(sha256(convert_to(jsonb_build_array(b.app_id,b.agent_id,b.binding_epoch,b.scopes,
     b.assignment_revision,b.owner_id,b.group_id,b.valid_until,g.revision,u.revision,e.eligibility,
     (SELECT jsonb_agg(to_jsonb(r) ORDER BY r.scope) FROM discovered_route r
       WHERE r.app_id=b.app_id AND r.agent_id=b.agent_id))::text,'UTF8')),'hex') AS fingerprint
 FROM binding b JOIN agent a ON a.id=b.agent_id
 LEFT JOIN application_group g ON g.app_id=b.app_id AND g.id=b.group_id
 LEFT JOIN directory_user u ON u.id=b.owner_id
 LEFT JOIN role_eligibility e ON e.app_id=b.app_id AND e.agent_id=b.agent_id
 )
 SELECT s.*,h.reviewed_at,h.reviewer,h.ticket,h.due_at,
   s.fingerprint||'.'||coalesce(h.id,0)::text AS stamp,
   CASE WHEN NOT s.enabled THEN 'DISABLED'
        WHEN h.id IS NULL THEN 'NEW'
        WHEN s.fingerprint<>h.fingerprint OR h.action='REVOKE' THEN 'CHANGED'
        WHEN h.due_at<=statement_timestamp() THEN 'DUE' ELSE 'CURRENT' END AS state
 FROM subjects s LEFT JOIN LATERAL (
   SELECT * FROM binding_decision h WHERE h.app_id=s.app_id AND h.agent_id=s.agent_id
   ORDER BY id DESC LIMIT 1
 ) h ON true;
