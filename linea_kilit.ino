/*
 * LINEA SMART ACCESS V9.0
 * ESP32 Dev Module | BLE + Wi-Fi AP
 * BLE device name : Linea_
 * Wi-Fi SSID      : Linea_
 * Relay outputs   : GPIO25 lock, GPIO26 hazard, GPIO27 trunk, GPIO14 configurable
 * Relay logic     : Active LOW (HIGH = idle, LOW = energized)
 *
 * IMPORTANT:
 * - Never connect ESP32 GPIO directly to vehicle wiring.
 * - Use an isolated relay dry contact across the vehicle's lock trigger wires.
 * - The vehicle does not report lock state. `assumedOpen` is only a software
 *   estimate and can become wrong if the key/remote is used independently.
 * - Proximity automation is OFF by default and only runs after a manual pulse
 *   establishes an assumed state. Disconnect never triggers the relay.
 */

#include <WiFi.h>
#include <WebServer.h>
#include <BLEDevice.h>
#include <BLEUtils.h>
#include <BLEServer.h>
#include <esp_gap_ble_api.h>
#include <Preferences.h>
#include <Update.h>   // Kablosuz (OTA) güncelleme

static const char* DEVICE_NAME = "Linea_";
static const char* FIRMWARE_VERSION = "9.0.5";
static const char* WIFI_SSID = "Linea_";
// OTA güncelleme sayfası (http://192.168.4.1/update) için kullanıcı adı / şifre.
// KURULUMDAN ÖNCE İKİ ŞİFREYİ DE DEĞİŞTİR.
static const char* OTA_USER = "admin";
static const char* OTA_PASSWORD = "linea-ota-degistir";
static const char* WIFI_PASSWORD = "12345678password"; // Change before installation.
static constexpr uint8_t RELAY_PIN = 25;
static constexpr uint8_t TRUNK_RELAY_PIN = 27;  // Bagaj açma rölesi (kısa darbe, kilidi serbest bırakır)
static constexpr uint8_t HAZARD_RELAY_PIN = 26; // Dörtlü rölesi
static constexpr uint8_t SPARE_RELAY_PIN = 14;  // IN4: mevcut yedek röle, davranışı korunur
// İki bağımsız çıkış; GPIO12 boot-strapping pinidir ve harici 10k pulldown ister.
static constexpr uint8_t AUX13_PIN = 13;
static constexpr uint8_t AUX12_PIN = 12;
static constexpr uint16_t AUX_PULSE_MS = 350;
static constexpr bool RELAY_ACTIVE_HIGH = false; // Yeni 4'lü kart: LOW aktif, HIGH pasif
uint16_t relayPulseMs = 800;   // Kilit rölesi darbe süresi (kalıcı, 200..3000)
static constexpr uint32_t RELAY_COOLDOWN_MS = 1800;
static constexpr uint32_t RSSI_INTERVAL_MS = 500;
static constexpr uint32_t WIFI_IDLE_TIMEOUT_MS = 120000;

static const char* SERVICE_UUID = "4fafc201-1fb5-459e-8fcc-c5c9c331914b";
static const char* CHARACTERISTIC_UUID = "beb5483e-36e1-4688-b7f5-ea07361b26a8";

WebServer server(80);
uint32_t otaArmedUntil = 0;   // yalnızca doğrulanmış /update ziyaretinden sonra 3 dk yükleme kabul edilir
bool otaOk = false;
Preferences prefs;
BLECharacteristic* commandCharacteristic = nullptr;
esp_bd_addr_t connectedAddress = {0};

bool bleConnected = false;
bool handoverInProgress = false;
uint16_t activeConnId = 0xFFFF;
bool automationEnabled = false; // fail-safe default
bool wifiActive = false;
bool wifiPersistent = false;
bool relayActive = false;
// GPIO27: bagaj açma darbesi (bloklamayan)
uint16_t trunkPulseMs = 800;                           // kalıcı, 200..3000
static constexpr uint32_t TRUNK_COOLDOWN_MS = 3000;
bool trunkActive = false;
uint32_t trunkStartedAt = 0;
uint32_t lastTrunkAt = 0;
// GPIO26: dörtlü DÜĞMESİ taklidi. Araçtaki düğme gibi çalışır:
// kısa basış AÇAR, bir basış daha BIRAKIR. (Röle sürekli kapalı tutulmaz.)
uint16_t hazardPressMs = 300;                         // röle dörtlü düğmesine kaç ms bassın (kalıcı, 100..1500)
uint16_t hazardStartDelayMs = 0;                      // kilit darbesinden kaç ms sonra flaş başlasın (kalıcı, 0..3000)
bool hazardStartPending = false;
uint32_t hazardStartAt = 0;
uint8_t hazardPendingN = 0;
static constexpr uint32_t HAZARD_MAX_ON_MS = 600000;  // güvenlik: en fazla 10 dk açık kalır
uint16_t hazardCycleMs = 660;                         // aracın bir flaş (yan+sön) süresi (kalıcı, 400..1200)
bool hazardOn = false;                                // TAHMİNİ durum (araçtan geri bildirim yok)
bool hazardPulseActive = false;
uint32_t hazardPulseEndAt = 0;
bool hazardAutoOffPending = false;                    // flaş bitince kendiliğinden kapat
uint32_t hazardAutoOffAt = 0;
uint32_t hazardOnSince = 0;
// Otomasyon ayarları (kalıcı)
uint8_t autoMode = 0;            // 0: yaklaşınca aç + uzaklaşınca kilitle, 1: sadece aç, 2: sadece kilitle
uint8_t rssiConfirmations = 4;   // art arda kaç ölçüm eşiği aşmalı (2..10)
uint16_t autoCooldownSec = 10;   // iki otomatik tetik arası en az süre (3..120 sn)
bool autoFlash = true;           // otomatik tetikte dörtlü flaş
uint32_t lastAutoAt = 0;
uint8_t flashOpenCount = 1;      // Kilit AÇILIRKEN dörtlü flaş sayısı (0..5, 0 = kapalı)
uint8_t flashLockCount = 2;
bool hornEnabled = false;         // Korna otomasyonu varsayılan kapalı
bool hornOnLock = true;
bool hornOnUnlock = true;
bool fullPower = true;           // Tam güç: BLE/Wi-Fi verici gücü maksimum, işlemci 240 MHz (kalıcı)
bool awayLock = true;            // Uzaklaşırken bağlantı kopsa da (aradaki bölgeden) kilitle
uint8_t awayDelaySec = 4;        // Kopmadan kaç sn sonra kilitlensin (2..30)
uint8_t lostLockMin = 0;         // Telefon hiç geri gelmezse kaç dk sonra kilitle (0 = kapalı, 1..60)
int rssiBuf[5] = {0, 0, 0, 0, 0};  // Medyan filtresi (anlık dalgalanmayı bastırır)
uint8_t rssiBufN = 0, rssiBufIdx = 0;
int lastLinkRssi = 0;            // Bağlantı koptuğundaki son filtreli RSSI
uint32_t disconnectedAt = 0;
bool awayPending = false;
uint32_t awayAt = 0;
bool lostLockDone = true;      // Kilitlenirken dörtlü flaş sayısı (0..5, 0 = kapalı)
bool stateKnown = false;
bool assumedOpen = false;
int nearRssi = -65;
int farRssi = -82;
int currentRssi = 0;
uint8_t nearCount = 0;
uint8_t farCount = 0;
uint32_t relayStartedAt = 0;
uint32_t lastRelayAt = 0;
uint32_t lastRssiAt = 0;
uint32_t wifiStartedAt = 0;
String lastEvent = "Hazir";
uint32_t eventCounter = 0;
struct GpioConfig {
  uint8_t pin;
  bool activeLow;
  String name;
  uint16_t pulseMs;
  uint8_t repeatCount;
  uint16_t intervalMs;
  uint8_t phase; // 0 idle, 1 pulse, 2 gap
  uint8_t completed;
  uint32_t phaseAt;
  uint16_t activePulseMs;
  uint8_t activeRepeatCount;
  uint16_t activeIntervalMs;
};
GpioConfig gpioOutputs[3] = {
  {14, true, "KORNA", 200, 1, 300, 0, 0, 0, 200, 1, 300},
  {13, false, "GPIO 13", 150, 1, 300, 0, 0, 0, 150, 1, 300},
  {12, false, "GPIO 12", 150, 1, 300, 0, 0, 0, 150, 1, 300}
};
uint16_t hornLockPulseMs=150, hornUnlockPulseMs=150;
uint8_t hornLockRepeatCount=2, hornUnlockRepeatCount=1;
uint16_t hornLockIntervalMs=300, hornUnlockIntervalMs=300;

