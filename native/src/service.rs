use crate::config::AppConfig;
use crate::logger::{LogFields, RotatingLogger};
use crate::probe::{ConnectivityProbe, ProbeResult};
use crate::profiles::authenticate_profile;
use crate::rate_limiter::RateLimiter;
use crate::windows::get_active_wifi_ssid;
use std::collections::HashSet;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

#[derive(Debug, Clone)]
pub struct CycleOutcome {
    pub status: String,
    pub ssid: Option<String>,
}

struct ServiceState {
    rate_limiter: RateLimiter,
    enabled_profiles: HashSet<String>,
    last_outcome: Option<String>,
    cached_ssid: Option<String>,
    ssid_dirty: bool,
}

pub struct CapyFiService {
    pub config: AppConfig,
    pub logger: Arc<RotatingLogger>,
    probe: ConnectivityProbe,
    ssid_provider: Arc<dyn Fn() -> Option<String> + Send + Sync>,
    state: Mutex<ServiceState>,
    cycle_lock: Mutex<()>,
}

impl CapyFiService {
    pub fn new(config: AppConfig, logger: Arc<RotatingLogger>) -> Self {
        Self::with_ssid_provider(config, logger, Arc::new(get_active_wifi_ssid))
    }

    pub fn with_ssid_provider(
        config: AppConfig,
        logger: Arc<RotatingLogger>,
        ssid_provider: Arc<dyn Fn() -> Option<String> + Send + Sync>,
    ) -> Self {
        let enabled_profiles = config
            .profiles
            .iter()
            .filter(|p| p.enabled)
            .map(|p| p.name.clone())
            .collect();
        let rate_limiter = RateLimiter::new(
            config.global_cfg.min_cooldown_seconds,
            config.global_cfg.max_backoff_seconds,
            config.global_cfg.backoff_multiplier,
        );
        let probe = ConnectivityProbe::new(&config.global_cfg);
        Self {
            config,
            logger,
            probe,
            ssid_provider,
            state: Mutex::new(ServiceState {
                rate_limiter,
                enabled_profiles,
                last_outcome: None,
                cached_ssid: None,
                ssid_dirty: true,
            }),
            cycle_lock: Mutex::new(()),
        }
    }

    pub fn is_profile_enabled(&self, name: &str) -> bool {
        let state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        state.enabled_profiles.contains(name)
    }

    pub fn toggle_profile(&self, name: &str) -> bool {
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let now_enabled = if state.enabled_profiles.contains(name) {
            state.enabled_profiles.remove(name);
            false
        } else {
            state.enabled_profiles.insert(name.to_string());
            true
        };
        let msg = format!(
            "Profile {name} {} from tray",
            if now_enabled { "enabled" } else { "paused" }
        );
        self.logger.log(
            "INFO",
            &msg,
            LogFields {
                profile: Some(name),
                outcome: Some("profile_toggled"),
                ..Default::default()
            },
        );
        now_enabled
    }

    fn verify_online(&self, retries: usize, delay_secs: f64) -> ProbeResult {
        let mut last = self.probe.check();
        for _ in 1..retries.max(1) {
            if last.online {
                return last;
            }
            if delay_secs > 0.0 {
                thread::sleep(Duration::from_secs_f64(delay_secs));
            }
            last = self.probe.check();
        }
        last
    }

    fn should_log(&self, last_outcome: Option<&str>, outcome: &str, trigger_reason: &str) -> bool {
        last_outcome != Some(outcome)
            || matches!(trigger_reason, "cli_once" | "tray_manual" | "tray_resume")
    }

    pub fn reset_all_backoff(&self) {
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        state.rate_limiter.reset_all_failures();
    }

    pub fn resolve_ssid(&self, force_refresh: bool) -> Option<String> {
        if !force_refresh {
            let state = self.state.lock().unwrap_or_else(|e| e.into_inner());
            if !state.ssid_dirty {
                return state.cached_ssid.clone();
            }
        }
        let fresh = (self.ssid_provider)();
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        state.cached_ssid = fresh.clone();
        state.ssid_dirty = false;
        fresh
    }

