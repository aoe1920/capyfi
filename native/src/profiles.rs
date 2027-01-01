use crate::config::ProfileConfig;
use crate::probe::extract_html_redirect;
use regex::Regex;
use scraper::{Html, Selector};
use serde_json::Value;
use std::collections::HashMap;
use std::sync::OnceLock;
use std::thread;
use std::time::Duration;
use ureq::{Agent, ResponseExt};
use url::Url;

#[derive(Debug, Clone)]
pub struct AuthResult {
    pub success: bool,
    pub mode: &'static str,
    pub http_status: Option<u16>,
    pub detail: String,
}

#[derive(Debug, Clone)]
pub struct ParsedForm {
    pub method: String,
    pub action_url: String,
    pub fields: HashMap<String, String>,
}

fn awing_url_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"(?i)https?://[^\s"'<>]*awingconnect\.vn[^\s"'<>]*"#).unwrap())
}

fn wifi_info_obj_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"(?s)const\s+wifiInfo\s*=\s*(\{.*?\})"#).unwrap())
}

fn js_kv_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"["']?([a-zA-Z0-9_-]+)["']?\s*:\s*["']([^"']*)["']"#).unwrap())
}

pub fn build_awing_url_from_params(
    params: &HashMap<String, String>,
    base_url: &str,
    default_serial: Option<&str>,
) -> Option<String> {
    let lowered: HashMap<String, String> = params
        .iter()
        .filter(|(_, v)| !v.is_empty())
        .map(|(k, v)| (k.to_lowercase(), v.clone()))
        .collect();

    let serial = lowered
        .get("serial")
        .or_else(|| lowered.get("ap_mac"))
        .or_else(|| lowered.get("ap-mac"))
        .or_else(|| lowered.get("nasid"))
        .or_else(|| lowered.get("nas-id"))
        .map(|s| s.as_str())
        .or(default_serial.filter(|s| !s.is_empty()))
        .or_else(|| lowered.get("identity").map(|s| s.as_str()));

    let mac = lowered.get("client_mac").or_else(|| lowered.get("mac"));
    let ip = lowered.get("client_ip").or_else(|| lowered.get("ip"));
    if serial.is_none() && (mac.is_none() || ip.is_none()) {
        return None;
    }

    let default_login = Url::parse(base_url)
        .ok()
        .and_then(|u| Some(format!("{}://{}/login", u.scheme(), u.host_str()?)))
        .unwrap_or_else(|| base_url.to_string());

    let userurl = lowered
        .get("userurl")
        .or_else(|| lowered.get("link-orig"))
        .or_else(|| lowered.get("dst"))
        .map(|s| s.as_str())
        .unwrap_or("http://www.msftconnecttest.com/redirect");
    let login_url = lowered
        .get("login_url")
        .or_else(|| lowered.get("link-login-only"))
        .map(|s| s.as_str())
        .unwrap_or(&default_login);

    let mut target = Url::parse("http://v1.awingconnect.vn/login").ok()?;
    {
        let mut pairs = target.query_pairs_mut();
        if let Some(s) = serial {
            pairs.append_pair("serial", s);
        }
        if let Some(m) = mac {
            pairs.append_pair("client_mac", m);
        }
        if let Some(i) = ip {
            pairs.append_pair("client_ip", i);
        }
        pairs.append_pair("userurl", userurl);
        pairs.append_pair("login_url", login_url);
    }
    Some(target.to_string())
}

