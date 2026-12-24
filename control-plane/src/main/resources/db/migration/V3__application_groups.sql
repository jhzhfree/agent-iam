-- Existing bindings remain direct until explicitly assigned.
CREATE TABLE application_group (
    app_id uuid NOT NULL REFERENCES application(id),
    id uuid NOT NULL,
    name text NOT NULL,
    scopes text NOT NULL,
    enabled boolean NOT NULL DEFAULT true,
    revision bigint NOT NULL DEFAULT 1 CHECK (revision > 0),
    PRIMARY KEY (app_id,id),
    UNIQUE (app_id,name)
);
ALTER TABLE binding ADD COLUMN group_id uuid,
    ADD COLUMN assignment_revision bigint NOT NULL DEFAULT 0 CHECK (assignment_revision >= 0),
    ADD FOREIGN KEY (app_id,group_id) REFERENCES application_group(app_id,id);
CREATE INDEX binding_group_members ON binding(app_id,group_id) WHERE group_id IS NOT NULL;
