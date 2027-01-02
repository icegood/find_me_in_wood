// Radio node for find me in wood:
//   phone <-BLE Nordic UART-> node <-LoRa 434.5 MHz and Wi-Fi Long Range-> node <-BLE-> phone
//
// App frames are already encrypted: they are cut into parts and sent on the radio the phone names (or on
// both), never read. The other node joins parts from either radio and hands each frame to its phone once,
// saying which radio completed it.
// Discovery: each node pings on both radios. Hearing any packet = found, silence = lost.
// The phone (or a terminal) also has a control channel: settings and the node's log, see Control.
// USB (115200) carries the log: found/lost at once, a summary every 10 s. Typed there: the control
// commands as plain lines, and the self-test:
//   "w 500" / "l 500" / "b 500" + Enter sends a 500-byte test frame over Wi-Fi / LoRa / both;
//   the other node logs TEST OK or TEST BAD.
// A phone on USB instead of BLE (UsbSerialLink) speaks first with a control frame: from then on USB
// carries frames only, no log, until it has been silent for USB_PHONE_MS.
//
// Tasks: BLE and Wi-Fi callbacks only queue; loop() owns LoRa, sending and notifications.
#include <Arduino.h>
#include <NimBLEDevice.h>
#include <Preferences.h>
#include <RadioLib.h>
#include <SPI.h>
#include <SSD1306Wire.h>
#include <WiFi.h>
#include <Wire.h>
#include <esp_mac.h>
#include <esp_now.h>
#include <esp_wifi.h>

#include "protocol.h"

// LoRa settings must be equal on every node.
constexpr float LORA_MHZ = 434.5;  // inside 433.05-434.79
constexpr int LORA_SF = 9;
constexpr uint8_t WIFI_CHANNEL = 1;
constexpr int WIFI_POWER_MAX_DBM = 18;  // + 2 dBi antenna = 20 dBm EIRP
constexpr int LORA_POWER_MAX_DBM = 10;  // the band allows 10 mW ERP
constexpr int FIRMWARE = 7;  // 7: a frame can be for one radio, NodeInfo.RADIO_CHOICE in the app
constexpr uint32_t LORA_PING_MS = 10000, LORA_LOST_MS = 45000;  // 4 pings missed
constexpr uint32_t WIFI_PING_MS = 1000, WIFI_LOST_MS = 10000;
constexpr uint32_t HEARTBEAT_MS = 10000;  // LoraTransport drops a node silent for 30 s
constexpr uint32_t STAT_MS = 60000;       // a summary line in the log kept for the phone
constexpr uint32_t USB_PHONE_MS = 90000;  // the app asks for the log every 30 s
constexpr int WIFI_REPEATS = 4;           // broadcast has no ACK
constexpr uint32_t WIFI_GAP_MS = 40;
// LoRa is half duplex: a part sent while the peer transmits is lost. So the whole frame goes out a
// second time after a random pause, unless less than this much legal airtime is left.
constexpr int LORA_REPEATS = 2;
constexpr size_t LORA_REPEAT_MAX_PARTS = 4;  // a longer frame would hold the air for over 10 s
constexpr uint32_t LORA_REPEAT_MIN_BUDGET_MS = 30000;

struct Pins { int sck, miso, mosi, nss, rst, dio0; };
constexpr Pins PINS_T3 = {5, 19, 27, 18, 23, 26};
constexpr Pins PINS_RA02 = {4, 16, 17, 5, 15, 2};  // 16/17 are flash on the T3's PICO-D4

// A frame from the phone, on the heap in its real size; the queue and then a TxSlot own it.
struct Frame { uint16_t len; bool lora, wifi, test; uint8_t data[]; };
constexpr size_t HEAP_RESERVE = 12 * 1024;  // left for Bluetooth and Wi-Fi: below it frames are dropped
static Frame *newFrame(size_t len) {
  if (ESP.getFreeHeap() < HEAP_RESERVE + len) return nullptr;
  Frame *f = (Frame *)malloc(sizeof(Frame) + len);
  if (f) *f = Frame{(uint16_t)len, true, true, false};
  return f;
}
struct AirPacket { int8_t rssi; uint8_t len; uint8_t data[250]; };
struct TxSlot { Frame *f; uint16_t id; uint32_t born, wifiNext, loraNext; size_t wifiSent, loraSent; };  // f null = free

static const char *NUS_SVC = "6e400001-b5a3-f393-e0a9-e50e24dcca9e";
static const char *NUS_RX = "6e400002-b5a3-f393-e0a9-e50e24dcca9e";  // phone -> node
static const char *NUS_TX = "6e400003-b5a3-f393-e0a9-e50e24dcca9e";  // node -> phone
static const uint8_t BCAST[6] = {0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF};

