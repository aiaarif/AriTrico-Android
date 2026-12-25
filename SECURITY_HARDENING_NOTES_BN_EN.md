# AriTrico security hardening notes

## What changed
- Enabled R8 minification/obfuscation for both debug and release Android build variants.
- Added keep rules for the WebView JavaScript bridge so exposed JavaScript method names remain callable.
- No HTML, CSS, JavaScript, circuit simulation, assets, Android activity logic, OTA logic, Netlify config,
  `protect.py`, `robots.txt`, or Edge Function source was changed.

## Important limitations
- Obfuscation makes Java bytecode harder to read; it does not make an APK impossible to reverse engineer.
- The GitHub workflow still creates the existing debug APK. This remains debug-signed and should not be treated
  as a production signing setup. For reliable app updates across releases, configure a private, persistent
  release keystore in GitHub Actions secrets and never commit the keystore/password to the repository.
- Runtime anti-debugging, certificate pinning, and app-signature self-checks were intentionally not added:
  they need a stable production signing certificate and careful testing, otherwise they can break installation,
  OTA updates, or legitimate debugging.
- The existing `protect.py` is a deterrent, not encryption or server-side access control.
- The existing Edge Function and robots rules were preserved exactly. User-agent blocking can be bypassed
  and should not be considered authentication.

## Validation status
- ZIP structure and unchanged web/Android source files were checked.
- A Gradle build was not run in this environment. Run the existing GitHub Actions workflow and test the APK
  on-device before replacing the currently working APK.


## Offline APK web-asset protection (this update)
- The Android build now copies all web assets to a generated build-only assets directory and runs `protect.py` on the copied `www/index.html`.
- The original editable source at `app/src/main/assets/www/index.html` is not modified.
- `MainActivity` reads the packaged wrapper, and `OtaUpdater.readBundledIndex()` unpacks and validates it in native code before serving it to WebView. The WebView never executes the wrapper's decompression loader.
- OTA downloads continue to use the existing `unpackIfProtected()` path and store validated plain HTML in the app-private OTA directory.
- This is obfuscation/deterrence, not cryptographic secrecy: the payload and key are both inside the APK and a determined reverse engineer can recover them.
- GitHub Actions / local Android builds require Python 3 (`python3`) on PATH. The GitHub-hosted Ubuntu runner includes it.
- Build and on-device validation are still required before replacing the currently installed APK.
