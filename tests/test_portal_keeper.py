from __future__ import annotations

import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs

import httpx

from adapters.android_termux import WebhookTriggerServer, parse_termux_wifi_json
from adapters.tray import render_status_icon
from adapters.windows import WindowsAdapter, parse_netsh_output
from core.config import GlobalConfig, ProbeEndpointConfig, ProfileConfig, load_config
from core.executor import DualModeExecutor
from core.logger import configure_logger, log_event
from core.probe import ConnectivityProbe, _extract_html_redirect
from core.profiles.ktx_awing import _extract_awing_redirect_url
from core.rate_limiter import RateLimiter


def _make_global_cfg(tmp_path: Path, primary_url: str = "http://connectivitycheck.gstatic.com/generate_204", fallback_url: str = "http://www.msftconnecttest.com/connecttest.txt") -> GlobalConfig:
    return GlobalConfig(
        poll_interval_seconds=30,
        min_cooldown_seconds=60,
        max_backoff_seconds=900,
        backoff_multiplier=2.0,
        probe_timeout_seconds=2.0,
        check_updates_on_startup=False,
        log_file=tmp_path / "auto_wifi.log",
        log_max_bytes=1024 * 1024,
        log_backup_count=2,
        lock_file=tmp_path / "test.lock",
        primary_probe=ProbeEndpointConfig(url=primary_url, expected_status=204),
        fallback_probe=ProbeEndpointConfig(
            url=fallback_url,
            expected_status=200,
            expected_body="Microsoft Connect Test",
        ),
    )


def test_load_config_and_profile_matching() -> None:
    cfg = load_config("config/profiles.yaml")
    assert cfg.global_cfg.min_cooldown_seconds >= 60
    hcmus = cfg.match_profile("hcmus-student")
    assert hcmus is not None
    assert hcmus.name == "hcmus_wifi"
    ktx = cfg.match_profile("Free-Wifimesh")
    assert ktx is not None
    assert ktx.name == "ktx_awing"
    ktx_rescue = cfg.match_profile("Free Wi-MESH - Rescue")
    assert ktx_rescue is not None
    assert ktx_rescue.name == "ktx_awing"
    assert cfg.match_profile("Home-5G") is None


def test_rate_limiter_cooldown_and_backoff() -> None:
    limiter = RateLimiter(min_cooldown_seconds=10, max_backoff_seconds=300, backoff_multiplier=2.0)
    assert limiter.min_cooldown_seconds == 60

    allowed, wait = limiter.can_attempt("hcmus_wifi")
    assert allowed and wait == 0.0

    delay1 = limiter.record_failure("hcmus_wifi")
    assert delay1 == 60.0
    allowed2, wait2 = limiter.can_attempt("hcmus_wifi")
    assert not allowed2 and wait2 > 0.0

    delay2 = limiter.record_failure("hcmus_wifi")
    assert delay2 == 120.0

    limiter.record_success("hcmus_wifi")
    state = limiter.get_state("hcmus_wifi")
    assert state is not None
    assert state.consecutive_failures == 0


def test_probe_204_and_captive_redirect(tmp_path: Path) -> None:
    cfg = _make_global_cfg(tmp_path)

    def ok_handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(204)

    with httpx.Client(transport=httpx.MockTransport(ok_handler)) as client:
        res = ConnectivityProbe(cfg, client=client).check()
        assert res.online is True
        assert res.captive_detected is False
        assert res.http_status == 204

    def redirect_handler(request: httpx.Request) -> httpx.Response:
        if "gstatic" in str(request.url):
            return httpx.Response(302, headers={"Location": "http://v1.awingconnect.vn/?sessionId=abc"})
        return httpx.Response(302, headers={"Location": "http://v1.awingconnect.vn/?sessionId=abc"})

    with httpx.Client(transport=httpx.MockTransport(redirect_handler)) as client:
        res = ConnectivityProbe(cfg, client=client).check()
        assert res.online is False
        assert res.captive_detected is True
        assert res.redirect_url == "http://v1.awingconnect.vn/?sessionId=abc"


