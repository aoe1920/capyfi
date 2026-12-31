from __future__ import annotations

import argparse
import logging
import signal
import sys
import threading
from pathlib import Path

from adapters import AndroidTermuxAdapter, create_adapter
from adapters.android_termux import WebhookTriggerServer
from core.config import AppConfig, load_config
from core.executor import DualModeExecutor
from core.logger import configure_logger, log_event
from core.probe import ConnectivityProbe
from core.rate_limiter import RateLimiter


class PortalKeeperService:
    def __init__(
        self,
        config: AppConfig,
        logger: logging.Logger,
        *,
        platform_override: str | None = None,
        ssid_override: str | None = None,
        force_browser: bool = False,
        dry_run: bool = False,
    ) -> None:
        self.config = config
        self.logger = logger
        self.force_browser = force_browser
        self.dry_run = dry_run
        self.adapter = create_adapter(
            lock_file=config.global_cfg.lock_file,
            platform_override=platform_override,
            ssid_override=ssid_override,
        )
        self.probe = ConnectivityProbe(config.global_cfg)
        self.executor = DualModeExecutor(self.probe)
        self.rate_limiter = RateLimiter(
            min_cooldown_seconds=config.global_cfg.min_cooldown_seconds,
            max_backoff_seconds=config.global_cfg.max_backoff_seconds,
            backoff_multiplier=config.global_cfg.backoff_multiplier,
        )
        self._cycle_lock = threading.Lock()
        self.enabled_profiles: set[str] = {p.name for p in config.profiles if p.enabled}
        self._last_outcome: str | None = None

    def _reset_backoffs(self) -> None:
        for profile in self.config.profiles:
            state = self.rate_limiter.get_state(profile.name)
            if state is not None and state.consecutive_failures > 0:
                self.rate_limiter.record_success(profile.name)

    def _should_log_outcome(self, outcome: str, trigger_reason: str) -> bool:
        return (
            self._last_outcome != outcome
            or trigger_reason in ("cli_once", "tray_manual", "tray_resume")
        )

    def run_cycle(self, trigger_reason: str = "poll", ssid_hint: str | None = None) -> dict[str, object]:
        with self._cycle_lock:
            if ssid_hint and isinstance(self.adapter, AndroidTermuxAdapter):
                self.adapter.set_cached_ssid(ssid_hint)

            probe_result = self.probe.check()
            if probe_result.online:
                self._reset_backoffs()
                should_log = self._should_log_outcome("online", trigger_reason)
                self._last_outcome = "online"
                if should_log:
                    log_event(
                        self.logger,
                        "Internet connectivity healthy",
                        ssid=ssid_hint,
                        trigger_reason=trigger_reason,
                        http_status=probe_result.http_status,
                        recovery_latency_ms=probe_result.latency_ms,
                        outcome="online",
                    )
                result_payload: dict[str, object] = {"status": "online"}
                if ssid_hint:
                    result_payload["ssid"] = ssid_hint
                return result_payload

            net_state = self.adapter.get_network_state()
            active_ssid = ssid_hint or net_state.ssid
            if not active_ssid:
                should_log = self._should_log_outcome("no_wifi", trigger_reason)
                self._last_outcome = "no_wifi"
                if should_log:
                    log_event(
                        self.logger,
                        "No active Wi-Fi SSID detected; skipping reconnect",
                        trigger_reason=trigger_reason,
                        http_status=probe_result.http_status,
                        outcome="no_wifi",
                    )
                return {"status": "no_wifi"}

            profile = self.config.match_profile(active_ssid)
            if profile is None:
                should_log = self._should_log_outcome("unmanaged_ssid", trigger_reason)
                self._last_outcome = "unmanaged_ssid"
                if should_log:
                    log_event(
                        self.logger,
                        "Connected SSID has no matching captive profile",
                        ssid=active_ssid,
                        trigger_reason=trigger_reason,
                        outcome="unmanaged_ssid",
                    )
                return {"status": "unmanaged_ssid", "ssid": active_ssid}

            if profile.name not in self.enabled_profiles:
                should_log = self._should_log_outcome("profile_paused", trigger_reason)
                self._last_outcome = "profile_paused"
                if should_log:
                    log_event(
                        self.logger,
                        "Matched profile is paused",
                        ssid=active_ssid,
                        profile=profile.name,
                        trigger_reason=trigger_reason,
                        outcome="profile_paused",
                    )
                return {"status": "profile_paused", "ssid": active_ssid, "profile": profile.name}

            bypass_cooldown = trigger_reason in ("tray_manual", "tray_resume")
            allowed, wait_seconds = self.rate_limiter.can_attempt(
                profile.name,
                cooldown_override=profile.cooldown_seconds,
            )
            if not allowed and not bypass_cooldown:
                should_log = self._should_log_outcome("rate_limited", trigger_reason)
                self._last_outcome = "rate_limited"
                if should_log:
                    log_event(
                        self.logger,
                        f"Rate-limited; next attempt in {wait_seconds:.1f}s",
                        ssid=active_ssid,
                        profile=profile.name,
                        trigger_reason=trigger_reason,
                        http_status=probe_result.http_status,
                        outcome="rate_limited",
                    )
                return {
                    "status": "rate_limited",
                    "ssid": active_ssid,
                    "profile": profile.name,
                    "retry_after_seconds": round(wait_seconds, 1),
                }

            if self.dry_run:
                self._last_outcome = "dry_run_captive"
                log_event(
                    self.logger,
                    "Dry-run mode: captive portal detected, skipping execution",
                    ssid=active_ssid,
                    profile=profile.name,
                    trigger_reason=trigger_reason,
                    http_status=probe_result.http_status,
                    outcome="dry_run_captive",
                )
                return {"status": "dry_run_captive", "ssid": active_ssid, "profile": profile.name}

            report = self.executor.execute(
                profile,
                redirect_url=probe_result.redirect_url,
                force_browser=self.force_browser,
            )

            if report.verified_online:
                self.rate_limiter.record_success(profile.name)
                self._last_outcome = "reconnected"
                log_event(
                    self.logger,
                    "Captive portal re-authentication succeeded",
                    ssid=active_ssid,
                    profile=profile.name,
                    trigger_reason=trigger_reason,
                    http_status=report.auth_result.http_status,
                    recovery_latency_ms=report.recovery_latency_ms,
                    mode=report.auth_result.mode,
                    outcome="reconnected",
                )
                return {
                    "status": "reconnected",
                    "ssid": active_ssid,
                    "profile": profile.name,
                    "mode": report.auth_result.mode,
                }

            backoff_delay = self.rate_limiter.record_failure(
                profile.name,
                cooldown_override=profile.cooldown_seconds,
            )
            self._last_outcome = "failed"
            log_event(
                self.logger,
                f"Re-authentication failed ({report.auth_result.detail}); backoff {backoff_delay:.0f}s",
                level=logging.WARNING,
                ssid=active_ssid,
                profile=profile.name,
                trigger_reason=trigger_reason,
                http_status=report.auth_result.http_status,
                recovery_latency_ms=report.recovery_latency_ms,
                mode=report.auth_result.mode,
                outcome="failed",
            )
            return {
                "status": "failed",
                "ssid": active_ssid,
                "profile": profile.name,
                "detail": report.auth_result.detail,
                "backoff_seconds": backoff_delay,
            }


