from __future__ import annotations

import os
import re
import subprocess
import sys
from pathlib import Path

from adapters.base import NetworkState, PlatformAdapter

_FIELD_RE = re.compile(r"^\s*([^:]+?)\s*:\s*(.*)$")


def parse_netsh_output(output: str) -> NetworkState:
    state_val = ""
    ssid_val: str | None = None
    bssid_val: str | None = None
    interface_val: str | None = None

    for line in output.splitlines():
        match = _FIELD_RE.match(line)
        if not match:
            continue
        key = match.group(1).strip().lower()
        val = match.group(2).strip()

        if key == "name" and not interface_val:
            interface_val = val
        elif key == "state":
            state_val = val.lower()
        elif key == "ssid" and not key.startswith("bssid"):
            if val:
                ssid_val = val
        elif key in ("ap bssid", "bssid"):
            if val:
                bssid_val = val

    connected = state_val == "connected" and ssid_val is not None
    return NetworkState(
        connected=connected,
        ssid=ssid_val if connected else None,
        bssid=bssid_val if connected else None,
        interface=interface_val,
    )


def _is_pid_running(pid: int) -> bool:
    if pid <= 0:
        return False
    try:
        os.kill(pid, 0)
    except OSError:
        return False
    return True


class WindowsAdapter(PlatformAdapter):
    def __init__(
        self,
        lock_file: str | Path = "logs/portal_keeper.lock",
        ssid_override: str | None = None,
    ) -> None:
        self._lock_path = Path(lock_file)
        self._ssid_override = ssid_override
        self._lock_acquired = False

    def get_network_state(self) -> NetworkState:
        if self._ssid_override:
            return NetworkState(connected=True, ssid=self._ssid_override, interface="override")

        creation_flags = getattr(subprocess, "CREATE_NO_WINDOW", 0) if sys.platform == "win32" else 0
        try:
            proc = subprocess.run(
                ["netsh", "wlan", "show", "interfaces"],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=5,
                creationflags=creation_flags,
                check=False,
            )
        except (OSError, subprocess.SubprocessError):
            return NetworkState(connected=False, ssid=None)

        if proc.returncode != 0:
            return NetworkState(connected=False, ssid=None)
        return parse_netsh_output(proc.stdout)

    def acquire_lock(self) -> bool:
        self._lock_path.parent.mkdir(parents=True, exist_ok=True)
        if self._lock_path.exists():
            try:
                existing_pid = int(self._lock_path.read_text(encoding="utf-8").strip())
            except (OSError, ValueError):
                existing_pid = -1
            if existing_pid != os.getpid() and _is_pid_running(existing_pid):
                return False
            try:
                self._lock_path.unlink(missing_ok=True)
            except OSError:
                return False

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