static inline uint8_t relayLevel(bool active) {
  return (active == RELAY_ACTIVE_HIGH) ? HIGH : LOW;
}

static inline void relayWrite(bool active) {
  digitalWrite(RELAY_PIN, relayLevel(active));
}

static inline void trunkRelayWrite(bool active) {
  digitalWrite(TRUNK_RELAY_PIN, relayLevel(active));
}

static inline void hazardRelayWrite(bool active) {
  digitalWrite(HAZARD_RELAY_PIN, relayLevel(active));
}

// GPIO12 is a boot-strapping pin: keep it LOW through reset/boot.
// Fit an external 10k base-to-emitter pulldown on its transistor.
static inline void initAuxOutputSafe(uint8_t pin) {
  pinMode(pin, INPUT);
  digitalWrite(pin, LOW);
  pinMode(pin, OUTPUT);
  digitalWrite(pin, LOW);
}

// Active-LOW röle kartında HIGH = PASİF.
// Önce giriş modunda dahili pull-up açılır; ardından HIGH çıkış mandalı
// hazırlanıp OUTPUT'a geçilir. Böylece setup içindeki geçişte LOW darbesi
// oluşturma riski azaltılır. Reset/ROM başlangıcındaki süre için harici
// pull-up gerekebilir; yazılım tek başına o aralığı garanti edemez.
static inline void initRelayOutput(uint8_t pin) {
  pinMode(pin, INPUT_PULLUP);
  digitalWrite(pin, HIGH);
}

static void initAllRelayOutputsSafe() {
  // Önce bütün röle girişlerini aynı anda pasif seviyeye bias et.
  initRelayOutput(RELAY_PIN);
  initRelayOutput(TRUNK_RELAY_PIN);
  initRelayOutput(HAZARD_RELAY_PIN);
  initRelayOutput(SPARE_RELAY_PIN);
  // Separate transistor outputs; do not alter the four existing relay-card pins.
  initAuxOutputSafe(AUX13_PIN);
  initAuxOutputSafe(AUX12_PIN);
  delay(5);

  // HIGH mandalı hazırlandıktan sonra çıkış sürücüsünü etkinleştir.
  digitalWrite(RELAY_PIN, HIGH);
  digitalWrite(TRUNK_RELAY_PIN, HIGH);
  digitalWrite(HAZARD_RELAY_PIN, HIGH);
  digitalWrite(SPARE_RELAY_PIN, HIGH);
  pinMode(RELAY_PIN, OUTPUT);
  pinMode(TRUNK_RELAY_PIN, OUTPUT);
  pinMode(HAZARD_RELAY_PIN, OUTPUT);
  pinMode(SPARE_RELAY_PIN, OUTPUT);
  digitalWrite(RELAY_PIN, HIGH);
  digitalWrite(TRUNK_RELAY_PIN, HIGH);
  digitalWrite(HAZARD_RELAY_PIN, HIGH);
  digitalWrite(SPARE_RELAY_PIN, HIGH);

  // Yazılım durumlarını da fiziksel pasif durumla eşitle.
  relayActive = false;
  trunkActive = false;
  hazardPulseActive = false;
  hazardStartPending = false;
  hazardAutoOffPending = false;
  hazardOn = false;
}

void saveSettings() {
  prefs.begin("linea-v6", false);
  prefs.putBool("auto", automationEnabled);
  prefs.putBool("wifiKeep", wifiPersistent);
  prefs.putInt("near", nearRssi);
  prefs.putInt("far", farRssi);
  prefs.putUChar("amode", autoMode);
  prefs.putUChar("conf", rssiConfirmations);
  prefs.putUShort("acd", autoCooldownSec);
  prefs.putBool("aflash", autoFlash);
  prefs.putUShort("pms", relayPulseMs);
  prefs.putUShort("hcyc", hazardCycleMs);
  prefs.putUShort("tms", trunkPulseMs);
  prefs.putUChar("fop", flashOpenCount);
  prefs.putUChar("flk", flashLockCount);
  prefs.putBool("awl", awayLock);
  prefs.putBool("hn", hornEnabled);
  prefs.putBool("hl", hornOnLock);
  prefs.putBool("hu", hornOnUnlock);
  prefs.putUShort("hlp", hornLockPulseMs); prefs.putUChar("hlr", hornLockRepeatCount); prefs.putUShort("hli", hornLockIntervalMs);
  prefs.putUShort("hup", hornUnlockPulseMs); prefs.putUChar("hur", hornUnlockRepeatCount); prefs.putUShort("hui", hornUnlockIntervalMs);
  prefs.putBool("fpw", fullPower);
  prefs.putUShort("hpr", hazardPressMs);
  prefs.putUShort("hdl", hazardStartDelayMs);
  prefs.putUChar("awd", awayDelaySec);
  prefs.putUChar("llm", lostLockMin);
  for (uint8_t i = 0; i < 3; i++) {
    const String suffix = String(i);
    prefs.putString((String("g") + suffix + "n").c_str(), gpioOutputs[i].name);
    prefs.putUShort((String("g") + suffix + "p").c_str(), gpioOutputs[i].pulseMs);
    prefs.putUChar((String("g") + suffix + "r").c_str(), gpioOutputs[i].repeatCount);
    prefs.putUShort((String("g") + suffix + "i").c_str(), gpioOutputs[i].intervalMs);
  }
  prefs.end();
}

