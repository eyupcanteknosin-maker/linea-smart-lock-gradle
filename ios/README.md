# Linea Smart Access Pro — iPhone + Apple Watch

Apple-platform implementation on the isolated `ios-full-parity` branch. Android app and ESP32 firmware are not changed by this branch.

## Implemented in this branch

- Dark red / black Linea T-Jet dashboard using the same vehicle hero artwork as Android.
- iPhone sections: Garage, proximity Radar, ESP32 System diagnostics, Activity history, and Settings.
- CoreBluetooth scan/connect to the existing ESP32 service and characteristic:
  - Service: `4fafc201-1fb5-459e-8fcc-c5c9c331914b`
  - Characteristic: `beb5483e-36e1-4688-b7f5-ea07361b26a8`
- Live RSSI polling, reconnect attempts, firmware/status parsing, ESP32 event IDs, and local activity counters/history.
- Existing firmware commands for central-lock toggle, trunk pulse, hazard toggle/flash, proximity automation, RSSI thresholds, automation mode, pulse timings, Wi-Fi AP, power profile, state estimate reset, and ESP32 restart.
- Apple Watch companion with lock, trunk, hazard, flash, automation mode, Wi-Fi, and live status controls.
- Watch commands are relayed through the paired iPhone. Queued commands expire after 30 seconds to reduce the risk of an old unlock/lock action being replayed later.

## Hardware and behavior constraints

- The ESP32 firmware exposes one central-lock `toggle` command. It does not provide independent lock and unlock commands.
- The car does not report physical door-lock state. The app displays the ESP32's estimate only; using the car key/remote independently can make that estimate inaccurate.
- Hazard status is also an ESP32-side estimate, not vehicle feedback.
- Apple Watch uses the paired iPhone as its BLE gateway; the Watch does not connect directly to the ESP32.
- OBD2, Android's app updater, firmware OTA file upload, demo mode, and Android-specific backup/restore are not yet ported. These remain parity work; OBD2 additionally depends on the adapter's iOS compatibility.
- GitHub Actions validates simulator/device compilation. Real iPhone and Apple Watch hardware behavior still requires a signed install and physical testing.

## Build

Requires macOS, Xcode, and XcodeGen:

```sh
brew install xcodegen
cd ios
xcodegen generate
xcodebuild -project LineaSmartLock.xcodeproj -scheme LineaSmartLock -destination 'generic/platform=iOS Simulator' -configuration Debug CODE_SIGNING_ALLOWED=NO build
xcodebuild -project LineaSmartLock.xcodeproj -scheme LineaWatchApp -destination 'generic/platform=watchOS Simulator' -configuration Debug CODE_SIGNING_ALLOWED=NO build
```

GitHub Actions runs both simulator builds and an unsigned iPhone device build for this branch.

## Installing on devices

An unsigned IPA is not installable by itself on a physical iPhone. Device installation requires Apple Development signing and a matching provisioning profile. TestFlight distribution requires Apple Developer Program membership and App Store Connect setup.

Never put Apple ID passwords, private keys, or certificate files in the repository. Signing material must be stored only in GitHub Actions Secrets.