pub fn extract_awing_redirect_url(
    html: &str,
    base_url: &str,
    default_serial: Option<&str>,
) -> Option<String> {
    if let Some(m) = awing_url_re().find(html) {
        return Some(m.as_str().replace("&amp;", "&"));
    }

    if let Some(cap) = wifi_info_obj_re().captures(html) {
        let mut map = HashMap::new();
        for kv in js_kv_re().captures_iter(&cap[1]) {
            map.insert(kv[1].to_string(), kv[2].to_string());
        }
        if let Some(url) = build_awing_url_from_params(&map, base_url, default_serial) {
            return Some(url);
        }
    }

    let document = Html::parse_document(html);
    let div_sel = Selector::parse("div").ok()?;
    for div in document.select(&div_sel) {
        let id = div.value().attr("id").unwrap_or("").to_lowercase();
        if !id.starts_with("wi") {
            continue;
        }
        let mut attrs = HashMap::new();
        for (k, v) in div.value().attrs() {
            if let Some(stripped) = k.strip_prefix("data-") {
                attrs.insert(stripped.to_string(), v.to_string());
            }
        }
        if let Some(url) = build_awing_url_from_params(&attrs, base_url, default_serial) {
            return Some(url);
        }
        let text: String = div.text().collect::<Vec<_>>().join(" ");
        let trimmed = text.trim();
        if trimmed.is_empty() {
            continue;
        }
        if let Ok(Value::Object(obj)) = serde_json::from_str::<Value>(trimmed) {
            let map: HashMap<String, String> = obj
                .into_iter()
                .filter_map(|(k, v)| match v {
                    Value::String(s) => Some((k, s)),
                    Value::Number(n) => Some((k, n.to_string())),
                    Value::Bool(b) => Some((k, b.to_string())),
                    _ => None,
                })
                .collect();
            if let Some(url) = build_awing_url_from_params(&map, base_url, default_serial) {
                return Some(url);
            }
        }
    }
    None
}

pub fn parse_html_form(html: &str, base_url: &str) -> Option<ParsedForm> {
    let document = Html::parse_document(html);
    let form_sel = Selector::parse("form").ok()?;
    let input_sel = Selector::parse("input").ok()?;
    let form = document.select(&form_sel).next()?;

    let method = form
        .value()
        .attr("method")
        .unwrap_or("POST")
        .trim()
        .to_uppercase();
    let raw_action = form.value().attr("action").unwrap_or("").trim();
    let action_url = if raw_action.is_empty() {
        base_url.to_string()
    } else if let Ok(base) = Url::parse(base_url) {
        base.join(raw_action)
            .map(|u| u.to_string())
            .unwrap_or_else(|_| raw_action.to_string())
    } else {
        raw_action.to_string()
    };

    let mut fields = HashMap::new();
    for input in form.select(&input_sel) {
        let Some(name) = input.value().attr("name") else {
            continue;
        };
        let input_type = input.value().attr("type").unwrap_or("text").to_lowercase();
        if matches!(input_type.as_str(), "hidden" | "text" | "password") {
            let val = input.value().attr("value").unwrap_or("").to_string();
            fields.insert(name.to_string(), val);
        }
    }

    Some(ParsedForm {
        method,
        action_url,
        fields,
    })
}

pub fn authenticate_profile(profile: &ProfileConfig, redirect_url: Option<&str>) -> AuthResult {
    let config = ureq::config::Config::builder()
        .timeout_global(Some(Duration::from_secs_f64(profile.timeout_seconds)))
        .http_status_as_error(false)
        .user_agent(format!(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) CapyFi/{}",
            crate::updater::APP_VERSION
        ))
        .build();
    let agent = config.new_agent();

    match profile.strategy.as_str() {
        "hcmus_wifi" => authenticate_hcmus(&agent, profile, redirect_url),
        "ktx_awing" => authenticate_ktx_awing(&agent, profile, redirect_url),
        "generic_form" => authenticate_generic_form(&agent, profile, redirect_url),
        other => AuthResult {
            success: false,
            mode: "http",
            http_status: None,
            detail: format!("Unknown strategy: {other}"),
        },
    }
}

fn resolve_target_url(profile: &ProfileConfig, redirect_url: Option<&str>) -> String {
    if let Some(url) = redirect_url.filter(|s| !s.trim().is_empty()) {
        return url.to_string();
    }
    profile.portal_url.clone()
}

fn resolve_hcmus_logon_url(profile: &ProfileConfig, target_url: &str) -> Result<String, String> {
    let configured = profile.http.submit_url.trim();
    if !configured.is_empty() {
        return Ok(configured.to_string());
    }
    let parsed =
        Url::parse(target_url).map_err(|_| format!("Invalid HCMUS portal URL: {target_url}"))?;
    let logon_path = if profile.http.logon_path.is_empty() {
        "/api/captiveportal/access/logon/"
    } else {
        profile.http.logon_path.as_str()
    };
    let origin = match parsed.host_str() {
        Some(host) => match parsed.port() {
            Some(port) => format!("{}://{host}:{port}", parsed.scheme()),
            None => format!("{}://{host}", parsed.scheme()),
        },
        None => return Ok(target_url.to_string()),
    };
    Url::parse(&origin)
        .and_then(|u| u.join(logon_path))
        .map(|u| u.to_string())
        .map_err(|e| format!("Invalid HCMUS logon URL: {e}"))
}

