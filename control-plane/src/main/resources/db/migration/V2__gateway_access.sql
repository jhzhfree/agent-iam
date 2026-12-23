-- A binding may expire independently of its credentials.
ALTER TABLE binding ADD COLUMN valid_until timestamptz;
CREATE TABLE gateway_access (
  app_id uuid NOT NULL REFERENCES application(id),
  scope text NOT NULL,
  require_dpop boolean NOT NULL DEFAULT true,
  enabled boolean NOT NULL DEFAULT true,
  revision bigint NOT NULL DEFAULT 1,
  PRIMARY KEY (app_id,scope)
);
