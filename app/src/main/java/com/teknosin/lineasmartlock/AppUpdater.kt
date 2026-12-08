package com.teknosin.lineasmartlock

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * GitHub Releases updater. Android still asks the user to confirm installation.
 * The installed app's data is retained because package ID and signing key stay unchanged.
 */
class AppUpdater(private val activity: Activity) {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val prefs = activity.getSharedPreferences("linea_access_pro", Activity.MODE_PRIVATE)

    companion object {
        private const val MANIFEST_URL =
            "https://github.com/eyupcanteknosin-maker/linea-smart-lock-gradle/releases/download/latest/latest.json"
    }

    fun check(silent: Boolean = false) {
        val now = System.currentTimeMillis()
        if (silent && now - prefs.getLong("appUpdateLastCheck", 0L) < 6 * 60 * 60 * 1000L) return
        prefs.edit().putLong("appUpdateLastCheck", now).apply()
        worker.execute {
            try {
                val json = JSONObject(readUrl(MANIFEST_URL))
                val remoteCode = json.getInt("versionCode")
                val remoteName = json.optString("versionName", "Yeni sürüm")
                val apkUrl = json.getString("apkUrl")
                val sha256 = json.getString("sha256").lowercase()
                val notes = json.optString("releaseNotes", "Performans ve kararlılık iyileştirmeleri.")
                val packageInfo = activity.packageManager.getPackageInfo(activity.packageName, 0)
                val currentName = packageInfo.versionName ?: "Bilinmiyor"
                val currentCode = if (android.os.Build.VERSION.SDK_INT >= 28) {
                    packageInfo.longVersionCode.toInt()
                } else {
                    @Suppress("DEPRECATION")
                    packageInfo.versionCode
                }
                main.post {
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    if (remoteCode > currentCode) {
                        showUpdate(remoteName, remoteCode, currentName, currentCode, apkUrl, sha256, notes)
                    } else if (!silent) {
                        showVersionStatus(currentName, currentCode, remoteName, remoteCode)
                    }
                }
            } catch (e: Exception) {
                if (!silent) main.post {
                    if (!activity.isFinishing) Toast.makeText(activity, "Güncelleme kontrol edilemedi: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showVersionStatus(installedName: String, installedCode: Int, remoteName: String, remoteCode: Int) {
        val status = when {
            remoteCode == installedCode -> "Sürüm kodları aynı. Uygulama güncel."
            else -> "DİKKAT: GitHub'daki yayın telefondaki sürümden daha eski görünüyor. Yayın dosyasını kontrol etmek gerekiyor."
        }
        AlertDialog.Builder(activity)
            .setTitle("Sürüm bilgisi")
            .setMessage(
                "Telefondaki sürüm: $installedName (kod: $installedCode)\n" +
                    "GitHub'daki sürüm: $remoteName (kod: $remoteCode)\n\n$status"
            )
            .setPositiveButton("Tamam", null)
            .show()
    }

    private fun showUpdate(
        name: String,
        code: Int,
        installedName: String,
        installedCode: Int,
        apkUrl: String,
        sha256: String,
        notes: String
    ) {
        AlertDialog.Builder(activity)
            .setTitle("Güncelleme mevcut: $name")
            .setMessage(
                "Telefondaki sürüm: $installedName (kod: $installedCode)\n" +
                    "Yeni sürüm: $name (kod: $code)\n\n$notes\n\nYeni APK indirilsin mi?"
            )
            .setNegativeButton("Daha sonra", null)
            .setPositiveButton("İndir ve yükle") { _, _ -> download(apkUrl, sha256, name) }
            .show()
    }

    private fun download(apkUrl: String, expectedHash: String, versionName: String) {
        Toast.makeText(activity, "Güncelleme indiriliyor…", Toast.LENGTH_SHORT).show()
        worker.execute {
            var file: File? = null
            try {
                val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                    requestMethod = "GET"
                }
                try {
                    conn.connect()
                    if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
                    val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
                    file = File(dir, "linea-update.apk")
                    conn.inputStream.use { input ->
                        FileOutputStream(file!!).use { output -> input.copyTo(output) }
                    }
                } finally { conn.disconnect() }

                val actual = MessageDigest.getInstance("SHA-256").digest(file!!.readBytes())
                    .joinToString("") { "%02x".format(it) }
                if (!actual.equals(expectedHash, ignoreCase = true)) error("SHA-256 doğrulaması başarısız")

                main.post {
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    if (android.os.Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
                        AlertDialog.Builder(activity)
                            .setTitle("Yükleme izni gerekli")
                            .setMessage("Android, bu uygulamanın indirdiği güncellemeyi yüklemesine izin vermiyor. Açılan ekranda 'Bu kaynaktan izin ver' seçeneğini etkinleştirip geri dönün, sonra güncellemeyi yeniden kontrol edin.")
                            .setPositiveButton("Ayarları aç") { _, _ ->
                                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:${activity.packageName}")))
                            }
                            .setNegativeButton("İptal", null).show()
                    } else {
                        install(file!!)
                    }
                }
            } catch (e: Exception) {
                main.post {
                    if (!activity.isFinishing) Toast.makeText(activity,
                        "Güncelleme indirilemedi: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun install(apk: File) {
        try {
            val uri = FileProvider.getUriForFile(activity,
                "${activity.packageName}.fileprovider", apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(activity, "Kurulum başlatılamadı: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun readUrl(address: String): String {
        val conn = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12000
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
        }
        return try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally { conn.disconnect() }
    }
}