void loadSettings() {
  prefs.begin("linea-v6", true);
  automationEnabled = prefs.getBool("auto", false);
  wifiPersistent = prefs.getBool("wifiKeep", false);
  nearRssi = prefs.getInt("near", -65);
  farRssi = prefs.getInt("far", -82);
  autoMode = prefs.getUChar("amode", 0);
  rssiConfirmations = prefs.getUChar("conf", 4);
  autoCooldownSec = prefs.getUShort("acd", 10);
  autoFlash = prefs.getBool("aflash", true);
  relayPulseMs = prefs.getUShort("pms", 800);
  hazardCycleMs = prefs.getUShort("hcyc", 660);
  trunkPulseMs = prefs.getUShort("tms", 800);
  flashOpenCount = prefs.getUChar("fop", 1);
  flashLockCount = prefs.getUChar("flk", 2);
  awayLock = prefs.getBool("awl", true);
  hornEnabled = prefs.getBool("hn", false);
  hornOnLock = prefs.getBool("hl", true);
  hornOnUnlock = prefs.getBool("hu", true);
  hornLockPulseMs=prefs.getUShort("hlp",150); hornLockRepeatCount=prefs.getUChar("hlr",2); hornLockIntervalMs=prefs.getUShort("hli",300);
  hornUnlockPulseMs=prefs.getUShort("hup",150); hornUnlockRepeatCount=prefs.getUChar("hur",1); hornUnlockIntervalMs=prefs.getUShort("hui",300);
  fullPower = prefs.getBool("fpw", true);
  hazardPressMs = prefs.getUShort("hpr", 300);
  hazardStartDelayMs = prefs.getUShort("hdl", 0);
  awayDelaySec = prefs.getUChar("awd", 4);
  lostLockMin = prefs.getUChar("llm", 0);
  const char* defaults[3] = {"KORNA", "GPIO 13", "GPIO 12"};
  for (uint8_t i = 0; i < 3; i++) {
    const String suffix = String(i);
    gpioOutputs[i].name = prefs.getString((String("g") + suffix + "n").c_str(), defaults[i]);
    gpioOutputs[i].pulseMs = prefs.getUShort((String("g") + suffix + "p").c_str(), 150);
    gpioOutputs[i].repeatCount = prefs.getUChar((String("g") + suffix + "r").c_str(), 1);
    gpioOutputs[i].intervalMs = prefs.getUShort((String("g") + suffix + "i").c_str(), 300);
    if (gpioOutputs[i].pulseMs < 50 || gpioOutputs[i].pulseMs > 3000) gpioOutputs[i].pulseMs = 150;
    if (gpioOutputs[i].repeatCount > 10) gpioOutputs[i].repeatCount = 1;
    if (gpioOutputs[i].intervalMs < 50 || gpioOutputs[i].intervalMs > 5000) gpioOutputs[i].intervalMs = 300;
  }
  prefs.end();
  if (autoMode > 2) autoMode = 0;
  if (rssiConfirmations < 2 || rssiConfirmations > 10) rssiConfirmations = 4;
  if (autoCooldownSec < 3 || autoCooldownSec > 120) autoCooldownSec = 10;
  if (relayPulseMs < 200 || relayPulseMs > 3000) relayPulseMs = 800;
  if (hazardCycleMs < 400 || hazardCycleMs > 1200) hazardCycleMs = 660;
  if (trunkPulseMs < 200 || trunkPulseMs > 3000) trunkPulseMs = 800;
  if (flashOpenCount > 5) flashOpenCount = 1;
  if (flashLockCount > 5) flashLockCount = 2;
  if (awayDelaySec < 2 || awayDelaySec > 30) awayDelaySec = 4;
  if (lostLockMin > 60) lostLockMin = 0;
  if (hazardPressMs < 100 || hazardPressMs > 1500) hazardPressMs = 300;
  if (hazardStartDelayMs > 3000) hazardStartDelayMs = 0;
  if (nearRssi < -90 || nearRssi > -35) nearRssi = -65;
  if (farRssi < -100 || farRssi > -50) farRssi = -82;
  if (farRssi >= nearRssi - 4) { nearRssi = -65; farRssi = -82; }
  // Do not restore a lock state after reboot: physical state is unknown.
  stateKnown = false;
}

String makeStatus() {
  String s;
  s.reserve(340);
  s += "FW:"; s += FIRMWARE_VERSION; s += ";";
  s += "UPTIME:"; s += String(millis() / 1000UL); s += ";";
  s += "HEAP:"; s += String(ESP.getFreeHeap()); s += ";";
  s += "WIFI:"; s += wifiActive ? "ACIK;" : "KAPALI;";
  s += "AUTO:"; s += automationEnabled ? "ACIK;" : "KAPALI;";
  s += "LOCK_ESTIMATE:";
  s += !stateKnown ? "BILINMIYOR;" : (assumedOpen ? "ACIK;" : "KILITLI;");
  s += "RELAY:"; s += relayActive ? "AKTIF;" : "PASIF;";
  s += "HAZARD:"; s += hazardOn ? "AKTIF;" : "PASIF;";
  s += "HZM:";
  s += hazardOn ? (hazardAutoOffPending ? "FLASH;" : "SABIT;") : "KAPALI;";
  // Ayarlar tek paket: PM,TM,FO,FL,HC,AM,CF,CD,AF,AL,AD,LL,PW,HP,HD (BLE paketi 244 baytı aşmasın)
  s += "CFG:";
  s += String(relayPulseMs); s += ","; s += String(trunkPulseMs); s += ",";
  s += String(flashOpenCount); s += ","; s += String(flashLockCount); s += ",";
  s += String(hazardCycleMs); s += ","; s += String(autoMode); s += ",";
  s += String(rssiConfirmations); s += ","; s += String(autoCooldownSec); s += ",";
  s += autoFlash ? "1," : "0,";
  s += awayLock ? "1," : "0,";
  s += String(awayDelaySec); s += ","; s += String(lostLockMin); s += ",";
  s += fullPower ? "1," : "0,";
  s += String(hazardPressMs); s += ","; s += String(hazardStartDelayMs); s += ";";
  s += "NEAR:"; s += String(nearRssi); s += ";";
  s += "FAR:"; s += String(farRssi); s += ";";
  s += "EVENT_ID:"; s += String(eventCounter); s += ";";
  s += "EVENT:"; s += lastEvent; s += ";";
  return s;
}

void publishStatus() {
  if (!commandCharacteristic) return;
  String status = makeStatus();
  commandCharacteristic->setValue(status.c_str());
  if (bleConnected) commandCharacteristic->notify();
  // Keep the existing status packet within its MTU budget; labels use a second short notification.
  String names;
  for (uint8_t i = 0; i < 3; i++) {
    names += "GPIO" + String(gpioOutputs[i].pin) + "_CFG:";
    names += gpioOutputs[i].name + "," + String(gpioOutputs[i].pulseMs) + ",";
    names += String(gpioOutputs[i].repeatCount) + "," + String(gpioOutputs[i].intervalMs) + ";";
  }
  names += "HORN:"; names += hornEnabled ? "1," : "0,"; names += hornOnLock ? "1," : "0,"; names += hornOnUnlock ? "1;" : "0;";
  names += "HORN_CFG:" + String(hornLockPulseMs)+","+String(hornLockRepeatCount)+","+String(hornLockIntervalMs)+","+String(hornUnlockPulseMs)+","+String(hornUnlockRepeatCount)+","+String(hornUnlockIntervalMs)+";";
  commandCharacteristic->setValue(names.c_str());
  if (bleConnected) commandCharacteristic->notify();
  commandCharacteristic->setValue(status.c_str());
}

void setEvent(const String& eventName) {
  lastEvent = eventName;
  prefs.begin("linea-v6", false);
  eventCounter = prefs.getUInt("eventSeq", 0) + 1;
  prefs.putUInt("eventSeq", eventCounter);
  prefs.end();
  Serial.println(eventName);
  publishStatus();
}

void writeGpioOutput(GpioConfig& output, bool active) {
  const uint8_t level = output.activeLow ? (active ? LOW : HIGH) : (active ? HIGH : LOW);
  digitalWrite(output.pin, level);
}

