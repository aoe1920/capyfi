#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod config;
mod logger;
mod probe;
mod profiles;
mod rate_limiter;
mod service;
mod tray;
mod updater;
mod windows;

use config::load_config;
use logger::{LogFields, RotatingLogger};
use service::PortalKeeperService;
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

fn resolve_runtime_path(raw: &Path, app_root: &Path) -> PathBuf {
    if raw.is_absolute() {
        raw.to_path_buf()
    } else {
        app_root.join(raw)
    }
}

fn main() {
    velopack::VelopackApp::build().run();

    let args: Vec<String> = env::args().collect();
    let once_mode = args.iter().any(|a| a == "--once");

    let app_root = get_app_root();
    let config_path = app_root.join("config").join("profiles.yaml");
    let config = match load_config(&config_path) {
        Ok(c) => c,
        Err(err) => {
            let fallback_log = RotatingLogger::new(
                app_root.join("logs").join("auto_wifi.log"),
                5_242_880,
                3,
            );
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

    let log_path = resolve_runtime_path(&config.global_cfg.log_file, &app_root);
    let logger = Arc::new(RotatingLogger::new(
        log_path.clone(),
        config.global_cfg.log_max_bytes,
        config.global_cfg.log_backup_count,
    ));

    if !acquire_single_instance("Local\\PortalKeeperSingleInstance") {
        logger.log(
            "WARNING",
            "Another PortalKeeper instance is already running",
            LogFields {
                outcome: Some("locked"),
                ..Default::default()
            },
        );
        std::process::exit(1);
    }

    let service = Arc::new(PortalKeeperService::new(config, Arc::clone(&logger)));
    if once_mode {
        service.run_cycle("cli_once");
        return;
    }

    tray::run_tray(service, app_root, config_path, log_path);
}

#[cfg(test)]
mod tests {
    use crate::probe::extract_html_redirect;
    use crate::profiles::{extract_awing_redirect_url, parse_html_form};
    use crate::rate_limiter::RateLimiter;
    use crate::updater::is_newer_version;
    use crate::windows::parse_netsh_ssid;

    #[test]
    fn test_parse_netsh_ssid() {
        let connected = "    State : connected\n    SSID : Free Wi-MESH - Rescue\n";
        assert_eq!(
            parse_netsh_ssid(connected).as_deref(),
            Some("Free Wi-MESH - Rescue")
        );
        let disconnected = "    State : disconnected\n";
        assert!(parse_netsh_ssid(disconnected).is_none());
    }

    #[test]
    fn test_extract_redirects_and_awing_wifi_info() {
        let js = r#"<script>window.location.replace("http://v1.awingconnect.vn/login?serial=AA:BB")</script>"#;
        assert_eq!(
            extract_html_redirect(js, "http://186.186.0.1/login").as_deref(),
            Some("http://v1.awingconnect.vn/login?serial=AA:BB")
        );

        let wifi_info = r#"<script>const wifiInfo={identity:"PC-WIRE",mac:"AA:BB:CC:DD:EE:FF",ip:"186.186.4.100","link-orig":"http://connectivitycheck.gstatic.com/generate_204","link-login-only":"http://186.186.0.1/login"}</script>"#;
        let built = extract_awing_redirect_url(
            wifi_info,
            "http://186.186.0.1/login",
            Some("AA:11:22:33:44:55"),
        )
        .unwrap();
        assert!(built.contains("v1.awingconnect.vn/login?"));
        assert!(built.contains("serial=AA%3A11%3A22%3A33%3A44%3A55"));
        assert!(built.contains("client_mac=AA%3ABB%3ACC%3ADD%3AEE%3AFF"));
        assert!(built.contains("client_ip=186.186.4.100"));
    }

    #[test]
    fn test_parse_html_form() {
        let html = r#"<form id="frmLogin" method="post" action="http://186.186.0.1/login"><input type="hidden" name="username" value="u1"><input type="hidden" name="password" value="p1"></form>"#;
        let form = parse_html_form(html, "http://v1.awingconnect.vn/login").unwrap();
        assert_eq!(form.method, "POST");
        assert_eq!(form.action_url, "http://186.186.0.1/login");
        assert_eq!(form.fields.get("username").map(|s| s.as_str()), Some("u1"));
        assert_eq!(form.fields.get("password").map(|s| s.as_str()), Some("p1"));
    }

    #[test]
    fn test_rate_limiter_and_reset() {
        let mut limiter = RateLimiter::new(10, 300, 2.0);
        assert!(limiter.can_attempt("ktx_awing", None).0);
        assert_eq!(limiter.record_failure("ktx_awing", None), 60.0);
        assert!(limiter.has_failures("ktx_awing"));
        assert!(!limiter.can_attempt("ktx_awing", None).0);
        assert_eq!(limiter.record_failure("ktx_awing", None), 120.0);
        limiter.reset_all_failures();
        assert!(!limiter.has_failures("ktx_awing"));
    }

    #[test]
    fn test_version_comparison() {
        assert!(is_newer_version("0.1.1", "v0.2.0"));
        assert!(!is_newer_version("0.2.0", "v0.2.0"));
        assert!(!is_newer_version("0.2.0", "v0.1.9"));
        assert!(!is_newer_version("0.2.0", ""));
    }
}
