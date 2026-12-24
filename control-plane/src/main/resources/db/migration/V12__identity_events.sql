CREATE TABLE directory_disable (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 owner_id uuid NOT NULL REFERENCES directory_user(id),
 client text NOT NULL,
 attempts integer NOT NULL DEFAULT 0,
 created_at timestamptz NOT NULL DEFAULT now(),
 last_attempt timestamptz,
 UNIQUE(owner_id,client)
);

-- Extract the affected person only from known event formats, never by substring.
CREATE VIEW identity_event AS
 SELECT id,event_type,actor,created_at,
 CASE
 WHEN event_type IN ('DIRECTORY_CREATED','DIRECTORY_LINKED','DIRECTORY_OFFBOARDED',
 'DIRECTORY_TRANSFERRED','DIRECTORY_REACTIVATED','DIRECTORY_SYNC_FAILED','DIRECTORY_SYNC_COMPLETED',
 'WORKFORCE_LINKED','WORKFORCE_UNLINKED') THEN split_part(target,':',1)
 WHEN event_type IN ('WORKFORCE_ACCESS_GRANTED','WORKFORCE_ACCESS_DENIED','TASK_CONSENTED','TASK_WITHDRAWN') THEN actor
 WHEN event_type IN ('WORKFORCE_RETAINED','WORKFORCE_REMOVED') THEN split_part(target,':',2)
 WHEN event_type='TASK_REQUESTED' THEN split_part(target,':',3)
 WHEN event_type='TASK_REVOKED' THEN nullif(split_part(target,':',2),'')
 END AS owner_id,
 CASE WHEN event_type IN ('TASK_REQUESTED','TASK_REVOKED') THEN split_part(target,':',1)
 ELSE target END AS detail
 FROM audit_event;
CREATE INDEX identity_event_type ON audit_event(event_type,id DESC);
