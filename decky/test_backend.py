"""Backend checks without Decky Loader, a real VPN, or external network access."""
import importlib.util
import time
import os
import logging
import json
import ssl
import subprocess
import tempfile
import threading
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import sys
from types import SimpleNamespace
import unittest
from unittest.mock import AsyncMock, patch

sys.modules.setdefault("decky", SimpleNamespace(logger=logging.getLogger("decky-test")))
spec = importlib.util.spec_from_file_location("limcore_decky", Path(__file__).with_name("main.py"))
backend = importlib.util.module_from_spec(spec)
spec.loader.exec_module(backend)


class ManifestTests(unittest.TestCase):
    def manifest(self, **changes):
        return {"decky": {"version": "1.2.0", "file": "decky/LimCore-decky.zip",
                          "sha256": "ab" * 32, **changes}}

    def test_checked_update_uses_fixed_repository_and_hash(self):
        result = backend.plugin_release(self.manifest(), "1.1.0")
        self.assertEqual(result["state"], "available")
        self.assertTrue(result["url"].startswith("https://limcore.org/updates/linux/decky/LimCore-decky.zip?sha256="))
        mirror = backend.plugin_release(self.manifest(), "1.1.0", backend.RELEASE_BASES[1])
        self.assertTrue(mirror["url"].startswith(backend.RELEASE_BASES[1] + "decky/"))
        self.assertEqual(result["sha256"], "ab" * 32)

    def test_no_downgrades_or_same_version_updates(self):
        for current in ("1.2.0", "1.10.0", "2.0.0"):
            self.assertEqual(backend.plugin_release(self.manifest(), current)["state"], "upToDate")

    def test_old_release_has_no_plugin_update(self):
        self.assertEqual(backend.plugin_release({}, "1.1.0")["state"], "unavailable")

    def test_store_testing_versions_can_check_for_updates(self):
        self.assertEqual(backend.plugin_release(self.manifest(), "1.1.0-abc123")["state"], "available")

    def test_rejects_foreign_paths_and_missing_checksum(self):
        for changes in ({"file": "https://example.com/evil.zip"}, {"file": "../main.py"},
                        {"sha256": ""}, {"sha256": "z" * 64}, {"version": "next"}):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                backend.plugin_release(self.manifest(**changes), "1.1.0")


class PluginTLSTests(unittest.TestCase):
    def test_site_first_then_github_with_the_zip_from_the_same_host(self):
        asked = []

        class Answer:
            def __init__(self, body):
                self.body = body

            def __enter__(self):
                return self

            def __exit__(self, *_):
                return False

            def read(self, _limit):
                return self.body

        def urlopen(request, **_):
            asked.append(request.full_url)
            if request.full_url.startswith("https://limcore.org/"):
                raise urllib.error.URLError("site down")
            return Answer(json.dumps(ManifestTests().manifest()).encode())

        with patch.object(backend.urllib.request, "urlopen", side_effect=urlopen), \
                patch.object(backend, "plugin_version", return_value="1.1.0"):
            result = backend.check_plugin_release()
        self.assertEqual([url.split("update.json")[0] for url in asked], list(backend.RELEASE_BASES[:2]))
        self.assertTrue(result["url"].startswith(backend.RELEASE_BASES[1] + "decky/LimCore-decky.zip"))

    def test_embedded_python_uses_system_ca_and_still_rejects_invalid_tls(self):
        with tempfile.TemporaryDirectory() as directory:
            cert = str(Path(directory) / "ca.pem")
            key = str(Path(directory) / "key.pem")
            subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                            "-keyout", key, "-out", cert, "-days", "1", "-subj", "/CN=localhost",
                            "-addext", "subjectAltName=DNS:localhost"],
                           check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

            class Handler(BaseHTTPRequestHandler):
                def do_GET(self):
                    self.send_response(200)
                    self.end_headers()
                    self.wfile.write(json.dumps(ManifestTests().manifest()).encode())

                def log_message(self, *_):
                    pass

            server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
            server_tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            server_tls.load_cert_chain(cert, key)
            server.socket = server_tls.wrap_socket(server.socket, server_side=True)
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            url = f"https://localhost:{server.server_port}/"
            try:
                # An embedded Python with no usable default CA store fails first.
                with self.assertRaises(urllib.error.URLError):
                    urllib.request.urlopen(url, context=ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT), timeout=3)
                with patch.object(backend, "SYSTEM_CA_FILES", (cert,)), \
                        patch.object(backend.ssl, "create_default_context", side_effect=lambda: ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)), \
                        patch.object(backend, "RELEASE_BASES", (url,)):
                    context = backend.plugin_tls_context()
                    self.assertTrue(context.check_hostname)
                    self.assertEqual(context.verify_mode, ssl.CERT_REQUIRED)
                    self.assertEqual(backend.check_plugin_release()["state"], "available")
                    # Loading trust must not disable hostname verification.
                    with self.assertRaises(urllib.error.URLError):
                        urllib.request.urlopen(url.replace("localhost", "127.0.0.1"), context=context, timeout=3)
            finally:
                server.shutdown()
                server.server_close()
                thread.join()


