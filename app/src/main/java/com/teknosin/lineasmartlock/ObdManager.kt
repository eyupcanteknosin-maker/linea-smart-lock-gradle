package com.teknosin.lineasmartlock

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * ELM327 (Bluetooth klasik / SPP) üzerinden araç verisini okur: hız, devir, motor sıcaklığı, akü voltajı vb.
 * Uygulamanın arka plan servisiyle birlikte çalışır; ELM327 seçili ve etkinse araç yakına gelince kendiliğinden bağlanır.
 * ELM327 aynı anda tek uygulamaya bağlanır, bu yüzden Torque kapalı olmalı.
 */
object ObdManager {
    private const val TEMP_ALERT_C = 105
    private const val TEMP_CHANNEL = "linea_engine_temp"
    private const val TEMP_CHANNEL_SILENT = "linea_engine_temp_silent"
    private const val TEMP_NOTIFICATION_ID = 412

    class Data {
        @Volatile var connected = false      // ELM327'ye bağlı
        @Volatile var ecu = false            // araç beyni cevap veriyor (kontak/motor açık)
        @Volatile var status = "Kapalı"
        @Volatile var speed = -1
        @Volatile var rpm = -1
        @Volatile var coolant = -999
        @Volatile var intake = -999
        @Volatile var load = -1
        @Volatile var fuel = -1
        @Volatile var throttle = -1
        @Volatile var volt = -1.0
        @Volatile var boost = Double.NaN     // turbo basıncı, bar (emme manifoldu - atmosfer)
        @Volatile var map = -1               // emme manifoldu mutlak basıncı, kPa
        @Volatile var maf = Double.NaN       // hava debisi, g/s
        @Volatile var timing = Double.NaN    // ateşleme avansı, derece
        @Volatile var oilTemp = -999         // motor yağı sıcaklığı, °C
        @Volatile var ambient = -999         // dış hava sıcaklığı, °C
        @Volatile var fuelPressure = -1      // yakıt basıncı, kPa (PID 0A)
        @Volatile var shortFuelTrim = Double.NaN
        @Volatile var longFuelTrim = Double.NaN
        @Volatile var supportedPids: Set<Int> = emptySet()
        @Volatile var lastRaw = ""           // son ham cevap (sorun giderme)
    }

    data class TroubleCodes(
        val stored: List<String> = emptyList(),
        val pending: List<String> = emptyList(),
        val permanent: List<String> = emptyList(),
        val status: String = "Henüz okunmadı",
        val timestamp: Long = 0L
    )
    private data class DiagnosticTask(val action: (InputStream, OutputStream) -> Unit)
    private val diagnosticQueue = ConcurrentLinkedQueue<DiagnosticTask>()
    @Volatile var troubleCodes = TroubleCodes()
        private set

    val data = Data()
    @Volatile var onUpdate: (() -> Unit)? = null
    @Volatile var lastGood: VehicleSnapshot? = null
        private set
    @Volatile var tripJournal: TripJournal? = null
        private set

    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    @Volatile private var running = false
    private var thread: Thread? = null
    private var appCtx: Context? = null
    @Volatile private var temperatureAlertActive = false
    @Volatile private var temperatureAlertNotified = false

    @Synchronized
    fun start(ctx: Context) {
        appCtx = ctx.applicationContext
        val p = prefs()
        if (tripJournal == null) tripJournal = TripJournal(p)
        lastGood = VehicleSnapshot.decode(p.getString("obdLastGood", null))
        temperatureAlertActive = p.getBoolean("tempAlertActive", false)
        if (running) return
        running = true
        thread = Thread { loop() }.apply { isDaemon = true; name = "obd-reader"; start() }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        tripJournal?.finish()
    }

    private fun prefs() = appCtx!!.getSharedPreferences("linea_access_pro", Context.MODE_PRIVATE)
    private fun enabled() = prefs().getBoolean("obdEnabled", false)

