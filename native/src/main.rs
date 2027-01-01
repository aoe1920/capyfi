#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod config;
mod logger;
mod probe;
mod profiles;
mod rate_limiter;
mod service;
mod toast;
mod tray;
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
                RotatingLogger::new(data_root.join("logs").join("auto_wifi.log"), 5_242_880, 3);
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

#[cfg(test)]
mod tests {
    use crate::config::{
        load_config, persist_check_updates, persist_profile_enabled, AppConfig, GlobalConfig,
        HttpProfileConfig, ProbeEndpointConfig, ProfileConfig,
    };
    use crate::logger::RotatingLogger;
    use crate::probe::{extract_html_redirect, ConnectivityProbe};
    use crate::profiles::{
        authenticate_profile, extract_awing_redirect_url, fetch_awing_campaign_form,
        parse_html_form,
    };
    use crate::rate_limiter::RateLimiter;
    use crate::service::CapyFiService;
    use crate::updater::is_newer_version;
    use crate::windows::{build_autostart_command, decode_dot11_ssid};
    use crate::{ensure_user_config, is_velopack_install, resolve_data_root};
    use std::collections::HashMap;
    use std::fs;
    use std::io::{Read, Write};
    use std::net::TcpListener;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::Arc;
    use std::thread;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn unique_temp_dir(label: &str) -> PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let dir = std::env::temp_dir().join(format!("capyfi_test_{label}_{nanos}"));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn read_http_request(stream: &mut std::net::TcpStream) -> String {
        let mut data = Vec::new();
        let mut chunk = [0u8; 4096];
        let mut header_end: Option<usize> = None;
        let mut content_length: usize = 0;

        loop {
            let n = match stream.read(&mut chunk) {
                Ok(0) | Err(_) => break,
                Ok(n) => n,
            };
            data.extend_from_slice(&chunk[..n]);
            if header_end.is_none() {
                if let Some(pos) = data.windows(4).position(|w| w == b"\r\n\r\n") {
                    header_end = Some(pos + 4);
                    let headers = String::from_utf8_lossy(&data[..pos]);
                    for line in headers.lines() {
                        if let Some(val) = line
                            .split_once(':')
                            .filter(|(k, _)| k.trim().eq_ignore_ascii_case("content-length"))
                            .map(|(_, v)| v.trim())
                        {
                            content_length = val.parse::<usize>().unwrap_or(0);
                        }
                    }
                }
            }
            if let Some(end) = header_end {
                if data.len() >= end + content_length {
                    break;
                }
            }
        }
        String::from_utf8_lossy(&data).to_string()
    }

    fn spawn_http_server<F>(max_requests: usize, handler: F) -> (String, thread::JoinHandle<()>)
    where
        F: Fn(usize, &str) -> String + Send + 'static,
    {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let handle = thread::spawn(move || {
            for idx in 0..max_requests {
                let Ok((mut stream, _)) = listener.accept() else {
                    break;
                };
                let req = read_http_request(&mut stream);
                let resp = handler(idx, &req);
                let _ = stream.write_all(resp.as_bytes());
                let _ = stream.flush();
            }
        });
        (format!("http://127.0.0.1:{}", addr.port()), handle)
    }

    fn make_global_cfg(
        primary_url: String,
        fallback_url: String,
        log_file: PathBuf,
    ) -> GlobalConfig {
        GlobalConfig {
            poll_interval_seconds: 5,
            min_cooldown_seconds: 60,
            max_backoff_seconds: 900,
            backoff_multiplier: 2.0,
            probe_timeout_seconds: 5.0,
            check_updates_on_startup: true,
            log_file,
            log_max_bytes: 1_048_576,
            log_backup_count: 1,
            primary_probe: ProbeEndpointConfig {
                url: primary_url,
                expected_status: 204,
                expected_body: None,
            },
            fallback_probe: ProbeEndpointConfig {
                url: fallback_url,
                expected_status: 200,
                expected_body: Some("Microsoft Connect Test".to_string()),
            },
        }
    }

    #[test]
    fn test_decode_dot11_ssid() {
        assert_eq!(
            decode_dot11_ssid(b"Free Wi-MESH - Rescue").as_deref(),
            Some("Free Wi-MESH - Rescue")
        );
        assert!(decode_dot11_ssid(b"").is_none());
        assert!(decode_dot11_ssid(b"   ").is_none());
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
        assert!(is_newer_version("0.2.2", "v0.2.10"));
    }

