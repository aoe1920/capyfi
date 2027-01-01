use crate::windows::to_wide;
use std::path::Path;
use std::sync::mpsc::Sender;
use windows::core::{IInspectable, HSTRING};
use windows::Data::Xml::Dom::XmlDocument;
use windows::Foundation::TypedEventHandler;
use windows::UI::Notifications::{ToastNotification, ToastNotificationManager};
use windows_sys::Win32::Foundation::ERROR_SUCCESS;
use windows_sys::Win32::System::Registry::{
    RegCloseKey, RegCreateKeyExW, RegSetValueExW, HKEY, HKEY_CURRENT_USER, KEY_SET_VALUE,
    REG_OPTION_NON_VOLATILE, REG_SZ,
};

const APP_USER_MODEL_ID: &str = "CapyFi";
const AUMID_KEY_PATH: &str = "Software\\Classes\\AppUserModelId\\CapyFi";

fn escape_xml(raw: &str) -> String {
    raw.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}

pub fn build_update_toast_xml(version: &str, can_in_app_update: bool) -> String {
    let ver = escape_xml(version);
    let body = if can_in_app_update {
        "Nhấn vào đây để tải và cài đặt tự động."
    } else {
        "Nhấn vào đây để mở trang tải xuống."
    };
    format!(
        r#"<toast activationType="foreground" launch="update"><visual><binding template="ToastGeneric"><text>CapyFi có bản cập nhật mới (v{ver})</text><text>{body}</text></binding></visual></toast>"#
    )
}

fn ensure_aumid_registered(app_root: &Path) {
    let key_path = to_wide(AUMID_KEY_PATH);
    let display_name_val = to_wide("DisplayName");
    let display_name_data = to_wide("CapyFi");
    unsafe {
        let mut hkey: HKEY = std::ptr::null_mut();
        if RegCreateKeyExW(
            HKEY_CURRENT_USER,
            key_path.as_ptr(),
            0,
            std::ptr::null(),
            REG_OPTION_NON_VOLATILE,
            KEY_SET_VALUE,
            std::ptr::null(),
            &mut hkey,
            std::ptr::null_mut(),
        ) != ERROR_SUCCESS
        {
            return;
        }
        let _ = RegSetValueExW(
            hkey,
            display_name_val.as_ptr(),
            0,
            REG_SZ,
            display_name_data.as_ptr() as *const u8,
            (display_name_data.len() * std::mem::size_of::<u16>()) as u32,
        );
        let icon_path = app_root.join("assets").join("capyfi.ico");
        if icon_path.exists() {
            let icon_val = to_wide("IconUri");
            let icon_data = to_wide(&icon_path.to_string_lossy());
            let _ = RegSetValueExW(
                hkey,
                icon_val.as_ptr(),
                0,
                REG_SZ,
                icon_data.as_ptr() as *const u8,
                (icon_data.len() * std::mem::size_of::<u16>()) as u32,
            );
        }
        RegCloseKey(hkey);
    }
}

pub fn show_update_toast(
    app_root: &Path,
    version: &str,
    can_in_app_update: bool,
    on_activate: Sender<()>,
    wake_hwnd: isize,
) -> Result<(), String> {
    ensure_aumid_registered(app_root);
    let xml_str = build_update_toast_xml(version, can_in_app_update);
    let xml = XmlDocument::new().map_err(|e| format!("XmlDocument::new failed: {e}"))?;
    xml.LoadXml(&HSTRING::from(xml_str))
        .map_err(|e| format!("LoadXml failed: {e}"))?;
    let toast = ToastNotification::CreateToastNotification(&xml)
        .map_err(|e| format!("CreateToastNotification failed: {e}"))?;
    let handler = TypedEventHandler::<ToastNotification, IInspectable>::new(move |_, _| {
        let _ = on_activate.send(());
        crate::tray::wake_ui(wake_hwnd);
        Ok(())
    });
    toast
        .Activated(&handler)
        .map_err(|e| format!("Activated hook failed: {e}"))?;
    let notifier =
        ToastNotificationManager::CreateToastNotifierWithId(&HSTRING::from(APP_USER_MODEL_ID))
            .map_err(|e| format!("CreateToastNotifierWithId failed: {e}"))?;
    notifier
        .Show(&toast)
        .map_err(|e| format!("Toast Show failed: {e}"))
}
