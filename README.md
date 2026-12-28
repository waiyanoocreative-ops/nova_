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
- **Phase 1 (Current):** Backend script + GitHub Actions server sync + cloud APK builder, `app_config.json`, offline `seed_servers.json`, dark Material 3 UI (Home, Servers, Settings with Split Tunneling app picker), DataStore, modular `VpnEngine` (`StubVpnEngine`), modular `AdManager` (`NoOpAdManager`), and `admin-app/`.
- **Phase 2:** Integrate `ics-openvpn` implementing `VpnEngine` (VPN Gate `vpn`/`vpn` credentials + legacy `AES-128-CBC` / `data-ciphers-fallback` support), foreground VPN notification, and Android VPN permission dialog.
- **Optional Ads:** Wire a real AdMob implementation behind `AdManager` controlled by `data/app_config.json`.
