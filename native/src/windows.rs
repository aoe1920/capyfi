use std::ffi::OsStr;
use std::os::windows::ffi::OsStrExt;
use std::path::Path;
use std::sync::mpsc::Sender;
use windows_sys::Win32::Foundation::{GetLastError, ERROR_ALREADY_EXISTS, ERROR_SUCCESS, HANDLE};
use windows_sys::Win32::NetworkManagement::WiFi::{
    wlan_interface_state_connected, wlan_intf_opcode_current_connection,
    wlan_notification_acm_connection_complete, wlan_notification_acm_disconnected, WlanCloseHandle,
    WlanEnumInterfaces, WlanFreeMemory, WlanOpenHandle, WlanQueryInterface,
    WlanRegisterNotification, L2_NOTIFICATION_DATA, WLAN_CONNECTION_ATTRIBUTES,
    WLAN_INTERFACE_INFO_LIST, WLAN_NOTIFICATION_SOURCE_ACM, WLAN_NOTIFICATION_SOURCE_NONE,
    WLAN_OPCODE_VALUE_TYPE,
};
use windows_sys::Win32::System::Registry::{
    RegCloseKey, RegCreateKeyExW, RegDeleteValueW, RegOpenKeyExW, RegQueryValueExW, RegSetValueExW,
    HKEY, HKEY_CURRENT_USER, KEY_QUERY_VALUE, KEY_SET_VALUE, REG_OPTION_NON_VOLATILE, REG_SZ,
};
use windows_sys::Win32::System::Threading::CreateMutexW;
use windows_sys::Win32::UI::Shell::ShellExecuteW;
use windows_sys::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL;

const RUN_KEY_PATH: &str = "Software\\Microsoft\\Windows\\CurrentVersion\\Run";
const AUTOSTART_VALUE_NAME: &str = "CapyFi";

pub fn decode_dot11_ssid(bytes: &[u8]) -> Option<String> {
    if bytes.is_empty() {
        return None;
    }
    let ssid = String::from_utf8_lossy(bytes).trim().to_string();
    if ssid.is_empty() {
        None
    } else {
        Some(ssid)
    }
}

pub struct WlanEventWatcher {
    handle: HANDLE,
    context: *mut Sender<()>,
}

unsafe impl Send for WlanEventWatcher {}

unsafe extern "system" fn wlan_notification_callback(
    data: *mut L2_NOTIFICATION_DATA,
    context: *mut core::ffi::c_void,
) {
    if data.is_null() || context.is_null() {
        return;
    }
    let event = &*data;
    if event.NotificationSource == WLAN_NOTIFICATION_SOURCE_ACM
        && (event.NotificationCode == wlan_notification_acm_connection_complete as u32
            || event.NotificationCode == wlan_notification_acm_disconnected as u32)
    {
        let sender = &*(context as *const Sender<()>);
        let _ = sender.send(());
    }
}

pub fn start_wlan_watcher(sender: Sender<()>) -> Option<WlanEventWatcher> {
    unsafe {
        let mut negotiated_version: u32 = 0;
        let mut client_handle: HANDLE = std::ptr::null_mut();
        if WlanOpenHandle(
            2,
            std::ptr::null(),
            &mut negotiated_version,
            &mut client_handle,
        ) != ERROR_SUCCESS
        {
            return None;
        }
        let context = Box::into_raw(Box::new(sender));
        let mut prev_source: u32 = 0;
        let status = WlanRegisterNotification(
            client_handle,
            WLAN_NOTIFICATION_SOURCE_ACM,
            1,
            Some(wlan_notification_callback),
            context as *const core::ffi::c_void,
            std::ptr::null(),
            &mut prev_source,
        );
        if status != ERROR_SUCCESS {
            let _ = Box::from_raw(context);
            WlanCloseHandle(client_handle, std::ptr::null());
            return None;
        }
        Some(WlanEventWatcher {
            handle: client_handle,
            context,
        })
    }
}

impl Drop for WlanEventWatcher {
    fn drop(&mut self) {
        unsafe {
            let mut prev_source: u32 = 0;
            WlanRegisterNotification(
                self.handle,
                WLAN_NOTIFICATION_SOURCE_NONE,
                1,
                None,
                std::ptr::null(),
                std::ptr::null(),
                &mut prev_source,
            );
            WlanCloseHandle(self.handle, std::ptr::null());
            if !self.context.is_null() {
                let _ = Box::from_raw(self.context);
                self.context = std::ptr::null_mut();
            }
        }
    }
}

