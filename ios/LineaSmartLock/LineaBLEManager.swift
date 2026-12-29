import Foundation
import Combine
import CoreBluetooth

struct LineaHistoryItem: Identifiable {
    let id = UUID()
    let date: String
    let text: String
}

@MainActor
final class LineaBLEManager: NSObject, ObservableObject {
    static let serviceID = CBUUID(string: "4fafc201-1fb5-459e-8fcc-c5c9c331914b")
    static let characteristicID = CBUUID(string: "beb5483e-36e1-4688-b7f5-ea07361b26a8")

    @Published private(set) var connectionText = "Bluetooth hazırlanıyor"
    @Published private(set) var isConnected = false
    @Published private(set) var rssi = 0
    @Published private(set) var firmware = "—"
    @Published private(set) var lockEstimate = "BİLİNMİYOR"
    @Published private(set) var hazard = "KAPALI"
    @Published private(set) var lastEvent = "Henüz ESP32 verisi alınmadı"
    @Published private(set) var eventID = "—"
    @Published private(set) var uptime = "—"
    @Published private(set) var heap = "—"
    @Published private(set) var wifi = false
    @Published private(set) var auto = false
    @Published private(set) var near = -65
    @Published private(set) var far = -82
    @Published private(set) var autoMode = 0
    @Published private(set) var confirm = 4
    @Published private(set) var cooldown = 10
    @Published private(set) var autoFlash = true
    @Published private(set) var pulseMs = 800
    @Published private(set) var trunkMs = 800
    @Published private(set) var flashOpen = 1
    @Published private(set) var flashLock = 2
    @Published private(set) var hazCycle = 660
    @Published private(set) var awayLock = true
    @Published private(set) var awayDelay = 4
    @Published private(set) var lostLock = 0
    @Published private(set) var fullPower = true
    @Published private(set) var hazPress = 300
    @Published private(set) var hazDelay = 0
    @Published private(set) var hornEnabled = false
    @Published private(set) var hornOnLock = true
    @Published private(set) var hornOnUnlock = true
    @Published private(set) var hornLockPulseMs = 150
    @Published private(set) var hornLockRepeat = 2
    @Published private(set) var hornLockIntervalMs = 300
    @Published private(set) var hornUnlockPulseMs = 150
    @Published private(set) var hornUnlockRepeat = 1
    @Published private(set) var hornUnlockIntervalMs = 300
    @Published private(set) var gpio14Name = "KORNA"
    @Published private(set) var gpio13Name = "GPIO 13"
    @Published private(set) var gpio12Name = "GPIO 12"
    @Published private(set) var gpio14PulseMs = 150
    @Published private(set) var gpio14Repeat = 1
    @Published private(set) var gpio14IntervalMs = 300
    @Published private(set) var gpio13PulseMs = 150
    @Published private(set) var gpio13Repeat = 1
    @Published private(set) var gpio13IntervalMs = 300
    @Published private(set) var gpio12PulseMs = 150
    @Published private(set) var gpio12Repeat = 1
    @Published private(set) var gpio12IntervalMs = 300
    @Published private(set) var history: [LineaHistoryItem] = []
    @Published private(set) var manualCount = 0
    @Published private(set) var autoCount = 0
    @Published private(set) var lastTrigger = "—"

    var signalLabel: String {
        guard isConnected, rssi != 0 else { return "Sinyal ölçümü bekleniyor" }
        if rssi >= near { return "YAKIN • otomasyon eşiği" }
        if rssi <= far { return "UZAK • otomasyon eşiği" }
        return "ORTA MESAFE • eşikler arasında"
    }

    private static let restorationIdentifier = "com.teknosin.lineasmartlock.central"
    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var commandCharacteristic: CBCharacteristic?
    private var reconnectWork: DispatchWorkItem?
    private var rssiWork: DispatchWorkItem?
    private var manuallyDisconnected = false
    private var lastEventNumber = ""
    private let defaults = UserDefaults.standard

    override init() {
        super.init()
        loadHistory()
        central = CBCentralManager(
            delegate: self,
            queue: .main,
            options: [CBCentralManagerOptionRestoreIdentifierKey: Self.restorationIdentifier]
        )
    }

