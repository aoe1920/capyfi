<div align="center">

<img src="assets/tray_connected.png" alt="PortalKeeper" width="84" />

# PortalKeeper

A lightweight utility that auto-reconnects expired captive portal Wi-Fi sessions on Windows 11 and Android.

<br />

<a href="https://github.com/aoe1920/portal-keeper/releases/latest">
  <img src="https://img.shields.io/badge/Download_Setup_EXE-16A34A?style=for-the-badge&logo=windows11&logoColor=white" alt="Download Setup EXE" height="40" />
</a>

<br />
<br />

[![release](https://img.shields.io/github/v/release/aoe1920/portal-keeper?style=flat-square&label=release&labelColor=18181b&color=16a34a)](https://github.com/aoe1920/portal-keeper/releases/latest)
[![downloads](https://img.shields.io/github/downloads/aoe1920/portal-keeper/total?style=flat-square&label=downloads&labelColor=18181b&color=2563eb)](https://github.com/aoe1920/portal-keeper/releases/latest)
[![license](https://img.shields.io/github/license/aoe1920/portal-keeper?style=flat-square&label=license&labelColor=18181b&color=52525b)](LICENSE)

</div>

## Features

- Auto-reconnects **HCMUS Wi-Fi** (`HCMUS-STUDENT` / `HCMUS-PUBLIC`) and **KTX Awing** (`Free Wi-MESH - Rescue`) via pure HTTP without browser clicks.
- Probe-first checks keep internet healthy with minimal latency and avoid unnecessary Windows 11 Location indicator flashes.
- High-contrast Capybara system tray icons for `connected`, `reconnecting`, `error`, and `paused` states.
- Left-click to reconnect immediately, toggle profiles, pause monitoring, and open logs or config directly from the tray.
- Optional startup update check for new GitHub Releases.
- Companion Termux + MacroDroid webhook integration for Android.

## License

[MIT](LICENSE)