static uint16_t myId;
static bool isT3, loraOk, wifiOk;
static SX1278 *radio;
static SSD1306Wire *oled;
static volatile bool loraIrq;
static QueueHandle_t phoneQ, airQ, controlQ;
static NimBLECharacteristic *txChar;
static volatile bool phoneOn;
static volatile uint16_t phoneMtu = 23, phoneConn;
static TxSlot tx[8];  // a message for each radio on its own takes two
static uint16_t nextId;
static Reassembler joiner;
static Peers loraPeers, wifiPeers;
static DutyBudget duty;
static volatile uint32_t queueDrops;
static uint32_t fromPhone, toPhone, loraTx, loraRx, loraBad, wifiTx, wifiRx;

static bool usbPhone;  // a phone, not a terminal, is on the USB cable
static uint32_t usbHeard;
static char idText[5];
static LogRing ring;
static Setting settings[] = {
    {"lora_power", "dBm", 2, LORA_POWER_MAX_DBM, LORA_POWER_DBM},
    {"wifi_power", "dBm", 2, WIFI_POWER_MAX_DBM, WIFI_POWER_MAX_DBM},
    {"window", "min", 1, Recent::MAX_MINUTES, 10},  // of the signal and traffic shown here and in the app
    {"page_time", "s", 1, 60, 5},  // of a display page; last: hidden without a display
};
static Setting &loraPower = settings[0], &wifiPower = settings[1], &window = settings[2], &pageTime = settings[3];
static Control control(settings, 4, ring);
static Recent recent;
static PeerHistory history;  // filled only with a display to show it
enum { LORA = 0, WIFI = 1 };
struct ControlText { char text[64]; };

// For a person on USB.
static void say(const char *fmt, ...) {
  if (usbPhone) return;
  char b[320];
  va_list a;
  va_start(a, fmt);
  vsnprintf(b, sizeof b, fmt, a);
  va_end(a);
  Serial.print(b);
}
// For the phone: "<what> key=value ...", without spaces in values.
static void note(const char *fmt, ...) {
  char b[LogRing::WIDTH];
  va_list a;
  va_start(a, fmt);
  vsnprintf(b, sizeof b, fmt, a);
  va_end(a);
  ring.add(millis(), b);
}

static void IRAM_ATTR onLoraIrq() { loraIrq = true; }
static bool due(uint32_t at) { return (int32_t)(millis() - at) >= 0; }

// ---- phone (BLE) ----
class ServerCb : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer *, NimBLEConnInfo &info) override {
    phoneMtu = 23;
    phoneConn = info.getConnHandle();
    phoneOn = true;
  }
  void onDisconnect(NimBLEServer *, NimBLEConnInfo &, int) override {
    phoneOn = false;
    NimBLEDevice::startAdvertising();
  }
  void onMTUChange(uint16_t mtu, NimBLEConnInfo &) override { phoneMtu = mtu; }
};
static void queueControl(const FrameParser &p) {
  ControlText t = {};
  if (p.len >= sizeof t.text) return;
  memcpy(t.text, p.data, p.len);
  xQueueSend(controlQ, &t, 0);
}
static void queueFrame(const FrameParser &p) {
  Frame *f = newFrame(p.len);
  if (f) {
    f->lora = p.lora;
    f->wifi = p.wifi;
    memcpy(f->data, p.data, p.len);
    if (xQueueSend(phoneQ, &f, 0) == pdTRUE) return;
    free(f);
  }
  queueDrops = queueDrops + 1;
}
class RxCb : public NimBLECharacteristicCallbacks {
  FrameParser parser;
  uint16_t conn = 0xFFFF;
  void onWrite(NimBLECharacteristic *c, NimBLEConnInfo &info) override {
    if (info.getConnHandle() != conn || !phoneOn) { conn = info.getConnHandle(); parser.reset(); }
    NimBLEAttValue v = c->getValue();
    for (size_t i = 0; i < v.size(); i++)
      if (parser.feed(v.data()[i])) {
        if (parser.control) { queueControl(parser); continue; }
        queueFrame(parser);
      }
  }
};
static ServerCb serverCb;
static RxCb rxCb;

