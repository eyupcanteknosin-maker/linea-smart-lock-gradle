import Foundation
import Combine
import CoreBluetooth

@MainActor
final class LineaBLEManager: NSObject, ObservableObject {
    static let serviceID = CBUUID(string: "4fafc201-1fb5-459e-8fcc-c5c9c331914b")
    static let characteristicID = CBUUID(string: "beb5483e-36e1-4688-b7f5-ea07361b26a8")

    @Published private(set) var connectionText = "Bluetooth hazırlanıyor"
    @Published private(set) var isConnected = false
    @Published private(set) var firmware = "—"
    @Published private(set) var lockEstimate = "BİLİNMİYOR"
    @Published private(set) var hazard = "—"
    @Published private(set) var lastEvent = "Henüz ESP32 verisi alınmadı"

    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var commandCharacteristic: CBCharacteristic?

    override init() {
        super.init()
        central = CBCentralManager(delegate: self, queue: .main)
    }

    func connect() {
        guard central.state == .poweredOn else {
            connectionText = "iPhone Bluetooth açık olmalı"
            return
        }
        if let peripheral, peripheral.state == .connected {
            connectionText = "Linea_ bağlı"
            return
        }
        connectionText = "Linea_ aranıyor"
        central.scanForPeripherals(withServices: [Self.serviceID], options: [
            CBCentralManagerScanOptionAllowDuplicatesKey: false
        ])
    }

    func disconnect() {
        guard let peripheral else { return }
        central.stopScan()
        central.cancelPeripheralConnection(peripheral)
        connectionText = "Bağlantı kesiliyor"
    }

    func send(_ command: String) {
        guard isConnected, let peripheral, let characteristic = commandCharacteristic else {
            connectionText = "Komut gönderilemedi: ESP32 bağlı değil"
            return
        }
        guard let data = command.data(using: .utf8) else { return }
        peripheral.writeValue(data, for: characteristic, type: .withResponse)
    }

    private func parseStatus(_ raw: String) {
        let fields = raw.split(separator: ";").compactMap { item -> (String, String)? in
            let pair = item.split(separator: ":", maxSplits: 1).map(String.init)
            guard pair.count == 2 else { return nil }
            return (pair[0], pair[1])
        }
        for (key, value) in fields {
            switch key {
            case "FW": firmware = value
            case "LOCK_ESTIMATE": lockEstimate = value
            case "HZM": hazard = value
            case "EVENT": lastEvent = value
            default: break
            }
        }
        PhoneWatchBridge.shared.publish(
            connected: isConnected,
            lock: lockEstimate,
            hazard: hazard,
            firmware: firmware,
            event: lastEvent
        )
    }
}

extension LineaBLEManager: CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn:
            connectionText = "Bluetooth hazır"
        case .poweredOff:
            isConnected = false
            connectionText = "Bluetooth kapalı"
            PhoneWatchBridge.shared.publish(connected: false, lock: lockEstimate, hazard: hazard, firmware: firmware, event: lastEvent)
        case .unauthorized:
            connectionText = "Bluetooth izni gerekli"
        default:
            connectionText = "Bluetooth kullanılamıyor"
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard self.peripheral == nil || self.peripheral?.state != .connected else { return }
        self.peripheral = peripheral
        central.stopScan()
        connectionText = "Linea_ cihazına bağlanılıyor"
        peripheral.delegate = self
        central.connect(peripheral, options: nil)
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        isConnected = true
        connectionText = "Bağlandı · servisler aranıyor"
        PhoneWatchBridge.shared.publish(connected: true, lock: lockEstimate, hazard: hazard, firmware: firmware, event: lastEvent)
        peripheral.discoverServices([Self.serviceID])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        isConnected = false
        connectionText = "Bağlantı başarısız: \(error?.localizedDescription ?? "bilinmeyen hata")"
        self.peripheral = nil
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        isConnected = false
        commandCharacteristic = nil
        connectionText = "Bağlantı kesildi"
        PhoneWatchBridge.shared.publish(connected: false, lock: lockEstimate, hazard: hazard, firmware: firmware, event: lastEvent)
        self.peripheral = nil
    }
}

extension LineaBLEManager: CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard let service = peripheral.services?.first(where: { $0.uuid == Self.serviceID }) else {
            connectionText = "Linea_ servisi bulunamadı"
            return
        }
        peripheral.discoverCharacteristics([Self.characteristicID], for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard let characteristic = service.characteristics?.first(where: { $0.uuid == Self.characteristicID }) else {
            connectionText = "Komut karakteristiği bulunamadı"
            return
        }
        commandCharacteristic = characteristic
        peripheral.setNotifyValue(true, for: characteristic)
        peripheral.readValue(for: characteristic)
        connectionText = "Linea_ bağlantısı hazır"
        send("status")
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard let data = characteristic.value, let raw = String(data: data, encoding: .utf8) else { return }
        parseStatus(raw)
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        if let error {
            connectionText = "Komut yazma hatası: \(error.localizedDescription)"
        }
    }
}
