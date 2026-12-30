from __future__ import annotations

import time
from dataclasses import dataclass, field


@dataclass
class ProfileAttemptState:
    last_attempt_at: float = 0.0
    consecutive_failures: int = 0
    next_allowed_at: float = 0.0


@dataclass
class RateLimiter:
    min_cooldown_seconds: int = 60
    max_backoff_seconds: int = 900
    backoff_multiplier: float = 2.0
    _states: dict[str, ProfileAttemptState] = field(default_factory=dict)

    def __post_init__(self) -> None:
        if self.min_cooldown_seconds < 60:
            self.min_cooldown_seconds = 60

    def can_attempt(self, profile_name: str, cooldown_override: int | None = None) -> tuple[bool, float]:
        now = time.monotonic()
        state = self._states.get(profile_name)
        if state is None:
            return True, 0.0

        effective_cooldown = max(self.min_cooldown_seconds, cooldown_override or self.min_cooldown_seconds)
        cooldown_ready_at = state.last_attempt_at + effective_cooldown
        earliest_allowed = max(cooldown_ready_at, state.next_allowed_at)

        if now >= earliest_allowed:
            return True, 0.0
        return False, earliest_allowed - now

    def record_success(self, profile_name: str) -> None:
        now = time.monotonic()
        self._states[profile_name] = ProfileAttemptState(
            last_attempt_at=now,
            consecutive_failures=0,
            next_allowed_at=now + self.min_cooldown_seconds,
        )

    def record_failure(self, profile_name: str, cooldown_override: int | None = None) -> float:
        now = time.monotonic()
        state = self._states.get(profile_name, ProfileAttemptState())
        failures = state.consecutive_failures + 1
        base_cooldown = max(self.min_cooldown_seconds, cooldown_override or self.min_cooldown_seconds)
        delay = min(
            float(self.max_backoff_seconds),
            float(base_cooldown) * (self.backoff_multiplier ** (failures - 1)),
        )
        self._states[profile_name] = ProfileAttemptState(
            last_attempt_at=now,
            consecutive_failures=failures,
            next_allowed_at=now + delay,
        )
        return delay

    def get_state(self, profile_name: str) -> ProfileAttemptState | None:
        return self._states.get(profile_name)
