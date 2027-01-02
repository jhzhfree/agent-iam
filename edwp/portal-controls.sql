-- Provision once, next to iam.json. No credentials or bearer tokens in this ledger.
CREATE TABLE IF NOT EXISTS access_changes (
 seq INTEGER PRIMARY KEY AUTOINCREMENT,
 tenant TEXT NOT NULL, actor TEXT NOT NULL, target TEXT NOT NULL,
 scope TEXT NOT NULL, suspended INTEGER NOT NULL CHECK(suspended IN (0,1)),
 reason TEXT NOT NULL, created TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS latest_access_change ON access_changes(tenant,target,scope,seq);

CREATE TABLE IF NOT EXISTS portal_requests (
 id TEXT PRIMARY KEY, tenant TEXT NOT NULL, applicant TEXT NOT NULL, app TEXT NOT NULL,
 binding TEXT NOT NULL, hours INTEGER NOT NULL CHECK(hours IN (1,4,24)),
 reason TEXT NOT NULL, created INTEGER NOT NULL,
 state TEXT NOT NULL CHECK(state IN ('PENDING','APPROVED','REJECTED','CANCELLED','REVOKED','EXPIRED')),
 reviewer TEXT CHECK(reviewer <> applicant), decision TEXT, reviewed INTEGER,
 expires INTEGER NOT NULL, revoked INTEGER, revoker TEXT, revocation TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS one_active_request ON portal_requests(tenant, applicant, app)
 WHERE state IN ('PENDING','APPROVED');
CREATE INDEX IF NOT EXISTS portal_queue ON portal_requests(tenant,state,expires);
