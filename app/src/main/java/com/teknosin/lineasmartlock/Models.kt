package com.teknosin.lineasmartlock

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

enum class LockEstimate { UNKNOWN, LOCKED, OPEN }

/** ESP32'nin (gerçek ya da demo) bildirdiği anlık durum. */
class DeviceState {
    var connected = false
    var scanning = false
    var rssi = 0
    var wifi = false
    var auto = false
    var lock = LockEstimate.UNKNOWN
    var relay = false
    var hazard = false
    var near = -65
    var far = -82
    var lastEvent = ""
    var lastEventId = -1L
    var uptime = "—"
    var heap = "—"
    var firmware = "—"
    var hornEnabled = false
    var hornOnLock = true
    var hornOnUnlock = true
    var gpio14Name = "KORNA"
    var gpio13Name = "GPIO 13"
    var gpio12Name = "GPIO 12"
    var gpio14PulseMs = 150
    var gpio14Repeat = 1
    var gpio14IntervalMs = 300
    var hornLockPulseMs = 150
    var hornLockRepeat = 2
    var hornLockIntervalMs = 300
    var hornUnlockPulseMs = 150
    var hornUnlockRepeat = 1
    var hornUnlockIntervalMs = 300
    var gpio13PulseMs = 150
    var gpio13Repeat = 1
    var gpio13IntervalMs = 300
    var gpio12PulseMs = 150
    var gpio12Repeat = 1
    var gpio12IntervalMs = 300
    var message = ""
    var lockEventAt = 0L                       // son kilit/açma olayının zamanı
    var lockEventState = LockEstimate.UNKNOWN
    var lockEventAuto = false
    var hazardMode = "KAPALI"      // KAPALI / SABIT / BLINK / FLASH
    var autoMode = 0               // 0: aç+kilitle, 1: sadece aç, 2: sadece kilitle
    var confirm = 4
    var cooldown = 10
    var autoFlash = true
    var pulseMs = 800
    var trunkMs = 800
    var flashOpen = 1
    var flashLock = 2
    var hazCycle = 660
    var awayLock = true
    var awayDelay = 4
    var lostLock = 0
    var fullPower = true
    var hazPress = 300
    var hazDelay = 0
    var ext = false                // ESP32 yazılımı 8.3+ (yeni alanları gönderiyor)
    val samples = ArrayDeque<Int>()

    /** Bağlı değilken sinyal göstermemek için. */
    val liveRssi: Int get() = if (connected) rssi else 0

    fun pushSample(v: Int) {
        if (v == 0) return
        samples.addLast(v)
        while (samples.size > 60) samples.removeFirst()
    }

