use crate::config::{persist_check_updates, persist_profile_enabled};
use crate::logger::LogFields;
use crate::service::CapyFiService;
use crate::toast::show_info_toast;
use crate::tray_ui::{TrayIcons, TrayMenu, UiState};
use crate::updater::{
    apply_velopack_update, check_latest_release, download_velopack_update,
    wait_exit_then_apply_velopack_update, APP_VERSION, DEFAULT_UPDATE_REPO,
};
use crate::windows::{
    is_autostart_enabled, open_path, open_shell_target, set_autostart, start_wlan_watcher, to_wide,
};
use chrono::Local;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{mpsc, Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};
use tray_icon::menu::MenuEvent;
use tray_icon::TrayIconBuilder;
use windows_sys::Win32::Foundation::HWND;
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::UI::WindowsAndMessaging::{
    CreateWindowExW, DefWindowProcW, DestroyWindow, DispatchMessageW, GetMessageW, PostMessageW,
    PostQuitMessage, RegisterClassW, TranslateMessage, MSG, WM_APP, WM_QUIT, WNDCLASSW,
};

const WM_APP_WAKE: u32 = WM_APP + 1;
const WM_APP_POWER_RESUME: u32 = WM_APP + 2;
const WM_POWERBROADCAST: u32 = 0x0218;
const PBT_APMRESUMESUSPEND: usize = 0x0007;
const PBT_APMRESUMEAUTOMATIC: usize = 0x0012;
const UPDATE_CHECK_INTERVAL_SECS: u64 = 4 * 60 * 60;
const UPDATE_LOOP_SLEEP_SECS: u64 = 30;
const POWER_RESUME_DEBOUNCE_SECS: u64 = 5;
const POWER_RESUME_DELAY_MS: u64 = 1500;

unsafe extern "system" fn event_wnd_proc(
    hwnd: HWND,
    msg: u32,
    wparam: usize,
    lparam: isize,
) -> isize {
    if msg == WM_POWERBROADCAST
        && (wparam == PBT_APMRESUMEAUTOMATIC || wparam == PBT_APMRESUMESUSPEND)
    {
        PostMessageW(hwnd, WM_APP_POWER_RESUME, 0, 0);
        return 1;
    }
    DefWindowProcW(hwnd, msg, wparam, lparam)
}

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
            lpfnWndProc: Some(event_wnd_proc),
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
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            hinstance,
            std::ptr::null(),
        )
    }
}

fn log_toast_error(service: &CapyFiService, err: &str) {
    let err_msg = format!("Toast notification unavailable: {err}");
    service.logger.log(
        "WARNING",
        &err_msg,
        LogFields {
            outcome: Some("toast_error"),
            ..Default::default()
        },
    );
}

