package com.teknosin.lineasmartlock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.app.NotificationCompat
import java.util.UUID

/** Tek GATT sahibi: BLE tarama, otomatik yeniden baglanma, bildirim ve RSSI. */
class BleKeepService : Service() {
    companion object {
        const val ACTION_CONNECT = "com.teknosin.lineasmartlock.CONNECT"
        const val ACTION_DISCONNECT = "com.teknosin.lineasmartlock.DISCONNECT"
        const val ACTION_SEND = "com.teknosin.lineasmartlock.SEND"
        const val ACTION_KEEP = "com.teknosin.lineasmartlock.KEEP"
        const val EXTRA_COMMAND = "command"
        const val BROADCAST = "com.teknosin.lineasmartlock.BLE_EVENT"
        const val EXTRA_CONNECTED = "connected"
        const val EXTRA_SCANNING = "scanning"
        const val EXTRA_RSSI = "rssi"
        const val EXTRA_STATUS = "status"
        const val EXTRA_EVENT = "event"
        private const val CHANNEL = "linea_ble_connection"
        private const val EVENT_CHANNEL = "linea_ble_events"
        private const val EVENT_NOTIFICATION_ID = 411
        private const val NOTIFICATION_ID = 410
        val SERVICE_UUID: UUID = UUID.fromString("4fafc201-1fb5-459e-8fcc-c5c9c331914b")
        val CHAR_UUID: UUID = UUID.fromString("beb5483e-36e1-4688-b7f5-ea07361b26a8")
    }

    private val handler = Handler(Looper.getMainLooper())
    private var adapter: BluetoothAdapter? = null
    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private var characteristic: BluetoothGattCharacteristic? = null
    private var connected = false
    private var scanning = false
    private var keepRunning = false
    private var lastStatus = "Cihaz bekleniyor"
    private var lastRssi = 0
    private var lastNotifiedEvent = ""
    private var reconnectTask: Runnable? = null
    private var rssiTask: Runnable? = null
    private var lastAddress: String? = null
    private var reconnectAttempt = 0

