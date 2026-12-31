use regex::Regex;
use std::ffi::OsStr;
use std::os::windows::ffi::OsStrExt;
use std::os::windows::process::CommandExt;
use std::path::Path;
use std::process::Command;
use std::sync::OnceLock;
use windows_sys::Win32::Foundation::{GetLastError, ERROR_ALREADY_EXISTS};
use windows_sys::Win32::System::Threading::CreateMutexW;
use windows_sys::Win32::UI::Shell::ShellExecuteW;
use windows_sys::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL;

const CREATE_NO_WINDOW: u32 = 0x0800_0000;

fn state_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?im)^\s*State\s*:\s*(.+)$").unwrap())
}

fn ssid_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?im)^\s*SSID\s*:\s*(.+)$").unwrap())
}

pub fn parse_netsh_ssid(output: &str) -> Option<String> {
    let connected = state_re()
        .captures(output)
        .map(|c| c[1].trim().to_lowercase() == "connected")
        .unwrap_or(false);
    if !connected {
        return None;
    }
    let ssid = ssid_re()
        .captures(output)
        .map(|c| c[1].trim().to_string())?;
    if ssid.is_empty() {
        None
    } else {
        Some(ssid)
    }
}

pub fn get_active_wifi_ssid() -> Option<String> {
    let output = Command::new("netsh")
        .args(["wlan", "show", "interfaces"])
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .ok()?;
    let text = String::from_utf8_lossy(&output.stdout);
    parse_netsh_ssid(&text)
}

pub fn to_wide(value: &str) -> Vec<u16> {
    OsStr::new(value).encode_wide().chain(Some(0)).collect()
}

pub fn acquire_single_instance(name: &str) -> bool {
    let wide = to_wide(name);
    unsafe {
        let handle = CreateMutexW(std::ptr::null(), 0, wide.as_ptr());
        if handle.is_null() {
            return false;
        }
        GetLastError() != ERROR_ALREADY_EXISTS
    }
}

pub fn open_shell_target(target: &str) {
    let verb = to_wide("open");
    let wide_target = to_wide(target);
    unsafe {
        ShellExecuteW(
            std::ptr::null_mut(),
            verb.as_ptr(),
            wide_target.as_ptr(),
            std::ptr::null(),
            std::ptr::null(),
            SW_SHOWNORMAL,
        );
    }
}

pub fn open_path(path: &Path) {
    if let Some(parent) = path.parent() {
        if path.extension().is_some() && !path.exists() {
            let _ = std::fs::create_dir_all(parent);
            let _ = std::fs::write(path, "");
        }
    }
    if path.exists() {
        open_shell_target(&path.to_string_lossy());
    }
}
