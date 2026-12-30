from __future__ import annotations

import json
import logging
from logging.handlers import RotatingFileHandler
from pathlib import Path
from typing import Any


class StructuredJsonFormatter(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:
        payload: dict[str, Any] = {
            "timestamp": self.formatTime(record, datefmt="%Y-%m-%dT%H:%M:%S%z"),
            "level": record.levelname,
            "logger": record.name,
            "message": record.getMessage(),
        }
        extra_fields = getattr(record, "structured_fields", None)
        if isinstance(extra_fields, dict):
            payload.update(extra_fields)
        if record.exc_info:
            payload["exception"] = self.formatException(record.exc_info)
        return json.dumps(payload, ensure_ascii=False)


def configure_logger(
    log_file: str | Path = "logs/auto_wifi.log",
    max_bytes: int = 5_242_880,
    backup_count: int = 3,
    level: int = logging.INFO,
) -> logging.Logger:
    log_path = Path(log_file)
    log_path.parent.mkdir(parents=True, exist_ok=True)

    logger = logging.getLogger("portal_keeper")
    logger.setLevel(level)
    logger.propagate = False

    if logger.handlers:
        return logger

    file_handler = RotatingFileHandler(
        filename=log_path,
        maxBytes=max_bytes,
        backupCount=backup_count,
        encoding="utf-8",
    )
    file_handler.setFormatter(StructuredJsonFormatter())
    logger.addHandler(file_handler)

    console_handler = logging.StreamHandler()
    console_handler.setFormatter(
        logging.Formatter("%(asctime)s [%(levelname)s] %(message)s", datefmt="%H:%M:%S")
    )
    logger.addHandler(console_handler)

    return logger


def log_event(
    logger: logging.Logger,
    message: str,
    *,
    level: int = logging.INFO,
    ssid: str | None = None,
    trigger_reason: str | None = None,
    http_status: int | None = None,
    recovery_latency_ms: float | None = None,
    profile: str | None = None,
    mode: str | None = None,
    outcome: str | None = None,
) -> None:
    fields: dict[str, Any] = {}
    if ssid is not None:
        fields["ssid"] = ssid
    if trigger_reason is not None:
        fields["trigger_reason"] = trigger_reason
    if http_status is not None:
        fields["http_status"] = http_status
    if recovery_latency_ms is not None:
        fields["recovery_latency_ms"] = round(recovery_latency_ms, 2)
    if profile is not None:
        fields["profile"] = profile
    if mode is not None:
        fields["mode"] = mode
    if outcome is not None:
        fields["outcome"] = outcome

    logger.log(level, message, extra={"structured_fields": fields})
