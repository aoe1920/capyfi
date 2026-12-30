from __future__ import annotations

import json
import re
import time
from typing import Any
from urllib.parse import urlencode, urljoin, urlsplit

import httpx
from bs4 import BeautifulSoup

from core.probe import _extract_html_redirect
from core.profiles.base import AuthResult, PortalStrategy

_AWING_URL_RE = re.compile(r'https?://[^\s"\'<>]*awingconnect\.vn[^\s"\'<>]*', re.IGNORECASE)
_WIFI_INFO_OBJ_RE = re.compile(r'const\s+wifiInfo\s*=\s*(\{.*?\})', re.DOTALL)
_JS_KV_RE = re.compile(r'["\']?([a-zA-Z0-9_-]+)["\']?\s*:\s*["\']([^"\']*)["\']')
_KV_RE = re.compile(r'([a-zA-Z_-]+)\s*[:=]\s*["\']?([^"\';\s,}]+)["\']?')


def _build_awing_url_from_params(
    params: dict[str, str],
    base_url: str,
    default_serial: str | None = None,
) -> str | None:
    lowered = {k.lower(): v for k, v in params.items() if v}
    serial = (
        lowered.get("serial")
        or lowered.get("ap_mac")
        or lowered.get("ap-mac")
        or lowered.get("nasid")
        or lowered.get("nas-id")
        or default_serial
        or lowered.get("identity")
    )
    mac = lowered.get("client_mac") or lowered.get("mac")
    ip = lowered.get("client_ip") or lowered.get("ip")
    if not (serial or (mac and ip)):
        return None

    parsed_base = urlsplit(base_url)
    default_login = f"{parsed_base.scheme}://{parsed_base.netloc}/login" if parsed_base.scheme and parsed_base.netloc else base_url
    query: dict[str, str] = {}
    if serial:
        query["serial"] = serial
    if mac:
        query["client_mac"] = mac
    if ip:
        query["client_ip"] = ip
    userurl = lowered.get("userurl") or lowered.get("link-orig") or lowered.get("dst") or "http://www.msftconnecttest.com/redirect"
    login_url = lowered.get("login_url") or lowered.get("link-login-only") or default_login
    query["userurl"] = userurl
    query["login_url"] = login_url
    return f"http://v1.awingconnect.vn/login?{urlencode(query)}"


def _extract_awing_redirect_url(
    html: str,
    base_url: str,
    default_serial: str | None = None,
) -> str | None:
    direct = _AWING_URL_RE.search(html or "")
    if direct:
        return direct.group(0).replace("&amp;", "&")

    wifi_info_match = _WIFI_INFO_OBJ_RE.search(html or "")
    if wifi_info_match:
        js_pairs = dict(_JS_KV_RE.findall(wifi_info_match.group(1)))
        candidate = _build_awing_url_from_params(js_pairs, base_url, default_serial=default_serial)
        if candidate:
            return candidate

    soup = BeautifulSoup(html or "", "html.parser")
    wifi_divs = [div for div in soup.find_all("div") if str(div.get("id") or "").lower().startswith("wi")]
    for div in wifi_divs:
        attrs = {k.removeprefix("data-"): str(v) for k, v in div.attrs.items() if k.startswith("data-")}
        candidate = _build_awing_url_from_params(attrs, base_url, default_serial=default_serial)
        if candidate:
            return candidate
        text = div.get_text(" ", strip=True)
        if text:
            try:
                data = json.loads(text)
                if isinstance(data, dict):
                    candidate = _build_awing_url_from_params(
                        {str(k): str(v) for k, v in data.items()},
                        base_url,
                        default_serial=default_serial,
                    )
                    if candidate:
                        return candidate
            except json.JSONDecodeError:
                kv = dict(_KV_RE.findall(text))
                candidate = _build_awing_url_from_params(kv, base_url, default_serial=default_serial)
                if candidate:
                    return candidate

    return None


