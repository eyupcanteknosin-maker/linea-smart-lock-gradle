# Linea Smart Access Pro

Android source is stored directly in this repository:

- `app/` — Android application, Kotlin source, manifest and resources
- `gradle/wrapper/` — Gradle wrapper
- `kilit_linea.ino` — ESP32 firmware

The Android project is built directly from these folders. No source ZIP is required.

## Android CI and in-app updates

The Android CI workflow builds the checked-in project, signs the APK with the configured keystore, and publishes the latest APK and `latest.json` manifest to the GitHub Release named `latest`.

Configure these repository secrets:

- `ANDROID_KEYSTORE_BASE64`: Base64-encoded keystore file
- `ANDROID_KEYSTORE_PASSWORD`: Keystore password
- `ANDROID_KEY_ALIAS`: Signing key alias
- `ANDROID_KEY_PASSWORD`: Signing key password

The app checks for updates on launch (at most once every six hours) and has a manual check in Settings. It downloads the APK, verifies its SHA-256 hash, and opens Android's package installer. Android requires the user to confirm installation; silent installation is not supported for an ordinary app.

Keep the same application ID and signing key for updates to install over the existing app and retain its local data. Increase `versionCode` and `versionName` in `app/build.gradle` for each new app version.
