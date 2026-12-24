CREATE TABLE directory_source (
 source text PRIMARY KEY,
 enabled boolean NOT NULL DEFAULT true,
 revision bigint NOT NULL DEFAULT 1
);
CREATE TABLE directory_run (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 source text NOT NULL REFERENCES directory_source,
 actor text NOT NULL,
 applying boolean NOT NULL,
 started_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 finished_at timestamptz,
 status text NOT NULL DEFAULT 'RUNNING',
 stage text NOT NULL DEFAULT 'USERS',
 changes integer, conflicts integer, writes integer
);
CREATE INDEX directory_run_history ON directory_run(source,started_at DESC);
CREATE VIEW directory_run_status AS
 SELECT id,source,applying,started_at,finished_at,stage,changes,conflicts,writes,
 CASE WHEN status='RUNNING' AND started_at<now()-interval '15 minutes' THEN 'STALE'
 ELSE status END AS status FROM directory_run;
