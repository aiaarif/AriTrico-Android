# AriTrico Android App (v12.0.1)

Native Android WebView wrapper for **AriTrico** (`https://arifelettrico.netlify.app/`).

- **Offline first:** Full v12.0.1 web app is bundled inside `app/src/main/assets/www/`.
- **Automatic Netlify updates:** Background updater checks `https://arifelettrico.netlify.app/sw.js` and `index.html` (`ETag` + `SHA-256`) using the WebView User-Agent, validates the download, atomically swaps `filesDir/ota_www/`, and shows a **New Update Available — Update Now** banner.
- **Single OS launch icon:** Uses Android 12+ SplashScreen API with `#001124` background — zero duplicate splash artwork.
- **Full Android integration:** `localStorage`, audio, vibration, JSON file import/export, PNG download to `Downloads/`, PDF print dialog, and external browser/email links.
- **Automated build:** Push to GitHub `main` (or trigger manually under **Actions**) to build `AriTrico-v12.0.1.apk` via GitHub Actions.