static void startBle() {
  char name[12];
  snprintf(name, sizeof name, "FMIW-%04X", myId);
  NimBLEDevice::init(name);
  NimBLEDevice::setMTU(247);
  NimBLEServer *srv = NimBLEDevice::createServer();
  srv->setCallbacks(&serverCb);
  NimBLEService *svc = srv->createService(NUS_SVC);
  txChar = svc->createCharacteristic(NUS_TX, NIMBLE_PROPERTY::NOTIFY);
  svc->createCharacteristic(NUS_RX, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR)->setCallbacks(&rxCb);
  svc->start();
  NimBLEAdvertising *adv = NimBLEDevice::getAdvertising();
  adv->addServiceUUID(NUS_SVC);  // the app scans for this UUID
  adv->enableScanResponse(true);
  adv->setName(name);
}
// What the board has, for the app's device list before anyone connects: company 0xFFFF (none), "FW", bits
// 1 = LoRa works, 2 = Wi-Fi Long Range works.
static void advertiseRadios() {
  const uint8_t d[] = {0xFF, 0xFF, 'F', 'W', (uint8_t)((loraOk ? 1 : 0) | (wifiOk ? 2 : 0))};
  NimBLEAdvertising *adv = NimBLEDevice::getAdvertising();
  adv->stop();
  adv->setManufacturerData(d, sizeof d);
  if (!phoneOn) adv->start();  // otherwise when the phone leaves
}

static void notifyPhone(const uint8_t *d, size_t n) {
  while (phoneOn && n) {
    size_t k = min(n, (size_t)(phoneMtu - 3));
    for (int i = 0; i < 20 && !txChar->notify(d, k); i++) delay(10);  // stack buffers full
    d += k;
    n -= k;
    delay(5);
  }
}

static size_t controlFrame(uint8_t *out, const char *text) {
  size_t n = min(strlen(text), CONTROL_MAX);
  out[0] = 0x46; out[1] = 0x43; out[2] = n >> 8; out[3] = n;
  memcpy(out + 4, text, n);
  return n + 4;
}
static void deliver(const uint8_t *f, size_t len, bool lora) {
  static uint8_t out[MAX_FRAME + 4];
  uint8_t via[16];
  size_t n = controlFrame(via, lora ? "via LoRa" : "via Wi-Fi");
  if (usbPhone) Serial.write(via, n);
  if (phoneOn) notifyPhone(via, n);
  out[0] = 0x46; out[1] = 0x4D; out[2] = len >> 8; out[3] = len;
  memcpy(out + 4, f, len);
  if (usbPhone) Serial.write(out, len + 4);
  if (phoneOn) notifyPhone(out, len + 4);
  if (usbPhone || phoneOn) { toPhone++; recent.out(millis()); }
}

// ---- control channel ----
static void answerBle(const char *text) {
  uint8_t b[CONTROL_MAX + 4];
  notifyPhone(b, controlFrame(b, text));
}
static void answerUsb(const char *text) {
  uint8_t b[CONTROL_MAX + 4];
  if (usbPhone) Serial.write(b, controlFrame(b, text));
  else Serial.println(text);
}
static void sendRadios(Control::Out out) {
  char b[80];
  snprintf(b, sizeof b, "radio LoRa %s %.1f MHz SF%d", loraOk ? "ok" : "error", LORA_MHZ, LORA_SF);
  out(b);
  snprintf(b, sizeof b, "radio Wi-Fi %s Long Range, channel %d", wifiOk ? "ok" : "error", WIFI_CHANNEL);
  out(b);
}
static void sendStats(Control::Out out) {
  char b[80];
  sendRadios(out);
  uint32_t in, sent;
  recent.traffic(window.value, millis(), in, sent);
  snprintf(b, sizeof b, "stats %d %lu %lu", window.value, in, sent);
  out(b);
  const Peers *peers[] = {&loraPeers, &wifiPeers};
  const char *names[] = {"LoRa", "Wi-Fi"};
  for (int i = 0; i < Recent::RADIOS; i++) {
    Recent::Signal s = recent.signal(i, window.value, millis());
    const Peer *p = peers[i]->best();
    // now = 0: heard within the window, but lost since
    snprintf(b, sizeof b, "signal %s %d %d %d %d", names[i], p ? p->rssi : 0, p ? p->hearsMe : 0, s.avg, s.min);
    out(b);
  }
}
static void printPages();
static void runControl(const char *text, Control::Out out) {
  if (!usbPhone && out == answerUsb && !strcmp(text, "screen")) { printPages(); return; }
  if (!strcmp(text, "stats")) { sendStats(out); return; }
  const Setting *s = control.handle(text, millis(), out);
  if (!strcmp(text, "hello")) sendRadios(out);
  if (!s) return;
  if (s == &loraPower && loraOk) radio->setOutputPower(s->value);
  if (s == &wifiPower) esp_wifi_set_max_tx_power(s->value * 4);  // 0.25 dBm units
  if (s == &loraPower && loraOk) radio->startReceive();
  Preferences p;
  if (p.begin("node", false)) { p.putInt(s->key, s->value); p.end(); }
  note("set %s=%d", s->key, s->value);
}
static void loadSettings() {
  Preferences p;
  if (!p.begin("node", true)) return;  // nothing stored yet
  for (Setting &s : settings) {
    int v = p.getInt(s.key, s.value);
    if (v >= s.min && v <= s.max) s.value = v;
  }
  p.end();
}

