ALTER TABLE protection_scope ADD workforce_client_id text REFERENCES workforce_app(client_id),
 ADD CHECK (workforce_client_id IS NULL OR execution_mode='on_behalf_of');
ALTER TABLE task_delegation ADD workforce_revision bigint, ADD review_revision bigint;

CREATE VIEW workforce_entitlement AS
 SELECT a.client_id,u.id owner_id,a.revision,
        CASE WHEN a.review_days=0 THEN 0 ELSE r.review_revision END review_revision,
        CASE WHEN a.review_days>0 THEN r.valid_until END valid_until
 FROM workforce_app a CROSS JOIN directory_user u
 JOIN workforce_identity w ON w.owner_id=u.id
 LEFT JOIN workforce_review r ON r.binding_id=w.binding_id AND r.client_id=a.client_id
 WHERE a.enabled AND u.active AND EXISTS (
   SELECT 1 FROM organization_path p JOIN directory_member m ON m.group_id=p.descendant
   WHERE p.ancestor=a.directory_group_id AND m.user_id=u.id AND m.user_revision=u.revision)
 AND (a.review_days=0 OR (r.approved AND r.valid_until>statement_timestamp()
   AND r.app_revision=a.revision AND r.user_revision=u.revision));

CREATE VIEW eligible_delegation AS
 SELECT d.* FROM task_delegation d JOIN protection_scope s ON s.id=d.protection_id
 WHERE NOT d.revoked AND d.valid_until>statement_timestamp() AND
 (s.workforce_client_id IS NULL OR EXISTS (
    SELECT 1 FROM workforce_entitlement e WHERE e.client_id=s.workforce_client_id
    AND e.owner_id=d.owner_id AND e.revision=d.workforce_revision AND e.review_revision=d.review_revision));