def test_probe_fallback_after_primary_failure(tmp_path: Path) -> None:
    cfg = _make_global_cfg(tmp_path)

    def handler(request: httpx.Request) -> httpx.Response:
        if "gstatic" in str(request.url):
            raise httpx.ConnectTimeout("timeout")
        return httpx.Response(200, text="Microsoft Connect Test")

    with httpx.Client(transport=httpx.MockTransport(handler)) as client:
        res = ConnectivityProbe(cfg, client=client).check()
        assert res.online is True
        assert "msftconnecttest" in res.endpoint_used


def test_executor_http_mode_end_to_end_with_local_server(tmp_path: Path) -> None:
    authenticated = {"flag": False}

    class PortalHandler(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            if self.path == "/generate_204":
                if authenticated["flag"]:
                    self.send_response(204)
                    self.end_headers()
                else:
                    self.send_response(302)
                    self.send_header("Location", f"http://127.0.0.1:{self.server.server_address[1]}/index.html?redirurl=www.msftconnecttest.com/redirect")
                    self.end_headers()
                return

            self.send_response(404)
            self.end_headers()

        def do_POST(self) -> None:
            if self.path != "/api/captiveportal/access/logon/":
                self.send_response(404)
                self.end_headers()
                return
            length = int(self.headers.get("Content-Length", "0"))
            body = self.rfile.read(length).decode("utf-8")
            form = parse_qs(body, keep_blank_values=True)
            if form.get("user") == [""] and form.get("password") == [""]:
                authenticated["flag"] = True
                payload = json.dumps({"clientState": "AUTHORIZED"}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)
                return
            self.send_response(403)
            self.end_headers()

        def log_message(self, format: str, *args: object) -> None:
            return

    server = ThreadingHTTPServer(("127.0.0.1", 0), PortalHandler)
    port = server.server_address[1]
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()

    try:
        base = f"http://127.0.0.1:{port}"
        cfg = _make_global_cfg(tmp_path, primary_url=f"{base}/generate_204", fallback_url=f"{base}/generate_204")
        profile = ProfileConfig(
            name="hcmus_wifi",
            enabled=True,
            ssids=("HCMUS-Student",),
            portal_url=f"{base}/index.html",
            strategy="hcmus_wifi",
            execution_mode="http_only",
            cooldown_seconds=60,
            timeout_seconds=5.0,
            http={"logon_path": "/api/captiveportal/access/logon/", "extra_payload": {"user": "", "password": ""}},
        )
        probe = ConnectivityProbe(cfg)
        probe_res = probe.check()
        assert probe_res.captive_detected is True

        report = DualModeExecutor(probe).execute(profile, redirect_url=probe_res.redirect_url)
        assert report.verified_online is True
        assert report.auth_result.mode == "http"
        assert report.auth_result.http_status == 200
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=2.0)


def test_windows_netsh_parser_and_lockfile(tmp_path: Path) -> None:
    sample_connected = """
There is 1 interface on the system:

    Name                   : Wi-Fi
    Description            : Intel(R) Wi-Fi 6E AX211 160MHz
    State                  : connected
    SSID                   : HCMUS-Student
    AP BSSID               : aa:bb:cc:dd:ee:ff
"""
    parsed = parse_netsh_output(sample_connected)
    assert parsed.connected is True
    assert parsed.ssid == "HCMUS-Student"
    assert parsed.bssid == "aa:bb:cc:dd:ee:ff"
    assert parsed.interface == "Wi-Fi"

    sample_disconnected = """
    Name                   : Wi-Fi
    State                  : disconnected
"""
    assert parse_netsh_output(sample_disconnected).connected is False

    lock_path = tmp_path / "portal.lock"
    adapter = WindowsAdapter(lock_file=lock_path)
    assert adapter.acquire_lock() is True
    assert lock_path.exists()
    adapter.release_lock()
    assert not lock_path.exists()


