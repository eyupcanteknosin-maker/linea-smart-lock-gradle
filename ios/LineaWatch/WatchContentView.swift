import SwiftUI

struct WatchContentView: View {
    @StateObject private var bridge = WatchPhoneBridge.shared
    @State private var showToggleConfirm = false

    var body: some View {
        ScrollView {
            VStack(spacing: 10) {
                HStack {
                    Circle().fill(bridge.connected ? .green : .orange).frame(width: 7, height: 7)
                    Text(bridge.connected ? "Bağlı" : "iPhone / ESP32 bekleniyor")
                        .font(.caption2)
                }
                Text("LINEA").font(.headline.bold())
                Button { showToggleConfirm = true } label: {
                    Label("Kilit tetikle", systemImage: "lock.rotation")
                        .frame(maxWidth: .infinity)
                }
                .tint(.red)
                .disabled(!bridge.connected)
                .confirmationDialog("Merkezi kilit tek tuşla tetiklenecek. Devam?", isPresented: $showToggleConfirm) {
                    Button("Tetikle", role: .destructive) { bridge.send("toggle") }
                    Button("Vazgeç", role: .cancel) {}
                }
                Button { bridge.send("trunk_open") } label: {
                    Label("Bagaj", systemImage: "car.rear")
                }
                .disabled(!bridge.connected)
                Button { bridge.send(bridge.hazard == "KAPALI" ? "hazard_on" : "hazard_off") } label: {
                    Label("Dörtlü", systemImage: "light.beacon.max")
                }
                .disabled(!bridge.connected)
                Divider()
                metric("Kilit tahmini", bridge.lock)
                metric("Dörtlü tahmini", bridge.hazard)
                Text(bridge.event).font(.caption2).foregroundStyle(.secondary).lineLimit(3)
            }
            .padding(.horizontal, 6)
        }
    }

    private func metric(_ name: String, _ value: String) -> some View {
        VStack(spacing: 2) {
            Text(name).font(.caption2).foregroundStyle(.secondary)
            Text(value).font(.caption.bold())
        }
    }
}
