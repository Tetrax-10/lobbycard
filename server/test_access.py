"""Offline tests for optional remote-server authentication."""
import hashlib
import json
import re
import stat
import unittest
from collections import defaultdict, deque
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

import access
import app
import gallery
import wallpaper_engine as engine


class AccessTests(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        themes = {name: str(root / name) for name in ("COLOR", "DARK")}
        for directory in themes.values():
            Path(directory).mkdir()
        for mod, attr, value in (
            (gallery, "THEMES", themes),
            (gallery, "EXCLUDE_FILE", str(root / "excluded.json")),
            (gallery, "JOB_FILE", str(root / "tv_job.json")),
            (gallery, "LAST_RUN_FILE", str(root / "last_run.json")),
            (engine, "DIR_COLOR", themes["COLOR"]),
            (engine, "DIR_DARK", themes["DARK"]),
            (engine, "MEMORY_FILE", str(root / "memory.json")),
            (engine, "DATA_DIR", str(root)),
            (access, "SESSIONS_FILE", str(root / "auth_sessions.json")),
            (access, "enabled", False),
            (access, "password", "correct-horse"),
            (access, "trust_proxy", False),
            (access, "_sessions", None),
            (access, "_pending", {}),
            (access, "_admin", {}),
            (access, "_limits", defaultdict(deque)),
        ):
            override = patch.object(mod, attr, value)
            override.start()
            self.addCleanup(override.stop)
        self.plain = app.app.test_client()
        self.secure = app.app.test_client()
        self.device = app.app.test_client()

    def https(self, method, path, **kwargs):
        return self.secure.open(path, method=method, base_url="https://lobbycard.test", **kwargs)

    def login(self):
        response = self.https("POST", "/login", data={"password": "correct-horse"})
        self.assertEqual(response.status_code, 302)
        page = self.https("GET", "/")
        self.assertEqual(page.status_code, 200)
        match = re.search(rb'<meta name="lobbycard-csrf" content="([^"]+)"', page.data)
        self.assertIsNotNone(match)
        return match.group(1).decode()

    def pair_start(self, verifier):
        challenge = hashlib.sha256(verifier.encode()).hexdigest()
        response = self.https("POST", "/api/pair/request",
                              json={"device": "Lobbycard on TV", "challenge": challenge})
        self.assertEqual(response.status_code, 200)
        return response.get_json()

    def test_lan_without_auth_remains_open_over_http(self):
        with patch.object(access, "enabled", False):
            self.assertEqual(self.plain.get("/api/themes/list").status_code, 200)
            page = self.plain.get("/")
            self.assertEqual(page.status_code, 200)
            self.assertNotIn(b"Pair TV", page.data)
            self.assertIn(b'<meta name="lobbycard-csrf" content="">', page.data)

    def test_remote_auth_requires_https_but_health_stays_available(self):
        with patch.object(access, "enabled", True):
            self.assertEqual(self.plain.get("/").status_code, 426)
            self.assertEqual(self.plain.get("/api/themes/list").status_code, 426)
            self.assertEqual(self.plain.get("/health").get_json(), {"ok": True})
            self.assertEqual(self.https("GET", "/").status_code, 302)
            self.assertEqual(self.https("GET", "/login").status_code, 200)
            self.assertEqual(self.https("GET", "/api/themes/list").status_code, 401)

    def test_trusted_proxy_https_header(self):
        with patch.object(access, "enabled", True), patch.object(access, "trust_proxy", True):
            self.assertEqual(self.plain.get("/api/themes/list").status_code, 426)
            response = self.plain.get("/api/themes/list", headers={"X-Forwarded-Proto": "https"})
            self.assertEqual(response.status_code, 401)
            self.assertEqual(response.get_json(), {"error": "Pair this TV or sign in"})
            self.assertEqual(response.headers["Strict-Transport-Security"], "max-age=31536000")
            self.assertEqual(response.headers["Cache-Control"], "no-store")
            self.assertEqual(response.headers["X-Content-Type-Options"], "nosniff")
            self.assertEqual(response.headers["X-Frame-Options"], "DENY")
            self.assertEqual(response.headers["Referrer-Policy"], "no-referrer")

    def test_pairing_is_unavailable_when_authentication_is_off(self):
        with patch.object(access, "enabled", False):
            self.assertEqual(self.plain.post("/api/pair/request", json={}).status_code, 404)
            self.assertEqual(self.plain.post("/api/pair/token", json={}).status_code, 404)
            self.assertEqual(self.plain.post("/api/pair/approve", json={}).status_code, 404)
            self.assertEqual(self.plain.post("/api/auth/revoke", json={}).status_code, 404)
            self.assertEqual(self.plain.get("/api/auth/devices").get_json(), [])

    def test_admin_login_csrf_and_logout(self):
        with patch.object(access, "enabled", True):
            self.assertEqual(self.https("POST", "/login", data={"password": "wrong"}).status_code, 401)
            self.assertEqual(self.https("POST", "/login", data={"password": ""}).status_code, 401)
            response = self.https("POST", "/login", data={"password": "correct-horse"})
            self.assertEqual(response.status_code, 302)
            cookie = response.headers.get("Set-Cookie", "")
            self.assertIn("HttpOnly", cookie)
            self.assertIn("Secure", cookie)
            self.assertIn("SameSite=Strict", cookie)
            page = self.https("GET", "/")
            self.assertEqual(page.status_code, 200)
            self.assertIn(b"Pair TV", page.data)
            self.assertIn(b"Sign out", page.data)
            csrf = re.search(rb'<meta name="lobbycard-csrf" content="([^"]+)"', page.data).group(1).decode()
            self.assertEqual(self.https("POST", "/api/excluded/clear").status_code, 403)
            self.assertEqual(self.https("POST", "/api/excluded/clear",
                                        headers={"X-Lobbycard-CSRF": csrf}).status_code, 200)
            self.assertEqual(self.https("GET", "/api/auth/devices").get_json(), [])
            self.assertEqual(self.https("POST", "/logout").status_code, 403)
            self.assertEqual(self.https("POST", "/logout",
                                        headers={"X-Lobbycard-CSRF": csrf}).status_code, 302)
            self.assertEqual(self.https("GET", "/").status_code, 302)

    def test_empty_admin_password_denies_login(self):
        with patch.object(access, "enabled", True), patch.object(access, "password", ""):
            self.assertEqual(self.https("POST", "/login", data={"password": ""}).status_code, 401)
            self.assertEqual(self.https("GET", "/api/themes/list").status_code, 401)

    def test_login_rate_limit(self):
        with patch.object(access, "enabled", True):
            for _ in range(10):
                self.assertEqual(self.https("POST", "/login", data={"password": "wrong"}).status_code, 401)
            self.assertEqual(self.https("POST", "/login", data={"password": "correct-horse"}).status_code, 429)

    def test_pairing_flow_scoped_device_token_restart_and_revocation(self):
        with patch.object(access, "enabled", True):
            verifier = "ab" * 32
            started = self.pair_start(verifier)
            self.assertRegex(started["id"], r"^[a-f0-9]{32}$")
            self.assertRegex(started["code"], r"^[A-Z0-9]{4}-[A-Z0-9]{4}$")
            self.assertEqual(started["expiresIn"], 300)
            self.assertEqual(self.https("POST", "/api/pair/approve",
                                        json={"code": started["code"]}).status_code, 401)
            status = self.https("POST", "/api/pair/token",
                                json={"id": started["id"], "verifier": verifier})
            self.assertEqual(status.get_json(), {"status": "pending"})
            self.assertEqual(self.https("POST", "/api/pair/token",
                                        json={"id": started["id"], "verifier": "00" * 32}).status_code, 410)
            csrf = self.login()
            headers = {"X-Lobbycard-CSRF": csrf}
            self.assertEqual(self.https("POST", "/api/pair/approve",
                                        json={"code": started["code"]}).status_code, 403)
            approved = self.https("POST", "/api/pair/approve", headers=headers,
                                  json={"code": started["code"]})
            self.assertEqual(approved.status_code, 200)
            self.assertEqual(approved.get_json()["device"], "Lobbycard on TV")
            self.assertEqual(self.https("POST", "/api/pair/approve", headers=headers,
                                        json={"code": started["code"]}).status_code, 409)
            token_response = self.https("POST", "/api/pair/token",
                                        json={"id": started["id"], "verifier": verifier})
            token = token_response.get_json()["token"]
            self.assertRegex(token, r"^[A-Za-z0-9_-]{32,128}$")
            self.assertEqual(self.https("POST", "/api/pair/token",
                                        json={"id": started["id"], "verifier": verifier}).status_code, 410)
            sessions_file = Path(access.SESSIONS_FILE)
            saved = sessions_file.read_text()
            self.assertNotIn(token, saved)
            self.assertIn(hashlib.sha256(token.encode()).hexdigest(), saved)
            self.assertEqual(stat.S_IMODE(sessions_file.stat().st_mode), 0o600)
            # Simulate a server restart: device tokens survive; admin sessions do not.
            access._sessions = None
            access._admin.clear()
            device = {"Authorization": "Bearer " + token}
            def as_device(method, path, **kwargs):
                return self.device.open(path, method=method, base_url="https://lobbycard.test",
                                        headers=device, **kwargs)
            self.assertEqual(as_device("GET", "/api/themes/list").status_code, 200)
            self.assertEqual(as_device("GET", "/api/auth/devices").status_code, 403)
            self.assertEqual(as_device("POST", "/api/generate").status_code, 403)
            self.assertEqual(as_device("POST", "/api/render/focus", json={}).status_code, 400)
            self.assertEqual(self.https("POST", "/api/render/focus", json={}).status_code, 401)
            self.assertEqual(as_device("GET", "/image/missing.jpg").status_code, 404)
            self.assertEqual(self.https("GET", "/image/missing.jpg").status_code, 401)
            devices = self.login()
            self.assertEqual(self.https("POST", "/api/auth/revoke", headers={"X-Lobbycard-CSRF": devices},
                                        json={"id": "missing"}).status_code, 404)
            listing = self.https("GET", "/api/auth/devices").get_json()
            self.assertEqual(len(listing), 1)
            self.assertNotIn("hash", listing[0])
            revoke = self.https("POST", "/api/auth/revoke", headers={"X-Lobbycard-CSRF": devices},
                                json={"id": listing[0]["id"]})
            self.assertEqual(revoke.status_code, 200)
            self.assertEqual(as_device("GET", "/api/themes/list").status_code, 401)
            access._sessions = None
            self.assertEqual(as_device("GET", "/api/themes/list").status_code, 401)

    def test_pairing_input_validation_and_expiry(self):
        with patch.object(access, "enabled", True):
            bad = [
                {"device": "", "challenge": "00" * 32},
                {"device": "TV\nname", "challenge": "00" * 32},
                {"device": "TV", "challenge": "not-hex"},
                {"device": ["TV"], "challenge": "00" * 32},
            ]
            for body in bad:
                self.assertEqual(self.https("POST", "/api/pair/request", json=body).status_code, 400)
            verifier = "cd" * 32
            started = self.pair_start(verifier)
            csrf = self.login()
            access._pending[started["id"]]["expires"] = 0
            self.assertEqual(self.https("POST", "/api/pair/approve",
                                        headers={"X-Lobbycard-CSRF": csrf},
                                        json={"code": started["code"]}).status_code, 404)
            self.assertEqual(self.https("POST", "/api/pair/token", json={
                "id": started["id"], "verifier": "x" * 200}).status_code, 400)
            self.assertEqual(self.https("POST", "/api/pair/approve",
                                        headers={"X-Lobbycard-CSRF": csrf},
                                        json=[]).status_code, 400)

    def test_pairing_request_and_poll_are_rate_limited(self):
        with patch.object(access, "enabled", True):
            for _ in range(10):
                response = self.https("POST", "/api/pair/request",
                                      json={"device": "TV", "challenge": "00" * 32})
                self.assertEqual(response.status_code, 200)
            self.assertEqual(self.https("POST", "/api/pair/request",
                                        json={"device": "TV", "challenge": "00" * 32}).status_code, 429)
