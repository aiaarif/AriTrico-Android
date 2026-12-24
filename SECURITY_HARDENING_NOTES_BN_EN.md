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
