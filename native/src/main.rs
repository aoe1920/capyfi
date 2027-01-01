#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod config;
mod logger;
mod probe;
mod profiles;
mod rate_limiter;
mod service;
#[cfg(test)]
mod tests;
mod toast;
mod tray;
mod tray_ui;
mod updater;
mod windows;

use config::load_config;
use logger::{LogFields, RotatingLogger};
use service::CapyFiService;
use std::env;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use windows::acquire_single_instance;

fn get_app_root() -> PathBuf {
    env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(|d| d.to_path_buf()))
        .unwrap_or_else(|| PathBuf::from("."))
}

pub fn is_velopack_install(app_root: &Path) -> bool {
    app_root
        .parent()
        .map(|parent| parent.join("Update.exe").exists())
        .unwrap_or(false)
}

pub fn resolve_data_root(app_root: &Path) -> PathBuf {
    if is_velopack_install(app_root) {
        if let Some(parent) = app_root.parent() {
            return parent.join("data");
        }
    }
    app_root.to_path_buf()
}

pub fn ensure_user_config(app_root: &Path, data_root: &Path) -> PathBuf {
    let target = data_root.join("config").join("profiles.yaml");
    if !target.exists() && data_root != app_root {
        let bundled = app_root.join("config").join("profiles.yaml");
        if bundled.exists() {
            if let Some(parent) = target.parent() {
                let _ = std::fs::create_dir_all(parent);
            }
            let _ = std::fs::copy(&bundled, &target);
        }
    }
    target
}

fn resolve_runtime_path(raw: &Path, data_root: &Path) -> PathBuf {
    if raw.is_absolute() {
        raw.to_path_buf()
    } else {
        data_root.join(raw)
    }
}

fn main() {
    velopack::VelopackApp::build()
        .on_after_install_fast_callback(|_| {
            let _ = windows::set_autostart(true);
        })
        .on_before_uninstall_fast_callback(|_| {
            let _ = windows::set_autostart(false);
        })
        .run();

    let args: Vec<String> = env::args().collect();
    let once_mode = args.iter().any(|a| a == "--once");

    let app_root = get_app_root();
    let data_root = resolve_data_root(&app_root);
    let config_path = ensure_user_config(&app_root, &data_root);
    let config = match load_config(&config_path) {
        Ok(c) => c,
        Err(err) => {
            let fallback_log =
                RotatingLogger::new(data_root.join("logs").join("capyfi.log"), 5_242_880, 3);
            fallback_log.log(
                "ERROR",
                &err,
                LogFields {
                    outcome: Some("config_error"),
                    ..Default::default()
                },
            );
            std::process::exit(1);
        }
    };

    let log_path = resolve_runtime_path(&config.global_cfg.log_file, &data_root);
    let logger = Arc::new(RotatingLogger::new(
        log_path.clone(),
        config.global_cfg.log_max_bytes,
        config.global_cfg.log_backup_count,
    ));

    if !acquire_single_instance("Local\\CapyFiSingleInstance") {
        logger.log(
            "WARNING",
            "Another CapyFi instance is already running",
            LogFields {
                outcome: Some("locked"),
                ..Default::default()
            },
        );
        std::process::exit(1);
    }

    let service = Arc::new(CapyFiService::new(config, Arc::clone(&logger)));
    if once_mode {
        service.run_cycle("cli_once");
        return;
    }

    tray::run_tray(service, app_root, config_path, log_path);
}