// ---- both radios: receive ----
static void onPacket(bool lora, const uint8_t *d, size_t n, int16_t rssi, int8_t snr) {
  if (n < 6 || d[0] != 'F' || (d[1] != 'P' && d[1] != 'X' && d[1] != 'T')) return;
  if (d[1] == 'P' && n != sizeof(Ping)) return;
  uint16_t src;
  memcpy(&src, d + 2, 2);
  if (src == myId) return;
  const char *name = lora ? "LoRa" : "WiFi-LR";
  (lora ? loraRx : wifiRx)++;
  recent.heard(lora ? LORA : WIFI, rssi, millis());
  Recent *past = oled ? history.of(src, millis()) : nullptr;
  if (past) past->heard(lora ? LORA : WIFI, rssi, millis());
  bool found = false;
  Peer *p = (lora ? loraPeers : wifiPeers).heard(src, rssi, snr, millis(), found);
  if (found) {
    say("[%.1f] +++ FOUND %04X over %s, %d dBm\n", millis() / 1000.0, src, name, rssi);
    note("found peer=%04X via=%s dbm=%d", src, name, rssi);
  }
  if (d[1] == 'P') {
    Ping g;
    memcpy(&g, d, sizeof g);
    if (p) p->onPing(myId, g.heard, g.heardRssi);
    return;
  }
  size_t len;
  const uint8_t *f = joiner.add(d, n, millis(), len);
  if (f && d[1] == 'T') {
    uint16_t id;
    memcpy(&id, d + 4, 2);
    size_t bad = 0;
    for (size_t i = 0; i < len; i++) bad += f[i] != testByte(i, id);
    say("TEST %s from %04X: id %u, %u bytes over %s, %d dBm\n", bad ? "BAD" : "OK", src, id, (unsigned)len, name, rssi);
  } else if (f) {
    say("[%.1f] frame from %04X, %u bytes, completed by %s\n", millis() / 1000.0, src, (unsigned)len, name);
    if (past) past->out(millis());
    deliver(f, len, lora);
  }
}

static Ping makePing(Peers &peers, uint16_t seq) {
  const Peer *b = peers.nextNamed();
  return Ping{'F', 'P', myId, seq, b ? b->id : (uint16_t)0, b ? b->rssi : (int16_t)0};
}

// ---- Wi-Fi Long Range (ESP-NOW broadcast, no access point) ----
static void onAir(const esp_now_recv_info_t *info, const uint8_t *d, int len) {
  if (len < 6 || len > 250) return;
  AirPacket p;
  p.rssi = info->rx_ctrl->rssi;
  p.len = len;
  memcpy(p.data, d, len);
  xQueueSend(airQ, &p, 0);
}

// Time on air of full packets: proves the Long Range rate (~8 ms or more; ordinary ESP-NOW ~2.5 ms).
// Only a packet sent while none is in flight is timed.
static volatile uint32_t sentAtUs, fullAirUs, pingAirUs;
static volatile int inFlight;
static volatile size_t timedLen;
static void onSent(const uint8_t *, esp_now_send_status_t) {
  uint32_t t = micros() - sentAtUs;
  if (timedLen == PACKET_MAX && (!fullAirUs || t < fullAirUs)) fullAirUs = t;
  if (timedLen == sizeof(Ping) && (!pingAirUs || t < pingAirUs)) pingAirUs = t;
  timedLen = 0;
  inFlight = inFlight - 1;
}

static bool startWifi() {
  WiFi.mode(WIFI_STA);
  if (esp_wifi_set_protocol(WIFI_IF_STA, WIFI_PROTOCOL_LR) != ESP_OK) return false;
  esp_wifi_set_channel(WIFI_CHANNEL, WIFI_SECOND_CHAN_NONE);
  // With BLE on, Wi-Fi must allow sleep, and with no access point it sleeps through most packets.
  // Monitor mode keeps the receiver on; nothing is read from it.
  wifi_promiscuous_filter_t none = {.filter_mask = 0};
  esp_wifi_set_promiscuous_filter(&none);
  esp_wifi_set_promiscuous(true);
  esp_wifi_set_max_tx_power(wifiPower.value * 4);  // 0.25 dBm units
  if (esp_now_init() != ESP_OK) return false;
  esp_now_register_recv_cb(onAir);
  esp_now_register_send_cb(onSent);
  esp_now_peer_info_t peer = {};
  memcpy(peer.peer_addr, BCAST, 6);
  peer.channel = WIFI_CHANNEL;
  peer.ifidx = WIFI_IF_STA;
  if (esp_now_add_peer(&peer) != ESP_OK) return false;
  esp_now_rate_config_t rate = {};
  rate.phymode = WIFI_PHY_MODE_LR;
  rate.rate = WIFI_PHY_RATE_LORA_250K;
  return esp_now_set_peer_rate_config(BCAST, &rate) == ESP_OK;
}

