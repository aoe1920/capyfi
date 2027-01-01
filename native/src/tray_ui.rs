use crate::service::CapyFiService;
use crate::updater::{UpdateInfo, APP_VERSION};
use crate::windows::is_autostart_enabled;
use std::collections::HashMap;
use tray_icon::menu::{CheckMenuItem, Menu, MenuItem, PredefinedMenuItem, Submenu};
use tray_icon::Icon;

const ICON_CONNECTED: &[u8] = include_bytes!("../../assets/tray_connected.png");
const ICON_RECONNECTING: &[u8] = include_bytes!("../../assets/tray_reconnecting.png");
const ICON_ERROR: &[u8] = include_bytes!("../../assets/tray_error.png");
const ICON_PAUSED: &[u8] = include_bytes!("../../assets/tray_paused.png");

pub fn status_label_plain(status: &str) -> &str {
    match status {
        "online" => "Đã kết nối",
        "reconnected" => "Đã kết nối lại",
        "reconnecting" => "Đang kết nối lại...",
        "rate_limited" => "Đang chờ cooldown",
        "failed" => "Lỗi kết nối",
        "no_wifi" => "Chưa kết nối Wi-Fi",
        "unmanaged_ssid" => "Wi-Fi ngoài danh sách",
        "profile_paused" => "Profile đang tạm dừng",
        "paused" => "Đã tạm dừng",
        _ => "Đang khởi động...",
    }
}

pub fn status_label_base(status: &str) -> &str {
    match status {
        "online" => "🟢 Đã kết nối",
        "reconnected" => "🟢 Đã kết nối lại",
        "reconnecting" => "🟡 Đang kết nối lại...",
        "rate_limited" => "🟡 Đang chờ cooldown",
        "failed" => "🔴 Lỗi kết nối",
        "no_wifi" => "⚪ Chưa kết nối Wi-Fi",
        "unmanaged_ssid" => "⚪ Wi-Fi ngoài danh sách",
        "profile_paused" => "⏸ Profile đang tạm dừng",
        "paused" => "⏸ Đã tạm dừng",
        _ => "⚪ Đang khởi động...",
    }
}

fn decode_png_icon(bytes: &[u8]) -> Icon {
    let decoder = png::Decoder::new(bytes);
    let mut reader = decoder.read_info().expect("valid tray png");
    let mut buf = vec![0; reader.output_buffer_size()];
    let info = reader.next_frame(&mut buf).expect("decoded tray png");
    let raw = &buf[..info.buffer_size()];
    let rgba = match info.color_type {
        png::ColorType::Rgba => raw.to_vec(),
        png::ColorType::Rgb => raw
            .as_chunks::<3>()
            .0
            .iter()
            .flat_map(|c| [c[0], c[1], c[2], 255])
            .collect(),
        _ => raw.to_vec(),
    };
    Icon::from_rgba(rgba, info.width, info.height).expect("valid icon rgba")
}

pub struct TrayIcons {
    connected: Icon,
    reconnecting: Icon,
    error: Icon,
    paused: Icon,
}

impl TrayIcons {
    pub fn load() -> Self {
        Self {
            connected: decode_png_icon(ICON_CONNECTED),
            reconnecting: decode_png_icon(ICON_RECONNECTING),
            error: decode_png_icon(ICON_ERROR),
            paused: decode_png_icon(ICON_PAUSED),
        }
    }

    pub fn for_status(&self, status: &str) -> Icon {
        match status {
            "online" | "reconnected" => self.connected.clone(),
            "reconnecting" | "rate_limited" => self.reconnecting.clone(),
            "failed" => self.error.clone(),
            _ => self.paused.clone(),
        }
    }
}

#[derive(Clone)]
pub struct UiState {
    pub status: String,
    pub ssid: String,
    pub last_checked: String,
    pub paused: bool,
    pub check_updates: bool,
    pub checking_updates: bool,
    pub update_check_feedback: Option<String>,
    pub update: Option<UpdateInfo>,
    pub update_downloading: bool,
    pub update_progress: Option<i16>,
    pub dirty: bool,
}

impl UiState {
    pub fn new(initial_check_updates: bool) -> Self {
        Self {
            status: "idle".to_string(),
            ssid: String::new(),
            last_checked: String::new(),
            paused: false,
            check_updates: initial_check_updates,
            checking_updates: false,
            update_check_feedback: None,
            update: None,
            update_downloading: false,
            update_progress: None,
            dirty: false,
        }
    }

    pub fn status_menu_text(&self) -> String {
        let base = status_label_base(&self.status);
        if self.last_checked.is_empty() {
            base.to_string()
        } else {
            format!("{base} · {}", self.last_checked)
        }
    }

    pub fn tooltip_text(&self) -> String {
        let base = status_label_plain(&self.status);
        let text = if !self.ssid.is_empty()
            && !matches!(self.status.as_str(), "no_wifi" | "idle" | "paused")
        {
            format!("CapyFi · {base} · {}", self.ssid)
        } else {
            format!("CapyFi · {base}")
        };
        text.chars().take(120).collect()
    }
}