    func connect() {
        manuallyDisconnected = false
        guard central.state == .poweredOn else {
            connectionText = central.state == .poweredOff ? "iPhone Bluetooth kapalı" : "Bluetooth izni / hazırlığı bekleniyor"
            return
        }
        if peripheral?.state == .connected { return }
        connectionText = "Linea_ aranıyor"
        central.scanForPeripherals(withServices: [Self.serviceID], options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
    }

    func disconnect() {
        manuallyDisconnected = true
        reconnectWork?.cancel()
        rssiWork?.cancel()
        central.stopScan()
        if let peripheral { central.cancelPeripheralConnection(peripheral) }
        isConnected = false
        rssi = 0
        connectionText = "Bağlantı kesildi"
    }

    func send(_ command: String) {
        guard isConnected, let peripheral, let characteristic = commandCharacteristic else {
            connectionText = "Komut gönderilemedi: ESP32 bağlı değil"
            if !manuallyDisconnected { connect() }
            return
        }
        guard let data = command.data(using: .utf8) else { return }
        if characteristic.properties.contains(.write) {
            peripheral.writeValue(data, for: characteristic, type: .withResponse)
        } else if characteristic.properties.contains(.writeWithoutResponse) {
            peripheral.writeValue(data, for: characteristic, type: .withoutResponse)
        } else {
            connectionText = "ESP32 karakteristiği yazma desteklemiyor"
        }
    }

    func clearHistory() {
        history.removeAll()
        manualCount = 0
        autoCount = 0
        lastTrigger = "—"
        defaults.removeObject(forKey: "linea.ios.history")
        defaults.set(0, forKey: "linea.ios.manual")
        defaults.set(0, forKey: "linea.ios.auto")
    }

    func exportHistory() -> String {
        "Tarih/Saat;Olay\n" + history.map { "\($0.date);\($0.text.replacingOccurrences(of: ";", with: ","))" }.joined(separator: "\n")
    }

    private func loadHistory() {
        let records = defaults.array(forKey: "linea.ios.history") as? [[String: String]] ?? []
        history = records.compactMap { item in
            guard let date = item["date"], let text = item["text"] else { return nil }
            return LineaHistoryItem(date: date, text: text)
        }
        manualCount = defaults.integer(forKey: "linea.ios.manual")
        autoCount = defaults.integer(forKey: "linea.ios.auto")
        if let first = history.first { lastTrigger = first.date }
    }

    private func record(_ text: String, event: String? = nil) {
        if let event, event == lastEventNumber { return }
        if let event { lastEventNumber = event }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "tr_TR")
        formatter.dateFormat = "dd.MM.yyyy HH:mm:ss"
        let date = formatter.string(from: Date())
        history.insert(LineaHistoryItem(date: date, text: text), at: 0)
        if history.count > 100 { history.removeLast(history.count - 100) }
        if text.localizedCaseInsensitiveContains("RÖLE DARBE") || text.localizedCaseInsensitiveContains("ROLE DARBE") {
            if text.localizedCaseInsensitiveContains("yakınlaşma") || text.localizedCaseInsensitiveContains("uzaklaşma") {
                autoCount += 1
                defaults.set(autoCount, forKey: "linea.ios.auto")
            } else {
                manualCount += 1
                defaults.set(manualCount, forKey: "linea.ios.manual")
            }
            lastTrigger = date
        }
        defaults.set(history.map { ["date": $0.date, "text": $0.text] }, forKey: "linea.ios.history")
    }