static bool wifiSend(const uint8_t *d, size_t n) {
  timedLen = inFlight == 0 ? n : 0;
  inFlight = inFlight + 1;
  sentAtUs = micros();
  bool ok = esp_now_send(BCAST, d, n) == ESP_OK;
  if (!ok) { inFlight = inFlight - 1; timedLen = 0; }
  wifiTx += ok;
  return ok;
}

// ---- LoRa ----
static bool startLora() {
  const Pins &p = isT3 ? PINS_T3 : PINS_RA02;
  if (!radio) {
    SPI.begin(p.sck, p.miso, p.mosi, p.nss);
    radio = new SX1278(new Module(p.nss, p.dio0, p.rst, RADIOLIB_NC, SPI, SPISettings(2000000, MSBFIRST, SPI_MODE0)));
  }
  int st = radio->begin(LORA_MHZ, 125.0, LORA_SF, 5, 0x12, loraPower.value);
  if (st != RADIOLIB_ERR_NONE) {
    say("LoRa NOT FOUND (err %d): check 3.3V GND SCK MISO MOSI NSS RST; Wi-Fi still works\n", st);
    return false;
  }
  radio->setCRC(true);
  radio->setPacketReceivedAction(onLoraIrq);
  loraIrq = false;
  radio->startReceive();
  say("LoRa OK: %.1f MHz SF%d %d dBm\n", LORA_MHZ, LORA_SF, loraPower.value);
  return true;
}

// False when not now: a packet is arriving, or the duty cycle is used up.
static bool loraSend(const uint8_t *d, size_t n) {
  static ChannelAccess channel;
  if (loraIrq || channel.quiet(millis())) return false;
  bool busy = radio->getModemStatus() & 0x0B;  // signal detected, synchronised or header valid
  if (!channel.mayStart(busy, millis())) return false;
  if (!duty.take(radio->getTimeOnAir(n) / 1000 + 1, millis())) return false;
  int st = radio->transmit(const_cast<uint8_t *>(d), n);
  loraIrq = false;  // TxDone uses the same pin
  radio->startReceive();
  channel.onSent(millis(), random(ChannelAccess::QUIET_MIN_MS, ChannelAccess::QUIET_MAX_MS));
  if (st == RADIOLIB_ERR_NONE) loraTx++;
  else {
    say("LoRa TX error %d%s\n", st, st == RADIOLIB_ERR_TX_TIMEOUT ? ": check the DIO0 wire" : "");
    note("lora_tx_error code=%d", st);
  }
  return true;
}

static void loraReceive() {
  uint8_t buf[255];
  size_t n = radio->getPacketLength();
  int st = radio->readData(buf, min(n, sizeof buf));
  int16_t rssi = radio->getRSSI();
  int8_t snr = radio->getSNR();
  loraIrq = false;
  radio->startReceive();
  if (st == RADIOLIB_ERR_NONE) onPacket(true, buf, n, rssi, snr);
  else loraBad++;
}

// ---- sending ----
static TxSlot *newSlot(Frame *f) {
  TxSlot *s = &tx[0];
  for (auto &t : tx) {
    if (!t.f) { s = &t; break; }
    if ((int32_t)(t.born - s->born) < 0) s = &t;  // all busy: the oldest gives way
  }
  free(s->f);
  s->f = f;
  s->id = nextId++;
  s->born = s->wifiNext = s->loraNext = millis();
  s->wifiSent = s->loraSent = 0;
  return s;
}

static void acceptFromPhone() {
  Frame *f;
  while (xQueueReceive(phoneQ, &f, 0) == pdTRUE) {
    newSlot(f);
    fromPhone++;
    recent.in(millis());
  }
}

