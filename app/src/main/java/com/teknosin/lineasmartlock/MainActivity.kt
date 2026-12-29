package com.teknosin.lineasmartlock

import android.Manifest
import android.app.Activity
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.bluetooth.BluetoothManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** Linea Smart Access - dört sekmeli yerel panel (Ana sayfa / Radar / Sistem / Aktivite). */
class MainActivity : Activity() {

    // ───────────────────────── durum ─────────────────────────
    private val prefs by lazy { getSharedPreferences("linea_access_pro", MODE_PRIVATE) }
    private var p = Palette(true)

    private val real = DeviceState()
    private var sim = DeviceState()
    private lateinit var realJournal: Journal
    private var simJournal = Journal(null)
    private lateinit var engine: DemoEngine

    /** Demo açıkken hiçbir komut ESP32'ye gitmez; her şey sahte cihaza gider. */
    private var demo = false
    private var tab = 0
    private var introPending = true
    private var homeDial: HoldLockButton? = null
    private var serviceMode = false

    private val st: DeviceState get() = if (demo) sim else real
    private val journal: Journal get() = if (demo) simJournal else realJournal

    // ───────────────────────── görünüm iskeleti ─────────────────────────
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private lateinit var navWrap: LinearLayout
    private lateinit var navRow: LinearLayout
    private lateinit var nearInput: EditText
    private lateinit var farInput: EditText

    private val binders = ArrayList<() -> Unit>()
    private val shellBinders = ArrayList<() -> Unit>()

