CREATE TABLE organization_state (singleton boolean PRIMARY KEY CHECK(singleton), revision bigint NOT NULL);
INSERT INTO organization_state VALUES(true,1);
CREATE TABLE organization_path (
    ancestor uuid REFERENCES directory_group(id),
    descendant uuid REFERENCES directory_group(id),
    depth integer NOT NULL CHECK(depth BETWEEN 0 AND 7),
    CHECK ((depth=0)=(ancestor=descendant)),
    PRIMARY KEY(ancestor,descendant),
    UNIQUE(descendant,depth)
);
INSERT INTO organization_path SELECT id,id,0 FROM directory_group;
CREATE INDEX member_person ON directory_member(user_id,group_id);
CREATE TABLE organization_move (
    id uuid PRIMARY KEY,
    child uuid NOT NULL REFERENCES directory_group(id),
    parent uuid REFERENCES directory_group(id),
    revision bigint NOT NULL,
    proposer text NOT NULL,
    reviewer text,
    decision text CHECK(decision IN ('APPROVED','REJECTED')),
    expires_at timestamptz NOT NULL DEFAULT now()+interval '30 minutes'
);
