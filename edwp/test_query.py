"""Regression checks for plan-scoped HTTP query grants."""

import importlib.util
import json
import os
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch
from uuid import uuid4

from fastapi import HTTPException


def uid():
    return str(uuid4())


class QueryGrantTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        policy = Path(folder.name) / "iam.json"
        route = {
            "registry": uid(),
            "operation": "listTickets",
            "path": "/tickets",
            "query": {"status": ["open", "closed"]},
        }
        ctx = {
            k: uid()
            for k in (
                "run_id",
                "employee_id",
                "task_id",
                "run_principal_ref",
                "workload_binding_ref",
                "principal",
                "tenant_id",
            )
        }
        ctx.update(
            resource="TICKETS",
            http_route=route,
            execution_mode="AUTONOMOUS",
            capability="http.read",
            query={"status": "open"},
            expires=int(time.time()) + 120,
            lease_epoch=1,
        )
        self.ctx = ctx
        rule = {
            "active": True,
            "resources": ["TICKETS"],
            "workers": [ctx["workload_binding_ref"]],
            "http_routes": {"TICKETS": route},
        }
        self.keys = {name: uid() for name in ("issue", "verify", "signing", "attestor")}
        policy.write_text(
            json.dumps({**self.keys, "tenants": {ctx["tenant_id"]: {ctx["principal"]: rule}}})
        )
        spec = importlib.util.spec_from_file_location(
            "test_authority", Path(__file__).with_name("authority.py")
        )
        self.auth = importlib.util.module_from_spec(spec)
        with patch.dict(os.environ, EDWP_IAM_POLICY=str(policy)):
            spec.loader.exec_module(self.auth)

    def request(self, action, ctx, token=None):
        key = self.keys["verify" if action == "verify" else "issue"]
        return self.auth.decide(action, {"context": ctx, "token": token}, "Bearer " + key)

    def test_portal_introspection(self):
        subject = uid()
        cfg = {
            "issuer": "https://iam.example/realms/lab",
            "client": "edwp",
            "secret": uid(),
            "callback": "https://portal.example/sso/callback",
            "subjects": {
                subject: {
                    "role": "operator",
                    "id": uid(),
                    "tenant": uid(),
                    "active": True,
                    "group": "/finance",
                }
            },
        }
        claims = {
            "iss": cfg["issuer"],
            "sub": subject,
            "aud": ["edwp"],
            "azp": "edwp",
            "active": True,
            "exp": time.time() + 60,
            "groups": ["/finance"],
            "typ": "Bearer",
        }
        with patch.object(self.auth.httpx, "post") as post:

            def resolve(**changes):
                post.return_value.json.return_value = claims | changes
                return self.auth.portal("portalidentity", {"token": uid()}, cfg)

            self.assertEqual(resolve()["id"], cfg["subjects"][subject]["id"])
            for change in (
                {"active": False},
                {"iss": "wrong"},
                {"aud": "other"},
                {"sub": uid()},
                {"groups": []},
                {"exp": 0},
                {"azp": "other"},
                {"typ": "Refresh"},
            ):
                with self.assertRaises((KeyError, ValueError)):
                    resolve(**change)
            user = cfg["subjects"][subject]
            for change in (
                {"valid_until": 0},
                {"valid_from": time.time() + 600},
                {"active": False},
            ):
                cfg["subjects"][subject] = user | change
                with self.assertRaises(ValueError):
                    resolve()
            cfg["subjects"][subject] = user
            cfg["subjects"][subject]["role"] = "worker"
            with self.assertRaises(ValueError):
                resolve()

    def test_directory_controls(self):
        import sqlite3

        tenant = uid()
        admin = {
            "id": uid(),
            "tenant": tenant,
            "active": True,
            "group": "/ops",
            "role": "operator",
            "directory_admin": True,
        }
        user = admin | {"directory_admin": False, "id": uid()}
        foreign = user | {"tenant": uid(), "id": uid()}
        cfg = {
            "subjects": {"a": admin, "u": user, "f": foreign},
            "applications": {
                tenant: {
                    "akb": {
                        "active": True,
                        "url": "https://kb.example.org",
                        "grants": {"/ops": ["operator"]},
                    }
                }
            },
        }

        def identity(subject):
            account = cfg["subjects"][subject]
            return {
                "tenant": tenant,
                "id": account["id"],
                "subject": subject,
                "applications": self.auth.portal_apps(cfg, account),
            }

        def current(subject):
            return self.auth.controls("portalidentity", {}, cfg, identity(subject))

        with self.assertRaises(sqlite3.Error):
            current("a")
        with sqlite3.connect(self.auth.policy.with_name("portal-controls.db")) as db:
            db.executescript(Path(__file__).with_name("portal-controls.sql").read_text())

        def change(**fields):
            body = {
                "expected": current("a"),
                "change": {
                    "id": user["id"],
                    "scope": "akb",
                    "reason": "leave",
                    "version": 0,
                    "suspended": True,
                }
                | fields,
            }
            return self.auth.controls("portalcontrol", body, cfg, identity("a"))

        for fields in (
            {"id": foreign["id"]},
            {"id": admin["id"]},
            {"scope": "gateway"},
            {"reason": " "},
        ):
            with self.assertRaises(ValueError):
                change(**fields)
        before = current("u")
        result = change()
        self.assertEqual(len(result["accounts"]), 2)
        self.assertEqual(len(result["history"]), 1)
        self.assertEqual(current("u")["applications"], {})
        with self.assertRaises(HTTPException) as stale:
            change(suspended=False)
        self.assertEqual(stale.exception.status_code, 409)
        change(suspended=False, version=1)
        self.assertEqual(before["applications"], current("u")["applications"])
        self.assertNotEqual(before["access_epoch"], current("u")["access_epoch"])

    def test_temporary_access_requests(self):
        import sqlite3

        tenant = uid()
        user = {
            "tenant": tenant,
            "id": uid(),
            "role": "reviewer",
            "group": "/audit",
            "active": True,
        }
        entry = {
            "active": True,
            "url": "https://kb.example.org",
            "requestable": {"/audit": ["reviewer"]},
        }
        cfg = {
            "subjects": {"user": user, "admin": user | {"id": uid(), "directory_admin": True}},
            "applications": {tenant: {"akb": entry}},
            "requests": True,
        }
        with sqlite3.connect(self.auth.policy.with_name("portal-controls.db")) as db:
            db.executescript(Path(__file__).with_name("portal-controls.sql").read_text())

        def identity(name):
            return {"subject": name, "applications": {}, **cfg["subjects"][name]}

        def current(name):
            return self.auth.controls("portalidentity", {}, cfg, identity(name))

        def request(name, **change):
            return self.auth.controls(
                "portalrequests", {"expected": current(name), "change": change}, cfg, identity(name)
            )

        def permission():
            result = self.auth.controls(
                "portaldirectory", {"expected": current("admin")}, cfg, identity("admin")
            )
            self.assertEqual(len(result["accounts"]), 2)
            self.assertNotIn("example.org", json.dumps(result))
            return next(r for r in result["accounts"] if r["id"] == user["id"])["permissions"][
                "akb"
            ]["state"]

        self.assertEqual(permission(), "ELIGIBLE")
        apply = {"op": "apply", "reason": "lookup", "hours": 1, "app": "akb"}
        with self.assertRaises(ValueError):
            request("admin", **apply)
        with self.assertRaises(ValueError):
            request("user", **(apply | {"app": "iam"}))
        row = request("user", **apply)["rows"][0]
        self.assertEqual(permission(), "PENDING")
        decision = {"op": "approve", "id": row["id"], "reason": "reviewed"}
        with self.assertRaises(HTTPException):
            request("user", **apply)
        with self.assertRaises(ValueError):
            request("user", **decision)
        with self.assertRaises(ValueError):
            self.auth.controls(
                "portalrequests",
                {"expected": current("admin") | {"tenant": uid()}, "change": decision},
                cfg,
                identity("admin"),
            )
        cfg["subjects"]["foreign"] = cfg["subjects"]["admin"] | {"tenant": uid(), "id": uid()}
        self.assertEqual(request("foreign")["rows"], [])
        with self.assertRaises(ValueError):
            request("foreign", **decision)
        entry["url"] = "https://other.example.org"
        self.assertEqual(permission(), "STALE")
        with self.assertRaises(HTTPException):
            request("admin", **decision)
        entry["url"] = "https://kb.example.org"
        approved = request("admin", **decision)["rows"][0]
        self.assertEqual(permission(), "APPROVED")
        self.assertEqual(current("user")["applications"], {"akb": entry["url"]})
        with patch.object(self.auth.time, "time", return_value=approved["expires"]):
            self.assertEqual(permission(), "ELIGIBLE")
            self.assertEqual(current("user")["applications"], {})
            self.assertEqual(request("user")["rows"][0]["state"], "EXPIRED")
        row = request("user", **apply)["rows"][0]
        self.assertEqual(
            request("user", op="cancel", reason="withdraw", id=row["id"])["available"], ["akb"]
        )
        row = request("user", **apply)["rows"][0]
        request("admin", op="reject", reason="return", id=row["id"])
        row = request("user", **apply)["rows"][0]
        request("admin", op="approve", reason="reviewed", id=row["id"])
        self.auth.controls(
            "portalcontrol",
            {
                "expected": current("admin"),
                "change": {
                    "id": user["id"],
                    "scope": "account",
                    "reason": "suspend",
                    "suspended": True,
                    "version": 0,
                },
            },
            cfg,
            identity("admin"),
        )
        self.assertEqual(permission(), "BLOCKED")
        records = request("admin")["rows"]
        self.assertEqual(next(r for r in records if r["id"] == row["id"])["state"], "REVOKED")
        self.auth.controls(
            "portalcontrol",
            {
                "expected": current("admin"),
                "change": {
                    "id": user["id"],
                    "scope": "account",
                    "reason": "resume",
                    "suspended": False,
                    "version": 1,
                },
            },
            cfg,
            identity("admin"),
        )
        self.assertEqual(request("user")["available"], ["akb"])

        for version, suspended in ((2, True), (3, False)):
            self.auth.controls(
                "portalcontrol",
                {
                    "expected": current("admin"),
                    "change": {
                        "id": user["id"],
                        "scope": "akb",
                        "suspended": suspended,
                        "reason": "check",
                        "version": version,
                    },
                },
                cfg,
                identity("admin"),
            )
            if suspended:
                self.assertEqual(permission(), "BLOCKED")
                self.assertEqual(request("user")["available"], [])
                with self.assertRaises(ValueError):
                    request("user", **apply)
            else:
                self.assertEqual(permission(), "ELIGIBLE")

    def test_application_boundaries(self):
        tenant = uid()
        user = {"group": "/ops", "role": "operator", "tenant": tenant}
        entry = {
            "url": "https://kb.example.org/work",
            "active": True,
            "grants": {"/ops": ["operator"]},
        }
        cfg = {"applications": {tenant: {"akb": entry}}}
        self.assertEqual(self.auth.portal_apps(cfg, user), {"akb": entry["url"]})
        for change in ({"tenant": uid()}, {"group": "/ops/dev"}, {"role": "reviewer"}):
            self.assertEqual(self.auth.portal_apps(cfg, user | change), {})
        entry["active"] = False
        self.assertEqual(self.auth.portal_apps(cfg, user), {})
        entry["active"] = True
        for url in (
            "http://kb.example.org",
            "https://a@b.org",
            "https://kb.org/?token=x",
            "https://kb.org/../admin",
            "javascript:alert(1)",
        ):
            entry["url"] = url
            with self.assertRaises(ValueError):
                self.auth.portal_apps(cfg, user)

    def test_archive_scope_and_revocation(self):
        settings = json.loads(self.auth.policy.read_text())
        settings["archive_signing"] = uid()
        tenant = self.ctx["tenant_id"]
        principal = self.ctx["principal"]
        rule = settings["tenants"][tenant][principal]
        route = {
            "registry": uid(),
            "origin": "https://example.invalid",
            "submit": "/archive",
            "lookup": "/lookup",
        }
        ctx = {
            "tenant_id": tenant,
            "principal": principal,
            "resource": "TICKETS",
            "action": "sendarchive",
            "request": uid(),
            "run": uid(),
            "digest": "a" * 64,
            "creator": uid(),
            "reviewer": uid(),
            "first_reviewer": uid(),
            "route": route,
        }
        rule["archives"] = {
            "TICKETS": {
                "route": route,
                "operators": [ctx["creator"]],
                "reviewers": [ctx["reviewer"], ctx["first_reviewer"]],
            }
        }
        self.auth.policy.write_text(json.dumps(settings))

        def invoke(action, context, token=None):
            key = settings["issue" if action == "archivegrant" else "verify"]
            return self.auth.decide(action, {"context": context, "token": token}, "Bearer " + key)

        for first in (ctx["reviewer"], ctx["creator"], uid()):
            with self.assertRaises(HTTPException):
                invoke("archivegrant", ctx | {"first_reviewer": first})
        probe = invoke("archivegrant", ctx | {"action": "probearchive"})["token"]
        with self.assertRaises(HTTPException):
            invoke("archiveverify", ctx, probe)
        token = invoke("archivegrant", ctx)["token"]
        self.assertTrue(invoke("archiveverify", ctx, token)["active"])
        for change in (
            {"reviewer": ctx["creator"]},
            {"action": "checkarchive"},
            {"run": uid()},
            {"digest": "b" * 64},
            {"route": dict(route, submit="/other")},
        ):
            with self.assertRaises(HTTPException) as denied:
                invoke("archiveverify", ctx | change, token)
            self.assertEqual(denied.exception.status_code, 403)
        rule["active"] = False
        self.auth.policy.write_text(json.dumps(settings))
        with self.assertRaises(HTTPException):
            invoke("archiveverify", ctx, token)

    def test_issue_requires_exact_query(self):
        for query in (
            {},
            {"status": "other"},
            {"status": ["open"]},
            {"status": "open", "extra": "1"},
        ):
            with self.subTest(query=query), self.assertRaises(HTTPException) as denied:
                self.request("issue", dict(self.ctx, query=query))
            self.assertEqual(denied.exception.status_code, 403)

    def test_other_allowed_value_requires_new_grant(self):
        token = self.request("issue", self.ctx)["token"]
        changed = dict(self.ctx, query={"status": "closed"})
        with patch.object(self.auth.httpx, "post") as live:
            live.return_value.status_code = 200
            live.return_value.json.return_value = self.ctx
            self.assertTrue(self.request("verify", self.ctx, token)["active"])
            live.reset_mock()
            for action in ("verify", "confirm"):
                with self.assertRaises(HTTPException) as denied:
                    self.request(action, changed, token)
                self.assertEqual(denied.exception.status_code, 403)
            live.assert_not_called()
            live.return_value.json.return_value = changed
            self.assertTrue(
                self.request("verify", changed, self.request("issue", changed)["token"])["active"]
            )


if __name__ == "__main__":
    unittest.main()