def get_app_root() -> Path:
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().parent
    return Path(__file__).resolve().parent


def _resolve_runtime_path(raw_path: Path, app_root: Path) -> Path:
    if raw_path.is_absolute():
        return raw_path
    return app_root / raw_path


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Captive Portal Auto-Reconnect Utility")
    parser.add_argument("--config", default="config/profiles.yaml", help="Path to profiles YAML")
    parser.add_argument("--once", action="store_true", help="Run a single connectivity check cycle and exit")
    parser.add_argument("--daemon", action="store_true", help="Run continuously in background polling mode")
    parser.add_argument("--tray", action="store_true", help="Run with Windows system tray icon")
    parser.add_argument("--webhook", action="store_true", help="Start local Termux/MacroDroid HTTP trigger")
    parser.add_argument("--webhook-port", type=int, default=8765, help="Localhost port for webhook server")
    parser.add_argument("--platform", choices=["windows", "termux"], default=None, help="Force platform adapter")
    parser.add_argument("--ssid", default=None, help="Override detected Wi-Fi SSID")
    parser.add_argument("--force-browser", action="store_true", help="Skip HTTP mode and use Playwright")
    parser.add_argument("--dry-run", action="store_true", help="Probe only without submitting portal forms")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    app_root = get_app_root()
    config_path = _resolve_runtime_path(Path(args.config), app_root)
    config = load_config(config_path)
    log_path = _resolve_runtime_path(config.global_cfg.log_file, app_root)
    lock_path = _resolve_runtime_path(config.global_cfg.lock_file, app_root)
    logger = configure_logger(
        log_file=log_path,
        max_bytes=config.global_cfg.log_max_bytes,
        backup_count=config.global_cfg.log_backup_count,
    )

    service = PortalKeeperService(
        config,
        logger,
        platform_override=args.platform,
        ssid_override=args.ssid,
        force_browser=args.force_browser,
        dry_run=args.dry_run,
    )
    service.adapter = create_adapter(
        lock_file=lock_path,
        platform_override=args.platform,
        ssid_override=args.ssid,
    )

    if not service.adapter.acquire_lock():
        log_event(logger, "Another PortalKeeper instance is already running", level=logging.WARNING, outcome="locked")
        return 1

    stop_event = threading.Event()
    webhook_server: WebhookTriggerServer | None = None

    def handle_signal(signum: int, frame: object) -> None:
        stop_event.set()

    signal.signal(signal.SIGINT, handle_signal)
    if hasattr(signal, "SIGTERM"):
        signal.signal(signal.SIGTERM, handle_signal)

    try:
        if args.webhook:
            webhook_server = WebhookTriggerServer(
                host="127.0.0.1",
                port=args.webhook_port,
                on_trigger=lambda ssid, reason: service.run_cycle(trigger_reason=reason, ssid_hint=ssid),
            )
            bound_port = webhook_server.start()
            log_event(logger, f"Webhook trigger listening on http://127.0.0.1:{bound_port}/trigger", outcome="webhook_started")

        use_tray = args.tray or (
            getattr(sys, "frozen", False) and not args.once and not args.daemon and not args.webhook
        )
        if use_tray:
            from adapters.tray import TrayController

            TrayController(
                service,
                base_icon_path=app_root / "assets" / "tray_icon.png",
                config_path=config_path,
            ).run()
            return 0

        if args.once or (not args.daemon and not args.webhook):
            service.run_cycle(trigger_reason="cli_once")
            return 0

        poll_interval = config.global_cfg.poll_interval_seconds
        while not stop_event.is_set():
            if args.daemon:
                service.run_cycle(trigger_reason="daemon_poll")
            stop_event.wait(timeout=poll_interval)
        return 0
    finally:
        if webhook_server is not None:
            webhook_server.stop()
        service.probe.close()
        service.adapter.release_lock()


if __name__ == "__main__":
    sys.exit(main())
