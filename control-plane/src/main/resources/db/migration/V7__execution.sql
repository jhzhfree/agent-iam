CREATE TABLE protection_scope (
 id uuid PRIMARY KEY,
 agent_id uuid NOT NULL,
 app_id uuid NOT NULL,
 scope text NOT NULL,
 execution_mode text NOT NULL CHECK(execution_mode IN ('autonomous','on_behalf_of')),
 route_hash text NOT NULL,
 registered_by text NOT NULL,
 verified_by text,
 evidence text,
 valid_until timestamptz,
 UNIQUE(agent_id,app_id,scope),
 FOREIGN KEY(agent_id,app_id) REFERENCES binding(agent_id,app_id),
 FOREIGN KEY(app_id,scope) REFERENCES gateway_access(app_id,scope)
);
CREATE TABLE task_delegation (
 id uuid PRIMARY KEY,
 protection_id uuid NOT NULL REFERENCES protection_scope(id) ON DELETE CASCADE,
 owner_id uuid NOT NULL REFERENCES directory_user(id),
 binding_epoch uuid NOT NULL,
 assignment_revision bigint NOT NULL,
 group_revision bigint,
 execution_id text NOT NULL,
 mandate text NOT NULL,
 valid_until timestamptz NOT NULL,
 revoked boolean NOT NULL DEFAULT false,
 UNIQUE(protection_id,execution_id)
);
