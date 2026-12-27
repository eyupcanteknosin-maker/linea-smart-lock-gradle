import SwiftUI

struct WatchContentView: View {
    @StateObject private var bridge = WatchPhoneBridge.shared
    @State private var confirmLock = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 10) {
                    HStack(spacing: 5) {
                        Circle().fill(bridge.connected ? .green : .orange).frame(width: 6, height: 6)
                        Text(bridge.connected ? "ARAÇ BAĞLI" : "ARAÇ BAĞLI DEĞİL").font(.system(size: 10, weight: .bold))
                    }
                    Text("LINEA").font(.system(size: 23, weight: .black, design: .rounded)).tracking(2)
                    Text("SMART ACCESS PRO").font(.system(size: 8, weight: .bold)).tracking(2).foregroundStyle(.secondary)
                    Button { confirmLock = true } label: {
                        VStack(spacing: 5) {
                            Image(systemName: "lock.rotation").font(.title2)
                            Text("MERKEZİ KİLİT").font(.system(size: 10, weight: .bold))
                            Text(bridge.lock).font(.system(size: 9)).foregroundStyle(.secondary)
                        }.frame(maxWidth: .infinity).padding(.vertical, 12)
                    }.tint(.red).buttonStyle(.borderedProminent).disabled(!bridge.connected)
                    Button { bridge.send("trunk_open") } label: {
                        Label("BAGAJ AÇ", systemImage: "car.rear.waves.up").frame(maxWidth: .infinity)
                    }.buttonStyle(.bordered).disabled(!bridge.connected)
                    Button { bridge.send("hazard_toggle") } label: {
                        Label(bridge.hazard == "KAPALI" ? "DÖRTLÜ AÇ" : "DÖRTLÜ KAPAT", systemImage: "light.beacon.max.fill").frame(maxWidth: .infinity)
                    }.tint(.orange).buttonStyle(.bordered).disabled(!bridge.connected)
                    Button { bridge.send("flash:3") } label: {
                        Label("3 KEZ FLAŞÖR", systemImage: "flashlight.on.fill").frame(maxWidth: .infinity)
                    }.buttonStyle(.bordered).disabled(!bridge.connected)
                    Divider()
                    Text("OTOMASYON").font(.system(size: 10, weight: .black)).tracking(1).frame(maxWidth: .infinity, alignment: .leading)
                    Button { bridge.send(bridge.auto ? "auto_off" : "auto_on") } label: {
                        Label(bridge.auto ? "OTOMASYONU KAPAT" : "OTOMASYONU AÇ", systemImage: "sensor.fill").frame(maxWidth: .infinity)
                    }.tint(bridge.auto ? .orange : .green).buttonStyle(.borderedProminent).disabled(!bridge.connected)
                    HStack(spacing: 4) {
                        modeButton("AÇ + KİLİT", 0)
                        modeButton("YALNIZ AÇ", 1)
                        modeButton("YALNIZ KİLİT", 2)
                    }
                    Button { bridge.send("wifi_on") } label: { Label("Wi-Fi AP AÇ", systemImage: "wifi").frame(maxWidth: .infinity) }.buttonStyle(.bordered).disabled(!bridge.connected)
                    Button { bridge.send("wifi_off") } label: { Label("Wi-Fi AP KAPAT", systemImage: "wifi.slash").frame(maxWidth: .infinity) }.buttonStyle(.bordered).disabled(!bridge.connected)
                    Divider()
                    stat("SİNYAL", bridge.connected ? "\(bridge.rssi) dBm" : "—")
                    stat("FIRMWARE", bridge.firmware)
                    stat("ÇALIŞMA", bridge.uptime)
                    stat("Wi-Fi", bridge.wifi ? "AÇIK" : "KAPALI")
                    stat("OTOMASYON", bridge.auto ? "AÇIK" : "KAPALI")
                    Text(bridge.event).font(.system(size: 9)).foregroundStyle(.secondary).multilineTextAlignment(.center).lineLimit(3)
                    Text("Kilit durumu araçtan okunmaz; tahmindir.").font(.system(size: 8)).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }.padding(.horizontal, 5)
            }
            .navigationTitle("LINEA")
            .confirmationDialog("Merkezi kilit tetiklensin mi?", isPresented: $confirmLock) {
                Button("KİLİDİ TETİKLE", role: .destructive) { bridge.send("toggle") }
                Button("VAZGEÇ", role: .cancel) {}
            }
        }
        .preferredColorScheme(.dark)
    }

    private func modeButton(_ title: String, _ mode: Int) -> some View {
        Button(title) { bridge.send("auto_mode:\(mode)") }
            .font(.system(size: 8, weight: .bold))
            .buttonStyle(.bordered)
            .disabled(!bridge.connected)
    }

    private func stat(_ name: String, _ value: String) -> some View {
        HStack { Text(name).font(.system(size: 9, weight: .bold)).foregroundStyle(.secondary); Spacer(); Text(value).font(.system(size: 10, weight: .semibold, design: .rounded)).lineLimit(1) }
    }
}
