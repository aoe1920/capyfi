use crate::config::{persist_check_updates, persist_profile_enabled};
use crate::logger::LogFields;
use crate::service::CapyFiService;
use crate::toast::{show_info_toast, show_update_toast};
use crate::updater::{apply_velopack_update, check_latest_release, UpdateInfo, APP_VERSION};
use crate::windows::{
    is_autostart_enabled, open_path, open_shell_target, set_autostart, start_wlan_watcher, to_wide,
};
use chrono::Local;
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{mpsc, Arc, Mutex};
use std::thread;
use std::time::Duration;
use tray_icon::menu::{CheckMenuItem, Menu, MenuEvent, MenuItem, PredefinedMenuItem, Submenu};
use tray_icon::{Icon, MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use windows_sys::Win32::Foundation::HWND;
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::UI::WindowsAndMessaging::{
    CreateWindowExW, DefWindowProcW, DestroyWindow, DispatchMessageW, GetMessageW, PostMessageW,
    PostQuitMessage, RegisterClassW, TranslateMessage, HWND_MESSAGE, MSG, WM_APP, WM_QUIT,
    WNDCLASSW,
};

const WM_APP_WAKE: u32 = WM_APP + 1;

const ICON_CONNECTED: &[u8] = include_bytes!("../../assets/tray_connected.png");
const ICON_RECONNECTING: &[u8] = include_bytes!("../../assets/tray_reconnecting.png");
const ICON_ERROR: &[u8] = include_bytes!("../../assets/tray_error.png");
const ICON_PAUSED: &[u8] = include_bytes!("../../assets/tray_paused.png");

pub(crate) fn wake_ui(hwnd_val: isize) {
    if hwnd_val != 0 {
        unsafe {
            PostMessageW(hwnd_val as HWND, WM_APP_WAKE, 0, 0);
        }
    }
}

fn create_event_window() -> HWND {
    unsafe {
        let class_name = to_wide("CapyFiEventWindow");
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
        CreateWindowExW(
            0,
            class_name.as_ptr(),
            class_name.as_ptr(),
            0,
            0,
            0,
            0,
            0,
            HWND_MESSAGE,
            std::ptr::null_mut(),
            hinstance,
            std::ptr::null(),
        )
    }
}

fn status_label_plain(status: &str) -> &str {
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
            .as_chunks::<3>()
            .0
            .iter()
            .flat_map(|c| [c[0], c[1], c[2], 255])
            .collect(),
        _ => raw.to_vec(),
    };
    Icon::from_rgba(rgba, info.width, info.height).expect("valid icon rgba")
}

struct TrayIcons {
    connected: Icon,
    reconnecting: Icon,
    error: Icon,
    paused: Icon,
}

impl TrayIcons {
    fn load() -> Self {
        Self {
            connected: decode_png_icon(ICON_CONNECTED),
            reconnecting: decode_png_icon(ICON_RECONNECTING),
            error: decode_png_icon(ICON_ERROR),
            paused: decode_png_icon(ICON_PAUSED),
        }
    }

    fn for_status(&self, status: &str) -> Icon {
        match status {
            "online" | "reconnected" => self.connected.clone(),
            "reconnecting" | "rate_limited" => self.reconnecting.clone(),
            "failed" => self.error.clone(),
            _ => self.paused.clone(),
        }
    }
}

#[derive(Clone)]
struct UiState {
    status: String,
    ssid: String,
    last_checked: String,
    paused: bool,
    check_updates: bool,
    checking_updates: bool,
    update_check_feedback: Option<String>,
    update: Option<UpdateInfo>,
    update_downloading: bool,
    update_progress: Option<i16>,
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

fn trigger_cycle(
    service: Arc<CapyFiService>,
    ui: Arc<Mutex<UiState>>,
    reason: &'static str,
    wake_hwnd: isize,
) {
    if matches!(reason, "tray_manual" | "tray_resume") {
        let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
        state.status = "reconnecting".to_string();
        state.dirty = true;
        drop(state);
        wake_ui(wake_hwnd);
    }
    let outcome = service.run_cycle(reason);
    let now = Local::now().format("%H:%M:%S").to_string();
    let mut should_wake = false;
    {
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
            should_wake = true;
        }
    }
    if should_wake {
        wake_ui(wake_hwnd);
    }
}

