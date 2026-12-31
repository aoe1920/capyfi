<div align="center">

<img src="assets/tray_connected.png" alt="CapyFi" width="84" />

# CapyFi

A lightweight **Rust native** utility that auto-reconnects expired captive portal Wi-Fi sessions on Windows 11 (with a Python fallback and Android Termux companion).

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

## Features

- **Native Rust Windows app (`native/`):** Single executable with embedded Capybara icons (Control Panel, Start Menu, Desktop, Task Manager, Tray, first-run notification), no runtime required.
- **1-click Velopack installer:** Installs cleanly per-user into `%LocalAppData%\CapyFi\` (~3.3 MB installed) with automatic Start Menu/Desktop shortcuts and uninstall support.
- **Pure HTTP auto-reconnect:** Supports **HCMUS Wi-Fi** (`HCMUS-STUDENT` / `HCMUS-PUBLIC`, OPNsense AJAX logon) and **KTX Awing** (`Free Wi-MESH - Rescue`, `VerifyUrl → GetCustomer → frmLogin`) without browser clicks.
- **Probe-first & game-friendly:** Skips `netsh` while online to prevent Windows 11 Location indicator flashes, resets backoff when online, retries `post_probe` up to 3 times after submit, and suppresses duplicate status logs.
- **Compact system tray menu:** Left-click to reconnect immediately; right-click to pause, toggle Wi-Fi profiles, open logs/config/folder, and toggle GitHub update checks.
- **First-run guidance:** Displays a Windows notification reminding users to open `^` on the Windows 11 taskbar if the tray icon is hidden.
- **Python fallback & Android companion:** Legacy Python implementation (`v0.1.1`) remains at the repo root alongside `scripts/termux_setup.sh` for Termux + MacroDroid webhook usage.

## Architecture & Releases

- `native/` — Primary Windows 11 app (`Rust`, `reqwest`, `scraper`, `tray-icon`, `velopack`, `winresource`).
- `config/profiles.yaml` — Shared Wi-Fi profile, probe, cooldown, and update-check configuration.
- `assets/` — Capybara tray PNGs and multi-size `portal_keeper.ico`.
- `.github/workflows/ci.yml` — Automated Rust (`cargo test --locked`) and Python (`pytest`) checks on Windows.
- `.github/workflows/release.yml` — Automated release pipeline triggered by pushing tag `v*.*.*` (`cargo test` → `cargo build --release` → `vpk pack --runtime win-x64` → `SHA256SUMS.txt` → GitHub Release with structured notes).

```powershell
git tag v0.2.3
git push origin v0.2.3
```

## License

[MIT](LICENSE)
