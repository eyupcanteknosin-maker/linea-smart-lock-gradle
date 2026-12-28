import SwiftUI

@main
struct LineaSmartLockApp: App {
    @StateObject private var vehicle = LineaBLEManager()

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(vehicle)
        }
    }
}
