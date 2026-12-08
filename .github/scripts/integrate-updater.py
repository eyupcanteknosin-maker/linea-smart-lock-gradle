#!/usr/bin/env python3
from pathlib import Path
import xml.etree.ElementTree as ET

root = Path(".")
main = root / "app/src/main/java/com/teknosin/lineasmartlock/MainActivity.kt"
gradle = root / "app/build.gradle"
manifest = root / "app/src/main/AndroidManifest.xml"
updater_src = Path("android-updater/AppUpdater.kt")
updater_dst = root / "app/src/main/java/com/teknosin/lineasmartlock/AppUpdater.kt"

updater_dst.parent.mkdir(parents=True, exist_ok=True)
updater_dst.write_text(updater_src.read_text(encoding="utf-8"), encoding="utf-8")

text = main.read_text(encoding="utf-8")
anchor = "        showTab(0)\n"
if "AppUpdater(this).check(silent = true)" not in text:
    if anchor not in text:
        raise SystemExit("MainActivity onCreate insertion point not found")
    text = text.replace(anchor, anchor + "        AppUpdater(this).check(silent = true)\n", 1)

settings_anchor = '        title("Ayarlar", "Flaş, röle ve süre ayarları. Değerler ESP32\'de saklanır.")\n'
settings_block = """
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

"""
if "Linea Smart Access güncellemesi" not in text:
    if settings_anchor not in text:
        raise SystemExit("Settings screen insertion point not found")
    text = text.replace(settings_anchor, settings_anchor + settings_block, 1)
main.write_text(text, encoding="utf-8")

g = gradle.read_text(encoding="utf-8")
g = g.replace("versionCode 32", "versionCode 33").replace("versionName '13.1.0-obd-boost'", "versionName '13.2.0-app-updater'")
gradle.write_text(g, encoding="utf-8")

m = manifest.read_text(encoding="utf-8")
if "android.permission.REQUEST_INSTALL_PACKAGES" not in m:
    m = m.replace("<application", '    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />\n    <application', 1)
provider = '''
        <provider
            android:name="androidx.core.content.FileProvider"
            android:authorities="${applicationId}.fileprovider"
            android:exported="false"
            android:grantUriPermissions="true">
            <meta-data
                android:name="android.support.FILE_PROVIDER_PATHS"
                android:resource="@xml/update_file_paths" />
        </provider>
'''
if "androidx.core.content.FileProvider" not in m:
    m = m.replace("</application>", provider + "    </application>")
manifest.write_text(m, encoding="utf-8")

paths = root / "app/src/main/res/xml/update_file_paths.xml"
paths.parent.mkdir(parents=True, exist_ok=True)
paths.write_text('''<?xml version="1.0" encoding="utf-8"?>
<paths xmlns:android="http://schemas.android.com/apk/res/android">
    <cache-path name="app_updates" path="updates/" />
</paths>
''', encoding="utf-8")
print("Updater integrated; versionCode=33, versionName=13.2.0-app-updater")