def test_termux_wifi_parser_and_webhook_server() -> None:
    parsed = parse_termux_wifi_json('{"ssid": "Free-Wifimesh", "bssid": "11:22:33:44:55:66", "supplicant_state": "COMPLETED"}')
    assert parsed.connected is True
    assert parsed.ssid == "Free-Wifimesh"

    unknown = parse_termux_wifi_json('{"ssid": "<unknown ssid>", "supplicant_state": "SCANNING"}')
    assert unknown.connected is False

    received: list[tuple[str | None, str]] = []

    def on_trigger(ssid: str | None, reason: str) -> dict[str, object]:
        received.append((ssid, reason))
        return {"status": "ok", "ssid": ssid}

    server = WebhookTriggerServer(host="127.0.0.1", port=0, on_trigger=on_trigger)
    port = server.start()
    try:
        resp = httpx.post(
            f"http://127.0.0.1:{port}/trigger",
            json={"ssid": "Free-Wifimesh", "reason": "macrodroid"},
            timeout=2.0,
        )
        assert resp.status_code == 200
        assert resp.json()["ssid"] == "Free-Wifimesh"
        assert received == [("Free-Wifimesh", "macrodroid")]
    finally:
        server.stop()


def test_structured_logger_writes_json(tmp_path: Path) -> None:
    log_path = tmp_path / "auto_wifi.log"
    logger = configure_logger(log_file=log_path)
    log_event(
        logger,
        "Test log",
        ssid="HCMUS-Student",
        trigger_reason="pytest",
        http_status=204,
        recovery_latency_ms=12.345,
        outcome="online",
    )
    for handler in logger.handlers:
        handler.flush()
    lines = log_path.read_text(encoding="utf-8").strip().splitlines()
    assert len(lines) >= 1
    payload = json.loads(lines[-1])
    assert payload["ssid"] == "HCMUS-Student"
    assert payload["http_status"] == 204
    assert payload["recovery_latency_ms"] == 12.35


def test_tray_icon_renders_valid_rgba() -> None:
    img = render_status_icon("online", base_icon_path="assets/nonexistent.png", size=64)
    assert img.size == (64, 64)
    assert img.mode == "RGBA"


def test_ktx_awing_parses_dynamic_hidden_form_and_submits(tmp_path: Path) -> None:
    authenticated = {"flag": False}

    class AwingHandler(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            port = self.server.server_address[1]
            if self.path == "/generate_204":
                if authenticated["flag"]:
                    self.send_response(204)
                    self.end_headers()
                else:
                    self.send_response(302)
                    self.send_header("Location", f"http://127.0.0.1:{port}/login?dst=test")
                    self.end_headers()
                return
            if self.path.startswith("/login"):
                html = (
                    f'<html><body><form id="frmLogin" method="post" action="http://127.0.0.1:{port}/mikrotik">'
                    '<input type="hidden" name="username" value="dynamic_user" />'
                    '<input type="hidden" name="password" value="dynamic_pass" />'
                    '<input type="hidden" name="dst" value="http://127.0.0.1/Success" />'
                    '<input type="hidden" name="popup" value="false" />'
                    "</form></body></html>"
                ).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Content-Length", str(len(html)))
                self.end_headers()
                self.wfile.write(html)
                return
            self.send_response(404)
            self.end_headers()

        def do_POST(self) -> None:
            if self.path != "/mikrotik":
                self.send_response(404)
                self.end_headers()
                return
            length = int(self.headers.get("Content-Length", "0"))
            body = self.rfile.read(length).decode("utf-8")
            form = parse_qs(body)
            if form.get("username") == ["dynamic_user"] and form.get("password") == ["dynamic_pass"] and form.get("popup") == ["false"]:
                authenticated["flag"] = True
                self.send_response(200)
                self.end_headers()
                self.wfile.write(b"OK")
                return
            self.send_response(403)
            self.end_headers()

        def log_message(self, format: str, *args: object) -> None:
            return

    server = ThreadingHTTPServer(("127.0.0.1", 0), AwingHandler)
    port = server.server_address[1]
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()

    try:
        base = f"http://127.0.0.1:{port}"
        cfg = _make_global_cfg(tmp_path, primary_url=f"{base}/generate_204", fallback_url=f"{base}/generate_204")
        profile = ProfileConfig(
            name="ktx_awing",
            enabled=True,
            ssids=("Free Wi-MESH - Rescue",),
            portal_url=f"{base}/login",
            strategy="ktx_awing",
            execution_mode="http_only",
            cooldown_seconds=60,
            timeout_seconds=5.0,
            http={"countdown_seconds": 0.0, "extra_payload": {}},
        )
        probe = ConnectivityProbe(cfg)
        probe_res = probe.check()
        assert probe_res.captive_detected is True
        report = DualModeExecutor(probe).execute(profile, redirect_url=probe_res.redirect_url)
        assert report.verified_online is True
        assert report.auth_result.mode == "http"
        assert report.auth_result.http_status == 200
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=2.0)


