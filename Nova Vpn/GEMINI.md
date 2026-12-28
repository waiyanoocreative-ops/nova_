# NovaVPN — Project Rules & Context

## Project Identity
- **App Name:** NovaVPN
- **Application ID:** `com.novavpn.app`
- **Brand & Design:** Fresh, modern dark Material 3 UI. Original design only — **no third-party branding, code, icons, or assets** (do not copy from any external APK/XAPK).
- **Platform:** Native Android — Kotlin, ViewBinding, Coroutines, DataStore, RecyclerView, Material 3 (`minSdk 26`).

## Language & Communication Rules
- **App UI:** English only (`strings.xml`, labels, notifications, dialogs).
- **Chat Explanations:** Simple, clear **Burmese (မြန်မာဘာသာ)** for a user who does not know coding.
- **Pacing:** Work in **ONE small step at a time** (no parallel agents). Summarize clearly and wait for approval before moving to the next major step.

## $0 Free Stack & Infrastructure Rules
- **Backend / Server List:** GitHub Actions (`.github/workflows/update-servers.yml`) + `scripts/fetch-servers.js` fetching the public VPN Gate CSV approximately every 30 minutes (plus manual `workflow_dispatch`), saving the top 30 active OpenVPN servers (sorted by score/speed, tagged `tcp`/`udp` + port) to `data/servers.json`.
- **Offline Fallback:** `app/src/main/assets/seed_servers.json`.
- **No Cloudflare Infrastructure:** Do **NOT** use Cloudflare Workers, Pages, CDN, R2, DNS proxying, or any Cloudflare backend services.
  - *Allowed exception:* User-selectable DNS server IP `1.1.1.1` (Cloudflare DNS) inside Android Settings alongside Google (`8.8.8.8`) and Quad9 (`9.9.9.9`).
- **No Paid Bloat (Phase 1):** Do not add Play Billing or paid backend dependencies. Keep Ads **placeholder-ready only** behind a modular `AdManager` interface (`NoOpAdManager` stub + remote toggle via `data/app_config.json`) — do not bundle live Ads SDKs until explicitly requested in a later phase.
- **Admin Panel ($0 Free Approach):** Plan for a separate lightweight Admin Panel Android app (`admin-app/`) that manages `data/app_config.json` (ads on/off, announcement message, maintenance mode, pinned/blocked servers, min version, and triggering the server refresh workflow) via the **GitHub REST API** — $0 cost, no server, no Cloudflare. The owner's GitHub token must be entered at runtime on the device and **never hardcoded or committed to git**.

## VPN Architecture Rules
- Keep VPN logic behind a clean, modular **`VpnEngine`** interface so Phase 2 can plug in `ics-openvpn` (OpenVPN uses `vpn` / `vpn` credentials on VPN Gate; document legacy cipher support such as `AES-128-CBC` / `data-ciphers-fallback` where needed) without rewriting UI.
- Favor **UDP** for lower latency/better speed, while tagging **TCP** servers + port for networks that restrict UDP.
- Keep the app lightweight with local caching + seed fallback for fast startup.

## Security Rules (Strict)
- **Never commit signing keys or secrets:** Keep `*.jks`, `*.keystore`, `keystore.properties`, `signing.properties`, `local.properties`, and all passwords/tokens strictly outside git.
- Do not hardcode real private credentials or secrets in source files.

## Build Integrity Rules
- Always preserve working builds.
- Keep edits minimal, focused, and easy to revert.
- Verify syntax/structure after each step and clearly note what has vs. has not been build-tested (especially before Gradle/Android SDK verification).
