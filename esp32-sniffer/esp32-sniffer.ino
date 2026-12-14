// Skaner RF – sniffer Wi-Fi na ESP32 (testowane pod XIAO ESP32-S3, działa też na zwykłym ESP32).
// Skacze po kanałach 1–13 w trybie promiscuous i wysyła do telefonu przez BLE (Nordic UART):
//   B,<bssid>,<rssi>,<kanał>,<ssid>   beacon / probe response
//   P,<mac>,<rssi>,<kanał>,<ssid>     probe request (telefon/laptop szuka znanej sieci)
//   C,<mac>,<rssi>,<kanał>,<bssid>    klient wysyłający dane do punktu dostępowego
// Arduino IDE: płytka "XIAO_ESP32S3" (albo "ESP32 Dev Module" + Partition Scheme "Huge APP").

#include <WiFi.h>
#include "esp_wifi.h"

// Rdzeń ESP32 4.x ma nowe API BLE (BLEStream = gotowy Nordic UART), 3.x – stare BLEDevice.
#if defined(ESP_ARDUINO_VERSION_MAJOR) && ESP_ARDUINO_VERSION_MAJOR >= 4
  #define NEW_BLE 1
  #include <BLE.h>
  static BLEStream bleStream;
#else
  #define NEW_BLE 0
  #include <BLEDevice.h>
  #include <BLEServer.h>
  #include <BLE2902.h>
#endif

#define DEVICE_NAME "SkanerRF-ESP32"
#define NUS_SERVICE "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
#define NUS_RX      "6e400002-b5a3-f393-e0a9-e50e24dcca9e"
#define NUS_TX      "6e400003-b5a3-f393-e0a9-e50e24dcca9e"

static const uint32_t HOP_MS = 250;        // czas na kanale
static const uint32_t RESEND_MS = 3000;    // ten sam wpis najwyżej co 3 s

struct Item {
  char type;
  uint8_t mac[6];
  int8_t rssi;
  uint8_t ch;
  char arg[40];
};

static QueueHandle_t queue;
#if !NEW_BLE
static BLECharacteristic* txChar = nullptr;
static volatile bool bleConnected = false;
#endif
static uint8_t channel = 1;
static uint32_t lastHop = 0;
static uint32_t sentCount = 0;

struct Seen { uint32_t hash; uint32_t time; };
static Seen seen[1024];

static uint32_t fnv(const uint8_t* d, size_t n, uint32_t h = 2166136261u) {
  for (size_t i = 0; i < n; i++) { h ^= d[i]; h *= 16777619u; }
  return h;
}

static bool shouldSend(const Item& it) {
  uint32_t h = fnv((const uint8_t*)&it.type, 1);
  h = fnv(it.mac, 6, h);
  h = fnv((const uint8_t*)it.arg, strlen(it.arg), h);
  Seen& s = seen[h % 1024];
  uint32_t now = millis();
  if (s.hash == h && now - s.time < RESEND_MS) return false;
  s.hash = h; s.time = now;
  return true;
}

// Kopiuje SSID z elementu informacyjnego (tag 0) i usuwa znaki psujące format linii.
static void parseSsid(const uint8_t* ie, int avail, char* out, size_t outLen) {
  out[0] = 0;
  if (avail < 2 || ie[0] != 0) return;
  int len = ie[1];
  if (len > 32 || len + 2 > avail) return;
  size_t j = 0;
  for (int i = 0; i < len && j < outLen - 1; i++) {
    char c = (char)ie[2 + i];
    if (c == '\n' || c == '\r' || c == 0) c = ' ';
    out[j++] = c;
  }
  out[j] = 0;
}

static void sniffer(void* buf, wifi_promiscuous_pkt_type_t type) {
  const wifi_promiscuous_pkt_t* pkt = (const wifi_promiscuous_pkt_t*)buf;
  const uint8_t* p = pkt->payload;
  int len = pkt->rx_ctrl.sig_len - 4;  // bez FCS
  if (len < 24) return;

  uint8_t ftype = (p[0] >> 2) & 0x3;
  uint8_t sub = (p[0] >> 4) & 0xF;
  Item it;
  memset(&it, 0, sizeof(it));
  it.rssi = pkt->rx_ctrl.rssi;
  it.ch = pkt->rx_ctrl.channel;

  if (type == WIFI_PKT_MGMT && ftype == 0) {
    if (sub == 8 || sub == 5) {               // beacon, probe response
      if (len < 38) return;
      it.type = 'B';
      memcpy(it.mac, p + 16, 6);
      parseSsid(p + 36, len - 36, it.arg, sizeof(it.arg));
    } else if (sub == 4) {                    // probe request
      it.type = 'P';
      memcpy(it.mac, p + 10, 6);
      parseSsid(p + 24, len - 24, it.arg, sizeof(it.arg));
    } else if (sub == 12 || sub == 10) {      // deauth / disassociation = atak albo rozłączenie
      it.type = 'X';
      memcpy(it.mac, p + 10, 6);              // nadawca (AP albo podrobiony)
      uint16_t reason = (len >= 26) ? (p[24] | (p[25] << 8)) : 0;
      // reason / odbiorca / podtyp (D=deauth, A=disassoc)
      snprintf(it.arg, sizeof(it.arg), "%u/%02X%02X%02X%02X%02X%02X/%c",
               reason, p[4], p[5], p[6], p[7], p[8], p[9], sub == 12 ? 'D' : 'A');
    } else return;
  } else if (type == WIFI_PKT_DATA && ftype == 2) {
    bool toDS = p[1] & 0x01, fromDS = p[1] & 0x02;
    if (!toDS || fromDS) return;              // tylko klient -> AP
    it.type = 'C';
    memcpy(it.mac, p + 10, 6);
    snprintf(it.arg, sizeof(it.arg), "%02X:%02X:%02X:%02X:%02X:%02X", p[4], p[5], p[6], p[7], p[8], p[9]);
  } else return;

  xQueueSend(queue, &it, 0);
}