fn trigger_update_download(
    service: &Arc<CapyFiService>,
    ui: &Arc<Mutex<UiState>>,
    wake_hwnd: isize,
) {
    let maybe_info = {
        let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
        if state.update_downloading {
            None
        } else if let Some(info) = state.update.clone() {
            if info.velopack_update.is_some() {
                state.update_downloading = true;
                state.update_progress = Some(0);
                state.dirty = true;
            }
            Some(info)
        } else {
            None
        }
    };
    let Some(info) = maybe_info else {
        return;
    };
    if let Some(vp_info) = info.velopack_update {
        let svc = Arc::clone(service);
        let ui_clone = Arc::clone(ui);
        let ui_progress = Arc::clone(ui);
        let fallback_url = info.release_url.clone();
        let (prog_tx, prog_rx) = mpsc::channel::<i16>();
        wake_ui(wake_hwnd);
        thread::spawn(move || {
            let mut last_pct: i16 = -1;
            while let Ok(pct) = prog_rx.recv() {
                let clamped = pct.clamp(0, 100);
                if clamped != last_pct {
                    last_pct = clamped;
                    let mut state = ui_progress.lock().unwrap_or_else(|e| e.into_inner());
                    state.update_progress = Some(clamped);
                    state.dirty = true;
                    drop(state);
                    wake_ui(wake_hwnd);
                }
            }
        });
        thread::spawn(move || {
            svc.logger.log(
                "INFO",
                "Starting Velopack in-app update",
                LogFields {
                    outcome: Some("update_applying"),
                    ..Default::default()
                },
            );
            if let Err(err) = apply_velopack_update(&vp_info, Some(prog_tx)) {
                let msg = format!("Velopack update failed ({err}); opening browser");
                svc.logger.log(
                    "WARNING",
                    &msg,
                    LogFields {
                        outcome: Some("update_failed"),
                        ..Default::default()
                    },
                );
                let mut state = ui_clone.lock().unwrap_or_else(|e| e.into_inner());
                state.update_downloading = false;
                state.update_progress = None;
                state.dirty = true;
                drop(state);
                wake_ui(wake_hwnd);
                open_shell_target(&fallback_url);
            }
        });
    } else {
        open_shell_target(&info.release_url);
    }
}

fn toggle_pause(service: &Arc<CapyFiService>, ui: &Arc<Mutex<UiState>>, wake_hwnd: isize) {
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
        let svc = Arc::clone(service);
        let ui_clone = Arc::clone(ui);
        thread::spawn(move || trigger_cycle(svc, ui_clone, "tray_resume", wake_hwnd));
    }
}

