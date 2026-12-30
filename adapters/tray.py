from __future__ import annotations

import os
import threading
import webbrowser
from datetime import datetime
from pathlib import Path
from typing import Callable

from PIL import Image, ImageDraw
import pystray
import yaml

from core.logger import log_event
from core.updater import APP_VERSION, UpdateInfo, check_latest_release

PROFILE_LABELS: dict[str, str] = {
    "hcmus_wifi": "HCMUS-STUDENT / HCMUS-PUBLIC",
    "ktx_awing": "Free Wi-MESH - Rescue",
}

STATUS_LABELS: dict[str, str] = {
    "online": "🟢 Đã kết nối",
    "reconnected": "🟢 Đã kết nối lại",
    "reconnecting": "🟡 Đang kết nối lại...",
    "dry_run_captive": "🟡 Phát hiện portal",
    "rate_limited": "🟡 Đang chờ cooldown",
    "failed": "🔴 Lỗi kết nối",
    "no_wifi": "⚪ Chưa kết nối Wi-Fi",
    "unmanaged_ssid": "⚪ Wi-Fi ngoài danh sách",
    "profile_paused": "⏸ Profile đang tạm dừng",
    "paused": "⏸ Đã tạm dừng giám sát",
    "idle": "⚪ Đang khởi động...",
}

STATUS_COLORS: dict[str, tuple[int, int, int, int]] = {
    "online": (34, 197, 94, 255),
    "reconnected": (34, 197, 94, 255),
    "reconnecting": (245, 158, 11, 255),
    "dry_run_captive": (245, 158, 11, 255),
    "rate_limited": (245, 158, 11, 255),
    "failed": (239, 68, 68, 255),
    "no_wifi": (100, 116, 139, 255),
    "unmanaged_ssid": (100, 116, 139, 255),
    "profile_paused": (148, 163, 184, 255),
    "paused": (148, 163, 184, 255),
    "idle": (100, 116, 139, 255),
}


STATUS_ICON_FILES: dict[str, str] = {
    "online": "tray_connected.png",
    "reconnected": "tray_connected.png",
    "reconnecting": "tray_reconnecting.png",
    "dry_run_captive": "tray_reconnecting.png",
    "rate_limited": "tray_reconnecting.png",
    "failed": "tray_error.png",
    "no_wifi": "tray_paused.png",
    "unmanaged_ssid": "tray_paused.png",
    "profile_paused": "tray_paused.png",
    "paused": "tray_paused.png",
    "idle": "tray_paused.png",
}


