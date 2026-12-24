ALTER TABLE directory_disable ADD next_attempt timestamptz;
UPDATE directory_disable SET next_attempt=now()+interval '1 minute' WHERE attempts<5;
ALTER TABLE directory_disable ALTER COLUMN next_attempt SET DEFAULT (now()+interval '1 minute');
CREATE INDEX directory_disable_due ON directory_disable(next_attempt,id) WHERE next_attempt IS NOT NULL;
CREATE OR REPLACE VIEW identity_event AS
 SELECT id,event_type,actor,created_at,
 CASE
 WHEN event_type IN ('DIRECTORY_CREATED','DIRECTORY_LINKED','DIRECTORY_OFFBOARDED',
 'DIRECTORY_TRANSFERRED','DIRECTORY_REACTIVATED','DIRECTORY_SYNC_ALERT','DIRECTORY_SYNC_FAILED','DIRECTORY_SYNC_COMPLETED',
 'WORKFORCE_LINKED','WORKFORCE_UNLINKED') THEN split_part(target,':',1)
 WHEN event_type IN ('WORKFORCE_ACCESS_GRANTED','WORKFORCE_ACCESS_DENIED','TASK_CONSENTED','TASK_WITHDRAWN') THEN actor
 WHEN event_type IN ('WORKFORCE_RETAINED','WORKFORCE_REMOVED') THEN split_part(target,':',2)
 WHEN event_type='TASK_REQUESTED' THEN split_part(target,':',3)
 WHEN event_type='TASK_REVOKED' THEN nullif(split_part(target,':',2),'')
 END AS owner_id,
 CASE WHEN event_type IN ('TASK_REQUESTED','TASK_REVOKED') THEN split_part(target,':',1)
 ELSE target END AS detail
 FROM audit_event;
