from __future__ import annotations

from core.config import ProfileConfig
from core.profiles.base import AuthResult, PortalStrategy
from core.profiles.hcmus_wifi import HcmusWifiStrategy
from core.profiles.ktx_awing import KtxAwingStrategy

_STRATEGY_REGISTRY: dict[str, type[PortalStrategy]] = {
    "hcmus_wifi": HcmusWifiStrategy,
    "ktx_awing": KtxAwingStrategy,
}


def build_strategy(profile: ProfileConfig) -> PortalStrategy:
    strategy_cls = _STRATEGY_REGISTRY.get(profile.strategy)
    if strategy_cls is None:
        raise ValueError(f"Unsupported portal strategy: {profile.strategy}")
    return strategy_cls(profile)


__all__ = [
    "AuthResult",
    "PortalStrategy",
    "HcmusWifiStrategy",
    "KtxAwingStrategy",
    "build_strategy",
]