fn authenticate_hcmus(
    agent: &Agent,
    profile: &ProfileConfig,
    redirect_url: Option<&str>,
) -> AuthResult {
    let target = resolve_target_url(profile, redirect_url);
    let logon_url = match resolve_hcmus_logon_url(profile, &target) {
        Ok(url) => url,
        Err(detail) => {
            return AuthResult {
                success: false,
                mode: "http",
                http_status: None,
                detail,
            };
        }
    };

    let mut form: HashMap<String, String> = HashMap::new();
    form.insert("user".to_string(), String::new());
    form.insert("password".to_string(), String::new());
    for (k, v) in &profile.http.extra_payload {
        form.insert(k.clone(), v.clone());
    }

    let form_pairs: Vec<(&str, &str)> =
        form.iter().map(|(k, v)| (k.as_str(), v.as_str())).collect();

    let mut resp = match agent
        .post(&logon_url)
        .header("Referer", &target)
        .header("X-Requested-With", "XMLHttpRequest")
        .send_form(form_pairs)
    {
        Ok(r) => r,
        Err(err) => {
            return AuthResult {
                success: false,
                mode: "http",
                http_status: None,
                detail: format!("HCMUS logon POST failed: {err}"),
            };
        }
    };

    let status = resp.status().as_u16();
    let body = resp.body_mut().read_to_string().unwrap_or_default();
    let client_state = serde_json::from_str::<Value>(&body)
        .ok()
        .and_then(|v| v.get("clientState")?.as_str().map(|s| s.to_uppercase()));

    if status == 200 && client_state.as_deref() == Some("AUTHORIZED") {
        return AuthResult {
            success: true,
            mode: "http",
            http_status: Some(status),
            detail: format!("OPNsense clientState=AUTHORIZED via {logon_url}"),
        };
    }

    AuthResult {
        success: false,
        mode: "http",
        http_status: Some(status),
        detail: format!(
            "OPNsense logon returned HTTP {status}, clientState={}",
            client_state.as_deref().unwrap_or("None")
        ),
    }
}

fn extract_authen_form(dto: &Value, page_url: &str) -> Option<ParsedForm> {
    let ctx = dto.get("captiveContext")?.as_object()?;
    if let Some(html) = ctx.get("contentAuthenForm").and_then(|v| v.as_str()) {
        if !html.is_empty() {
            if let Some(form) = parse_html_form(html, page_url) {
                return Some(form);
            }
        }
    }
    if let Some(login_html) = ctx
        .get("campaignData")
        .and_then(|v| v.get("loginHtml"))
        .and_then(|v| v.as_str())
    {
        if !login_html.is_empty() {
            return parse_html_form(login_html, page_url);
        }
    }
    None
}