void triggerGpioConfigured(uint8_t index, uint16_t pulseMs, uint8_t repeatCount, uint16_t intervalMs) {
  if (index >= 3) return;
  GpioConfig& output = gpioOutputs[index];
  if (output.phase != 0) { setEvent("RED: " + output.name + " zaten çalışıyor"); return; }
  output.activePulseMs=pulseMs; output.activeRepeatCount=max((uint8_t)1,repeatCount); output.activeIntervalMs=intervalMs;
  output.completed=0; output.phase=1; output.phaseAt=millis(); writeGpioOutput(output,true); setEvent(output.name+" tetiklendi");
}
void triggerGpio(uint8_t index) { if(index<3) { GpioConfig& o=gpioOutputs[index]; triggerGpioConfigured(index,o.pulseMs,o.repeatCount,o.intervalMs); } }

void serviceAuxOutputs() {
  const uint32_t now = millis();
  for (uint8_t i = 0; i < 3; i++) {
    GpioConfig& output = gpioOutputs[i];
    if (output.phase == 1 && now - output.phaseAt >= output.activePulseMs) {
      writeGpioOutput(output, false);
      output.completed++;
      if (output.completed >= output.activeRepeatCount) {
        output.phase = 0;
      } else {
        output.phase = 2;
        output.phaseAt = now;
      }
    } else if (output.phase == 2 && now - output.phaseAt >= output.activeIntervalMs) {
      output.phase = 1;
      output.phaseAt = now;
      writeGpioOutput(output, true);
    }
  }
}

bool pulseRelay(const String& source) {
  const uint32_t now = millis();
  if (relayActive) { setEvent("RED: Role zaten aktif"); return false; }
  if (lastRelayAt && now - lastRelayAt < RELAY_COOLDOWN_MS + relayPulseMs) {
    setEvent("RED: Role soguma suresinde"); return false;
  }
  relayWrite(true);
  relayActive = true;
  relayStartedAt = now;
  lastRelayAt = now;
  // This is an estimate only; vehicle has no lock-state feedback.
  assumedOpen = !assumedOpen;
  stateKnown = true;
  setEvent("ROLE DARBE: " + source);
  return true;
}

void serviceRelay() {
  if (relayActive && millis() - relayStartedAt >= relayPulseMs) {
    relayWrite(false);
    relayActive = false;
    setEvent("Role darbesi tamamlandi");
  }
}

void startWifi(bool persistent) {
  wifiPersistent = persistent;
  if (!wifiActive) {
    WiFi.mode(WIFI_AP);
    WiFi.setSleep(false);
    const bool apStarted = WiFi.softAP(WIFI_SSID, WIFI_PASSWORD);
    if (apStarted) WiFi.setTxPower(fullPower ? WIFI_POWER_19_5dBm : WIFI_POWER_11dBm);
    if (!apStarted) { WiFi.mode(WIFI_OFF); wifiActive = false; setEvent("HATA: Wi-Fi erisim noktasi baslatilamadi"); return; }
    server.begin();
    wifiActive = true;
  }
  wifiStartedAt = millis();
  saveSettings();
  setEvent(String("Wi-Fi aktif: ") + WIFI_SSID + " / 192.168.4.1");
}

void stopWifi() {
  if (wifiActive) {
    server.stop();
    WiFi.softAPdisconnect(true);
    WiFi.mode(WIFI_OFF);
    wifiActive = false;
  }
  wifiPersistent = false;
  saveSettings();
  setEvent("Wi-Fi kapatildi");
}

void enableAutomation(bool enabled) {
  automationEnabled = enabled;
  nearCount = farCount = 0;
  saveSettings();
  if (enabled && !stateKnown) setEvent("AUTO acik: once manuel tetikleme ile durum tahmini baslatilmali");
  else setEvent(enabled ? "Yakinlik otomasyonu acildi" : "Yakinlik otomasyonu kapatildi");
}

// Dörtlü düğmesine KISA BASIŞ: araç durumu değiştirir (açıksa kapatır, kapalıysa açar).
void pressHazardButton() {
  if (hazardPulseActive) return;
  hazardRelayWrite(true);
  hazardPulseActive = true;
  hazardPulseEndAt = millis() + hazardPressMs;
  hazardOn = !hazardOn;
  if (hazardOn) hazardOnSince = millis();
}

// Dörtlüyü istenen duruma getirir (zaten o durumdaysa basmaz).
void setHazard(bool on, const String& source) {
  hazardAutoOffPending = false;
  if (hazardPulseActive) { setEvent("DÖRTLÜ MEŞGUL: kısa süre sonra tekrar dene"); return; }
  if (hazardOn == on) { setEvent(String("DÖRTLÜ ZATEN ") + (on ? "AÇIK: " : "KAPALI: ") + source); return; }
  pressHazardButton();
  setEvent(String("DÖRTLÜ ") + (on ? "AÇILDI: " : "KAPATILDI: ") + source);
}

// n flaşı hemen başlatır: dörtlüyü açar, n flaş sonra kendiliğinden kapatır.
void beginHazardFlashNow(uint8_t n, const String& source) {
  pressHazardButton();
  hazardAutoOffPending = true;
  // Aracın flaş döngüsünün "sönük" fazında kapat: tam n flaş görünür.
  hazardAutoOffAt = millis() + (uint32_t)n * hazardCycleMs - hazardCycleMs / 3;
  setEvent(String("DÖRTLÜ FLAŞ: ") + String(n) + " kez / " + source);
}

// n flaş: ayarlıysa kilit darbesinden sonra bekleyip başlatır (araç kilit olayını işlerken düğmeyi görmezden gelebilir).
void startHazardFlash(uint8_t n, const String& source) {
  if (n == 0) return;
  if (hazardOn || hazardPulseActive || hazardStartPending) {
    setEvent("DÖRTLÜ FLAŞ ATLANDI: dörtlü zaten açık ya da meşgul");
    return;
  }
  if (hazardStartDelayMs == 0) { beginHazardFlashNow(n, source); return; }
  hazardStartPending = true;
  hazardStartAt = millis() + hazardStartDelayMs;
  hazardPendingN = n;
}

bool triggerCentralLock(const String& source, bool flash = true) {
  if (!pulseRelay(source)) return false;
  // Korna, flaşörden bağımsızdır ve yalnızca kullanıcı etkinleştirdiyse çalışır.
  const bool unlocking = assumedOpen;
  if (hornEnabled && (unlocking ? hornOnUnlock : hornOnLock)) {
    if(unlocking) triggerGpioConfigured(0,hornUnlockPulseMs,hornUnlockRepeatCount,hornUnlockIntervalMs);
    else triggerGpioConfigured(0,hornLockPulseMs,hornLockRepeatCount,hornLockIntervalMs);
  }
  if (flash) startHazardFlash(unlocking ? flashOpenCount : flashLockCount, unlocking ? "KİLİT AÇILDI" : "KİLİTLENDİ");
  return true;
}

void openTrunk(const String& source) {
  const uint32_t now = millis();
  if (trunkActive) { setEvent("BAGAJ: darbe zaten sürüyor"); return; }
  if (lastTrunkAt && now - lastTrunkAt < TRUNK_COOLDOWN_MS) { setEvent("BAGAJ RED: soğuma süresinde"); return; }
  trunkRelayWrite(true);
  trunkActive = true;
  trunkStartedAt = now;
  lastTrunkAt = now;
  setEvent(String("BAGAJ AÇMA DARBESİ: ") + source);
}

void serviceTrunk() {
  if (trunkActive && millis() - trunkStartedAt >= trunkPulseMs) {
    trunkRelayWrite(false);
    trunkActive = false;
  }
}

