CREATE TABLE workforce_identity (
    owner_id uuid PRIMARY KEY REFERENCES directory_user(id),
    issuer text NOT NULL,
    subject text NOT NULL,
    linked_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(issuer,subject)
);
-- Existing grants have no employee consent and are deliberately ineligible.
ALTER TABLE task_delegation ADD COLUMN consented_at timestamptz;
UPDATE task_delegation SET revoked=true;
CREATE INDEX task_owner ON task_delegation(owner_id,valid_until) WHERE NOT revoked;