class KtxAwingStrategy(PortalStrategy):
    def _follow_html_redirects(
        self,
        client: httpx.Client,
        start_url: str,
        max_hops: int = 3,
    ) -> tuple[httpx.Response | None, AuthResult | None]:
        default_serial = str(self.profile.http.get("default_serial") or "").strip() or None
        current_url = start_url
        for _ in range(max_hops + 1):
            try:
                resp = client.get(current_url, follow_redirects=True)
            except httpx.HTTPError as exc:
                return None, AuthResult(
                    success=False,
                    mode="http",
                    http_status=None,
                    detail=f"GET failed: {exc}",
                    redirect_url=current_url,
                )

            if resp.status_code >= 400:
                return None, AuthResult(
                    success=False,
                    mode="http",
                    http_status=resp.status_code,
                    detail=f"GET returned HTTP {resp.status_code}",
                    redirect_url=str(resp.url),
                )

            body_text = resp.text or ""
            next_url = _extract_html_redirect(body_text, str(resp.url))
            if not next_url and "awingconnect.vn" not in str(resp.url).lower():
                next_url = _extract_awing_redirect_url(body_text, str(resp.url), default_serial=default_serial)
            if not next_url or next_url == str(resp.url):
                return resp, None
            current_url = next_url

        return resp, None

    def _fetch_awing_campaign_form(
        self,
        client: httpx.Client,
        page_url: str,
        csrf_names: list[str],
    ) -> tuple[Any | None, str | None]:
        parsed_url = urlsplit(page_url)
        if not parsed_url.scheme or not parsed_url.netloc:
            return None, None
        origin = f"{parsed_url.scheme}://{parsed_url.netloc}"
        headers = {"Referer": page_url, "X-Requested-With": "XMLHttpRequest"}

        try:
            verify_resp = client.post(urljoin(origin, "/Home/VerifyUrl"), headers=headers, follow_redirects=True)
        except httpx.HTTPError as exc:
            return None, f"VerifyUrl failed: {exc}"
        if verify_resp.status_code >= 400:
            return None, f"VerifyUrl HTTP {verify_resp.status_code}"

        try:
            dto = verify_resp.json()
        except ValueError:
            return None, f"VerifyUrl non-JSON response (HTTP {verify_resp.status_code})"
        if not isinstance(dto, dict):
            return None, "VerifyUrl returned unexpected payload"

        def _extract_authen_form(dto_obj: Any) -> Any | None:
            if not isinstance(dto_obj, dict):
                return None
            ctx_obj = dto_obj.get("captiveContext")
            if not isinstance(ctx_obj, dict):
                return None
            authen_html = str(ctx_obj.get("contentAuthenForm") or "")
            if authen_html:
                found = self.parse_html_form(authen_html, page_url, csrf_names)
                if found is not None:
                    return found
            cd_obj = ctx_obj.get("campaignData")
            if isinstance(cd_obj, dict):
                login_html_val = str(cd_obj.get("loginHtml") or "")
                if login_html_val:
                    return self.parse_html_form(login_html_val, page_url, csrf_names)
            return None

        captive_dto = {
            "token": dto.get("token"),
            "captiveContext": dto.get("captiveContext"),
        }
        direct_form = _extract_authen_form(captive_dto)
        if direct_form is not None:
            return direct_form, None

        try:
            customer_resp = client.post(
                urljoin(origin, "/Content/GetCustomer"),
                json=captive_dto,
                headers=headers,
                follow_redirects=True,
            )
            if customer_resp.status_code < 400:
                customer_dto = customer_resp.json()
                if isinstance(customer_dto, dict) and "captiveContext" in customer_dto:
                    captive_dto = {
                        "token": customer_dto.get("token", captive_dto.get("token")),
                        "captiveContext": customer_dto.get("captiveContext"),
                    }
                    customer_form = _extract_authen_form(captive_dto)
                    if customer_form is not None:
                        return customer_form, None
        except (httpx.HTTPError, ValueError):
            pass

        customer = None
        if isinstance(captive_dto.get("captiveContext"), dict):
            customer = captive_dto["captiveContext"].get("customer")
        if customer is None:
            customer = {}

        campaign_payload = {
            "captiveContextDTO": captive_dto,
            "updateCustomerFlag": False,
            "customer": customer,
        }
        try:
            campaign_resp = client.post(
                urljoin(origin, "/Content/GetCampaignHtml"),
                json=campaign_payload,
                headers=headers,
                follow_redirects=True,
            )
        except httpx.HTTPError as exc:
            return None, f"GetCampaignHtml failed: {exc}"
        if campaign_resp.status_code >= 400:
            err_body = " ".join((campaign_resp.text or "").split())[:240]
            return None, f"GetCampaignHtml HTTP {campaign_resp.status_code} ({err_body})"

        try:
            campaign_data = campaign_resp.json()
        except ValueError:
            return None, f"GetCampaignHtml non-JSON response (HTTP {campaign_resp.status_code})"

        parsed_form = _extract_authen_form(campaign_data)
        if parsed_form is None:
            keys: list[str] = []
            if isinstance(campaign_data, dict) and isinstance(campaign_data.get("captiveContext"), dict):
                keys = list(campaign_data["captiveContext"].keys())[:20]
            return None, f"No <form> found in contentAuthenForm or loginHtml (keys={keys})"
        return parsed_form, None

    def authenticate_http(
        self,
        client: httpx.Client,
        redirect_url: str | None = None,
    ) -> AuthResult:
        target_url = self.resolve_target_url(redirect_url)
        get_resp, err = self._follow_html_redirects(client, target_url)
        if err is not None or get_resp is None:
            return err or AuthResult(
                success=False,
                mode="http",
                http_status=None,
                detail="GET returned empty response",
                redirect_url=target_url,
            )

        http_cfg: dict[str, Any] = self.profile.http
        csrf_names = list(http_cfg.get("csrf_field_names", []))
        parsed = self.parse_html_form(get_resp.text, str(get_resp.url), csrf_names)
        ajax_error: str | None = None
        if parsed is None and "awingconnect.vn" in str(get_resp.url).lower():
            parsed, ajax_error = self._fetch_awing_campaign_form(client, str(get_resp.url), csrf_names)
        if parsed is not None and "awingconnect" in parsed.action_url.lower() and "username" not in parsed.hidden_fields:
            try:
                hop_resp = client.request(
                    parsed.method,
                    parsed.action_url,
                    data=parsed.hidden_fields if parsed.method == "POST" else None,
                    params=parsed.hidden_fields if parsed.method == "GET" else None,
                    follow_redirects=True,
                )
                get_resp = hop_resp
                parsed = self.parse_html_form(get_resp.text, str(get_resp.url), csrf_names)
            except httpx.HTTPError:
                pass

        configured_submit = str(http_cfg.get("submit_url") or "").strip()

        if parsed is None and not configured_submit:
            if ajax_error:
                return AuthResult(
                    success=False,
                    mode="http",
                    http_status=get_resp.status_code,
                    detail=f"Awing AJAX flow failed at {get_resp.url}: {ajax_error}",
                    redirect_url=str(get_resp.url),
                )
            raw_text = get_resp.text or ""
            lower_text = raw_text.lower()
            focus_idx = lower_text.find('<div id="wi')
            if focus_idx == -1:
                focus_idx = lower_text.find("<body")
            tail = raw_text[focus_idx:] if focus_idx != -1 else raw_text
            snippet = " ".join(tail.split())[:800]
            return AuthResult(
                success=False,
                mode="http",
                http_status=get_resp.status_code,
                detail=f"No static HTML form found at {get_resp.url} (body: {snippet})",
                redirect_url=str(get_resp.url),
            )

        countdown = float(http_cfg.get("countdown_seconds", 5.0))
        if countdown > 0:
            time.sleep(countdown)

        submit_url = configured_submit or (parsed.action_url if parsed else str(get_resp.url))
        payload: dict[str, str] = {}
        if parsed is not None:
            payload.update(parsed.hidden_fields)
            payload.update(parsed.csrf_tokens)

        extra_payload = http_cfg.get("extra_payload") or {}
        for key, val in extra_payload.items():
            payload[str(key)] = str(val)

        method = str(http_cfg.get("method") or (parsed.method if parsed else "POST")).upper()
        try:
            if method == "GET":
                post_resp = client.get(submit_url, params=payload, follow_redirects=True)
            else:
                post_resp = client.post(
                    submit_url,
                    data=payload,
                    headers={"Referer": str(get_resp.url)},
                    follow_redirects=True,
                )
        except httpx.HTTPError as exc:
            return AuthResult(
                success=False,
                mode="http",
                http_status=None,
                detail=f"Submit failed: {exc}",
                redirect_url=submit_url,
            )

        ok = 200 <= post_resp.status_code < 400
        return AuthResult(
            success=ok,
            mode="http",
            http_status=post_resp.status_code,
            detail=f"Submitted Awing form to {submit_url}",
            redirect_url=str(post_resp.url),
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
        countdown = float(browser_cfg.get("countdown_seconds", 6.0))
        submit_selector = str(
            browser_cfg.get(
                "submit_selector",
                "button[type='submit'], button:has-text('Continue'), button:has-text('Tiếp tục'), a.btn-continue, #btn-continue",
            )
        )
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

                if countdown > 0:
                    time.sleep(countdown)

                submit_btn = page.locator(submit_selector).first
                submit_btn.wait_for(state="visible", timeout=timeout_ms)
                submit_btn.click()

                if post_submit_wait > 0:
                    time.sleep(post_submit_wait)

                return AuthResult(
                    success=True,
                    mode="browser",
                    http_status=status,
                    detail="Completed Awing countdown and click in headless browser",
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
