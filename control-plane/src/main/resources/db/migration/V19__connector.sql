CREATE TABLE connector_profile (
 app_id uuid NOT NULL,
 agent_id uuid NOT NULL,
 scope text NOT NULL,
 endpoint text NOT NULL,
 target text NOT NULL,
 resource text NOT NULL,
 auth text NOT NULL CHECK(auth IN ('bearer','api_key','oauth2')),
 revision bigint NOT NULL DEFAULT 1,
 archived boolean NOT NULL DEFAULT false,
 updated_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(app_id,agent_id,scope),
 FOREIGN KEY(agent_id,app_id) REFERENCES binding(agent_id,app_id)
);