pub fn fetch_awing_campaign_form(agent: &Agent, page_url: &str) -> Result<ParsedForm, String> {
    let parsed = Url::parse(page_url).map_err(|e| format!("Invalid Awing URL: {e}"))?;
    let host = parsed.host_str().ok_or("Missing Awing host")?;
    let origin = match parsed.port() {
        Some(port) => format!("{}://{host}:{port}", parsed.scheme()),
        None => format!("{}://{host}", parsed.scheme()),
    };

    let verify_url = format!("{origin}/Home/VerifyUrl");
    let mut verify_resp = agent
        .post(&verify_url)
        .header("Referer", page_url)
        .header("X-Requested-With", "XMLHttpRequest")
        .send_empty()
        .map_err(|e| format!("VerifyUrl failed: {e}"))?;
    if !verify_resp.status().is_success() {
        return Err(format!("VerifyUrl HTTP {}", verify_resp.status().as_u16()));
    }
    let dto: Value = verify_resp
        .body_mut()
        .read_json()
        .map_err(|e| format!("VerifyUrl non-JSON: {e}"))?;

    let mut captive_dto = serde_json::json!({
        "token": dto.get("token").cloned().unwrap_or(Value::Null),
        "captiveContext": dto.get("captiveContext").cloned().unwrap_or(Value::Null),
    });

    if let Some(form) = extract_authen_form(&captive_dto, page_url) {
        return Ok(form);
    }

    let customer_url = format!("{origin}/Content/GetCustomer");
    if let Ok(mut cust_resp) = agent
        .post(&customer_url)
        .header("Referer", page_url)
        .header("X-Requested-With", "XMLHttpRequest")
        .send_json(&captive_dto)
    {
        if cust_resp.status().is_success() {
            if let Ok(cust_dto) = cust_resp.body_mut().read_json::<Value>() {
                if cust_dto.get("captiveContext").is_some() {
                    let token = cust_dto.get("token").cloned().unwrap_or_else(|| {
                        captive_dto.get("token").cloned().unwrap_or(Value::Null)
                    });
                    captive_dto = serde_json::json!({
                        "token": token,
                        "captiveContext": cust_dto.get("captiveContext").cloned().unwrap_or(Value::Null),
                    });
                    if let Some(form) = extract_authen_form(&captive_dto, page_url) {
                        return Ok(form);
                    }
                }
            }
        }
    }

    let customer = captive_dto
        .get("captiveContext")
        .and_then(|c| c.get("customer"))
        .cloned()
        .unwrap_or_else(|| serde_json::json!({}));
    let campaign_payload = serde_json::json!({
        "captiveContextDTO": captive_dto,
        "updateCustomerFlag": false,
        "customer": customer,
    });
    let campaign_url = format!("{origin}/Content/GetCampaignHtml");
    let mut camp_resp = agent
        .post(&campaign_url)
        .header("Referer", page_url)
        .header("X-Requested-With", "XMLHttpRequest")
        .send_json(&campaign_payload)
        .map_err(|e| format!("GetCampaignHtml failed: {e}"))?;
    if !camp_resp.status().is_success() {
        return Err(format!(
            "GetCampaignHtml HTTP {}",
            camp_resp.status().as_u16()
        ));
    }
    let camp_dto: Value = camp_resp
        .body_mut()
        .read_json()
        .map_err(|e| format!("GetCampaignHtml non-JSON: {e}"))?;
    extract_authen_form(&camp_dto, page_url)
        .ok_or_else(|| "No <form> found in contentAuthenForm or loginHtml".to_string())
}

fn authenticate_generic_form(
    agent: &Agent,
    profile: &ProfileConfig,
    redirect_url: Option<&str>,
) -> AuthResult {
    let mut current_url = resolve_target_url(profile, redirect_url);
    let mut final_url = current_url.clone();
    let mut final_body = String::new();
    let mut final_status = 0u16;

    for _ in 0..4 {
        let mut resp = match agent.get(&current_url).call() {
            Ok(r) => r,
            Err(err) => {
                return AuthResult {
                    success: false,
                    mode: "http",
                    http_status: None,
                    detail: format!("GET failed: {err}"),
                };
            }
        };
        final_status = resp.status().as_u16();
        final_url = resp.get_uri().to_string();
        if final_status >= 400 {
            return AuthResult {
                success: false,
                mode: "http",
                http_status: Some(final_status),
                detail: format!("GET returned HTTP {final_status}"),
            };
        }
        final_body = resp.body_mut().read_to_string().unwrap_or_default();
        match extract_html_redirect(&final_body, &final_url) {
            Some(next) if next != final_url => current_url = next,
            _ => break,
        }
    }

    let Some(mut parsed_form) = parse_html_form(&final_body, &final_url) else {
        return AuthResult {
            success: false,
            mode: "http",
            http_status: Some(final_status),
            detail: format!("No HTML form found at {final_url}"),
        };
    };

    if profile.http.countdown_seconds > 0.0 {
        thread::sleep(Duration::from_secs_f64(profile.http.countdown_seconds));
    }

    let submit_url = if !profile.http.submit_url.trim().is_empty() {
        profile.http.submit_url.trim().to_string()
    } else {
        parsed_form.action_url
    };
    for (k, v) in &profile.http.extra_payload {
        parsed_form.fields.insert(k.clone(), v.clone());
    }

    let method = if !profile.http.method.trim().is_empty() {
        profile.http.method.trim().to_uppercase()
    } else {
        parsed_form.method
    };

    let pairs: Vec<(&str, &str)> = parsed_form
        .fields
        .iter()
        .map(|(k, v)| (k.as_str(), v.as_str()))
        .collect();

    let result = if method == "GET" {
        agent.get(&submit_url).query_pairs(pairs).call()
    } else {
        agent
            .post(&submit_url)
            .header("Referer", &final_url)
            .send_form(pairs)
    };

    match result {
        Ok(resp) => {
            let status = resp.status().as_u16();
            AuthResult {
                success: (200..400).contains(&status),
                mode: "http",
                http_status: Some(status),
                detail: format!("Submitted generic form to {submit_url}"),
            }
        }
        Err(err) => AuthResult {
            success: false,
            mode: "http",
            http_status: None,
            detail: format!("Submit failed: {err}"),
        },
    }
}