pub fn run_tray(
    service: Arc<CapyFiService>,
    app_root: PathBuf,
    config_path: PathBuf,
    log_path: PathBuf,
) {
    let event_hwnd = create_event_window();
    let wake_hwnd = event_hwnd as isize;

    let initial_check_updates = service.config.global_cfg.check_updates_on_startup;
    let ui = Arc::new(Mutex::new(UiState {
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
    }));

    let menu = Menu::new();
    let status_item = MenuItem::new("⚪ Đang khởi động...", false, None);
    let update_item = MenuItem::new("Có bản cập nhật mới", true, None);
    let reconnect_item = MenuItem::new("Kiểm tra & kết nối lại", true, None);
    let pause_item = MenuItem::new("Tạm dừng", true, None);
    let quit_item = MenuItem::new("Thoát", true, None);

    let wifi_submenu = Submenu::new("Mạng Wi-Fi", true);
    let mut profile_items: HashMap<String, (String, CheckMenuItem)> = HashMap::new();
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
    let footer_item = MenuItem::new(format!("v{APP_VERSION} · © 2027 aoe1920"), false, None);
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

    let icons = TrayIcons::load();
    let tray_icon = TrayIconBuilder::new()
        .with_menu(Box::new(menu.clone()))
        .with_tooltip("CapyFi")
        .with_icon(icons.for_status("idle"))
        .with_menu_on_left_click(false)
        .build()
        .expect("failed to build tray icon");

    let (menu_tx, menu_rx) = mpsc::channel();
    MenuEvent::set_event_handler(Some(move |event| {
        let _ = menu_tx.send(event);
        wake_ui(wake_hwnd);
    }));

    let (tray_tx, tray_rx) = mpsc::channel();
    TrayIconEvent::set_event_handler(Some(move |event| {
        let _ = tray_tx.send(event);
        wake_ui(wake_hwnd);
    }));

    let (wlan_tx, wlan_rx) = mpsc::channel();
    let _wlan_watcher = start_wlan_watcher(wlan_tx);

    let stop_flag = Arc::new(AtomicBool::new(false));
    let poll_interval = service.config.global_cfg.poll_interval_seconds;

    {
        let svc = Arc::clone(&service);
        let ui_clone = Arc::clone(&ui);
        let stop = Arc::clone(&stop_flag);
        thread::spawn(move || {
            let mut reason: &'static str = "tray_poll";
            while !stop.load(Ordering::Relaxed) {
                let paused = ui_clone.lock().unwrap_or_else(|e| e.into_inner()).paused;
                if !paused {
                    trigger_cycle(Arc::clone(&svc), Arc::clone(&ui_clone), reason, wake_hwnd);
                }
                reason = match wlan_rx.recv_timeout(Duration::from_secs(poll_interval)) {
                    Ok(()) => {
                        while wlan_rx.try_recv().is_ok() {}
                        "wlan_event"
                    }
                    Err(mpsc::RecvTimeoutError::Timeout) => "tray_poll",
                    Err(mpsc::RecvTimeoutError::Disconnected) => {
                        thread::sleep(Duration::from_secs(poll_interval));
                        "tray_poll"
                    }
                };
            }
        });
    }

    let (toast_tx, toast_rx) = mpsc::channel::<()>();

    if initial_check_updates {
        let svc = Arc::clone(&service);
        let ui_clone = Arc::clone(&ui);
        let root_for_toast = app_root.clone();
        let toast_activate_tx = toast_tx.clone();
        thread::spawn(move || {
            if let Some(info) = check_latest_release(APP_VERSION) {
                let version = info.latest_version.clone();
                let can_in_app = info.velopack_update.is_some();
                let msg = format!("Update available: v{version}");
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
                drop(state);
                wake_ui(wake_hwnd);
                if let Err(err) = show_update_toast(
                    &root_for_toast,
                    &version,
                    can_in_app,
                    toast_activate_tx,
                    wake_hwnd,
                ) {
                    let err_msg = format!("Toast notification unavailable: {err}");
                    svc.logger.log(
                        "WARNING",
                        &err_msg,
                        LogFields {
                            outcome: Some("toast_error"),
                            ..Default::default()
                        },
                    );
                }
            }
        });
    }

    let welcome_marker = log_path
        .parent()
        .map(|p| p.join(".welcomed"))
        .unwrap_or_else(|| app_root.join(".welcomed"));
    if !welcome_marker.exists() {
        if let Some(parent) = welcome_marker.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let _ = std::fs::write(&welcome_marker, "shown");
        let root_for_welcome = app_root.clone();
        let svc_welcome = Arc::clone(&service);
        thread::spawn(move || {
            if let Err(err) = show_info_toast(
                &root_for_welcome,
                "CapyFi đang hoạt động",
                "Biểu tượng CapyFi đã sẵn sàng trong khay hệ thống.",
            ) {
                let err_msg = format!("Toast notification unavailable: {err}");
                svc_welcome.logger.log(
                    "WARNING",
                    &err_msg,
                    LogFields {
                        outcome: Some("toast_error"),
                        ..Default::default()
                    },
                );
            }
        });
    }

    let mut update_inserted = false;

    unsafe {
        let mut msg: MSG = std::mem::zeroed();
        while !stop_flag.load(Ordering::Relaxed) {
            let status = GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0);
            if status <= 0 || msg.message == WM_QUIT {
                stop_flag.store(true, Ordering::Relaxed);
                break;
            }
            if msg.message != WM_APP_WAKE {
                TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }

            while toast_rx.try_recv().is_ok() {
                trigger_update_download(&service, &ui, wake_hwnd);
            }

            while let Ok(event) = tray_rx.try_recv() {
                if let TrayIconEvent::Click {
                    button: MouseButton::Left,
                    button_state: MouseButtonState::Up,
                    ..
                } = event
                {
                    toggle_pause(&service, &ui, wake_hwnd);
                }
            }

            while let Ok(event) = menu_rx.try_recv() {
                let id = &event.id.0;
                if id == &reconnect_item.id().0 {
                    let svc = Arc::clone(&service);
                    let ui_clone = Arc::clone(&ui);
                    ui_clone.lock().unwrap_or_else(|e| e.into_inner()).paused = false;
                    thread::spawn(move || trigger_cycle(svc, ui_clone, "tray_manual", wake_hwnd));
                } else if id == &pause_item.id().0 {
                    toggle_pause(&service, &ui, wake_hwnd);
                } else if id == &log_item.id().0 {
                    open_path(&log_path);
                } else if id == &config_item.id().0 {
                    open_path(&config_path);
                } else if id == &folder_item.id().0 {
                    open_path(&app_root);
                } else if id == &update_item.id().0 {
                    trigger_update_download(&service, &ui, wake_hwnd);
                } else if id == &check_update_now_item.id().0 {
                    let should_check = {
                        let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
                        if state.checking_updates || state.update_downloading {
                            false
                        } else {
                            state.checking_updates = true;
                            state.dirty = true;
                            true
                        }
                    };
                    if should_check {
                        let svc = Arc::clone(&service);
                        let ui_clone = Arc::clone(&ui);
                        let root_for_toast = app_root.clone();
                        let toast_activate_tx = toast_tx.clone();
                        thread::spawn(move || {
                            let found = check_latest_release(APP_VERSION);
                            let mut state = ui_clone.lock().unwrap_or_else(|e| e.into_inner());
                            state.checking_updates = false;
                            if let Some(info) = found {
                                let version = info.latest_version.clone();
                                let can_in_app = info.velopack_update.is_some();
                                state.update = Some(info);
                                state.update_check_feedback = Some(format!("Có bản v{version}"));
                                state.dirty = true;
                                drop(state);
                                let msg = format!("Update available: v{version}");
                                svc.logger.log(
                                    "INFO",
                                    &msg,
                                    LogFields {
                                        outcome: Some("update_available"),
                                        ..Default::default()
                                    },
                                );
                                if let Err(err) = show_update_toast(
                                    &root_for_toast,
                                    &version,
                                    can_in_app,
                                    toast_activate_tx,
                                    wake_hwnd,
                                ) {
                                    let err_msg = format!("Toast notification unavailable: {err}");
                                    svc.logger.log(
                                        "WARNING",
                                        &err_msg,
                                        LogFields {
                                            outcome: Some("toast_error"),
                                            ..Default::default()
                                        },
                                    );
                                }
                            } else {
                                state.update_check_feedback = Some("Mới nhất".to_string());
                                state.dirty = true;
                                drop(state);
                                let body = format!("Phiên bản hiện tại: v{APP_VERSION}");
                                if let Err(err) = show_info_toast(
                                    &root_for_toast,
                                    "CapyFi đã ở bản mới nhất",
                                    &body,
                                ) {
                                    let err_msg = format!("Toast notification unavailable: {err}");
                                    svc.logger.log(
                                        "WARNING",
                                        &err_msg,
                                        LogFields {
                                            outcome: Some("toast_error"),
                                            ..Default::default()
                                        },
                                    );
                                }
                            }
                            wake_ui(wake_hwnd);
                        });
                    }
                } else if id == &autostart_item.id().0 {
                    let target = !is_autostart_enabled();
                    match set_autostart(target) {
                        Ok(()) => {
                            autostart_item.set_checked(target);
                            let msg = format!(
                                "Autostart {} from tray",
                                if target { "enabled" } else { "disabled" }
                            );
                            service.logger.log(
                                "INFO",
                                &msg,
                                LogFields {
                                    outcome: Some("autostart_toggled"),
                                    ..Default::default()
                                },
                            );
                        }
                        Err(err) => {
                            autostart_item.set_checked(is_autostart_enabled());
                            let msg = format!("Failed to update autostart: {err}");
                            service.logger.log(
                                "WARNING",
                                &msg,
                                LogFields {
                                    outcome: Some("autostart_error"),
                                    ..Default::default()
                                },
                            );
                        }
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
                                drop(state);
                                wake_ui(wake_hwnd);
                            }
                        });
                    }
                } else if let Some((profile_name, check_item)) = profile_items.get(id) {
                    let now_enabled = service.toggle_profile(profile_name);
                    check_item.set_checked(now_enabled);
                    if let Err(err) =
                        persist_profile_enabled(&config_path, profile_name, now_enabled)
                    {
                        let msg = format!("Failed to persist profile {profile_name}: {err}");
                        service.logger.log(
                            "WARNING",
                            &msg,
                            LogFields {
                                profile: Some(profile_name),
                                outcome: Some("config_persist_error"),
                                ..Default::default()
                            },
                        );
                    }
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
                pause_item.set_text(if snap.paused {
                    "Tiếp tục"
                } else {
                    "Tạm dừng"
                });
                let check_label = if snap.checking_updates {
                    "Đang kiểm tra cập nhật...".to_string()
                } else if let Some(ref feedback) = snap.update_check_feedback {
                    format!("Kiểm tra cập nhật · {feedback}")
                } else {
                    "Kiểm tra cập nhật ngay".to_string()
                };
                check_update_now_item.set_text(check_label);
                check_update_now_item
                    .set_enabled(!snap.checking_updates && !snap.update_downloading);
                let _ = tray_icon.set_tooltip(Some(snap.tooltip_text()));
                let _ = tray_icon.set_icon(Some(icons.for_status(&snap.status)));
                if let Some(ref info) = snap.update {
                    if snap.update_downloading {
                        let label = match snap.update_progress {
                            Some(pct) => format!("Đang tải {pct}%..."),
                            None => "Đang tải bản cập nhật...".to_string(),
                        };
                        update_item.set_text(label);
                        update_item.set_enabled(false);
                    } else {
                        let label = if info.velopack_update.is_some() {
                            format!("Cập nhật & khởi động lại v{}", info.latest_version)
                        } else {
                            format!("Tải bản v{}", info.latest_version)
                        };
                        update_item.set_text(label);
                        update_item.set_enabled(true);
                    }
                    if !update_inserted {
                        let _ = menu.insert(&update_item, 2);
                        update_inserted = true;
                    }
                }
            }
        }

        if !event_hwnd.is_null() {
            DestroyWindow(event_hwnd);
        }
    }
}