    override fun onCreate() {
        super.onCreate()
        adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        scanner = adapter?.bluetoothLeScanner
        createChannel()
        ObdManager.start(this)   // ELM327 etkinse araç verisi arka planda da okunur
        lastAddress = getSharedPreferences("linea_access_pro", Context.MODE_PRIVATE).getString("lastBle", null)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> { keepRunning = false; stopReconnect(); stopScan(); closeGatt(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            ACTION_SEND -> sendCommand(intent.getStringExtra(EXTRA_COMMAND) ?: "")
            ACTION_CONNECT, ACTION_KEEP, null -> {
                keepRunning = true
                startForeground(NOTIFICATION_ID, notification("Linea_ bağlantısı hazırlanıyor"))
                if (!connected && !scanning && gatt == null) {
                    if (lastAddress != null) directConnect() else scanForDevice()
                }
            }
        }
        return START_STICKY
    }

    /** Daha önce bağlanılan cihaza tarama yapmadan doğrudan bağlanır (hızlı ve pil dostu). */
    private fun directConnect() {
        if (!keepRunning || connected) return
        val a = adapter ?: return scanForDevice()
        val addr = lastAddress ?: return scanForDevice()
        try {
            if (!a.isEnabled) return publish("Telefon Bluetooth özelliği kapalı")
            val dev = a.getRemoteDevice(addr)
            publish("Linea_ cihazına doğrudan bağlanılıyor")
            try { gatt?.close() } catch (_: Exception) {}
            gatt = dev.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            val mine = gatt
            handler.postDelayed({
                if (!connected && gatt === mine && keepRunning) {
                    try { mine?.close() } catch (_: Exception) {}
                    gatt = null
                    scheduleReconnect()
                }
            }, 8000)
        } catch (e: Exception) { scanForDevice() }
    }

    private fun scanForDevice() {
        if (!keepRunning || connected || scanning) return
        val a = adapter ?: return publish("Bluetooth adaptörü bulunamadı")
        if (!a.isEnabled) return publish("Telefon Bluetooth özelliği kapalı")
        try {
            scanner = a.bluetoothLeScanner
            val s = scanner ?: return publish("BLE tarayıcısı kullanılamıyor")
            scanning = true; publish("Linea_ aranıyor", true)
            val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            s.startScan(listOf(filter), settings, scanCallback)
            handler.postDelayed({ if (scanning) { stopScan(); publish("Cihaz bulunamadı; yeniden denenecek"); scheduleReconnect() } }, 12000)
        } catch (e: Exception) { scanning = false; publish("Tarama hatası: ${e.message}"); scheduleReconnect() }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = try { result.device.name ?: result.scanRecord?.deviceName } catch (_: SecurityException) { null }
            val hasService = result.scanRecord?.serviceUuids?.contains(ParcelUuid(SERVICE_UUID)) == true
            if (name == "Linea_" || name?.startsWith("Linea_") == true || hasService) {
                stopScan(); publish("Linea_ bulundu, bağlanıyor")
                try { gatt?.close(); gatt = result.device.connectGatt(this@BleKeepService, false, gattCallback, BluetoothDevice.TRANSPORT_LE) }
                catch (e: Exception) { publish("Bağlantı hatası: ${e.message}"); scheduleReconnect() }
            }
        }
        override fun onScanFailed(errorCode: Int) { scanning = false; publish("BLE tarama hatası: $errorCode"); scheduleReconnect() }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected = true; stopReconnect(); reconnectAttempt = 0
                try {
                    lastAddress = g.device.address
                    getSharedPreferences("linea_access_pro", Context.MODE_PRIVATE).edit().putString("lastBle", lastAddress).apply()
                } catch (_: Exception) {}
                publish("BLE bağlı; servisler aranıyor")
                try { g.discoverServices() } catch (_: SecurityException) { publish("Servis keşfi izni yok") }
            } else {
                connected = false; characteristic = null
                try { g.close() } catch (_: Exception) {}
                if (gatt === g) gatt = null
                if (status == 19 && keepRunning) {
                    // GATT_CONN_TERMINATE_PEER_USER: ESP32 bağlantıyı başka bir telefonun
                    // kontrolü devralması için kapatmış olabilir. Eski telefonun otomatik
                    // yeniden bağlanıp yeni telefonu devreden çıkarmasını önle.
                    keepRunning = false
                    stopReconnect()
                    publish("Bağlantı başka telefon tarafından devralındı; yeniden bağlanmak için uygulamadan bağlan")
                } else {
                    publish("BLE bağlantısı kesildi")
                    if (keepRunning) scheduleReconnect()
                }
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val c = g.getService(SERVICE_UUID)?.getCharacteristic(CHAR_UUID)
            characteristic = c
            if (status != BluetoothGatt.GATT_SUCCESS || c == null) { publish("Linea_ servisi bulunamadı"); return }
            try {
                g.setCharacteristicNotification(c, true)
                // Durum paketi 20 baytı aştığı için önce BLE MTU büyütülür.
                val mtuRequested = try { g.requestMtu(247) } catch (_: Exception) { false }
                if (!mtuRequested) enableStatusNotifications(g, c)
                publish("BLE hazır • durum kanalı hazırlanıyor")
            } catch (e: Exception) { publish("BLE yapılandırma hatası: ${e.message}") }
        }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            val c = characteristic ?: return
            enableStatusNotifications(g, c)
            publish(if (status == BluetoothGatt.GATT_SUCCESS) "BLE veri paketi hazır • MTU $mtu" else "BLE varsayılan veri paketiyle çalışıyor")
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) readStatus()
            else publish("Komut yazma hatası: $status")
        }
        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                readStatus(); startRssiLoop(); publish("BLE hazır • durum bildirimleri aktif")
            } else publish("BLE bağlı; durum bildirimi açılamadı ($status)")
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val value = c.value?.toString(Charsets.UTF_8) ?: return
            lastStatus = value; publish(value)
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            lastStatus = value.toString(Charsets.UTF_8); publish(lastStatus)
        }
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) { lastStatus = c.value?.toString(Charsets.UTF_8) ?: ""; publish(lastStatus) }
        }
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) { lastStatus = value.toString(Charsets.UTF_8); publish(lastStatus) }
        }
        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) { lastRssi = rssi; broadcast(lastStatus, "RSSI güncellendi") }
        }
    }

    private fun enableStatusNotifications(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
        try {
            val descriptor = c.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
            if (descriptor == null) { readStatus(); startRssiLoop(); return }
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                g.writeDescriptor(descriptor)
            }
        } catch (e: Exception) { publish("Durum bildirimi açılamadı: ${e.message}") }
    }

    private fun readStatus() { try { val g = gatt ?: return; val c = characteristic ?: return; if (Build.VERSION.SDK_INT >= 33) g.readCharacteristic(c) else { @Suppress("DEPRECATION") g.readCharacteristic(c) } } catch (_: Exception) {} }
    private fun startRssiLoop() {
        rssiTask?.let { handler.removeCallbacks(it) }
        rssiTask = object : Runnable { override fun run() { try { gatt?.readRemoteRssi() } catch (_: Exception) {}; if (connected && keepRunning) handler.postDelayed(this, 1200) } }
        handler.post(rssiTask!!)
    }
    private fun sendCommand(command: String) {
        val g = gatt; val c = characteristic
        if (!connected || g == null || c == null || command.isBlank()) { publish("Komut gönderilemedi: BLE bağlı değil"); return }
        try {
            val bytes = command.toByteArray(Charsets.UTF_8)
            val accepted = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS else {
                @Suppress("DEPRECATION") c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION") c.value = bytes
                @Suppress("DEPRECATION") g.writeCharacteristic(c)
            }
            publish(if (accepted) "Komut gönderildi: $command" else "Komut kuyruğa alınamadı: $command")
        } catch (e: Exception) { publish("Komut hatası: ${e.message}") }
    }
    private fun scheduleReconnect() {
        if (!keepRunning || reconnectTask != null) return
        reconnectTask = Runnable {
            reconnectTask = null
            if (!connected) {
                reconnectAttempt++
                // Tek denemede doğrudan bağlan, sonraki denemede tara: biri takılırsa diğeri devreye girer.
                if (reconnectAttempt % 2 == 1 && lastAddress != null) directConnect() else scanForDevice()
            }
        }
        handler.postDelayed(reconnectTask!!, 3500)
    }
    private fun stopReconnect() { reconnectTask?.let { handler.removeCallbacks(it) }; reconnectTask = null }
    private fun stopScan() { if (scanning) { try { scanner?.stopScan(scanCallback) } catch (_: Exception) {}; scanning = false } }
    private fun closeGatt() { rssiTask?.let { handler.removeCallbacks(it) }; rssiTask = null; try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}; gatt = null; characteristic = null; connected = false }
    private fun publish(status: String, isScanning: Boolean = scanning) {
        lastStatus = status
        broadcast(status, status, isScanning)
        updateNotification(status)
        val important = status.contains("BLE bağlantısı kesildi", true) || status.contains("başka telefon", true) || status.contains("BLE hazır", true) || status.contains("telefon degisimi", true) || status.contains("telefon değişimi", true) || status.contains("yeniden baslat", true) || status.contains("ROLE DARBE", true)
        if (important && status != lastNotifiedEvent) { lastNotifiedEvent = status; notifyEvent(status) }
    }
    private fun broadcast(status: String, event: String, isScanning: Boolean = scanning) {
        val i = Intent(BROADCAST).setPackage(packageName).putExtra(EXTRA_CONNECTED, connected).putExtra(EXTRA_SCANNING, isScanning).putExtra(EXTRA_RSSI, lastRssi).putExtra(EXTRA_STATUS, status).putExtra(EXTRA_EVENT, event)
        sendBroadcast(i)
    }
    private fun createChannel() { if (Build.VERSION.SDK_INT >= 26) { val nm = getSystemService(NotificationManager::class.java); nm.createNotificationChannel(NotificationChannel(CHANNEL, "Linea Smart Access BLE", NotificationManager.IMPORTANCE_LOW)); nm.createNotificationChannel(NotificationChannel(EVENT_CHANNEL, "Linea Smart Access olayları", NotificationManager.IMPORTANCE_DEFAULT)) } }
    private fun notifyEvent(message: String) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        try {
            val pi = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val n = NotificationCompat.Builder(this, EVENT_CHANNEL).setSmallIcon(R.drawable.ic_stat_linea).setContentTitle("LINEA SMART ACCESS").setContentText(message).setStyle(NotificationCompat.BigTextStyle().bigText(message)).setContentIntent(pi).setAutoCancel(true).build()
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(EVENT_NOTIFICATION_ID, n)
        } catch (_: Exception) {}
    }
    private fun notification(content: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat_linea).setContentTitle("LINEA SMART ACCESS").setContentText(content).setContentIntent(pi).setOngoing(true).setCategory(NotificationCompat.CATEGORY_SERVICE).build()
    }
    private fun updateNotification(content: String) { try { (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification(content)) } catch (_: Exception) {} }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { keepRunning = false; stopReconnect(); stopScan(); closeGatt(); super.onDestroy() }
}