    /** "ANAHTAR:DEĞER;ANAHTAR:DEĞER" biçimindeki ESP32 durum paketini işler. */
    fun parse(s: String) {
        if (!s.contains(":")) return
        s.split(';').forEach { item ->
            val p = item.split(':', limit = 2)
            if (p.size == 2) {
                val v = p[1].trim()
                when (p[0].trim()) {
                    "RSSI" -> v.toIntOrNull()?.let { rssi = it }
                    "WIFI" -> wifi = v.equals("ACIK", true)
                    "AUTO" -> auto = v.equals("ACIK", true)
                    "LOCK_ESTIMATE" -> lock = when (v.uppercase(Locale.ROOT)) {
                        "ACIK" -> LockEstimate.OPEN
                        "KILITLI" -> LockEstimate.LOCKED
                        else -> LockEstimate.UNKNOWN
                    }
                    "RELAY" -> relay = v.equals("AKTIF", true)
                    "HAZARD" -> hazard = v.equals("AKTIF", true)
                    "HZM" -> { hazardMode = v.uppercase(Locale.ROOT); hazard = hazardMode != "KAPALI"; ext = true }
                    "AM" -> v.toIntOrNull()?.let { autoMode = it; ext = true }
                    "CF" -> v.toIntOrNull()?.let { confirm = it }
                    "CD" -> v.toIntOrNull()?.let { cooldown = it }
                    "AF" -> autoFlash = v == "1"
                    "PM" -> v.toIntOrNull()?.let { pulseMs = it }
                    "HC" -> v.toIntOrNull()?.let { hazCycle = it }
                    "TM" -> v.toIntOrNull()?.let { trunkMs = it }
                    "FO" -> v.toIntOrNull()?.let { flashOpen = it }
                    "FL" -> v.toIntOrNull()?.let { flashLock = it }
                    "CFG" -> {
                        val a = v.split(',').map { it.trim().toIntOrNull() }
                        a.getOrNull(0)?.let { pulseMs = it }
                        a.getOrNull(1)?.let { trunkMs = it }
                        a.getOrNull(2)?.let { flashOpen = it }
                        a.getOrNull(3)?.let { flashLock = it }
                        a.getOrNull(4)?.let { hazCycle = it }
                        a.getOrNull(5)?.let { autoMode = it }
                        a.getOrNull(6)?.let { confirm = it }
                        a.getOrNull(7)?.let { cooldown = it }
                        a.getOrNull(8)?.let { autoFlash = it == 1 }
                        a.getOrNull(9)?.let { awayLock = it == 1 }
                        a.getOrNull(10)?.let { awayDelay = it }
                        a.getOrNull(11)?.let { lostLock = it }
                        a.getOrNull(12)?.let { fullPower = it == 1 }
                        a.getOrNull(13)?.let { hazPress = it }
                        a.getOrNull(14)?.let { hazDelay = it }
                        ext = true
                    }
                    "NEAR" -> v.toIntOrNull()?.let { near = it }
                    "FAR" -> v.toIntOrNull()?.let { far = it }
                    "EVENT" -> lastEvent = normalizeEvent(v)
                    "EVENT_ID" -> v.toLongOrNull()?.let { lastEventId = it }
                    "UPTIME" -> uptime = formatUptime(v.toLongOrNull() ?: 0L)
                    "HEAP" -> heap = v.toLongOrNull()?.let { "${it / 1024} KB" } ?: "—"
                    "FW" -> firmware = v
                    "HORN" -> { val a = v.split(','); if (a.size == 3) { hornEnabled = a[0] == "1"; hornOnLock = a[1] == "1"; hornOnUnlock = a[2] == "1" } }
                    "HORN_CFG" -> { val a=v.split(','); if(a.size==6) { a[0].toIntOrNull()?.let{hornLockPulseMs=it}; a[1].toIntOrNull()?.let{hornLockRepeat=it}; a[2].toIntOrNull()?.let{hornLockIntervalMs=it}; a[3].toIntOrNull()?.let{hornUnlockPulseMs=it}; a[4].toIntOrNull()?.let{hornUnlockRepeat=it}; a[5].toIntOrNull()?.let{hornUnlockIntervalMs=it} } }
                    "GPIO13_NAME" -> gpio13Name = v.ifBlank { "GPIO 13" }
                    "GPIO12_NAME" -> gpio12Name = v.ifBlank { "GPIO 12" }
                    "GPIO14_CFG", "GPIO13_CFG", "GPIO12_CFG" -> {
                        val a = v.split(',')
                        if (a.size == 4) {
                            val name = a[0].trim()
                            val pulse = a[1].trim().toIntOrNull()
                            val repeat = a[2].trim().toIntOrNull()
                            val interval = a[3].trim().toIntOrNull()
                            when (p[0].trim()) {
                                "GPIO14_CFG" -> { gpio14Name = name.ifBlank { "KORNA" }; pulse?.let { gpio14PulseMs = it }; repeat?.let { gpio14Repeat = it }; interval?.let { gpio14IntervalMs = it } }
                                "GPIO13_CFG" -> { gpio13Name = name.ifBlank { "GPIO 13" }; pulse?.let { gpio13PulseMs = it }; repeat?.let { gpio13Repeat = it }; interval?.let { gpio13IntervalMs = it } }
                                "GPIO12_CFG" -> { gpio12Name = name.ifBlank { "GPIO 12" }; pulse?.let { gpio12PulseMs = it }; repeat?.let { gpio12Repeat = it }; interval?.let { gpio12IntervalMs = it } }
                            }
                        }
                    }
                    else -> {}
                }
            }
        }
    }

    companion object {
        fun normalizeEvent(raw: String): String = raw
            .replace("yakinlasma", "yakınlaşma", true)
            .replace("uzaklasma", "uzaklaşma", true)
            .replace("ROLE", "RÖLE", true)
            .replace("Yakinlik", "Yakınlık", true)
            .replace("DORTLU", "DÖRTLÜ", true)
            .replace("ACILDI", "AÇILDI", true)
            .replace("BLE uygulama", "Bluetooth uygulaması", true)
            .replace("BLE manuel", "Bluetooth manuel", true)
            .replace("Wi-Fi kapatildi", "Wi-Fi kapatıldı", true)
            .replace("Yakin RSSI esigi", "Yakın RSSI eşiği", true)
            .replace("Uzak RSSI esigi", "Uzak RSSI eşiği", true)

        fun formatUptime(seconds: Long): String {
            val d = seconds / 86400
            val h = (seconds % 86400) / 3600
            val m = (seconds % 3600) / 60
            return if (d > 0) "${d}g ${h}s ${m}dk" else "${h}s ${m}dk"
        }
    }
}

