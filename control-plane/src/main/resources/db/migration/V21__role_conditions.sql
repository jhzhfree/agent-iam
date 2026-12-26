ALTER TABLE application_group
 ADD COLUMN required_department text,
 ADD COLUMN position_group_id uuid REFERENCES directory_group(id);
CREATE INDEX role_position ON application_group(position_group_id) WHERE position_group_id IS NOT NULL;

-- Keep the management check and online authorization on the same predicate.
CREATE VIEW role_eligibility AS
 SELECT b.app_id,b.agent_id,b.group_id,
 CASE WHEN g.required_department IS NULL AND g.position_group_id IS NULL THEN 'UNRESTRICTED'
      WHEN u.id IS NULL THEN 'UNLINKED'
      WHEN NOT u.active THEN 'INACTIVE'
      WHEN g.required_department IS NOT NULL AND g.required_department<>u.department THEN 'DEPARTMENT'
      WHEN g.position_group_id IS NOT NULL AND NOT EXISTS (
        SELECT FROM directory_member m WHERE m.user_id=u.id AND m.group_id=g.position_group_id
          AND m.user_revision=u.revision) THEN 'POSITION'
      ELSE 'MATCH' END AS eligibility
 FROM binding b JOIN application_group g ON g.app_id=b.app_id AND g.id=b.group_id
 LEFT JOIN directory_user u ON u.id=b.owner_id;
