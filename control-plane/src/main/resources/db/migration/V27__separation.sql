CREATE TABLE separation_rule (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 app_id uuid NOT NULL REFERENCES application(id),
 first_scope text NOT NULL,
 second_scope text NOT NULL,
 ticket text NOT NULL,
 created_by text NOT NULL,
 removal_id uuid,
 removal_by text,
 removal_at timestamptz,
 CHECK(first_scope<>second_scope),
 UNIQUE(app_id,first_scope,second_scope)
);

-- Evaluate declared permissions under the role ceiling, before credential narrowing.
CREATE VIEW separation_scope AS
 SELECT b.app_id,b.agent_id,b.owner_id,s.scope
 FROM binding b JOIN agent a ON a.id=b.agent_id
 CROSS JOIN LATERAL unnest(string_to_array(b.scopes,' ')) s(scope)
 LEFT JOIN application_group g ON g.app_id=b.app_id AND g.id=b.group_id
 WHERE b.enabled AND a.enabled AND (b.valid_until IS NULL OR b.valid_until>statement_timestamp())
 AND (b.group_id IS NULL OR (g.enabled AND s.scope=ANY(string_to_array(g.scopes,' '))));

CREATE VIEW separation_conflict AS
 SELECT DISTINCT r.app_id,r.id AS rule_id,x.agent_id,x.scope
 FROM separation_rule r JOIN separation_scope x ON x.app_id=r.app_id
 AND x.scope IN (r.first_scope,r.second_scope)
 WHERE EXISTS (
   SELECT FROM separation_scope y WHERE y.app_id=x.app_id
   AND (y.agent_id=x.agent_id OR y.owner_id=x.owner_id)
   AND y.scope=CASE WHEN x.scope=r.first_scope THEN r.second_scope ELSE r.first_scope END
 );
