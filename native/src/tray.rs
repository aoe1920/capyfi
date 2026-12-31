use crate::config::persist_check_updates;
use crate::logger::LogFields;
use crate::service::PortalKeeperService;
use crate::updater::{check_latest_release, UpdateInfo, APP_VERSION};
use crate::windows::{open_path, open_shell_target, to_wide};
use chrono::Local;
use std::collections::HashMap;
use std::fs;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;
use tray_icon::menu::{CheckMenuItem, Menu, MenuEvent, MenuItem, PredefinedMenuItem, Submenu};
use tray_icon::{Icon, MouseButton, TrayIconBuilder, TrayIconEvent};
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::UI::Shell::{
    Shell_NotifyIconW, NIF_ICON, NIF_INFO, NIF_TIP, NIIF_INFO, NIM_ADD, NIM_DELETE, NOTIFYICONDATAW,
};
use windows_sys::Win32::UI::WindowsAndMessaging::{
    CreateWindowExW, DefWindowProcW, DestroyWindow, DispatchMessageW, LoadIconW, PeekMessageW,
    PostQuitMessage, RegisterClassW, TranslateMessage, CW_USEDEFAULT, IDI_APPLICATION, MSG,
    PM_REMOVE, WM_QUIT, WNDCLASSW, WS_OVERLAPPEDWINDOW,
};

const ICON_CONNECTED: &[u8] = include_bytes!("../../assets/tray_connected.png");
const ICON_RECONNECTING: &[u8] = include_bytes!("../../assets/tray_reconnecting.png");
const ICON_ERROR: &[u8] = include_bytes!("../../assets/tray_error.png");
const ICON_PAUSED: &[u8] = include_bytes!("../../assets/tray_paused.png");

fn profile_label(name: &str) -> &str {
    match name {
        "hcmus_wifi" => "HCMUS-STUDENT / HCMUS-PUBLIC",
        "ktx_awing" => "Free Wi-MESH - Rescue",
        other => other,
    }
}

fn status_label_base(status: &str) -> &str {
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
            .chunks_exact(3)
            .flat_map(|c| [c[0], c[1], c[2], 255])
            .collect(),
        _ => raw.to_vec(),
    };
    Icon::from_rgba(rgba, info.width, info.height).expect("valid icon rgba")
}

fn icon_for_status(status: &str) -> Icon {
    match status {
        "online" | "reconnected" => decode_png_icon(ICON_CONNECTED),
        "reconnecting" | "rate_limited" => decode_png_icon(ICON_RECONNECTING),
        "failed" => decode_png_icon(ICON_ERROR),
        _ => decode_png_icon(ICON_PAUSED),
    }
}

#[derive(Clone)]
struct UiState {
    status: String,
    ssid: String,
    last_checked: String,
    paused: bool,
    check_updates: bool,
    update: Option<UpdateInfo>,
    dirty: bool,
}

impl UiState {
    fn status_menu_text(&self) -> String {
        let base = status_label_base(&self.status);
        if self.last_checked.is_empty() {
            base.to_string()
        } else {
            format!("{base} · {}", self.last_checked)
        }
    }

