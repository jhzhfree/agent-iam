"""Loopback-only V0.1 authority. Operator provisioning is independent of task assignment."""

import hashlib
import hmac
import json
import os
import sqlite3
import time
from pathlib import Path
from uuid import UUID, uuid4

import httpx
import jwt
from fastapi import FastAPI, Header, HTTPException

app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
policy = Path(os.environ["EDWP_IAM_POLICY"])
issuer = "urn:agent-iam:edwp"


def capability(rule, data):
    route = rule.get("http_routes", {}).get(data["resource"])
    if route is None:
        if "http_route" in data or "query" in data:
            raise ValueError
        return "repository.read"
    if (
        not isinstance(route, dict)
        or set(route) - {"query"} != {"registry", "operation", "path"}
        or data.get("http_route") != route
    ):
        raise ValueError
    if "query" in route:
        schema = route["query"]
        if (
            not isinstance(schema, dict)
            or not schema
            or any(not isinstance(options, list) or not options for options in schema.values())
        ):
            raise ValueError
    return "http.read"


def digest(value):
    return hashlib.sha256(
        json.dumps(value, sort_keys=True, separators=(",", ":")).encode()
    ).hexdigest()


def approve(data, settings):
    tenant, principal = data["tenant_id"], data["principal"]
    rule = settings["tenants"][tenant][principal]
    if not rule["active"] or data["resource"] not in rule["resources"]:
        raise ValueError
    if data["execution_mode"] == "ON_BEHALF_OF":
        if (
            data["on_behalf_of"] not in rule["delegates"]
            or data["delegation_ref"] != data["task_id"]
        ):
            raise ValueError
    elif (
        data["execution_mode"] != "AUTONOMOUS" or "on_behalf_of" in data or "delegation_ref" in data
    ):
        raise ValueError
    if data["workload_binding_ref"] not in rule["workers"] or data["capability"] != capability(
        rule, data
    ):
        raise ValueError
    schema = rule.get("http_routes", {}).get(data["resource"], {}).get("query", {})
    query = data.get("query", {})
    if (
        not isinstance(query, dict)
        or query.keys() != schema.keys()
        or any(not isinstance(v, str) or v not in schema[k] for k, v in query.items())
    ):
        raise ValueError
    for key in (
        "run_id",
        "employee_id",
        "task_id",
        "run_principal_ref",
        "workload_binding_ref",
        "principal",
        "tenant_id",
    ):
        UUID(data[key])
    if data["expires"] <= int(time.time()) or data["lease_epoch"] < 1:
        raise ValueError


@app.post("/v1/{action}")
def decide(action: str, body: dict, authorization: str = Header(default="")):
    try:
        settings = json.loads(policy.read_text())
        if action not in (
            "portalstart",
            "portalexchange",
            "portalidentity",
            "portaldirectory",
            "portalcontrol",
            "portalrequests",
            "issue",
            "verify",
            "confirm",
            "qualify",
            "archivegrant",
            "archiveverify",
        ):
            raise ValueError
        secret = settings["verify" if action in ("verify", "archiveverify") else "issue"]
        if len(secret) < 32 or not hmac.compare_digest("Bearer " + secret, authorization):
            raise ValueError
        if action.startswith("portal"):
            return portal(action, body, settings["portal"])
        if action in ("archivegrant", "archiveverify"):
            return archive_grant(action, body, settings)
        data = body["context"]
        if action == "qualify":
            rule = settings["tenants"][data["tenant_id"]][data["principal"]]
            if (
                not rule["active"]
                or not rule["workers"]
                or data["resource"] not in rule["resources"]
            ):
                raise ValueError
            capability(rule, data)
            return {"qualified": True}
        approve(data, settings)
        audience = "urn:edwp:" + data["capability"]
        key = settings["signing"]
        if len(key) < 32 or len({key, settings["issue"], settings["verify"]}) != 3:
            raise ValueError
        expected = {
            "sub": data["run_principal_ref"],
            "jti": data["run_id"],
            "binding": digest(data),
        }
        if action == "issue":
            now = int(time.time())
            return {
                "token": jwt.encode(
                    dict(
                        expected,
                        iat=now,
                        exp=min(data["expires"], now + 120),
                        iss=issuer,
                        aud=audience,
                    ),
                    key,
                    algorithm="HS256",
                )
            }
        claims = jwt.decode(
            body["token"],
            key,
            algorithms=["HS256"],
            audience=audience,
            issuer=issuer,
            options={"require": ["exp", "iat", "sub", "jti"], "strict_aud": True},
        )
        if any(claims[k] != v for k, v in expected.items()):
            raise ValueError
        # A valid signature must not revive a paused employee or a superseded lease.
        current = httpx.post(
            "http://127.0.0.1:18701/internal/live",
            headers={"Authorization": "Bearer " + settings["attestor"]},
            json={"id": data["run_id"], "epoch": data["lease_epoch"]},
            timeout=2,
            trust_env=False,
        )
        if current.status_code != 200 or digest(current.json()) != expected["binding"]:
            raise ValueError
        return {"active": True}
    except (
        sqlite3.Error,
        httpx.HTTPError,
        jwt.InvalidTokenError,
        KeyError,
        ValueError,
        TypeError,
        AttributeError,
        OSError,
    ):
        raise HTTPException(403, "binding denied") from None


