from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass
from urllib.parse import urljoin

import httpx
from bs4 import BeautifulSoup

from core.config import ProfileConfig


@dataclass(frozen=True, slots=True)
class AuthResult:
    success: bool
    mode: str
    http_status: int | None
    detail: str
    redirect_url: str | None = None


@dataclass(frozen=True, slots=True)
class ParsedForm:
    action_url: str
    method: str
    hidden_fields: dict[str, str]
    csrf_tokens: dict[str, str]
    checkbox_name: str | None
    checkbox_value: str | None


class PortalStrategy(ABC):
    def __init__(self, profile: ProfileConfig) -> None:
        self.profile = profile

    @abstractmethod
    def authenticate_http(
        self,
        client: httpx.Client,
        redirect_url: str | None = None,
    ) -> AuthResult:
        raise NotImplementedError

    @abstractmethod
    def authenticate_browser(
        self,
        redirect_url: str | None = None,
    ) -> AuthResult:
        raise NotImplementedError

    def resolve_target_url(self, redirect_url: str | None) -> str:
        if redirect_url and redirect_url.startswith(("http://", "https://")):
            return redirect_url
        return self.profile.portal_url

    def parse_html_form(
        self,
        html: str,
        base_url: str,
        csrf_field_names: list[str] | None = None,
    ) -> ParsedForm | None:
        soup = BeautifulSoup(html, "html.parser")
        form = soup.find("form")
        if form is None:
            return None

        raw_action = str(form.get("action") or "").strip()
        action_url = urljoin(base_url, raw_action) if raw_action else base_url
        method = str(form.get("method") or "POST").strip().upper()

        hidden_fields: dict[str, str] = {}
        csrf_tokens: dict[str, str] = {}
        csrf_candidates = {name.lower() for name in (csrf_field_names or [])}
        checkbox_name: str | None = None
        checkbox_value: str | None = None

        for inp in form.find_all("input"):
            input_type = str(inp.get("type") or "text").strip().lower()
            name = str(inp.get("name") or "").strip()
            if not name:
                continue
            value = str(inp.get("value") or "")

            if input_type == "hidden":
                hidden_fields[name] = value
                if name.lower() in csrf_candidates or "csrf" in name.lower() or "token" in name.lower():
                    csrf_tokens[name] = value
            elif input_type == "checkbox" and checkbox_name is None:
                checkbox_name = name
                checkbox_value = value or "on"

        meta_csrf = soup.find("meta", attrs={"name": "csrf-token"})
        if meta_csrf and meta_csrf.get("content"):
            csrf_tokens.setdefault("_token", str(meta_csrf["content"]))

        return ParsedForm(
            action_url=action_url,
            method=method,
            hidden_fields=hidden_fields,
            csrf_tokens=csrf_tokens,
            checkbox_name=checkbox_name,
            checkbox_value=checkbox_value,
        )
