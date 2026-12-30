from __future__ import annotations

from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import yaml


@dataclass(frozen=True, slots=True)
class ProbeEndpointConfig:
    url: str
    expected_status: int
    expected_body: str | None = None


@dataclass(frozen=True, slots=True)
class GlobalConfig:
    poll_interval_seconds: int
    min_cooldown_seconds: int
    max_backoff_seconds: int
    backoff_multiplier: float
    probe_timeout_seconds: float
    check_updates_on_startup: bool
    log_file: Path
    log_max_bytes: int
    log_backup_count: int
    lock_file: Path
    primary_probe: ProbeEndpointConfig
    fallback_probe: ProbeEndpointConfig


@dataclass(frozen=True, slots=True)
class ProfileConfig:
    name: str
    enabled: bool
    ssids: tuple[str, ...]
    portal_url: str
    strategy: str
    execution_mode: str
    cooldown_seconds: int
    timeout_seconds: float
    http: dict[str, Any] = field(default_factory=dict)
    browser: dict[str, Any] = field(default_factory=dict)

    def matches_ssid(self, ssid: str | None) -> bool:
        if not ssid:
            return False
        normalized = ssid.strip().lower()
        return any(candidate.strip().lower() == normalized for candidate in self.ssids)


@dataclass(frozen=True, slots=True)
class AppConfig:
    global_cfg: GlobalConfig
    profiles: tuple[ProfileConfig, ...]

    def match_profile(self, ssid: str | None) -> ProfileConfig | None:
        for profile in self.profiles:
            if profile.enabled and profile.matches_ssid(ssid):
                return profile
        return None


def _parse_probe_endpoint(raw: dict[str, Any]) -> ProbeEndpointConfig:
    return ProbeEndpointConfig(
        url=str(raw["url"]),
        expected_status=int(raw["expected_status"]),
        expected_body=str(raw["expected_body"]) if raw.get("expected_body") is not None else None,
    )


def load_config(config_path: str | Path = "config/profiles.yaml") -> AppConfig:
    path = Path(config_path)
    if not path.exists():
        raise FileNotFoundError(f"Configuration file not found: {path}")

    with path.open("r", encoding="utf-8") as handle:
        raw_data = yaml.safe_load(handle) or {}

    raw_global = raw_data.get("global", {})
    raw_probes = raw_global.get("probe_endpoints", {})

    min_cooldown = max(60, int(raw_global.get("min_cooldown_seconds", 60)))

    global_cfg = GlobalConfig(
        poll_interval_seconds=max(5, int(raw_global.get("poll_interval_seconds", 30))),
        min_cooldown_seconds=min_cooldown,
        max_backoff_seconds=max(min_cooldown, int(raw_global.get("max_backoff_seconds", 900))),
        backoff_multiplier=max(1.0, float(raw_global.get("backoff_multiplier", 2.0))),
        probe_timeout_seconds=max(1.0, float(raw_global.get("probe_timeout_seconds", 5.0))),
        check_updates_on_startup=bool(raw_global.get("check_updates_on_startup", True)),
        log_file=Path(str(raw_global.get("log_file", "logs/auto_wifi.log"))),
        log_max_bytes=int(raw_global.get("log_max_bytes", 5_242_880)),
        log_backup_count=int(raw_global.get("log_backup_count", 3)),
        lock_file=Path(str(raw_global.get("lock_file", "logs/portal_keeper.lock"))),
        primary_probe=_parse_probe_endpoint(raw_probes["primary"]),
        fallback_probe=_parse_probe_endpoint(raw_probes["fallback"]),
    )

    raw_profiles = raw_data.get("profiles", {})
    profiles: list[ProfileConfig] = []
    for name, item in raw_profiles.items():
        cooldown = max(min_cooldown, int(item.get("cooldown_seconds", min_cooldown)))
        profiles.append(
            ProfileConfig(
                name=str(name),
                enabled=bool(item.get("enabled", True)),
                ssids=tuple(str(s) for s in item.get("ssids", [])),
                portal_url=str(item["portal_url"]),
                strategy=str(item.get("strategy", name)),
                execution_mode=str(item.get("execution_mode", "http_then_browser")),
                cooldown_seconds=cooldown,
                timeout_seconds=float(item.get("timeout_seconds", 15.0)),
                http=dict(item.get("http", {}) or {}),
                browser=dict(item.get("browser", {}) or {}),
            )
        )

    return AppConfig(global_cfg=global_cfg, profiles=tuple(profiles))