def test_awing_spa_redirect_extraction() -> None:
    js_html = '<script>window.location.replace("http://v1.awingconnect.vn/login?serial=AA:BB")</script>'
    assert _extract_html_redirect(js_html, "http://186.186.0.1/login") == "http://v1.awingconnect.vn/login?serial=AA:BB"

    embedded_html = '<body><div id="root"></div><div id="wifi">http://v1.awingconnect.vn/login?serial=11&amp;client_ip=186.186.0.2</div></body>'
    assert _extract_awing_redirect_url(embedded_html, "http://186.186.0.1/login") == "http://v1.awingconnect.vn/login?serial=11&client_ip=186.186.0.2"

    json_div_html = '<body><div id="wifi-info">{"serial":"AA:BB","mac":"11:22","ip":"186.186.4.1"}</div></body>'
    built = _extract_awing_redirect_url(json_div_html, "http://186.186.0.1/login")
    assert built is not None
    assert "v1.awingconnect.vn/login?" in built
    assert "serial=AA%3ABB" in built
    assert "client_mac=11%3A22" in built
    assert "client_ip=186.186.4.1" in built
    assert "login_url=http%3A%2F%2F186.186.0.1%2Flogin" in built

    script_html = (
        '<div id="wifi-info" style="display:none"></div>'
        '<script>const wifiInfo={identity:"PC-WIRE-GD",mac:"AA:BB:CC:DD:EE:FF",ip:"186.186.4.100",'
        '"link-orig":"http://connectivitycheck.gstatic.com/generate_204",'
        '"link-login-only":"http://186.186.0.1/login",istrial:"yes"}</script>'
    )
    from_script = _extract_awing_redirect_url(script_html, "http://186.186.0.1/login")
    assert from_script is not None
    assert "v1.awingconnect.vn/login?" in from_script
    assert "serial=PC-WIRE-GD" in from_script
    assert "client_mac=AA%3ABB%3ACC%3ADD%3AEE%3AFF" in from_script
    assert "client_ip=186.186.4.100" in from_script
    assert "login_url=http%3A%2F%2F186.186.0.1%2Flogin" in from_script

    with_default = _extract_awing_redirect_url(
        script_html,
        "http://186.186.0.1/login",
        default_serial="AA:11:22:33:44:55",
    )
    assert with_default is not None
    assert "serial=AA%3A11%3A22%3A33%3A44%3A55" in with_default