    #[test]
    fn test_velopack_data_root_and_autostart_command() {
        let root = unique_temp_dir("velopack");
        let current = root.join("current");
        fs::create_dir_all(&current).unwrap();
        assert!(!is_velopack_install(&current));
        assert_eq!(resolve_data_root(&current), current);

        let exe_portable = current.join("CapyFi.exe");
        assert_eq!(
            build_autostart_command(&exe_portable),
            format!("\"{}\"", exe_portable.to_string_lossy())
        );

        let update_exe = root.join("Update.exe");
        fs::write(&update_exe, "stub").unwrap();
        assert!(is_velopack_install(&current));
        let data_root = resolve_data_root(&current);
        assert_eq!(data_root, root.join("data"));
        assert_eq!(
            build_autostart_command(&exe_portable),
            format!(
                "\"{}\" --processStart \"CapyFi.exe\"",
                update_exe.to_string_lossy()
            )
        );

        let bundled_cfg = current.join("config").join("profiles.yaml");
        fs::create_dir_all(bundled_cfg.parent().unwrap()).unwrap();
        fs::write(&bundled_cfg, "sample: true\n").unwrap();
        let target_cfg = ensure_user_config(&current, &data_root);
        assert_eq!(target_cfg, data_root.join("config").join("profiles.yaml"));
        assert_eq!(fs::read_to_string(&target_cfg).unwrap(), "sample: true\n");

        fs::write(&target_cfg, "sample: user_edited\n").unwrap();
        let again = ensure_user_config(&current, &data_root);
        assert_eq!(fs::read_to_string(&again).unwrap(), "sample: user_edited\n");

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn test_config_load_labels_and_persistence() {
        let dir = unique_temp_dir("config");
        let cfg_path = dir.join("profiles.yaml");
        let yaml = r#"
global:
  poll_interval_seconds: 0
  min_cooldown_seconds: 10
  max_backoff_seconds: 20
  backoff_multiplier: 0.5
  probe_timeout_seconds: 0.1
  check_updates_on_startup: true
  probe_endpoints:
    primary:
      url: "http://127.0.0.1/204"
      expected_status: 204
    fallback:
      url: "http://127.0.0.1/txt"
      expected_status: 200
      expected_body: "ok"
profiles:
  hcmus_wifi:
    enabled: true
    display_name: "HCMUS Campus"
    ssids:
      - "HCMUS-Student"
    portal_url: "http://10.232.0.1:8000/index.html"
    strategy: "hcmus_wifi"
    cooldown_seconds: 5
  custom_wifi:
    enabled: false
    ssids:
      - "Cafe-A"
      - "Cafe-B"
"#;
        fs::write(&cfg_path, yaml).unwrap();

        let cfg = load_config(&cfg_path).unwrap();
        assert_eq!(cfg.global_cfg.poll_interval_seconds, 1);
        assert_eq!(cfg.global_cfg.min_cooldown_seconds, 60);
        assert_eq!(cfg.global_cfg.max_backoff_seconds, 60);
        assert_eq!(cfg.global_cfg.backoff_multiplier, 1.0);
        assert_eq!(cfg.global_cfg.probe_timeout_seconds, 0.5);

        let hcmus = cfg.match_profile("  hcmus-student  ").unwrap();
        assert_eq!(hcmus.menu_label(), "HCMUS Campus");
        assert_eq!(hcmus.cooldown_seconds, 60);

        let custom = cfg.match_profile("cafe-b").unwrap();
        assert_eq!(custom.menu_label(), "Cafe-A / Cafe-B");
        assert_eq!(custom.strategy, "custom_wifi");

        persist_check_updates(&cfg_path, false).unwrap();
        persist_profile_enabled(&cfg_path, "hcmus_wifi", false).unwrap();
        let reloaded = load_config(&cfg_path).unwrap();
        assert!(!reloaded.global_cfg.check_updates_on_startup);
        assert!(!reloaded.match_profile("HCMUS-Student").unwrap().enabled);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_probe_detects_online_and_captive_redirect() {
        let (base_online, h1) = spawn_http_server(1, |_, _| {
            "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".to_string()
        });
        let probe = ConnectivityProbe::new(&make_global_cfg(
            format!("{base_online}/generate_204"),
            format!("{base_online}/fallback"),
            PathBuf::from("logs/test.log"),
        ));
        let online_res = probe.check();
        assert!(online_res.online);
        assert!(!online_res.captive_detected);
        assert_eq!(online_res.http_status, Some(204));
        h1.join().unwrap();

        let (base_captive, h2) = spawn_http_server(1, |_, _| {
            "HTTP/1.1 302 Found\r\nLocation: http://186.186.0.1/login\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".to_string()
        });
        let captive_probe = ConnectivityProbe::new(&make_global_cfg(
            format!("{base_captive}/generate_204"),
            format!("{base_captive}/fallback"),
            PathBuf::from("logs/test.log"),
        ));
        let captive_res = captive_probe.check();
        assert!(!captive_res.online);
        assert!(captive_res.captive_detected);
        assert_eq!(
            captive_res.redirect_url.as_deref(),
            Some("http://186.186.0.1/login")
        );
        h2.join().unwrap();
    }

    #[test]
    fn test_authenticate_hcmus_parity() {
        let (base, handle) = spawn_http_server(2, |idx, req| {
            let lowered = req.to_lowercase();
            assert!(lowered.contains("post /custom/logon"));
            assert!(lowered.contains("x-requested-with: xmlhttprequest"));
            let body = if idx == 0 {
                r#"{"clientState":"NOT_AUTHORIZED"}"#
            } else {
                r#"{"clientState":"AUTHORIZED"}"#
            };
            format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                body.len()
            )
        });

        let profile = ProfileConfig {
            name: "hcmus_wifi".to_string(),
            enabled: true,
            display_name: None,
            ssids: vec!["HCMUS-Student".to_string()],
            portal_url: format!("{base}/index.html"),
            strategy: "hcmus_wifi".to_string(),
            cooldown_seconds: 60,
            timeout_seconds: 5.0,
            http: HttpProfileConfig {
                method: "POST".to_string(),
                submit_url: format!("{base}/custom/logon"),
                logon_path: "/api/captiveportal/access/logon/".to_string(),
                default_serial: String::new(),
                countdown_seconds: 0.0,
                extra_payload: HashMap::new(),
            },
        };

        let rejected = authenticate_profile(&profile, None);
        assert!(!rejected.success);
        assert_eq!(rejected.http_status, Some(200));

        let accepted = authenticate_profile(&profile, None);
        assert!(accepted.success);
        assert_eq!(accepted.http_status, Some(200));

        handle.join().unwrap();
    }

    #[test]
    fn test_service_run_cycle_state_machine() {
        let dir = unique_temp_dir("service");
        let log_path = dir.join("service.log");
        let auth_hits = Arc::new(AtomicUsize::new(0));
        let auth_hits_clone = Arc::clone(&auth_hits);

        let (base, handle) = spawn_http_server(6, move |_, req| {
            if req.starts_with("POST /logon") {
                auth_hits_clone.fetch_add(1, Ordering::SeqCst);
                let body = r#"{"clientState":"AUTHORIZED"}"#;
                return format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                    body.len()
                );
            }
            if req.starts_with("GET /probe") {
                if auth_hits_clone.load(Ordering::SeqCst) == 0 {
                    return "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1/portal\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".to_string();
                }
                return "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    .to_string();
            }
            "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".to_string()
        });

        let cfg = AppConfig {
            global_cfg: make_global_cfg(
                format!("{base}/probe"),
                format!("{base}/fallback"),
                log_path.clone(),
            ),
            profiles: vec![ProfileConfig {
                name: "hcmus_wifi".to_string(),
                enabled: false,
                display_name: None,
                ssids: vec!["HCMUS-Student".to_string()],
                portal_url: format!("{base}/index.html"),
                strategy: "hcmus_wifi".to_string(),
                cooldown_seconds: 60,
                timeout_seconds: 5.0,
                http: HttpProfileConfig {
                    method: "POST".to_string(),
                    submit_url: format!("{base}/logon"),
                    logon_path: String::new(),
                    default_serial: String::new(),
                    countdown_seconds: 0.0,
                    extra_payload: HashMap::new(),
                },
            }],
        };

        let logger = Arc::new(RotatingLogger::new(log_path.clone(), 1_048_576, 1));
        let service = CapyFiService::with_ssid_provider(
            cfg,
            logger,
            Arc::new(|| Some("HCMUS-Student".to_string())),
        );

        let paused = service.run_cycle("tray_poll");
        assert_eq!(paused.status, "profile_paused");
        assert_eq!(auth_hits.load(Ordering::SeqCst), 0);

        assert!(service.toggle_profile("hcmus_wifi"));
        let reconnected = service.run_cycle("tray_poll");
        assert_eq!(reconnected.status, "reconnected");
        assert_eq!(auth_hits.load(Ordering::SeqCst), 1);

        let online_1 = service.run_cycle("tray_poll");
        let online_2 = service.run_cycle("tray_poll");
        assert_eq!(online_1.status, "online");
        assert_eq!(online_2.status, "online");

        handle.join().unwrap();

        let log_content = fs::read_to_string(&log_path).unwrap();
        let online_log_count = log_content
            .lines()
            .filter(|line| line.contains(r#""outcome":"online""#))
            .count();
        assert_eq!(online_log_count, 1);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_ktx_awing_campaign_ajax_flow() {
        let (base, handle) = spawn_http_server(3, |_, req| {
            let body = if req.starts_with("POST /Home/VerifyUrl") {
                r#"{"token":"tok1","captiveContext":{"customer":{"name":"tester"}}}"#.to_string()
            } else if req.starts_with("POST /Content/GetCustomer") {
                r#"{"token":"tok2","captiveContext":{"customer":{"name":"tester"}}}"#.to_string()
            } else if req.starts_with("POST /Content/GetCampaignHtml") {
                r#"{"captiveContext":{"contentAuthenForm":"<form method='post' action='/submit'><input type='hidden' name='username' value='u_awing'><input type='hidden' name='password' value='p_awing'></form>"}}"#.to_string()
            } else {
                String::new()
            };
            format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                body.len()
            )
        });

        let agent = ureq::config::Config::builder()
            .http_status_as_error(false)
            .build()
            .new_agent();
        let page_url = format!("{base}/login?serial=AA:BB");
        let form = fetch_awing_campaign_form(&agent, &page_url).unwrap();
        assert_eq!(form.method, "POST");
        assert_eq!(form.action_url, format!("{base}/submit"));
        assert_eq!(
            form.fields.get("username").map(String::as_str),
            Some("u_awing")
        );
        assert_eq!(
            form.fields.get("password").map(String::as_str),
            Some("p_awing")
        );
        handle.join().unwrap();
    }

    #[test]
    fn test_authenticate_ktx_awing_static_form_flow() {
        let (base, handle) = spawn_http_server(2, |_, req| {
            if req.starts_with("GET /login") {
                let html = r#"<form method="post" action="/submit"><input type="hidden" name="token" value="abc123"></form>"#;
                return format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{html}",
                    html.len()
                );
            }
            assert!(req.starts_with("POST /submit"));
            assert!(req.contains("token=abc123"));
            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".to_string()
        });

        let profile = ProfileConfig {
            name: "ktx_awing".to_string(),
            enabled: true,
            display_name: None,
            ssids: vec!["Free Wi-MESH - Rescue".to_string()],
            portal_url: format!("{base}/login"),
            strategy: "ktx_awing".to_string(),
            cooldown_seconds: 60,
            timeout_seconds: 5.0,
            http: HttpProfileConfig {
                method: "POST".to_string(),
                submit_url: String::new(),
                logon_path: String::new(),
                default_serial: String::new(),
                countdown_seconds: 0.0,
                extra_payload: HashMap::new(),
            },
        };

        let res = authenticate_profile(&profile, None);
        assert!(res.success);
        assert_eq!(res.http_status, Some(200));
        handle.join().unwrap();
    }

    #[test]
    fn test_authenticate_generic_form_flow() {
        let (base, handle) = spawn_http_server(2, |_, req| {
            if req.starts_with("GET /portal") {
                let html = r#"<form method="post" action="/accept"><input type="hidden" name="session" value="xyz789"></form>"#;
                return format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{html}",
                    html.len()
                );
            }
            assert!(req.starts_with("POST /accept"));
            assert!(req.contains("session=xyz789"));
            assert!(req.contains("agree=1"));
            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".to_string()
        });

        let mut extra_payload = HashMap::new();
        extra_payload.insert("agree".to_string(), "1".to_string());

        let profile = ProfileConfig {
            name: "cafe_wifi".to_string(),
            enabled: true,
            display_name: Some("Cafe Guest".to_string()),
            ssids: vec!["Cafe-Guest".to_string()],
            portal_url: format!("{base}/portal"),
            strategy: "generic_form".to_string(),
            cooldown_seconds: 60,
            timeout_seconds: 5.0,
            http: HttpProfileConfig {
                method: "POST".to_string(),
                submit_url: String::new(),
                logon_path: String::new(),
                default_serial: String::new(),
                countdown_seconds: 0.0,
                extra_payload,
            },
        };

        let res = authenticate_profile(&profile, None);
        assert!(res.success);
        assert_eq!(res.http_status, Some(200));
        handle.join().unwrap();
    }

    #[test]
    fn test_build_update_toast_xml() {
        let in_app = crate::toast::build_update_toast_xml("1.0.3", true);
        assert!(in_app.contains("v1.0.3"));
        assert!(in_app.contains("tự động"));
        let browser = crate::toast::build_update_toast_xml("1.0.3&<x>", false);
        assert!(browser.contains("1.0.3&amp;&lt;x&gt;"));
        assert!(browser.contains("trang tải xuống"));
    }
}