def archive_grant(action, body, settings):
    ctx = body["context"]
    rule = settings["tenants"][ctx["tenant_id"]][ctx["principal"]]
    permit = rule["archives"][ctx["resource"]]
    if (
        not rule["active"]
        or ctx["resource"] not in rule["resources"]
        or ctx["action"] not in ("sendarchive", "checkarchive", "probearchive")
        or permit["route"] != ctx["route"]
        or ctx["creator"] not in permit["operators"]
        or ctx["reviewer"] not in permit["reviewers"]
        or ctx["creator"] == ctx["reviewer"]
    ):
        raise ValueError
    for name in ("request", "run", "tenant_id", "principal", "creator", "reviewer"):
        UUID(ctx[name])
    # Historical submissions remain eligible for read-only receipt lookup.
    if ctx["action"] != "checkarchive":
        first = ctx["first_reviewer"]
        if (
            first not in permit["reviewers"]
            or len({UUID(first), UUID(ctx["reviewer"]), UUID(ctx["creator"])}) != 3
        ):
            raise ValueError
    key = settings["archive_signing"]
    if len(key) < 32 or key in (settings["signing"], settings["verify"], settings["issue"]):
        raise ValueError
    audience = "urn:edwp:" + ctx["action"]
    expected = {"sub": ctx["principal"], "jti": ctx["request"], "binding": digest(ctx)}
    if action == "archivegrant":
        now = int(time.time())
        return {
            "token": jwt.encode(
                dict(expected, iat=now, exp=now + 30, iss=issuer, aud=audience),
                key,
                algorithm="HS256",
            )
        }
    claims = jwt.decode(
        body["token"],
        key,
        algorithms=["HS256"],
        issuer=issuer,
        audience=audience,
        options={"require": ["iat", "exp"], "strict_aud": True},
    )
    if any(claims[k] != v for k, v in expected.items()):
        raise ValueError
    return {"active": True}


def portal(action, body, cfg):
    """Keycloak confidential client. Only Core can call these operations."""
    from urllib.parse import urlencode, urlsplit

    issuer_url = cfg["issuer"].rstrip("/")
    callback = cfg["callback"]
    for url in (issuer_url, callback):
        parts = urlsplit(url)
        if (
            not parts.hostname
            or parts.username is not None
            or parts.query
            or parts.fragment
            or not (
                parts.scheme == "https"
                or (parts.scheme == "http" and parts.hostname == "127.0.0.1")
            )
        ):
            raise ValueError
    if urlsplit(callback).path != "/sso/callback":
        raise ValueError
    client = cfg["client"]
    base = issuer_url + "/protocol/openid-connect/"
    if action == "portalstart":
        return {
            "location": base
            + "auth?"
            + urlencode(
                {
                    "client_id": client,
                    "response_type": "code",
                    "redirect_uri": callback,
                    "scope": "openid",
                    "state": body["state"],
                    "code_challenge": body["challenge"],
                    "code_challenge_method": "S256",
                }
            )
        }

    def post(path, data):
        response = httpx.post(
            base + path,
            data=data,
            auth=(client, cfg["secret"]),
            trust_env=False,
            follow_redirects=False,
            timeout=1.5,
        )
        response.raise_for_status()
        return response.json()

    if action == "portalexchange":
        token = post(
            "token",
            {
                "grant_type": "authorization_code",
                "code": body["code"],
                "redirect_uri": callback,
                "code_verifier": body["verifier"],
            },
        )["access_token"]
    else:
        token = body["token"]
    info = post("token/introspect", {"token": token, "token_type_hint": "access_token"})
    aud = info["aud"]
    if (
        info["active"] is not True
        or info["iss"] != issuer_url
        or info["azp"] != client
        or not (aud == client or isinstance(aud, list) and client in aud)
        or info["exp"] <= time.time()
        or info.get("nbf", 0) > time.time()
        or info["typ"] != "Bearer"
    ):
        raise ValueError
    user = cfg["subjects"][info["sub"]]
    now = time.time()
    if not user.get("valid_from", 0) <= now < user.get("valid_until", float("inf")):
        raise ValueError
    # Group assignments and direct grants are mutually exclusive.
    if "assignment" in user:
        if "group" in user or "role" in user:
            raise ValueError
        assignment = cfg["assignments"][user["tenant"]][user["assignment"]]
        if assignment["active"] is not True:
            raise ValueError
        user = user | {"group": assignment["group"], "role": assignment["role"]}
    if (
        user["role"] not in ("operator", "reviewer")
        or user["active"] is not True
        or not isinstance(info["groups"], list)
        or not user["group"]
        or user["group"] not in info["groups"]
    ):
        raise ValueError
    result = {
        "tenant": str(UUID(user["tenant"])),
        "id": str(UUID(user["id"])),
        "role": user["role"],
        "group": user["group"],
        "subject": info["sub"],
    }
    result["applications"] = portal_apps(cfg, result)
    if cfg.get("controls") is True:
        result = controls(action, body, cfg, result)
    elif action in ("portaldirectory", "portalcontrol", "portalrequests"):
        raise ValueError
    if action == "portalexchange":
        result["token"] = token
    return result


