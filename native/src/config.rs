use serde::Deserialize;
use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Deserialize)]
pub struct RawConfig {
    pub global: RawGlobalConfig,
    pub profiles: HashMap<String, RawProfileConfig>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct RawGlobalConfig {
    #[serde(default = "default_poll_interval")]
    pub poll_interval_seconds: u64,
    #[serde(default = "default_min_cooldown")]
    pub min_cooldown_seconds: u64,
    #[serde(default = "default_max_backoff")]
    pub max_backoff_seconds: u64,
    #[serde(default = "default_backoff_multiplier")]
    pub backoff_multiplier: f64,
    #[serde(default = "default_probe_timeout")]
    pub probe_timeout_seconds: f64,
    #[serde(default = "default_true")]
    pub check_updates_on_startup: bool,
    #[serde(default = "default_log_file")]
    pub log_file: String,
    #[serde(default = "default_log_max_bytes")]
    pub log_max_bytes: u64,
    #[serde(default = "default_log_backup_count")]
    pub log_backup_count: usize,
    pub probe_endpoints: ProbeEndpointsConfig,
}

#[derive(Debug, Clone, Deserialize)]
pub struct ProbeEndpointsConfig {
    pub primary: ProbeEndpointConfig,
    pub fallback: ProbeEndpointConfig,
}

#[derive(Debug, Clone, Deserialize)]
pub struct ProbeEndpointConfig {
    pub url: String,
    pub expected_status: u16,
    #[serde(default)]
    pub expected_body: Option<String>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct RawProfileConfig {
    #[serde(default = "default_true")]
    pub enabled: bool,
    #[serde(default)]
    pub display_name: Option<String>,
    #[serde(default)]
    pub ssids: Vec<String>,
    #[serde(default)]
    pub portal_url: String,
    #[serde(default)]
    pub strategy: String,
    #[serde(default = "default_cooldown")]
    pub cooldown_seconds: u64,
    #[serde(default = "default_timeout")]
    pub timeout_seconds: f64,
    #[serde(default)]
    pub http: HttpProfileConfig,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct HttpProfileConfig {
    #[serde(default = "default_method")]
    pub method: String,
    #[serde(default)]
    pub submit_url: String,
    #[serde(default)]
    pub logon_path: String,
    #[serde(default)]
    pub default_serial: String,
    #[serde(default)]
    pub countdown_seconds: f64,
    #[serde(default)]
    pub extra_payload: HashMap<String, String>,
}

#[derive(Debug, Clone)]
pub struct GlobalConfig {
    pub poll_interval_seconds: u64,
    pub min_cooldown_seconds: u64,
    pub max_backoff_seconds: u64,
    pub backoff_multiplier: f64,
    pub probe_timeout_seconds: f64,
    pub check_updates_on_startup: bool,
    pub log_file: PathBuf,
    pub log_max_bytes: u64,
    pub log_backup_count: usize,
    pub primary_probe: ProbeEndpointConfig,
    pub fallback_probe: ProbeEndpointConfig,
}

#[derive(Debug, Clone)]
pub struct ProfileConfig {
    pub name: String,
    pub enabled: bool,
    pub display_name: Option<String>,
    pub ssids: Vec<String>,
    pub portal_url: String,
    pub strategy: String,
    pub cooldown_seconds: u64,
    pub timeout_seconds: f64,
    pub http: HttpProfileConfig,
}

impl ProfileConfig {
    pub fn menu_label(&self) -> String {
        if let Some(label) = self
            .display_name
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
        {
            return label.to_string();
        }
        let ssids: Vec<&str> = self
            .ssids
            .iter()
            .map(|s| s.trim())
            .filter(|s| !s.is_empty())
            .collect();
        if !ssids.is_empty() {
            return ssids.join(" / ");
        }
        self.name.clone()
    }
}

#[derive(Debug, Clone)]
pub struct AppConfig {
    pub global_cfg: GlobalConfig,
    pub profiles: Vec<ProfileConfig>,
}

impl AppConfig {
    pub fn match_profile(&self, ssid: &str) -> Option<&ProfileConfig> {
        let needle = ssid.trim().to_lowercase();
        if needle.is_empty() {
            return None;
        }
        self.profiles.iter().find(|profile| {
            profile
                .ssids
                .iter()
                .any(|s| s.trim().to_lowercase() == needle)
        })
    }
}

fn default_poll_interval() -> u64 {
    5
}
fn default_min_cooldown() -> u64 {
    60
}
fn default_max_backoff() -> u64 {
    900
}
fn default_backoff_multiplier() -> f64 {
    2.0
}
fn default_probe_timeout() -> f64 {
    2.5
}
fn default_true() -> bool {
    true
}
fn default_log_file() -> String {
    "logs/auto_wifi.log".to_string()
}
fn default_log_max_bytes() -> u64 {
    5_242_880
}
fn default_log_backup_count() -> usize {
    3
}
fn default_cooldown() -> u64 {
    60
}
fn default_timeout() -> f64 {
    15.0
}
fn default_method() -> String {
    "POST".to_string()
}

pub fn load_config(path: &Path) -> Result<AppConfig, String> {
    let raw_text = fs::read_to_string(path).map_err(|e| format!("Failed to read config: {e}"))?;
    let raw: RawConfig =
        serde_yml::from_str(&raw_text).map_err(|e| format!("Failed to parse YAML: {e}"))?;

    let min_cooldown = raw.global.min_cooldown_seconds.max(60);
    let global_cfg = GlobalConfig {
        poll_interval_seconds: raw.global.poll_interval_seconds.max(1),
        min_cooldown_seconds: min_cooldown,
        max_backoff_seconds: raw.global.max_backoff_seconds.max(min_cooldown),
        backoff_multiplier: raw.global.backoff_multiplier.max(1.0),
        probe_timeout_seconds: raw.global.probe_timeout_seconds.max(0.5),
        check_updates_on_startup: raw.global.check_updates_on_startup,
        log_file: PathBuf::from(raw.global.log_file),
        log_max_bytes: raw.global.log_max_bytes.max(1024),
        log_backup_count: raw.global.log_backup_count.max(1),
        primary_probe: raw.global.probe_endpoints.primary,
        fallback_probe: raw.global.probe_endpoints.fallback,
    };

    let mut profiles: Vec<ProfileConfig> = raw
        .profiles
        .into_iter()
        .map(|(name, p)| ProfileConfig {
            strategy: if p.strategy.is_empty() {
                name.clone()
            } else {
                p.strategy
            },
            name,
            enabled: p.enabled,
            display_name: p.display_name,
            ssids: p.ssids,
            portal_url: p.portal_url,
            cooldown_seconds: p.cooldown_seconds.max(min_cooldown),
            timeout_seconds: p.timeout_seconds.max(1.0),
            http: p.http,
        })
        .collect();
    profiles.sort_by(|a, b| a.name.cmp(&b.name));

    Ok(AppConfig {
        global_cfg,
        profiles,
    })
}

pub fn persist_check_updates(path: &Path, enabled: bool) -> Result<(), String> {
    let raw_text = fs::read_to_string(path).map_err(|e| e.to_string())?;
    let mut doc: serde_yml::Value = serde_yml::from_str(&raw_text).map_err(|e| e.to_string())?;
    if let Some(global) = doc.get_mut("global").and_then(|v| v.as_mapping_mut()) {
        global.insert(
            serde_yml::Value::String("check_updates_on_startup".to_string()),
            serde_yml::Value::Bool(enabled),
        );
    }
    let out = serde_yml::to_string(&doc).map_err(|e| e.to_string())?;
    fs::write(path, out).map_err(|e| e.to_string())
}

pub fn persist_profile_enabled(
    path: &Path,
    profile_name: &str,
    enabled: bool,
) -> Result<(), String> {
    let raw_text = fs::read_to_string(path).map_err(|e| e.to_string())?;
    let mut doc: serde_yml::Value = serde_yml::from_str(&raw_text).map_err(|e| e.to_string())?;
    let Some(profiles) = doc.get_mut("profiles").and_then(|v| v.as_mapping_mut()) else {
        return Err("Missing profiles section in config".to_string());
    };
    let Some(profile) = profiles
        .get_mut(serde_yml::Value::String(profile_name.to_string()))
        .and_then(|v| v.as_mapping_mut())
    else {
        return Err(format!("Profile {profile_name} not found in config"));
    };
    profile.insert(
        serde_yml::Value::String("enabled".to_string()),
        serde_yml::Value::Bool(enabled),
    );
    let out = serde_yml::to_string(&doc).map_err(|e| e.to_string())?;
    fs::write(path, out).map_err(|e| e.to_string())
}
