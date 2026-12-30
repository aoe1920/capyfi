from __future__ import annotations

import os
import sys
from pathlib import Path

from adapters.android_termux import AndroidTermuxAdapter
from adapters.base import NetworkState, PlatformAdapter
from adapters.windows import WindowsAdapter


def create_adapter(
    lock_file: str | Path,
    platform_override: str | None = None,
    ssid_override: str | None = None,
) -> PlatformAdapter:
    choice = (platform_override or "").strip().lower()
    if not choice:
        if sys.platform == "win32":
            choice = "windows"
        elif "TERMUX_VERSION" in os.environ or os.path.exists("/data/data/com.termux"):
            choice = "termux"
        else:
            choice = "termux"

    if choice == "windows":
        return WindowsAdapter(lock_file=lock_file, ssid_override=ssid_override)
    if choice == "termux":
        return AndroidTermuxAdapter(lock_file=lock_file, ssid_override=ssid_override)
    raise ValueError(f"Unsupported platform adapter: {choice}")


__all__ = [
    "AndroidTermuxAdapter",
    "NetworkState",
    "PlatformAdapter",
    "WindowsAdapter",
    "create_adapter",
]