def portal_apps(cfg, identity, grant="grants"):
    """Return only fixed launch URLs granted to this tenant, exact group and role."""
    import re
    from urllib.parse import urlsplit

    apps = {}
    directory = cfg.get("applications", {}).get(identity["tenant"], {})
    for name in ("iam", "akb", "eac", "gateway"):
        entry = directory.get(name)
        if not entry or entry.get("active") is not True:
            continue
        roles = entry.get(grant, {}).get(identity["group"])
        if not isinstance(roles, list) or identity["role"] not in roles:
            continue
        url = entry["url"]
        if not isinstance(url, str) or not re.fullmatch(
            r"https://[A-Za-z0-9.-]+(?::[0-9]{1,5})?(?:/[a-zA-Z0-9._~/-]*)?", url
        ):
            raise ValueError
        parts = urlsplit(url)
        if not parts.hostname or parts.port == 0 or ".." in parts.path or "//" in parts.path:
            raise ValueError
        apps[name] = url
    return apps


def effective_controls(db, tenant, target):
    changes = db.execute(
        """select scope, suspended, max(seq) as version from access_changes
           where tenant=? and target=? group by scope""",
        (tenant, target),
    ).fetchall()
    return [r["scope"] for r in changes if r["suspended"]], max(
        (r["version"] for r in changes), default=0
    )


def directory(db, cfg, tenant):
    rows = []
    seen = set()
    now = int(time.time())
    requests = {}
    if cfg.get("requests") is True:
        for item in db.execute(
            """select applicant,app,binding,state,expires from portal_requests
            where tenant=? and state in ('PENDING','APPROVED') and expires>?""",
            (tenant, now),
        ):
            requests.setdefault(item["applicant"], {})[item["app"]] = item
    for subject, user in cfg["subjects"].items():
        if user["tenant"] != tenant:
            continue
        target = str(UUID(user["id"]))
        if target in seen:
            raise ValueError
        seen.add(target)
        group = cfg["assignments"][tenant][user["assignment"]] if "assignment" in user else user
        blocked, version = effective_controls(db, tenant, target)
        identity = {
            "tenant": tenant,
            "id": target,
            "subject": subject,
            "group": group["group"],
            "role": group["role"],
        }
        apps = portal_apps(cfg, identity)
        eligible = (
            eligible_apps(cfg, identity)
            if cfg.get("requests") is True and user.get("directory_admin") is not True
            else {}
        )
        enabled = user["active"] is True and group["active"] is True
        usable = (
            enabled
            and "account" not in blocked
            and user.get("valid_from", 0) <= now < user.get("valid_until", float("inf"))
        )
        permissions = {name: {"state": "BASE"} for name in apps}
        permissions.update({name: {"state": "ELIGIBLE"} for name in eligible})
        for name, item in requests.get(target, {}).items():
            if name in apps:
                continue
            matches = name in eligible and item["binding"] == request_binding(
                identity, version, name, eligible
            )
            permissions[name] = {
                "state": item["state"] if matches else "STALE",
                "expires": item["expires"],
            }
        for name in permissions:
            if not usable or name in blocked:
                permissions[name] = {"state": "BLOCKED"}
        rows.append(
            {
                "id": target,
                "group": group["group"],
                "role": group["role"],
                "admin": user.get("directory_admin") is True,
                "enabled": enabled,
                "assignment": user.get("assignment"),
                "eligible": list(eligible),
                "permissions": permissions,
                "from": user.get("valid_from"),
                "until": user.get("valid_until"),
                "apps": list(apps),
                "blocked": blocked,
                "version": version,
            }
        )
    return sorted(rows, key=lambda r: (r["group"], r["id"]))