    pub fn run_cycle(&self, trigger_reason: &str) -> CycleOutcome {
        let _cycle = self.cycle_lock.lock().unwrap_or_else(|e| e.into_inner());
        let probe_result = self.probe.check();
        let force_ssid_refresh = matches!(
            trigger_reason,
            "wlan_event" | "tray_manual" | "tray_resume" | "cli_once"
        );

        if probe_result.online {
            let active_ssid = self.resolve_ssid(force_ssid_refresh);
            let (outcome_status, log_message) = if let Some(ref ssid) = active_ssid {
                if let Some(profile) = self.config.match_profile(ssid) {
                    let enabled = {
                        let state = self.state.lock().unwrap_or_else(|e| e.into_inner());
                        state.enabled_profiles.contains(&profile.name)
                    };
                    if enabled {
                        ("online", "Internet connectivity healthy")
                    } else {
                        ("profile_paused", "Connected SSID profile is paused")
                    }
                } else {
                    (
                        "unmanaged_ssid",
                        "Connected SSID has no matching captive profile",
                    )
                }
            } else {
                ("online", "Internet connectivity healthy")
            };
            let should_log = {
                let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
                state.rate_limiter.reset_all_failures();
                let flag = self.should_log(
                    state.last_outcome.as_deref(),
                    outcome_status,
                    trigger_reason,
                );
                state.last_outcome = Some(outcome_status.to_string());
                flag
            };
            if should_log {
                self.logger.log(
                    "INFO",
                    log_message,
                    LogFields {
                        ssid: active_ssid.as_deref(),
                        trigger_reason: Some(trigger_reason),
                        http_status: probe_result.http_status,
                        recovery_latency_ms: Some(probe_result.latency_ms),
                        outcome: Some(outcome_status),
                        ..Default::default()
                    },
                );
            }
            return CycleOutcome {
                status: outcome_status.to_string(),
                ssid: active_ssid,
            };
        }

        let Some(active_ssid) = self.resolve_ssid(true) else {
            let should_log = {
                let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
                let flag =
                    self.should_log(state.last_outcome.as_deref(), "no_wifi", trigger_reason);
                state.last_outcome = Some("no_wifi".to_string());
                flag
            };
            if should_log {
                self.logger.log(
                    "INFO",
                    "No active Wi-Fi SSID detected; skipping reconnect",
                    LogFields {
                        trigger_reason: Some(trigger_reason),
                        http_status: probe_result.http_status,
                        outcome: Some("no_wifi"),
                        ..Default::default()
                    },
                );
            }
            return CycleOutcome {
                status: "no_wifi".to_string(),
                ssid: None,
            };
        };

        let Some(profile) = self.config.match_profile(&active_ssid).cloned() else {
            let should_log = {
                let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
                let flag = self.should_log(
                    state.last_outcome.as_deref(),
                    "unmanaged_ssid",
                    trigger_reason,
                );
                state.last_outcome = Some("unmanaged_ssid".to_string());
                flag
            };
            if should_log {
                self.logger.log(
                    "INFO",
                    "Connected SSID has no matching captive profile",
                    LogFields {
                        ssid: Some(&active_ssid),
                        trigger_reason: Some(trigger_reason),
                        outcome: Some("unmanaged_ssid"),
                        ..Default::default()
                    },
                );
            }
            return CycleOutcome {
                status: "unmanaged_ssid".to_string(),
                ssid: Some(active_ssid),
            };
        };

        let bypass_cooldown = matches!(
            trigger_reason,
            "tray_manual" | "tray_resume" | "power_resume"
        );
        let (enabled, allowed, wait_seconds) = {
            let state = self.state.lock().unwrap_or_else(|e| e.into_inner());
            let enabled = state.enabled_profiles.contains(&profile.name);
            let (allowed, wait) = state
                .rate_limiter
                .can_attempt(&profile.name, Some(profile.cooldown_seconds));
            (enabled, allowed, wait)
        };

        if !enabled {
            let should_log = {
                let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
                let flag = self.should_log(
                    state.last_outcome.as_deref(),
                    "profile_paused",
                    trigger_reason,
                );
                state.last_outcome = Some("profile_paused".to_string());
                flag
            };
            if should_log {
                self.logger.log(
                    "INFO",
                    "Matched profile is paused",
                    LogFields {
                        ssid: Some(&active_ssid),
                        profile: Some(&profile.name),
                        trigger_reason: Some(trigger_reason),
                        outcome: Some("profile_paused"),
                        ..Default::default()
                    },
                );
            }
            return CycleOutcome {
                status: "profile_paused".to_string(),
                ssid: Some(active_ssid),
            };
        }

        if !allowed && !bypass_cooldown {
            let should_log = {
                let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
                let flag = self.should_log(
                    state.last_outcome.as_deref(),
                    "rate_limited",
                    trigger_reason,
                );
                state.last_outcome = Some("rate_limited".to_string());
                flag
            };
            if should_log {
                let msg = format!("Rate-limited; next attempt in {wait_seconds:.1}s");
                self.logger.log(
                    "INFO",
                    &msg,
                    LogFields {
                        ssid: Some(&active_ssid),
                        profile: Some(&profile.name),
                        trigger_reason: Some(trigger_reason),
                        http_status: probe_result.http_status,
                        outcome: Some("rate_limited"),
                        ..Default::default()
                    },
                );
            }
            return CycleOutcome {
                status: "rate_limited".to_string(),
                ssid: Some(active_ssid),
            };
        }

        let started = Instant::now();
        let auth_res = authenticate_profile(&profile, probe_result.redirect_url.as_deref());
        let verified_online = if auth_res.success {
            self.verify_online(3, 1.0).online
        } else {
            false
        };
        let elapsed_ms = started.elapsed().as_secs_f64() * 1000.0;

        if verified_online {
            let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
            state.rate_limiter.record_success(&profile.name);
            state.last_outcome = Some("reconnected".to_string());
            drop(state);

            self.logger.log(
                "INFO",
                "Captive portal re-authentication succeeded",
                LogFields {
                    ssid: Some(&active_ssid),
                    profile: Some(&profile.name),
                    trigger_reason: Some(trigger_reason),
                    http_status: auth_res.http_status,
                    recovery_latency_ms: Some(elapsed_ms),
                    mode: Some(auth_res.mode),
                    outcome: Some("reconnected"),
                },
            );
            return CycleOutcome {
                status: "reconnected".to_string(),
                ssid: Some(active_ssid),
            };
        }

        let backoff = {
            let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
            let b = state
                .rate_limiter
                .record_failure(&profile.name, Some(profile.cooldown_seconds));
            state.last_outcome = Some("failed".to_string());
            b
        };
        let detail = if auth_res.success {
            format!("post_probe offline | http_info: {}", auth_res.detail)
        } else {
            auth_res.detail
        };
        let msg = format!("Re-authentication failed ({detail}); backoff {backoff:.0}s");
        self.logger.log(
            "WARNING",
            &msg,
            LogFields {
                ssid: Some(&active_ssid),
                profile: Some(&profile.name),
                trigger_reason: Some(trigger_reason),
                http_status: auth_res.http_status,
                recovery_latency_ms: Some(elapsed_ms),
                mode: Some(auth_res.mode),
                outcome: Some("failed"),
            },
        );
        CycleOutcome {
            status: "failed".to_string(),
            ssid: Some(active_ssid),
        }
    }
}