pub struct TrayMenu {
    pub menu: Menu,
    pub status_item: MenuItem,
    pub update_item: MenuItem,
    pub reconnect_item: MenuItem,
    pub pause_item: MenuItem,
    pub quit_item: MenuItem,
    pub log_item: MenuItem,
    pub config_item: MenuItem,
    pub folder_item: MenuItem,
    pub autostart_item: CheckMenuItem,
    pub check_update_now_item: MenuItem,
    pub update_toggle_item: CheckMenuItem,
    pub profile_items: HashMap<String, (String, CheckMenuItem)>,
    update_inserted: bool,
}

impl TrayMenu {
    pub fn build(service: &CapyFiService, initial_check_updates: bool) -> Self {
        let menu = Menu::new();
        let status_item = MenuItem::new("⚪ Đang khởi động...", false, None);
        let update_item = MenuItem::new("Có bản cập nhật mới", true, None);
        let reconnect_item = MenuItem::new("Kiểm tra và kết nối lại", true, None);
        let pause_item = MenuItem::new("Tạm dừng", true, None);
        let quit_item = MenuItem::new("Thoát", true, None);

        let wifi_submenu = Submenu::new("Mạng Wi-Fi", true);
        let mut profile_items = HashMap::new();
        for profile in &service.config.profiles {
            let item = CheckMenuItem::new(
                profile.menu_label(),
                true,
                service.is_profile_enabled(&profile.name),
                None,
            );
            let _ = wifi_submenu.append(&item);
            profile_items.insert(item.id().0.clone(), (profile.name.clone(), item));
        }

        let more_submenu = Submenu::new("Khác", true);
        let log_item = MenuItem::new("Nhật ký", true, None);
        let config_item = MenuItem::new("Cấu hình", true, None);
        let folder_item = MenuItem::new("Thư mục cài đặt", true, None);
        let autostart_item =
            CheckMenuItem::new("Khởi động cùng Windows", true, is_autostart_enabled(), None);
        let check_update_now_item = MenuItem::new("Kiểm tra cập nhật ngay", true, None);
        let update_toggle_item =
            CheckMenuItem::new("Tự kiểm tra cập nhật", true, initial_check_updates, None);
        let footer_item = MenuItem::new(
            format!("v{APP_VERSION} · © 2027 CapyFi · aoe1920"),
            false,
            None,
        );
        let _ = more_submenu.append_items(&[
            &log_item,
            &config_item,
            &folder_item,
            &PredefinedMenuItem::separator(),
            &autostart_item,
            &update_toggle_item,
            &PredefinedMenuItem::separator(),
            &check_update_now_item,
            &PredefinedMenuItem::separator(),
            &footer_item,
        ]);

        let _ = menu.append_items(&[
            &status_item,
            &PredefinedMenuItem::separator(),
            &reconnect_item,
            &pause_item,
            &PredefinedMenuItem::separator(),
            &wifi_submenu,
            &more_submenu,
            &PredefinedMenuItem::separator(),
            &quit_item,
        ]);

        Self {
            menu,
            status_item,
            update_item,
            reconnect_item,
            pause_item,
            quit_item,
            log_item,
            config_item,
            folder_item,
            autostart_item,
            check_update_now_item,
            update_toggle_item,
            profile_items,
            update_inserted: false,
        }
    }

    pub fn apply_snapshot(&mut self, snap: &UiState) {
        self.status_item.set_text(snap.status_menu_text());
        self.pause_item.set_text(if snap.paused {
            "Tiếp tục"
        } else {
            "Tạm dừng"
        });
        self.autostart_item.set_checked(is_autostart_enabled());
        let check_label = if snap.checking_updates {
            "Đang kiểm tra cập nhật...".to_string()
        } else if let Some(ref feedback) = snap.update_check_feedback {
            format!("Kiểm tra cập nhật · {feedback}")
        } else {
            "Kiểm tra cập nhật ngay".to_string()
        };
        self.check_update_now_item.set_text(check_label);
        self.check_update_now_item
            .set_enabled(!snap.checking_updates && !snap.update_downloading);

        if let Some(ref info) = snap.update {
            if snap.update_downloading {
                let label = match snap.update_progress {
                    Some(pct) => format!("Đang tải {pct}%..."),
                    None => "Đang tải bản cập nhật...".to_string(),
                };
                self.update_item.set_text(label);
                self.update_item.set_enabled(false);
            } else {
                let label = if info.velopack_update.is_some() {
                    format!("Cập nhật & khởi động lại v{}", info.latest_version)
                } else {
                    format!("Tải bản v{}", info.latest_version)
                };
                self.update_item.set_text(label);
                self.update_item.set_enabled(true);
            }
            if !self.update_inserted {
                let _ = self.menu.insert(&self.update_item, 2);
                self.update_inserted = true;
            }
        }
    }
}
