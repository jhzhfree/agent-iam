CREATE TABLE directory_group (
    id uuid PRIMARY KEY,
    external_id text UNIQUE NOT NULL,
    display_name text NOT NULL,
    revision bigint NOT NULL DEFAULT 1 CHECK (revision > 0)
);
CREATE TABLE directory_member (
    group_id uuid REFERENCES directory_group(id),
    user_id uuid REFERENCES directory_user(id),
    user_revision bigint NOT NULL,
    PRIMARY KEY(group_id,user_id)
);
ALTER TABLE application_group ADD COLUMN directory_group_id uuid REFERENCES directory_group(id);
CREATE INDEX directory_assignments ON application_group(directory_group_id) WHERE directory_group_id IS NOT NULL;