def controls(action, body, cfg, identity):
    from contextlib import closing

    tenant = identity["tenant"]
    actor = identity["id"]
    admin = cfg["subjects"][identity["subject"]].get("directory_admin") is True
    path = policy.resolve().with_name("portal-controls.db")
    with closing(sqlite3.connect(path.as_uri() + "?mode=rw", uri=True, timeout=2)) as db:
        db.row_factory = sqlite3.Row
        db.execute("BEGIN IMMEDIATE" if action in ("portalcontrol", "portalrequests") else "BEGIN")
        blocked, epoch = effective_controls(db, tenant, actor)
        if "account" in blocked:
            raise ValueError
        if cfg.get("requests") is True:
            identity["requests"] = True
            for row in db.execute(
                "select * from portal_requests where tenant=? and applicant=? and state='APPROVED' and expires>?",
                (tenant, actor, int(time.time())),
            ):
                eligible = eligible_apps(cfg, identity)
                if row["app"] in eligible and row["binding"] == request_binding(
                    identity, epoch, row["app"], eligible
                ):
                    identity["applications"][row["app"]] = eligible[row["app"]]
        for scope in blocked:
            identity["applications"].pop(scope, None)
        identity.update(directory_admin=admin, access_epoch=epoch)
        if action == "portalrequests":
            if cfg.get("requests") is not True or body["expected"] != identity:
                raise ValueError
            result = access_requests(db, cfg, identity, body["change"])
            db.commit()
            return result
        if action not in ("portaldirectory", "portalcontrol"):
            return identity
        if not admin or body["expected"] != identity:
            raise ValueError
        rows = directory(db, cfg, tenant)
        if action == "portalcontrol":
            q = body["change"]
            target = next((r for r in rows if r["id"] == q["id"]), None)
            if not target or target["admin"] or target["id"] == actor:
                raise ValueError
            scope = q["scope"]
            reason = q["reason"]
            if (
                scope not in ["account", *target["apps"], *target["eligible"]]
                or type(q["suspended"]) is not bool
                or not isinstance(reason, str)
                or not 1 <= len(reason.strip()) <= 200
            ):
                raise ValueError
            if q["version"] != target["version"] or q["suspended"] == (scope in target["blocked"]):
                raise HTTPException(409, "stale directory")
            db.execute(
                """insert into access_changes(tenant,actor,target,scope,suspended,reason)
                        values (?,?,?,?,?,?)""",
                (tenant, actor, target["id"], scope, q["suspended"], reason.strip()),
            )
            if cfg.get("requests") is True:
                db.execute(
                    """update portal_requests set state='REVOKED',revoker=?,revoked=?,revocation=?
                       where tenant=? and applicant=? and state in ('PENDING','APPROVED')""",
                    (actor, int(time.time()), "账号访问策略已变更", tenant, target["id"]),
                )
            rows = directory(db, cfg, tenant)
        history = db.execute(
            """select actor,target,scope,suspended,reason,created,seq from access_changes
                     where tenant=? order by seq desc limit 30""",
            (tenant,),
        ).fetchall()
        db.commit()
        return {"accounts": rows, "history": [dict(r) for r in history]}


def eligible_apps(cfg, identity):
    base = portal_apps(cfg, identity)
    return {
        app: url
        for app, url in portal_apps(cfg, identity, "requestable").items()
        if app not in base
    }


def request_binding(identity, epoch, app, eligible):
    return digest(
        [identity[k] for k in ("tenant", "id", "subject", "group", "role")]
        + [epoch, app, eligible[app]]
    )