class LogEntry(val ts: Long, val text: String)

/**
 * İşlem geçmişi + sayaçlar. prefs verilirse kalıcıdır (gerçek mod),
 * null verilirse yalnızca bellekte tutulur (demo modu).
 */
class Journal(private val prefs: SharedPreferences?) {
    val entries = ArrayList<LogEntry>()
    var manual = 0
    var auto = 0
    var disconnects = 0
    var lastTriggerTs = 0L
    var lastEventId = -1L

    fun load() {
        val sp = prefs ?: return
        entries.clear()
        val raw = sp.getString("history_v2", null)
        if (raw != null) {
            raw.split('\n').forEach { line ->
                val i = line.indexOf('\t')
                if (i > 0) {
                    val ts = line.substring(0, i).toLongOrNull()
                    if (ts != null) entries.add(LogEntry(ts, line.substring(i + 1)))
                }
            }
        } else {
            // Eski sürümün kayıt biçiminden taşı.
            val fmt = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault())
            sp.getStringSet("history", emptySet())?.forEach { l ->
                val end = l.indexOf(']')
                if (l.startsWith("[") && end > 0) {
                    val ts: Long? = try { fmt.parse(l.substring(1, end))?.time } catch (_: Exception) { null }
                    entries.add(LogEntry(ts ?: 0L, l.substring(end + 1).trim()))
                } else entries.add(LogEntry(0L, l))
            }
            entries.sortByDescending { it.ts }
        }
        manual = sp.getInt("manualCount", 0)
        auto = sp.getInt("autoCount", 0)
        disconnects = sp.getInt("disconnectCount", 0)
        lastEventId = sp.getLong("lastEventId", -1L)
        lastTriggerTs = sp.getLong("lastTriggerTs", 0L)
        if (lastTriggerTs == 0L) {
            val legacy = sp.getString("lastTriggerText", null)
            if (legacy != null) {
                lastTriggerTs = try {
                    SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).parse(legacy)?.time ?: 0L
                } catch (_: Exception) { 0L }
            }
        }
    }

    fun add(text: String) {
        entries.add(0, LogEntry(System.currentTimeMillis(), text.replace('\n', ' ').replace('\t', ' ')))
        while (entries.size > 100) entries.removeAt(entries.lastIndex)
        save()
    }

    fun recordTrigger(isAuto: Boolean) {
        if (isAuto) auto++ else manual++
        lastTriggerTs = System.currentTimeMillis()
        save()
    }

    fun recordDisconnect() {
        disconnects++
        add("BLE bağlantısı kesildi")
    }

    fun markEvent(id: Long) {
        lastEventId = id
        save()
    }

    fun clear() {
        entries.clear()
        save()
    }

    private fun save() {
        val sp = prefs ?: return
        sp.edit()
            .putString("history_v2", entries.joinToString("\n") { "${it.ts}\t${it.text}" })
            .putInt("manualCount", manual)
            .putInt("autoCount", auto)
            .putInt("disconnectCount", disconnects)
            .putLong("lastEventId", lastEventId)
            .putLong("lastTriggerTs", lastTriggerTs)
            .apply()
    }

    fun csv(): String {
        val fmt = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault())
        return buildString {
            append("Tarih/Saat;Olay\n")
            entries.forEach { e ->
                append(if (e.ts == 0L) "" else fmt.format(Date(e.ts)))
                append(';')
                append(e.text.replace(';', ','))
                append('\n')
            }
        }
    }
}

/**
 * Demo modunda ESP32 yerine konuşan sahte cihaz.
 * Gerçek yazılımla (8.3) aynı "ANAHTAR:DEĞER;..." paketini ve aynı otomasyon kurallarını kullanır.
 */
