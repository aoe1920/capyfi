from __future__ import annotations

import time
from dataclasses import dataclass

import httpx

from core.config import ProfileConfig
from core.probe import ConnectivityProbe, ProbeResult
from core.profiles import AuthResult, build_strategy


@dataclass(frozen=True, slots=True)
class ExecutionReport:
    verified_online: bool
    auth_result: AuthResult
    post_probe: ProbeResult | None
    recovery_latency_ms: float


class DualModeExecutor:
    def __init__(
        self,
        probe: ConnectivityProbe,
        *,
        post_submit_retries: int = 3,
        post_submit_delay_seconds: float = 1.0,
    ) -> None:
        self._probe = probe
        self._post_submit_retries = max(1, int(post_submit_retries))
        self._post_submit_delay_seconds = max(0.0, float(post_submit_delay_seconds))

    def _verify_online(self) -> ProbeResult:
        last_probe = self._probe.check()
        for _ in range(self._post_submit_retries - 1):
            if last_probe.online:
                return last_probe
            if self._post_submit_delay_seconds > 0:
                time.sleep(self._post_submit_delay_seconds)
            last_probe = self._probe.check()
        return last_probe

    def execute(
        self,
        profile: ProfileConfig,
        redirect_url: str | None = None,
        *,
        force_browser: bool = False,
        verify_connectivity: bool = True,
    ) -> ExecutionReport:
        started = time.perf_counter()
        strategy = build_strategy(profile)
        mode = "browser_only" if force_browser else profile.execution_mode

        http_result: AuthResult | None = None
        last_result = AuthResult(
            success=False,
            mode="none",
            http_status=None,
            detail="No execution mode ran",
        )

        if mode in ("http_only", "http_then_browser"):
            with httpx.Client(
                timeout=profile.timeout_seconds,
                headers={"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) PortalKeeper/0.1"},
            ) as client:
                http_result = strategy.authenticate_http(client, redirect_url=redirect_url)
                last_result = http_result

            if last_result.success:
                if not verify_connectivity:
                    elapsed_ms = (time.perf_counter() - started) * 1000.0
                    return ExecutionReport(
                        verified_online=True,
                        auth_result=last_result,
                        post_probe=None,
                        recovery_latency_ms=elapsed_ms,
                    )
                post_probe = self._verify_online()
                if post_probe.online:
                    elapsed_ms = (time.perf_counter() - started) * 1000.0
                    return ExecutionReport(
                        verified_online=True,
                        auth_result=last_result,
                        post_probe=post_probe,
                        recovery_latency_ms=elapsed_ms,
                    )

        if mode in ("browser_only", "http_then_browser"):
            browser_result = strategy.authenticate_browser(redirect_url=redirect_url)
            if browser_result.success:
                last_result = browser_result
                if not verify_connectivity:
                    elapsed_ms = (time.perf_counter() - started) * 1000.0
                    return ExecutionReport(
                        verified_online=True,
                        auth_result=last_result,
                        post_probe=None,
                        recovery_latency_ms=elapsed_ms,
                    )
                post_probe = self._verify_online()
                elapsed_ms = (time.perf_counter() - started) * 1000.0
                return ExecutionReport(
                    verified_online=post_probe.online,
                    auth_result=last_result,
                    post_probe=post_probe,
                    recovery_latency_ms=elapsed_ms,
                )
            if http_result is not None:
                http_tag = "http_info" if http_result.success else "http_error"
                last_result = AuthResult(
                    success=False,
                    mode=browser_result.mode,
                    http_status=browser_result.http_status if browser_result.http_status is not None else http_result.http_status,
                    detail=f"{browser_result.detail} | {http_tag}: {http_result.detail}",
                    redirect_url=http_result.redirect_url or browser_result.redirect_url,
                )
            else:
                last_result = browser_result

        elapsed_ms = (time.perf_counter() - started) * 1000.0
        return ExecutionReport(
            verified_online=False,
            auth_result=last_result,
            post_probe=None,
            recovery_latency_ms=elapsed_ms,
        )
