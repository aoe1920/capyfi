use crate::config::{GlobalConfig, ProbeEndpointConfig};
use regex::Regex;
use reqwest::blocking::Client;
use reqwest::redirect::Policy;
use std::sync::OnceLock;
use std::time::{Duration, Instant};
use url::Url;

#[derive(Debug, Clone)]
pub struct ProbeResult {
    pub online: bool,
    pub captive_detected: bool,
    pub http_status: Option<u16>,
    pub redirect_url: Option<String>,
    pub latency_ms: f64,
}

fn meta_refresh_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#"(?is)<meta[^>]+http-equiv=["']?refresh["']?[^>]+content=["']?\d+\s*;\s*url=([^"'>\s]+)"#).unwrap()
    })
}

fn js_redirect_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#"(?i)(?:window\.|self\.|top\.)?location(?:\.href)?\s*=\s*["']([^"']+)["']"#).unwrap()
    })
}

fn js_replace_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r#"(?i)(?:window\.|self\.|top\.)?location\.(?:replace|assign)\(\s*["']([^"']+)["']\s*\)"#).unwrap()
    })
}

pub fn extract_html_redirect(html: &str, base_url: &str) -> Option<String> {
    if html.is_empty() {
        return None;
    }
    let raw = meta_refresh_re()
        .captures(html)
        .or_else(|| js_replace_re().captures(html))
        .or_else(|| js_redirect_re().captures(html))
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().trim().replace("&amp;", "&"))?;
    if raw.is_empty() {
        return None;
    }
    if let Ok(base) = Url::parse(base_url) {
        base.join(&raw).ok().map(|u| u.to_string()).or(Some(raw))
    } else {
        Some(raw)
    }
}

pub struct ConnectivityProbe {
    endpoints: Vec<ProbeEndpointConfig>,
    client: Client,
}

impl ConnectivityProbe {
    pub fn new(global_cfg: &GlobalConfig) -> Self {
        let client = Client::builder()
            .timeout(Duration::from_secs_f64(global_cfg.probe_timeout_seconds))
            .redirect(Policy::none())
            .user_agent("PortalKeeper/0.2")
            .build()
            .unwrap_or_else(|_| Client::new());
        Self {
            endpoints: vec![
                global_cfg.primary_probe.clone(),
                global_cfg.fallback_probe.clone(),
            ],
            client,
        }
    }

    pub fn check(&self) -> ProbeResult {
        let mut last_error: Option<ProbeResult> = None;
        for endpoint in &self.endpoints {
            let result = self.check_endpoint(endpoint);
            if result.online || result.captive_detected {
                return result;
            }
            last_error = Some(result);
        }
        last_error.unwrap_or(ProbeResult {
            online: false,
            captive_detected: false,
            http_status: None,
            redirect_url: None,
            latency_ms: 0.0,
        })
    }

    fn check_endpoint(&self, endpoint: &ProbeEndpointConfig) -> ProbeResult {
        let started = Instant::now();
        let resp = match self.client.get(&endpoint.url).send() {
            Ok(r) => r,
            Err(_) => {
                return ProbeResult {
                    online: false,
                    captive_detected: false,
                    http_status: None,
                    redirect_url: None,
                    latency_ms: started.elapsed().as_secs_f64() * 1000.0,
                };
            }
        };

        let status = resp.status().as_u16();
        let location = resp
            .headers()
            .get(reqwest::header::LOCATION)
            .and_then(|v| v.to_str().ok())
            .map(|s| s.to_string());

        if (300..400).contains(&status) {
            let target = location.map(|loc| {
                Url::parse(&endpoint.url)
                    .ok()
                    .and_then(|b| b.join(&loc).ok())
                    .map(|u| u.to_string())
                    .unwrap_or(loc)
            });
            return ProbeResult {
                online: false,
                captive_detected: true,
                http_status: Some(status),
                redirect_url: target,
                latency_ms: started.elapsed().as_secs_f64() * 1000.0,
            };
        }

        let body = resp.text().unwrap_or_default();
        let latency_ms = started.elapsed().as_secs_f64() * 1000.0;

        if status == endpoint.expected_status {
            if let Some(expected_body) = &endpoint.expected_body {
                if !expected_body.is_empty() && !body.contains(expected_body) {
                    let html_redirect = extract_html_redirect(&body, &endpoint.url);
                    return ProbeResult {
                        online: false,
                        captive_detected: true,
                        http_status: Some(status),
                        redirect_url: html_redirect.or_else(|| Some(endpoint.url.clone())),
                        latency_ms,
                    };
                }
            }
            return ProbeResult {
                online: true,
                captive_detected: false,
                http_status: Some(status),
                redirect_url: None,
                latency_ms,
            };
        }

        if let Some(html_redirect) = extract_html_redirect(&body, &endpoint.url) {
            return ProbeResult {
                online: false,
                captive_detected: true,
                http_status: Some(status),
                redirect_url: Some(html_redirect),
                latency_ms,
            };
        }

        if status == 200 && endpoint.expected_status == 204 {
            return ProbeResult {
                online: false,
                captive_detected: true,
                http_status: Some(status),
                redirect_url: Some(endpoint.url.clone()),
                latency_ms,
            };
        }

        ProbeResult {
            online: false,
            captive_detected: false,
            http_status: Some(status),
            redirect_url: None,
            latency_ms,
        }
    }
}
