CREATE TABLE directory_user (
 id uuid PRIMARY KEY,
 external_id text NOT NULL UNIQUE,
 user_name text NOT NULL,
 department text NOT NULL DEFAULT '',
 active boolean NOT NULL,
 revision bigint NOT NULL DEFAULT 1 CHECK (revision > 0)
);
CREATE UNIQUE INDEX directory_login ON directory_user(lower(user_name));
ALTER TABLE binding ADD COLUMN owner_id uuid REFERENCES directory_user(id);
CREATE INDEX binding_owner ON binding(owner_id) WHERE owner_id IS NOT NULL;