def render_status_icon(
    status: str,
    base_icon_path: str | Path = "assets/tray_icon.png",
    size: int = 64,
) -> Image.Image:
    icon_path = Path(base_icon_path)
    state_filename = STATUS_ICON_FILES.get(status)
    if state_filename:
        state_path = icon_path.parent / state_filename
        if state_path.exists():
            return Image.open(state_path).convert("RGBA").resize((size, size), Image.Resampling.LANCZOS)

    if icon_path.exists():
        img = Image.open(icon_path).convert("RGBA").resize((size, size), Image.Resampling.LANCZOS)
    else:
        img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        draw = ImageDraw.Draw(img)
        draw.rounded_rectangle((4, 4, size - 4, size - 4), radius=14, fill=(15, 23, 42, 255))
        center_x = size // 2
        draw.arc((12, 16, size - 12, size - 4), start=210, end=330, fill=(241, 245, 249, 255), width=5)
        draw.arc((20, 26, size - 20, size - 8), start=210, end=330, fill=(241, 245, 249, 255), width=5)
        draw.ellipse((center_x - 4, 40, center_x + 4, 48), fill=(241, 245, 249, 255))

    dot_color = STATUS_COLORS.get(status, STATUS_COLORS["idle"])
    draw = ImageDraw.Draw(img)
    dot_radius = max(7, size // 6)
    cx = size - dot_radius - 2
    cy = size - dot_radius - 2
    draw.ellipse(
        (cx - dot_radius - 2, cy - dot_radius - 2, cx + dot_radius + 2, cy + dot_radius + 2),
        fill=(15, 23, 42, 255),
    )
    draw.ellipse(
        (cx - dot_radius, cy - dot_radius, cx + dot_radius, cy + dot_radius),
        fill=dot_color,
    )
    return img


class TrayController:
    def __init__(
        self,
        service: object,
        base_icon_path: str | Path = "assets/tray_icon.png",
        config_path: str | Path = "config/profiles.yaml",
    ) -> None:
        self._service = service
        self._base_icon_path = Path(base_icon_path)
        self._config_path = Path(config_path)
        self._stop_event = threading.Event()
        self._paused = False
        self._last_status = "idle"
        self._last_ssid = ""
        self._last_checked = "Chưa kiểm tra"
        self._check_updates = bool(service.config.global_cfg.check_updates_on_startup)
        self._available_update: UpdateInfo | None = None
        self._icon: pystray.Icon | None = None
        self._worker: threading.Thread | None = None

    def _status_label(self) -> str:
        text = STATUS_LABELS.get(self._last_status, self._last_status)
        if self._last_ssid and self._last_status not in ("no_wifi", "idle", "paused"):
            return f"{text} · {self._last_ssid}"
        return text

    def _tooltip_text(self) -> str:
        summary = f"PortalKeeper · {self._status_label()}"
        return summary[:120]

    def _last_checked_label(self) -> str:
        return f"Cập nhật lúc: {self._last_checked}"

    def _pause_toggle_label(self) -> str:
        return "Tiếp tục giám sát" if self._paused else "Tạm dừng giám sát"

    def _refresh_visual(self) -> None:
        if self._icon is None:
            return
        self._icon.icon = render_status_icon(self._last_status, self._base_icon_path)
        self._icon.title = self._tooltip_text()
        self._icon.update_menu()

    def _run_once(self, trigger_reason: str) -> None:
        if trigger_reason in ("tray_manual", "tray_resume"):
            self._last_status = "reconnecting"
            self._refresh_visual()
        result = self._service.run_cycle(trigger_reason=trigger_reason)
        new_status = str(result.get("status", "idle"))
        ssid = result.get("ssid")
        new_ssid = str(ssid) if ssid else self._last_ssid if new_status == "online" else ""
        changed = new_status != self._last_status or new_ssid != self._last_ssid
        self._last_status = new_status
        self._last_ssid = new_ssid
        self._last_checked = datetime.now().strftime("%H:%M:%S")
        if changed or trigger_reason in ("tray_manual", "tray_resume"):
            self._refresh_visual()

    def _poll_loop(self) -> None:
        poll_interval = int(self._service.config.global_cfg.poll_interval_seconds)
        while not self._stop_event.is_set():
            if not self._paused:
                self._run_once("tray_poll")
            self._stop_event.wait(timeout=poll_interval)

    def _make_profile_toggle(self, profile_name: str) -> Callable[[pystray.Icon, pystray.MenuItem], None]:
        def toggle(icon: pystray.Icon, item: pystray.MenuItem) -> None:
            enabled: set[str] = self._service.enabled_profiles
            if profile_name in enabled:
                enabled.discard(profile_name)
            else:
                enabled.add(profile_name)
            log_event(
                self._service.logger,
                f"Profile {profile_name} {'enabled' if profile_name in enabled else 'paused'} from tray",
                profile=profile_name,
                outcome="profile_toggled",
            )
            self._refresh_visual()

        return toggle

    def _make_profile_checked(self, profile_name: str) -> Callable[[pystray.MenuItem], bool]:
        def checked(item: pystray.MenuItem) -> bool:
            return profile_name in self._service.enabled_profiles

        return checked

    def _on_reconnect(self, icon: pystray.Icon, item: pystray.MenuItem) -> None:
        self._paused = False
        threading.Thread(target=self._run_once, args=("tray_manual",), daemon=True).start()

    def _on_toggle_pause(self, icon: pystray.Icon, item: pystray.MenuItem) -> None:
        self._paused = not self._paused
        if self._paused:
            self._last_status = "paused"
            self._refresh_visual()
        else:
            threading.Thread(target=self._run_once, args=("tray_resume",), daemon=True).start()

    def _open_path(self, target: Path) -> None:
        resolved = target.resolve()
        if resolved.suffix and not resolved.exists():
            resolved.parent.mkdir(parents=True, exist_ok=True)
            resolved.write_text("", encoding="utf-8")
        if hasattr(os, "startfile") and resolved.exists():
            os.startfile(str(resolved))

    def _on_open_log(self, icon: pystray.Icon, item: pystray.MenuItem) -> None:
        self._open_path(Path(self._service.config.global_cfg.log_file))

    def _on_open_config(self, icon: pystray.Icon, item: pystray.MenuItem) -> None:
        self._open_path(self._config_path)

    def _on_open_folder(self, icon: pystray.Icon, item: pystray.MenuItem) -> None:
        self._open_path(self._config_path.resolve().parent.parent)

    def _check_update_worker(self) -> None:
        info = check_latest_release(current_version=APP_VERSION)
        if info is None:
            return
        self._available_update = info
        log_event(
            self._service.logger,
            f"Update available: v{info.latest_version}",
            outcome="update_available",
        )
        self._refresh_visual()

    def _on_open_update(self, icon: pystray.Icon, item: pystray.MenuItem) -> None:
        if self._available_update is not None:
            webbrowser.open(self._available_update.release_url)

    def _persist_update_toggle(self) -> None:
        if not self._config_path.exists():
            return
        try:
            raw_data = yaml.safe_load(self._config_path.read_text(encoding="utf-8")) or {}
            raw_global = raw_data.setdefault("global", {})
            if isinstance(raw_global, dict):
                raw_global["check_updates_on_startup"] = self._check_updates
            self._config_path.write_text(
                yaml.safe_dump(raw_data, sort_keys=False, allow_unicode=True),
                encoding="utf-8",
            )
        except OSError:
            pass

    def _on_toggle_updates(self, icon: pystray.Icon, item: pystray.MenuItem) -> None:
        self._check_updates = not self._check_updates
        self._persist_update_toggle()
        if self._check_updates:
            threading.Thread(target=self._check_update_worker, daemon=True).start()
        self._refresh_visual()

    def _update_item_label(self) -> str:
        if self._available_update is not None:
            return f"Có bản mới v{self._available_update.latest_version} (mở tải)"
        return ""

    def _has_update(self) -> bool:
        return self._available_update is not None

    def _on_quit(self, icon: pystray.Icon, item: pystray.MenuItem) -> None:
        self._stop_event.set()
        icon.stop()

    def _build_menu(self) -> pystray.Menu:
        profile_items = [
            pystray.MenuItem(
                PROFILE_LABELS.get(profile.name, profile.name),
                self._make_profile_toggle(profile.name),
                checked=self._make_profile_checked(profile.name),
            )
            for profile in self._service.config.profiles
        ]
        tools_menu = pystray.Menu(
            pystray.MenuItem("Mở nhật ký (auto_wifi.log)", self._on_open_log),
            pystray.MenuItem("Mở cấu hình (profiles.yaml)", self._on_open_config),
            pystray.MenuItem("Mở thư mục PortalKeeper", self._on_open_folder),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem(
                "Tự kiểm tra cập nhật",
                self._on_toggle_updates,
                checked=lambda item: self._check_updates,
            ),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem(f"PortalKeeper v{APP_VERSION} · © 2027 aoe1920", None, enabled=False),
        )
        return pystray.Menu(
            pystray.MenuItem(lambda item: self._status_label(), None, enabled=False),
            pystray.MenuItem(lambda item: self._last_checked_label(), None, enabled=False),
            pystray.MenuItem(
                lambda item: self._update_item_label(),
                self._on_open_update,
                visible=lambda item: self._has_update(),
            ),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("Kết nối lại ngay", self._on_reconnect, default=True),
            pystray.MenuItem(lambda item: self._pause_toggle_label(), self._on_toggle_pause),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("Mạng Wi-Fi quản lý", pystray.Menu(*profile_items)),
            pystray.MenuItem("Cấu hình & Nhật ký", tools_menu),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("Thoát", self._on_quit),
        )

    def run(self) -> None:
        self._icon = pystray.Icon(
            "portal_keeper",
            render_status_icon(self._last_status, self._base_icon_path),
            "PortalKeeper",
            self._build_menu(),
        )
        self._worker = threading.Thread(target=self._poll_loop, daemon=True)
        self._worker.start()
        if self._check_updates:
            threading.Thread(target=self._check_update_worker, daemon=True).start()
        try:
            self._icon.run()
        finally:
            self._stop_event.set()
            if self._worker is not None:
                self._worker.join(timeout=2.0)
