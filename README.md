# NovaVPN

Original dark Material 3 Android VPN app (`com.novavpn.app`) + companion **NovaVPN Admin** app (`com.novavpn.admin`) built on a **$0 free stack** with **zero Cloudflare infrastructure**.

## No-PC Cloud Build (Easiest Setup — $0 Free)
You do **not** need Android Studio installed on your computer:
1. Upload this folder to a new GitHub repository (public repo works best for raw JSON URLs).
2. Open the **Actions** tab on GitHub:
   - Run **Update VPN Servers** once to generate `data/servers.json` (runs every ~30 min automatically afterwards).
   - **Build NovaVPN APKs** runs automatically on push (or run it manually) and automatically injects your repo's `servers.json` and `app_config.json` URLs.
3. Download both ready-to-install APKs from the workflow run's **Artifacts** section:
   - `NovaVPN-debug-apk` (`com.novavpn.app`)
   - `NovaVPN-Admin-debug-apk` (`com.novavpn.admin`)

## Admin Panel Setup
1. Create a **Fine-grained Personal Access Token** on GitHub scoped **only** to this repository with:
   - `Contents`: Read and write
   - `Actions`: Read and write
2. Open **NovaVPN Admin**, enter your GitHub username, repository name, and token, then tap **Load Current Config**.
3. Toggle **Ads**, **Maintenance Mode**, **Announcement**, or **Pinned/Blocked servers**, then tap **Save & Push Config**.
4. Tap **Trigger Server List Refresh** to run `update-servers.yml` on demand.

## Security Rules
- Never commit `*.jks`, `*.keystore`, `keystore.properties`, `signing.properties`, `local.properties`, or any tokens/passwords.
- `.gitignore` already blocks these files.

## Roadmap
- **Phase 1 (Done):** Backend script + GitHub Actions server sync + cloud APK builder, `app_config.json`, offline `seed_servers.json`, dark Material 3 UI, DataStore, modular `VpnEngine`, modular `AdManager`, and `admin-app/`.
- **Phase 2 (Current):** Real OpenVPN tunnel via open-source `ics-openvpn` (`vpnLib` v0.7.69, GPLv3, fetched automatically in CI at pinned commit), VPN Gate `vpn`/`vpn` credentials + legacy `AES-128-CBC` / `data-ciphers-fallback` compatibility, VPN permission + notification flow, live upload/download stats, country flag emojis, real TCP ping tester, and auto-reconnect.
- **Later (Release & Optional Ads):** Release signing keystore (`.jks`, kept outside git), optional Play Store packaging, and AdMob implementation behind `AdManager`.