void serviceAway() {
  const uint32_t now = millis();
  if (bleConnected) { awayPending = false; return; }
  if (awayPending && (int32_t)(now - awayAt) >= 0) {
    awayPending = false;
    if (automationEnabled && stateKnown && assumedOpen && autoMode != 1 && !relayActive) {
      if (triggerCentralLock("BLE uzaklasma (baglanti koptu)", autoFlash)) lastAutoAt = now;
    }
  }
  if (!lostLockDone && lostLockMin > 0 && disconnectedAt != 0 && now - disconnectedAt >= (uint32_t)lostLockMin * 60000UL) {
    lostLockDone = true;
    if (automationEnabled && stateKnown && assumedOpen && autoMode != 1 && !relayActive) {
      if (triggerCentralLock("BLE kayip (uzun sure baglanti yok)", autoFlash)) lastAutoAt = now;
    }
  }
}

void serviceHazardSequence() {
  const uint32_t now = millis();
  if (hazardStartPending && (int32_t)(now - hazardStartAt) >= 0) {
    hazardStartPending = false;
    if (!hazardOn && !hazardPulseActive) beginHazardFlashNow(hazardPendingN, "gecikmeli");
  }
  if (hazardPulseActive && (int32_t)(now - hazardPulseEndAt) >= 0) {
    hazardRelayWrite(false);
    hazardPulseActive = false;
  }
  if (hazardAutoOffPending && !hazardPulseActive && (int32_t)(now - hazardAutoOffAt) >= 0) {
    hazardAutoOffPending = false;
    if (hazardOn) { pressHazardButton(); setEvent("DÖRTLÜ FLAŞ TAMAMLANDI"); }
  }
  if (hazardOn && !hazardAutoOffPending && !hazardPulseActive && now - hazardOnSince > HAZARD_MAX_ON_MS) {
    pressHazardButton();
    setEvent("DÖRTLÜ ZAMAN AŞIMI: 10 dk sonra kapatıldı");
  }
}