    private fun sleepMs(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) {}
    }

    private fun setStatus(s: String, connected: Boolean = data.connected) {
        data.status = s
        data.connected = connected
        checkTemperatureAlert()
        onUpdate?.invoke()
    }

    fun refreshTemperatureAlert() {
        temperatureAlertNotified = false
        checkTemperatureAlert()
    }

    private fun checkTemperatureAlert() {
        val ctx = appCtx ?: return
        val p = prefs()
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (data.coolant in 0..99) {
            temperatureAlertActive = false
            temperatureAlertNotified = false
            p.edit().putBoolean("tempAlertActive", false).apply()
            nm.cancel(TEMP_NOTIFICATION_ID)
            return
        }
        if (data.coolant >= TEMP_ALERT_C) {
            temperatureAlertActive = true
            p.edit().putBoolean("tempAlertActive", true).apply()
        }
        if (!temperatureAlertActive || temperatureAlertNotified || data.coolant !in TEMP_ALERT_C..200) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val muted = p.getBoolean("tempAlertMuted", false)
        val channel = if (muted) TEMP_CHANNEL_SILENT else TEMP_CHANNEL
        nm.createNotificationChannel(
            NotificationChannel(TEMP_CHANNEL, "Motor sıcaklığı uyarıları", NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.createNotificationChannel(
            NotificationChannel(TEMP_CHANNEL_SILENT, "Motor sıcaklığı uyarıları · sessiz", NotificationManager.IMPORTANCE_LOW)
        )
        val intent = PendingIntent.getActivity(
            ctx, TEMP_NOTIFICATION_ID, android.content.Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat_linea)
            .setContentTitle("Sıcaklık tehlikesi")
            .setContentText("Motor soğutma suyu ${data.coolant}°C")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Motor soğutma suyu ${data.coolant}°C. Güvenli bir yerde durup aracı kontrol edin."))
            .setContentIntent(intent)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .build()
        nm.cancel(TEMP_NOTIFICATION_ID)
        nm.notify(TEMP_NOTIFICATION_ID, notification)
        temperatureAlertNotified = true
    }

    private fun captureLastGood() {
        if (!data.ecu) return
        val previous = lastGood
        val snapshot = VehicleSnapshot(
            System.currentTimeMillis(),
            data.speed.takeIf { it >= 0 } ?: previous?.speed ?: -1,
            data.rpm.takeIf { it >= 0 } ?: previous?.rpm ?: -1,
            data.coolant.takeIf { it in 0..200 } ?: previous?.coolant ?: -999,
            data.volt.takeIf { it in 5.0..20.0 } ?: previous?.volt ?: -1.0,
            data.boost.takeIf { it.isFinite() } ?: previous?.boost ?: Double.NaN,
            data.load.takeIf { it >= 0 } ?: previous?.load ?: -1,
            data.fuel.takeIf { it in 0..100 } ?: previous?.fuel ?: -1
        )
        lastGood = snapshot
        prefs().edit().putString("obdLastGood", snapshot.encode()).apply()
    }

    private fun resetValues() {
        data.speed = -1; data.rpm = -1; data.coolant = -999; data.intake = -999
        data.load = -1; data.fuel = -1; data.throttle = -1; data.volt = -1.0
        data.boost = Double.NaN
        data.map = -1; data.maf = Double.NaN; data.timing = Double.NaN
        data.oilTemp = -999; data.ambient = -999; data.fuelPressure = -1
        data.shortFuelTrim = Double.NaN; data.longFuelTrim = Double.NaN
        data.ecu = false
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val ctx = appCtx ?: return
        while (running) {
            val p = prefs()
            val addr = p.getString("obdAddress", null)
            if (!p.getBoolean("obdEnabled", false)) { tripJournal?.finish(); setStatus("Kapalı", false); sleepMs(2500); continue }
            if (addr == null) { setStatus("ELM327 seçilmedi", false); sleepMs(2500); continue }
            val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            if (adapter == null || !adapter.isEnabled) { setStatus("Telefon Bluetooth'u kapalı", false); sleepMs(5000); continue }
            if (Build.VERSION.SDK_INT >= 31 &&
                ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                setStatus("Bluetooth izni yok", false); sleepMs(5000); continue
            }
            var socket: BluetoothSocket? = null
            try {
                setStatus("ELM327 aranıyor…", false)
                socket = openSocket(adapter.getRemoteDevice(addr))
                session(socket)
            } catch (_: Exception) {
            } finally {
                try { socket?.close() } catch (_: Exception) {}
                tripJournal?.finish()
                resetValues()
            }
            if (running) { setStatus("ELM327 aranıyor… (araç yakında değil)", false); sleepMs(7000) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openSocket(dev: BluetoothDevice): BluetoothSocket {
        var s: BluetoothSocket? = null
        try { s = dev.createRfcommSocketToServiceRecord(SPP); s.connect(); return s } catch (_: Exception) { try { s?.close() } catch (_: Exception) {} }
        try { s = dev.createInsecureRfcommSocketToServiceRecord(SPP); s.connect(); return s } catch (_: Exception) { try { s?.close() } catch (_: Exception) {} }
        val m = dev.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
        val f = m.invoke(dev, 1) as BluetoothSocket
        f.connect()
        return f
    }

    private fun cmd(inp: InputStream, out: OutputStream, c: String, timeout: Long): String {
        while (inp.available() > 0) inp.read()
        out.write((c + "\r").toByteArray())
        out.flush()
        val sb = StringBuilder()
        val end = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < end) {
            if (inp.available() > 0) {
                val b = inp.read()
                if (b < 0) throw IOException("closed")
                val ch = b.toChar()
                if (ch == '>') break
                sb.append(ch)
            } else {
                Thread.sleep(8)
            }
        }
        return sb.toString().replace('\r', ' ').replace('\n', ' ').trim()
    }

    /** "41 0C 1A F8" benzeri cevaptan, başlıktan sonraki baytları döndürür. */
    private fun bytesFor(resp: String, pid: String): IntArray? {
        val s = resp.uppercase().replace(" ", "")
        val h = "41$pid"
        val i = s.indexOf(h)
        if (i < 0) return null
        val hex = s.substring(i + h.length)
        val n = minOf(hex.length / 2, 4)
        if (n == 0) return null
        val arr = IntArray(n)
        for (k in 0 until n) {
            arr[k] = hex.substring(k * 2, k * 2 + 2).toIntOrNull(16) ?: return null
        }
        return arr
    }

    /** Mode 01 destek bitmap'ini çözer. Her bitmap sonraki 32 PID'nin destek durumunu taşır. */
    private fun decodeSupportedPids(resp: String, base: Int): Set<Int>? {
        val compact = resp.uppercase().replace(Regex("[^0-9A-F]"), "")
        val marker = "41" + "%02X".format(base)
        val at = compact.indexOf(marker)
        if (at < 0 || compact.length < at + marker.length + 8) return null
        val bytes = (0 until 4).map { i ->
            compact.substring(at + marker.length + i * 2, at + marker.length + i * 2 + 2).toIntOrNull(16) ?: return null
        }
        val result = linkedSetOf<Int>()
        for (bit in 0 until 32) {
            if ((bytes[bit / 8] and (1 shl (7 - bit % 8))) != 0) result.add(base + bit + 1)
        }
        return result
    }

    private fun parseDtcCodes(response: String, responseMode: String): List<String> {
        val compact = response.uppercase().replace(Regex("[^0-9A-F]"), "")
        val marker = responseMode
        val start = compact.indexOf(marker)
        if (start < 0) return emptyList()
        val payload = compact.substring(start + marker.length)
        val result = linkedSetOf<String>()
        var i = 0
        while (i + 4 <= payload.length) {
            val a = payload.substring(i, i + 2).toIntOrNull(16) ?: break
            val b = payload.substring(i + 2, i + 4).toIntOrNull(16) ?: break
            i += 4
            if (a == 0 && b == 0) continue
            val prefix = when ((a shr 6) and 0x03) {
                0 -> "P"
                1 -> "C"
                2 -> "B"
                else -> "U"
            }
            val first = (a shr 4) and 0x03
            result.add(prefix + first + "%1X%1X%1X".format(a and 0x0F, (b shr 4) and 0x0F, b and 0x0F))
        }
        return result.toList()
    }

    /** Teşhis komutları canlı PID döngüsünü bozmasın diye aynı ELM327 okuyucu kuyruğunda çalışır. */
    fun readTroubleCodes(callback: (TroubleCodes) -> Unit) {
        if (!data.connected) {
            callback(TroubleCodes(status = "ELM327 bağlı değil"))
            return
        }
        diagnosticQueue.add(DiagnosticTask { inp, out ->
            try {
                val storedRaw = cmd(inp, out, "03", 2500)
                val pendingRaw = cmd(inp, out, "07", 2500)
                val permanentRaw = cmd(inp, out, "0A", 2500)
                val result = TroubleCodes(
                    parseDtcCodes(storedRaw, "43"),
                    parseDtcCodes(pendingRaw, "47"),
                    parseDtcCodes(permanentRaw, "4A"),
                    "Arıza kodları ECU'dan okundu",
                    System.currentTimeMillis()
                )
                troubleCodes = result
                callback(result)
            } catch (e: Exception) {
                callback(TroubleCodes(status = "Okuma başarısız: ${e.message ?: "ELM327 yanıt vermedi"}"))
            }
        })
    }

    /** Mode 04 ECU arıza kodlarını ve ilgili emisyon verilerini temizler. */
    fun clearTroubleCodes(callback: (String) -> Unit) {
        if (!data.connected) {
            callback("ELM327 bağlı değil")
            return
        }
        diagnosticQueue.add(DiagnosticTask { inp, out ->
            try {
                val response = cmd(inp, out, "04", 4000)
                val compact = response.uppercase().replace(Regex("[^0-9A-F]"), "")
                if ("44" in compact) {
                    troubleCodes = TroubleCodes(status = "ECU temizleme komutunu onayladı", timestamp = System.currentTimeMillis())
                    callback("ECU temizleme komutunu onayladı. Arıza kodları yeniden okunmalı.")
                } else {
                    callback("ECU temizleme komutunu doğrulamadı: ${response.ifBlank { "yanıt yok" }}")
                }
            } catch (e: Exception) {
                callback("Temizleme başarısız: ${e.message ?: "ELM327 yanıt vermedi"}")
            }
        })
    }

    private fun session(socket: BluetoothSocket) {
        val inp = socket.inputStream
        val out = socket.outputStream
        data.connected = true
        setStatus("ELM327 bağlı, araç aranıyor…", true)
        cmd(inp, out, "ATZ", 3500)
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0")) cmd(inp, out, c, 1500)

        // ECU'nun desteklediği standart PID aralıklarını keşfet.
        val supported = linkedSetOf<Int>()
        listOf(0x00, 0x20, 0x40, 0x60).forEach { base ->
            val bitmap = decodeSupportedPids(cmd(inp, out, "01%02X".format(base), 2500), base)
            if (bitmap != null) supported.addAll(bitmap)
        }
        data.supportedPids = supported.toSet()
        val rest = listOf("42", "04", "2F", "0F", "11", "0B", "0A", "0E", "10", "06", "07", "46", "5C")
        val failCount = HashMap<String, Int>()
        val protos = listOf("0", "6", "7", "5")   // otomatik, CAN 11bit/500k, CAN 29bit/500k, KWP
        var protoTry = 0
        var baro = 101.0                          // kPa; 0133 okunamazsa deniz seviyesi varsayılır
        var iter = 0
        var ecuFails = 0
        var silent = 0
        while (running && enabled()) {
            diagnosticQueue.poll()?.let { task ->
                try { task.action(inp, out) } catch (_: Exception) {}
            }
            iter++
            if (iter % 5 == 1) {
                val v = cmd(inp, out, "ATRV", 1500)
                Regex("([0-9]+\\.?[0-9]*)").find(v)?.value?.toDoubleOrNull()?.let { if (it in 5.0..20.0) data.volt = it }
                if (v.isEmpty()) { silent++; if (silent >= 4) throw IOException("silent") } else silent = 0
            }
            val rawRpm = cmd(inp, out, "010C", 5000)
            data.lastRaw = rawRpm.take(70)
            val rpmBytes = bytesFor(rawRpm, "0C")
            if (rpmBytes == null || rpmBytes.size < 2) {
                ecuFails++
                if (ecuFails >= 2) {
                    data.ecu = false
                    data.speed = -1; data.rpm = -1; data.coolant = -999; data.intake = -999
                    data.load = -1; data.fuel = -1; data.throttle = -1; data.boost = Double.NaN
                    setStatus("ELM327 bağlı · kontak / motor kapalı ya da araç cevap vermiyor", true)
                    // Protokol bulunamıyorsa sırayla farklı protokolleri dene
                    protoTry++
                    if (protoTry % 3 == 0) {
                        val sp = protos[(protoTry / 3) % protos.size]
                        cmd(inp, out, "ATSP$sp", 1500)
                        data.lastRaw = (data.lastRaw + " | ATSP$sp").takeLast(80)
                    }
                    tripJournal?.sample(data)
                    sleepMs(2000)
                    continue
                }
            } else {
                ecuFails = 0
                data.ecu = true
                data.rpm = (rpmBytes[0] * 256 + rpmBytes[1]) / 4

                // Turbo basıncı: emme manifoldu mutlak basıncı (010B) - atmosfer basıncı
                if ((failCount["0B"] ?: 0) < 3) {
                    val mb = bytesFor(cmd(inp, out, "010B", 1500), "0B")
                    if (mb == null) failCount["0B"] = (failCount["0B"] ?: 0) + 1
                    else {
                        data.map = mb[0]
                        data.boost = (mb[0] - baro) / 100.0
                    }
                }
                if (iter % 3 == 0) {
                    bytesFor(cmd(inp, out, "0105", 1500), "05")?.let { data.coolant = it[0] - 40 }
                }
                if (iter % 2 == 0) {
                    bytesFor(cmd(inp, out, "010D", 1500), "0D")?.let { data.speed = it[0] }
                }
                if (iter % 20 == 1) {
                    bytesFor(cmd(inp, out, "0133", 1500), "33")?.let { if (it[0] in 60..110) baro = it[0].toDouble() }
                }
                if (iter % 4 == 2) {
                    val pid = rest[(iter / 4) % rest.size]
                    val pidNumber = pid.toInt(16)
                    if ((supported.isEmpty() || pidNumber in supported) && (failCount[pid] ?: 0) < 3) {
                        val b = bytesFor(cmd(inp, out, "01$pid", 1500), pid)
                        if (b == null) failCount[pid] = (failCount[pid] ?: 0) + 1
                        else when (pid) {
                            "0F" -> data.intake = b[0] - 40
                            "04" -> data.load = b[0] * 100 / 255
                            "2F" -> data.fuel = b[0] * 100 / 255
                            "11" -> data.throttle = b[0] * 100 / 255
                            "42" -> if (b.size >= 2) data.volt = (b[0] * 256 + b[1]) / 1000.0
                            "0B" -> { data.map = b[0]; data.boost = (b[0] - baro) / 100.0 }
                            "0A" -> data.fuelPressure = b[0] * 3
                            "0E" -> data.timing = b[0] / 2.0 - 64.0
                            "10" -> if (b.size >= 2) data.maf = (b[0] * 256 + b[1]) / 100.0
                            "06" -> data.shortFuelTrim = (b[0] - 128) * 100.0 / 128.0
                            "07" -> data.longFuelTrim = (b[0] - 128) * 100.0 / 128.0
                            "46" -> data.ambient = b[0] - 40
                            "5C" -> data.oilTemp = b[0] - 40
                            else -> {}
                        }
                    }
                }
                captureLastGood()
                tripJournal?.sample(data)
                setStatus("Canlı veri", true)
            }
        }
    }
}
