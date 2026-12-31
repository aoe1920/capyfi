<div align="center">

<img src="assets/tray_connected.png" alt="CapyFi" width="84" />

# CapyFi

Lightweight Windows 11 utility that automatically reconnects expired captive portal Wi-Fi sessions.

<br />

<a href="https://github.com/aoe1920/capyfi/releases/latest">
  <img src="https://img.shields.io/badge/Download_Setup_EXE-16A34A?style=for-the-badge&logo=windows11&logoColor=white" alt="Download Setup EXE" height="40" />
</a>

<br />
<br />

[![release](https://img.shields.io/github/v/release/aoe1920/capyfi?style=flat-square&label=release&labelColor=18181b&color=16a34a)](https://github.com/aoe1920/capyfi/releases/latest)
[![ci](https://img.shields.io/github/actions/workflow/status/aoe1920/capyfi/ci.yml?style=flat-square&label=ci&labelColor=18181b)](https://github.com/aoe1920/capyfi/actions/workflows/ci.yml)
[![downloads](https://img.shields.io/github/downloads/aoe1920/capyfi/total?style=flat-square&label=downloads&labelColor=18181b&color=2563eb)](https://github.com/aoe1920/capyfi/releases/latest)
[![license](https://img.shields.io/github/license/aoe1920/capyfi?style=flat-square&label=license&labelColor=18181b&color=52525b)](LICENSE)

</div>

## Quick Start

1. Download and run **`CapyFi-win-Setup.exe`** from [Releases](https://github.com/aoe1920/capyfi/releases/latest).
2. Look for the Capybara icon in the Windows 11 system tray (click `^` near the clock if hidden).
3. If Windows SmartScreen warns on an unsigned app, click **More info → Run anyway**.

## Features

- **1-click install & auto-update:** Installs cleanly per-user with no extra runtime needed and preserves your settings across updates.
- **Auto-reconnect Wi-Fi:** Works in the background for **HCMUS Wi-Fi** (`HCMUS-STUDENT` / `HCMUS-PUBLIC`) and **KTX Awing** (`Free Wi-MESH - Rescue`) with no browser clicks required.
- **Lightweight & quiet:** Uses virtually no CPU while idle and avoids flashing the Windows 11 Location icon while online.
- **Simple tray controls:**
  - **Left-click:** Toggle pause/resume (reconnects immediately on resume).
  - **Right-click:** Reconnect now, toggle Wi-Fi profiles, toggle **Khởi động cùng Windows**, open logs/config/folder, and check for updates (with live download `%`).

## License

[MIT](LICENSE)
