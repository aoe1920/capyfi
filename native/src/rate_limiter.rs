use std::collections::HashMap;
use std::time::{Duration, Instant};

#[derive(Debug, Clone)]
pub struct ProfileRateState {
    pub last_attempt: Option<Instant>,
    pub consecutive_failures: u32,
    pub next_allowed: Option<Instant>,
}

pub struct RateLimiter {
    min_cooldown: f64,
    max_backoff: f64,
    multiplier: f64,
    states: HashMap<String, ProfileRateState>,
}

impl RateLimiter {
    pub fn new(min_cooldown_seconds: u64, max_backoff_seconds: u64, multiplier: f64) -> Self {
        let min_cooldown = (min_cooldown_seconds.max(60)) as f64;
        Self {
            min_cooldown,
            max_backoff: (max_backoff_seconds as f64).max(min_cooldown),
            multiplier: multiplier.max(1.0),
            states: HashMap::new(),
        }
    }

    pub fn can_attempt(&self, profile_name: &str, cooldown_override: Option<u64>) -> (bool, f64) {
        let Some(state) = self.states.get(profile_name) else {
            return (true, 0.0);
        };
        let now = Instant::now();
        let mut wait = 0.0_f64;
        if let Some(next_allowed) = state.next_allowed {
            if next_allowed > now {
                wait = wait.max(next_allowed.duration_since(now).as_secs_f64());
            }
        }
        let cooldown = cooldown_override
            .map(|c| (c as f64).max(self.min_cooldown))
            .unwrap_or(self.min_cooldown);
        if let Some(last) = state.last_attempt {
            let elapsed = now.duration_since(last).as_secs_f64();
            if elapsed < cooldown {
                wait = wait.max(cooldown - elapsed);
            }
        }
        if wait > 0.0 {
            (false, wait)
        } else {
            (true, 0.0)
        }
    }

    pub fn record_success(&mut self, profile_name: &str) {
        let now = Instant::now();
        let entry = self
            .states
            .entry(profile_name.to_string())
            .or_insert(ProfileRateState {
                last_attempt: None,
                consecutive_failures: 0,
                next_allowed: None,
            });
        entry.last_attempt = Some(now);
        entry.consecutive_failures = 0;
        entry.next_allowed = Some(now + Duration::from_secs_f64(self.min_cooldown));
    }

    pub fn record_failure(&mut self, profile_name: &str, cooldown_override: Option<u64>) -> f64 {
        let now = Instant::now();
        let entry = self
            .states
            .entry(profile_name.to_string())
            .or_insert(ProfileRateState {
                last_attempt: None,
                consecutive_failures: 0,
                next_allowed: None,
            });
        entry.last_attempt = Some(now);
        entry.consecutive_failures = entry.consecutive_failures.saturating_add(1);
        let base = cooldown_override
            .map(|c| (c as f64).max(self.min_cooldown))
            .unwrap_or(self.min_cooldown);
        let delay = (base
            * self
                .multiplier
                .powi((entry.consecutive_failures - 1) as i32))
        .min(self.max_backoff);
        entry.next_allowed = Some(now + Duration::from_secs_f64(delay));
        delay
    }

    #[cfg(test)]
    pub fn has_failures(&self, profile_name: &str) -> bool {
        self.states
            .get(profile_name)
            .map(|s| s.consecutive_failures > 0)
            .unwrap_or(false)
    }

    pub fn reset_all_failures(&mut self) {
        for state in self.states.values_mut() {
            if state.consecutive_failures > 0 {
                state.consecutive_failures = 0;
                state.next_allowed = None;
            }
        }
    }
}
