# Linea Smart Lock — iOS and watchOS companion

This Apple-platform client lives on the separate `ios-watch-companion` branch. The Android app, its updater, and the ESP32 firmware are not modified by this work.

## Implemented scope

- iPhone scans for the ESP32 BLE service and connects to the advertised `Linea_` device.
- BLE service UUID: `4fafc201-1fb5-459e-8fcc-c5c9c331914b`.
- BLE characteristic UUID: `beb5483e-36e1-4688-b7f5-ea07361b26a8`.
- iPhone sends the firmware's existing commands: `toggle`, `trunk_open`, `hazard_on`, `hazard_off`, and `status`.
- The existing firmware status packet is parsed for `FW`, `LOCK_ESTIMATE`, `HZM`, and `EVENT`.
- Apple Watch sends commands to the paired iPhone over WatchConnectivity; iPhone relays them to ESP32 over BLE.
- OBD2 is intentionally excluded because the existing OBD2 path is not currently working.

## Important limitations

- The firmware exposes a single central-lock `toggle` command, not separate lock and unlock commands.
- Actual door-lock state is not read from the vehicle. `LOCK_ESTIMATE` is only the ESP32's estimate and can be unknown or differ from the physical state.
- Hazard state is likewise based on the ESP32's reported state, not a direct vehicle feedback signal.
- Watch control depends on the paired iPhone app and its BLE connection to ESP32. The Watch does not connect directly to the ESP32.
- This repository state has not yet been verified on a physical iPhone or Apple Watch. GitHub Actions is being used for simulator build validation.

## Build validation

Requires macOS, Xcode, and XcodeGen:

```sh
brew install xcodegen
cd ios
xcodegen generate
xcodebuild -project LineaSmartLock.xcodeproj -scheme LineaSmartLock -destination 'generic/platform=iOS Simulator' -configuration Debug CODE_SIGNING_ALLOWED=NO build
```

GitHub Actions also builds the iPhone and watchOS simulator targets on the `ios-watch-companion` branch.

## Installing on real devices

A simulator build is not installable on an iPhone or Apple Watch. A device build must be signed with an Apple Development certificate and matching provisioning profiles. A free Apple ID can be used for personal development signing through Xcode, with Apple's short-lived provisioning limitations. TestFlight distribution requires Apple Developer Program membership and App Store Connect signing setup.

Do not place Apple ID passwords, private keys, or certificate files in the repository. Any future signing workflow must use GitHub Actions Secrets.
