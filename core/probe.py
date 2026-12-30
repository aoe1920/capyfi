from __future__ import annotations

import re
import time
from dataclasses import dataclass
from urllib.parse import urljoin

import httpx

from core.config import GlobalConfig, ProbeEndpointConfig

_META_REFRESH_RE = re.compile(
    r'<meta[^>]+http-equiv=["\']?refresh["\']?[^>]+content=["\']?\d+\s*;\s*url=([^"\'>\s]+)',
    re.IGNORECASE,
)
_JS_LOCATION_RE = re.compile(
    r'(?:window\.)?location(?:\.href\s*=|\s*=|\.(?:replace|assign)\s*\()\s*["\']([^"\']+)["\']',
    re.IGNORECASE,
)


@dataclass(frozen=True, slots=True)
class ProbeResult:
    online: bool
    captive_detected: bool
    redirect_url: str | None
    http_status: int | None
    endpoint_used: str
    latency_ms: float
    reason: str


def _extract_html_redirect(body: str, base_url: str) -> str | None:
    meta_match = _META_REFRESH_RE.search(body)
    if meta_match:
        return urljoin(base_url, meta_match.group(1).strip())
    js_match = _JS_LOCATION_RE.search(body)
    if js_match:
        return urljoin(base_url, js_match.group(1).strip())
    return None


def _probe_single_endpoint(
    client: httpx.Client,
    endpoint: ProbeEndpointConfig,
) -> ProbeResult:
    started = time.perf_counter()
    try:
        response = client.get(endpoint.url)
    except httpx.HTTPError as exc:
        elapsed_ms = (time.perf_counter() - started) * 1000.0
        return ProbeResult(
            online=False,
            captive_detected=False,
            redirect_url=None,
            http_status=None,
            endpoint_used=endpoint.url,
            latency_ms=elapsed_ms,
            reason=f"network_error: {exc.__class__.__name__}",
        )

    elapsed_ms = (time.perf_counter() - started) * 1000.0
    status = response.status_code

    if status in (301, 302, 303, 307, 308):
        location = response.headers.get("location")
        redirect_target = urljoin(endpoint.url, location) if location else None
        return ProbeResult(
            online=False,
            captive_detected=True,
            redirect_url=redirect_target,
            http_status=status,
            endpoint_used=endpoint.url,
            latency_ms=elapsed_ms,
            reason="http_redirect_captive",
        )

    if status == endpoint.expected_status:
        if endpoint.expected_body is None:
            return ProbeResult(
                online=True,
                captive_detected=False,
                redirect_url=None,
                http_status=status,
                endpoint_used=endpoint.url,
                latency_ms=elapsed_ms,
                reason="ok",
            )
        body_text = response.text or ""
        if endpoint.expected_body in body_text:
            return ProbeResult(
                online=True,
                captive_detected=False,
                redirect_url=None,
                http_status=status,
                endpoint_used=endpoint.url,
                latency_ms=elapsed_ms,
                reason="ok",
            )
        html_redirect = _extract_html_redirect(body_text, endpoint.url)
        return ProbeResult(
            online=False,
            captive_detected=True,
            redirect_url=html_redirect,
            http_status=status,
            endpoint_used=endpoint.url,
            latency_ms=elapsed_ms,
            reason="unexpected_body_captive",
        )

    if status == 200 and endpoint.expected_status == 204:
        html_redirect = _extract_html_redirect(response.text or "", endpoint.url)
        return ProbeResult(
            online=False,
            captive_detected=True,
            redirect_url=html_redirect,
            http_status=status,
            endpoint_used=endpoint.url,
            latency_ms=elapsed_ms,
            reason="intercepted_200_captive",
        )

    return ProbeResult(
        online=False,
        captive_detected=False,
        redirect_url=None,
        http_status=status,
        endpoint_used=endpoint.url,
        latency_ms=elapsed_ms,
        reason=f"unexpected_status_{status}",
    )


class ConnectivityProbe:
    def __init__(self, global_cfg: GlobalConfig, client: httpx.Client | None = None) -> None:
        self._cfg = global_cfg
        self._external_client = client
        self._owned_client: httpx.Client | None = None

    def _get_client(self) -> httpx.Client:
        if self._external_client is not None:
            return self._external_client
        if self._owned_client is None or self._owned_client.is_closed:
            self._owned_client = httpx.Client(
                timeout=self._cfg.probe_timeout_seconds,
                follow_redirects=False,
                headers={"User-Agent": "PortalKeeper/0.1"},
            )
        return self._owned_client

    def close(self) -> None:
        if self._owned_client is not None and not self._owned_client.is_closed:
            self._owned_client.close()
        self._owned_client = None

    def check(self) -> ProbeResult:
        return self._run_checks(self._get_client())

    def _run_checks(self, client: httpx.Client) -> ProbeResult:
        primary_result = _probe_single_endpoint(client, self._cfg.primary_probe)
        if primary_result.online:
            return primary_result

        fallback_result = _probe_single_endpoint(client, self._cfg.fallback_probe)
        if fallback_result.online:
            return fallback_result

        if primary_result.captive_detected:
            return primary_result
        if fallback_result.captive_detected:
            return fallback_result
        return primary_result