class DemoEngine(
    private val onStatus: (String) -> Unit,
    private val onLink: (Boolean, Boolean) -> Unit   // (scanning, connected)
) {
    private val h = Handler(Looper.getMainLooper())
    private var running = false
    var connected = false
        private set

    /** Sürgüyle ayarlanan "gerçek" sinyal; gösterilen değer etrafında oynar. */
    var base = -62

    private var rssi = -62
    private var wifi = false
    private var auto = false
    private var lock = "BILINMIYOR"
    private var relay = false
    private var hazardMode = "KAPALI"
    private var autoMode = 0
    private var confirm = 4
    private var cooldown = 10
    private var autoFlash = true
    private var pulseMs = 800
    private var trunkMs = 800
    private var flashOpen = 1
    private var flashLock = 2
    private var hazCycle = 660
    private var awayLock = true
    private var awayDelay = 4
    private var lostLock = 0
    private var fullPower = true
    private var hazPress = 300
    private var hazDelay = 0
    private var near = -65
    private var far = -82
    private var event = "Demo oturumu başladı"
    private var eventId = 1L
    private var gpio13Name = "GPIO 13"
    private var gpio12Name = "GPIO 12"
    private var nearCount = 0
    private var farCount = 0
    private var lastAuto = 0L
    private var flashToken = 0
    private var boot = System.currentTimeMillis()

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (connected) step()
            h.postDelayed(this, 1000)
        }
    }

    fun start(nearValue: Int, farValue: Int) {
        near = nearValue; far = farValue
        running = true
        boot = System.currentTimeMillis()
        h.postDelayed(tick, 1000)
        connect()
    }

    fun stop() {
        running = false
        connected = false
        h.removeCallbacksAndMessages(null)
    }

    fun connect() {
        if (!running || connected) return
        onLink(true, false)
        h.postDelayed({
            if (!running) return@postDelayed
            connected = true
            onLink(false, true)
            emit()
        }, 1400)
    }

    fun disconnect() {
        if (!running) return
        h.removeCallbacksAndMessages(null)
        h.postDelayed(tick, 1000)
        val away = auto && awayLock && lock == "ACIK" && autoMode != 1 && rssi <= (near + far) / 2
        connected = false
        hazardMode = "KAPALI"
        onLink(false, false)
        if (away) {
            h.postDelayed({
                if (running && !connected) {
                    lock = "KILITLI"
                    eventId++
                    event = "RÖLE DARBE: uzaklaşma (bağlantı koptu)"
                }
            }, awayDelay * 1000L)
        }
    }

    fun command(cmd: String) {
        if (!connected) return
        when {
            cmd.startsWith("gpio13_name:") -> { gpio13Name = cmd.substringAfter(":").ifBlank { "GPIO 13" }; setEvent("GPIO13 adı: $gpio13Name") }
            cmd.startsWith("gpio12_name:") -> { gpio12Name = cmd.substringAfter(":").ifBlank { "GPIO 12" }; setEvent("GPIO12 adı: $gpio12Name") }
            cmd == "gpio13_pulse" -> setEvent("$gpio13Name tetiklendi (demo)")
            cmd == "gpio12_pulse" -> setEvent("$gpio12Name tetiklendi (demo)")
            cmd == "toggle" -> {
                lock = if (lock == "ACIK") "KILITLI" else "ACIK"
                flashHazard(if (lock == "ACIK") flashOpen else flashLock)
                pulse("RÖLE DARBE: Bluetooth manuel")
            }
            cmd == "hazard_on" || cmd == "hazard_blink" -> hazardSet(true, "BLE uygulama")
            cmd == "hazard_off" -> hazardSet(false, "BLE uygulama")
            cmd == "hazard_toggle" -> hazardSet(hazardMode == "KAPALI", "BLE uygulama")
            cmd == "hazard_set:on" -> { flashToken++; hazardMode = "SABIT"; setEvent("Dörtlü durumu elle ayarlandı: AÇIK") }
            cmd == "hazard_set:off" -> { flashToken++; hazardMode = "KAPALI"; setEvent("Dörtlü durumu elle ayarlandı: KAPALI") }
            cmd.startsWith("flash_open:") || cmd.startsWith("flash_lock:") -> cmd.substringAfter(':').toIntOrNull()?.let {
                if (it in 0..5) {
                    if (cmd.startsWith("flash_open:")) { flashOpen = it; setEvent("Açılırken flaş sayısı: $it") }
                    else { flashLock = it; setEvent("Kilitlenirken flaş sayısı: $it") }
                }
            }
            cmd == "trunk_open" || cmd == "bagaj" -> setEvent("BAGAJ AÇMA DARBESİ: BLE uygulama")
            cmd.startsWith("trunk_ms:") -> cmd.substringAfter(':').toIntOrNull()?.let {
                if (it in 200..3000) { trunkMs = it; setEvent("Bagaj darbe süresi: $it ms") }
            }
            cmd.startsWith("hz_press:") -> cmd.substringAfter(':').toIntOrNull()?.let {
                if (it in 100..1500) { hazPress = it; setEvent("Dörtlü basış süresi: $it ms") }
            }
            cmd.startsWith("hz_delay:") -> cmd.substringAfter(':').toIntOrNull()?.let {
                if (it in 0..3000) { hazDelay = it; setEvent("Dörtlü başlama gecikmesi: $it ms") }
            }
            cmd == "power:1" -> { fullPower = true; setEvent("Güç profili: TAM GÜÇ") }
            cmd == "power:0" -> { fullPower = false; setEvent("Güç profili: normal") }
            cmd == "away_lock:1" -> { awayLock = true; setEvent("Bağlantı koparsa kilitle: açık") }
            cmd == "away_lock:0" -> { awayLock = false; setEvent("Bağlantı koparsa kilitle: kapalı") }
            cmd.startsWith("away_delay:") -> cmd.substringAfter(':').toIntOrNull()?.let {
                if (it in 2..30) { awayDelay = it; setEvent("Kopma gecikmesi: $it sn") }
            }
            cmd.startsWith("lost_lock:") -> cmd.substringAfter(':').toIntOrNull()?.let {
                if (it in 0..60) { lostLock = it; setEvent("Telefon gelmezse kilitle: $it dk") }
            }
            cmd.startsWith("pulse_ms:") -> cmd.substringAfter(':').toIntOrNull()?.let {
                if (it in 200..3000) { pulseMs = it; setEvent("Kilit darbe süresi: $it ms") }
            }
            cmd.startsWith("hz_cycle:") -> cmd.substringAfter(':').toIntOrNull()?.let {
                if (it in 400..1200) { hazCycle = it; setEvent("Dörtlü flaş döngüsü: $it ms") }
            }
            cmd.startsWith("flash:") -> cmd.substringAfter(':').toIntOrNull()?.let {
                if (it in 1..5) { flashHazard(it); setEvent("DÖRTLÜ OTOMATİK FLAŞ BAŞLADI: $it kez / test") }
            }
            cmd == "lock_set:locked" -> { lock = "KILITLI"; nearCount = 0; farCount = 0; setEvent("Kilit durumu elle ayarlandı: KİLİTLİ") }
            cmd == "lock_set:open" -> { lock = "ACIK"; nearCount = 0; farCount = 0; setEvent("Kilit durumu elle ayarlandı: AÇIK") }
            cmd == "lock_set:unknown" -> { lock = "BILINMIYOR"; setEvent("Kilit durumu bilinmiyor olarak ayarlandı") }
            cmd == "auto_on" -> { auto = true; nearCount = 0; farCount = 0; setEvent("Yakınlık otomasyonu açıldı") }
            cmd == "auto_off" -> { auto = false; setEvent("Yakınlık otomasyonu kapatıldı") }
            cmd.startsWith("auto_mode:") -> cmd.substringAfter(':').toIntOrNull()?.let {
                if (it in 0..2) { autoMode = it; setEvent("Otomasyon biçimi: " + listOf("aç + kilitle", "yalnızca aç", "yalnızca kilitle")[it]) }
            }
            cmd.startsWith("set_confirm:") -> cmd.substringAfter(':').toIntOrNull()?.let {
                if (it in 2..10) { confirm = it; nearCount = 0; farCount = 0; setEvent("RSSI doğrulama sayısı: $it") }
            }
            cmd.startsWith("set_cooldown:") -> cmd.substringAfter(':').toIntOrNull()?.let {
                if (it in 3..120) { cooldown = it; setEvent("Otomasyon bekleme süresi: $it sn") }
            }
            cmd == "auto_flash:1" -> { autoFlash = true; setEvent("Otomatik dörtlü flaş açık") }
            cmd == "auto_flash:0" -> { autoFlash = false; setEvent("Otomatik dörtlü flaş kapalı") }
            cmd == "wifi_on" -> { wifi = true; setEvent("Wi-Fi açıldı") }
            cmd == "wifi_surekli" -> { wifi = true; setEvent("Wi-Fi sürekli açık") }
            cmd == "wifi_off" -> { wifi = false; setEvent("Wi-Fi kapatıldı") }
            cmd == "status" -> emit()
            cmd == "restart" -> restart()
            cmd.startsWith("set_near:") -> cmd.substringAfter(':').toIntOrNull()?.let { near = it; setEvent("Yakın RSSI eşiği: $it dBm") }
            cmd.startsWith("set_far:") -> cmd.substringAfter(':').toIntOrNull()?.let { far = it; setEvent("Uzak RSSI eşiği: $it dBm") }
            else -> {}
        }
    }

    /** Dörtlü düğmesi gibi: açıksa kapatır, kapalıysa açar; zaten istenen durumdaysa basmaz. */
    private fun hazardSet(on: Boolean, source: String) {
        flashToken++
        val isOn = hazardMode != "KAPALI"
        if (isOn == on) { setEvent("DÖRTLÜ ZATEN " + (if (on) "AÇIK" else "KAPALI") + ": $source"); return }
        hazardMode = if (on) "SABIT" else "KAPALI"
        setEvent("DÖRTLÜ " + (if (on) "AÇILDI" else "KAPATILDI") + ": $source")
    }

    /** Dörtlü flaş dizisi: n kez yanıp söner (n * 0,5 sn) sonra kapanır. */
    private fun flashHazard(n: Int) {
        if (n <= 0 || hazardMode != "KAPALI") return
        flashToken++
        val token = flashToken
        hazardMode = "FLASH"
        h.postDelayed({
            if (running && token == flashToken && hazardMode == "FLASH") { hazardMode = "KAPALI"; emit() }
        }, n * hazCycle.toLong())
    }

    private fun restart() {
        connected = false
        hazardMode = "KAPALI"
        onLink(false, false)
        h.postDelayed({
            if (!running) return@postDelayed
            boot = System.currentTimeMillis()
            connected = true
            onLink(false, true)
            setEvent("ESP32 yeniden başladı")
        }, 2400)
    }

    private fun step() {
        val target = base + Random.nextInt(-3, 4)
        rssi = (rssi + target) / 2
        if (auto && lock != "BILINMIYOR" && !relay) {
            val now = System.currentTimeMillis()
            val cooled = lastAuto == 0L || now - lastAuto >= cooldown * 1000L
            if (rssi >= near) {
                nearCount++; farCount = 0
                if (nearCount >= confirm) {
                    nearCount = 0
                    if (lock != "ACIK" && autoMode != 2 && cooled) {
                        lastAuto = now; lock = "ACIK"
                        if (autoFlash) flashHazard(flashOpen)
                        pulse("RÖLE DARBE: yakınlaşma otomasyonu")
                        return
                    }
                }
            } else if (rssi <= far) {
                farCount++; nearCount = 0
                if (farCount >= confirm) {
                    farCount = 0
                    if (lock == "ACIK" && autoMode != 1 && cooled) {
                        lastAuto = now; lock = "KILITLI"
                        if (autoFlash) flashHazard(flashLock)
                        pulse("RÖLE DARBE: uzaklaşma otomasyonu")
                        return
                    }
                }
            } else {
                nearCount = 0; farCount = 0
            }
        }
        emit()
    }

    private fun setEvent(text: String) {
        event = text
        eventId++
        emit()
    }

    private fun pulse(text: String) {
        relay = true
        setEvent(text)
        h.postDelayed({ relay = false; emit() }, pulseMs.toLong())
    }

    private fun emit() {
        val up = (System.currentTimeMillis() - boot) / 1000
        val hz = if (hazardMode == "KAPALI") "PASIF" else "AKTIF"
        onStatus(
            "RSSI:$rssi;WIFI:${if (wifi) "ACIK" else "KAPALI"};AUTO:${if (auto) "ACIK" else "KAPALI"};" +
                "LOCK_ESTIMATE:$lock;RELAY:${if (relay) "AKTIF" else "PASIF"};HAZARD:$hz;HZM:$hazardMode;" +
                "CFG:$pulseMs,$trunkMs,$flashOpen,$flashLock,$hazCycle,$autoMode,$confirm,$cooldown,${if (autoFlash) 1 else 0},${if (awayLock) 1 else 0},$awayDelay,$lostLock,${if (fullPower) 1 else 0},$hazPress,$hazDelay;" +
                "NEAR:$near;FAR:$far;EVENT:$event;EVENT_ID:$eventId;UPTIME:$up;HEAP:${190000 + Random.nextInt(0, 4000)};FW:DEMO-9.0"
        )
    }
}