def test_ktx_awing_ajax_content_authen_form_flow(tmp_path: Path) -> None:
    authenticated = {"flag": False}

    class AjaxAwingHandler(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            port = self.server.server_address[1]
            if self.path == "/generate_204":
                if authenticated["flag"]:
                    self.send_response(204)
                    self.end_headers()
                else:
                    self.send_response(302)
                    self.send_header("Location", f"http://127.0.0.1:{port}/awing/login?serial=TEST")
                    self.end_headers()
                return
            if self.path.startswith("/awing/login"):
                html = b'<html><body><div id="awing-captive__container"></div></body></html>'
                self.send_response(200)
                self.send_header("Content-Type", "text/html")
                self.send_header("Content-Length", str(len(html)))
                self.end_headers()
                self.wfile.write(html)
                return
            self.send_response(404)
            self.end_headers()

        def do_POST(self) -> None:
            port = self.server.server_address[1]
            length = int(self.headers.get("Content-Length", "0"))
            body = self.rfile.read(length).decode("utf-8") if length > 0 else ""

            if self.path == "/Home/VerifyUrl":
                payload = json.dumps({"token": "tok1", "captiveContext": {"customer": {"id": 1}}}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)
                return
            if self.path == "/Content/GetCustomer":
                payload = json.dumps(
                    {
                        "token": "tok1",
                        "captiveContext": {
                            "customer": {"id": 1},
                            "contentAuthenForm": (
                                f'<form id="frmLogin" method="post" action="http://127.0.0.1:{port}/mikrotik">'
                                '<input type="hidden" name="username" value="u1" />'
                                '<input type="hidden" name="password" value="p1" />'
                                "</form>"
                            ),
                        },
                    }
                ).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)
                return
            if self.path == "/mikrotik":
                form = parse_qs(body)
                if form.get("username") == ["u1"] and form.get("password") == ["p1"]:
                    authenticated["flag"] = True
                    self.send_response(200)
                    self.end_headers()
                    self.wfile.write(b"OK")
                    return
            self.send_response(404)
            self.end_headers()

        def log_message(self, format: str, *args: object) -> None:
            return

    server = ThreadingHTTPServer(("127.0.0.1", 0), AjaxAwingHandler)
    port = server.server_address[1]
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()

    try:
        base = f"http://127.0.0.1:{port}"
        cfg = _make_global_cfg(tmp_path, primary_url=f"{base}/generate_204", fallback_url=f"{base}/generate_204")
        profile = ProfileConfig(
            name="ktx_awing",
            enabled=True,
            ssids=("Free Wi-MESH - Rescue",),
            portal_url=f"{base}/awing/login?serial=TEST",
            strategy="ktx_awing",
            execution_mode="http_only",
            cooldown_seconds=60,
            timeout_seconds=5.0,
            http={"countdown_seconds": 0.0, "extra_payload": {}},
        )
        probe = ConnectivityProbe(cfg)
        from core.profiles.ktx_awing import KtxAwingStrategy

        strategy = KtxAwingStrategy(profile)
        with httpx.Client(timeout=5.0) as client:
            form, err = strategy._fetch_awing_campaign_form(client, f"{base}/awing/login?serial=TEST", [])
        assert err is None
        assert form is not None
        assert form.action_url == f"{base}/mikrotik"
        assert form.hidden_fields == {"username": "u1", "password": "p1"}
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=2.0)


def test_updater_version_comparison() -> None:
    from core.updater import is_newer_version

    assert is_newer_version("0.1.0", "v0.1.1") is True
    assert is_newer_version("0.1.0", "v0.2.0") is True
    assert is_newer_version("0.1.0", "v1.0.0") is True
    assert is_newer_version("0.1.0", "v0.1.0") is False
    assert is_newer_version("0.2.0", "v0.1.9") is False
    assert is_newer_version("0.1.0", "") is False


