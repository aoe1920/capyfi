use regex::Regex;
use reqwest::blocking::Client;
use serde_json::Value;
use std::sync::OnceLock;
use std::time::Duration;

pub const APP_VERSION: &str = "0.2.0";
pub const DEFAULT_UPDATE_REPO: &str = "aoe1920/portal-keeper";

#[derive(Debug, Clone)]
pub struct UpdateInfo {
    pub latest_version: String,
    pub release_url: String,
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

pub fn check_latest_release(current_version: &str) -> Option<UpdateInfo> {
    let client = Client::builder()
        .timeout(Duration::from_secs(4))
        .user_agent(format!("PortalKeeper/{current_version}"))
        .build()
        .ok()?;
    let api_url = format!("https://api.github.com/repos/{DEFAULT_UPDATE_REPO}/releases/latest");
    let resp = client
        .get(&api_url)
        .header("Accept", "application/vnd.github+json")
        .send()
        .ok()?;
    if !resp.status().is_success() {
        return None;
    }
    let data: Value = resp.json().ok()?;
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
    })
}
