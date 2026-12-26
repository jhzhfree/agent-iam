-- One predicate for online authorization and the read-only review comparison.
CREATE FUNCTION role_check(dept text, job uuid, employee uuid, active boolean, department text, rev bigint)
RETURNS text LANGUAGE SQL STABLE AS '
 SELECT CASE WHEN dept IS NULL AND job IS NULL THEN ''UNRESTRICTED''
      WHEN employee IS NULL THEN ''UNLINKED''
      WHEN NOT active THEN ''INACTIVE''
      WHEN dept IS NOT NULL AND dept<>department THEN ''DEPARTMENT''
      WHEN job IS NOT NULL AND NOT EXISTS (
        SELECT FROM directory_member m WHERE m.user_id=employee AND m.group_id=job
          AND m.user_revision=rev) THEN ''POSITION''
      ELSE ''MATCH'' END';

CREATE OR REPLACE VIEW role_eligibility AS
 SELECT b.app_id,b.agent_id,b.group_id,
        role_check(g.required_department,g.position_group_id,u.id,u.active,u.department,u.revision) AS eligibility
 FROM binding b JOIN application_group g ON g.app_id=b.app_id AND g.id=b.group_id
 LEFT JOIN directory_user u ON u.id=b.owner_id;
