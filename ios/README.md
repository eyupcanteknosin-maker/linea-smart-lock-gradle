# iOS and watchOS companion

This is a separate Apple-platform client. The Android application and ESP32 firmware remain unchanged.

## Current implementation

- iPhone uses CoreBluetooth to scan for the ESP32's advertised service and connect to `Linea_`.
- The service and characteristic UUIDs match the existing ESP32 firmware.
- Commands are UTF-8 writes with response, and status arrives through characteristic notifications.
- Apple Watch sends commands to the paired iPhone through WatchConnectivity. The iPhone forwards them to ESP32 over BLE.
- OBD2 is deliberately excluded from this first milestone.

## Important behavior

The ESP32 firmware exposes a **single toggle** command for the central lock. It does not expose independent lock and unlock commands and the vehicle does not report its actual lock state. The app therefore labels this as a toggle and treats the displayed lock state as an estimate only. Confirm before triggering the lock.

Watch commands require the paired iPhone app to be reachable. Watch status is a snapshot relayed by iPhone, not a direct ESP32 connection.

## Build

Requires macOS with Xcode and XcodeGen:

```sh
brew install xcodegen
cd ios
xcodegen generate
xcodebuild -project LineaSmartLock.xcodeproj -scheme LineaSmartLock -sdk iphonesimulator -configuration Debug CODE_SIGNING_ALLOWED=NO build
```

Set your Apple Development Team in Xcode before installing on a physical iPhone or Apple Watch. The bundle identifiers may be changed if they conflict with an existing app ID.