def access_requests(db, cfg, identity, q):
    tenant, actor = identity["tenant"], identity["id"]
    admin = identity["directory_admin"]
    now = int(time.time())
    db.execute(
        "update portal_requests set state='EXPIRED' where tenant=? and state in ('PENDING','APPROVED') and expires<=?",
        (tenant, now),
    )
    blocked, epoch = effective_controls(db, tenant, actor)
    eligible = eligible_apps(cfg, identity)
    if q:
        op = q["op"]
        reason = q["reason"]
        if not isinstance(reason, str) or not 1 <= len(reason.strip()) <= 200:
            raise ValueError
        reason = reason.strip()
        if op == "apply":
            app = q["app"]
            if (
                admin
                or app not in eligible
                or app in blocked
                or type(q["hours"]) is not int
                or q["hours"] not in (1, 4, 24)
            ):
                raise ValueError
            binding = request_binding(identity, epoch, app, eligible)
            try:
                db.execute(
                    """insert into portal_requests
                    (id,tenant,applicant,app,binding,hours,reason,created,state,expires)
                    values(?,?,?,?,?,?,?,?,'PENDING',?)""",
                    (
                        str(uuid4()),
                        tenant,
                        actor,
                        app,
                        binding,
                        q["hours"],
                        reason,
                        now,
                        now + 86400,
                    ),
                )
            except sqlite3.IntegrityError:
                raise HTTPException(409, "already requested") from None
        else:
            row = db.execute(
                "select * from portal_requests where tenant=? and id=?", (tenant, q["id"])
            ).fetchone()
            if not row or (not admin and actor != row["applicant"]):
                raise ValueError
            own = actor == row["applicant"]
            if op == "revoke" and (own or admin):
                if row["state"] != "APPROVED":
                    raise HTTPException(409, "not active")
                db.execute(
                    "update portal_requests set state='REVOKED',revoker=?,revocation=?,revoked=? where id=?",
                    (actor, reason, now, row["id"]),
                )
            else:
                if row["state"] != "PENDING":
                    raise HTTPException(409, "not pending")
                if op == "cancel" and own:
                    db.execute(
                        "update portal_requests set state='CANCELLED',decision=?,reviewed=? where id=?",
                        (reason, now, row["id"]),
                    )
                elif op in ("approve", "reject") and admin and not own:
                    if op == "approve":
                        validate_request(db, cfg, row, now)
                    db.execute(
                        """update portal_requests set state=?,reviewer=?,decision=?,reviewed=?,expires=? where id=?""",
                        (
                            "APPROVED" if op == "approve" else "REJECTED",
                            actor,
                            reason,
                            now,
                            now + row["hours"] * 3600,
                            row["id"],
                        ),
                    )
                else:
                    raise ValueError
    rows = db.execute(
        """select id,applicant,app,hours,reason,created,state,reviewer,decision,reviewed,expires,revoked,revoker,revocation
        from portal_requests where tenant=? and (? or applicant=?)
        order by state='PENDING' desc,state='APPROVED' desc,created desc,id""",
        (tenant, admin, actor),
    ).fetchall()
    active = [r for r in rows if r["state"] in ("PENDING", "APPROVED")]
    history = [r for r in rows if r["state"] not in ("PENDING", "APPROVED")]
    unavailable = set(blocked) | {r["app"] for r in active}
    return {
        "available": [] if admin else sorted(set(eligible) - unavailable),
        "rows": [dict(r) for r in active + history[:30]],
    }


def validate_request(db, cfg, row, now):
    tenant, target, app = row["tenant"], row["applicant"], row["app"]
    matches = [
        (sub, user)
        for sub, user in cfg["subjects"].items()
        if user["tenant"] == tenant and str(UUID(user["id"])) == target
    ]
    if len(matches) != 1:
        raise ValueError
    sub, user = matches[0]
    group = cfg["assignments"][tenant][user["assignment"]] if "assignment" in user else user
    if (
        user["active"] is not True
        or group["active"] is not True
        or user.get("directory_admin")
        or not user.get("valid_from", 0) <= now < user.get("valid_until", float("inf"))
    ):
        raise ValueError
    identity = {
        "tenant": tenant,
        "id": target,
        "subject": sub,
        "role": group["role"],
        "group": group["group"],
    }
    eligible = eligible_apps(cfg, identity)
    blocked, epoch = effective_controls(db, tenant, target)
    if (
        "account" in blocked
        or app in blocked
        or app not in eligible
        or row["binding"] != request_binding(identity, epoch, app, eligible)
    ):
        raise HTTPException(409, "policy changed")