void processCommand(String command) {
  command.trim();
  String lower = command; lower.toLowerCase();
  Serial.print("BLE CMD: "); Serial.println(lower);

  if (lower.startsWith("horn_lock_cfg:") || lower.startsWith("horn_unlock_cfg:")) {
    bool u=lower.startsWith("horn_unlock_cfg:"); String v=lower.substring(u?16:14);
    int a=v.indexOf(','), b=a<0?-1:v.indexOf(',',a+1);
    if(a>0 && b>a) { int p=v.substring(0,a).toInt(), r=v.substring(a+1,b).toInt(), g=v.substring(b+1).toInt();
      if(p>=50&&p<=3000&&r>=0&&r<=10&&g>=50&&g<=5000) { if(u){hornUnlockPulseMs=p;hornUnlockRepeatCount=r;hornUnlockIntervalMs=g;}else{hornLockPulseMs=p;hornLockRepeatCount=r;hornLockIntervalMs=g;} saveSettings(); publishStatus(); setEvent(u?"Kilit açma korna ayarı kaydedildi":"Kilitleme korna ayarı kaydedildi"); }
      else setEvent("HATA: Korna ayarı sınır dışında");
    } else setEvent("HATA: Korna ayarı eksik"); return;
  }
  if (lower.startsWith("horn:")) {
    String v = lower.substring(5);
    int a = v.indexOf(','), b = a < 0 ? -1 : v.indexOf(',', a + 1);
    if (a > 0 && b > a) {
      int en = v.substring(0, a).toInt(), lk = v.substring(a + 1, b).toInt(), ul = v.substring(b + 1).toInt();
      if ((en == 0 || en == 1) && (lk == 0 || lk == 1) && (ul == 0 || ul == 1)) {
        hornEnabled = en; hornOnLock = lk; hornOnUnlock = ul; saveSettings();
        setEvent(hornEnabled ? "Korna otomasyonu etkin" : "Korna otomasyonu kapalı");
      } else setEvent("HATA: Korna ayarı geçersiz");
    } else setEvent("HATA: Korna ayarı eksik");
    return;
  }
  if (lower.startsWith("gpio")) {
    int pin = lower.substring(4).toInt();
    int index = pin == 14 ? 0 : (pin == 13 ? 1 : (pin == 12 ? 2 : -1));
    if (index >= 0) {
      GpioConfig& output = gpioOutputs[index];
      const int colon = command.indexOf(':');
      const String field = lower.substring(0, colon < 0 ? lower.length() : colon);
      String value = colon < 0 ? "" : command.substring(colon + 1);
      value.trim();
      bool valid = true;
      if (field.endsWith("_config")) {
        const int c1 = value.indexOf(',');
        const int c2 = c1 < 0 ? -1 : value.indexOf(',', c1 + 1);
        const int c3 = c2 < 0 ? -1 : value.indexOf(',', c2 + 1);
        if (c1 <= 0 || c2 <= c1 || c3 <= c2) valid = false;
        else {
          String name = value.substring(0, c1);
          int pulse = value.substring(c1 + 1, c2).toInt();
          int repeat = value.substring(c2 + 1, c3).toInt();
          int interval = value.substring(c3 + 1).toInt();
          if (name.length() == 0 || name.length() > 20 || name.indexOf(';') >= 0 || name.indexOf(',') >= 0 ||
              pulse < 50 || pulse > 3000 || repeat < 0 || repeat > 10 || interval < 50 || interval > 5000) valid = false;
          else { output.name = name; output.pulseMs = (uint16_t)pulse; output.repeatCount = (uint8_t)repeat; output.intervalMs = (uint16_t)interval; }
        }
      } else if (field.endsWith("_name")) {
        if (value.length() == 0 || value.length() > 20 || value.indexOf(';') >= 0 || value.indexOf(',') >= 0) valid = false;
        else output.name = value;
      } else if (field.endsWith("_pulse_ms")) {
        int v = value.toInt(); if (v < 50 || v > 3000) valid = false; else output.pulseMs = v;
      } else if (field.endsWith("_repeat")) {
        int v = value.toInt(); if (v < 0 || v > 10) valid = false; else output.repeatCount = v;
      } else if (field.endsWith("_interval_ms")) {
        int v = value.toInt(); if (v < 50 || v > 5000) valid = false; else output.intervalMs = v;
      } else if (field.endsWith("_pulse") && colon < 0) {
        triggerGpio(index);
        return;
      } else valid = false;
      if (valid) { saveSettings(); setEvent("GPIO" + String(pin) + " ayarı kaydedildi"); }
      else setEvent("HATA: GPIO ayarı sınır dışında veya geçersiz");
      return;
    }
  }
  if (lower == "toggle" || lower == "ac" || lower == "kilit" || lower == "1") {
    // Mevcut tek tuşlu merkezi kilit: her tetiklemede tahmini durum değişir.
    // Açılma yönü = 1 flaş, kilitlenme yönü = 2 flaş.
    triggerCentralLock("BLE manuel");
  } else if (lower.startsWith("flash_open:") || lower.startsWith("flash_lock:")) {
    const bool isOpen = lower.startsWith("flash_open:");
    int v = lower.substring(11).toInt();
    if (v >= 0 && v <= 5) {
      if (isOpen) flashOpenCount = v; else flashLockCount = v;
      saveSettings();
      setEvent(String(isOpen ? "Açılırken flaş sayısı: " : "Kilitlenirken flaş sayısı: ") + String(v));
    } else setEvent("HATA: Flaş sayısı 0-5 olmalı");
  } else if (lower == "away_lock:1" || lower == "away_lock:0") {
    awayLock = (lower == "away_lock:1"); saveSettings();
    setEvent(awayLock ? "Bağlantı koparsa kilitle: açık" : "Bağlantı koparsa kilitle: kapalı");
  } else if (lower.startsWith("away_delay:")) {
    int v = lower.substring(11).toInt();
    if (v >= 2 && v <= 30) { awayDelaySec = v; saveSettings(); setEvent("Kopma gecikmesi: " + String(v) + " sn"); }
    else setEvent("HATA: Kopma gecikmesi 2-30 sn olmalı");
  } else if (lower.startsWith("lost_lock:")) {
    int v = lower.substring(10).toInt();
    if (v >= 0 && v <= 60) { lostLockMin = v; saveSettings(); setEvent(v == 0 ? "Telefon gelmezse kilitle: kapalı" : "Telefon gelmezse kilitle: " + String(v) + " dk"); }
    else setEvent("HATA: Süre 0-60 dk olmalı");
  } else if (lower.startsWith("hz_press:")) {
    int v = lower.substring(9).toInt();
    if (v >= 100 && v <= 1500) { hazardPressMs = v; saveSettings(); setEvent("Dörtlü basış süresi: " + String(v) + " ms"); }
    else setEvent("HATA: Basış süresi 100-1500 ms olmalı");
  } else if (lower.startsWith("hz_delay:")) {
    int v = lower.substring(9).toInt();
    if (v >= 0 && v <= 3000) { hazardStartDelayMs = v; saveSettings(); setEvent("Dörtlü başlama gecikmesi: " + String(v) + " ms"); }
    else setEvent("HATA: Başlama gecikmesi 0-3000 ms olmalı");
  } else if (lower == "power:1" || lower == "power:0") {
    fullPower = (lower == "power:1"); saveSettings(); applyRadioPower();
    setEvent(fullPower ? "Güç profili: TAM GÜÇ (işlemci hızı yeniden başlatınca)" : "Güç profili: normal (işlemci hızı yeniden başlatınca)");
  } else if (lower == "trunk_open" || lower == "bagaj") {
    openTrunk("BLE uygulama");
  } else if (lower.startsWith("trunk_ms:")) {
    int v = lower.substring(9).toInt();
    if (v >= 200 && v <= 3000) { trunkPulseMs = v; saveSettings(); setEvent("Bagaj darbe süresi: " + String(v) + " ms"); }
    else setEvent("HATA: Bagaj darbe süresi 200-3000 ms olmalı");
  } else if (lower == "hazard_on" || lower == "hazard_blink") {
    setHazard(true, "BLE uygulama");
  } else if (lower == "hazard_off") {
    setHazard(false, "BLE uygulama");
  } else if (lower == "hazard_toggle") {
    setHazard(!hazardOn, "BLE uygulama");
  } else if (lower == "hazard_set:on" || lower == "hazard_set:off") {
    // Rölesiz: yalnızca dörtlü TAHMİNİNİ aracın gerçek durumuyla eşitler.
    hazardOn = (lower == "hazard_set:on");
    if (hazardOn) hazardOnSince = millis();
    hazardAutoOffPending = false;
    setEvent(hazardOn ? "Dörtlü durumu elle ayarlandı: AÇIK" : "Dörtlü durumu elle ayarlandı: KAPALI");
  } else if (lower.startsWith("flash:")) {
    int n = lower.substring(6).toInt();
    if (n >= 1 && n <= 5) startHazardFlash((uint8_t)n, "test");
    else setEvent("HATA: Flaş sayısı 1-5 olmalı");
  } else if (lower.startsWith("pulse_ms:")) {
    int v = lower.substring(9).toInt();
    if (v >= 200 && v <= 3000) { relayPulseMs = v; saveSettings(); setEvent("Kilit darbe süresi: " + String(v) + " ms"); }
    else setEvent("HATA: Darbe süresi 200-3000 ms olmalı");
  } else if (lower.startsWith("hz_cycle:")) {
    int v = lower.substring(9).toInt();
    if (v >= 400 && v <= 1200) { hazardCycleMs = v; saveSettings(); setEvent("Dörtlü flaş döngüsü: " + String(v) + " ms"); }
    else setEvent("HATA: Flaş döngüsü 400-1200 ms olmalı");
  } else if (lower == "lock_set:locked" || lower == "lock_set:open" || lower == "lock_set:unknown") {
    // Rölesiz: yalnızca kilit TAHMİNİNİ araçla eşitler.
    if (lower == "lock_set:unknown") { stateKnown = false; setEvent("Kilit durumu bilinmiyor olarak ayarlandı"); }
    else {
      assumedOpen = (lower == "lock_set:open");
      stateKnown = true; nearCount = farCount = 0;
      setEvent(assumedOpen ? "Kilit durumu elle ayarlandı: AÇIK" : "Kilit durumu elle ayarlandı: KİLİTLİ");
    }
  } else if (lower.startsWith("auto_mode:")) {
    int v = lower.substring(10).toInt();
    if (v >= 0 && v <= 2) { autoMode = v; saveSettings(); setEvent(v == 0 ? "Otomasyon biçimi: aç + kilitle" : (v == 1 ? "Otomasyon biçimi: yalnızca aç" : "Otomasyon biçimi: yalnızca kilitle")); }
    else setEvent("HATA: Otomasyon biçimi geçersiz");
  } else if (lower.startsWith("set_confirm:")) {
    int v = lower.substring(12).toInt();
    if (v >= 2 && v <= 10) { rssiConfirmations = v; nearCount = farCount = 0; saveSettings(); setEvent("RSSI doğrulama sayısı: " + String(v)); }
    else setEvent("HATA: Doğrulama sayısı 2-10 olmalı");
  } else if (lower.startsWith("set_cooldown:")) {
    int v = lower.substring(13).toInt();
    if (v >= 3 && v <= 120) { autoCooldownSec = v; saveSettings(); setEvent("Otomasyon bekleme süresi: " + String(v) + " sn"); }
    else setEvent("HATA: Bekleme süresi 3-120 sn olmalı");
  } else if (lower == "auto_flash:1" || lower == "auto_flash:0") {
    autoFlash = (lower == "auto_flash:1"); saveSettings();
    setEvent(autoFlash ? "Otomatik dörtlü flaş açık" : "Otomatik dörtlü flaş kapalı");
  } else if (lower == "auto_on") {
    enableAutomation(true);
  } else if (lower == "auto_off" || lower == "manual") {
    enableAutomation(false);
  } else if (lower == "wifi_on") {
    startWifi(false);
  } else if (lower == "wifi_surekli" || lower == "wifi_keep_on") {
    startWifi(true);
  } else if (lower == "wifi_off") {
    stopWifi();
  } else if (lower == "status") {
    publishStatus();
  } else if (lower.startsWith("set_near:")) {
    int value = lower.substring(9).toInt();
    if (value >= -90 && value <= -35 && value > farRssi + 4) {
      nearRssi = value; saveSettings(); setEvent("Yakin RSSI esigi: " + String(nearRssi));
    } else setEvent("HATA: Yakin RSSI degeri gecersiz");
  } else if (lower.startsWith("set_far:")) {
    int value = lower.substring(8).toInt();
    if (value >= -100 && value <= -50 && value < nearRssi - 4) {
      farRssi = value; saveSettings(); setEvent("Uzak RSSI esigi: " + String(farRssi));
    } else setEvent("HATA: Uzak RSSI degeri gecersiz");
  } else if (lower == "restart") {
    setEvent("ESP32 yeniden baslatiliyor"); delay(250); ESP.restart();
  } else {
    setEvent("Bilinmeyen komut: " + lower);
  }
}

class CommandCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic* characteristic) override {
    // Arduino-ESP32 BLE getValue() bu surumde String donduruyor.
    String raw = characteristic->getValue();
    raw.trim();
    if (raw.length() > 0) processCommand(raw);
  }
};

class ServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer* server, esp_ble_gatts_cb_param_t* param) override {
    // Son bağlanan telefon aktif kontrol telefonu olur. Yeni telefon bağlanınca
    // önceki GATT bağlantısı kapatılır; aynı anda tek telefon kontrol sahibidir.
    const uint16_t newConnId = param->connect.conn_id;
    if (bleConnected && activeConnId != 0xFFFF && activeConnId != newConnId) {
      handoverInProgress = true;
      server->disconnect(activeConnId);
    }
    activeConnId = newConnId;
    bleConnected = true;
    memcpy(connectedAddress, param->connect.remote_bda, sizeof(esp_bd_addr_t));
    nearCount = farCount = 0;
    rssiBufN = 0; rssiBufIdx = 0;
    awayPending = false; lostLockDone = true;
    esp_ble_gap_read_rssi(connectedAddress);
    server->startAdvertising();
    setEvent("BLE aktif telefon baglandi / kontrol devralindi");
  }
  // Eski parametresiz callback de tetiklenir; conn_id içermediği için boş.
  void onDisconnect(BLEServer*) override { }
  void onDisconnect(BLEServer* server, esp_ble_gatts_cb_param_t* param) override {
    const uint16_t disconnectedId = param->disconnect.conn_id;
    if (handoverInProgress && disconnectedId != activeConnId) {
      handoverInProgress = false;
      nearCount = farCount = 0;
      setEvent("BLE telefon degisimi tamamlandi");
      return;
    }
    if (disconnectedId == activeConnId) {
      bleConnected = false;
      activeConnId = 0xFFFF;
      nearCount = farCount = 0;
      disconnectedAt = millis();
      lostLockDone = false;
      // Uzaklaşırken sinyal çoğunlukla eşik aşılmadan kopar. Son sinyal "yakın" ile "uzak"
      // arasındaki orta noktanın altındaysa (telefon araçtan uzaklaşıyordu) kısa bir
      // bekleyişten sonra kilitle. Son sinyal güçlüyse (araçtaysan / Bluetooth takıldıysa) kilitleme.
      if (awayLock && automationEnabled && stateKnown && assumedOpen && autoMode != 1 &&
          lastLinkRssi != 0 && lastLinkRssi <= (nearRssi + farRssi) / 2) {
        awayPending = true;
        awayAt = millis() + (uint32_t)awayDelaySec * 1000UL;
        setEvent("Bağlantı uzaklaşırken koptu: kilitlenecek");
      } else {
        setEvent("BLE aktif telefon baglantisi kesildi; kilit role tetiklenmedi");
      }
      server->startAdvertising();   // telefon geri gelebilsin diye reklam yayınına hemen dön
    }
  }
};

void gapHandler(esp_gap_ble_cb_event_t event, esp_ble_gap_cb_param_t* param) {
  if (event != ESP_GAP_BLE_READ_RSSI_COMPLETE_EVT || param->read_rssi_cmpl.status != ESP_BT_STATUS_SUCCESS) return;
  rssiBuf[rssiBufIdx] = param->read_rssi_cmpl.rssi;
  rssiBufIdx = (rssiBufIdx + 1) % 5;
  if (rssiBufN < 5) rssiBufN++;
  int tmp[5];
  for (uint8_t i = 0; i < rssiBufN; i++) tmp[i] = rssiBuf[i];
  for (uint8_t i = 1; i < rssiBufN; i++) { int k = tmp[i]; int j = i - 1; while (j >= 0 && tmp[j] > k) { tmp[j + 1] = tmp[j]; j--; } tmp[j + 1] = k; }
  currentRssi = tmp[rssiBufN / 2];          // medyan: tek tük ani sıçramalar eşik kararını bozmaz
  lastLinkRssi = currentRssi;
  if (rssiBufN < 3) return;                 // en az 3 ölçüm olmadan karar verme
  if (!automationEnabled || !bleConnected || !stateKnown || relayActive) return;

  const uint32_t now = millis();
  const bool cooled = (lastAutoAt == 0) || (now - lastAutoAt >= (uint32_t)autoCooldownSec * 1000UL);
  if (currentRssi >= nearRssi) {
    nearCount++; farCount = 0;
    if (nearCount >= rssiConfirmations) {
      if (!assumedOpen && autoMode != 2 && cooled && triggerCentralLock("BLE yakinlasma", autoFlash)) lastAutoAt = now;
      nearCount = 0;
    }
  } else if (currentRssi <= farRssi) {
    farCount++; nearCount = 0;
    if (farCount >= rssiConfirmations) {
      if (assumedOpen && autoMode != 1 && cooled && triggerCentralLock("BLE uzaklasma", autoFlash)) lastAutoAt = now;
      farCount = 0;
    }
  } else {
    nearCount = farCount = 0;
  }
}

String htmlPage() {
  String html = R"HTML(<!doctype html><html lang="tr"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta http-equiv="refresh" content="8"><title>Linea Smart Access</title><style>
  *{box-sizing:border-box}body{margin:0;background:#0b1019;color:#f4f6fa;font:15px Arial;padding:18px}.wrap{max-width:480px;margin:auto}.card{background:#192131;border:1px solid #344055;border-radius:18px;padding:18px;margin:12px 0}h1{font-size:22px;margin:4px 0;color:#ff9aa6}.muted{color:#a5b0c3;font-size:13px}.stat{padding:12px;background:#101722;border-radius:10px;margin:8px 0;overflow-wrap:anywhere}button{width:100%;padding:14px;border:0;border-radius:11px;margin:6px 0;font-weight:bold;font-size:15px;color:white;background:#ad2038}button.alt{background:#2856a5}button.warn{background:#a65b17}button.gray{background:#414b5e}.note{font-size:12px;color:#e8bd83;line-height:1.5}
  </style></head><body><div class="wrap"><div class="card"><h1>FIAT LINEA SMART ACCESS</h1><div class="muted">BLE + Wi-Fi kontrol paneli · SSID: Linea_</div><div class="stat">)HTML";
  html += makeStatus();
  html += R"HTML(</div><button onclick="if(confirm('Merkezi kilit tetiklenecek. Devam?'))location.href='/pulse'">MERKEZİ KİLİDİ TETİKLE</button><button class="alt" onclick="location.href='/auto_on'">YAKINLIK OTOMASYONUNU AÇ</button><button class="warn" onclick="location.href='/auto_off'">YAKINLIK OTOMASYONUNU KAPAT</button><button class="gray" onclick="location.href='/wifi_keep'">WI-FI SÜREKLİ AÇIK</button><button class="gray" onclick="location.href='/wifi_off'">WI-FI KAPAT</button><p class="note">Kilit bilgisi araçtan okunmaz. Paneldeki kilit tahmini, yalnızca ESP32'nin gönderdiği son röle darbesine dayanır. Anahtar veya araç kumandası kullanılırsa tahmin değişebilir.</p></div></div></body></html>)HTML";
  return html;
}

