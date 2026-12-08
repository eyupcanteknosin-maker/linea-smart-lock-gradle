# linea-smart-lock-gradle

## Android CI and in-app updates

The Android CI workflow builds the app from `LineaSmartLock_v13_1.zip`, applies the updater integration in `.github/scripts/integrate-updater.py`, signs the APK with the configured keystore, and publishes the latest APK and `latest.json` manifest to the GitHub Release named `latest`.

Configure these repository secrets:

- `ANDROID_KEYSTORE_BASE64`: Base64-encoded keystore file
- `ANDROID_KEYSTORE_PASSWORD`: Keystore password
- `ANDROID_KEY_ALIAS`: Signing key alias
- `ANDROID_KEY_PASSWORD`: Signing key password

The Android app checks for updates on launch (at most once every six hours) and has a manual check in Settings. It downloads the APK, verifies its SHA-256 hash, and opens Android's package installer. Android requires the user to confirm installation; silent installation is not supported for an ordinary app.

Keep the same application ID and signing key for updates to install over the existing app and retain its local data. Increase `versionCode` in `.github/scripts/integrate-updater.py` when preparing a new app version.
