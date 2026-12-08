# linea-smart-lock-gradle

## Android CI

The Android CI workflow builds the app from `LineaSmartLock_v13_1.zip` and uploads a signed debug APK. Configure these repository secrets:

- `ANDROID_KEYSTORE_BASE64`: Base64-encoded keystore file
- `ANDROID_KEYSTORE_PASSWORD`: Keystore password
- `ANDROID_KEY_ALIAS`: Signing key alias
- `ANDROID_KEY_PASSWORD`: Signing key password
