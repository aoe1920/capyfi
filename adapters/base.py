from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass


@dataclass(frozen=True, slots=True)
class NetworkState:
    connected: bool
    ssid: str | None
    bssid: str | None = None
    interface: str | None = None


class PlatformAdapter(ABC):
    @abstractmethod
    def get_network_state(self) -> NetworkState:
        raise NotImplementedError

    @abstractmethod
    def acquire_lock(self) -> bool:
        raise NotImplementedError

    @abstractmethod
    def release_lock(self) -> None:
        raise NotImplementedError
