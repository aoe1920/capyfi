from __future__ import annotations

import time
from typing import Any
from urllib.parse import urljoin, urlsplit

import httpx

from core.profiles.base import AuthResult, PortalStrategy


class HcmusWifiStrategy(PortalStrategy):
    def _resolve_logon_url(self, target_url: str) -> str:
        http_cfg: dict[str, Any] = self.profile.http
        configured = str(http_cfg.get("submit_url") or "").strip()
        if configured:
            return configured
        parsed = urlsplit(target_url)
        origin = f"{parsed.scheme}://{parsed.netloc}" if parsed.scheme and parsed.netloc else target_url
        logon_path = str(http_cfg.get("logon_path") or "/api/captiveportal/access/logon/")
        return urljoin(origin, logon_path)

    def authenticate_http(
        self,
        client: httpx.Client,
        redirect_url: str | None = None,
    ) -> AuthResult:
        target_url = self.resolve_target_url(redirect_url)
        logon_url = self._resolve_logon_url(target_url)
        http_cfg: dict[str, Any] = self.profile.http
        extra_payload = http_cfg.get("extra_payload") or {}
        payload = {str(key): str(val) for key, val in extra_payload.items()}
        payload.setdefault("user", "")
        payload.setdefault("password", "")

        try:
            resp = client.post(
                logon_url,
                data=payload,
                headers={
                    "Referer": target_url,
                    "X-Requested-With": "XMLHttpRequest",
                },
                follow_redirects=True,
            )
        except httpx.HTTPError as exc:
            return AuthResult(
                success=False,
                mode="http",
                http_status=None,
                detail=f"OPNsense logon POST failed: {exc}",
                redirect_url=logon_url,
            )

        client_state: str | None = None
        try:
            data = resp.json()
            if isinstance(data, dict):
                client_state = str(data.get("clientState") or "").upper()
        except ValueError:
            pass

        if resp.status_code == 200 and client_state == "AUTHORIZED":
            return AuthResult(
                success=True,
                mode="http",
                http_status=resp.status_code,
                detail=f"OPNsense clientState=AUTHORIZED via {logon_url}",
                redirect_url=str(resp.url),
            )

        return AuthResult(
            success=False,
            mode="http",
            http_status=resp.status_code,
            detail=f"OPNsense logon returned HTTP {resp.status_code}, clientState={client_state}",
            redirect_url=str(resp.url),
        )

    def authenticate_browser(
        self,
        redirect_url: str | None = None,
    ) -> AuthResult:
        try:
            from playwright.sync_api import sync_playwright
        except ImportError:
            return AuthResult(
                success=False,
                mode="browser",
                http_status=None,
                detail="Playwright is not installed; run pip install playwright && playwright install chromium",
            )

        browser_cfg: dict[str, Any] = self.profile.browser
        checkbox_selector = str(browser_cfg.get("checkbox_selector", "#termsCheckboxCustomAnon"))
        submit_selector = str(browser_cfg.get("submit_selector", "#signin_anon"))
        wait_before_submit = float(browser_cfg.get("wait_before_submit_seconds", 0.5))
        post_submit_wait = float(browser_cfg.get("post_submit_wait_seconds", 3.0))
        timeout_ms = int(self.profile.timeout_seconds * 1000)

        target_url = self.resolve_target_url(redirect_url)
        with sync_playwright() as p:
            browser = p.chromium.launch(headless=True)
            try:
                page = browser.new_page()
                page.set_default_timeout(timeout_ms)
                response = page.goto(target_url, wait_until="domcontentloaded")
                status = response.status if response else None

                checkbox = page.locator(checkbox_selector).first
                checkbox.wait_for(state="visible", timeout=timeout_ms)
                checkbox.click()

                if wait_before_submit > 0:
                    time.sleep(wait_before_submit)

                submit_btn = page.locator(submit_selector).first
                submit_btn.click()

                if post_submit_wait > 0:
                    time.sleep(post_submit_wait)

                return AuthResult(
                    success=True,
                    mode="browser",
                    http_status=status,
                    detail="Completed HCMUS OPNsense consent in headless browser",
                    redirect_url=page.url,
                )
            except Exception as exc:
                return AuthResult(
                    success=False,
                    mode="browser",
                    http_status=None,
                    detail=f"Browser flow failed: {exc}",
                    redirect_url=target_url,
                )
            finally:
                browser.close()