static void usbInput() {
  static char line[64];
  static size_t n = 0;
  static FrameParser parser;
  if (usbPhone && millis() - usbHeard > USB_PHONE_MS) usbPhone = false;
  while (Serial.available()) {
    char c = Serial.read();
    usbHeard = millis();
    if (n == 0 && (!parser.idle() || c == 0x46)) {  // no typed command starts with 'F'
      if (!parser.feed(c)) continue;
      if (parser.control) {
        usbPhone = true;
        char t[64] = {};
        if (parser.len < sizeof t) { memcpy(t, parser.data, parser.len); runControl(t, answerUsb); }
      } else if (usbPhone) {
        queueFrame(parser);
      }
      continue;
    }
    if (c != '\n' && c != '\r') { if (n < sizeof line - 1) line[n++] = c; continue; }
    line[n] = 0;
    n = 0;
    if (!line[0]) continue;
    int len = atoi(line + 1);
    if (!strchr("wlb", line[0]) || line[1] != ' ') { runControl(line, answerUsb); continue; }
    if (len < 1 || len > (int)MAX_FRAME) continue;
    Frame *f = newFrame(len);
    if (!f) { say("no memory for a test\n"); continue; }
    f->wifi = line[0] != 'l';
    f->lora = line[0] != 'w';
    f->test = true;
    TxSlot *s = newSlot(f);
    for (int i = 0; i < len; i++) f->data[i] = testByte(i, s->id);
    say("TEST SENT id %u, %d bytes, Wi-Fi on air: ping %lu us / full packet %lu us\n", s->id, len, pingAirUs, fullAirUs);
  }
}

static void pumpFrames() {
  uint8_t buf[PACKET_MAX];
  TxSlot *oldest = nullptr;
  for (auto &t : tx) {
    if (!t.f) continue;
    size_t k = partsOf(t.f->len);
    if (wifiOk && t.f->wifi && t.wifiSent < k * WIFI_REPEATS && due(t.wifiNext)) {
      size_t n = buildPart(buf, myId, t.id, t.f->data, t.f->len, t.wifiSent % k, t.f->test);
      if (wifiSend(buf, n)) t.wifiSent++;
      t.wifiNext = millis() + random(WIFI_GAP_MS / 2, WIFI_GAP_MS * 3 / 2);
    }
    if (t.loraSent == k && (k > LORA_REPEAT_MAX_PARTS || duty.available(millis()) < LORA_REPEAT_MIN_BUDGET_MS)) t.loraSent = k * LORA_REPEATS;
    bool wifiDone = !wifiOk || !t.f->wifi || t.wifiSent >= k * WIFI_REPEATS;
    bool loraDone = !loraOk || !t.f->lora || t.loraSent >= k * LORA_REPEATS;
    if (wifiDone && loraDone) { free(t.f); t.f = nullptr; continue; }
    if (loraDone || !due(t.loraNext)) continue;
    // First copies go before repeats, then the oldest frame first.
    bool repeat = t.loraSent >= k, bestRepeat = oldest && oldest->loraSent >= partsOf(oldest->f->len);
    if (!oldest || (repeat != bestRepeat ? bestRepeat : (int32_t)(t.born - oldest->born) < 0)) oldest = &t;
  }
  // One LoRa packet per pass: it blocks for up to ~1.5 s.
  if (oldest) {
    size_t k = partsOf(oldest->f->len);
    size_t n = buildPart(buf, myId, oldest->id, oldest->f->data, oldest->f->len, oldest->loraSent % k, oldest->f->test);
    if (loraSend(buf, n) && ++oldest->loraSent == k) oldest->loraNext = millis() + random(200, 1000);
  }
}

static void pumpPings() {
  static uint32_t wifiNext = 0, loraNext = 0;
  static uint16_t seq = 0;
  if (wifiOk && due(wifiNext)) {
    Ping g = makePing(wifiPeers, seq++);
    wifiSend((uint8_t *)&g, sizeof g);
    wifiNext = millis() + random(WIFI_PING_MS * 9 / 10, WIFI_PING_MS * 11 / 10);
  }
  if (loraOk && due(loraNext)) {
    Ping g = makePing(loraPeers, seq++);
    if (loraSend((uint8_t *)&g, sizeof g)) loraNext = millis() + random(LORA_PING_MS * 8 / 10, LORA_PING_MS * 12 / 10);
    else loraNext = millis() + random(50, 300);
  }
}

// ---- status ----
static String describe(const Peers &peers, bool ok) {
  if (!ok) return "RADIO ERROR";
  const Peer *b = peers.best();
  if (!b) return "searching";
  char s[48];
  snprintf(s, sizeof s, "%04X %d/%s", b->id, b->rssi, b->hearsMe ? String(b->hearsMe).c_str() : "-");
  return s;
}

