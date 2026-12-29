import SwiftUI

struct ContentView: View {
    @EnvironmentObject private var vehicle: LineaBLEManager
    @State private var selected = 0
    @State private var showRestartConfirm = false
    @State private var gpio13Draft = "GPIO 13"
    @State private var gpio12Draft = "GPIO 12"

    var body: some View {
        ZStack {
            // Arka plan, çentik ve home-indicator alanları dahil tüm ekranı kaplar.
            LinearGradient(colors: [Color(red: 0.035, green: 0.045, blue: 0.065), Color(red: 0.12, green: 0.025, blue: 0.04)], startPoint: .topLeading, endPoint: .bottomTrailing)
                .ignoresSafeArea()

            Group {
                switch selected {
                case 1: radar
                case 2: system
                case 3: history
                case 4: settings
                default: garage
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            HStack(spacing: 0) {
                nav("car.side", "GARAJ", 0)
                nav("dot.radiowaves.left.and.right", "RADAR", 1)
                nav("cpu", "SİSTEM", 2)
                nav("clock.arrow.circlepath", "GEÇMİŞ", 3)
                nav("slider.horizontal.3", "AYAR", 4)
            }
            .frame(maxWidth: .infinity)
            .padding(.horizontal, 10)
            .padding(.vertical, 9)
            .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 20))
            .padding(.horizontal, 8)
            .padding(.bottom, 4)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .preferredColorScheme(.dark)
        .confirmationDialog("ESP32 yeniden başlatılsın mı?", isPresented: $showRestartConfirm) {
            Button("YENİDEN BAŞLAT", role: .destructive) { vehicle.send("restart") }
            Button("Vazgeç", role: .cancel) {}
        }
    }

    private var garage: some View {
        ScrollView {
            VStack(spacing: 16) {
                header
                VStack(alignment: .leading, spacing: 8) {
                    HStack { Text("FIAT LINEA").font(.system(size: 27, weight: .black, design: .rounded)); Spacer(); Text("1.4 T-JET").font(.caption.bold()).foregroundStyle(Color.red) }
                    Text("SMART ACCESS PRO").font(.caption2.weight(.semibold)).tracking(3).foregroundStyle(.secondary)
                    ZStack(alignment: .bottomLeading) {
                        Image("LineaHero").resizable().scaledToFill().frame(height: 160).frame(maxWidth: .infinity).clipped()
                        LinearGradient(colors: [.clear, .black.opacity(0.85)], startPoint: .center, endPoint: .bottom)
                        VStack(alignment: .leading, spacing: 3) {
                            Text("FIAT LINEA").font(.system(size: 20, weight: .black, design: .rounded))
                            Text("1.4 T-JET • EMOTION").font(.system(size: 9, weight: .bold)).tracking(2).foregroundStyle(.white.opacity(0.8))
                        }.padding(14)
                    }.frame(height: 160).clipShape(RoundedRectangle(cornerRadius: 18))
                    HStack {
                        Label(vehicle.isConnected ? "ESP32 BAĞLI" : vehicle.connectionText.uppercased(), systemImage: vehicle.isConnected ? "checkmark.circle.fill" : "antenna.radiowaves.left.and.right")
                            .font(.caption.bold()).foregroundStyle(vehicle.isConnected ? .green : .orange)
                        Spacer()
                        Text(vehicle.isConnected ? "\(vehicle.rssi) dBm" : "SİNYAL YOK").font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                    }
                    HStack(spacing: 10) {
                        Button { vehicle.isConnected ? vehicle.disconnect() : vehicle.connect() } label: {
                            Label(vehicle.isConnected ? "BAĞLANTIYI KES" : "BAĞLAN", systemImage: vehicle.isConnected ? "bolt.slash" : "bolt.horizontal.circle").frame(maxWidth: .infinity).padding(.vertical, 12)
                        }.buttonStyle(.borderedProminent).tint(vehicle.isConnected ? .gray : .red)
                        Button { vehicle.send("status") } label: { Image(systemName: "arrow.clockwise").padding(13) }.buttonStyle(.bordered).disabled(!vehicle.isConnected)
                    }
                }.cardStyle()
                HStack(spacing: 12) {
                    Button { vehicle.send("toggle") } label: {
                        VStack(spacing: 9) { Image(systemName: "lock.rotation").font(.system(size: 30)); Text("MERKEZİ KİLİT").font(.caption.bold()); Text(vehicle.lockEstimate).font(.caption2).foregroundStyle(.secondary) }
                            .frame(maxWidth: .infinity).padding(.vertical, 22)
                    }.buttonStyle(.borderedProminent).tint(.red).disabled(!vehicle.isConnected)
                    Button { vehicle.send("trunk_open") } label: {
                        VStack(spacing: 9) { Image(systemName: "car.rear.waves.up").font(.system(size: 30)); Text("BAGAJ AÇ").font(.caption.bold()); Text("KISA DARBE").font(.caption2).foregroundStyle(.secondary) }
                            .frame(maxWidth: .infinity).padding(.vertical, 22)
                    }.buttonStyle(.bordered).disabled(!vehicle.isConnected)
                }
                HStack(spacing: 12) {
                    Button { vehicle.send("hazard_toggle") } label: {
                        Label(vehicle.hazard == "KAPALI" ? "DÖRTLÜLERİ AÇ" : "DÖRTLÜLERİ KAPAT", systemImage: "light.beacon.max.fill").frame(maxWidth: .infinity).padding(.vertical, 13)
                    }.buttonStyle(.bordered).tint(.orange).disabled(!vehicle.isConnected)
                    Button { vehicle.send("flash:3") } label: { Label("3 FLAŞ", systemImage: "flashlight.on.fill").padding(.vertical, 13) }.buttonStyle(.bordered).disabled(!vehicle.isConnected)
                }
                HStack { metric("YAZILIM", vehicle.firmware); metric("KİLİT TAHMİNİ", vehicle.lockEstimate); metric("DÖRTLÜ", vehicle.hazard) }
                Text("Kilit ve dörtlü bilgisi araçtan okunmaz; ESP32'nin son komutuna dayalı tahmindir.").font(.caption2).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
            }.frame(maxWidth: .infinity).padding(.horizontal, 16).padding(.top, 12).padding(.bottom, 20)
        }
    }

    private var radar: some View {
        ScrollView {
            VStack(spacing: 18) {
                header
                VStack(spacing: 12) {
                    Text("YAKINLIK RADARI").font(.headline.bold()).tracking(2)
                    ZStack {
                        Circle().stroke(.red.opacity(0.22), lineWidth: 1).frame(width: 260, height: 260)
                        Circle().stroke(.red.opacity(0.25), lineWidth: 1).frame(width: 190, height: 190)
                        Circle().stroke(.red.opacity(0.3), lineWidth: 1).frame(width: 120, height: 120)
                        ForEach(0..<4) { i in Rectangle().fill(.red.opacity(0.22)).frame(width: 1, height: 260).rotationEffect(.degrees(Double(i) * 45)) }
                        Circle().fill(.red.opacity(0.08)).frame(width: 250, height: 250)
                        Image(systemName: "car.side.fill").font(.system(size: 34)).foregroundStyle(.red)
                        VStack { Spacer(); Image(systemName: "iphone").font(.title2).foregroundStyle(.white).offset(y: -5) }.frame(height: 250).rotationEffect(.degrees(vehicle.rssi == 0 ? 0 : Double(max(-90, min(-35, vehicle.rssi)) + 90) * 2))
                    }.frame(height: 270)
                    Text(vehicle.isConnected ? "SİNYAL \(vehicle.rssi) dBm" : "BAĞLANTI BEKLENİYOR").font(.system(.title3, design: .monospaced).bold()).foregroundStyle(vehicle.isConnected ? .green : .orange)
                    Text(vehicle.signalLabel).font(.caption).foregroundStyle(.secondary)
                }.cardStyle()
                HStack { metric("YAKIN EŞİĞİ", "\(vehicle.near) dBm"); metric("UZAK EŞİĞİ", "\(vehicle.far) dBm") }
                HStack {
                    Button("YAKIN EŞİĞİNE AL") { vehicle.send("set_near:\(vehicle.rssi)") }.buttonStyle(.bordered).disabled(!vehicle.isConnected || vehicle.rssi == 0)
                    Button("UZAK EŞİĞİNE AL") { vehicle.send("set_far:\(vehicle.rssi)") }.buttonStyle(.bordered).disabled(!vehicle.isConnected || vehicle.rssi == 0)
                }
                Button { vehicle.send(vehicle.auto ? "auto_off" : "auto_on") } label: {
                    Label(vehicle.auto ? "OTOMASYONU KAPAT" : "YAKINLIK OTOMASYONUNU AÇ", systemImage: "sensor.fill").frame(maxWidth: .infinity).padding()
                }.buttonStyle(.borderedProminent).tint(vehicle.auto ? .orange : .red).disabled(!vehicle.isConnected)
            }.frame(maxWidth: .infinity).padding(.horizontal, 16).padding(.top, 12).padding(.bottom, 20)
        }
    }

    private var system: some View {
        ScrollView {
            VStack(spacing: 14) {
                header
                VStack(alignment: .leading, spacing: 12) {
                    Text("ESP32 TEŞHİS").font(.headline.bold())
                    HStack { metric("BAĞLANTI", vehicle.isConnected ? "AKTİF" : "KESİK"); metric("FIRMWARE", vehicle.firmware) }
                    HStack { metric("ÇALIŞMA", vehicle.uptime); metric("BOŞ RAM", vehicle.heap) }
                    HStack { metric("Wi-Fi AP", vehicle.wifi ? "AÇIK" : "KAPALI"); metric("OTOMASYON", vehicle.auto ? "AÇIK" : "KAPALI") }
                    HStack(spacing: 10) {
                        Button("Wi-Fi AÇ") { vehicle.send("wifi_on") }.buttonStyle(.bordered)
                        Button("SÜREKLİ AÇIK") { vehicle.send("wifi_surekli") }.buttonStyle(.bordered)
                        Button("Wi-Fi KAPAT") { vehicle.send("wifi_off") }.buttonStyle(.bordered)
                    }
                    Button { showRestartConfirm = true } label: { Label("ESP32 YENİDEN BAŞLAT", systemImage: "restart").frame(maxWidth: .infinity).padding(10) }.buttonStyle(.bordered).tint(.red)
                }.cardStyle()
                VStack(alignment: .leading, spacing: 12) {
                    Text("EK GPIO KONTROLLERİ").font(.headline.bold())
                    HStack(spacing: 10) {
                        auxGPIOButton(vehicle.gpio13Name, pin: "GPIO 13", command: "gpio13_pulse")
                        auxGPIOButton(vehicle.gpio12Name, pin: "GPIO 12", command: "gpio12_pulse")
                    }
                    HStack(spacing: 8) {
                        TextField("GPIO 13 adı", text: $gpio13Draft)
                            .textFieldStyle(.roundedBorder)
                            .textInputAutocapitalization(.words)
                        Button("KAYDET") { saveAuxGPIOName(13, gpio13Draft) }
                            .buttonStyle(.bordered)
                            .disabled(!vehicle.isConnected)
                    }
                    HStack(spacing: 8) {
                        TextField("GPIO 12 adı", text: $gpio12Draft)
                            .textFieldStyle(.roundedBorder)
                            .textInputAutocapitalization(.words)
                        Button("KAYDET") { saveAuxGPIOName(12, gpio12Draft) }
                            .buttonStyle(.bordered)
                            .disabled(!vehicle.isConnected)
                    }
                    Text("Adlar ESP32 belleğine kaydedilir ve Android/iPhone arasında ortak kullanılır. Her basış 350 ms kısa darbedir.")
                        .font(.caption2).foregroundStyle(.secondary)
                }
                .cardStyle()
                .onAppear {
                    gpio13Draft = vehicle.gpio13Name
                    gpio12Draft = vehicle.gpio12Name
                }
                .onChange(of: vehicle.gpio13Name) { value in gpio13Draft = value }
                .onChange(of: vehicle.gpio12Name) { value in gpio12Draft = value }
                VStack(alignment: .leading, spacing: 10) {
                    Text("SON ESP32 OLAYI").font(.headline.bold())
                    Text(vehicle.lastEvent.isEmpty ? "Henüz olay alınmadı" : vehicle.lastEvent).font(.subheadline)
                    Text("Olay no: \(vehicle.eventID)").font(.caption.monospaced()).foregroundStyle(.secondary)
                }.cardStyle()
            }.frame(maxWidth: .infinity).padding(.horizontal, 16).padding(.top, 12).padding(.bottom, 20)
        }
    }

    private func auxGPIOButton(_ title: String, pin: String, command: String) -> some View {
        Button { vehicle.send(command) } label: {
            VStack(spacing: 6) {
                Image(systemName: "bolt.fill").font(.title3)
                Text(title).font(.caption.bold()).lineLimit(2).minimumScaleFactor(0.75)
                Text(pin).font(.caption2).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, minHeight: 76)
            .padding(.vertical, 8)
        }
        .buttonStyle(.bordered)
        .disabled(!vehicle.isConnected)
    }

    private func saveAuxGPIOName(_ pin: Int, _ raw: String) {
        let name = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, !name.contains(";"), name.utf8.count <= 20 else { return }
        vehicle.send("gpio\(pin)_name:\(name)")
    }

    private var history: some View {
        ScrollView {
            VStack(spacing: 14) {
                header
                HStack { metric("MANUEL", "\(vehicle.manualCount)"); metric("OTOMATİK", "\(vehicle.autoCount)"); metric("SON TETİK", vehicle.lastTrigger) }
                VStack(alignment: .leading, spacing: 10) {
                    HStack { Text("İŞLEM GEÇMİŞİ").font(.headline.bold()); Spacer(); Button("TEMİZLE") { vehicle.clearHistory() }.font(.caption.bold()) }
                    if vehicle.history.isEmpty { Text("Henüz kayıt yok.").foregroundStyle(.secondary) }
                    ForEach(vehicle.history, id: \.id) { item in
                        HStack(alignment: .top, spacing: 10) {
                            Circle().fill(item.text.localizedCaseInsensitiveContains("HATA") ? .orange : .red).frame(width: 7, height: 7).padding(.top, 5)
                            VStack(alignment: .leading, spacing: 3) { Text(item.text).font(.subheadline); Text(item.date).font(.caption2).foregroundStyle(.secondary) }
                            Spacer()
                        }
                        Divider().overlay(.white.opacity(0.08))
                    }
                }.cardStyle()
            }.frame(maxWidth: .infinity).padding(.horizontal, 16).padding(.top, 12).padding(.bottom, 20)
        }
    }

    private var settings: some View {
        ScrollView {
            VStack(spacing: 14) {
                header
                VStack(alignment: .leading, spacing: 12) {
                    Text("OTOMASYON AYARLARI").font(.headline.bold())
                    Picker("Mod", selection: Binding(get: { vehicle.autoMode }, set: { vehicle.send("auto_mode:\($0)") })) {
                        Text("Aç + kilitle").tag(0); Text("Yalnız aç").tag(1); Text("Yalnız kilitle").tag(2)
                    }.pickerStyle(.menu)
                    stepper("RSSI doğrulama", value: vehicle.confirm, range: 2...10, command: "set_confirm")
                    stepper("Bekleme süresi", value: vehicle.cooldown, range: 3...120, command: "set_cooldown")
                    Toggle("Otomatik flaş", isOn: Binding(get: { vehicle.autoFlash }, set: { vehicle.send("auto_flash:\($0 ? 1 : 0)") })).tint(.red)
                    Toggle("Bağlantı koparsa kilitle", isOn: Binding(get: { vehicle.awayLock }, set: { vehicle.send("away_lock:\($0 ? 1 : 0)") })).tint(.red)
                    stepper("Kopma gecikmesi (sn)", value: vehicle.awayDelay, range: 2...30, command: "away_delay")
                    stepper("Telefon gelmezse (dk, 0 kapalı)", value: vehicle.lostLock, range: 0...60, command: "lost_lock")
                }.cardStyle()
                VStack(alignment: .leading, spacing: 12) {
                    Text("TETİK VE DÖRTLÜ AYARLARI").font(.headline.bold())
                    stepper("Kilit darbesi (ms)", value: vehicle.pulseMs, range: 200...3000, step: 100, command: "pulse_ms")
                    stepper("Bagaj darbesi (ms)", value: vehicle.trunkMs, range: 200...3000, step: 100, command: "trunk_ms")
                    stepper("Açılış flaşı", value: vehicle.flashOpen, range: 0...5, command: "flash_open")
                    stepper("Kilit flaşı", value: vehicle.flashLock, range: 0...5, command: "flash_lock")
                    stepper("Dörtlü basışı (ms)", value: vehicle.hazPress, range: 100...1500, step: 50, command: "hz_press")
                    stepper("Flaş gecikmesi (ms)", value: vehicle.hazDelay, range: 0...3000, step: 100, command: "hz_delay")
                    stepper("Flaş döngüsü (ms)", value: vehicle.hazCycle, range: 400...1200, step: 20, command: "hz_cycle")
                    Toggle("Tam güç profili", isOn: Binding(get: { vehicle.fullPower }, set: { vehicle.send("power:\($0 ? 1 : 0)") })).tint(.red)
                }.cardStyle()
                VStack(alignment: .leading, spacing: 10) {
                    Text("DURUM VE YEDEK").font(.headline.bold())
                    Button("KİLİT TAHMİNİNİ BİLİNMİYOR YAP") { vehicle.send("lock_set:unknown") }.buttonStyle(.bordered)
                    Button("DÖRTLÜ TAHMİNİNİ KAPALI YAP") { vehicle.send("hazard_set:off") }.buttonStyle(.bordered)
                    Button("DURUMU YENİLE") { vehicle.send("status") }.buttonStyle(.bordered)
                    ShareLink(item: vehicle.exportHistory()) { Label("GEÇMİŞİ DIŞA AKTAR", systemImage: "square.and.arrow.up") }.buttonStyle(.borderedProminent).tint(.red)
                }.cardStyle()
            }.frame(maxWidth: .infinity).padding(.horizontal, 16).padding(.top, 12).padding(.bottom, 20)
        }
    }

    private var header: some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text("LINEA").font(.system(size: 13, weight: .black, design: .rounded)).tracking(3)
                Text("SMART ACCESS PRO").font(.system(size: 9, weight: .semibold)).tracking(2).foregroundStyle(.secondary)
            }
            .fixedSize(horizontal: false, vertical: true)
            .layoutPriority(1)
            Spacer(minLength: 6)
            Circle().fill(vehicle.isConnected ? .green : .orange).frame(width: 8, height: 8).fixedSize()
            Text(vehicle.isConnected ? "ONLINE" : "OFFLINE")
                .font(.caption2.bold())
                .foregroundStyle(vehicle.isConnected ? .green : .orange)
                .fixedSize(horizontal: true, vertical: false)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 0)
        .padding(.vertical, 4)
        .contentShape(Rectangle())
    }
    private func nav(_ icon: String, _ title: String, _ index: Int) -> some View {
        Button { withAnimation(.easeInOut(duration: 0.2)) { selected = index } } label: {
            VStack(spacing: 4) {
                Image(systemName: icon).font(.system(size: 16, weight: .semibold))
                Text(title).font(.system(size: 8, weight: .bold)).lineLimit(1).minimumScaleFactor(0.8)
            }
            .foregroundStyle(selected == index ? .red : .secondary)
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
    private func metric(_ name: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(name)
                .font(.system(size: 9, weight: .bold))
                .tracking(0.6)
                .foregroundStyle(.secondary)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
                .minimumScaleFactor(0.8)
            Text(value)
                .font(.system(size: 14, weight: .bold, design: .rounded))
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
                .minimumScaleFactor(0.7)
        }
        .frame(maxWidth: .infinity, minHeight: 54, alignment: .leading)
        .padding(10)
        .background(.black.opacity(0.22), in: RoundedRectangle(cornerRadius: 12))
    }
    private func stepper(_ title: String, value: Int, range: ClosedRange<Int>, step: Int = 1, command: String) -> some View {
        let controls = HStack(spacing: 14) {
            Button { vehicle.send("\(command):\(max(range.lowerBound, value-step))") } label: { Image(systemName: "minus.circle") }
                .accessibilityLabel("\(title) azalt")
            Text("\(value)")
                .font(.system(.body, design: .monospaced).bold())
                .monospacedDigit()
                .frame(minWidth: 42)
                .contentTransition(.numericText())
            Button { vehicle.send("\(command):\(min(range.upperBound, value+step))") } label: { Image(systemName: "plus.circle") }
                .accessibilityLabel("\(title) artır")
        }
        return ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                Text(title).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 6)
                controls
            }
            VStack(alignment: .leading, spacing: 8) {
                Text(title).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                controls
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

private extension View {
    func cardStyle() -> some View {
        self.padding(15).frame(maxWidth: .infinity, alignment: .leading)
            .background(LinearGradient(colors: [Color.white.opacity(0.085), Color.white.opacity(0.035)], startPoint: .topLeading, endPoint: .bottomTrailing), in: RoundedRectangle(cornerRadius: 20))
            .overlay(RoundedRectangle(cornerRadius: 20).stroke(.white.opacity(0.09), lineWidth: 1))
    }
}
