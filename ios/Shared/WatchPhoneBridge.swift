import Foundation
import Combine
import WatchConnectivity

final class WatchPhoneBridge: NSObject, ObservableObject, WCSessionDelegate {
    static let shared = WatchPhoneBridge()
    @Published private(set) var connected = false
    @Published private(set) var lock = "BİLİNMİYOR"
    @Published private(set) var hazard = "—"
    @Published private(set) var event = "iPhone bekleniyor"

    private override init() {
        super.init()
        guard WCSession.isSupported() else { return }
        WCSession.default.delegate = self
        WCSession.default.activate()
    }

    func send(_ command: String) {
        guard WCSession.default.activationState == .activated else { return }
        // transferUserInfo queues the command if the iPhone app is temporarily unreachable.
        WCSession.default.transferUserInfo(["command": command])
    }

    func session(_ session: WCSession, didReceiveApplicationContext applicationContext: [String: Any]) {
        DispatchQueue.main.async {
            self.connected = applicationContext["connected"] as? Bool ?? false
            self.lock = applicationContext["lock"] as? String ?? "BİLİNMİYOR"
            self.hazard = applicationContext["hazard"] as? String ?? "—"
            self.event = applicationContext["event"] as? String ?? "—"
        }
    }

    func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: Error?) {}
}
