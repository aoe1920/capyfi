use chrono::Local;
use serde::Serialize;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::PathBuf;
use std::sync::Mutex;

#[derive(Serialize)]
struct LogEntry<'a> {
    timestamp: String,
    level: &'a str,
    logger: &'a str,
    message: &'a str,
    #[serde(skip_serializing_if = "Option::is_none")]
    ssid: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    profile: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    trigger_reason: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    http_status: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")]
    recovery_latency_ms: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    mode: Option<&'a str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    outcome: Option<&'a str>,
}

pub struct LogFields<'a> {
    pub ssid: Option<&'a str>,
    pub profile: Option<&'a str>,
    pub trigger_reason: Option<&'a str>,
    pub http_status: Option<u16>,
    pub recovery_latency_ms: Option<f64>,
    pub mode: Option<&'a str>,
    pub outcome: Option<&'a str>,
}

impl<'a> Default for LogFields<'a> {
    fn default() -> Self {
        Self {
            ssid: None,
            profile: None,
            trigger_reason: None,
            http_status: None,
            recovery_latency_ms: None,
            mode: None,
            outcome: None,
        }
    }
}

pub struct RotatingLogger {
    path: PathBuf,
    max_bytes: u64,
    backup_count: usize,
    guard: Mutex<()>,
}

impl RotatingLogger {
    pub fn new(path: PathBuf, max_bytes: u64, backup_count: usize) -> Self {
        if let Some(parent) = path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        Self {
            path,
            max_bytes,
            backup_count,
            guard: Mutex::new(()),
        }
    }

    pub fn log(&self, level: &str, message: &str, fields: LogFields<'_>) {
        let _lock = self.guard.lock().unwrap_or_else(|e| e.into_inner());
        let entry = LogEntry {
            timestamp: Local::now().format("%Y-%m-%dT%H:%M:%S%z").to_string(),
            level,
            logger: "portal_keeper",
            message,
            ssid: fields.ssid,
            profile: fields.profile,
            trigger_reason: fields.trigger_reason,
            http_status: fields.http_status,
            recovery_latency_ms: fields.recovery_latency_ms.map(|v| (v * 100.0).round() / 100.0),
            mode: fields.mode,
            outcome: fields.outcome,
        };
        let Ok(mut line) = serde_json::to_string(&entry) else {
            return;
        };
        line.push('\n');

        self.rotate_if_needed(line.len() as u64);
        if let Ok(mut file) = OpenOptions::new().create(true).append(true).open(&self.path) {
            let _ = file.write_all(line.as_bytes());
        }
    }

    fn rotate_if_needed(&self, incoming_len: u64) {
        let Ok(meta) = fs::metadata(&self.path) else {
            return;
        };
        if meta.len().saturating_add(incoming_len) <= self.max_bytes {
            return;
        }
        for idx in (1..=self.backup_count).rev() {
            let src = if idx == 1 {
                self.path.clone()
            } else {
                PathBuf::from(format!("{}.{}", self.path.display(), idx - 1))
            };
            let dst = PathBuf::from(format!("{}.{}", self.path.display(), idx));
            if src.exists() {
                let _ = fs::remove_file(&dst);
                let _ = fs::rename(&src, &dst);
            }
        }
    }
}