pub fn get_active_wifi_ssid() -> Option<String> {
    unsafe {
        let mut negotiated_version: u32 = 0;
        let mut client_handle: HANDLE = std::ptr::null_mut();
        if WlanOpenHandle(
            2,
            std::ptr::null(),
            &mut negotiated_version,
            &mut client_handle,
        ) != ERROR_SUCCESS
        {
            return None;
        }

        let mut list_ptr: *mut WLAN_INTERFACE_INFO_LIST = std::ptr::null_mut();
        let enum_status = WlanEnumInterfaces(client_handle, std::ptr::null(), &mut list_ptr);
        if enum_status != ERROR_SUCCESS || list_ptr.is_null() {
            WlanCloseHandle(client_handle, std::ptr::null());
            return None;
        }

        let mut found_ssid = None;
        let count = (*list_ptr).dwNumberOfItems as usize;
        let base_ptr = (*list_ptr).InterfaceInfo.as_ptr();
        for idx in 0..count {
            let iface = &*base_ptr.add(idx);
            if iface.isState != wlan_interface_state_connected {
                continue;
            }
            let mut data_size: u32 = 0;
            let mut data_ptr: *mut core::ffi::c_void = std::ptr::null_mut();
            let mut value_type: WLAN_OPCODE_VALUE_TYPE = 0;
            let query_status = WlanQueryInterface(
                client_handle,
                &iface.InterfaceGuid,
                wlan_intf_opcode_current_connection,
                std::ptr::null(),
                &mut data_size,
                &mut data_ptr,
                &mut value_type,
            );
            if query_status == ERROR_SUCCESS && !data_ptr.is_null() {
                if data_size as usize >= std::mem::size_of::<WLAN_CONNECTION_ATTRIBUTES>() {
                    let attrs = &*(data_ptr as *const WLAN_CONNECTION_ATTRIBUTES);
                    let dot11 = &attrs.wlanAssociationAttributes.dot11Ssid;
                    let len = (dot11.uSSIDLength as usize).min(dot11.ucSSID.len());
                    found_ssid = decode_dot11_ssid(&dot11.ucSSID[..len]);
                }
                WlanFreeMemory(data_ptr);
                if found_ssid.is_some() {
                    break;
                }
            }
        }

        WlanFreeMemory(list_ptr as *const core::ffi::c_void);
        WlanCloseHandle(client_handle, std::ptr::null());
        found_ssid
    }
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

pub fn build_autostart_command(current_exe: &Path) -> String {
    if let Some(app_dir) = current_exe.parent() {
        if let Some(velopack_root) = app_dir.parent() {
            let update_exe = velopack_root.join("Update.exe");
            if update_exe.exists() {
                if let Some(exe_name) = current_exe.file_name().and_then(|n| n.to_str()) {
                    return format!(
                        "\"{}\" --processStart \"{}\"",
                        update_exe.to_string_lossy(),
                        exe_name
                    );
                }
            }
        }
    }
    format!("\"{}\"", current_exe.to_string_lossy())
}

pub fn is_autostart_enabled() -> bool {
    let key_path = to_wide(RUN_KEY_PATH);
    let value_name = to_wide(AUTOSTART_VALUE_NAME);
    unsafe {
        let mut hkey: HKEY = std::ptr::null_mut();
        if RegOpenKeyExW(
            HKEY_CURRENT_USER,
            key_path.as_ptr(),
            0,
            KEY_QUERY_VALUE,
            &mut hkey,
        ) != ERROR_SUCCESS
        {
            return false;
        }
        let mut value_type: u32 = 0;
        let mut data_len: u32 = 0;
        let status = RegQueryValueExW(
            hkey,
            value_name.as_ptr(),
            std::ptr::null_mut(),
            &mut value_type,
            std::ptr::null_mut(),
            &mut data_len,
        );
        RegCloseKey(hkey);
        status == ERROR_SUCCESS && value_type == REG_SZ && data_len > 0
    }
}

pub fn set_autostart(enabled: bool) -> Result<(), String> {
    let key_path = to_wide(RUN_KEY_PATH);
    let value_name = to_wide(AUTOSTART_VALUE_NAME);
    unsafe {
        let mut hkey: HKEY = std::ptr::null_mut();
        let create_status = RegCreateKeyExW(
            HKEY_CURRENT_USER,
            key_path.as_ptr(),
            0,
            std::ptr::null(),
            REG_OPTION_NON_VOLATILE,
            KEY_SET_VALUE,
            std::ptr::null(),
            &mut hkey,
            std::ptr::null_mut(),
        );
        if create_status != ERROR_SUCCESS {
            return Err(format!("RegCreateKeyExW failed with code {create_status}"));
        }
        let result = if enabled {
            let exe = std::env::current_exe().map_err(|e| format!("current_exe failed: {e}"))?;
            let command = to_wide(&build_autostart_command(&exe));
            let byte_len = (command.len() * std::mem::size_of::<u16>()) as u32;
            let status = RegSetValueExW(
                hkey,
                value_name.as_ptr(),
                0,
                REG_SZ,
                command.as_ptr() as *const u8,
                byte_len,
            );
            if status == ERROR_SUCCESS {
                Ok(())
            } else {
                Err(format!("RegSetValueExW failed with code {status}"))
            }
        } else {
            let status = RegDeleteValueW(hkey, value_name.as_ptr());
            if status == ERROR_SUCCESS || status == 2 {
                Ok(())
            } else {
                Err(format!("RegDeleteValueW failed with code {status}"))
            }
        };
        RegCloseKey(hkey);
        result
    }
}
