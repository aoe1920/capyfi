<div align="center">

<img src="assets/tray_connected.png" alt="CapyFi" width="84" />

# CapyFi

A lightweight **Rust native** utility that auto-reconnects expired captive portal Wi-Fi sessions on Windows 11.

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

- **Native Rust Windows app (`native/`):** Single executable with embedded Capybara icons, unified `ureq` + `rustls` HTTP stack, Win32 Native Wifi API (`wlanapi.dll`), and no external runtime required.
- **1-click Velopack installer & in-app updates:** Installs per-user into `%LocalAppData%\CapyFi\` with persistent user data separated under `%LocalAppData%\CapyFi\data\`. Supports Velopack in-app updates with download percentage progress and manual update checks.
- **Pure HTTP auto-reconnect:** Supports **HCMUS Wi-Fi** (`HCMUS-STUDENT` / `HCMUS-PUBLIC`, OPNsense AJAX logon) and **KTX Awing** (`Free Wi-MESH - Rescue`, `VerifyUrl → GetCustomer → GetCampaignHtml → frmLogin`) without browser clicks.
- **Probe-first & game-friendly:** Skips Wi-Fi SSID queries while online to prevent Windows 11 Location indicator flashes, uses an event-driven `GetMessageW` tray loop (0% idle CPU), resets backoff when online, retries `post_probe` up to 3 times after submit, and suppresses duplicate status logs.
- **System tray controls:** Left-click to toggle pause/resume (reconnect immediately on resume); right-click to reconnect now, pause, toggle and persist Wi-Fi profiles, toggle **Khởi động cùng Windows**, open logs/config/install folder, and check or toggle GitHub/Velopack updates.
- **First-run guidance:** Displays a Windows notification reminding users to open `^` on the Windows 11 taskbar if the tray icon is hidden.

## Architecture & Releases

- `native/` — Windows 11 app (`Rust`, `ureq`, `scraper`, `serde_yml`, `tray-icon`, `velopack`, `windows-sys`, `winresource`).
- `config/profiles.yaml` — Wi-Fi profile, display label, probe, cooldown, and update-check configuration.
- `assets/` — Capybara tray PNGs and multi-size `capyfi.ico`.
- `scripts/build_native.ps1` — Local release build and Velopack packaging script.
- `.github/workflows/ci.yml` — Automated `cargo fmt --check`, `cargo clippy --locked --all-targets -- -D warnings`, and `cargo test --locked` on Windows.
- `.github/workflows/release.yml` — Automated release pipeline triggered by pushing tag `v*.*.*` (`cargo test` → `cargo build --release` → `vpk pack --runtime win-x64` → `SHA256SUMS.txt` → GitHub Release).

```powershell
git tag v0.2.3
git push origin v0.2.3
```

## License

[MIT](LICENSE)