    private val fReg: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val fMed: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val fBold: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    private val fLight: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)

    private enum class BtnStyle { PRIMARY, SECONDARY, DANGER }
    private class TileRef(val root: LinearLayout, val value: TextView, val sub: TextView, val chip: View)
    private class Seg(val root: LinearLayout, val select: (Int) -> Unit)

    // ───────────────────────── yaşam döngüsü ─────────────────────────
    private val bleReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (demo) return
            val i = intent ?: return
            if (i.action != BleKeepService.BROADCAST) return
            val was = real.connected
            real.connected = i.getBooleanExtra(BleKeepService.EXTRA_CONNECTED, false)
            real.scanning = i.getBooleanExtra(BleKeepService.EXTRA_SCANNING, false)
            real.rssi = i.getIntExtra(BleKeepService.EXTRA_RSSI, 0)
            handleStatus(real, realJournal, i.getStringExtra(BleKeepService.EXTRA_STATUS).orEmpty())
            if (was && !real.connected) realJournal.recordDisconnect()
            real.pushSample(real.liveRssi)
            walkFeed(real.connected, real.liveRssi)
            refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        realJournal = Journal(prefs).also { it.load() }
        real.near = prefs.getInt("near", -65)
        real.far = prefs.getInt("far", -82)
        serviceMode = prefs.getBoolean("serviceMode", false)
        real.lockEventAt = prefs.getLong("lockEventAt", 0L)
        real.lockEventState = when (prefs.getInt("lockEventState", -1)) {
            0 -> LockEstimate.LOCKED
            1 -> LockEstimate.OPEN
            else -> LockEstimate.UNKNOWN
        }
        real.lockEventAuto = prefs.getBoolean("lockEventAuto", false)
        p = Palette(!prefs.getBoolean("lightTheme", false), prefs.getInt("accent", 0), prefs.getInt("bgStyle", 0))
        engine = DemoEngine(
            onStatus = { s -> onDemoStatus(s) },
            onLink = { scanning, connected -> onDemoLink(scanning, connected) }
        )
        registerBleReceiver()
        ObdManager.start(this)
        renderShell()
        showTab(0)
        AppUpdater(this).check(silent = true)
        if (savedInstanceState?.getBoolean("demo") == true) setDemo(true)
        else if (prefs.getBoolean("bgAuto", true)) autoStartService()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("demo", demo)
    }

    override fun onDestroy() {
        try { unregisterReceiver(bleReceiver) } catch (_: Exception) {}
        hazAnim?.cancel()
        engine.stop()
        super.onDestroy()
    }

    private fun registerBleReceiver() {
        val f = IntentFilter(BleKeepService.BROADCAST)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(bleReceiver, f, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(bleReceiver, f)
        }
    }

    // ───────────────────────── durum işleme ─────────────────────────
    /** Gerçek ve demo cihazın durum paketleri aynı yoldan işlenir. */
    private fun handleStatus(ds: DeviceState, j: Journal, status: String) {
        val hasDev = status.contains("EVENT_ID:")
        val beforeLock = ds.lock
        ds.parse(status)
        if (hasDev && beforeLock != LockEstimate.UNKNOWN && ds.lock != beforeLock &&
            ds.lock != LockEstimate.UNKNOWN && ds === st) {
            vibrateLock(ds.lock == LockEstimate.OPEN)
            playLockSound(ds.lock == LockEstimate.OPEN)
        }
        if (!hasDev && !status.contains(';') && status.isNotBlank()) ds.message = status
        if (hasDev && ds.lastEventId != j.lastEventId && ds.lastEvent.isNotBlank()) {
            val ev = ds.lastEvent
            var isAuto = false
            val isRelay = ev.contains("RÖLE DARBE", true) || ev.contains("ROLE DARBE", true)
            if (isRelay) {
                isAuto = listOf("yakınlaşma", "uzaklaşma", "yakinlasma", "uzaklasma").any { ev.contains(it, true) }
                j.recordTrigger(isAuto)
            }
            if ((isRelay || ev.contains("Kilit durumu elle ayarlandı", true)) && ds.lock != LockEstimate.UNKNOWN) {
                ds.lockEventAt = System.currentTimeMillis()
                ds.lockEventState = ds.lock
                ds.lockEventAuto = isAuto
                if (ds === real) {
                    prefs.edit()
                        .putLong("lockEventAt", ds.lockEventAt)
                        .putInt("lockEventState", if (ds.lock == LockEstimate.OPEN) 1 else 0)
                        .putBoolean("lockEventAuto", isAuto)
                        .apply()
                }
            }
            j.add(ev)
            j.markEvent(ds.lastEventId)
        }
    }

    private fun onDemoStatus(s: String) {
        if (!demo) return
        handleStatus(sim, simJournal, s)
        sim.pushSample(sim.liveRssi)
        walkFeed(sim.connected, sim.liveRssi)
        refresh()
    }

    private fun onDemoLink(scanning: Boolean, connected: Boolean) {
        if (!demo) return
        val was = sim.connected
        sim.scanning = scanning
        sim.connected = connected
        sim.message = when {
            scanning -> "Demo cihazı aranıyor…"
            connected -> "Demo cihazı bağlı"
            else -> "Demo bağlantısı kapalı"
        }
        if (connected && !was) simJournal.add("Demo cihazı bağlandı")
        if (!connected && was) simJournal.add("Demo bağlantısı kesildi")
        walkFeed(connected, 0)
        refresh()
    }

    private fun setDemo(on: Boolean) {
        if (demo == on) return
        demo = on
        if (on) {
            sim = DeviceState().also { it.near = real.near; it.far = real.far }
            simJournal = Journal(null)
            engine.base = -62
            engine.start(real.near, real.far)
        } else {
            engine.stop()
        }
        showTab(tab)
    }

    // ───────────────────────── komutlar ─────────────────────────
    /** Komutu gerçek ESP32'ye (BLE) ya da demo cihazına gönderir. */
    private fun send(command: String): Boolean {
        if (!st.connected) {
            toast(if (demo) "Önce demo cihazına bağlan." else "Önce Linea_ cihazına bağlan.")
            connect()
            return false
        }
        if (demo) engine.command(command)
        else startService(Intent(this, BleKeepService::class.java).setAction(BleKeepService.ACTION_SEND).putExtra(BleKeepService.EXTRA_COMMAND, command))
        return true
    }

    private fun editHornConfig(unlocking: Boolean) {
        val pulse=if(unlocking) st.hornUnlockPulseMs else st.hornLockPulseMs; val repeat=if(unlocking) st.hornUnlockRepeat else st.hornLockRepeat; val interval=if(unlocking) st.hornUnlockIntervalMs else st.hornLockIntervalMs
        val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(8),dp(20),0)}
        fun field(label:String,help:String,value:Int):EditText { panel.addView(tv(label,13f,p.ink,fBold)); panel.addView(tv(help,11.5f,p.muted)); return EditText(this).apply{setText(value.toString());isSingleLine=true;inputType=InputType.TYPE_CLASS_NUMBER;setPadding(dp(12),dp(8),dp(12),dp(8));panel.addView(this)} }
        val pIn=field("Korna darbe süresi (ms)","Her basışın süresi · 50–3000 ms",pulse); val rIn=field("Korna sayısı","0 veya 1 = tek korna · 2–10 = toplam korna",repeat); val iIn=field("Kornalar arası bekleme (ms)","Sessizlik süresi · 50–5000 ms",interval)
        AlertDialog.Builder(this).setTitle(if(unlocking) "Kilit açma korna ayarı" else "Kilitleme korna ayarı").setView(panel).setNegativeButton("Vazgeç",null).setPositiveButton("ESP32'ye kaydet"){_,_->
          val p=pIn.text.toString().toIntOrNull(); val r=rIn.text.toString().toIntOrNull(); val i=iIn.text.toString().toIntOrNull()
          if(p==null||p !in 50..3000||r==null||r !in 0..10||i==null||i !in 50..5000) toast("Geçersiz korna ayarı.") else send("horn_${if(unlocking) "unlock" else "lock"}_cfg:$p,$r,$i")
        }.show()
    }

    private fun editAuxGpio(pin: Int) {
        val name = when (pin) { 14 -> "KORNA"; 13 -> st.gpio13Name; else -> st.gpio12Name }
        val pulse = when (pin) { 14 -> st.gpio14PulseMs; 13 -> st.gpio13PulseMs; else -> st.gpio12PulseMs }
        val repeat = when (pin) { 14 -> st.gpio14Repeat; 13 -> st.gpio13Repeat; else -> st.gpio12Repeat }
        val interval = when (pin) { 14 -> st.gpio14IntervalMs; 13 -> st.gpio13IntervalMs; else -> st.gpio12IntervalMs }
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        fun field(label: String, help: String, value: String, type: Int): EditText {
            panel.addView(tv(label, 13f, p.ink, fBold), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(9) })
            panel.addView(tv(help, 11.5f, p.muted), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(2); bottomMargin = dp(3) })
            return EditText(this).apply {
                setText(value); isSingleLine = true; inputType = type
                setPadding(dp(12), dp(8), dp(12), dp(8))
                panel.addView(this, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(4) })
            }
        }
        val nameInput = field("Ana ekrandaki buton adı", "Buton üzerinde görünecek metin · en fazla 20 UTF-8 bayt", name, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val pulseInput = field("Darbe süresi (ms)", "Çıkışın her tetiklemede aktif kalacağı süre · 50–3000 ms", pulse.toString(), InputType.TYPE_CLASS_NUMBER)
        val repeatInput = field("Tekrar sayısı", "0 = tekrar yok, tek tetik · 1 = tek darbe · 2–10 = toplam darbe sayısı", repeat.toString(), InputType.TYPE_CLASS_NUMBER)
        val intervalInput = field("Darbeler arası bekleme (ms)", "Bir darbe bittikten sonraki darbe başlamadan beklenecek süre · 50–5000 ms", interval.toString(), InputType.TYPE_CLASS_NUMBER)
        AlertDialog.Builder(this).setTitle(if (pin == 14) "Korna süresi ve tekrar" else "GPIO $pin · Buton ayarları").setView(panel)
            .setNegativeButton("Vazgeç", null)
            .setPositiveButton("ESP32'ye kaydet") { _, _ ->
                val n = nameInput.text.toString().trim()
                val pms = pulseInput.text.toString().toIntOrNull()
                val rep = repeatInput.text.toString().toIntOrNull()
                val gap = intervalInput.text.toString().toIntOrNull()
                if (n.isBlank() || n.contains(',') || n.contains(';') || n.toByteArray(Charsets.UTF_8).size > 20 ||
                    pms == null || pms !in 50..3000 || rep == null || rep !in 0..10 || gap == null || gap !in 50..5000) {
                    toast("Geçersiz değer. Darbe 50–3000 ms, tekrar 0–10, aralık 50–5000 ms olmalı.")
                } else send("gpio${pin}_config:$n,$pms,$rep,$gap")
            }.show()
    }

    private fun connect() { if (demo) engine.connect() else connectBle() }
    private fun disconnect() { if (demo) engine.disconnect() else stopBle() }

    /** Uygulama açılınca arka plan servisini sessizce başlatır (izin yoksa istemez, sadece bağlanmaz). */
    private fun autoStartService() {
        if (demo) return
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) return
        } else if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        try {
            val i = Intent(this, BleKeepService::class.java).setAction(BleKeepService.ACTION_KEEP)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        } catch (_: Exception) {}
    }

    private fun batteryIgnored(): Boolean =
        try { (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName) } catch (_: Exception) { false }

    private fun requestBatteryExemption() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { toast("Pil ayarları açılamadı.") }
        }
    }

    private fun openAppSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (_: Exception) { toast("Uygulama ayarları açılamadı.") }
    }

    override fun onResume() {
        super.onResume()
        ObdManager.onUpdate = { runOnUiThread { refresh() } }
        window.decorView.removeCallbacks(clockTick)
        window.decorView.postDelayed(clockTick, 30000)
        if (::content.isInitialized && tab == 5) showTab(5)   // pil ayarı durumunu tazele
    }

    private fun connectBle() {
        if (!ensurePermissions()) return
        val i = Intent(this, BleKeepService::class.java).setAction(BleKeepService.ACTION_CONNECT)
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            realJournal.add("BLE arka plan bağlantısı başlatıldı")
            refresh()
        } catch (e: Exception) { toast("BLE servisi başlatılamadı: ${e.message}") }
    }

    private fun stopBle() {
        startService(Intent(this, BleKeepService::class.java).setAction(BleKeepService.ACTION_DISCONNECT))
        real.connected = false
        real.scanning = false
        realJournal.add("BLE bağlantısı durduruldu")
        refresh()
    }

    private fun saveThresholds() {
        val n = nearInput.text.toString().toIntOrNull()
        val f = farInput.text.toString().toIntOrNull()
        if (n == null || f == null || n !in -90..-35 || f !in -100..-50 || f >= n - 4) {
            toast("Geçersiz değer. Örnek: yakın −65, uzak −82.")
            return
        }
        if (!send("set_near:$n")) return
        st.near = n
        st.far = f
        if (!demo) prefs.edit().putInt("near", n).putInt("far", f).apply()
        window.decorView.postDelayed({ send("set_far:$f") }, 500)
        journal.add("RSSI eşikleri kaydedildi: $n / $f dBm")
        toast(if (demo) "Eşikler demo cihazına gönderiliyor." else "Eşikler ESP32'ye gönderiliyor.")
    }

    private fun captureSignal(isNear: Boolean) {
        val r = st.liveRssi
        if (r == 0) { toast("Henüz sinyal ölçümü yok."); return }
        (if (isNear) nearInput else farInput).setText(r.toString())
    }

    private fun ensurePermissions(): Boolean {
        val required = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) required.add(Manifest.permission.BLUETOOTH_SCAN)
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) required.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            required.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (required.isNotEmpty()) { requestPermissions(required.toTypedArray(), 51); return false }
        return true
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 53) { toast(if (grantResults.all { it == PackageManager.PERMISSION_GRANTED }) "İzin verildi. Güncellemeyi tekrar başlat." else "Wi-Fi izni olmadan uygulamadan güncelleme yapılamaz."); return }
        if (requestCode == 52) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) pickElm()
            else toast("OBDII cihazlarını listelemek için Bluetooth bağlantı izni gerekli.")
            return
        }
        if (requestCode == 51 && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) connectBle()
        else if (requestCode == 51) toast("BLE izinleri gerekli. Bildirim izni ayrıca verilebilir.")
    }

    /** Sorun giderme için ayarları, durumu ve son olayları tek metin olarak paylaşır. */
    private fun shareSupportReport() {
        val ds = real
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
        val fmt = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault())
        val sb = StringBuilder()
        sb.append("LINEA SMART ACCESS DESTEK RAPORU\n")
        sb.append("Tarih: ").append(fmt.format(Date())).append('\n')
        sb.append("Uygulama: v").append(ver).append(" · Android ").append(Build.VERSION.RELEASE).append(" · ").append(Build.MODEL).append('\n')
        sb.append("ESP32 yazılımı: ").append(ds.firmware).append(" · çalışma süresi: ").append(ds.uptime).append(" · boş bellek: ").append(ds.heap).append('\n')
        sb.append("Bağlantı: ").append(if (ds.connected) "bağlı" else "bağlı değil").append(" · sinyal: ").append(ds.liveRssi).append(" dBm\n")
        sb.append("Kilit tahmini: ").append(ds.lock).append(" · otomasyon: ").append(if (ds.auto) "açık" else "kapalı")
            .append(" · dörtlü: ").append(ds.hazardMode).append(" · Wi-Fi: ").append(if (ds.wifi) "açık" else "kapalı").append('\n')
        sb.append("Eşikler: yakın ").append(ds.near).append(" / uzak ").append(ds.far).append(" dBm\n")
        sb.append("Otomasyon: biçim ").append(ds.autoMode).append(", doğrulama ").append(ds.confirm).append(", bekleme ").append(ds.cooldown)
            .append(" sn, flaş ").append(ds.autoFlash).append(", kopunca kilitle ").append(ds.awayLock)
            .append(" (").append(ds.awayDelay).append(" sn), kayıp kilidi ").append(ds.lostLock).append(" dk\n")
        sb.append("Süreler: kilit darbesi ").append(ds.pulseMs).append(" ms, bagaj ").append(ds.trunkMs)
            .append(" ms, flaş sayısı aç/kilit ").append(ds.flashOpen).append('/').append(ds.flashLock)
            .append(", flaş döngüsü ").append(ds.hazCycle).append(" ms, dörtlü basış ").append(ds.hazPress)
            .append(" ms, dörtlü gecikme ").append(ds.hazDelay).append(" ms, tam güç ").append(ds.fullPower).append('\n')
        val smp = ds.samples.toList()
        if (smp.isNotEmpty()) {
            sb.append("Son ").append(smp.size).append(" sinyal ölçümü: en güçlü ").append(smp.maxOrNull())
                .append(", en zayıf ").append(smp.minOrNull()).append(", ortalama ").append(smp.average().roundToInt()).append(" dBm\n")
        }
        sb.append("Sayaçlar: manuel ").append(realJournal.manual).append(", otomatik ").append(realJournal.auto)
            .append(", bağlantı kopması ").append(realJournal.disconnects).append('\n')
        sb.append("Son olaylar:\n")
        realJournal.entries.take(20).forEach { e ->
            sb.append("  ").append(if (e.ts == 0L) "--" else fmt.format(Date(e.ts))).append("  ").append(e.text).append('\n')
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Linea Smart Access destek raporu")
            putExtra(Intent.EXTRA_TEXT, sb.toString())
        }
        startActivity(Intent.createChooser(intent, "Destek raporunu paylaş"))
    }

    private fun exportHistory() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_SUBJECT, "Linea Smart Access olay kayıtları")
            putExtra(Intent.EXTRA_TEXT, journal.csv())
        }
        startActivity(Intent.createChooser(intent, "Kayıtları dışa aktar / paylaş"))
    }

    private fun applyLook(accent: Int, bgStyle: Int) {
        prefs.edit().putInt("accent", accent).putInt("bgStyle", bgStyle).apply()
        p = Palette(p.dark, accent, bgStyle)
        renderShell()
        showTab(tab)
    }

    private fun swatch(color: Int, selected: Boolean, onClick: () -> Unit): FrameLayout = FrameLayout(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke(dp(if (selected) 3 else 1), if (selected) p.ink else p.line)
        }
        setOnClickListener { onClick() }
    }

    private fun toggleTheme() {
        val light = p.dark
        prefs.edit().putBoolean("lightTheme", light).apply()
        p = Palette(!light, p.accentIdx, p.bgIdx)
        renderShell()
        showTab(tab)
    }

    // ───────────────────────── yardımcılar: görünüm ─────────────────────────
    private fun px(v: Int): Float = v * resources.displayMetrics.density
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun bind(f: () -> Unit) { binders.add(f); f() }
    private fun bindShell(f: () -> Unit) { shellBinders.add(f); f() }
    private fun refresh() {
        for (f in shellBinders.toList()) f()
        for (f in binders.toList()) f()
    }

    private fun <T : View> LinearLayout.put(
        v: T, w: Int = MATCH, h: Int = WRAP, weight: Float = 0f,
        top: Int = 0, bottom: Int = 0, left: Int = 0, right: Int = 0
    ): T {
        addView(v, LinearLayout.LayoutParams(w, h, weight).apply { setMargins(dp(left), dp(top), dp(right), dp(bottom)) })
        return v
    }

    private fun tv(s: CharSequence, size: Float, color: Int, face: Typeface = fReg): TextView =
        TextView(this).apply { text = s; textSize = size; setTextColor(color); typeface = face }

    private fun hrow(g: Int = Gravity.CENTER_VERTICAL): LinearLayout =
        LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = g }

    private fun vcol(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun rounded(color: Int, radius: Int, stroke: Int = Color.TRANSPARENT): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = px(radius)
            if (stroke != Color.TRANSPARENT) setStroke(dp(1), stroke)
        }

    private fun oval(color: Int): GradientDrawable =
        GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }

    private fun icon(res: Int, color: Int): ImageView =
        ImageView(this).apply { setImageResource(res); setColorFilter(color); scaleType = ImageView.ScaleType.FIT_CENTER }

    private fun iconChip(res: Int, color: Int, sizeDp: Int): FrameLayout = FrameLayout(this).apply {
        background = oval(p.alpha(color, 36))
        addView(icon(res, color), FrameLayout.LayoutParams(dp(sizeDp / 2 + 2), dp(sizeDp / 2 + 2), Gravity.CENTER))
    }

    private fun card(pad: Int = 18, radius: Int = 22): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(p.surface, radius + 6)
        elevation = if (p.dark) 0f else px(1)
        setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
    }

    private fun divider(): View = View(this).apply { setBackgroundColor(p.line) }

    private fun slot(): FrameLayout = FrameLayout(this)
    private fun FrameLayout.show(v: View) { removeAllViews(); addView(v) }

    private fun pill(label: String, color: Int, onImage: Boolean = false): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(6), dp(12), dp(6))
        background = rounded(if (onImage) Color.argb(150, 8, 10, 15) else p.alpha(color, 34), 20)
        val dot = View(this@MainActivity).apply { background = oval(color) }
        addView(dot, LinearLayout.LayoutParams(dp(7), dp(7)).apply { rightMargin = dp(7) })
        addView(tv(label, 12f, if (onImage) Color.WHITE else color, fMed))
    }

    private fun button(
        label: String, style: BtnStyle = BtnStyle.SECONDARY, iconRes: Int = 0,
        padH: Int = 16, h: Int = 48, action: () -> Unit
    ): LinearLayout {
        val fg = when (style) {
            BtnStyle.PRIMARY -> Color.WHITE
            BtnStyle.DANGER -> p.accent
            BtnStyle.SECONDARY -> p.ink
        }
        val base: GradientDrawable = when (style) {
            BtnStyle.PRIMARY -> GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(p.accent, p.accentDeep)).apply { cornerRadius = px(26) }
            BtnStyle.DANGER -> rounded(Color.TRANSPARENT, 26, p.alpha(p.accent, 150))
            BtnStyle.SECONDARY -> rounded(p.surface2, 26)
        }
        val ripple = if (style == BtnStyle.PRIMARY) Color.argb(70, 255, 255, 255) else p.alpha(p.ink, 28)
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumHeight = dp(h)
            setPadding(dp(padH), 0, dp(padH), 0)
            background = RippleDrawable(ColorStateList.valueOf(ripple), base, null)
            if (iconRes != 0) addView(icon(iconRes, fg), LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(8) })
            val t = tv(label, 14f, fg, fMed).apply { gravity = Gravity.CENTER }
            addView(t)
            tag = t
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                action()
            }
        }
    }

    /** Dokununca yalnızca ipucu gösterir; komut ancak basılı tutunca gider. */
    private fun holdBtn(label: String, style: BtnStyle = BtnStyle.SECONDARY, h: Int = 48, action: () -> Unit): LinearLayout =
        button(label, style, h = h) { toast("Komut için basılı tut") }.apply {
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                action()
                true
            }
        }

    private fun holdTile(t: TileRef, tg: ToggleView, action: () -> Unit) {
        val l = View.OnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            action()
            true
        }
        t.root.setOnLongClickListener(l)
        tg.setOnLongClickListener(l)
        t.root.setOnClickListener { toast("Komut için basılı tut") }
    }

    private fun segmented(labels: List<String>, onTap: (Int) -> Unit): Seg {
        val root = hrow().apply {
            background = rounded(p.surface2, 18)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val views = labels.map {
            tv(it, 13f, p.muted, fMed).apply { gravity = Gravity.CENTER; setPadding(dp(4), dp(10), dp(4), dp(10)) }
        }
        fun style(i: Int) {
            views.forEachIndexed { k, v ->
                v.background = if (k == i) rounded(p.accent, 14) else null
                v.setTextColor(if (k == i) Color.WHITE else p.muted)
            }
        }
        views.forEachIndexed { k, v ->
            v.setOnClickListener { style(k); onTap(k) }
            root.put(v, w = 0, weight = 1f)
        }
        return Seg(root) { style(it) }
    }

    private fun stepper(parent: LinearLayout, title: String, sub: String, onMinus: () -> Unit, onPlus: () -> Unit): TextView {
        val r = hrow()
        val col = vcol()
        col.put(tv(title, 14f, p.ink, fMed))
        col.put(tv(sub, 12f, p.faint), top = 1)
        r.put(col, w = 0, weight = 1f)
        fun circle(sym: String, act: () -> Unit): TextView = tv(sym, 20f, p.ink, fMed).apply {
            gravity = Gravity.CENTER
            background = oval(p.surface2)
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); act() }
        }
        r.put(circle("−", onMinus), w = dp(36), h = dp(36))
        val v = tv("—", 16f, p.ink, fBold).apply { gravity = Gravity.CENTER }
        r.put(v, w = dp(56))
        r.put(circle("+", onPlus), w = dp(36), h = dp(36))
        parent.put(r, top = 14)
        return v
    }

    private var hazAnim: ValueAnimator? = null
    private var hazShown = ""

    /** Dörtlü aktifken tile simgesi ve araç görseli gerçekten yanıp söner. */
    private fun updateHazardVisual(chip: View, glow: View) {
        val mode = when {
            !st.connected -> "KAPALI"
            st.hazardMode == "KAPALI" && st.hazard -> "SABIT"
            else -> st.hazardMode
        }
        if (mode == hazShown) return
        hazShown = mode
        hazAnim?.cancel()
        hazAnim = null
        when (mode) {
            "BLINK", "FLASH", "SABIT" -> hazAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 250
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener {
                    val a = it.animatedValue as Float
                    chip.alpha = 1f - 0.8f * a
                    glow.alpha = a
                }
                start()
            }
            else -> { chip.alpha = 1f; glow.alpha = 0f }
        }
    }

    private var measuring = false

    // ── Sağlık kontrolü ──
    private class HItem(val label: String, val ok: Boolean, val detail: String, val fix: (() -> Unit)?)

    private fun hasBlePermissions(): Boolean =
        if (Build.VERSION.SDK_INT >= 31)
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        else checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun serviceRunning(): Boolean = try {
        (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getRunningServices(100)
            .any { it.service.className == BleKeepService::class.java.name }
    } catch (_: Exception) { false }

    private fun healthItems(): List<HItem> {
        val l = ArrayList<HItem>()
        val bt = try { (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter?.isEnabled == true } catch (_: Exception) { false }
        l.add(HItem("Telefon Bluetooth", bt, if (bt) "Açık" else "Kapalı: Linea_ ile bağlanılamaz") {
            try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (_: Exception) {}
        })
        val perm = hasBlePermissions()
        l.add(HItem("Bluetooth izinleri", perm, if (perm) "Verildi" else "Eksik: bağlanmak için gerekli") { ensurePermissions() })
        if (Build.VERSION.SDK_INT >= 33) {
            val np = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            l.add(HItem("Bildirim izni", np, if (np) "Verildi" else "Yok: arka plan bildirimi görünmeyebilir") {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 54)
            })
        }
        val bat = batteryIgnored()
        l.add(HItem("Pil kısıtlaması", bat, if (bat) "Kaldırıldı" else "Açık: arka planda bağlantı kesilebilir") { requestBatteryExemption() })
        if (!demo) {
            val svc = serviceRunning()
            l.add(HItem("Arka plan servisi", svc, if (svc) "Çalışıyor" else "Çalışmıyor: bağlan'a bas") { connect() })
        }
        l.add(HItem(if (demo) "Demo cihazı" else "ESP32 bağlantısı", st.connected,
            if (st.connected) "Bağlı" else if (st.scanning) "Aranıyor…" else "Bağlı değil") { connect() })
        if (st.connected) {
            val known = st.lock != LockEstimate.UNKNOWN
            l.add(HItem("Kilit durumu", known, if (known) lockText() else "Bilinmiyor: otomasyon çalışmaz, Ana sayfadan elle ayarla") { showTab(0) })
            l.add(HItem("Yakınlık otomasyonu", st.auto, if (st.auto) "Açık" else "Kapalı") { showTab(1) })
            if (!st.ext) l.add(HItem("ESP32 yazılımı", false, "Eski (${st.firmware}): yeni ayarlar çalışmaz, güncelle") { showTab(5) })
            else l.add(HItem("ESP32 yazılımı", true, st.firmware, null))
        }
        return l
    }

    // ── Uygulama içinden ESP32 yazılım güncelleme ──
    private var otaUri: Uri? = null
    private var otaName = ""
    private var otaRunning = false
    private var otaProgress = 0
    private var otaMsg = ""
    private var otaUploader: OtaUploader? = null

    private fun pickOtaFile() {
        if (otaRunning) return
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try { startActivityForResult(i, 61) } catch (_: Exception) { toast("Dosya seçici açılamadı.") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 61 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        var name = "dosya"
        var size = -1L
        try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0) name = c.getString(ni) ?: name
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (_: Exception) {}
        val magic = try { contentResolver.openInputStream(uri)?.use { it.read() } ?: -1 } catch (_: Exception) { -1 }
        otaUri = null
        otaProgress = 0
        otaMsg = when {
            magic != 0xE9 -> "Bu dosya bir ESP32 yazılımı gibi görünmüyor. Arduino IDE ▸ Sketch ▸ Export Compiled Binary ile oluşan .ino.bin dosyasını seç."
            size in 1 until 200_000L -> "Dosya çok küçük (${size / 1024} KB). bootloader ya da partitions değil, .ino.bin dosyasını seç."
            else -> { otaUri = uri; otaName = name; "Hazır: $name (${if (size > 0) size / 1024 else 0} KB)" }
        }
        refresh()
    }

    private fun startInAppOta(wifiPass: String, otaPass: String) {
        if (otaRunning) return
        if (demo) { toast("Demo modunda gerçek yazılım güncellemesi yapılmaz."); return }
        val uri = otaUri ?: run { toast("Önce .bin dosyasını seç."); return }
        if (Build.VERSION.SDK_INT < 29) { toast("Uygulamadan güncelleme Android 10+ gerektirir. Aşağıdaki elle yöntemi kullan."); return }
        if (wifiPass.length < 8 || otaPass.isEmpty()) { toast("Wi-Fi şifresini (en az 8) ve OTA şifresini gir."); return }
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(perm), 53)
            toast("Wi-Fi izni ver, sonra güncellemeyi tekrar başlat.")
            return
        }
        if (!st.connected && !st.wifi) { toast("Önce Bluetooth ile bağlan; ESP32'nin Wi-Fi'sini açmam gerekiyor."); connect(); return }
        prefs.edit().putString("otaWifiPass", wifiPass).putString("otaPass", otaPass).apply()
        otaRunning = true
        otaProgress = 0
        otaMsg = "ESP32 Wi-Fi'si açılıyor…"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (st.connected) send("wifi_surekli")
        refresh()
        window.decorView.postDelayed({
            if (!otaRunning) return@postDelayed
            val up = OtaUploader(this) { p, msg, done, ok ->
                if (p != null) otaProgress = p
                otaMsg = msg
                if (done) {
                    otaRunning = false
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    if (ok) otaUri = null
                    toast(msg)
                }
                refresh()
            }
            otaUploader = up
            up.start(uri, "Linea_", wifiPass, otaPass)
        }, if (st.wifi) 300L else 3500L)
    }

    private fun cancelOta() {
        if (!otaRunning) return
        otaUploader?.cancel()
        otaRunning = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        otaMsg = "İptal edildi."
        refresh()
    }

    private fun textField(hint: String, value: String, secret: Boolean): EditText = EditText(this).apply {
        setText(value)
        setHint(hint)
        textSize = 15f
        typeface = fMed
        setTextColor(p.ink)
        setHintTextColor(p.faint)
        inputType = InputType.TYPE_CLASS_TEXT or (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        setSingleLine(true)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = rounded(p.bg, 14, p.line)
    }

    // ── Yürüyüş testi ──
    private class WalkState {
        var running = false
        var ended = false
        var startMs = 0L
        val t = ArrayList<Long>()
        val v = ArrayList<Int>()
        var lostAt = -1L
        var lostRssi = 0
    }
    private var walk = WalkState()

    private fun walkFeed(connected: Boolean, rssi: Int) {
        val w = walk
        if (!w.running) return
        val now = System.currentTimeMillis() - w.startMs
        if (connected && rssi != 0) {
            w.t.add(now)
            w.v.add(rssi)
        } else if (!connected && w.v.isNotEmpty()) {
            val last = w.v.takeLast(3).sorted()
            w.lostAt = now
            w.lostRssi = last[last.size / 2]
            endWalk("Bağlantı koptu: test bitti")
        }
    }

    private fun endWalk(msg: String) {
        walk.running = false
        walk.ended = true
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        vibrateLock(false, force = true)
        toast(msg)
        refresh()
    }

    private fun toggleWalk() {
        if (walk.running) { endWalk("Test durduruldu"); return }
        if (!st.connected) { toast("Önce Linea_ cihazına bağlan."); connect(); return }
        walk = WalkState().apply { running = true; startMs = System.currentTimeMillis() }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        toast("Test başladı: arabadan yürüyerek uzaklaş.")
        refresh()
    }

    /** (yakın, uzak) eşik önerisi; yeterli veri yoksa null. */
    private fun walkSuggest(): Pair<Int, Int>? {
        val w = walk
        if (w.v.size < 8) return null
        val first = w.v.take(5).sorted()[2]
        val nearS = (first - 5).coerceIn(-90, -35)
        val minV = w.v.minOrNull() ?: return null
        val farRaw = if (w.lostAt >= 0) w.lostRssi + 6 else minV + 4
        val farS = minOf(farRaw, nearS - 12).coerceIn(-100, -50)
        return nearS to farS
    }

    private fun walkSummary(): String {
        val w = walk
        val sug = walkSuggest()
        return when {
            w.running -> "Ölçülüyor… ${(System.currentTimeMillis() - w.startMs) / 1000} sn · son ${w.v.lastOrNull() ?: 0} dBm"
            w.ended && w.lostAt >= 0 && sug != null ->
                "Bağlantı ${w.lostRssi} dBm'de koptu (${w.lostAt / 1000} sn). Önerilen: yakın ${sug.first}, uzak ${sug.second} dBm."
            w.ended && sug != null ->
                "Test durduruldu. En zayıf ${w.v.minOrNull()} dBm. Önerilen: yakın ${sug.first}, uzak ${sug.second} dBm."
            w.ended -> "Yeterli ölçüm toplanamadı. Biraz daha yürüyerek tekrar dene."
            else -> "Hazır. Araca bağlıyken başlat, sonra arabadan yürüyerek uzaklaş."
        }
    }

    private fun applyWalkSuggestion() {
        val sug = walkSuggest() ?: return
        nearInput.setText(sug.first.toString())
        farInput.setText(sug.second.toString())
        toast("Eşikler alanlara yazıldı. Aşağıdan gönder'e bas.")
    }

    // ── Tahmini mesafe ──
    private fun rssi1m(): Int = prefs.getInt("rssi1m", -62)
    private fun metersFor(r: Int): Double = Math.pow(10.0, (rssi1m() - r) / 25.0)
    private fun metersText(r: Int): String {
        if (r == 0) return ""
        val m = metersFor(r)
        return when {
            m < 1.0 -> "<1 m"
            m < 10.0 -> String.format(Locale.getDefault(), "~%.1f m", m)
            m <= 30.0 -> "~${m.roundToInt()} m"
            else -> ">30 m"
        }
    }

    private fun sampleAverage(seconds: Int, done: (Int?) -> Unit) {
        if (measuring) return
        if (st.liveRssi == 0) { toast("Henüz sinyal ölçümü yok."); return }
        measuring = true
        val vals = ArrayList<Int>()
        val host = window.decorView
        var n = 0
        val step = object : Runnable {
            override fun run() {
                val r = st.liveRssi
                if (r != 0) vals.add(r)
                n++
                if (n < seconds) { host.postDelayed(this, 1000); return }
                measuring = false
                done(if (vals.isEmpty()) null else vals.average().roundToInt())
            }
        }
        host.postDelayed(step, 1000)
    }

    private fun calibrateOneMeter() {
        toast("Telefonu aracın 1 m yakınına koy, 5 sn ölçülüyor…")
        sampleAverage(5) { avg ->
            if (avg == null) toast("Ölçüm alınamadı.")
            else {
                prefs.edit().putInt("rssi1m", avg.coerceIn(-90, -30)).apply()
                toast("1 m sinyal değeri: $avg dBm")
                refresh()
            }
        }
    }

    // ── Sesli onay ──
    private fun playLockSound(open: Boolean, force: Boolean = false) {
        if (!force && !prefs.getBoolean("soundConfirm", true)) return
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
            tg.startTone(if (open) ToneGenerator.TONE_PROP_BEEP2 else ToneGenerator.TONE_PROP_BEEP, if (open) 260 else 120)
            window.decorView.postDelayed({ try { tg.release() } catch (_: Exception) {} }, 700)
        } catch (_: Exception) {}
    }

    // ── Titreşimle onay ──
    private fun vibrateLock(open: Boolean, force: Boolean = false) {
        if (!force && !prefs.getBoolean("vibConfirm", true)) return
        try {
            val vib = getSystemService(VIBRATOR_SERVICE) as Vibrator
            val pattern = if (open) longArrayOf(0, 60, 90, 60) else longArrayOf(0, 90)
            vib.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } catch (_: Exception) {}
    }

    /** 5 sn ortalama RSSI ölçüp eşik alanına yazar. */
    private fun measureThreshold(isNear: Boolean) {
        if (measuring) return
        if (st.liveRssi == 0) { toast("Henüz sinyal ölçümü yok."); return }
        measuring = true
        toast(if (isNear) "Aracın yanında sabit dur; 5 sn ölçülüyor…" else "Kilitlenmesini istediğin uzaklığa git, sabit dur; 5 sn ölçülüyor…")
        val vals = ArrayList<Int>()
        val host = window.decorView
        var n = 0
        val step = object : Runnable {
            override fun run() {
                val r = st.liveRssi
                if (r != 0) vals.add(r)
                n++
                if (n < 5) { host.postDelayed(this, 1000); return }
                measuring = false
                if (vals.isEmpty()) { toast("Ölçüm alınamadı."); return }
                val avg = vals.average().roundToInt()
                val t = if (isNear) (avg - 4).coerceIn(-90, -35) else (avg + 4).coerceIn(-100, -50)
                (if (isNear) nearInput else farInput).setText(t.toString())
                toast("Ortalama $avg dBm → eşik $t dBm. Kaydetmek için gönder'e bas.")
            }
        }
        host.postDelayed(step, 1000)
    }

    private fun hazardText(): String = when (st.hazardMode) {
        "FLASH" -> "Flaş atıyor"
        "BLINK", "SABIT" -> "Açık · yanıp sönüyor"
        else -> if (st.hazard) "Açık" else "Kapalı"
    }

    private fun setLabel(b: LinearLayout, s: String) { (b.tag as? TextView)?.text = s }

    private fun toggle(on: Boolean, color: Int, onChange: (Boolean) -> Boolean) = ToggleView(this, p, on, color, onChange)

    private fun numberField(value: String): EditText = EditText(this).apply {
        setText(value)
        textSize = 18f
        typeface = fBold
        setTextColor(p.ink)
        setHintTextColor(p.faint)
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
        setSingleLine(true)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = rounded(p.bg, 14, p.line)
    }

    private fun fieldBlock(title: String, edit: EditText): LinearLayout = vcol().apply {
        put(tv(title, 12.5f, p.muted, fMed))
        put(edit, top = 6)
    }

    private fun tile(iconRes: Int, color: Int, label: String, trailing: View?): TileRef {
        val t = card(14, 20)
        val top = hrow()
        val chip = iconChip(iconRes, color, 36)
        top.put(chip, w = dp(36), h = dp(36))
        top.put(View(this), w = 0, h = 1, weight = 1f)
        if (trailing != null) top.put(trailing, w = WRAP)
        t.put(top)
        t.put(tv(label, 12.5f, p.muted, fMed), top = 12)
        val v = t.put(tv("—", 21f, p.ink, fBold), top = 2)
        val s = t.put(tv("", 12f, p.faint), top = 2)
        return TileRef(t, v, s, chip)
    }

    private fun title(main: String, sub: String) {
        content.put(tv(main, 34f, p.ink, fBold), top = 6)
        content.put(tv(sub, 14f, p.muted), top = 2)
    }

    // ───────────────────────── metinler ─────────────────────────
    private fun levelFor(r: Int) = when {
        r == 0 -> 0
        r >= -60 -> 4
        r >= -72 -> 3
        r >= -85 -> 2
        else -> 1
    }

    private fun signalQuality(r: Int) = when {
        r == 0 -> "Sinyal bekleniyor"
        r >= -60 -> "Çok iyi · yakın"
        r >= -72 -> "İyi · kararlı"
        r >= -85 -> "Orta · mesafe artıyor"
        else -> "Zayıf · uzak ya da engelli"
    }

    private fun qualityShort(r: Int) = when {
        r == 0 -> "Sinyal yok"
        r >= -60 -> "Çok iyi"
        r >= -72 -> "İyi"
        r >= -85 -> "Orta"
        else -> "Zayıf"
    }

    private fun lockText(): String = when (st.lock) {
        LockEstimate.LOCKED -> "Kilitli"
        LockEstimate.OPEN -> "Açık"
        LockEstimate.UNKNOWN -> "Durum bilinmiyor"
    }

    private fun lockColor(): Int = when (st.lock) {
        LockEstimate.LOCKED -> p.ok
        LockEstimate.OPEN -> p.warn
        LockEstimate.UNKNOWN -> p.faint
    }

    private fun agoText(ts: Long): String {
        val m = (System.currentTimeMillis() - ts) / 60000
        return when {
            m < 1 -> "az önce"
            m < 60 -> "$m dk önce"
            m < 1440 -> "${m / 60} sa önce"
            else -> "${m / 1440} gün önce"
        }
    }

    /** "Son kilitlendi: 18:42 · 3 sa önce · otomatik" satırı ve rengi. */
    private fun lastLockLine(): Pair<String, Int> {
        val ds = st
        if (ds.lockEventAt == 0L || ds.lockEventState == LockEstimate.UNKNOWN) {
            return if (journal.lastTriggerTs != 0L) "Son tetikleme: ${fmtTs(journal.lastTriggerTs)}" to p.muted
            else "Henüz kilit olayı kaydı yok" to p.faint
        }
        val verb = if (ds.lockEventState == LockEstimate.OPEN) "açıldı" else "kilitlendi"
        val hhmm = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ds.lockEventAt))
        val how = if (ds.lockEventAuto) "otomatik" else "elle / uygulama"
        val old = System.currentTimeMillis() - ds.lockEventAt > 12 * 3600 * 1000L
        val text = "Son $verb: $hhmm · ${agoText(ds.lockEventAt)} · $how" + if (old) "\nBu bilgi eski; araçtaki gerçek durumu kontrol et." else ""
        return text to (if (old) p.warn else p.muted)
    }

    private val clockTick = object : Runnable {
        override fun run() {
            refresh()
            window.decorView.postDelayed(this, 30000)
        }
    }

    private fun demoObd(): ObdManager.Data {
        val t = System.currentTimeMillis() / 1000.0
        return ObdManager.Data().apply {
            connected = true; ecu = true; status = "Demo verisi"
            boost = 0.4 + 0.6 * Math.sin(t / 4)
            speed = (60 + 30 * Math.sin(t / 7)).toInt()
            rpm = (2200 + 700 * Math.sin(t / 5)).toInt()
            coolant = (88 + 4 * Math.sin(t / 30)).toInt()
            volt = 14.1 + 0.2 * Math.sin(t / 9)
            load = (35 + 15 * Math.sin(t / 6)).toInt()
            fuel = 62
        }
    }

    @SuppressLint("MissingPermission")
    private fun pickElm() {
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 52)
            return
        }
        val ad = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (ad == null || !ad.isEnabled) {
            AlertDialog.Builder(this)
                .setTitle("Bluetooth kapalı")
                .setMessage("OBDII adaptörünü seçmek için telefonun Bluetooth'unu aç.")
                .setNegativeButton("Kapat", null)
                .setPositiveButton("Bluetooth ayarları") { _, _ ->
                    try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (_: Exception) {}
                }
                .show()
            return
        }
        val list = try {
            ad.bondedDevices?.toList()?.sortedByDescending { (it.name ?: "").contains("OBD", true) } ?: emptyList()
        } catch (_: Exception) { emptyList() }
        if (list.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Eşleştirilmiş cihaz bulunamadı")
                .setMessage("Önce Android Bluetooth ayarlarından OBDII adaptörünü eşleştir (PIN genellikle 1234 veya 0000). Ardından buraya dönüp cihazı seç.")
                .setNegativeButton("Kapat", null)
                .setPositiveButton("Bluetooth ayarlarını aç") { _, _ ->
                    try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (_: Exception) {}
                }
                .show()
            return
        }
        val names = list.map { device ->
            val name = device.name ?: "Adsız cihaz"
            (if (name.contains("OBD", true)) "● " else "") + name + "\n" + device.address
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("OBDII cihazını seç")
            .setItems(names) { _, i ->
                val device = list[i]
                prefs.edit()
                    .putString("obdAddress", device.address)
                    .putString("obdName", device.name ?: device.address)
                    .putBoolean("obdEnabled", true)
                    .apply()
                ObdManager.start(this)
                refresh()
                toast("${device.name ?: "OBDII"} seçildi. ECU bağlantısı başlatılıyor.")
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    override fun onPause() {
        ObdManager.onUpdate = null
        window.decorView.removeCallbacks(clockTick)
        super.onPause()
    }

    private fun fmtTs(ts: Long): String =
        SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).format(Date(ts))

    private fun eventStyle(t: String): Pair<Int, Int> = when {
        t.contains("BAGAJ", true) -> R.drawable.ic_lock_open to p.warn
        t.contains("RÖLE DARBE", true) -> R.drawable.ic_bolt to p.accent
        t.contains("DÖRTLÜ", true) -> R.drawable.ic_hazard to p.warn
        t.contains("kesildi", true) || t.contains("durduruldu", true) || t.contains("devralındı", true) -> R.drawable.ic_bt to p.warn
        t.contains("Demo", true) -> R.drawable.ic_flask to p.demo
        t.contains("Wi-Fi", true) -> R.drawable.ic_wifi to p.muted
        t.contains("eşik", true) || t.contains("RSSI", true) || t.contains("otomasyon", true) -> R.drawable.ic_radar to p.muted
        t.contains("bağlan", true) || t.contains("başlat", true) -> R.drawable.ic_bt to p.ok
        else -> R.drawable.ic_list to p.muted
    }

    // ───────────────────────── iskelet: üst çubuk, demo bandı, alt gezinme ─────────────────────────
    private fun renderShell() {
        shellBinders.clear()
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(p.blend(p.bg, p.accent, if (p.dark) 0.20f else 0.10f), p.bg, p.bg)
            )
        }

        val bar = hrow().apply { setPadding(dp(20), dp(12), dp(20), dp(10)) }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.ic_linea_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) { outline.setOval(0, 0, view.width, view.height) }
            }
            clipToOutline = true
        }
        bar.put(logo, w = dp(38), h = dp(38))
        val names = vcol()
        names.put(tv("Fiat TJET", 16f, p.ink, fBold))
        names.put(tv("Linea Smart Access", 12f, p.muted), top = 1)
        bar.put(names, w = 0, weight = 1f, left = 12)
        val connSlot = slot()
        bar.put(connSlot, w = WRAP)
        bindShell { connSlot.show(connPill()) }

        val banner = hrow().apply {
            setPadding(dp(20), dp(9), dp(14), dp(9))
            setBackgroundColor(p.alpha(p.demo, 38))
        }
        banner.put(icon(R.drawable.ic_flask, p.demo), w = dp(18), h = dp(18), right = 10)
        banner.put(tv("Demo modu · komutlar ESP32'ye gönderilmez", 13f, p.ink, fMed), w = 0, weight = 1f)
        val close = tv("Kapat", 13f, p.demo, fBold).apply {
            setPadding(dp(10), dp(6), dp(6), dp(6))
            setOnClickListener { setDemo(false) }
        }
        banner.put(close, w = WRAP)
        bindShell { banner.visibility = if (demo) View.VISIBLE else View.GONE }

        scroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
        }
        content = vcol().apply { setPadding(dp(20), dp(6), dp(20), dp(28)) }
        scroll.addView(content, ViewGroup.LayoutParams(MATCH, WRAP))

        navWrap = vcol().apply { setPadding(dp(16), dp(6), dp(16), dp(10)) }
        navRow = hrow().apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = rounded(p.surface2, 36, p.line)
            elevation = px(10)
        }
        navWrap.put(navRow)

        root.put(bar)
        root.put(banner)
        root.put(scroll, h = 0, weight = 1f)
        root.put(navWrap)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            root.setPadding(bars.left, bars.top, bars.right, ime.bottom)
            navWrap.setPadding(dp(16), dp(6), dp(16), dp(10) + (if (ime.bottom > 0) 0 else bars.bottom))
            insets
        }
        setContentView(root)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val ic = WindowCompat.getInsetsController(window, window.decorView)
        ic.isAppearanceLightStatusBars = !p.dark
        ic.isAppearanceLightNavigationBars = !p.dark
        ViewCompat.requestApplyInsets(root)
    }

    private fun connPill(): View {
        val (label, color) = when {
            st.connected -> "Bağlı" to p.ok
            st.scanning -> "Aranıyor" to p.warn
            else -> "Bağlı değil" to p.faint
        }
        return pill(label, color).apply {
            setOnClickListener { if (!st.connected && !st.scanning) connect() }
        }
    }

    private fun buildNav() {
        navRow.removeAllViews()
        val items = listOf(
            Triple("Ana sayfa", R.drawable.ic_home, 0),
            Triple("Radar", R.drawable.ic_radar, 1),
            Triple("Sistem", R.drawable.ic_tune, 2),
            Triple("Aktivite", R.drawable.ic_list, 3),
            Triple("OBD2", R.drawable.ic_tune, 4),
            Triple("Ayarlar", R.drawable.ic_settings, 5)
        )
        items.forEach { (name, ic, idx) ->
            val sel = idx == tab
            val item = hrow().apply {
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(12), dp(10), dp(12))
                background = if (sel) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(p.accent, p.accentDeep)).apply { cornerRadius = px(26) } else null
                setOnClickListener { if (idx != tab) showTab(idx) }
            }
            item.put(icon(ic, if (sel) Color.WHITE else p.muted), w = dp(22), h = dp(22))
            if (sel) item.put(tv(name, 13.5f, Color.WHITE, fBold), w = WRAP, left = 8)
            navRow.put(item, w = 0, weight = if (sel) 2.4f else 1f)
        }
    }

    private fun showTab(i: Int) {
        tab = i
        binders.clear()
        hazAnim?.cancel()
        hazAnim = null
        hazShown = ""
        content.removeAllViews()
        buildNav()
        when (i) {
            0 -> screenHome()
            1 -> screenRadar()
            2 -> screenSystem()
            3 -> screenActivity()
            4 -> screenObd()
            else -> screenSettings()
        }
        refresh()
        scroll.scrollTo(0, 0)
        if (introPending && i == 0) {
            introPending = false
            playIntro()
        } else {
            content.alpha = 0f
            content.animate().alpha(1f).setDuration(180L).start()
        }
    }

    /** Açılış: ana sayfa öğeleri sırayla yukarı kayarak belirir, kilit halkası bir kez dolup boşalır. */
    private fun playIntro() {
        content.alpha = 1f
        val ip = DecelerateInterpolator()
        for (k in 0 until content.childCount) {
            val v = content.getChildAt(k)
            v.alpha = 0f
            v.translationY = px(26)
            v.scaleX = 0.97f
            v.scaleY = 0.97f
            v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setStartDelay(80L + k * 70L).setDuration(420L).setInterpolator(ip).start()
        }
        homeDial?.playIntro()
    }

    // ───────────────────────── ANA SAYFA ─────────────────────────
    private fun screenHome() {
        val c = content
        c.put(tv("Merhaba Eyüpcan,", 34f, p.ink, fBold), top = 6)
        val sub = c.put(tv("", 14f, p.muted), top = 2)
        bind {
            sub.text = when {
                st.connected -> "Araç ile bağlantı aktif"
                st.scanning -> "Linea_ cihazı aranıyor…"
                else -> "Araçla bağlantı kurulmadı"
            }
        }

        // Araç görseli
        val hero = FrameLayout(this).apply { background = rounded(p.surface, 34); clipToOutline = true }
        hero.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.linea_hero)
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = "Kırmızı Fiat Linea"
            },
            FrameLayout.LayoutParams(MATCH, MATCH)
        )
        hero.addView(
            View(this).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.argb(90, 0, 0, 0), Color.argb(0, 0, 0, 0), Color.argb(235, 6, 8, 12))
                )
            },
            FrameLayout.LayoutParams(MATCH, MATCH)
        )
        val hazGlow = View(this).apply { setBackgroundColor(p.alpha(p.warn, 95)); alpha = 0f }
        hero.addView(hazGlow, FrameLayout.LayoutParams(MATCH, MATCH))
        val liveSlot = slot()
        hero.addView(
            liveSlot,
            FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START).apply { setMargins(dp(14), dp(14), 0, 0) }
        )
        bind {
            val r = st.liveRssi
            liveSlot.show(pill(if (r == 0) "Sinyal yok" else "$r dBm", if (r == 0) p.faint else if (levelFor(r) >= 3) p.ok else p.warn, onImage = true))
        }
        val vehicleFlags = vcol().apply { gravity = Gravity.END }
        hero.addView(
            vehicleFlags,
            FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(14), dp(14), 0)
            }
        )
        bind {
            vehicleFlags.removeAllViews()
            vehicleFlags.put(pill(if (st.hazard) "Dörtlü açık" else "Dörtlü kapalı", if (st.hazard) p.warn else p.faint, onImage = true))
            vehicleFlags.put(pill(if (st.wifi) "Wi-Fi açık" else "Wi-Fi kapalı", if (st.wifi) p.ok else p.faint, onImage = true), top = 5)
            vehicleFlags.put(pill("Bagaj · durum bilinmiyor", p.faint, onImage = true), top = 5)
        }
        val overlay = hrow(Gravity.BOTTOM).apply { setPadding(dp(18), dp(18), dp(18), dp(18)) }
        val names = vcol()
        names.put(tv("Fiat Linea", 26f, Color.WHITE, fBold))
        names.put(tv("2009 Emotion · 1.4 T-Jet · 150 HP", 13f, Color.argb(210, 255, 255, 255)), top = 2)
        overlay.put(names, w = 0, weight = 1f)
        val lockSlot = slot()
        overlay.put(lockSlot, w = WRAP)
        bind { lockSlot.show(pill(lockText(), lockColor(), onImage = true)) }
        hero.addView(overlay, FrameLayout.LayoutParams(MATCH, MATCH))
        c.put(hero, h = dp(212), top = 18)

        // Bağlantı satırı
        val conn = card(16, 20)
        val crow = hrow()
        crow.put(iconChip(R.drawable.ic_bt, p.accent, 40), w = dp(40), h = dp(40))
        val ctxt = vcol()
        val ct = ctxt.put(tv("", 15f, p.ink, fMed))
        val cs = ctxt.put(tv("", 12.5f, p.muted), top = 1)
        crow.put(ctxt, w = 0, weight = 1f, left = 12, right = 8)
        val cb = button("Bağlan", BtnStyle.PRIMARY, padH = 18, h = 40) { if (st.connected) disconnect() else connect() }
        crow.put(cb, w = WRAP, h = WRAP)
        conn.put(crow)
        c.put(conn, top = 14)
        bind {
            ct.text = when { st.connected -> "Linea_ bağlı"; st.scanning -> "Cihaz aranıyor…"; else -> "Bağlı değil" }
            cs.text = if (st.message.isNotBlank()) st.message else "Bluetooth LE · Linea_"
            setLabel(cb, if (st.connected) "Kes" else "Bağlan")
        }

        // Araç verisi (ELM327)
        if (demo || prefs.getBoolean("obdEnabled", false)) {
            val oc = card(16, 22)
            val ohead = hrow()
            ohead.put(tv("Araç verisi", 17f, p.ink, fBold), w = 0, weight = 1f)
            val ost = tv("", 12.5f, p.muted)
            ohead.put(ost, w = WRAP)
            oc.put(ohead)
            val g1 = hrow(Gravity.TOP)
            val g2 = hrow(Gravity.TOP)
            fun cell(parent: LinearLayout, label: String, first: Boolean): TextView {
                val col = vcol()
                val v = col.put(tv("—", 22f, p.ink, fBold))
                col.put(tv(label, 12f, p.muted), top = 1)
                parent.put(col, w = 0, weight = 1f, left = if (first) 0 else 8)
                return v
            }
            val vTemp = cell(g1, "Su sıcaklığı °C", true)
            val vRpm = cell(g1, "Devir rpm", false)
            val vBoost = cell(g1, "Turbo bar", false)
            val vSpeed = cell(g2, "Hız km/h", true)
            val vVolt = cell(g2, "Akü V", false)
            val vLoad = cell(g2, "Motor yükü %", false)
            oc.put(g1, top = 12)
            oc.put(g2, top = 12)
            val tempAlert = oc.put(tv("", 13f, p.warn, fMed).apply { setLineSpacing(0f, 1.1f) }, top = 12)
            c.put(oc, top = 14)
            bind {
                val d = if (demo) demoObd() else ObdManager.data
                val snapshot = if (demo) null else ObdManager.lastGood
                ost.text = when {
                    demo || d.ecu -> d.status
                    snapshot != null -> "Son sağlıklı veri · ${agoText(snapshot.timestamp)}"
                    else -> d.status
                }
                ost.setTextColor(if (d.connected && d.ecu) p.ok else p.muted)
                val speed = d.speed.takeIf { it >= 0 } ?: snapshot?.speed ?: -1
                val rpm = d.rpm.takeIf { it >= 0 } ?: snapshot?.rpm ?: -1
                val coolant = d.coolant.takeIf { it in 0..200 } ?: snapshot?.coolant ?: -999
                val volt = d.volt.takeIf { it in 5.0..20.0 } ?: snapshot?.volt ?: -1.0
                val load = d.load.takeIf { it >= 0 } ?: snapshot?.load ?: -1
                val boost = d.boost.takeIf { it.isFinite() } ?: snapshot?.boost ?: Double.NaN
                vSpeed.text = if (speed >= 0) speed.toString() else "—"
                vRpm.text = if (rpm >= 0) rpm.toString() else "—"
                vTemp.text = if (coolant > -900) coolant.toString() else "—"
                vVolt.text = if (volt > 0) String.format(Locale.getDefault(), "%.1f", volt) else "—"
                vLoad.text = if (load >= 0) load.toString() else "—"
                vBoost.text = if (!boost.isNaN()) String.format(Locale.getDefault(), "%.2f", boost) else "—"
                tempAlert.visibility = if (coolant >= 105) View.VISIBLE else View.GONE
                tempAlert.text = if (d.ecu && d.coolant >= 105) "SICAKLIK TEHLİKESİ · Motor suyu $coolant°C" else
                    "Son ölçümde sıcaklık tehlikesi · Motor suyu $coolant°C (${agoText(snapshot?.timestamp ?: 0L)})"
            }
        }

        // Merkezi kilit: basılı tutarak onay
        val lock = card(22, 30).apply { gravity = Gravity.CENTER_HORIZONTAL }
        lock.put(tv("Merkezi kilit", 13f, p.muted, fMed), w = WRAP)
        val dial = HoldLockButton(
            this, p, if (demo) p.demo else p.accent,
            { send("toggle") },
            { toast("Komut göndermek için düğmeyi basılı tut") }
        )
        dial.contentDescription = "Merkezi kilit. Komut göndermek için basılı tut."
        dial.holdMs = prefs.getInt("holdMs", 900)
        homeDial = dial
        lock.put(dial, w = dp(184), h = dp(184), top = 10)
        val lockState = lock.put(tv("", 24f, p.ink, fBold), w = WRAP, top = 6)
        val lockHint = lock.put(tv("", 13f, p.muted), w = WRAP, top = 4)
        lock.put(tv("Kilit durumunu elle ayarla", 12.5f, p.muted, fMed), w = WRAP, top = 16)
        val lockSeg = segmented(listOf("Kilitli", "Açık", "Bilinmiyor")) { i ->
            send(when (i) { 0 -> "lock_set:locked"; 1 -> "lock_set:open"; else -> "lock_set:unknown" })
        }
        lock.put(lockSeg.root, top = 8)
        lock.put(
            tv("Röle çalışmaz; yalnızca kilit tahminini aracın gerçek durumuyla eşitler (ESP32 yazılımı 8.3).", 12f, p.faint)
                .apply { gravity = Gravity.CENTER },
            top = 6
        )
        lock.put(divider(), top = 14, bottom = 12)
        val lastTrig = lock.put(tv("", 12.5f, p.muted).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.12f) }, w = MATCH)
        lock.put(
            tv("Araçtan geri bildirim alınmaz; kilit durumu yazılımsal bir tahmindir.", 12f, p.warn).apply { gravity = Gravity.CENTER },
            top = 6
        )
        c.put(lock, top = 14)
        bind {
            dial.open = st.lock == LockEstimate.OPEN
            dial.active = st.connected
            lockSeg.select(when (st.lock) { LockEstimate.LOCKED -> 0; LockEstimate.OPEN -> 1; LockEstimate.UNKNOWN -> 2 })
            lockState.text = lockText()
            lockHint.text = when {
                demo -> "Demo: komut ESP32'ye gönderilmez"
                st.connected -> "Açmak / kilitlemek için 1 sn basılı tut"
                else -> "Önce cihaza bağlan"
            }
            val (llText, llColor) = lastLockLine()
            lastTrig.text = llText
            lastTrig.setTextColor(llColor)
        }

        // Hızlı durum / kontrol kutuları
        val bars = SignalBars(this, p)
        val signal = tile(R.drawable.ic_radar, p.accent, "Sinyal", bars)
        val autoT = toggle(false, p.ok) { v -> send(if (v) "auto_on" else "auto_off") }
        val auto = tile(R.drawable.ic_radar, p.ok, "Yakınlık otomasyonu", autoT)
        auto.sub.text = "ESP32 üzerinde çalışır"
        val hazT = toggle(false, p.warn) { toast("Dörtlü için basılı tut"); false }
        val haz = tile(R.drawable.ic_hazard, p.warn, "Dörtlü flaşör", hazT)
        haz.sub.text = "Basılı tut · aç / bırak"
        val wifiT = toggle(false, p.ok) { toast("Wi-Fi için basılı tut"); false }
        val wifi = tile(R.drawable.ic_wifi, p.muted, "Wi-Fi erişim noktası", wifiT)
        wifi.sub.text = "Basılı tut · 192.168.4.1"

        val quick = hrow()
        quick.put(holdBtn("Bagaj aç / kapa", BtnStyle.SECONDARY, 50) { send("trunk_open") }, w = 0, weight = 1f)
        quick.put(holdBtn("Arabamı bul", BtnStyle.SECONDARY, 50) { send("flash:3") }, w = 0, weight = 1f, left = 8)
        c.put(quick, top = 12)

        c.put(tv("Ek kontroller", 17f, p.ink, fBold), top = 20)
        val gpioRow = hrow()
        val gpio14Button = button("KORNA", BtnStyle.SECONDARY, h = 50) { send("gpio14_pulse") }
        val gpio13Button = button(st.gpio13Name, BtnStyle.SECONDARY, h = 50) { send("gpio13_pulse") }
        val gpio12Button = button(st.gpio12Name, BtnStyle.SECONDARY, h = 50) { send("gpio12_pulse") }
        gpioRow.put(gpio14Button, w = 0, weight = 1f)
        gpioRow.put(gpio13Button, w = 0, weight = 1f, left = 6)
        gpioRow.put(gpio12Button, w = 0, weight = 1f, left = 6)
        c.put(gpioRow, top = 10)
        bind {
            (gpio14Button.tag as? TextView)?.text = "KORNA"
            (gpio13Button.tag as? TextView)?.text = st.gpio13Name
            (gpio12Button.tag as? TextView)?.text = st.gpio12Name
            gpio14Button.isEnabled = st.connected
            gpio13Button.isEnabled = st.connected
            gpio12Button.isEnabled = st.connected
        }
        c.put(tv("Hızlı kontroller", 17f, p.ink, fBold), top = 24)
        signal.root.setOnClickListener { showTab(1) }
        auto.root.setOnClickListener { autoT.performClick() }
        holdTile(haz, hazT) { send(if (st.hazard) "hazard_off" else "hazard_on") }
        holdTile(wifi, wifiT) { send(if (st.wifi) "wifi_off" else "wifi_on") }
        val r1 = hrow(Gravity.TOP)
        r1.put(signal.root, w = 0, h = MATCH, weight = 1f)
        r1.put(auto.root, w = 0, h = MATCH, weight = 1f, left = 10)
        c.put(r1, top = 12)
        val r2 = hrow(Gravity.TOP)
        r2.put(haz.root, w = 0, h = MATCH, weight = 1f)
        r2.put(wifi.root, w = 0, h = MATCH, weight = 1f, left = 10)
        c.put(r2, top = 10)

        bind {
            val r = st.liveRssi
            bars.level = levelFor(r)
            signal.value.text = if (r == 0) "—" else "$r dBm"
            signal.sub.text = qualityShort(r) + (if (r != 0) " · " + metersText(r) else "")
            autoT.setOn(st.auto)
            auto.value.text = if (st.auto) "Açık" else "Kapalı"
            hazT.setOn(st.hazard)
            haz.value.text = hazardText()
            updateHazardVisual(haz.chip, hazGlow)
            haz.value.setTextColor(if (st.hazard) p.warn else p.ink)
            wifiT.setOn(st.wifi)
            wifi.value.text = if (st.wifi) "Açık" else "Kapalı"
        }
        c.put(
            tv("Creator: eyupcansoydan", 11f, p.faint).apply { gravity = Gravity.END },
            top = 22
        )
    }

    // ───────────────────────── RADAR ─────────────────────────
    private fun screenRadar() {
        val c = content
        title("Yakınlık", "Telefon ile Linea_ arasındaki BLE sinyalini izle.")

        val rc = card(16, 28)
        val radar = RadarView(this, p)
        rc.put(radar, h = dp(264))
        val meter = hrow()
        val big = tv("—", 44f, p.ink, fLight)
        meter.put(big, w = WRAP)
        meter.put(tv("dBm", 16f, p.muted, fMed), w = WRAP, left = 6)
        meter.put(View(this), w = 0, h = 1, weight = 1f)
        val bars = SignalBars(this, p)
        val q = tv("", 13f, p.ink, fMed)
        val qcol = vcol().apply { gravity = Gravity.END }
        qcol.put(bars, w = WRAP)
        qcol.put(q, w = WRAP, top = 4)
        meter.put(qcol, w = WRAP)
        rc.put(meter, top = 6)
        c.put(rc, top = 18)
        bind {
            val r = st.liveRssi
            radar.setSignal(r, st.connected, st.near, st.far)
            big.text = if (r == 0) "—" else "$r"
            bars.level = levelFor(r)
            q.text = signalQuality(r) + (if (r != 0) " · " + metersText(r) else "")
        }

        val sc = card(16, 22)
        sc.put(tv("Son 60 ölçüm", 13f, p.muted, fMed))
        val spark = Sparkline(this, p)
        sc.put(spark, h = dp(132), top = 10)
        c.put(sc, top = 12)
        bind { spark.setData(st.samples.toList(), st.near, st.far) }

        if (demo) c.put(demoSliderCard(), top = 12)

        val wk = card(18, 22)
        wk.put(tv("Yürüyüş testi", 17f, p.ink, fBold))
        wk.put(
            tv("Başlat'a bas ve arabadan yürüyerek uzaklaş. Bağlantı koptuğu anda test biter, grafik çizilir ve eşikler önerilir.", 13f, p.muted)
                .apply { setLineSpacing(0f, 1.15f) },
            top = 4
        )
        val chart = WalkChart(this, p)
        wk.put(chart, h = dp(150), top = 12)
        val wInfo = wk.put(tv("", 13.5f, p.ink, fMed).apply { setLineSpacing(0f, 1.12f) }, top = 10)
        val wBtn = button("Testi başlat", BtnStyle.PRIMARY) { toggleWalk() }
        wk.put(wBtn, top = 12)
        val wApply = button("Önerilen eşikleri alanlara yaz", h = 44) { applyWalkSuggestion() }
        wk.put(wApply, top = 8)
        wk.put(button("1 metre kalibrasyonu (5 sn)", h = 44) { calibrateOneMeter() }, top = 8)
        wk.put(
            tv("Mesafe tahmini (~m) sinyalden hesaplanır ve yaklaşıktır. Telefonu aracın 1 m yakınına koyup kalibre edersen daha iyi olur.", 12f, p.faint)
                .apply { setLineSpacing(0f, 1.12f) },
            top = 10
        )
        c.put(wk, top = 12)
        bind {
            chart.setData(walk.t.toList(), walk.v.toList(), walk.lostAt, st.near, st.far)
            setLabel(wBtn, if (walk.running) "Testi durdur" else "Testi başlat")
            wInfo.text = walkSummary()
            wApply.visibility = if (walk.ended && walkSuggest() != null) View.VISIBLE else View.GONE
        }

        val cal = card(18, 22)
        cal.put(tv("Eşik kalibrasyonu", 17f, p.ink, fBold))
        cal.put(
            tv("Önerilen başlangıç: yakın −65 dBm, uzak −82 dBm. Eşikleri araç başında test etmeden otomasyonu açma.", 13f, p.muted)
                .apply { setLineSpacing(0f, 1.15f) },
            top = 4
        )
        nearInput = numberField(st.near.toString())
        farInput = numberField(st.far.toString())
        val fields = hrow(Gravity.TOP)
        fields.put(fieldBlock("Yakınlaşma eşiği (dBm)", nearInput), w = 0, weight = 1f)
        fields.put(fieldBlock("Uzaklaşma eşiği (dBm)", farInput), w = 0, weight = 1f, left = 10)
        cal.put(fields, top = 14)
        val cap = hrow()
        cap.put(button("Yakını ölç · 5 sn", h = 42) { measureThreshold(true) }, w = 0, weight = 1f)
        cap.put(button("Uzağı ölç · 5 sn", h = 42) { measureThreshold(false) }, w = 0, weight = 1f, left = 10)
        cal.put(cap, top = 10)
        cal.put(button(if (demo) "Demo cihazına gönder" else "ESP32'ye gönder", BtnStyle.PRIMARY) { saveThresholds() }, top = 10)
        c.put(cal, top = 12)

        val ac = card(18, 22)
        val arow = hrow()
        val acol = vcol()
        acol.put(tv("Yakınlık otomasyonu", 17f, p.ink, fBold))
        val av = acol.put(tv("", 13f, p.muted), top = 2)
        arow.put(acol, w = 0, weight = 1f)
        val at = toggle(false, p.ok) { v -> send(if (v) "auto_on" else "auto_off") }
        arow.put(at, w = WRAP)
        ac.put(arow)
        val zoneTv = ac.put(tv("", 14f, p.ink, fMed), top = 12)
        val nextTv = ac.put(tv("", 12.5f, p.muted).apply { setLineSpacing(0f, 1.12f) }, top = 2)
        ac.put(divider(), top = 14, bottom = 12)
        ac.put(tv("Çalışma biçimi", 12.5f, p.muted, fMed))
        val modeSeg = segmented(listOf("İkisi", "Sadece aç", "Sadece kilitle")) { send("auto_mode:$it") }
        ac.put(modeSeg.root, top = 8)
        val cfV = stepper(
            ac, "Doğrulama sayısı", "Eşik art arda kaç ölçümde aşılmalı",
            { send("set_confirm:${(st.confirm - 1).coerceAtLeast(2)}") },
            { send("set_confirm:${(st.confirm + 1).coerceAtMost(10)}") }
        )
        val cdV = stepper(
            ac, "Bekleme süresi", "İki otomatik tetik arası",
            { send("set_cooldown:${(st.cooldown - 5).coerceAtLeast(3)}") },
            { send("set_cooldown:${(st.cooldown + 5).coerceAtMost(120)}") }
        )
        val fr = hrow()
        val fcol = vcol()
        fcol.put(tv("Otomatikte dörtlü flaş", 14f, p.ink, fMed))
        fcol.put(tv("Açılırken 1, kilitlenirken 2 flaş", 12f, p.faint), top = 1)
        fr.put(fcol, w = 0, weight = 1f)
        val afT = toggle(true, p.warn) { v -> send("auto_flash:${if (v) 1 else 0}") }
        fr.put(afT, w = WRAP)
        ac.put(fr, top = 14)
        ac.put(divider(), top = 14, bottom = 4)
        val awr = hrow()
        val awc = vcol()
        awc.put(tv("Bağlantı koparsa kilitle", 14f, p.ink, fMed))
        awc.put(tv("Uzaklaşırken sinyal eşiğe varmadan kopsa da kilitler", 12f, p.faint), top = 1)
        awr.put(awc, w = 0, weight = 1f, right = 8)
        val awT = toggle(true, p.ok) { v -> send("away_lock:${if (v) 1 else 0}") }
        awr.put(awT, w = WRAP)
        ac.put(awr, top = 10)
        val adV = stepper(
            ac, "Kopma gecikmesi", "Bağlantı koptuktan sonra kaç sn bekle",
            { send("away_delay:${(st.awayDelay - 1).coerceAtLeast(2)}") },
            { send("away_delay:${(st.awayDelay + 1).coerceAtMost(30)}") }
        )
        val llV = stepper(
            ac, "Telefon hiç gelmezse", "Bağlantı yoksa kaç dk sonra kilitle (0 = kapalı)",
            { send("lost_lock:${(st.lostLock - 5).coerceAtLeast(0)}") },
            { send("lost_lock:${(st.lostLock + 5).coerceAtMost(60)}") }
        )
        val extNote = ac.put(tv("Biçim, doğrulama, bekleme ve flaş ayarları ESP32 yazılımı 8.3 gerektirir.", 12f, p.warn), top = 12)
        c.put(ac, top = 12)
        bind {
            at.setOn(st.auto)
            av.text = if (st.auto) "Açık" else "Kapalı"
            val r = st.liveRssi
            zoneTv.text = when {
                r == 0 -> "Sinyal bekleniyor"
                r >= st.near -> "Yakın bölgedesin"
                r <= st.far -> "Uzak bölgedesin"
                else -> "Orta bölgedesin"
            }
            nextTv.text = when {
                !st.auto -> "Otomasyon kapalı. Açıkken eşikler aşılınca kilit rölesi tetiklenir."
                st.lock == LockEstimate.UNKNOWN -> "Önce kilit durumunu belirle (Ana sayfa); bilinmeyen durumda otomasyon çalışmaz."
                st.lock == LockEstimate.LOCKED ->
                    if (st.autoMode == 2) "Kilitli · yaklaşınca açma kapalı."
                    else "Kilitli · ${st.near} dBm ve üstünde ${st.confirm} ölçüm sürerse açılacak."
                else ->
                    if (st.autoMode == 1) "Açık · uzaklaşınca kilitleme kapalı."
                    else "Açık · ${st.far} dBm ve altında ${st.confirm} ölçüm sürerse kilitlenecek."
            }
            modeSeg.select(st.autoMode.coerceIn(0, 2))
            cfV.text = st.confirm.toString()
            cdV.text = "${st.cooldown} sn"
            afT.setOn(st.autoFlash)
            awT.setOn(st.awayLock)
            adV.text = "${st.awayDelay} sn"
            llV.text = if (st.lostLock == 0) "Kapalı" else "${st.lostLock} dk"
            extNote.visibility = if (st.connected && !st.ext) View.VISIBLE else View.GONE
        }
    }

    private fun demoSliderCard(): LinearLayout {
        val d = card(18, 22).apply { background = rounded(p.surface, 22, p.alpha(p.demo, 150)) }
        d.put(tv("Demo · sinyal simülasyonu", 17f, p.ink, fBold))
        val vt = d.put(tv("${engine.base} dBm", 22f, p.demo, fBold), top = 6)
        val sb = SeekBar(this).apply {
            max = 65
            progress = -35 - engine.base
            progressTintList = ColorStateList.valueOf(p.demo)
            thumbTintList = ColorStateList.valueOf(p.demo)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                    engine.base = -35 - value
                    vt.text = "${engine.base} dBm"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        d.put(sb, top = 6)
        val lbl = hrow()
        lbl.put(tv("Yakın", 12f, p.muted), w = 0, weight = 1f)
        lbl.put(tv("Uzak", 12f, p.muted), w = WRAP)
        d.put(lbl, top = 2)
        d.put(
            tv("Sürgüyü kaydırarak araca yaklaşıp uzaklaşmayı simüle et. Otomasyon açıksa eşikler aşılınca demo rölesi tetiklenir.", 13f, p.muted),
            top = 8
        )
        return d
    }

    // ───────────────────────── SİSTEM ─────────────────────────
    private fun screenSystem() {
        val c = content
        title("Sistem", "ESP32, Wi-Fi, otomasyon ve uygulama ayarları.")

        // Demo modu
        val dc = card(18, 24).apply { background = rounded(p.surface, 24, if (demo) p.demo else p.line) }
        val drow = hrow()
        drow.put(iconChip(R.drawable.ic_flask, p.demo, 40), w = dp(40), h = dp(40))
        val dcol = vcol()
        dcol.put(tv("Demo modu", 17f, p.ink, fBold))
        dcol.put(
            tv(if (demo) "Açık · sahte cihazla çalışıyor" else "Kapalı · komutlar gerçek ESP32'ye gider", 12.5f, if (demo) p.demo else p.muted),
            top = 1
        )
        drow.put(dcol, w = 0, weight = 1f, left = 12, right = 8)
        drow.put(toggle(demo, p.demo) { v -> setDemo(v); true }, w = WRAP)
        dc.put(drow)
        dc.put(
            tv(
                "Açıkken uygulama sahte bir Linea_ cihazıyla çalışır: hiçbir komut ESP32'ye gönderilmez; radar, durum ve geçmiş de demo verisidir. " +
                    "Kapalıyken tüm komutlar gerçek ESP32'ye gider.",
                13f, p.muted
            ).apply { setLineSpacing(0f, 1.15f) },
            top = 12
        )
        c.put(dc, top = 18)

        // Sağlık kontrolü
        val hl = card(18, 22)
        hl.put(tv("Sağlık kontrolü", 17f, p.ink, fBold))
        val hlSub = hl.put(tv("", 13f, p.muted), top = 2)
        val hlBox = vcol()
        hl.put(hlBox, top = 4)
        c.put(hl, top = 12)
        var hkKey = ""
        bind {
            val items = healthItems()
            val bad = items.count { !it.ok }
            hlSub.text = if (bad == 0) "Her şey yolunda" else "$bad şeye bakman gerekiyor"
            hlSub.setTextColor(if (bad == 0) p.ok else p.warn)
            val key = items.joinToString("|") { it.label + it.ok + it.detail }
            if (key != hkKey) {
                hkKey = key
                hlBox.removeAllViews()
                items.forEach { it0 ->
                    val r = hrow()
                    val col = vcol()
                    col.put(tv(it0.label, 14f, p.ink, fMed))
                    col.put(tv(it0.detail, 12.5f, if (it0.ok) p.muted else p.warn), top = 1)
                    r.put(col, w = 0, weight = 1f)
                    if (!it0.ok && it0.fix != null) {
                        r.put(tv("Düzelt", 13f, p.accent, fBold).apply {
                            setPadding(dp(12), dp(8), dp(4), dp(8))
                            setOnClickListener { it0.fix.invoke() }
                        }, w = WRAP)
                    }
                    r.put(
                        View(this).apply { background = oval(if (it0.ok) p.ok else p.warn) },
                        w = dp(10), h = dp(10), left = 8
                    )
                    hlBox.put(divider(), top = 10)
                    hlBox.put(r, top = 10)
                }
            }
        }

        // Cihaz durumu
        fun statRow(parent: LinearLayout, label: String, value: () -> Pair<String, Int>) {
            val r = hrow()
            r.put(tv(label, 14f, p.muted), w = 0, weight = 1f)
            val v = tv("", 14f, p.ink, fMed)
            r.put(v, w = WRAP)
            parent.put(divider(), top = 12)
            parent.put(r, top = 12)
            bind {
                val (t, col) = value()
                v.text = t
                v.setTextColor(col)
            }
        }
        fun onOff(on: Boolean, onColor: Int): Pair<String, Int> = if (on) "Açık" to onColor else "Kapalı" to p.faint

        val hc = card(18, 22)
        hc.put(tv("Cihaz durumu", 17f, p.ink, fBold))
        statRow(hc, "Bluetooth (BLE)") {
            when {
                st.connected -> "Bağlı" to p.ok
                st.scanning -> "Aranıyor" to p.warn
                else -> "Bağlı değil" to p.faint
            }
        }
        statRow(hc, "Wi-Fi erişim noktası") { onOff(st.wifi, p.ok) }
        statRow(hc, "Kilit rölesi") { if (st.relay) "Aktif" to p.warn else "Pasif" to p.faint }
        statRow(hc, "Kilit (tahmin)") { lockText() to lockColor() }
        statRow(hc, "Yakınlık otomasyonu") { onOff(st.auto, p.ok) }
        statRow(hc, "Dörtlü flaşör") { onOff(st.hazard, p.warn) }
        statRow(hc, "Çalışma süresi") { st.uptime to p.ink }
        statRow(hc, "Boş bellek") { st.heap to p.ink }
        statRow(hc, "Yazılım sürümü") { st.firmware to p.ink }
        c.put(hc, top = 12)

        // Çalışma profili
        val pc = card(18, 22)
        pc.put(tv("Çalışma profili", 17f, p.ink, fBold))
        pc.put(tv("Güvenli / servis profili otomasyonu kapatır; manuel BLE teşhisi korunur.", 13f, p.muted), top = 4)
        val seg = hrow().apply {
            background = rounded(p.surface2, 16)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val sNormal = tv("Normal", 14f, p.ink, fMed).apply { gravity = Gravity.CENTER; setPadding(0, dp(11), 0, dp(11)) }
        val sSafe = tv("Güvenli / servis", 14f, p.ink, fMed).apply { gravity = Gravity.CENTER; setPadding(0, dp(11), 0, dp(11)) }
        fun styleSeg() {
            sNormal.background = if (!serviceMode) rounded(p.accent, 12) else null
            sNormal.setTextColor(if (!serviceMode) Color.WHITE else p.muted)
            sSafe.background = if (serviceMode) rounded(p.accent, 12) else null
            sSafe.setTextColor(if (serviceMode) Color.WHITE else p.muted)
        }
        sNormal.setOnClickListener {
            serviceMode = false
            prefs.edit().putBoolean("serviceMode", false).apply()
            send("auto_on")
            styleSeg()
        }
        sSafe.setOnClickListener {
            serviceMode = true
            prefs.edit().putBoolean("serviceMode", true).apply()
            send("auto_off")
            toast("Güvenli mod: otomasyon kapatıldı")
            styleSeg()
        }
        seg.put(sNormal, w = 0, weight = 1f)
        seg.put(sSafe, w = 0, weight = 1f)
        styleSeg()
        pc.put(seg, top = 12)
        c.put(pc, top = 12)

        // Dörtlü flaşör (düğme mantığı: bir basış açar, bir basış daha bırakır)
        val hz = card(18, 22)
        hz.put(tv("Dörtlü flaşör", 17f, p.ink, fBold))
        val hzState = hz.put(tv("", 13f, p.muted), top = 2)
        val hr1 = hrow()
        hr1.put(holdBtn("Aç / bırak", BtnStyle.PRIMARY, 46) { send(if (st.hazard) "hazard_off" else "hazard_on") }, w = 0, weight = 1f)
        hr1.put(holdBtn("Test · 3 flaş", h = 46) { send("flash:3") }, w = 0, weight = 1f, left = 8)
        hz.put(hr1, top = 14)
        hz.put(tv("Araçta şu an dörtlü: (durumu eşitle)", 12.5f, p.muted, fMed), top = 16)
        val hr2 = hrow()
        hr2.put(button("Açık", h = 42) { send("hazard_set:on") }, w = 0, weight = 1f)
        hr2.put(button("Kapalı", h = 42) { send("hazard_set:off") }, w = 0, weight = 1f, left = 8)
        hz.put(hr2, top = 8)
        hz.put(
            tv("Röle, araçtaki düğmeye kısa basış gibi çalışır. Araçta düğmeyle açıp kapattıysan ya da ESP32 yeniden başladıysa " +
                "durum tahmini kayabilir: yukarıdan eşitle. 10 dk sonra kendiliğinden kapatılır. Yazılım 8.4 gerekir.",
                12f, p.faint).apply { setLineSpacing(0f, 1.12f) },
            top = 10
        )
        c.put(hz, top = 12)
        bind {
            hzState.text = "Şu an: " + hazardText()
        }

        // Wi-Fi
        val wc = card(18, 22)
        wc.put(tv("Wi-Fi erişim noktası", 17f, p.ink, fBold))
        fun staticRow(label: String, value: String) {
            val r = hrow()
            r.put(tv(label, 14f, p.muted), w = 0, weight = 1f)
            r.put(tv(value, 14f, p.ink, fMed), w = WRAP)
            wc.put(r, top = 12)
        }
        staticRow("Ağ adı (SSID)", "Linea_")
        staticRow("Panel", "http://192.168.4.1")
        val wr = hrow()
        wr.put(holdBtn("Aç", BtnStyle.PRIMARY, 44) { send("wifi_on") }, w = 0, weight = 1f)
        wr.put(holdBtn("Sürekli", h = 44) { send("wifi_surekli") }, w = 0, weight = 1f, left = 8)
        wr.put(holdBtn("Kapat", h = 44) { send("wifi_off") }, w = 0, weight = 1f, left = 8)
        wc.put(wr, top = 14)
        c.put(wc, top = 12)

        // Görünüm
        val lookC = card(18, 22)
        lookC.put(tv("Görünüm", 17f, p.ink, fBold))
        if (p.dark) {
            lookC.put(tv("Hazır temalar", 13f, p.muted, fMed), top = 14)
            val presets = listOf(
                Triple("Rosso Corsa", 0, 0),
                Triple("Gece Mavisi", 1, 2),
                Triple("Gün Batımı", 2, 3),
                Triple("Mor Gece", 3, 4),
                Triple("AMOLED Buz", 4, 1)
            )
            val chipsA = hrow()
            val chipsB = hrow()
            presets.forEachIndexed { i, (name, a, b) ->
                val on = p.accentIdx == a && p.bgIdx == b
                val chip = tv(name, 13f, if (on) Color.WHITE else p.ink, fMed).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(11), dp(8), dp(11))
                    background = if (on) rounded(Palette.accentColor(a, true), 20) else rounded(Palette.bgSwatch(b), 20, p.line)
                    setOnClickListener { applyLook(a, b) }
                }
                (if (i < 3) chipsA else chipsB).put(chip, w = 0, weight = 1f, left = if (i == 0 || i == 3) 0 else 8)
            }
            lookC.put(chipsA, top = 8)
            lookC.put(chipsB, top = 8)
        }
        lookC.put(tv("Vurgu rengi · ${Palette.ACCENT_NAMES[p.accentIdx]}", 13f, p.muted, fMed), top = 14)
        val accRow = hrow()
        for (i in Palette.ACCENT_NAMES.indices) {
            accRow.put(swatch(Palette.accentColor(i, p.dark), i == p.accentIdx) { applyLook(i, p.bgIdx) }, w = dp(40), h = dp(40), right = 12)
        }
        lookC.put(accRow, top = 10)
        if (p.dark) {
            lookC.put(tv("Arka plan · ${Palette.BG_NAMES[p.bgIdx]}", 13f, p.muted, fMed), top = 16)
            val bgRow = hrow()
            for (i in Palette.BG_NAMES.indices) {
                bgRow.put(swatch(Palette.bgSwatch(i), i == p.bgIdx) { applyLook(p.accentIdx, i) }, w = dp(40), h = dp(40), right = 12)
            }
            lookC.put(bgRow, top = 10)
        } else {
            lookC.put(tv("Arka plan stilleri koyu temada geçerlidir.", 12.5f, p.faint), top = 14)
        }
        c.put(lookC, top = 12)

        // Uygulama
        val ap = card(18, 22)
        ap.put(tv("Uygulama", 17f, p.ink, fBold))
        val trow = hrow()
        trow.put(tv("Açık tema", 14f, p.ink, fMed), w = 0, weight = 1f)
        trow.put(toggle(!p.dark, p.accent) { toggleTheme(); true }, w = WRAP)
        ap.put(trow, top = 14)
        ap.put(button("ESP32 durumunu yenile", h = 46) { send("status") }, top = 14)
        ap.put(
            button("ESP32'yi yeniden başlat", BtnStyle.DANGER, h = 46) {
                AlertDialog.Builder(this)
                    .setTitle("ESP32 yeniden başlatılsın mı?")
                    .setMessage("BLE bağlantısı kesilecek. Otomasyon rölesi tetiklenmez; cihaz yeniden başlayacaktır.")
                    .setNegativeButton("Vazgeç", null)
                    .setPositiveButton("Yeniden başlat") { _, _ -> send("restart") }
                    .show()
            },
            top = 10
        )
        c.put(ap, top = 12)

        // Destek raporu
        val sr = card(18, 22)
        sr.put(tv("Destek raporu", 17f, p.ink, fBold))
        sr.put(
            tv("Bir şey beklediğin gibi çalışmıyorsa, ayarlar, durum, sinyal özeti ve son 20 olayı tek metin olarak paylaş. " +
                "Raporda konum, kişisel bilgi ya da şifre yok.", 13f, p.muted).apply { setLineSpacing(0f, 1.15f) },
            top = 4
        )
        sr.put(button("Raporu paylaş", BtnStyle.PRIMARY, h = 46) { shareSupportReport() }, top = 12)
        c.put(sr, top = 12)

        // Güvenlik notu
        val safety = card(16, 18).apply { background = rounded(p.alpha(p.warn, 26), 18, p.alpha(p.warn, 90)) }
        safety.put(tv("Güvenlik notu", 14f, p.warn, fBold))
        safety.put(
            tv(
                "Araç gerçek kilit geri bildirimi sağlamıyor; kilit durumu yalnızca yazılımsal tahmindir. " +
                    "ESP32 GPIO'sunu araç tesisatına doğrudan bağlama; yalnızca uygun şekilde izole edilmiş kuru kontak röle kullan.",
                13f, p.ink
            ).apply { setLineSpacing(0f, 1.15f) },
            top = 4
        )
        c.put(safety, top = 12)

        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
        c.put(tv("Linea Smart Access · v$ver", 12f, p.faint).apply { gravity = Gravity.CENTER }, top = 18)
    }

    // ───────────────────────── OBD2 TEŞHİS ─────────────────────────
    private fun screenObd() {
        val c = content
        title("OBD2 Teşhis", "Motor verileri ve arıza takibi · Bluetooth OBDII")

        val connection = card(18, 22)
        val head = hrow()
        val info = vcol()
        info.put(tv("OBDII bağlantısı", 17f, p.ink, fBold))
        val deviceLine = info.put(tv("", 12.5f, p.muted), top = 3)
        head.put(info, w = 0, weight = 1f, right = 8)
        val enabledToggle = toggle(prefs.getBoolean("obdEnabled", false), p.ok) { v ->
            prefs.edit().putBoolean("obdEnabled", v).apply()
            ObdManager.start(this)
            if (v && prefs.getString("obdAddress", null) == null) toast("Önce OBDII cihazını seç.")
            true
        }
        head.put(enabledToggle, w = WRAP)
        connection.put(head)
        val statusLine = connection.put(tv("", 13f, p.muted), top = 12)
        connection.put(button("OBDII cihazını seç", BtnStyle.PRIMARY, h = 46) { pickElm() }, top = 12)
        connection.put(tv("OBDII adaptörünü önce Android Bluetooth ayarlarından eşleştir. Cihazı burada seç; bağlantı sırasında Torque gibi diğer OBD uygulamalarını kapat.", 12f, p.faint), top = 10)
        val muteRow = hrow()
        val muteCopy = vcol()
        muteCopy.put(tv("Sıcaklık uyarılarını sessize al", 13.5f, p.ink, fMed))
        muteCopy.put(tv("Uyarı görünür kalır, bildirim sesi kapanır", 12f, p.faint), top = 1)
        muteRow.put(muteCopy, w = 0, weight = 1f, right = 8)
        val muteToggle = toggle(prefs.getBoolean("tempAlertMuted", false), p.warn) { muted ->
            prefs.edit().putBoolean("tempAlertMuted", muted).apply()
            ObdManager.refreshTemperatureAlert()
            true
        }
        muteRow.put(muteToggle, w = WRAP)
        connection.put(muteRow, top = 14)
        c.put(connection, top = 16)

        val live = card(18, 22)
        live.put(tv("Canlı motor verileri", 17f, p.ink, fBold))
        live.put(tv("ECU'nun desteklediği ve okuyabildiğimiz standart OBD-II parametreleri.", 12.5f, p.muted), top = 3)

        fun metric(label: String, unit: String): Pair<TextView, TextView> {
            val box = card(14, 18).apply { background = rounded(p.surface2, 18) }
            val value = box.put(tv("—", 25f, p.ink, fBold))
            val caption = box.put(tv(label, 12f, p.muted, fMed), top = 2)
            if (unit.isNotEmpty()) caption.text = "$label · $unit"
            live.put(box, w = 0, weight = 1f, top = 8, right = 4)
            return value to caption
        }
        fun metricRow() = hrow(Gravity.TOP)
        val row1 = metricRow()
        val rpm = metric("Motor devri", "rpm")
        val speed = metric("Hız", "km/h")
        val firstBox1 = live.getChildAt(live.childCount - 2)
        val secondBox1 = live.getChildAt(live.childCount - 1)
        live.removeViews(live.childCount - 2, 2)
        row1.put(firstBox1, w = 0, weight = 1f, right = 6)
        row1.put(secondBox1, w = 0, weight = 1f, left = 6)
        live.put(row1, top = 8)

        val row2 = metricRow()
        val boost = metric("Hesaplanan turbo", "bar")
        val coolant = metric("Soğutma suyu", "°C")
        val firstBox2 = live.getChildAt(live.childCount - 2)
        val secondBox2 = live.getChildAt(live.childCount - 1)
        live.removeViews(live.childCount - 2, 2)
        row2.put(firstBox2, w = 0, weight = 1f, right = 6)
        row2.put(secondBox2, w = 0, weight = 1f, left = 6)
        live.put(row2, top = 8)

        val row3 = metricRow()
        val intake = metric("Emme havası", "°C")
        val load = metric("Motor yükü", "%")
        val firstBox3 = live.getChildAt(live.childCount - 2)
        val secondBox3 = live.getChildAt(live.childCount - 1)
        live.removeViews(live.childCount - 2, 2)
        row3.put(firstBox3, w = 0, weight = 1f, right = 6)
        row3.put(secondBox3, w = 0, weight = 1f, left = 6)
        live.put(row3, top = 8)

        val row4 = metricRow()
        val throttle = metric("Gaz kelebeği", "%")
        val fuel = metric("Yakıt seviyesi", "%")
        val firstBox4 = live.getChildAt(live.childCount - 2)
        val secondBox4 = live.getChildAt(live.childCount - 1)
        live.removeViews(live.childCount - 2, 2)
        row4.put(firstBox4, w = 0, weight = 1f, right = 6)
        row4.put(secondBox4, w = 0, weight = 1f, left = 6)
        live.put(row4, top = 8)

        val voltCard = card(14, 18).apply { background = rounded(p.surface2, 18) }
        val volt = voltCard.put(tv("—", 25f, p.ink, fBold))
        voltCard.put(tv("Araç voltajı · V", 12f, p.muted, fMed), top = 2)
        live.put(voltCard, top = 8)
        val tempAlert = live.put(tv("", 13f, p.warn, fMed).apply { setLineSpacing(0f, 1.1f) }, top = 12)
        c.put(live, top = 12)

        // Kullanıcının seçtiği göstergeler yalnızca canlı ECU ölçümünden beslenir.
        data class GaugeSpec(
            val id: String, val label: String, val unit: String,
            val min: Double, val max: Double, val read: (ObdManager.Data) -> Double?
        )
        val gaugeSpecs = listOf(
            GaugeSpec("rpm", "Motor devri", "rpm", 0.0, 7000.0) { it.rpm.takeIf { v -> v >= 0 }?.toDouble() },
            GaugeSpec("speed", "Araç hızı", "km/h", 0.0, 240.0) { it.speed.takeIf { v -> v >= 0 }?.toDouble() },
            GaugeSpec("boost", "Turbo basıncı", "bar", -1.0, 2.5) { it.boost.takeIf { v -> v.isFinite() } },
            GaugeSpec("coolant", "Soğutma suyu", "°C", 40.0, 120.0) { it.coolant.takeIf { v -> v in 0..200 }?.toDouble() },
            GaugeSpec("intake", "Emme havası", "°C", -20.0, 80.0) { it.intake.takeIf { v -> v > -100 }?.toDouble() },
            GaugeSpec("load", "Motor yükü", "%", 0.0, 100.0) { it.load.takeIf { v -> v >= 0 }?.toDouble() },
            GaugeSpec("throttle", "Gaz kelebeği", "%", 0.0, 100.0) { it.throttle.takeIf { v -> v >= 0 }?.toDouble() },
            GaugeSpec("fuel", "Yakıt seviyesi", "%", 0.0, 100.0) { it.fuel.takeIf { v -> v >= 0 }?.toDouble() },
            GaugeSpec("volt", "ECU voltajı", "V", 8.0, 16.0) { it.volt.takeIf { v -> v in 5.0..20.0 } },
            GaugeSpec("map", "Manifold basıncı", "kPa", 0.0, 300.0) { it.map.takeIf { v -> v >= 0 }?.toDouble() },
            GaugeSpec("maf", "Hava debisi", "g/s", 0.0, 200.0) { it.maf.takeIf { v -> v.isFinite() } },
            GaugeSpec("timing", "Ateşleme avansı", "°", -20.0, 60.0) { it.timing.takeIf { v -> v.isFinite() } },
            GaugeSpec("oilTemp", "Motor yağı", "°C", 40.0, 160.0) { it.oilTemp.takeIf { v -> v in 0..250 }?.toDouble() },
            GaugeSpec("ambient", "Dış hava", "°C", -20.0, 60.0) { it.ambient.takeIf { v -> v > -100 }?.toDouble() },
            GaugeSpec("fuelPressure", "Yakıt basıncı", "kPa", 0.0, 600.0) { it.fuelPressure.takeIf { v -> v >= 0 }?.toDouble() },
            GaugeSpec("shortFuelTrim", "Kısa yakıt düzeltme", "%", -25.0, 25.0) { it.shortFuelTrim.takeIf { v -> v.isFinite() } },
            GaugeSpec("longFuelTrim", "Uzun yakıt düzeltme", "%", -25.0, 25.0) { it.longFuelTrim.takeIf { v -> v.isFinite() } }
        )
        val gaugeCard = card(16, 20)
        val gaugeHeader = hrow()
        gaugeHeader.put(tv("Kişisel gösterge paneli", 16f, p.ink, fBold), w = 0, weight = 1f, right = 8)
        gaugeHeader.put(button("Düzenle", h = 38) {
            val saved = prefs.getStringSet("obdGauges", null) ?: setOf("rpm", "boost", "coolant")
            val selected = saved.toMutableSet()
            val labels = gaugeSpecs.map { "${it.label} · ${it.unit}" }.toTypedArray()
            val checked = BooleanArray(gaugeSpecs.size) { gaugeSpecs[it].id in saved }
            AlertDialog.Builder(this)
                .setTitle("Gösterge ekle / kaldır")
                .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                    if (isChecked) selected.add(gaugeSpecs[which].id) else selected.remove(gaugeSpecs[which].id)
                }
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Kaydet") { _, _ ->
                    prefs.edit().putStringSet("obdGauges", selected.toSet()).apply()
                    showTab(4)
                }
                .show()
        }, w = WRAP)
        gaugeCard.put(gaugeHeader)
        gaugeCard.put(tv("Yalnızca ECU'dan canlı okunan değerler çizilir. ECU desteklemiyorsa gösterge boş kalır; kayıtlı eski değer kullanılmaz.", 12f, p.muted), top = 5)
        val gaugeGrid = vcol()
        val gaugeBindings = mutableListOf<Pair<ObdGaugeView, GaugeSpec>>()
        val selectedIds = prefs.getStringSet("obdGauges", null) ?: setOf("rpm", "boost", "coolant")
        val selectedSpecs = gaugeSpecs.filter { it.id in selectedIds }
        if (selectedSpecs.isEmpty()) {
            gaugeGrid.put(tv("Henüz gösterge seçilmedi. Düzenle düğmesinden gösterge ekleyebilirsin.", 12.5f, p.faint), top = 10)
        } else {
            selectedSpecs.chunked(2).forEach { pair ->
                val gaugeRow = hrow(Gravity.TOP)
                pair.forEachIndexed { index, spec ->
                    val tile = card(8, 16).apply { background = rounded(p.surface2, 16) }
                    val gauge = ObdGaugeView(this, spec.label, spec.unit, spec.min, spec.max, p.accent, p.line, p.ink, p.muted)
                    tile.put(gauge, h = dp(148))
                    gaugeRow.put(tile, w = 0, weight = 1f, right = if (index == 0 && pair.size == 2) 5 else 0, left = if (index == 1) 5 else 0)
                    gaugeBindings.add(gauge to spec)
                }
                if (pair.size == 1) gaugeRow.put(View(this), w = 0, weight = 1f, left = 5)
                gaugeGrid.put(gaugeRow, top = 8)
            }
        }
        gaugeCard.put(gaugeGrid, top = 4)
        c.put(gaugeCard, top = 12)

        val dtcCard = card(16, 20)
        dtcCard.put(tv("ECU arıza kodları", 16f, p.ink, fBold))
        dtcCard.put(tv("Mode 03 kayıtlı · Mode 07 bekleyen · Mode 0A kalıcı arıza kodları. Kalıcı kodlar ECU destekliyorsa görünür.", 12f, p.muted), top = 4)
        val dtcStatus = dtcCard.put(tv(ObdManager.troubleCodes.status, 12.5f, p.muted), top = 8)
        val dtcBody = vcol()
        fun renderDtc(result: ObdManager.TroubleCodes) {
            dtcBody.removeAllViews()
            val descriptions = mapOf(
                "P0100" to "Hava akış ölçer devresi", "P0101" to "Hava akış ölçer aralık / performans",
                "P0102" to "Hava akış ölçer düşük sinyal", "P0103" to "Hava akış ölçer yüksek sinyal",
                "P0115" to "Motor soğutma suyu sıcaklık sensörü devresi", "P0116" to "Soğutma suyu sıcaklık aralık / performans",
                "P0120" to "Gaz kelebeği konum sensörü devresi", "P0130" to "Oksijen sensörü devresi",
                "P0171" to "Karışım fakir (Bank 1)", "P0172" to "Karışım zengin (Bank 1)",
                "P0201" to "1. silindir enjektör devresi", "P0202" to "2. silindir enjektör devresi",
                "P0203" to "3. silindir enjektör devresi", "P0204" to "4. silindir enjektör devresi",
                "P0234" to "Turbo aşırı basınç", "P0299" to "Turbo düşük basınç",
                "P0300" to "Rastgele / çoklu silindir teklemesi", "P0301" to "1. silindir teklemesi",
                "P0302" to "2. silindir teklemesi", "P0303" to "3. silindir teklemesi",
                "P0304" to "4. silindir teklemesi", "P0325" to "Vuruntu sensörü devresi",
                "P0420" to "Katalizör verimi eşik altında", "P0440" to "EVAP yakıt buharı sistemi",
                "P0500" to "Araç hız sensörü"
            )
            fun section(label: String, codes: List<String>) {
                dtcBody.put(tv(label, 13f, p.ink, fBold), top = 10)
                if (codes.isEmpty()) {
                    dtcBody.put(tv("Kod dönmedi · ECU bu modu desteklemiyor olabilir veya kayıtlı kod yoktur.", 12f, p.faint), top = 4)
                } else codes.forEach { code ->
                    val row = vcol().apply { setPadding(dp(10), dp(8), dp(10), dp(8)); background = rounded(p.surface2, 12) }
                    row.put(tv(code, 14f, p.accent, fBold))
                    row.put(tv(descriptions[code] ?: "Standart OBD-II arıza kodu · ayrıntılı açıklama için üretici verisi gerekir.", 12f, p.muted), top = 2)
                    dtcBody.put(row, top = 5)
                }
            }
            section("Kayıtlı arızalar · Mode 03", result.stored)
            section("Bekleyen arızalar · Mode 07", result.pending)
            section("Kalıcı arızalar · Mode 0A", result.permanent)
            dtcStatus.text = result.status
        }
        renderDtc(ObdManager.troubleCodes)
        dtcCard.put(dtcBody, top = 4)
        val dtcActions = hrow()
        dtcActions.put(button("Arıza kodlarını oku", BtnStyle.PRIMARY, h = 44) {
            dtcStatus.text = "ECU'dan arıza kodları okunuyor…"
            ObdManager.readTroubleCodes { result -> runOnUiThread { renderDtc(result) } }
        }, w = 0, weight = 1f, right = 5)
        dtcActions.put(button("Kodları temizle", BtnStyle.DANGER, h = 44) {
            AlertDialog.Builder(this)
                .setTitle("ECU arıza kodları temizlensin mi?")
                .setMessage("Mode 04 kayıtlı emisyon arızalarını ve ilişkili freeze-frame verisini silebilir. Önce kodları ve nedenini kaydet. Bu işlem arızayı onarmaz.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Temizle") { _, _ ->
                    dtcStatus.text = "ECU temizleme komutu gönderiliyor…"
                    ObdManager.clearTroubleCodes { message ->
                        runOnUiThread {
                            toast(message)
                            dtcStatus.text = message
                            ObdManager.readTroubleCodes { result -> runOnUiThread { renderDtc(result) } }
                        }
                    }
                }
                .show()
        }, w = 0, weight = 1f, left = 5)
        dtcCard.put(dtcActions, top = 12)
        c.put(dtcCard, top = 12)

        val note = card(16, 20)
        note.put(tv("Ölçüm notları", 15f, p.ink, fBold))
        val noteText = note.put(tv("ECU verisi bekleniyor.", 12.5f, p.muted), top = 5)
        note.put(tv("Turbo değeri MAP basıncından atmosfer basıncı çıkarılarak hesaplanır; negatif değer gaz kelebeği kapalıyken vakumu gösterebilir. Desteklenmeyen PID'ler boş kalır.", 12f, p.faint), top = 8)
        c.put(note, top = 12)

        bind {
            val d = ObdManager.data
            gaugeBindings.forEach { (view, spec) -> view.setReading(if (d.ecu) spec.read(d) else null) }
            val snapshot = ObdManager.lastGood
            val name = prefs.getString("obdName", null)
            deviceLine.text = if (name.isNullOrBlank()) "Cihaz seçilmedi" else name
            statusLine.text = if (!d.ecu && snapshot != null) "Son sağlıklı veri · ${agoText(snapshot.timestamp)}" else d.status
            statusLine.setTextColor(if (d.ecu) p.ok else p.muted)
            enabledToggle.setOn(prefs.getBoolean("obdEnabled", false))
            val rpmValue = d.rpm.takeIf { it >= 0 } ?: snapshot?.rpm ?: -1
            val speedValue = d.speed.takeIf { it >= 0 } ?: snapshot?.speed ?: -1
            val boostValue = d.boost.takeIf { it.isFinite() } ?: snapshot?.boost ?: Double.NaN
            val coolantValue = d.coolant.takeIf { it in 0..200 } ?: snapshot?.coolant ?: -999
            rpm.first.text = if (rpmValue >= 0) "%,d".format(Locale.getDefault(), rpmValue) else "—"
            speed.first.text = if (speedValue >= 0) speedValue.toString() else "—"
            boost.first.text = if (boostValue.isFinite()) String.format(Locale.getDefault(), "%+.2f", boostValue) else "—"
            coolant.first.text = if (coolantValue > -100) coolantValue.toString() else "—"
            intake.first.text = if (d.intake > -100) d.intake.toString() else "—"
            load.first.text = if (d.load >= 0) d.load.toString() else "—"
            throttle.first.text = if (d.throttle >= 0) d.throttle.toString() else "—"
            fuel.first.text = if (d.fuel >= 0) d.fuel.toString() else "—"
            val voltValue = d.volt.takeIf { it in 5.0..20.0 } ?: snapshot?.volt ?: -1.0
            volt.text = if (voltValue > 0) String.format(Locale.getDefault(), "%.2f", voltValue) else "—"
            tempAlert.visibility = if (coolantValue >= 105) View.VISIBLE else View.GONE
            tempAlert.text = if (d.ecu && d.coolant >= 105) "SICAKLIK TEHLİKESİ · Motor suyu $coolantValue°C" else
                "Son ölçümde sıcaklık tehlikesi · Motor suyu $coolantValue°C (${agoText(snapshot?.timestamp ?: 0L)})"
            muteToggle.setOn(prefs.getBoolean("tempAlertMuted", false))
            noteText.text = when {
                !d.connected -> "ELM327 bağlantısı kurulmadı. Cihazı seçip bağlantıyı etkinleştir."
                !d.ecu -> "ELM327 bağlı; ECU'dan geçerli motor verisi bekleniyor. Kontağı aç."
                else -> "ECU canlı veri iletiyor. Son yanıt: ${d.lastRaw.ifBlank { "—" }}"
            }
        }
    }

    // ───────────────────────── AYARLAR ─────────────────────────
    private fun screenSettings() {
        val c = content
        title("Ayarlar", "Flaş, röle ve süre ayarları. Değerler ESP32'de saklanır.")

        // Android uygulama güncellemesi (ESP32 OTA'dan bağımsız)
        val appUpdate = card(18, 22)
        appUpdate.put(tv("Linea Smart Access güncellemesi", 17f, p.ink, fBold))
        appUpdate.put(
            tv("Yeni Android sürümlerini GitHub üzerinden kontrol eder. İndirme SHA-256 ile doğrulanır; kurulum Android'in onay ekranında tamamlanır.", 13f, p.muted)
                .apply { setLineSpacing(0f, 1.12f) },
            top = 5
        )
        appUpdate.put(button("Güncellemeleri kontrol et", h = 46) {
            AppUpdater(this).check(silent = false)
        }, top = 12)
        c.put(appUpdate, top = 12)


        val fc = card(18, 22)
        fc.put(tv("Kilit flaşları", 17f, p.ink, fBold))
        fc.put(tv("Kilit açılınca / kilitlenince dörtlü kaç kez yanıp sönsün. 0 = flaş yok.", 13f, p.muted), top = 4)
        val foV = stepper(
            fc, "Açılırken", "Kilit açma flaş sayısı",
            { send("flash_open:${(st.flashOpen - 1).coerceAtLeast(0)}") },
            { send("flash_open:${(st.flashOpen + 1).coerceAtMost(5)}") }
        )
        val flV = stepper(
            fc, "Kilitlenirken", "Kilitleme flaş sayısı",
            { send("flash_lock:${(st.flashLock - 1).coerceAtLeast(0)}") },
            { send("flash_lock:${(st.flashLock + 1).coerceAtMost(5)}") }
        )
        val hcV = stepper(
            fc, "Flaş süresi", "Aracın bir yanıp sönme döngüsü",
            { send("hz_cycle:${(st.hazCycle - 20).coerceAtLeast(400)}") },
            { send("hz_cycle:${(st.hazCycle + 20).coerceAtMost(1200)}") }
        )
        val hpV = stepper(
            fc, "Basış süresi", "Röle dörtlü düğmesine kaç ms bassın",
            { send("hz_press:${(st.hazPress - 50).coerceAtLeast(100)}") },
            { send("hz_press:${(st.hazPress + 50).coerceAtMost(1500)}") }
        )
        val hdV = stepper(
            fc, "Başlama gecikmesi", "Kilit darbesinden kaç ms sonra flaş başlasın",
            { send("hz_delay:${(st.hazDelay - 100).coerceAtLeast(0)}") },
            { send("hz_delay:${(st.hazDelay + 100).coerceAtMost(3000)}") }
        )
        val prev = hrow()
        prev.put(holdBtn("Açma flaşını dene", h = 44) { if (st.flashOpen > 0) send("flash:${st.flashOpen}") else toast("Açma flaşı 0") }, w = 0, weight = 1f)
        prev.put(holdBtn("Kilit flaşını dene", h = 44) { if (st.flashLock > 0) send("flash:${st.flashLock}") else toast("Kilit flaşı 0") }, w = 0, weight = 1f, left = 8)
        fc.put(prev, top = 16)
        fc.put(
            tv("Flaşlar kilit tetiğinden sonra kendiliğinden atılır. Sayı tutmazsa flaş süresini ayarla. " +
                "Flaş geç geliyorsa ya da hiç gelmiyorsa: önce Sistem sekmesinde \"Araçta şu an dörtlü\" durumunu eşitle, sonra başlama gecikmesini 1000-1500 ms dene; " +
                "araç düğmeyi algılamıyorsa basış süresini 500 ms'ye çıkar. Yazılım 9.0 gerekir.", 12f, p.faint)
                .apply { setLineSpacing(0f, 1.12f) },
            top = 10
        )
        c.put(fc, top = 18)
        bind {
            foV.text = st.flashOpen.toString()
            flV.text = st.flashLock.toString()
            hcV.text = "${st.hazCycle} ms"
            hpV.text = "${st.hazPress} ms"
            hdV.text = "${st.hazDelay} ms"
        }

        // Kilit rölesi darbe süresi
        val lr = card(18, 22)
        lr.put(tv("Kilit rölesi", 17f, p.ink, fBold))
        val pmV = stepper(
            lr, "Darbe süresi", "Kilit tetik hattına kaç ms basılsın",
            { send("pulse_ms:${(st.pulseMs - 100).coerceAtLeast(200)}") },
            { send("pulse_ms:${(st.pulseMs + 100).coerceAtMost(3000)}") }
        )
        lr.put(tv("Araç kilidi tam algılamıyorsa süreyi artır (ör. 800-1500 ms). Yazılım 8.4 gerekir.", 12f, p.faint), top = 10)
        c.put(lr, top = 12)
        bind { pmV.text = "${st.pulseMs} ms" }

        // Bagaj rölesi
        val tr = card(18, 22)
        tr.put(tv("Bagaj rölesi", 17f, p.ink, fBold))
        val tmV = stepper(
            tr, "Darbe süresi", "GPIO27 · bagaj açma hattına kaç ms basılsın",
            { send("trunk_ms:${(st.trunkMs - 100).coerceAtLeast(200)}") },
            { send("trunk_ms:${(st.trunkMs + 100).coerceAtMost(3000)}") }
        )
        tr.put(
            tv("Ana sayfadaki \"Bagaj aç / kapa\" butonuna basılı tutunca röle bu süre kadar çeker. Bagajın açık mı kapalı mı olduğu bilinmediği için tek bir buton var, durum gösterilmez. Yazılım 8.5 gerekir.", 12f, p.faint)
                .apply { setLineSpacing(0f, 1.12f) },
            top = 10
        )
        c.put(tr, top = 12)
        bind { tmV.text = "${st.trunkMs} ms" }

        // Uygulamadan yazılım güncelleme
        val ia = card(18, 22)
        ia.put(tv("Uygulamadan yazılım güncelle", 17f, p.ink, fBold))
        val iaVer = ia.put(tv("", 13f, p.muted), top = 2)
        ia.put(
            tv("Dosyayı seç, uygulama ESP32'nin Wi-Fi'sine kendisi bağlanıp yazılımı yükler; tarayıcı ve elle Wi-Fi bağlama gerekmez. " +
                "Android 10+ ve ESP32 yazılımı 8.7+ gerekir. Güncelleme sırasında röleler bırakılır.", 13f, p.muted)
                .apply { setLineSpacing(0f, 1.15f) },
            top = 6
        )
        val wifiField = textField("Linea_ Wi-Fi şifresi", prefs.getString("otaWifiPass", "") ?: "", true)
        val passField = textField("OTA şifresi (admin)", prefs.getString("otaPass", "") ?: "", true)
        ia.put(wifiField, top = 14)
        ia.put(passField, top = 8)
        ia.put(button("1 · Yazılım dosyasını seç (.bin)", h = 46) { pickOtaFile() }, top = 12)
        val iaMsg = ia.put(tv("", 13.5f, p.ink, fMed).apply { setLineSpacing(0f, 1.12f) }, top = 10)
        val iaBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(p.accent)
        }
        ia.put(iaBar, top = 8)
        ia.put(holdBtn("2 · Güncelle (basılı tut)", BtnStyle.PRIMARY, 48) { startInAppOta(wifiField.text.toString(), passField.text.toString()) }, top = 10)
        val iaCancel = button("İptal", BtnStyle.DANGER, h = 42) { cancelOta() }
        ia.put(iaCancel, top = 8)
        ia.put(
            tv("Dosya: Arduino IDE ▸ Sketch ▸ Export Compiled Binary ile oluşan .ino.bin (bootloader / partitions olmayan). " +
                "Şifreler bu telefonda saklanır. Güncelleme bitince ESP32 yeniden başlar, Bluetooth kendiliğinden geri bağlanır.", 12f, p.faint)
                .apply { setLineSpacing(0f, 1.12f) },
            top = 10
        )
        c.put(ia, top = 12)
        bind {
            iaVer.text = "Mevcut yazılım: ${st.firmware}"
            iaMsg.text = otaMsg
            iaMsg.visibility = if (otaMsg.isEmpty()) View.GONE else View.VISIBLE
            iaBar.progress = otaProgress
            iaBar.visibility = if (otaRunning) View.VISIBLE else View.GONE
            iaCancel.visibility = if (otaRunning) View.VISIBLE else View.GONE
        }

        // Kablosuz yazılım güncelleme (elle, yedek yöntem)
        val oc = card(18, 22)
        oc.put(tv("Elle güncelleme (tarayıcı, yedek yöntem)", 17f, p.ink, fBold))
        val ov = oc.put(tv("", 13f, p.muted), top = 2)
        oc.put(
            tv(
                "1. Aşağıdaki butonla ESP32'nin Wi-Fi'sini aç (basılı tut).\n" +
                    "2. Telefonun Wi-Fi ayarlarından \"Linea_\" ağına bağlan. \"İnternet yok\" uyarısında bağlı kal de, mobil veriyi kapat.\n" +
                    "3. \"Güncelleme sayfasını aç\"a bas. Kullanıcı adı: admin, şifre: yazılımdaki OTA_PASSWORD.\n" +
                    "4. Arduino IDE'de Sketch ▸ Export Compiled Binary ile oluşan .ino.bin dosyasını seçip güncelle.",
                13f, p.muted
            ).apply { setLineSpacing(0f, 1.15f) },
            top = 10
        )
        oc.put(holdBtn("Wi-Fi'yi aç (OTA için)", BtnStyle.PRIMARY, 46) { send("wifi_surekli") }, top = 14)
        oc.put(button("Güncelleme sayfasını aç", h = 46) { openOtaPage() }, top = 8)
        oc.put(
            tv("İlk kurulumda Arduino IDE'de Tools ▸ Partition Scheme: \"Minimal SPIFFS (1.9MB APP with OTA)\" seçip kabloyla yükle. " +
                "Aksi halde yazılım OTA için fazla büyük gelebilir. Yazılım 8.7 gerekir.", 12f, p.faint)
                .apply { setLineSpacing(0f, 1.12f) },
            top = 10
        )
        c.put(oc, top = 12)
        bind { ov.text = "Mevcut yazılım: ${st.firmware}" }

        val gpioAdvanced = card(18, 22)
        gpioAdvanced.put(tv("Yardımcı çıkışlar", 17f, p.ink, fBold))
        gpioAdvanced.put(tv("Korna ve yardımcı çıkışları tek bir düzenli bölümden yönetin.", 13f, p.muted), top = 4)
        val gpioSettingsRow = hrow()
        gpioSettingsRow.put(button("GPIO 13", h = 44) { editAuxGpio(13) }, w = 0, weight = 1f)
        gpioSettingsRow.put(button("GPIO 12", h = 44) { editAuxGpio(12) }, w = 0, weight = 1f, left = 7)
        gpioAdvanced.put(gpioSettingsRow, top = 12)
        gpioAdvanced.put(tv("Ayarlar ESP32 belleğine yazılır; Android ve iPhone aynı değerleri kullanır.", 12f, p.faint), top = 8)
        c.put(gpioAdvanced, top = 12)

        val hornCard = card(18, 22)
        hornCard.put(tv("Korna uyarısı", 17f, p.ink, fBold))
        hornCard.put(tv("Merkezi kilitleme sırasında sesli uyarı. Dörtlü ayarlarından bağımsızdır.", 13f, p.muted), top = 4)
        val hornEnabledRow = hrow(); val hornEnabledCol = vcol()
        hornEnabledCol.put(tv("Otomatik korna", 14f, p.ink, fMed))
        hornEnabledCol.put(tv("Kapalıyken kilit işlemleri sessiz kalır.", 12f, p.faint), top = 2)
        hornEnabledRow.put(hornEnabledCol, w = 0, weight = 1f)
        hornEnabledRow.put(toggle(st.hornEnabled, p.ok) { v -> send("horn:${if (v) 1 else 0},${if (st.hornOnLock) 1 else 0},${if (st.hornOnUnlock) 1 else 0}"); true }, w = WRAP)
        hornCard.put(hornEnabledRow, top = 10)
        val hornLockRow = hrow(); hornLockRow.put(tv("Kilitlemede çal", 14f, p.ink), w = 0, weight = 1f)
        hornLockRow.put(toggle(st.hornOnLock, p.ok) { v -> send("horn:${if (st.hornEnabled) 1 else 0},${if (v) 1 else 0},${if (st.hornOnUnlock) 1 else 0}"); true }, w = WRAP)
        hornCard.put(hornLockRow, top = 10)
        val hornUnlockRow = hrow(); hornUnlockRow.put(tv("Kilit açmada çal", 14f, p.ink), w = 0, weight = 1f)
        hornUnlockRow.put(toggle(st.hornOnUnlock, p.ok) { v -> send("horn:${if (st.hornEnabled) 1 else 0},${if (st.hornOnLock) 1 else 0},${if (v) 1 else 0}"); true }, w = WRAP)
        hornCard.put(hornUnlockRow, top = 8)
        hornCard.put(button("Kilitleme korna ayarı", h = 42) { editHornConfig(false) }, top = 12)
        hornCard.put(button("Kilit açma korna ayarı", h = 42) { editHornConfig(true) }, top = 8)
        c.put(hornCard, top = 12)

        // Basılı tutma süresi
        val hd = card(18, 22)
        hd.put(tv("Kilit düğmesi", 17f, p.ink, fBold))
        val hdMs = stepper(
            hd, "Basılı tutma süresi", "Kilit komutu için düğmeye ne kadar basılı tutulsun",
            { prefs.edit().putInt("holdMs", (prefs.getInt("holdMs", 900) - 100).coerceAtLeast(500)).apply(); refresh() },
            { prefs.edit().putInt("holdMs", (prefs.getInt("holdMs", 900) + 100).coerceAtMost(2000)).apply(); refresh() }
        )
        hd.put(tv("Kısa süre hızlı ama yanlışlıkla dokunmaya açık, uzun süre daha güvenli. Ana sayfaya dönünce uygulanır.", 12f, p.faint), top = 10)
        c.put(hd, top = 12)
        bind { hdMs.text = String.format(Locale.getDefault(), "%.1f sn", prefs.getInt("holdMs", 900) / 1000.0) }

        // Titreşimle onay
        val vb = card(18, 22)
        val vbr = hrow()
        val vbc = vcol()
        vbc.put(tv("Titreşim ve ses", 17f, p.ink, fBold))
        vbc.put(tv("Kilitlenince 1 kısa, açılınca 2 kısa titreşim", 13f, p.muted), top = 2)
        vbr.put(vbc, w = 0, weight = 1f, right = 8)
        vbr.put(toggle(prefs.getBoolean("vibConfirm", true), p.ok) { v -> prefs.edit().putBoolean("vibConfirm", v).apply(); if (v) vibrateLock(false); true }, w = WRAP)
        vb.put(vbr)
        val snr = hrow()
        val snc = vcol()
        snc.put(tv("Sesli onay", 14f, p.ink, fMed))
        snc.put(tv("Kilitlenince kısa bir bip, açılınca çift bip", 12f, p.faint), top = 1)
        snr.put(snc, w = 0, weight = 1f, right = 8)
        snr.put(toggle(prefs.getBoolean("soundConfirm", true), p.ok) { v -> prefs.edit().putBoolean("soundConfirm", v).apply(); if (v) playLockSound(false, force = true); true }, w = WRAP)
        vb.put(snr, top = 14)
        vb.put(
            button("Sesi dene · kilit / açma", h = 42) { playLockSound(false, true); window.decorView.postDelayed({ playLockSound(true, true) }, 900) },
            top = 12
        )
        vb.put(tv("Araçtan geri bildirim olmadığı için titreşim, ESP32'nin bildirdiği kilit durumu değişince verilir.", 12f, p.faint), top = 10)
        c.put(vb, top = 12)

        // Güç profili
        val pw = card(18, 22)
        val pwr = hrow()
        val pwc = vcol()
        pwc.put(tv("Tam güç", 17f, p.ink, fBold))
        val pwv = pwc.put(tv("", 13f, p.muted), top = 2)
        pwr.put(pwc, w = 0, weight = 1f, right = 8)
        val pwT = toggle(true, p.accent) { v -> send("power:${if (v) 1 else 0}") }
        pwr.put(pwT, w = WRAP)
        pw.put(pwr)
        pw.put(
            tv("Açıkken ESP32 BLE ve Wi-Fi vericisi en yüksek güçte çalışır, işlemci 240 MHz olur. Bağlantı daha uzağa kadar sağlam kalır; " +
                "akım çekişi artar. Power bank ile çalışıyorsan daha çabuk boşalır. İşlemci hızı yeniden başlatınca değişir. Yazılım 8.9 gerekir.",
                12f, p.faint).apply { setLineSpacing(0f, 1.12f) },
            top = 10
        )
        c.put(pw, top = 12)
        bind {
            pwT.setOn(st.fullPower)
            pwv.text = if (st.fullPower) "Açık · maksimum verici gücü" else "Kapalı · normal güç"
        }

        // Arka planda çalışma
        val bg = card(18, 22)
        bg.put(tv("Arka planda çalışma", 17f, p.ink, fBold))
        bg.put(
            tv("Uygulamayı kapatsan bile otomasyonun çalışması için telefon, Linea_ bağlantısını arka planda canlı tutmalı. " +
                "Pil tasarrufu ya da üreticinin uyku modu bunu kesebilir.", 13f, p.muted).apply { setLineSpacing(0f, 1.15f) },
            top = 4
        )
        val ign = batteryIgnored()
        bg.put(
            tv(if (ign) "Pil kısıtlaması: kaldırıldı" else "Pil kısıtlaması: AÇIK (arka planda kesilebilir)", 14f, if (ign) p.ok else p.warn, fMed),
            top = 12
        )
        if (!ign) bg.put(button("Pil kısıtlamasını kaldır", BtnStyle.PRIMARY, h = 46) { requestBatteryExemption() }, top = 10)
        bg.put(button("Uygulama ayarlarını aç", h = 46) { openAppSettings() }, top = 8)
        val bgr = hrow()
        val bgc = vcol()
        bgc.put(tv("Otomatik bağlan", 14f, p.ink, fMed))
        bgc.put(tv("Uygulama ve telefon açılınca servisi başlat", 12f, p.faint), top = 1)
        bgr.put(bgc, w = 0, weight = 1f, right = 8)
        bgr.put(toggle(prefs.getBoolean("bgAuto", true), p.ok) { v -> prefs.edit().putBoolean("bgAuto", v).apply(); true }, w = WRAP)
        bg.put(bgr, top = 14)
        bg.put(
            tv("Xiaomi, Samsung, Huawei, Oppo gibi telefonlarda ayrıca Uygulama ayarları ▸ Pil / Otomatik başlat bölümünden " +
                "\"Kısıtlama yok\" ya da \"Arka planda çalışmasına izin ver\" seçmen gerekebilir. Son uygulamalardan kaydırarak kapatmak " +
                "bazı telefonlarda servisi de durdurur; bildirim çubuğundaki Linea bildirimi duruyorsa servis çalışıyordur.", 12f, p.faint)
                .apply { setLineSpacing(0f, 1.12f) },
            top = 12
        )
        c.put(bg, top = 12)
    }

    private fun openOtaPage() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://192.168.4.1/update")))
        } catch (e: Exception) {
            toast("Tarayıcı açılamadı. Elle http://192.168.4.1/update adresine git.")
        }
    }

    // ───────────────────────── AKTİVİTE ─────────────────────────
    private fun screenActivity() {
        val c = content
        title("Aktivite", if (demo) "Demo oturumuna ait kayıtlar." else "ESP32 tarafından onaylanan işlemler ve bağlantı olayları.")

        val tripsCard = card(16, 22)
        tripsCard.put(tv("Sürüş günlüğü", 17f, p.ink, fBold))
        val tripSummary = tripsCard.put(tv("", 13f, p.muted), top = 4)
        val tripList = vcol()
        tripsCard.put(tripList, top = 10)
        c.put(tripsCard, top = 18)
        bind {
            val trips = if (demo) emptyList() else ObdManager.tripJournal?.entries.orEmpty()
            val todayKey = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date())
            val today = trips.filter {
                SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date(it.startedAt)) == todayKey
            }
            val liveTemp = if (!demo && ObdManager.data.ecu) ObdManager.data.coolant else -1
            val maxTemp = today.mapNotNull { it.maxCoolant }.maxOrNull()
            tripSummary.text = when {
                demo -> "Sürüş kaydı demo modunda kapalı."
                liveTemp >= 105 -> "Bugün normal değil: motor suyu şu anda $liveTemp°C."
                today.isEmpty() -> "Bugün henüz sürüş kaydı yok. Kayıt, ELM327 hareket algıladığında başlar."
                maxTemp != null && maxTemp >= 105 -> "Bugün normal değil: en yüksek motor suyu sıcaklığı $maxTemp°C."
                today.any { it.averageVoltage != null && it.averageVoltage < 11.8 } ->
                    "Akü voltajı düşük görünüyor; kayıtları ve akü durumunu kontrol et."
                else -> "Bugün normal görünüyor · ${today.size} sürüş kaydedildi."
            }
            tripList.removeAllViews()
            if (trips.isEmpty()) {
                tripList.put(tv("Sürüşler, ELM327 verisiyle otomatik kaydedilir.", 12.5f, p.faint))
            } else {
                trips.take(10).forEachIndexed { index, trip ->
                    if (index > 0) tripList.put(divider(), top = 8, bottom = 8)
                    val startFmt = SimpleDateFormat("d MMM · HH:mm", Locale.forLanguageTag("tr-TR"))
                    val endFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
                    val date = "${startFmt.format(Date(trip.startedAt))}–${endFmt.format(Date(trip.endedAt))}"
                    val row = hrow(Gravity.TOP)
                    val info = vcol()
                    info.put(tv("$date · ${TripJournal.formatDuration(trip.durationSeconds)}", 13f, p.ink, fMed))
                    val detail = buildString {
                        append("${TripJournal.formatDecimal(trip.distanceKm, 2)} km · ort. ${trip.averageSpeed.roundToInt()} km/h · maks. ${trip.maxSpeed} km/h")
                        trip.averageCoolant?.let { append(" · su ${it.roundToInt()}°C") }
                        trip.averageVoltage?.let { append(" · ${TripJournal.formatDecimal(it)} V") }
                        trip.averageBoost?.let { append(" · turbo ${TripJournal.formatDecimal(it, 2)} bar") }
                        if (trip.fuelStartPercent != null && trip.fuelEndPercent != null) {
                            append(" · yakıt %${trip.fuelStartPercent}→%${trip.fuelEndPercent}")
                        }
                    }
                    info.put(tv(detail, 12f, p.muted).apply { setLineSpacing(0f, 1.1f) }, top = 3)
                    row.put(info, w = 0, weight = 1f)
                    tripList.put(row)
                }
            }
        }

        fun stat(label: String, color: Int, v: () -> Int): LinearLayout {
            val s = card(14, 20)
            val value = s.put(tv("0", 26f, color, fBold))
            s.put(tv(label, 12f, p.muted), top = 2)
            bind { value.text = v().toString() }
            return s
        }
        val sRow = hrow(Gravity.TOP)
        sRow.put(stat("Manuel tetik", p.ink) { journal.manual }, w = 0, h = MATCH, weight = 1f)
        sRow.put(stat("Otomatik tetik", p.accent) { journal.auto }, w = 0, h = MATCH, weight = 1f, left = 8)
        sRow.put(stat("Bağlantı kopması", p.warn) { journal.disconnects }, w = 0, h = MATCH, weight = 1f, left = 8)
        c.put(sRow, top = 18)

        val actions = hrow()
        actions.put(button("Dışa aktar", h = 44) { exportHistory() }, w = 0, weight = 1f)
        actions.put(
            button("Geçmişi temizle", BtnStyle.DANGER, h = 44) {
                AlertDialog.Builder(this)
                    .setMessage(if (demo) "Demo geçmişi silinsin mi?" else "Tüm yerel işlem geçmişi silinsin mi?")
                    .setNegativeButton("Vazgeç", null)
                    .setPositiveButton("Sil") { _, _ -> journal.clear(); refresh() }
                    .show()
            },
            w = 0, weight = 1f, left = 8
        )
        c.put(actions, top = 12)

        val lc = card(6, 22)
        val box = vcol()
        lc.put(box)
        c.put(lc, top = 12)
        var lastKey = ""
        bind {
            val first = journal.entries.firstOrNull()
            val key = "$demo|${journal.entries.size}|${first?.ts}|${first?.text}"
            if (key != lastKey) {
                lastKey = key
                renderLog(box)
            }
        }
    }

    private fun renderLog(box: LinearLayout) {
        box.removeAllViews()
        val list = journal.entries
        if (list.isEmpty()) {
            val empty = vcol().apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(34), 0, dp(34)) }
            empty.put(iconChip(R.drawable.ic_list, p.muted, 52), w = dp(52), h = dp(52))
            empty.put(tv("Henüz kayıt yok", 15f, p.ink, fMed), w = WRAP, top = 12)
            empty.put(tv("Komutlar ve bağlantı olayları burada görünecek.", 13f, p.muted), w = WRAP, top = 2)
            box.put(empty)
            return
        }
        val dayKey = SimpleDateFormat("yyyyMMdd", Locale.getDefault())
        val today = dayKey.format(Date())
        val yesterday = dayKey.format(Date(System.currentTimeMillis() - 86400000L))
        val longDay = SimpleDateFormat("d MMMM, EEEE", Locale.forLanguageTag("tr-TR"))
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        fun dayOf(e: LogEntry): String = if (e.ts == 0L) "" else dayKey.format(Date(e.ts))
        var lastDay = "?"
        list.forEachIndexed { i, e ->
            val day = dayOf(e)
            if (day != lastDay) {
                lastDay = day
                val label = when {
                    day == "" -> "Eski kayıtlar"
                    day == today -> "Bugün"
                    day == yesterday -> "Dün"
                    else -> longDay.format(Date(e.ts))
                }
                box.put(tv(label, 13f, p.muted, fMed).apply { setPadding(dp(12), dp(if (i == 0) 10 else 18), dp(12), dp(2)) })
            }
            val (ic, col) = eventStyle(e.text)
            val r = hrow().apply { setPadding(dp(12), dp(10), dp(12), dp(10)) }
            r.put(iconChip(ic, col, 34), w = dp(34), h = dp(34))
            val txt = vcol()
            txt.put(tv(e.text, 14f, p.ink, fMed))
            if (e.ts != 0L) txt.put(tv(timeFmt.format(Date(e.ts)), 12f, p.faint), top = 2)
            r.put(txt, w = 0, weight = 1f, left = 12)
            box.put(r)
            if (i < list.lastIndex && dayOf(list[i + 1]) == day) box.put(divider(), left = 58)
        }
    }
}