fn authenticate_ktx_awing(
    agent: &Agent,
    profile: &ProfileConfig,
    redirect_url: Option<&str>,
) -> AuthResult {
    let default_serial = if profile.http.default_serial.trim().is_empty() {
        None
    } else {
        Some(profile.http.default_serial.trim())
    };
    let mut current_url = resolve_target_url(profile, redirect_url);
    let mut final_url = current_url.clone();
    let mut final_body = String::new();
    let mut final_status = 0u16;

    for _ in 0..4 {
        let mut resp = match agent.get(&current_url).call() {
            Ok(r) => r,
            Err(err) => {
                return AuthResult {
                    success: false,
                    mode: "http",
                    http_status: None,
                    detail: format!("GET failed: {err}"),
                };
            }
        };
        final_status = resp.status().as_u16();
        final_url = resp.get_uri().to_string();
        if final_status >= 400 {
            return AuthResult {
                success: false,
                mode: "http",
                http_status: Some(final_status),
                detail: format!("GET returned HTTP {final_status}"),
            };
        }
        final_body = resp.body_mut().read_to_string().unwrap_or_default();
        let mut next = extract_html_redirect(&final_body, &final_url);
        if next.is_none() && !final_url.to_lowercase().contains("awingconnect.vn") {
            next = extract_awing_redirect_url(&final_body, &final_url, default_serial);
        }
        match next {
            Some(url) if url != final_url => current_url = url,
            _ => break,
        }
    }

    let mut form = parse_html_form(&final_body, &final_url);
    let mut ajax_err: Option<String> = None;
    if form.is_none() && final_url.to_lowercase().contains("awingconnect.vn") {
        match fetch_awing_campaign_form(agent, &final_url) {
            Ok(parsed) => form = Some(parsed),
            Err(err) => ajax_err = Some(err),
        }
    }

    let Some(mut parsed_form) = form else {
        let detail = if let Some(err) = ajax_err {
            format!("Awing AJAX flow failed at {final_url}: {err}")
        } else {
            format!("No static HTML form found at {final_url}")
        };
        return AuthResult {
            success: false,
            mode: "http",
            http_status: Some(final_status),
            detail,
        };
    };

    if profile.http.countdown_seconds > 0.0 {
        thread::sleep(Duration::from_secs_f64(profile.http.countdown_seconds));
    }

    let submit_url = if !profile.http.submit_url.trim().is_empty() {
        profile.http.submit_url.trim().to_string()
    } else {
        parsed_form.action_url
    };
    for (k, v) in &profile.http.extra_payload {
        parsed_form.fields.insert(k.clone(), v.clone());
    }

    let method = if !profile.http.method.trim().is_empty() {
        profile.http.method.trim().to_uppercase()
    } else {
        parsed_form.method
    };

    let pairs: Vec<(&str, &str)> = parsed_form
        .fields
        .iter()
        .map(|(k, v)| (k.as_str(), v.as_str()))
        .collect();

    let result = if method == "GET" {
        agent.get(&submit_url).query_pairs(pairs).call()
    } else {
        agent
            .post(&submit_url)
            .header("Referer", &final_url)
            .send_form(pairs)
    };

    match result {
        Ok(resp) => {
            let status = resp.status().as_u16();
            AuthResult {
                success: (200..400).contains(&status),
                mode: "http",
                http_status: Some(status),
                detail: format!("Submitted Awing form to {submit_url}"),
            }
        }
        Err(err) => AuthResult {
            success: false,
            mode: "http",
            http_status: None,
            detail: format!("Submit failed: {err}"),
        },
    }
}