// The display turns a page every pageTime, its numbers are fresh every second: this node and its phone, its settings, then a page per node heard.
constexpr int PAGE_LINES = 6;
static int countPeers(const Peers &peers) {
  int n = 0;
  for (auto &x : peers.p) n += x.present;
  return n;
}
static void ownPage(String *l) {
  uint32_t s = millis() / 1000, in, sent;
  l[0] = "FMIW-" + String(idText) + "  up " + (s < 3600 ? String(s / 60) + " min" : String(s / 3600) + " h " + String(s / 60 % 60));
  int8_t dbm = 0;
  if (usbPhone) l[1] = "phone on USB";
  else if (!phoneOn) l[1] = "no phone";
  else l[1] = ble_gap_conn_rssi(phoneConn, &dbm) == 0 && dbm < 0 ? "phone ON  " + String(dbm) + " dBm" : String("phone ON");
  auto air = [](const char *name, bool ok, const Setting &power, const Peers &peers) {
    return String(name) + (ok ? " " + String(power.value) + " dBm, nodes: " + String(countPeers(peers)) : String(" RADIO ERROR"));
  };
  l[2] = air("LoRa", loraOk, loraPower, loraPeers);
  l[3] = air("WiFi", wifiOk, wifiPower, wifiPeers);
  recent.traffic(window.value, millis(), in, sent);
  l[4] = String(window.value) + " min: in " + String(in) + "  out " + String(sent);
  l[5] = "";
}
static void settingsPage(String *l) {
  l[0] = "Settings, firmware " + String(FIRMWARE);
  l[1] = "LoRa " + String(loraPower.value) + " dBm  " + String(LORA_MHZ, 1) + " SF" + String(LORA_SF);
  l[2] = "WiFi " + String(wifiPower.value) + " dBm  ch " + String(WIFI_CHANNEL);
  l[3] = "page " + String(pageTime.value) + " s, stats " + String(window.value) + " min";
  l[4] = "log " + String(ring.next() - ring.first()) + " of " + String(LogRing::LINES) + " lines";
  l[5] = "memory free " + String(ESP.getFreeHeap() / 1024) + " KB";
}
static void peerPage(const PeerHistory::Entry &e, int number, String *l) {
  char id[5];
  snprintf(id, sizeof id, "%04X", e.id);
  uint32_t none, frames;
  e.recent.traffic(window.value, millis(), none, frames);
  // One node may be in reach of Wi-Fi, the next one of LoRa only.
  bool lora = loraPeers.find(e.id), wifi = wifiPeers.find(e.id);
  l[0] = "#" + String(number) + "  " + id + "  " + (lora && wifi ? "LoRa+WiFi" : lora ? "LoRa" : wifi ? "WiFi" : "lost");
  auto radioLines = [&](const char *name, int radio, const Peers &peers, String *at) {
    const Peer *p = peers.find(e.id);
    Recent::Signal s = e.recent.signal(radio, window.value, millis());
    // I hear it / it hears me
    at[0] = String(name) + (p ? " " + String(p->rssi) + " / " + (p->hearsMe ? String(p->hearsMe) : String("-")) : String(" not heard"));
    at[1] = s.n ? "   avg " + String(s.avg) + "  min " + String(s.min) : String("   -");
  };
  radioLines("LoRa", LORA, loraPeers, l + 1);
  radioLines("WiFi", WIFI, wifiPeers, l + 3);
  l[5] = String(window.value) + " min: " + String(frames) + " msgs from it";
}
// False: no such page. The first two always exist.
static bool makePage(int n, String *l) {
  if (n == 0) { ownPage(l); return true; }
  if (n == 1) { settingsPage(l); return true; }
  const PeerHistory::Entry *e = history.shown(n - 2, window.value, millis());
  if (e) peerPage(*e, n - 1, l);
  return e;
}
static void showPage() {
  static int n = 0;
  static uint32_t since = 0;
  String l[PAGE_LINES];
  if (millis() - since >= (uint32_t)pageTime.value * 1000) { n++; since = millis(); }
  if (!makePage(n, l)) makePage(n = 0, l);
  oled->clear();
  for (int i = 0; i < PAGE_LINES; i++) oled->drawString(0, i * 10 + (i == PAGE_LINES - 1), l[i]);
  oled->display();
}
// "screen" on a terminal: what the display shows, and the widest line (128 fit).
static void printPages() {
  String l[PAGE_LINES];
  for (int n = 0; makePage(n, l); n++)
    for (int i = 0; i < PAGE_LINES; i++) say("screen %d |%s| %d\n", n + 1, l[i].c_str(), oled ? oled->getStringWidth(l[i]) : 0);
}

static void checkLost() {
  auto lost = [](const Peer *p, const char *name) {
    say("[%.1f] --- LOST %04X over %s, last %d dBm\n", millis() / 1000.0, p->id, name, p->rssi);
    note("lost peer=%04X via=%s dbm=%d", p->id, name, p->rssi);
  };
  while (Peer *p = loraPeers.nextLost(millis(), LORA_LOST_MS)) lost(p, "LoRa");
  while (Peer *p = wifiPeers.nextLost(millis(), WIFI_LOST_MS)) lost(p, "WiFi-LR");
}

