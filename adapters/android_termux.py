from __future__ import annotations

import json
import os
import subprocess
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Callable
from urllib.parse import parse_qs, urlparse

from adapters.base import NetworkState, PlatformAdapter


def parse_termux_wifi_json(raw_json: str) -> NetworkState:
    try:
        data = json.loads(raw_json)
    except json.JSONDecodeError:
        return NetworkState(connected=False, ssid=None)

    if not isinstance(data, dict):
        return NetworkState(connected=False, ssid=None)

    ssid = str(data.get("ssid") or "").strip().strip('"')
    supplicant = str(data.get("supplicant_state") or "").upper()
    bssid = str(data.get("bssid") or "").strip() or None

    if not ssid or ssid == "<unknown ssid>":
        return NetworkState(connected=False, ssid=None)

    connected = supplicant in ("", "COMPLETED")
    return NetworkState(
        connected=connected,
        ssid=ssid if connected else None,
        bssid=bssid if connected else None,
        interface="wlan0",
    )


class AndroidTermuxAdapter(PlatformAdapter):
    def __init__(
        self,
        lock_file: str | Path = "logs/portal_keeper.lock",
        ssid_override: str | None = None,
    ) -> None:
        self._lock_path = Path(lock_file)
        self._ssid_override = ssid_override
        self._cached_ssid: str | None = None
        self._lock_acquired = False

    def set_cached_ssid(self, ssid: str | None) -> None:
        self._cached_ssid = ssid.strip() if ssid else None

    def get_network_state(self) -> NetworkState:
        if self._ssid_override:
            return NetworkState(connected=True, ssid=self._ssid_override, interface="override")

        try:
            proc = subprocess.run(
                ["termux-wifi-connectioninfo"],
                capture_output=True,
                text=True,
                timeout=5,
                check=False,
            )
            if proc.returncode == 0 and proc.stdout.strip():
                parsed = parse_termux_wifi_json(proc.stdout)
                if parsed.connected:
                    return parsed
        except (OSError, subprocess.SubprocessError):
            pass

        if self._cached_ssid:
            return NetworkState(connected=True, ssid=self._cached_ssid, interface="webhook")

        return NetworkState(connected=False, ssid=None)

    def acquire_lock(self) -> bool:
        self._lock_path.parent.mkdir(parents=True, exist_ok=True)
        if self._lock_path.exists():
            try:
                existing_pid = int(self._lock_path.read_text(encoding="utf-8").strip())
                os.kill(existing_pid, 0)
                if existing_pid != os.getpid():
                    return False
            except (OSError, ValueError):
                self._lock_path.unlink(missing_ok=True)

        try:
            fd = os.open(self._lock_path, os.O_CREAT | os.O_EXCL | os.O_WRONLY)
            try:
                os.write(fd, str(os.getpid()).encode("utf-8"))
            finally:
                os.close(fd)
            self._lock_acquired = True
            return True
        except OSError:
            return False

    def release_lock(self) -> None:
        if not self._lock_acquired:
            return
        try:
            self._lock_path.unlink(missing_ok=True)
        except OSError:
            pass
        self._lock_acquired = False


TriggerCallback = Callable[[str | None, str], dict[str, object]]


class WebhookTriggerServer:
    def __init__(
        self,
        host: str = "127.0.0.1",
        port: int = 8765,
        on_trigger: TriggerCallback | None = None,
    ) -> None:
        self.host = host
        self.port = port
        self._on_trigger = on_trigger
        self._server: ThreadingHTTPServer | None = None
        self._thread: threading.Thread | None = None

    def start(self) -> int:
        callback = self._on_trigger

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self) -> None:
                parsed = urlparse(self.path)
                if parsed.path == "/health":
                    self._send_json(200, {"status": "ok"})
                    return
                if parsed.path == "/trigger":
                    params = parse_qs(parsed.query)
                    ssid = params.get("ssid", [None])[0]
                    reason = params.get("reason", ["webhook_get"])[0]
                    result = callback(ssid, reason) if callback else {"accepted": True}
                    self._send_json(200, result)
                    return
                self._send_json(404, {"error": "not_found"})

            def do_POST(self) -> None:
                parsed = urlparse(self.path)
                if parsed.path != "/trigger":
                    self._send_json(404, {"error": "not_found"})
                    return
                length = int(self.headers.get("Content-Length", "0"))
                raw_body = self.rfile.read(length) if length > 0 else b"{}"
                try:
                    data = json.loads(raw_body.decode("utf-8")) if raw_body else {}
                except json.JSONDecodeError:
                    data = {}
                ssid = data.get("ssid") if isinstance(data, dict) else None
                reason = str(data.get("reason", "webhook_post")) if isinstance(data, dict) else "webhook_post"
                result = callback(ssid, reason) if callback else {"accepted": True}
                self._send_json(200, result)

            def _send_json(self, status: int, payload: dict[str, object]) -> None:
                encoded = json.dumps(payload).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(encoded)))
                self.end_headers()
                self.wfile.write(encoded)

            def log_message(self, format: str, *args: object) -> None:
                return

        self._server = ThreadingHTTPServer((self.host, self.port), Handler)
        actual_port = int(self._server.server_address[1])
        self.port = actual_port
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)
        self._thread.start()
        return actual_port

    def stop(self) -> None:
        if self._server is not None:
            self._server.shutdown()
            self._server.server_close()
            self._server = None
        if self._thread is not None:
            self._thread.join(timeout=2.0)
            self._thread = None
