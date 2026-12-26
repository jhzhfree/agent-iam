CREATE TABLE connector_history (
 app_id uuid NOT NULL, agent_id uuid NOT NULL, scope text NOT NULL,
 revision bigint NOT NULL, actor text, event text NOT NULL, source_revision bigint,
 endpoint text NOT NULL, target text NOT NULL, resource text NOT NULL, auth text NOT NULL,
 archived boolean NOT NULL, updated_at timestamptz NOT NULL,
 PRIMARY KEY(app_id,agent_id,scope,revision),
 FOREIGN KEY(app_id,agent_id,scope) REFERENCES connector_profile
);
INSERT INTO connector_history(app_id,agent_id,scope,revision,event,endpoint,target,resource,auth,archived,updated_at)
 SELECT app_id,agent_id,scope,revision,'BASELINE',endpoint,target,resource,auth,archived,updated_at
 FROM connector_profile;
