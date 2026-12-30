from __future__ import annotations

import re
from dataclasses import dataclass

import httpx

APP_VERSION = "0.1.0"
DEFAULT_UPDATE_REPO = "aoe1920/portal-keeper"

_VERSION_PART_RE = re.compile(r"\d+")


@dataclass(frozen=True, slots=True)
class UpdateInfo:
    latest_version: str
    release_url: str


def parse_version_tuple(raw: str) -> tuple[int, ...]:
    nums = _VERSION_PART_RE.findall(raw or "")
    return tuple(int(n) for n in nums[:4])


def is_newer_version(current: str, candidate: str) -> bool:
    cur = parse_version_tuple(current)
    cand = parse_version_tuple(candidate)
    if not cand:
        return False
    width = max(len(cur), len(cand))
    cur_padded = cur + (0,) * (width - len(cur))
    cand_padded = cand + (0,) * (width - len(cand))
    return cand_padded > cur_padded


def check_latest_release(
    current_version: str = APP_VERSION,
    repo: str = DEFAULT_UPDATE_REPO,
    timeout_seconds: float = 4.0,
) -> UpdateInfo | None:
    api_url = f"https://api.github.com/repos/{repo}/releases/latest"
    try:
        resp = httpx.get(
            api_url,
            headers={"Accept": "application/vnd.github+json", "User-Agent": f"PortalKeeper/{current_version}"},
            timeout=timeout_seconds,
            follow_redirects=True,
        )
        if resp.status_code != 200:
            return None
        data = resp.json()
    except (httpx.HTTPError, ValueError):
        return None

    if not isinstance(data, dict):
        return None
    tag = str(data.get("tag_name") or "").strip()
    html_url = str(data.get("html_url") or f"https://github.com/{repo}/releases/latest").strip()
    if not is_newer_version(current_version, tag):
        return None
    return UpdateInfo(latest_version=tag.lstrip("vV") or tag, release_url=html_url)
