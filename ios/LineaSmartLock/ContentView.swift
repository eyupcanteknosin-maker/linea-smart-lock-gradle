import SwiftUI

struct ContentView: View {
    @EnvironmentObject private var vehicle: LineaBLEManager
    @State private var showToggleConfirm = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            Circle().fill(vehicle.isConnected ? .green : .orange).frame(width: 9, height: 9)
                            Text(vehicle.connectionText).font(.subheadline)
                            Spacer()
                            Button(vehicle.isConnected ? "Kes" : "Bağlan") {
                                vehicle.isConnected ? vehicle.disconnect() : vehicle.connect()
                            }
                            .buttonStyle(.borderedProminent)
                        }
                        Text("FIAT LINEA").font(.system(size: 28, weight: .bold, design: .rounded))
                        Text("Smart Lock").foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding().background(.thinMaterial, in: RoundedRectangle(cornerRadius: 20))

                    VStack(spacing: 12) {
                        Button {
                            showToggleConfirm = true
                        } label: {
                            Label("MERKEZİ KİLİDİ TETİKLE", systemImage: "lock.rotation")
                                .frame(maxWidth: .infinity).padding(.vertical, 12)
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(.red)
                        .disabled(!vehicle.isConnected)
                        .confirmationDialog("Merkezi kilit tek tuşla tetiklenecek. Araç kilit durumunu bildirmiyor. Devam?", isPresented: $showToggleConfirm) {
                            Button("Kilit komutunu gönder", role: .destructive) { vehicle.send("toggle") }
                            Button("Vazgeç", role: .cancel) {}
                        }

                        Button {
                            vehicle.send("trunk_open")
                        } label: {
                            Label("BAGAJI AÇ", systemImage: "car.rear.waves.up")
                                .frame(maxWidth: .infinity).padding(.vertical, 10)
                        }
                        .buttonStyle(.bordered)
                        .disabled(!vehicle.isConnected)

                        Button {
                            vehicle.send(vehicle.hazard == "KAPALI" ? "hazard_on" : "hazard_off")
                        } label: {
                            Label("DÖRTLÜLERİ AÇ / KAPAT", systemImage: "light.beacon.max")
                                .frame(maxWidth: .infinity).padding(.vertical, 10)
                        }
                        .buttonStyle(.bordered)
                        .disabled(!vehicle.isConnected)
                    }

                    VStack(alignment: .leading, spacing: 10) {
                        Text("ARAÇ DURUMU").font(.headline)
                        statusRow("Kilit tahmini", vehicle.lockEstimate)
                        statusRow("Dörtlü tahmini", vehicle.hazard)
                        statusRow("ESP32 yazılımı", vehicle.firmware)
                        statusRow("Son olay", vehicle.lastEvent)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding().background(.thinMaterial, in: RoundedRectangle(cornerRadius: 20))

                    Text("Kilit ve dörtlü durumu araçtan okunmaz; ESP32'nin son komutuna dayalı tahmindir. Anahtar veya araç kumandası kullanılırsa farklılaşabilir.")
                        .font(.footnote).foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding()
            }
            .navigationTitle("Linea Smart Lock")
        }
    }

    private func statusRow(_ title: String, _ value: String) -> some View {
        HStack(alignment: .top) {
            Text(title).foregroundStyle(.secondary)
            Spacer(minLength: 12)
            Text(value).multilineTextAlignment(.trailing).fontWeight(.medium)
        }
        .font(.subheadline)
    }
}
