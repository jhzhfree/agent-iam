CREATE TABLE workforce_app (
    client_id text PRIMARY KEY,
    name text NOT NULL,
    login_url text NOT NULL,
    directory_group_id uuid NOT NULL REFERENCES directory_group(id),
    enabled boolean NOT NULL DEFAULT true,
    revision bigint NOT NULL DEFAULT 1
);
CREATE INDEX workforce_app_directory ON workforce_app(directory_group_id);
