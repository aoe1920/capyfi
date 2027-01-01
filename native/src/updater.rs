use regex::Regex;
use serde_json::Value;
use std::sync::OnceLock;
use std::time::Duration;
use velopack::sources::GithubSource;
use velopack::{UpdateCheck, UpdateManager};

pub const APP_VERSION: &str = env!("CARGO_PKG_VERSION");
pub const DEFAULT_UPDATE_REPO: &str = "aoe1920/capyfi";

#[derive(Debug, Clone)]
pub struct UpdateInfo {
    pub latest_version: String,
    pub release_url: String,
    pub velopack_update: Option<velopack::UpdateInfo>,
}

fn version_part_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"\d+").unwrap())
}

pub fn parse_version_tuple(raw: &str) -> Vec<u32> {
    version_part_re()
        .find_iter(raw)
        .filter_map(|m| m.as_str().parse::<u32>().ok())
        .take(4)
        .collect()
}

pub fn is_newer_version(current: &str, candidate: &str) -> bool {
    let mut cur = parse_version_tuple(current);
    let mut cand = parse_version_tuple(candidate);
    if cand.is_empty() {
        return false;
    }
    let width = cur.len().max(cand.len());
    cur.resize(width, 0);
    cand.resize(width, 0);
    cand > cur
}

fn create_update_manager() -> Option<UpdateManager> {
    let repo_url = format!("https://github.com/{DEFAULT_UPDATE_REPO}");
    let source = GithubSource::new(&repo_url, None, false);
    let manager = UpdateManager::new(source, None, None).ok()?;
    if manager.get_is_portable() {
        return None;
    }
    Some(manager)
}

fn check_velopack_update() -> Option<UpdateInfo> {
    let manager = create_update_manager()?;
    match manager.check_for_updates().ok()? {
        UpdateCheck::UpdateAvailable(info) => {
            let version = info.TargetFullRelease.Version.clone();
            let release_url =
                format!("https://github.com/{DEFAULT_UPDATE_REPO}/releases/tag/v{version}");
            Some(UpdateInfo {
                latest_version: version,
                release_url,
                velopack_update: Some(*info),
            })
        }
        _ => None,
    }
}

pub fn download_velopack_update(
    info: &velopack::UpdateInfo,
    progress: Option<std::sync::mpsc::Sender<i16>>,
) -> Result<(), String> {
    let manager =
        create_update_manager().ok_or_else(|| "Velopack UpdateManager unavailable".to_string())?;
    manager
        .download_updates(info, progress)
        .map_err(|e| format!("Failed to download update: {e}"))
}

pub fn wait_exit_then_apply_velopack_update(info: &velopack::UpdateInfo) -> Result<(), String> {
    let manager =
        create_update_manager().ok_or_else(|| "Velopack UpdateManager unavailable".to_string())?;
    manager
        .wait_exit_then_apply_updates(info, true, false, Vec::<String>::new())
        .map_err(|e| format!("Failed to stage update on exit: {e}"))
}

pub fn apply_velopack_update(
    info: &velopack::UpdateInfo,
    progress: Option<std::sync::mpsc::Sender<i16>>,
) -> Result<(), String> {
    let manager =
        create_update_manager().ok_or_else(|| "Velopack UpdateManager unavailable".to_string())?;
    if let Some(tx) = progress {
        manager
            .download_updates(info, Some(tx))
            .map_err(|e| format!("Failed to download update: {e}"))?;
    }
    manager
        .apply_updates_and_restart(info)
        .map_err(|e| format!("Failed to apply update: {e}"))
}

pub fn check_latest_release(current_version: &str) -> Option<UpdateInfo> {
    if let Some(info) = check_velopack_update() {
        return Some(info);
    }
    let agent = ureq::config::Config::builder()
        .timeout_global(Some(Duration::from_secs(4)))
        .http_status_as_error(false)
        .user_agent(format!("CapyFi/{current_version}"))
        .build()
        .new_agent();
    let api_url = format!("https://api.github.com/repos/{DEFAULT_UPDATE_REPO}/releases/latest");
    let mut resp = agent
        .get(&api_url)
        .header("Accept", "application/vnd.github+json")
        .call()
        .ok()?;
    if !resp.status().is_success() {
        return None;
    }
    let data: Value = resp.body_mut().read_json().ok()?;
    let tag = data.get("tag_name")?.as_str()?.trim();
    if !is_newer_version(current_version, tag) {
        return None;
    }
    let release_url = data
        .get("html_url")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string())
        .unwrap_or_else(|| format!("https://github.com/{DEFAULT_UPDATE_REPO}/releases/latest"));
    let latest_version = tag.trim_start_matches(['v', 'V']).to_string();
    Some(UpdateInfo {
        latest_version: if latest_version.is_empty() {
            tag.to_string()
        } else {
            latest_version
        },
        release_url,
        velopack_update: None,
    })
}