    private func parseStatus(_ raw: String) {
        guard raw.contains(":") else { return }
        var parsedEvent: String?
        var parsedEventID: String?
        for item in raw.split(separator: ";") {
            let pair = item.split(separator: ":", maxSplits: 1).map(String.init)
            guard pair.count == 2 else { continue }
            let key = pair[0].trimmingCharacters(in: .whitespacesAndNewlines)
            let value = pair[1].trimmingCharacters(in: .whitespacesAndNewlines)
            switch key {
            case "FW": firmware = value
            case "UPTIME":
                let seconds = Int(value) ?? 0
                let d = seconds / 86400, h = (seconds % 86400) / 3600, m = (seconds % 3600) / 60
                uptime = d > 0 ? "\(d)g \(h)s \(m)dk" : "\(h)s \(m)dk"
            case "HEAP": heap = Int(value).map { "\($0 / 1024) KB" } ?? "—"
            case "WIFI": wifi = value.uppercased() == "ACIK"
            case "AUTO": auto = value.uppercased() == "ACIK"
            case "LOCK_ESTIMATE": lockEstimate = value == "ACIK" ? "AÇIK" : (value == "KILITLI" ? "KİLİTLİ" : "BİLİNMİYOR")
            case "HZM": hazard = value
            case "HAZARD": if value == "AKTIF" { hazard = "SABIT" }
            case "NEAR": near = Int(value) ?? near
            case "FAR": far = Int(value) ?? far
            case "EVENT": lastEvent = value; parsedEvent = value
            case "EVENT_ID": eventID = value; parsedEventID = value
            case "HORN":
                let parts = value.split(separator: ",", omittingEmptySubsequences: false).map(String.init)
                if parts.count == 3 { hornEnabled = parts[0] == "1"; hornOnLock = parts[1] == "1"; hornOnUnlock = parts[2] == "1" }
            case "HORN_CFG":
                let a=value.split(separator:",",omittingEmptySubsequences:false).map(String.init)
                if a.count==6 { if let x=Int(a[0]){hornLockPulseMs=x}; if let x=Int(a[1]){hornLockRepeat=x}; if let x=Int(a[2]){hornLockIntervalMs=x}; if let x=Int(a[3]){hornUnlockPulseMs=x}; if let x=Int(a[4]){hornUnlockRepeat=x}; if let x=Int(a[5]){hornUnlockIntervalMs=x} }
            case "GPIO14_CFG", "GPIO13_CFG", "GPIO12_CFG":
                let parts = value.split(separator: ",", omittingEmptySubsequences: false).map(String.init)
                if parts.count == 4 {
                    let name = parts[0].isEmpty ? key.replacingOccurrences(of: "_CFG", with: "") : parts[0]
                    let pulse = Int(parts[1]), repeatCount = Int(parts[2]), interval = Int(parts[3])
                    switch key {
                    case "GPIO14_CFG":
                        gpio14Name = name; if let pulse { gpio14PulseMs = pulse }; if let repeatCount { gpio14Repeat = repeatCount }; if let interval { gpio14IntervalMs = interval }
                    case "GPIO13_CFG":
                        gpio13Name = name; if let pulse { gpio13PulseMs = pulse }; if let repeatCount { gpio13Repeat = repeatCount }; if let interval { gpio13IntervalMs = interval }
                    default:
                        gpio12Name = name; if let pulse { gpio12PulseMs = pulse }; if let repeatCount { gpio12Repeat = repeatCount }; if let interval { gpio12IntervalMs = interval }
                    }
                }
            case "GPIO13_NAME": gpio13Name = value.isEmpty ? "GPIO 13" : value
            case "GPIO12_NAME": gpio12Name = value.isEmpty ? "GPIO 12" : value
            case "CFG":
                let a = value.split(separator: ",").map { Int($0) }
                if a.count > 0, let v = a[0] { pulseMs = v }
                if a.count > 1, let v = a[1] { trunkMs = v }
                if a.count > 2, let v = a[2] { flashOpen = v }
                if a.count > 3, let v = a[3] { flashLock = v }
                if a.count > 4, let v = a[4] { hazCycle = v }
                if a.count > 5, let v = a[5] { autoMode = v }
                if a.count > 6, let v = a[6] { confirm = v }
                if a.count > 7, let v = a[7] { cooldown = v }
                if a.count > 8, let v = a[8] { autoFlash = v == 1 }
                if a.count > 9, let v = a[9] { awayLock = v == 1 }
                if a.count > 10, let v = a[10] { awayDelay = v }
                if a.count > 11, let v = a[11] { lostLock = v }
                if a.count > 12, let v = a[12] { fullPower = v == 1 }
                if a.count > 13, let v = a[13] { hazPress = v }
                if a.count > 14, let v = a[14] { hazDelay = v }
            default: break
            }
        }
        if let parsedEvent { record(parsedEvent, event: parsedEventID) }
    }