#if NEW_BLE
static void setupBle() {
  bleStream.begin(DEVICE_NAME);
  BLE.setMTU(247);
}
static bool bleReady() { return bleStream.isConnected(); }
static void bleSend(const char* line, int n) { bleStream.write((const uint8_t*)line, n); }
#else
class ServerCb : public BLEServerCallbacks {
  void onConnect(BLEServer*) override { bleConnected = true; }
  void onDisconnect(BLEServer*) override {
    bleConnected = false;
    BLEDevice::startAdvertising();
  }
};

static void setupBle() {
  BLEDevice::init(DEVICE_NAME);
  BLEDevice::setMTU(247);
  BLEServer* server = BLEDevice::createServer();
  server->setCallbacks(new ServerCb());
  BLEService* svc = server->createService(NUS_SERVICE);
  txChar = svc->createCharacteristic(NUS_TX, BLECharacteristic::PROPERTY_NOTIFY);
  txChar->addDescriptor(new BLE2902());
  svc->createCharacteristic(NUS_RX, BLECharacteristic::PROPERTY_WRITE);
  svc->start();

  BLEAdvertising* adv = BLEDevice::getAdvertising();
  BLEAdvertisementData advData;
  advData.setFlags(0x06);
  advData.setName(DEVICE_NAME);
  adv->setAdvertisementData(advData);
  BLEAdvertisementData scanResp;
  scanResp.setCompleteServices(BLEUUID(NUS_SERVICE));
  adv->setScanResponseData(scanResp);
  BLEDevice::startAdvertising();
}
static bool bleReady() { return bleConnected && txChar; }
static void bleSend(const char* line, int n) {
  txChar->setValue((uint8_t*)line, n);
  txChar->notify();
}
#endif

void setup() {
  Serial.begin(115200);
  queue = xQueueCreate(128, sizeof(Item));
  setupBle();

  WiFi.mode(WIFI_STA);
  WiFi.disconnect();
  wifi_promiscuous_filter_t filter = {};
  filter.filter_mask = WIFI_PROMIS_FILTER_MASK_MGMT | WIFI_PROMIS_FILTER_MASK_DATA;
  esp_wifi_set_promiscuous_filter(&filter);
  esp_wifi_set_promiscuous_rx_cb(&sniffer);
  esp_wifi_set_promiscuous(true);
  esp_wifi_set_channel(channel, WIFI_SECOND_CHAN_NONE);

  Serial.println("SkanerRF-ESP32 gotowy, czekam na telefon (BLE)...");
}

void loop() {
  uint32_t now = millis();
  if (now - lastHop >= HOP_MS) {
    channel = channel % 13 + 1;
    esp_wifi_set_channel(channel, WIFI_SECOND_CHAN_NONE);
    lastHop = now;
  }

  Item it;
  int budget = 20;  // nie blokuj skakania po kanałach
  while (budget-- > 0 && xQueueReceive(queue, &it, 0) == pdTRUE) {
    if (it.type != 'X' && !shouldSend(it)) continue;  // ramki deauth puszczamy zawsze
    char line[96];
    int n = snprintf(line, sizeof(line), "%c,%02X:%02X:%02X:%02X:%02X:%02X,%d,%u,%s\n",
                     it.type, it.mac[0], it.mac[1], it.mac[2], it.mac[3], it.mac[4], it.mac[5],
                     it.rssi, it.ch, it.arg);
    if (n <= 0) continue;
    if (n > (int)sizeof(line) - 1) n = sizeof(line) - 1;
    if (Serial) Serial.write((const uint8_t*)line, n);
    if (bleReady()) {
      bleSend(line, n);
      sentCount++;
      delay(3);
    }
  }
  delay(2);
}
