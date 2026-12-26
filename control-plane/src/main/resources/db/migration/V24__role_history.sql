ALTER TABLE role_review RENAME TO role_review_record;
ALTER TABLE role_review_record
 DROP CONSTRAINT role_review_pkey,
 DROP CONSTRAINT role_review_id_key,
 ADD PRIMARY KEY (id),
 ADD COLUMN prior_department text,
 ADD COLUMN prior_position uuid,
 ADD COLUMN baseline_known boolean NOT NULL DEFAULT false,
 ADD COLUMN outcome text CHECK (outcome IN ('APPROVED','REJECTED','WITHDRAWN','EXPIRED')),
 ADD COLUMN decided_by text,
 ADD COLUMN decided_at timestamptz,
 ADD COLUMN preview_stamp text;
CREATE UNIQUE INDEX role_pending_group ON role_review_record(app_id,group_id) WHERE outcome IS NULL;
CREATE INDEX role_history_group ON role_review_record(app_id,group_id,created_at DESC);
CREATE VIEW role_review AS
 SELECT r.*,created_at + interval '72 hours' AS expires_at
 FROM role_review_record r
 WHERE outcome IS NULL AND created_at + interval '72 hours' > statement_timestamp();
