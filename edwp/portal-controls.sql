-- Provision once, next to iam.json. No credentials or bearer tokens in this ledger.
CREATE TABLE IF NOT EXISTS access_changes (
 seq INTEGER PRIMARY KEY AUTOINCREMENT,
 tenant TEXT NOT NULL, actor TEXT NOT NULL, target TEXT NOT NULL,
 scope TEXT NOT NULL, suspended INTEGER NOT NULL CHECK(suspended IN (0,1)),
 reason TEXT NOT NULL, created TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS latest_access_change ON access_changes(tenant,target,scope,seq);