def test_executor_retries_post_probe_and_preserves_http_info(tmp_path: Path, monkeypatch: object) -> None:
    from core.probe import ProbeResult
    from core.profiles import AuthResult
    import core.executor as executor_mod

    class FakeStrategy:
        def authenticate_http(self, client: httpx.Client, redirect_url: str | None = None) -> AuthResult:
            return AuthResult(success=True, mode="http", http_status=200, detail="Submitted form OK")

        def authenticate_browser(self, redirect_url: str | None = None) -> AuthResult:
            return AuthResult(success=False, mode="browser", http_status=None, detail="Playwright missing")

    class SequenceProbe:
        def __init__(self, results: list[bool]) -> None:
            self._results = results
            self.calls = 0

        def check(self) -> ProbeResult:
            online = self._results[min(self.calls, len(self._results) - 1)]
            self.calls += 1
            return ProbeResult(
                online=online,
                captive_detected=not online,
                endpoint_used="http://test",
                http_status=204 if online else 302,
                redirect_url=None,
                latency_ms=1.0,
                reason="online" if online else "captive_redirect",
            )

    monkeypatch.setattr(executor_mod, "build_strategy", lambda profile: FakeStrategy())
    profile = ProfileConfig(
        name="ktx_awing",
        enabled=True,
        ssids=("Free Wi-MESH - Rescue",),
        portal_url="http://127.0.0.1/login",
        strategy="ktx_awing",
        execution_mode="http_then_browser",
        cooldown_seconds=60,
        timeout_seconds=5.0,
    )

    flaky_probe = SequenceProbe([False, True])
    report_ok = DualModeExecutor(flaky_probe, post_submit_retries=3, post_submit_delay_seconds=0.0).execute(profile)
    assert report_ok.verified_online is True
    assert report_ok.auth_result.mode == "http"
    assert flaky_probe.calls == 2

    offline_probe = SequenceProbe([False, False, False])
    report_fail = DualModeExecutor(offline_probe, post_submit_retries=3, post_submit_delay_seconds=0.0).execute(profile)
    assert report_fail.verified_online is False
    assert "Playwright missing" in report_fail.auth_result.detail
    assert "http_info: Submitted form OK" in report_fail.auth_result.detail


def test_service_resets_backoff_when_online_and_suppresses_rate_limited_spam(tmp_path: Path, caplog: object) -> None:
    import logging
    from core.config import AppConfig
    from core.probe import ProbeResult
    from main import PortalKeeperService

    cfg = AppConfig(
        global_cfg=_make_global_cfg(tmp_path),
        profiles=(
            ProfileConfig(
                name="ktx_awing",
                enabled=True,
                ssids=("Free Wi-MESH - Rescue",),
                portal_url="http://127.0.0.1/login",
                strategy="ktx_awing",
                execution_mode="http_only",
                cooldown_seconds=60,
                timeout_seconds=2.0,
            ),
        ),
    )
    logger = configure_logger(log_file=tmp_path / "svc.log")
    svc = PortalKeeperService(cfg, logger, platform_override="windows", ssid_override="Free Wi-MESH - Rescue")

    state = {"online": False}

    class SwitchProbe:
        def check(self) -> ProbeResult:
            online = state["online"]
            return ProbeResult(
                online=online,
                captive_detected=not online,
                endpoint_used="http://test",
                http_status=204 if online else 302,
                redirect_url=None,
                latency_ms=1.0,
                reason="online" if online else "captive_redirect",
            )

        def close(self) -> None:
            return

    svc.probe = SwitchProbe()
    svc.rate_limiter.record_failure("ktx_awing", cooldown_override=60)
    assert svc.rate_limiter.get_state("ktx_awing").consecutive_failures == 1

    with caplog.at_level(logging.INFO, logger="portal_keeper"):
        res1 = svc.run_cycle(trigger_reason="tray_poll")
        res2 = svc.run_cycle(trigger_reason="tray_poll")
    assert res1["status"] == "rate_limited"
    assert res2["status"] == "rate_limited"
    rate_limited_logs = [rec for rec in caplog.records if "Rate-limited;" in rec.getMessage()]
    assert len(rate_limited_logs) == 1

    state["online"] = True
    res_online = svc.run_cycle(trigger_reason="tray_poll")
    assert res_online["status"] == "online"
    assert svc.rate_limiter.get_state("ktx_awing").consecutive_failures == 0
