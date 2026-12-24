# AriTrico unified Android + Netlify project

This repository is the shared source for the Android APK and Netlify website.

## Netlify
The root `netlify.toml`:
- runs `protect.py` against `app/src/main/assets/www/index.html`;
- publishes the protected loader as `public/index.html`;
- copies the PWA manifest, service worker, icons and `robots.txt` to `public/`;
- deploys the `netlify/edge-functions/botblock.js` Edge Function.

Netlify Build command and publish directory are defined in `netlify.toml`. Do not override them in the Netlify UI unless necessary.

## Android
The Android app continues to bundle the original, unwrapped web app at:
`app/src/main/assets/www/index.html`
The Netlify protection wrapper is generated only into `public/index.html`; it does not overwrite Android's bundled HTML.

## Important limitations
- `protect.py` is a deterrent, not real source-code security. It cannot prevent a determined user from extracting content or capturing a running page.
- The uploaded `robots.txt` asks crawlers not to crawl the site; robots.txt is voluntary and does not technically block access. The Edge Function blocks user agents matching its configured list, but user-agent blocking can be bypassed and may block legitimate clients if the list is too broad.
- The old `netlify.toml` referenced `tdmrep.json`, `_headers`, and `LICENSE.txt`, which were not present in the supplied files. This build does not reference missing files.
