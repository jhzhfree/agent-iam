CREATE TABLE role_review (
 app_id uuid NOT NULL,
 group_id uuid NOT NULL,
 PRIMARY KEY (app_id,group_id),
 FOREIGN KEY (app_id,group_id) REFERENCES application_group(app_id,id) ON DELETE CASCADE,
 id uuid NOT NULL UNIQUE,
 revision bigint NOT NULL,
 department text,
 position_id uuid,
 position_revision bigint,
 requester text NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now()
);
