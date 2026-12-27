import Foundation
import Combine
import WatchConnectivity

final class WatchPhoneBridge: NSObject, ObservableObject, WCSessionDelegate {
    static let shared = WatchPhoneBridge()
    @Published private(set) var connected = false
    @Published private(set) var rssi = 0
    @Published private(set) var lock = "BİLİNMİYOR"
    @Published private(set) var hazard = "KAPALI"
    @Published private(set) var firmware = "—"
    @Published private(set) var event = "iPhone bekleniyor"
    @Published private(set) var uptime = "—"
    @Published private(set) var wifi = false
    @Published private(set) var auto = false
    @Published private(set) var phoneReachable = false

    private override init() {
        super.init()
        guard WCSession.isSupported() else { return }
        WCSession.default.delegate = self
        WCSession.default.activate()
    }

    func send(_ command: String) {
        guard WCSession.isSupported(), WCSession.default.activationState == .activated else { return }
        let payload: [String: Any] = ["command": command, "createdAt": Date().timeIntervalSince1970]
        if WCSession.default.isReachable {
            WCSession.default.sendMessage(payload, replyHandler: nil) { _ in
                WCSession.default.transferUserInfo(payload)
            }
        } else {
            // Queued commands expire on the phone after 30 seconds to prevent stale unlocks.
            WCSession.default.transferUserInfo(payload)
        }
    }

    func session(_ session: WCSession, didReceiveApplicationContext applicationContext: [String: Any]) {
        DispatchQueue.main.async { self.apply(applicationContext) }
    }

    private func apply(_ data: [String: Any]) {
        connected = data["connected"] as? Bool ?? false
        rssi = data["rssi"] as? Int ?? 0
        lock = data["lock"] as? String ?? "BİLİNMİYOR"
        hazard = data["hazard"] as? String ?? "KAPALI"
        firmware = data["firmware"] as? String ?? "—"
        event = data["event"] as? String ?? "—"
        uptime = data["uptime"] as? String ?? "—"
        wifi = data["wifi"] as? Bool ?? false
        auto = data["auto"] as? Bool ?? false
    }

    func sessionReachabilityDidChange(_ session: WCSession) {
        DispatchQueue.main.async { self.phoneReachable = session.isReachable }
    }
    func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: Error?) {
        DispatchQueue.main.async { self.phoneReachable = session.isReachable }
    }
}