    private func scheduleReconnect() {
        guard !manuallyDisconnected else { return }
        reconnectWork?.cancel()
        let work = DispatchWorkItem { [weak self] in self?.connect() }
        reconnectWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 3.5, execute: work)
    }

    private func startRSSIRead() {
        rssiWork?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self, self.isConnected, let p = self.peripheral else { return }
            p.readRSSI()
        }
        rssiWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.2, execute: work)
    }
}

extension LineaBLEManager: CBCentralManagerDelegate {
    func centralManager(_ central: CBCentralManager, willRestoreState dict: [String: Any]) {
        guard let restored = dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral],
              let peripheral = restored.first else { return }
        self.peripheral = peripheral
        peripheral.delegate = self
        if peripheral.state == .connected {
            isConnected = true
            connectionText = "Önceki BLE bağlantısı geri yüklendi"
            peripheral.discoverServices([Self.serviceID])
        } else if central.state == .poweredOn {
            connectionText = "Önceki BLE bağlantısı yeniden kuruluyor"
            central.connect(peripheral, options: [CBConnectPeripheralOptionNotifyOnDisconnectionKey: true])
        }
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn:
            connectionText = "Bluetooth hazır"
            if !manuallyDisconnected { connect() }
        case .poweredOff: isConnected = false; rssi = 0; connectionText = "Bluetooth kapalı"
        case .unauthorized: connectionText = "Bluetooth izni gerekli"
        default: connectionText = "Bluetooth kullanılamıyor"
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral, advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard self.peripheral == nil || self.peripheral?.state != .connected else { return }
        self.peripheral = peripheral
        central.stopScan()
        connectionText = "Linea_ cihazına bağlanılıyor"
        peripheral.delegate = self
        central.connect(peripheral, options: [CBConnectPeripheralOptionNotifyOnDisconnectionKey: true])
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        isConnected = true
        connectionText = "Bağlandı · servisler aranıyor"
        reconnectWork?.cancel()
        peripheral.discoverServices([Self.serviceID])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        isConnected = false; self.peripheral = nil
        connectionText = "Bağlantı başarısız: \(error?.localizedDescription ?? "bilinmeyen hata")"
        scheduleReconnect()
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        isConnected = false; rssi = 0; commandCharacteristic = nil; self.peripheral = nil
        connectionText = "Bağlantı kesildi"
        record("BLE bağlantısı kesildi")
        scheduleReconnect()
    }
}

extension LineaBLEManager: CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        if let error {
            connectionText = "BLE servis arama hatası: \(error.localizedDescription)"
            central.cancelPeripheralConnection(peripheral)
            return
        }
        guard let service = peripheral.services?.first(where: { $0.uuid == Self.serviceID }) else {
            connectionText = "Linea_ servisi bulunamadı"
            central.cancelPeripheralConnection(peripheral)
            return
        }
        peripheral.discoverCharacteristics([Self.characteristicID], for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        if let error {
            connectionText = "BLE karakteristik arama hatası: \(error.localizedDescription)"
            central.cancelPeripheralConnection(peripheral)
            return
        }
        guard let characteristic = service.characteristics?.first(where: { $0.uuid == Self.characteristicID }) else {
            connectionText = "Komut karakteristiği bulunamadı"
            central.cancelPeripheralConnection(peripheral)
            return
        }
        commandCharacteristic = characteristic
        peripheral.setNotifyValue(true, for: characteristic)
        peripheral.readValue(for: characteristic)
        peripheral.readRSSI()
        connectionText = "Linea_ bağlantısı hazır"
        send("status")
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard let data = characteristic.value, let raw = String(data: data, encoding: .utf8) else { return }
        parseStatus(raw)
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        if let error { connectionText = "Komut yazma hatası: \(error.localizedDescription)" }
    }

    func peripheral(_ peripheral: CBPeripheral, didReadRSSI RSSI: NSNumber, error: Error?) {
        if error == nil { rssi = RSSI.intValue }
        startRSSIRead()
    }
}