class BackendTests(unittest.IsolatedAsyncioTestCase):
    def plugin(self):
        plugin = backend.Plugin()
        plugin.last_request = 0
        plugin.process = None
        plugin.update_task = None
        plugin._start_headless = AsyncMock()
        return plugin

    async def test_plugin_start_checks_release_without_opening_update_settings(self):
        plugin = backend.Plugin()
        with patch.object(plugin, "check_plugin_update", AsyncMock()) as check, \
                patch.object(plugin, "_watch_idle", AsyncMock()):
            await plugin._main()
            await plugin.plugin_check_task
            check.assert_awaited_once()
            await plugin._unload()

    async def test_automatic_client_download_starts_restart_monitor(self):
        plugin = self.plugin()
        state = {"headless": True, "updater": {"state": "downloading"}}
        with patch.object(backend, "ask", AsyncMock(return_value=state)), \
                patch.object(plugin, "_watch_update", AsyncMock()) as watch:
            await plugin._request({"method": "state"})
            self.assertIsNotNone(plugin.update_task)
            await plugin.update_task
            watch.assert_awaited_once()

    async def test_app_settings_go_through_the_client(self):
        plugin = self.plugin()
        state = {"state": "connected", "perApp": {"mode": "BYPASS", "apps": ["game.exe"]}}
        with patch.object(backend, "ask", AsyncMock(return_value=state)) as ask:
            self.assertEqual(await plugin.set_per_app("BYPASS", ["game.exe"]), state)
            ask.assert_awaited_once_with({"method": "setPerApp", "mode": "BYPASS", "apps": ["game.exe"]})

    async def test_logs_carry_the_plugin_logs_newest_first(self):
        plugin = self.plugin()
        with tempfile.TemporaryDirectory() as logs:
            for name, text, age in (("old.log", "old line", 100), ("plugin.log", "x" * 50 + "recent line", 0)):
                path = os.path.join(logs, name)
                with open(path, "w") as f:
                    f.write(text)
                os.utime(path, (time.time() - age, time.time() - age))
            with patch.object(backend.decky, "DECKY_PLUGIN_LOG_DIR", logs, create=True), \
                    patch.object(backend, "ask", AsyncMock(return_value={"state": "connected"})) as ask:
                await plugin.send_logs("note")
            request = ask.await_args.args[0]
            self.assertEqual((request["method"], request["note"]), ("sendLogs", "note"))
            self.assertLess(request["extra"].index("plugin.log"), request["extra"].index("old.log"))
            self.assertIn("recent line", request["extra"])
            self.assertTrue(backend.plugin_logs(logs, 20).endswith("recent line"))

    async def test_plugin_error_reports_never_raise(self):
        plugin = self.plugin()
        with patch.object(backend.decky, "DECKY_PLUGIN_LOG_DIR", "/nonexistent", create=True), \
                patch.object(backend, "ask", AsyncMock(return_value={"error": "unknown method pluginError"})):
            self.assertEqual(await plugin.report_error("boom", "at x"), {})

    async def test_telemetry_settings_are_validated_by_the_client(self):
        plugin = self.plugin()
        with patch.object(backend, "ask", AsyncMock(return_value={"state": "connected"})) as ask:
            await plugin.set_telemetry(False, "")
            ask.assert_awaited_once_with({"method": "setTelemetry", "errors": "", "usage": False})

    async def test_rpc_errors_are_not_reported_as_success(self):
        plugin = self.plugin()
        with patch.object(backend, "ask", AsyncMock(return_value={"error": "invalid per-app settings"})):
            with self.assertRaisesRegex(RuntimeError, "invalid per-app"):
                await plugin.set_per_app("invalid", [])
        plugin._start_headless.assert_not_awaited()

    async def test_connection_error_in_state_is_preserved(self):
        state = {"state": "disconnected", "error": "connection failed"}
        with patch.object(backend, "ask", AsyncMock(return_value=state)):
            self.assertEqual(await self.plugin()._request({"method": "state"}), state)

    async def test_restarts_missing_headless_before_request(self):
        plugin = self.plugin()
        with patch.object(backend, "ask", AsyncMock(side_effect=[ConnectionError(), {"state": "disconnected"}])):
            await plugin._request({"method": "state"})
        plugin._start_headless.assert_awaited_once()

    async def test_update_failure_keeps_the_running_client(self):
        plugin = self.plugin()
        with patch.object(backend, "ask", AsyncMock(return_value={"updater": {"state": "failed"}})), \
                patch.object(backend.asyncio, "sleep", AsyncMock()):
            await plugin._watch_update()
        plugin._start_headless.assert_not_awaited()
        self.assertIsNone(plugin.update_task)

    async def test_update_exit_restarts_under_plugin_ownership(self):
        plugin = self.plugin()
        plugin.process = SimpleNamespace(returncode=0)
        with patch.object(backend, "ask", AsyncMock(side_effect=ConnectionError())), \
                patch.object(backend.asyncio, "sleep", AsyncMock()):
            await plugin._watch_update()
        plugin._start_headless.assert_awaited_once()
        self.assertIsNone(plugin.update_task)

    async def test_rejected_install_does_not_start_restart_monitor(self):
        plugin = self.plugin()
        with patch.object(backend, "ask", AsyncMock(return_value={"error": "no available update"})):
            with self.assertRaises(RuntimeError):
                await plugin.install_update()
        self.assertIsNone(plugin.update_task)

    async def test_manifest_fetch_failure_is_visible(self):
        plugin = self.plugin()
        plugin.plugin_update = {"state": "idle"}
        with patch.object(backend, "check_plugin_release", side_effect=OSError("network unavailable")):
            result = await plugin.check_plugin_update()
        self.assertEqual(result["state"], "failed")
        self.assertIn("network unavailable", result["error"])


if __name__ == "__main__":
    unittest.main()
