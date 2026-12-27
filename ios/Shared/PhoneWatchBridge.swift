import Foundation
import Combine
import WatchConnectivity

final class PhoneWatchBridge: NSObject, ObservableObject, WCSessionDelegate {
    static let shared = PhoneWatchBridge()
    var onCommand: ((String) -> Void)?

    private override init() {
        super.init()
        guard WCSession.isSupported() else { return }
        WCSession.default.delegate = self
        WCSession.default.activate()
    }

    func publish(connected: Bool, rssi: Int, lock: String, hazard: String, firmware: String, event: String, uptime: String, wifi: Bool, auto: Bool) {
        guard WCSession.isSupported(), WCSession.default.activationState == .activated else { return }
        let context: [String: Any] = [
            "connected": connected, "rssi": rssi, "lock": lock, "hazard": hazard,
            "firmware": firmware, "event": event, "uptime": uptime, "wifi": wifi, "auto": auto,
            "updatedAt": Date().timeIntervalSince1970
        ]
        try? WCSession.default.updateApplicationContext(context)
    }

    func session(_ session: WCSession, didReceiveMessage message: [String: Any]) {
        receiveCommand(message)
    }

    func session(_ session: WCSession, didReceiveUserInfo userInfo: [String: Any] = [:]) {
        receiveCommand(userInfo)
    }

    private func receiveCommand(_ payload: [String: Any]) {
        guard let command = payload["command"] as? String,
              let created = payload["createdAt"] as? TimeInterval,
              Date().timeIntervalSince1970 - created < 30 else { return }
        DispatchQueue.main.async { self.onCommand?(command) }
    }

    func session(_ session: WCSession, didReceiveApplicationContext applicationContext: [String: Any]) {}
    func session(_ session: WCSession, activationDidCompleteWith activationState: WCSessionActivationState, error: Error?) {}
    func sessionDidBecomeInactive(_ session: WCSession) {}
    func sessionDidDeactivate(_ session: WCSession) { session.activate() }
}