fn trigger_cycle(
    service: Arc<CapyFiService>,
    ui: Arc<Mutex<UiState>>,
    reason: &'static str,
    wake_hwnd: isize,
) {
    if matches!(reason, "tray_manual" | "tray_resume") {
        let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
        let has_managed = !matches!(
            state.status.as_str(),
            "no_wifi" | "unmanaged_ssid" | "paused" | "idle"
        );
        if has_managed {
            state.status = "reconnecting".to_string();
            state.dirty = true;
            drop(state);
            wake_ui(wake_hwnd);
        }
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
        state.ssid_managed = !matches!(outcome.status.as_str(), "unmanaged_ssid" | "no_wifi");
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
    let maybe_action = {
        let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
        if state.update_downloading {
            None
        } else if let Some(info) = state.update.clone() {
            let ready = state.update_ready;
            if info.velopack_update.is_some() && !ready {
                state.update_downloading = true;
                state.update_progress = Some(0);
                state.dirty = true;
            }
            Some((info, ready))
        } else {
            None
        }
    };
    let Some((info, ready)) = maybe_action else {
        return;
    };
    if let Some(vp_info) = info.velopack_update {
        let svc = Arc::clone(service);
        let ui_clone = Arc::clone(ui);
        let fallback_url = info.release_url.clone();
        let prog_tx = if ready {
            None
        } else {
            let ui_progress = Arc::clone(ui);
            let (tx, rx) = mpsc::channel::<i16>();
            thread::spawn(move || {
                let mut last_pct: i16 = -1;
                while let Ok(pct) = rx.recv() {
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
            Some(tx)
        };
        wake_ui(wake_hwnd);
        thread::spawn(move || {
            svc.logger.log(
                "INFO",
                "Starting Velopack in-app update",
                LogFields {
                    outcome: Some("update_applying"),
                    ..Default::default()
                },
            );
            if let Err(err) = apply_velopack_update(&vp_info, prog_tx) {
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

fn spawn_update_check(service: Arc<CapyFiService>, ui: Arc<Mutex<UiState>>, wake_hwnd: isize) {
    thread::spawn(move || {
        let Some(info) = check_latest_release(APP_VERSION) else {
            return;
        };
        let version = info.latest_version.clone();
        if let Some(vp_info) = info.velopack_update.clone() {
            let msg = format!("Downloading update silently in background: v{version}");
            service.logger.log(
                "INFO",
                &msg,
                LogFields {
                    outcome: Some("update_downloading"),
                    ..Default::default()
                },
            );
            match download_velopack_update(&vp_info, None) {
                Ok(()) => {
                    if let Err(err) = wait_exit_then_apply_velopack_update(&vp_info) {
                        let warn = format!("Failed to register exit update v{version}: {err}");
                        service.logger.log(
                            "WARNING",
                            &warn,
                            LogFields {
                                outcome: Some("update_stage_error"),
                                ..Default::default()
                            },
                        );
                    }
                    let ready_msg = format!("Update staged for next exit: v{version}");
                    service.logger.log(
                        "INFO",
                        &ready_msg,
                        LogFields {
                            outcome: Some("update_staged"),
                            ..Default::default()
                        },
                    );
                    let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
                    state.update = Some(info);
                    state.update_ready = true;
                    state.dirty = true;
                }
                Err(err) => {
                    let warn = format!("Silent background update failed for v{version}: {err}");
                    service.logger.log(
                        "WARNING",
                        &warn,
                        LogFields {
                            outcome: Some("update_download_error"),
                            ..Default::default()
                        },
                    );
                    let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
                    state.update = Some(info);
                    state.dirty = true;
                }
            }
        } else {
            let msg = format!("Update available (portable): v{version}");
            service.logger.log(
                "INFO",
                &msg,
                LogFields {
                    outcome: Some("update_available"),
                    ..Default::default()
                },
            );
            let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
            state.update = Some(info);
            state.dirty = true;
        }
        wake_ui(wake_hwnd);
    });
}

fn maybe_show_welcome_toast(service: &Arc<CapyFiService>, app_root: &Path, log_path: &Path) {
    let welcome_marker = log_path
        .parent()
        .map(|p| p.join(".welcomed"))
        .unwrap_or_else(|| app_root.join(".welcomed"));
    if welcome_marker.exists() {
        return;
    }
    if let Some(parent) = welcome_marker.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let _ = std::fs::write(&welcome_marker, "shown");
    let root = app_root.to_path_buf();
    let svc = Arc::clone(service);
    thread::spawn(move || {
        if let Err(err) = show_info_toast(
            &root,
            "CapyFi đang hoạt động",
            "Biểu tượng CapyFi đã sẵn sàng trong khay hệ thống.",
        ) {
            log_toast_error(&svc, &err);
        }
    });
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

fn spawn_poll_worker(
    service: Arc<CapyFiService>,
    ui: Arc<Mutex<UiState>>,
    stop_flag: Arc<AtomicBool>,
    wlan_rx: mpsc::Receiver<()>,
    wake_hwnd: isize,
) {
    let poll_interval = service.config.global_cfg.poll_interval_seconds;
    thread::spawn(move || {
        let mut reason: &'static str = "tray_poll";
        while !stop_flag.load(Ordering::Relaxed) {
            let paused = ui.lock().unwrap_or_else(|e| e.into_inner()).paused;
            if !paused {
                trigger_cycle(Arc::clone(&service), Arc::clone(&ui), reason, wake_hwnd);
            } else if reason == "wlan_event" {
                let ssid = service.resolve_ssid(true);
                let managed = ssid
                    .as_deref()
                    .and_then(|s| service.config.match_profile(s))
                    .is_some();
                let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
                let next_ssid = ssid.unwrap_or_default();
                if state.ssid != next_ssid || state.ssid_managed != managed {
                    state.ssid = next_ssid;
                    state.ssid_managed = managed;
                    state.dirty = true;
                    drop(state);
                    wake_ui(wake_hwnd);
                }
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

fn spawn_update_loop(
    service: Arc<CapyFiService>,
    ui: Arc<Mutex<UiState>>,
    stop_flag: Arc<AtomicBool>,
    wake_hwnd: isize,
) {
    thread::spawn(move || {
        let mut elapsed: u64 = 0;
        while !stop_flag.load(Ordering::Relaxed) {
            thread::sleep(Duration::from_secs(UPDATE_LOOP_SLEEP_SECS));
            if stop_flag.load(Ordering::Relaxed) {
                break;
            }
            elapsed += UPDATE_LOOP_SLEEP_SECS;
            if elapsed < UPDATE_CHECK_INTERVAL_SECS {
                continue;
            }
            elapsed = 0;
            let should_check = {
                let state = ui.lock().unwrap_or_else(|e| e.into_inner());
                state.check_updates && !state.update_ready && !state.update_downloading
            };
            if should_check {
                spawn_update_check(Arc::clone(&service), Arc::clone(&ui), wake_hwnd);
            }
        }
    });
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
    let ui = Arc::new(Mutex::new(UiState::new(initial_check_updates)));
    let mut tray_menu = TrayMenu::build(&service, initial_check_updates);
    let icons = TrayIcons::load();
    let tray_icon = TrayIconBuilder::new()
        .with_menu(Box::new(tray_menu.menu.clone()))
        .with_tooltip("CapyFi")
        .with_icon(icons.for_status("idle"))
        .with_menu_on_left_click(true)
        .build()
        .expect("failed to build tray icon");

    let (menu_tx, menu_rx) = mpsc::channel();
    MenuEvent::set_event_handler(Some(move |event| {
        let _ = menu_tx.send(event);
        wake_ui(wake_hwnd);
    }));

    let (wlan_tx, wlan_rx) = mpsc::channel();
    let _wlan_watcher = start_wlan_watcher(wlan_tx);
    let stop_flag = Arc::new(AtomicBool::new(false));
    spawn_poll_worker(
        Arc::clone(&service),
        Arc::clone(&ui),
        Arc::clone(&stop_flag),
        wlan_rx,
        wake_hwnd,
    );

    if initial_check_updates {
        spawn_update_check(Arc::clone(&service), Arc::clone(&ui), wake_hwnd);
    }
    spawn_update_loop(
        Arc::clone(&service),
        Arc::clone(&ui),
        Arc::clone(&stop_flag),
        wake_hwnd,
    );
    maybe_show_welcome_toast(&service, &app_root, &log_path);

    unsafe {
        let mut msg: MSG = std::mem::zeroed();
        let mut last_power_resume: Option<Instant> = None;
        while !stop_flag.load(Ordering::Relaxed) {
            let status = GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0);
            if status <= 0 || msg.message == WM_QUIT {
                stop_flag.store(true, Ordering::Relaxed);
                break;
            }
            if msg.message == WM_APP_POWER_RESUME {
                let debounced = last_power_resume
                    .map(|t| t.elapsed() < Duration::from_secs(POWER_RESUME_DEBOUNCE_SECS))
                    .unwrap_or(false);
                if !debounced {
                    last_power_resume = Some(Instant::now());
                    let is_paused = ui.lock().unwrap_or_else(|e| e.into_inner()).paused;
                    if !is_paused {
                        service.reset_all_backoff();
                        service.logger.log(
                            "INFO",
                            "System resumed from sleep; scheduling Wi-Fi check",
                            LogFields {
                                outcome: Some("power_resume"),
                                ..Default::default()
                            },
                        );
                        let svc = Arc::clone(&service);
                        let ui_clone = Arc::clone(&ui);
                        let stop_clone = Arc::clone(&stop_flag);
                        thread::spawn(move || {
                            thread::sleep(Duration::from_millis(POWER_RESUME_DELAY_MS));
                            if !stop_clone.load(Ordering::Relaxed) {
                                trigger_cycle(svc, ui_clone, "power_resume", wake_hwnd);
                            }
                        });
                    }
                }
            } else if msg.message != WM_APP_WAKE {
                TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }

            while let Ok(event) = menu_rx.try_recv() {
                let id = &event.id.0;
                if id == &tray_menu.reconnect_item.id().0 {
                    let svc = Arc::clone(&service);
                    let ui_clone = Arc::clone(&ui);
                    ui_clone.lock().unwrap_or_else(|e| e.into_inner()).paused = false;
                    thread::spawn(move || trigger_cycle(svc, ui_clone, "tray_manual", wake_hwnd));
                } else if id == &tray_menu.pause_item.id().0 {
                    toggle_pause(&service, &ui, wake_hwnd);
                } else if id == &tray_menu.log_item.id().0 {
                    open_path(&log_path);
                } else if id == &tray_menu.config_item.id().0 {
                    open_path(&config_path);
                } else if id == &tray_menu.github_item.id().0 {
                    open_shell_target(&format!("https://github.com/{DEFAULT_UPDATE_REPO}"));
                } else if id == &tray_menu.update_item.id().0 {
                    trigger_update_download(&service, &ui, wake_hwnd);
                } else if id == &tray_menu.autostart_item.id().0 {
                    let target = !is_autostart_enabled();
                    match set_autostart(target) {
                        Ok(()) => {
                            tray_menu.autostart_item.set_checked(target);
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
                            tray_menu.autostart_item.set_checked(is_autostart_enabled());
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
                } else if id == &tray_menu.update_toggle_item.id().0 {
                    let enabled = {
                        let mut state = ui.lock().unwrap_or_else(|e| e.into_inner());
                        state.check_updates = !state.check_updates;
                        state.check_updates
                    };
                    tray_menu.update_toggle_item.set_checked(enabled);
                    let _ = persist_check_updates(&config_path, enabled);
                    if enabled {
                        spawn_update_check(Arc::clone(&service), Arc::clone(&ui), wake_hwnd);
                    }
                } else if let Some((profile_name, check_item)) = tray_menu.profile_items.get(id) {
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
                } else if id == &tray_menu.quit_item.id().0 {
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
                tray_menu.apply_snapshot(&snap);
                let _ = tray_icon.set_tooltip(Some(snap.tooltip_text()));
                let _ = tray_icon.set_icon(Some(icons.for_status(&snap.status)));
            }
        }

        if !event_hwnd.is_null() {
            DestroyWindow(event_hwnd);
        }
    }
}