static bool otaAuth() {
  if (!server.authenticate(OTA_USER, OTA_PASSWORD)) { server.requestAuthentication(); return false; }
  return true;
}

String otaPage() {
  String h = F("<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><title>Linea OTA</title><style>body{font:16px Arial;background:#0b1019;color:#f4f6fa;padding:20px}.c{max-width:480px;margin:auto;background:#192131;border-radius:16px;padding:20px}input,button{width:100%;padding:14px;margin-top:12px;border-radius:10px;border:0;font-size:16px}input{background:#101722;color:#fff}button{background:#ad2038;color:#fff;font-weight:bold}.m{color:#a5b0c3;font-size:13px;line-height:1.5}</style></head><body><div class='c'><h2>Linea yazılım güncelleme</h2><p class='m'>Mevcut sürüm: ");
  h += FIRMWARE_VERSION;
  h += F("</p><form method='POST' action='/update' enctype='multipart/form-data' onsubmit=\"this.querySelector('button').innerText='Yükleniyor, bekle...'\"><input type='file' name='update' accept='.bin' required><button type='submit'>GÜNCELLE</button></form><p class='m'>Arduino IDE &#9656; Sketch &#9656; Export Compiled Binary ile oluşan .ino.bin dosyasını seç (bootloader ve partitions olmayan). Yükleme sırasında bağlantıyı kesme; bitince ESP32 kendiliğinden yeniden başlar.</p></div></body></html>");
  return h;
}

void redirectHome() { server.sendHeader("Location", "/"); server.send(303); }
// Verici gücü: tam güçte BLE +9 dBm, Wi-Fi 19.5 dBm. (İşlemci hızı yalnızca açılışta ayarlanır.)
void applyRadioPower() {
  const esp_power_level_t lvl = fullPower ? ESP_PWR_LVL_P9 : ESP_PWR_LVL_N0;
  BLEDevice::setPower(lvl, ESP_BLE_PWR_TYPE_DEFAULT);
  BLEDevice::setPower(lvl, ESP_BLE_PWR_TYPE_ADV);
  if (wifiActive) WiFi.setTxPower(fullPower ? WIFI_POWER_19_5dBm : WIFI_POWER_11dBm);
}

void setupWeb() {
  server.on("/", HTTP_GET, [](){ wifiStartedAt = millis(); server.send(200, "text/html; charset=utf-8", htmlPage()); });
  server.on("/api/status", HTTP_GET, [](){ server.send(200, "text/plain; charset=utf-8", makeStatus()); });
  server.on("/pulse", HTTP_GET, [](){ triggerCentralLock("Wi-Fi web"); redirectHome(); });
  server.on("/auto_on", HTTP_GET, [](){ enableAutomation(true); redirectHome(); });
  server.on("/auto_off", HTTP_GET, [](){ enableAutomation(false); redirectHome(); });
  server.on("/wifi_keep", HTTP_GET, [](){ startWifi(true); redirectHome(); });
  server.on("/update", HTTP_GET, [](){
    if (!otaAuth()) return;
    otaArmedUntil = millis() + 180000UL;
    server.send(200, "text/html; charset=utf-8", otaPage());
  });
  server.on("/update", HTTP_POST, [](){
    if (!otaAuth()) return;
    const bool ok = otaOk && !Update.hasError();
    server.sendHeader("Connection", "close");
    server.send(200, "text/plain; charset=utf-8", ok ? "Güncelleme tamam. ESP32 yeniden başlıyor..." : "Güncelleme BAŞARISIZ. Dosyayı kontrol edip yeniden dene.");
    delay(600);
    if (ok) ESP.restart();
  }, [](){
    HTTPUpload& up = server.upload();
    if (up.status == UPLOAD_FILE_START) {
      otaOk = false;
      if (otaArmedUntil == 0 || (int32_t)(millis() - otaArmedUntil) > 0) return;   // yetkisiz / süresi dolmuş
      relayWrite(false);                       // güvenlik: tüm röleler bırakılsın
      trunkRelayWrite(false);
      hazardRelayWrite(false);
      digitalWrite(SPARE_RELAY_PIN, HIGH);
      relayActive = trunkActive = hazardPulseActive = false;
      hazardStartPending = hazardAutoOffPending = false;
      otaOk = Update.begin(UPDATE_SIZE_UNKNOWN);
    } else if (up.status == UPLOAD_FILE_WRITE) {
      if (otaOk && Update.write(up.buf, up.currentSize) != up.currentSize) otaOk = false;
    } else if (up.status == UPLOAD_FILE_END) {
      if (otaOk && !Update.end(true)) otaOk = false;
    } else if (up.status == UPLOAD_FILE_ABORTED) {
      Update.abort();
      otaOk = false;
    }
  });
  server.on("/wifi_off", HTTP_GET, [](){ server.send(200, "text/plain", "Wi-Fi kapatiliyor"); delay(100); stopWifi(); });
}

void setup() {
  Serial.begin(115200);
  // Röle pinleri, Wi-Fi/BLE/NVS başlatılmadan önce güvenli pasif duruma alınır.
  initAllRelayOutputsSafe();
  loadSettings();
  setupWeb();
  if (wifiPersistent) startWifi(true);

  setCpuFrequencyMhz(fullPower ? 240 : 80);
  BLEDevice::init(DEVICE_NAME);
  applyRadioPower();
  BLEDevice::setMTU(247); // Uygulamaya tam durum paketini tek bildirimde aktar.
  BLEDevice::setPower(ESP_PWR_LVL_P9);
  BLEDevice::setCustomGapHandler(gapHandler);
  BLEServer* serverBle = BLEDevice::createServer();
  serverBle->setCallbacks(new ServerCallbacks());
  BLEService* service = serverBle->createService(SERVICE_UUID);
  commandCharacteristic = service->createCharacteristic(
    CHARACTERISTIC_UUID,
    BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_NOTIFY
  );
  commandCharacteristic->setCallbacks(new CommandCallbacks());
  commandCharacteristic->setValue("Linea_ hazir");
  service->start();
  BLEAdvertising* advertising = BLEDevice::getAdvertising();
  advertising->addServiceUUID(SERVICE_UUID);
  advertising->setScanResponse(true);
  BLEDevice::startAdvertising();

  Serial.println("\n=== LINEA SMART ACCESS V9.0 ===");
  Serial.println("BLE name : Linea_");
  Serial.println("Wi-Fi AP : Linea_");
  Serial.println("Web URL  : http://192.168.4.1");
  Serial.println("AUTO     : default OFF");
  Serial.println("Lock state is an estimate only.");
}

void loop() {
  const uint32_t now = millis();
  serviceRelay();
  serviceAuxOutputs();
  serviceHazardSequence();
  serviceTrunk();
  serviceAway();
  if (!bleConnected) {
    static uint32_t lastAdvAt = 0;
    if (now - lastAdvAt > 20000UL) { lastAdvAt = now; BLEDevice::startAdvertising(); }   // reklam kesilirse geri aç
  }
  if (wifiActive) {
    server.handleClient();
    if (!wifiPersistent && WiFi.softAPgetStationNum() == 0 && now - wifiStartedAt > WIFI_IDLE_TIMEOUT_MS) stopWifi();
  }
  if (bleConnected && now - lastRssiAt >= RSSI_INTERVAL_MS) {
    lastRssiAt = now;
    esp_ble_gap_read_rssi(connectedAddress);
  }
  delay(4);
}