    fn tooltip_text(&self) -> String {
        let base = status_label_base(&self.status);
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

fn show_first_run_notification(marker_path: PathBuf) {
    if marker_path.exists() {
        return;
    }
    if let Some(parent) = marker_path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let _ = fs::write(&marker_path, "shown");

    thread::spawn(|| unsafe {
        let class_name = to_wide("CapyFiNotifyWindow");
        let hinstance = GetModuleHandleW(std::ptr::null());
        let wc = WNDCLASSW {
            style: 0,
            lpfnWndProc: Some(DefWindowProcW),
            cbClsExtra: 0,
            cbWndExtra: 0,
            hInstance: hinstance,
            hIcon: std::ptr::null_mut(),
            hCursor: std::ptr::null_mut(),
            hbrBackground: std::ptr::null_mut(),
            lpszMenuName: std::ptr::null(),
            lpszClassName: class_name.as_ptr(),
        };
        RegisterClassW(&wc);
        let hwnd = CreateWindowExW(
            0,
            class_name.as_ptr(),
            class_name.as_ptr(),
            WS_OVERLAPPEDWINDOW,
            CW_USEDEFAULT,
            CW_USEDEFAULT,
            0,
            0,
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            hinstance,
            std::ptr::null(),
        );
        if hwnd.is_null() {
            return;
        }
        let mut data: NOTIFYICONDATAW = std::mem::zeroed();
        data.cbSize = std::mem::size_of::<NOTIFYICONDATAW>() as u32;
        data.hWnd = hwnd;
        data.uID = 77;
        data.uFlags = NIF_ICON | NIF_TIP | NIF_INFO;
        let app_icon = LoadIconW(hinstance, 1 as *const u16);
        data.hIcon = if app_icon.is_null() {
            LoadIconW(std::ptr::null_mut(), IDI_APPLICATION)
        } else {
            app_icon
        };
        data.dwInfoFlags = NIIF_INFO;
        copy_utf16_fixed(&mut data.szTip, "CapyFi");
        copy_utf16_fixed(&mut data.szInfoTitle, "CapyFi đang chạy nền");
        copy_utf16_fixed(
            &mut data.szInfo,
            "Bấm biểu tượng ^ ở góc phải thanh tác vụ để mở menu hoặc kéo icon Capybara ra ngoài.",
        );
        Shell_NotifyIconW(NIM_ADD, &data);
        thread::sleep(Duration::from_secs(7));
        Shell_NotifyIconW(NIM_DELETE, &data);
        DestroyWindow(hwnd);
    });
}

fn copy_utf16_fixed(dst: &mut [u16], src: &str) {
    let encoded: Vec<u16> = src.encode_utf16().collect();
    let max_len = dst.len().saturating_sub(1);
    let len = encoded.len().min(max_len);
    dst[..len].copy_from_slice(&encoded[..len]);
    dst[len] = 0;
}

fn trigger_cycle(
    service: Arc<PortalKeeperService>,
    ui: Arc<Mutex<UiState>>,
    reason: &'static str,
) {
    if matches!(reason, "tray_manual" | "tray_resume") {
        let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
        state.status = "reconnecting".to_string();
        state.dirty = true;
    }
    let outcome = service.run_cycle(reason);
    let now = Local::now().format("%H:%M:%S").to_string();
    let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
    let next_ssid = if let Some(s) = outcome.ssid {
        s
    } else if outcome.status == "online" {
        state.ssid.clone()
    } else {
        String::new()
    };
    let changed = state.status != outcome.status || state.ssid != next_ssid;
    state.status = outcome.status;
    state.ssid = next_ssid;
    state.last_checked = now;
    if changed || matches!(reason, "tray_manual" | "tray_resume") {
        state.dirty = true;
    }
}

pub fn run_tray(
    service: Arc<PortalKeeperService>,
    app_root: PathBuf,
    config_path: PathBuf,
    log_path: PathBuf,
) {
    let initial_check_updates = service.config.global_cfg.check_updates_on_startup;
    let ui = Arc::new(Mutex::new(UiState {
        status: "idle".to_string(),
        ssid: String::new(),
        last_checked: String::new(),
        paused: false,
        check_updates: initial_check_updates,
        update: None,
        dirty: false,
    }));

    let menu = Menu::new();
    let status_item = MenuItem::new("⚪ Đang khởi động...", false, None);
    let update_item = MenuItem::new("⬆ Có bản cập nhật mới", true, None);
    let reconnect_item = MenuItem::new("Kết nối lại ngay", true, None);
    let pause_item = MenuItem::new("Tạm dừng", true, None);
    let quit_item = MenuItem::new("Thoát", true, None);

    let wifi_submenu = Submenu::new("Mạng Wi-Fi", true);
    let mut profile_items: HashMap<String, (String, CheckMenuItem)> = HashMap::new();
    for profile in &service.config.profiles {
        let item = CheckMenuItem::new(
            profile_label(&profile.name),
            true,
            service.is_profile_enabled(&profile.name),
            None,
        );
        let _ = wifi_submenu.append(&item);
        profile_items.insert(
            item.id().0.clone(),
            (profile.name.clone(), item),
        );
    }

    let more_submenu = Submenu::new("Khác", true);
    let log_item = MenuItem::new("Nhật ký", true, None);
    let config_item = MenuItem::new("Cấu hình", true, None);
    let folder_item = MenuItem::new("Thư mục cài", true, None);
    let update_toggle_item = CheckMenuItem::new(
        "Tự kiểm tra cập nhật",
        true,
        initial_check_updates,
        None,
    );
    let footer_item = MenuItem::new(
        format!("v{APP_VERSION} · © 2027 aoe1920"),
        false,
        None,
    );
    let _ = more_submenu.append_items(&[
        &log_item,
        &config_item,
        &folder_item,
        &PredefinedMenuItem::separator(),
        &update_toggle_item,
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

    let tray_icon = TrayIconBuilder::new()
        .with_menu(Box::new(menu.clone()))
        .with_tooltip("CapyFi")
        .with_icon(icon_for_status("idle"))
        .with_menu_on_left_click(false)
        .build()
        .expect("failed to build tray icon");

    let stop_flag = Arc::new(AtomicBool::new(false));
    let poll_interval = service.config.global_cfg.poll_interval_seconds;

    {
        let svc = Arc::clone(&service);
        let ui_clone = Arc::clone(&ui);
        let stop = Arc::clone(&stop_flag);
        thread::spawn(move || {
            while !stop.load(Ordering::Relaxed) {
                let paused = ui_clone.lock().unwrap_or_else(|e| e.into_inner()).paused;
                if !paused {
                    trigger_cycle(Arc::clone(&svc), Arc::clone(&ui_clone), "tray_poll");
                }
                for _ in 0..(poll_interval * 10) {
                    if stop.load(Ordering::Relaxed) {
                        break;
                    }
                    thread::sleep(Duration::from_millis(100));
                }
            }
        });
    }

    if initial_check_updates {
        let svc = Arc::clone(&service);
        let ui_clone = Arc::clone(&ui);
        thread::spawn(move || {
            if let Some(info) = check_latest_release(APP_VERSION) {
                let msg = format!("Update available: v{}", info.latest_version);
                svc.logger.log(
                    "INFO",
                    &msg,
                    LogFields {
                        outcome: Some("update_available"),
                        ..Default::default()
                    },
                );
                let mut state = ui_clone.lock().unwrap_or_else(|e| e.into_inner());
                state.update = Some(info);
                state.dirty = true;
            }
        });
    }

    let welcome_marker = log_path
        .parent()
        .map(|p| p.join(".welcomed"))
        .unwrap_or_else(|| app_root.join(".welcomed"));
    show_first_run_notification(welcome_marker);

    let mut update_inserted = false;
    let menu_rx = MenuEvent::receiver();
    let tray_rx = TrayIconEvent::receiver();

    unsafe {
        let mut msg: MSG = std::mem::zeroed();
        while !stop_flag.load(Ordering::Relaxed) {
            while PeekMessageW(&mut msg, std::ptr::null_mut(), 0, 0, PM_REMOVE) != 0 {
                if msg.message == WM_QUIT {
                    stop_flag.store(true, Ordering::Relaxed);
                    break;
                }
                TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }

            while let Ok(event) = tray_rx.try_recv() {
                if let TrayIconEvent::Click {
                    button: MouseButton::Left,
                    ..
                } = event
                {
                    let svc = Arc::clone(&service);
                    let ui_clone = Arc::clone(&ui);
                    ui_clone.lock().unwrap_or_else(|e| e.into_inner()).paused = false;
                    thread::spawn(move || trigger_cycle(svc, ui_clone, "tray_manual"));
                }
            }

            while let Ok(event) = menu_rx.try_recv() {
                let id = &event.id.0;
                if id == &reconnect_item.id().0 {
                    let svc = Arc::clone(&service);
                    let ui_clone = Arc::clone(&ui);
                    ui_clone.lock().unwrap_or_else(|e| e.into_inner()).paused = false;
                    thread::spawn(move || trigger_cycle(svc, ui_clone, "tray_manual"));
                } else if id == &pause_item.id().0 {
                    let now_paused = {
                        let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
                        state.paused = !state.paused;
                        if state.paused {
                            state.status = "paused".to_string();
                            state.dirty = true;
                        }
                        state.paused
                    };
                    if !now_paused {
                        let svc = Arc::clone(&service);
                        let ui_clone = Arc::clone(&ui);
                        thread::spawn(move || trigger_cycle(svc, ui_clone, "tray_resume"));
                    }
                } else if id == &log_item.id().0 {
                    open_path(&log_path);
                } else if id == &config_item.id().0 {
                    open_path(&config_path);
                } else if id == &folder_item.id().0 {
                    open_path(&app_root);
                } else if id == &update_item.id().0 {
                    let url = ui
                        .lock()
                        .unwrap_or_else(|e| e.into_inner())
                        .update
                        .as_ref()
                        .map(|u| u.release_url.clone());
                    if let Some(u) = url {
                        open_shell_target(&u);
                    }
                } else if id == &update_toggle_item.id().0 {
                    let enabled = {
                        let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
                        state.check_updates = !state.check_updates;
                        state.check_updates
                    };
                    update_toggle_item.set_checked(enabled);
                    let _ = persist_check_updates(&config_path, enabled);
                    if enabled {
                        let svc = Arc::clone(&service);
                        let ui_clone = Arc::clone(&ui);
                        thread::spawn(move || {
                            if let Some(info) = check_latest_release(APP_VERSION) {
                                let msg = format!("Update available: v{}", info.latest_version);
                                svc.logger.log(
                                    "INFO",
                                    &msg,
                                    LogFields {
                                        outcome: Some("update_available"),
                                        ..Default::default()
                                    },
                                );
                                let mut state = ui_clone.lock().unwrap_or_else(|e| e.into_inner());
                                state.update = Some(info);
                                state.dirty = true;
                            }
                        });
                    }
                } else if let Some((profile_name, check_item)) = profile_items.get(id) {
                    let now_enabled = service.toggle_profile(profile_name);
                    check_item.set_checked(now_enabled);
                } else if id == &quit_item.id().0 {
                    stop_flag.store(true, Ordering::Relaxed);
                    PostQuitMessage(0);
                }
            }

            let snapshot = {
                let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
                if state.dirty {
                    state.dirty = false;
                    Some(state.clone())
                } else {
                    None
                }
            };
            if let Some(snap) = snapshot {
                status_item.set_text(snap.status_menu_text());
                pause_item.set_text(if snap.paused { "Tiếp tục" } else { "Tạm dừng" });
                let _ = tray_icon.set_tooltip(Some(snap.tooltip_text()));
                let _ = tray_icon.set_icon(Some(icon_for_status(&snap.status)));
                if let Some(ref info) = snap.update {
                    update_item.set_text(format!("⬆ Tải bản v{}", info.latest_version));
                    if !update_inserted {
                        let _ = menu.insert(&update_item, 1);
                        update_inserted = true;
                    }
                }
            }

            thread::sleep(Duration::from_millis(50));
        }
    }
}
