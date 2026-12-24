CREATE TABLE route_review (
 app_id uuid NOT NULL,
 agent_id uuid NOT NULL,
 scope text NOT NULL,
 assignee text NOT NULL,
 ticket text NOT NULL,
 closed boolean NOT NULL DEFAULT false,
 revision bigint NOT NULL DEFAULT 1,
 updated_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY (app_id,agent_id,scope),
 FOREIGN KEY (app_id,agent_id,scope) REFERENCES required_route
);
