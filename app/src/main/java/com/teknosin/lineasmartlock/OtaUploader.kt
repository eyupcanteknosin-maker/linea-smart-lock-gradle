package com.teknosin.lineasmartlock

import android.annotation.TargetApi
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Base64
import java.net.HttpURLConnection
import java.net.URL

/**
 * ESP32'nin Wi-Fi'sine (Linea_) uygulama içinden bağlanıp seçilen .bin dosyasını /update adresine yükler.
 * Tarayıcı ve elle Wi-Fi bağlama gerekmez (Android 10+).
 * ui(ilerleme%, mesaj, bitti, başarılı) ana iş parçacığında çağrılır.
 */
class OtaUploader(
    private val ctx: Context,
    private val ui: (Int?, String, Boolean, Boolean) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var cancelled = false
    @Volatile private var finished = false

    private fun post(p: Int?, msg: String, done: Boolean = false, ok: Boolean = false) = main.post { ui(p, msg, done, ok) }

    @TargetApi(29)
    fun start(uri: Uri, ssid: String, wifiPass: String, otaPass: String) {
        if (Build.VERSION.SDK_INT < 29) { post(null, "Android 10 ve üstü gerekir.", true, false); return }
        post(0, "Linea_ Wi-Fi'sine bağlanılıyor… (Android onay penceresi çıkabilir, Bağlan de)")
        val specifier = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(wifiPass).build()
        val request = NetworkRequest.Builder()
            .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
            .setNetworkSpecifier(specifier)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (cancelled || finished) return
                try { cm.bindProcessToNetwork(network) } catch (_: Exception) {}
                Thread { upload(network, uri, otaPass) }.start()
            }
            override fun onUnavailable() {
                finish(false, "Wi-Fi'ye bağlanılamadı. ESP32'nin Wi-Fi'si açık mı, Wi-Fi şifresi doğru mu?")
            }
        }
        callback = cb
        try {
            cm.requestNetwork(request, cb, 45000)
        } catch (e: Exception) {
            finish(false, "Wi-Fi isteği başarısız: ${e.message}")
        }
    }

    fun cancel() {
        cancelled = true
        finish(false, "İptal edildi.")
    }

    private fun finish(ok: Boolean, msg: String) {
        if (finished) return
        finished = true
        try { cm.bindProcessToNetwork(null) } catch (_: Exception) {}
        try { callback?.let { cm.unregisterNetworkCallback(it) } } catch (_: Exception) {}
        post(if (ok) 100 else null, msg, true, ok)
    }

    private fun sizeOf(uri: Uri): Long {
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val i = c.getColumnIndex(OpenableColumns.SIZE)
                    if (i >= 0 && !c.isNull(i)) return c.getLong(i)
                }
            }
        } catch (_: Exception) {}
        return try { ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L } catch (_: Exception) { -1L }
    }

    private fun upload(network: Network, uri: Uri, otaPass: String) {
        var ok = false
        var msg: String
        try {
            val auth = "Basic " + Base64.encodeToString("admin:$otaPass".toByteArray(), Base64.NO_WRAP)
            post(0, "Bağlandı. Kimlik doğrulanıyor…")
            val g = network.openConnection(URL("http://192.168.4.1/update")) as HttpURLConnection
            g.connectTimeout = 10000
            g.readTimeout = 10000
            g.setRequestProperty("Authorization", auth)
            val code = g.responseCode
            g.disconnect()
            if (code == 401) throw Exception("OTA şifresi yanlış")
            if (code != 200) throw Exception("Güncelleme sayfası açılamadı ($code). Yazılım 8.7 veya üstü yüklü mü?")

            val size = sizeOf(uri)
            if (size <= 0) throw Exception("Dosya boyutu okunamadı")
            val boundary = "----LineaOta" + System.currentTimeMillis()
            val head = ("--$boundary\r\nContent-Disposition: form-data; name=\"update\"; filename=\"firmware.bin\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n").toByteArray()
            val tail = "\r\n--$boundary--\r\n".toByteArray()
            val c = network.openConnection(URL("http://192.168.4.1/update")) as HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 10000
            c.readTimeout = 120000
            c.setRequestProperty("Authorization", auth)
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            c.setFixedLengthStreamingMode(head.size.toLong() + size + tail.size.toLong())
            ctx.contentResolver.openInputStream(uri).use { input ->
                if (input == null) throw Exception("Dosya açılamadı")
                c.outputStream.use { out ->
                    out.write(head)
                    val buf = ByteArray(4096)
                    var sent = 0L
                    var lastPct = -1
                    while (true) {
                        if (cancelled) throw Exception("İptal edildi")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        sent += n
                        val pct = (sent * 100 / size).toInt().coerceIn(0, 100)
                        if (pct != lastPct) { lastPct = pct; post(pct, "Yükleniyor… %$pct (bağlantıyı kesme, ESP32'ye dokunma)") }
                    }
                    out.write(tail)
                    out.flush()
                }
            }
            post(100, "Yüklendi, ESP32 yazılımı doğruluyor…")
            val rc = c.responseCode
            val body = (if (rc in 200..299) c.inputStream else c.errorStream)?.readBytes()?.toString(Charsets.UTF_8) ?: ""
            c.disconnect()
            ok = rc == 200 && body.contains("tamam", true)
            msg = if (ok) "Güncelleme tamam. ESP32 yeniden başlıyor; Bluetooth bağlantısı birkaç saniyede geri gelir." else "ESP32 hata döndü ($rc): $body"
        } catch (e: Exception) {
            msg = "Güncelleme başarısız: ${e.message}"
        }
        finish(ok, msg)
    }
}