static void status() {
  static uint32_t logNext = 10000, showNext = 0, statNext = STAT_MS;
  if (due(statNext)) {
    statNext = millis() + STAT_MS;
    const Peer *l = loraPeers.best(), *w = wifiPeers.best();
    // dbm: how I hear the peer, back: how it hears me
    note("stat lora_tx=%lu lora_rx=%lu lora_bad=%lu wifi_tx=%lu wifi_rx=%lu in=%lu out=%lu drop=%lu lora_dbm=%d lora_back=%d "
         "wifi_dbm=%d wifi_back=%d heap=%u",
         loraTx, loraRx, loraBad, wifiTx, wifiRx, fromPhone, toPhone, queueDrops, l ? l->rssi : 0, l ? l->hearsMe : 0,
         w ? w->rssi : 0, w ? w->hearsMe : 0, (unsigned)ESP.getFreeHeap());
  }
  if (due(logNext)) {
    logNext = millis() + 10000;
    say("[%.1f] %04X LoRa: %s | WiFi-LR: %s (I hear/hears me, dBm) | phone %s, in %lu out %lu | "
                  "lora tx %lu rx %lu bad %lu, wifi tx %lu rx %lu, heap %u\n",
                  millis() / 1000.0, myId, describe(loraPeers, loraOk).c_str(), describe(wifiPeers, wifiOk).c_str(),
                  phoneOn ? "ON" : "off", fromPhone, toPhone, loraTx, loraRx, loraBad, wifiTx, wifiRx,
                  (unsigned)ESP.getFreeHeap());
  }
  if (oled && due(showNext)) {
    showNext = millis() + 1000;
    showPage();
  }
}

void setup() {
  Serial.setRxBufferSize(4200);  // a whole frame may arrive while a LoRa packet is being sent
  Serial.begin(115200);
  delay(300);
  isT3 = strstr(ESP.getChipModel(), "PICO") != nullptr;
  uint8_t mac[6];
  esp_read_mac(mac, ESP_MAC_WIFI_STA);
  // The last two bytes can be 00 00-like on some chips, so all six are mixed in. 0 means "none".
  uint32_t h = 2166136261u;
  for (uint8_t b : mac) h = (h ^ b) * 16777619u;
  myId = (h >> 16) ^ h;
  if (!myId) myId = 1;
  nextId = esp_random();  // a rebooted node must not repeat ids the peer has just seen
  Serial.printf("\n=== node %04X, %s (%s) ===\n", myId, isT3 ? "LILYGO T3" : "ESP32 + Ra-02", ESP.getChipModel());

  snprintf(idText, sizeof idText, "%04X", myId);
  control.begin(idText, FIRMWARE, esp_random());
  loadSettings();
  phoneQ = xQueueCreate(8, sizeof(Frame *));
  controlQ = xQueueCreate(6, sizeof(ControlText));
  airQ = xQueueCreate(24, sizeof(AirPacket));
  if (isT3) {
    Wire.begin(21, 22);
    Wire.beginTransmission(0x3C);
    if (Wire.endTransmission() == 0) {
      oled = new SSD1306Wire(0x3C, 21, 22);
      oled->init();
      oled->flipScreenVertically();
      oled->setFont(ArialMT_Plain_10);
    }
  }
  if (!oled) control.hideLast();
  loraOk = startLora();
  startBle();
  wifiOk = startWifi();
  Serial.printf("WiFi Long Range %s\n", wifiOk ? "OK" : "FAILED");
  advertiseRadios();
  note("boot reason=%d lora=%d wifi=%d lora_power=%d wifi_power=%d", (int)esp_reset_reason(), loraOk, wifiOk,
       loraPower.value, wifiPower.value);
}

void loop() {
  static uint32_t heartbeat = 0, loraRetry = 0;
  static AirPacket p;
  if (!loraOk && due(loraRetry)) {
    loraOk = startLora();
    loraRetry = millis() + 15000;
    if (loraOk) advertiseRadios();
  }
  if (loraOk && loraIrq) loraReceive();
  while (xQueueReceive(airQ, &p, 0) == pdTRUE) onPacket(false, p.data, p.len, p.rssi, 0);
  acceptFromPhone();
  usbInput();
  ControlText t;
  while (xQueueReceive(controlQ, &t, 0) == pdTRUE) runControl(t.text, answerBle);
  pumpFrames();
  pumpPings();
  if ((phoneOn || usbPhone) && due(heartbeat)) {  // a zero byte between frames: StreamFramer skips it
    uint8_t zero = 0;
    if (phoneOn) notifyPhone(&zero, 1);
    if (usbPhone) Serial.write(&zero, 1);
    heartbeat = millis() + HEARTBEAT_MS;
  }
  checkLost();
  status();
  delay(2);
}
