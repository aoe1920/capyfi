# Captive Portal DevTools Capture & Selector Guide

Use this guide while connected to each target Wi-Fi network to capture the exact `POST` payload, headers, and DOM selectors needed to finalize `config/profiles.yaml`.

## 1. Preparing Browser DevTools

1. Connect your Windows 11 laptop to the target Wi-Fi (`HCMUS-Student`, `HCMUS-Public`, or `Free-Wifimesh`) when the session is expired.
2. Open **Microsoft Edge** or **Google Chrome** and press `F12` (or `Ctrl+Shift+I`) to open DevTools.
3. Open the **Network** tab:
   - Check **Preserve log** (critical so redirects do not clear the capture).
   - Check **Disable cache**.
   - Filter by **Doc** or **Fetch/XHR** when needed.

---

## 2. Capturing Profile A: University Wi-Fi (`HCMUS-Student` / `HCMUS-Public`)

1. Navigate to `https://netadmin.hcmus.edu.vn/wifi-hcmus-free`.
2. In the **Elements** tab, inspect the Terms & Conditions checkbox and submit button:
   - Right-click the checkbox -> **Copy** -> **Copy selector** -> update `profiles.hcmus_wifi.browser.checkbox_selector`.
   - Note the checkbox `name` and `value` attributes (e.g., `name="agree" value="1"`) -> update `profiles.hcmus_wifi.http.checkbox_field` and `checkbox_value`.
   - Right-click the **Tiếp tục / Continue** button -> **Copy selector** -> update `profiles.hcmus_wifi.browser.submit_selector`.
3. Check the checkbox and click **Tiếp tục**.
4. In the **Network** tab, click the `POST` request triggered by the button:
   - **Headers -> General -> Request URL**: copy into `profiles.hcmus_wifi.http.submit_url`.
   - **Headers -> General -> Request Method**: verify `POST` (or `GET`) in `profiles.hcmus_wifi.http.method`.
   - **Payload -> Form Data**: note any hidden/CSRF fields (e.g., `_token`, `csrf_token`, `action`, `magic`) and static parameters. Add static key-value pairs to `profiles.hcmus_wifi.http.extra_payload` and dynamic token field names to `profiles.hcmus_wifi.http.csrf_field_names`.

---

## 3. Capturing Profile B: Dormitory Wi-Fi (`Free-Wifimesh` / Awing)

1. Navigate to `http://connectivitycheck.gstatic.com/generate_204` or `http://v1.awingconnect.vn` so the captive gateway appends its session query parameters (such as `sessionId`, `gw_address`, `gw_port`, or `ap_mac`).
2. Watch the **Network** tab during the 5-second countdown:
   - Note whether the countdown is purely client-side JS or if it polls/fetches an API endpoint before enabling the **Continue** button.
3. In the **Elements** tab, inspect the **Continue** button:
   - Update `profiles.ktx_awing.browser.submit_selector` with its exact ID/class selector.
4. Once the 5-second countdown completes, click **Continue** and inspect the resulting `POST` (or `GET` / `Fetch`) request in **Network**:
   - If the request is a standard form `POST` with static/hidden fields, copy the **Request URL** to `profiles.ktx_awing.http.submit_url` and any static payload fields to `profiles.ktx_awing.http.extra_payload`.
   - If the request relies on dynamically computed JS tokens or multi-step XHR calls, leave `execution_mode: "http_then_browser"` (or set `"browser_only"`) so `DualModeExecutor` automatically handles the 5-second timer and click via Playwright.

---

## 4. Verifying Captured Config

Run a dry-run check first:

```powershell
.\.venv\Scripts\python.exe main.py --once --dry-run
```

Then test a live HTTP-only or full dual-mode reconnect:

```powershell
.\.venv\Scripts\python.exe main.py --once
```

Check `logs/auto_wifi.log` for structured JSON entries showing `ssid`, `http_status`, `mode`, `outcome`, and `recovery_latency_ms`.
