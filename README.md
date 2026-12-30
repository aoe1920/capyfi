# PortalKeeper

Cross-platform **Captive Portal Auto-Reconnect Utility** for Windows 11 and Android (Termux + MacroDroid).

- **HCMUS Wi-Fi (`HCMUS-STUDENT` / `HCMUS-PUBLIC`):** Automatic OPNsense captive portal re-authentication via pure HTTP (`httpx`).
- **Dormitory Wi-Fi (`Free Wi-MESH - Rescue`):** Automatic MikroTik SPA + Awing AJAX re-authentication (`VerifyUrl` → `GetCustomer` → `contentAuthenForm`) via pure HTTP (`httpx`), skipping browser ads/timers.
- **Privacy-friendly probing:** Probe-first design checks `generate_204` before calling `netsh`, minimizing Windows 11 Location indicator flashes while online.
- **Windows 11 System Tray:** High-contrast Capybara status icons (`connected`, `reconnecting`, `error`, `paused`), left-click immediate reconnect, profile toggles, log/config shortcuts, and optional startup update check.

## Quick Start (Windows 11)

```powershell
python -m pip install -r requirements.txt
python main.py --tray
```

Build installer (`PortalKeeper-Setup.exe`):

```powershell
python -m pip install pyinstaller
winget install JRSoftware.InnoSetup
powershell -ExecutionPolicy Bypass -File .\scripts\build_windows.ps1
```

> **Note:** Unsigned builds may trigger Windows SmartScreen on first run (*More info → Run anyway*).

## Android (Termux + MacroDroid)

```bash
bash scripts/termux_setup.sh
```

Configure MacroDroid to call `http://127.0.0.1:8765/trigger?ssid=[wifi_ssid]&reason=macrodroid` on Wi-Fi state change or a 15-minute timer.

## License

MIT — Copyright (c) 2027 aoe1920
