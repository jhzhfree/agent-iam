ALTER TABLE workforce_app
 ADD required_acr text NOT NULL DEFAULT '',
 ADD max_age_seconds integer NOT NULL DEFAULT 0 CHECK(max_age_seconds BETWEEN 0 AND 86400),
 ADD review_days integer NOT NULL DEFAULT 0 CHECK(review_days BETWEEN 0 AND 90),
 ADD changed_by text;
ALTER TABLE workforce_identity ADD binding_id uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE;
CREATE TABLE workforce_review (
 client_id text REFERENCES workforce_app(client_id),
 binding_id uuid REFERENCES workforce_identity(binding_id) ON DELETE CASCADE,
 app_revision bigint NOT NULL,
 user_revision bigint NOT NULL,
 review_revision bigint NOT NULL,
 approved boolean NOT NULL,
 reviewed_by text NOT NULL,
 valid_until timestamptz NOT NULL,
 PRIMARY KEY(client_id,binding_id)
);
