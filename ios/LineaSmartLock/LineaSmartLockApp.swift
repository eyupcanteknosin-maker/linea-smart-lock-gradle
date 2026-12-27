import SwiftUI

@main
struct LineaSmartLockApp: App {
    @StateObject private var vehicle = LineaBLEManager()
    @StateObject private var watchBridge = PhoneWatchBridge.shared

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(vehicle)
                .onAppear {
                    watchBridge.onCommand = { command in
                        vehicle.send(command)
                    }
                }
        }
    }
}
