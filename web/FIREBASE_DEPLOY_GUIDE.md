# NovaVPN — Firebase Hosting Deploy Guide ($0 Free)

Your website files are ready inside `web/public/`:
- `index.html` — Modern dark Obsidian + Electric Lime download page (points directly to the signed `v2.5.3` APK download — zero GitHub webpage shown to users, unlimited download bandwidth!)
- `privacy.html` — Privacy Policy page (required by Start.io & Play Store)

## Quick 3-Step Deploy (One-Time Setup)

1. **Create a free Firebase project** (no credit card needed — Spark Plan):
   - Open [console.firebase.google.com](https://console.firebase.google.com/)
   - Click **Create a project** → name it e.g. `novavpn-app` → disable Analytics (optional) → **Create**.
2. **Install Firebase CLI & log in** (on your PC with Node.js installed):
   ```powershell
   npm install -g firebase-tools
   firebase login
   ```
3. **Deploy from `d:\Nova Vpn\web`**:
   ```powershell
   cd "d:\Nova Vpn\web"
   firebase use --add   # pick your Firebase project (e.g. novavpn-app)
   firebase deploy --only hosting
   ```

Your live URLs will be:
- Download Page: `https://<your-project-id>.web.app`
- Privacy Policy: `https://<your-project-id>.web.app/privacy.html`

## After Deploy
Paste your live Download Page URL into **Start.io Portal → My Applications → NovaVPN → App URL** to improve ad fill rate and revenue!

## Updating to a New Version Later
1. Update the version & direct APK link inside `web/public/index.html`
2. Run `firebase deploy --only hosting`
