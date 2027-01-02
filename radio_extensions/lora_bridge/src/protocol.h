// Pure logic of the node (no Arduino): tested on the host with `pio test -e native`.
//
// Phone side: 0x46 0x4D | u16be length | frame   (same as StreamFramer.kt)
//             0x46 0x4C | ... as 0x4D, for LoRa only; 0x46 0x57: for Wi-Fi only (0x4D: both radios)
//             0x46 0x43 | u16be length | text    control channel, see Control (NodeControl.kt in the app).
// The node sends control text as an answer, and "via <radio>" before each frame: the radio it came over.
// Text never holds "FM": an app or a firmware without the control channel skips it as noise.
// Air side, identical on LoRa and Wi-Fi, little-endian:
//   data: 'F' 'X' | src u16 | frame id u16 | part u8 | parts u8 | up to 240 bytes
//   test: 'F' 'T' | as data; body byte i = i * 7 + frame id. Checked and logged, never given to a phone
//   ping: 'F' 'P' | src u16 | seq u16 | heard u16 | heardRssi i16
// Parts heard on either radio complete the same frame; a finished frame is delivered once.
#pragma once
#include <new>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

constexpr size_t MAX_FRAME = 4096;  // the app was seen sending 2.9 KB (2027-01-01)
constexpr size_t CONTROL_MAX = 512;  // less than two text characters read as a length (0x2020)
constexpr size_t PART_MAX = 240;  // + header fits both ESP-NOW (250) and LoRa (255)
constexpr size_t MAX_PARTS = (MAX_FRAME + PART_MAX - 1) / PART_MAX;

struct __attribute__((packed)) DataHdr {
  uint8_t m0, m1;
  uint16_t src, id;
  uint8_t part, parts;
};
struct __attribute__((packed)) Ping {
  uint8_t m0, m1;
  uint16_t src, seq;
  uint16_t heard;     // node this sender hears on the same radio, 0 = none
  int16_t heardRssi;  // and how strongly
};
constexpr size_t PACKET_MAX = sizeof(DataHdr) + PART_MAX;

inline size_t partsOf(size_t len) { return (len + PART_MAX - 1) / PART_MAX; }

inline uint8_t testByte(size_t i, uint16_t id) { return i * 7 + id; }

inline size_t buildPart(uint8_t *out, uint16_t src, uint16_t id, const uint8_t *f, size_t len, size_t part,
                        bool test = false) {
  DataHdr h = {'F', (uint8_t)(test ? 'T' : 'X'), src, id, (uint8_t)part, (uint8_t)partsOf(len)};
  size_t off = part * PART_MAX, n = len - off < PART_MAX ? len - off : PART_MAX;
  memcpy(out, &h, sizeof h);
  memcpy(out + sizeof h, f + off, n);
  return sizeof h + n;
}

// Byte stream from the phone -> frames: M0 -> M1 -> LenHi -> LenLo -> Body -> M0.
// `control` tells a control text from an app frame, `lora` and `wifi` the radios the frame is for.
class FrameParser {
 public:
  uint8_t data[MAX_FRAME];
  size_t len = 0;
  bool control = false, lora = true, wifi = true;
  void reset() { st_ = 0; }
  bool idle() const { return st_ == 0; }
  bool feed(uint8_t b) {  // true: data/len hold a whole frame
    switch (st_) {
      case 0: st_ = b == 0x46; break;
      case 1:
        control = b == 0x43;
        lora = b != 0x57;
        wifi = b != 0x4C;
        st_ = b == 0x4D || b == 0x43 || b == 0x4C || b == 0x57 ? 2 : b == 0x46 ? 1 : 0;
        break;
      case 2: len = (size_t)b << 8; st_ = 3; break;
      case 3: len |= b; got_ = 0; st_ = len >= 1 && len <= (control ? CONTROL_MAX : MAX_FRAME) ? 4 : 0; break;
      default:
        data[got_++] = b;
        if (got_ == len) { st_ = 0; return true; }
    }
    return false;
  }

 private:
  int st_ = 0;
  size_t got_ = 0;
};

// Parts -> frames. Unfinished frames die after TIMEOUT_MS or when a newer one needs the slot.
class Reassembler {
 public:
  static constexpr uint32_t TIMEOUT_MS = 60000;
  // Returns the whole frame once (len set), else nullptr.
  const uint8_t *add(const uint8_t *p, size_t n, uint32_t now, size_t &len) {
    DataHdr h;
    if (n <= sizeof h || n > PACKET_MAX) return nullptr;
    memcpy(&h, p, sizeof h);
    size_t body = n - sizeof h;
    if (h.m0 != 'F' || (h.m1 != 'X' && h.m1 != 'T') || h.parts < 1 || h.parts > MAX_PARTS || h.part >= h.parts) return nullptr;
    bool last = h.part == h.parts - 1;
    if ((!last && body != PART_MAX) || h.part * PART_MAX + body > MAX_FRAME) return nullptr;
    uint32_t key = (uint32_t)h.src << 16 | h.id;
    for (size_t i = 0; i < doneN_; i++) if (done_[i] == key) return nullptr;
    Slot *s = nullptr;
    for (auto &x : slots_) if (x.used && x.key == key) s = &x;
    if (s && s->parts != h.parts) return nullptr;
    if (!s) {
      s = &slots_[0];
      for (auto &x : slots_) {
        if (!x.used || now - x.born > TIMEOUT_MS) { s = &x; break; }
        if (now - x.born > now - s->born) s = &x;
      }
      s->used = true; s->key = key; s->parts = h.parts; s->mask = 0; s->born = now; s->len = 0;
    }
    memcpy(s->data + h.part * PART_MAX, p + sizeof h, body);
    s->mask |= 1u << h.part;
    if (last) s->len = h.part * PART_MAX + body;
    if (s->mask != (1u << s->parts) - 1) return nullptr;
    s->used = false;
    done_[doneAt_] = key;
    doneAt_ = (doneAt_ + 1) % DONE;
    if (doneN_ < DONE) doneN_++;
    len = s->len;
    return s->data;
  }

 private:
  static constexpr size_t DONE = 32;
  struct Slot { bool used; uint32_t key, born, mask; uint8_t parts; size_t len; uint8_t data[MAX_FRAME]; };
  Slot slots_[3] = {};
  uint32_t done_[DONE] = {};
  size_t doneN_ = 0, doneAt_ = 0;
};

// Who is heard, one table per radio: unknown -> found (any packet) -> lost (silent) -> found...
struct Peer {
  uint16_t id; bool present; uint32_t last; int16_t rssi; int8_t snr;
  int16_t hearsMe;   // dBm, 0 = unknown
  uint8_t unnamed;   // its pings in a row that named another node
  // A ping names one node its sender hears, each in turn: not being named a few times means nothing yet.
  void onPing(uint16_t myId, uint16_t heard, int16_t heardRssi) {
    if (heard == myId) { hearsMe = heardRssi; unnamed = 0; }
    else if (!heard || ++unnamed >= 8) { hearsMe = 0; unnamed = 0; }
  }
};
class Peers {
 public:
  static constexpr size_t N = 8;
  Peer p[N] = {};
  Peer *heard(uint16_t id, int16_t rssi, int8_t snr, uint32_t now, bool &found) {
    Peer *s = nullptr;
    for (auto &x : p) if (x.id == id) s = &x;
    if (!s) {
      for (auto &x : p) if (!x.present) { s = &x; break; }
      if (!s) return nullptr;
      *s = Peer{};
      s->id = id;
    }
    found = !s->present;
    s->present = true; s->rssi = rssi; s->snr = snr; s->last = now;
    return s;
  }
  Peer *nextLost(uint32_t now, uint32_t silentMs) {
    for (auto &x : p) if (x.present && now - x.last > silentMs) { x.present = false; x.hearsMe = 0; return &x; }
    return nullptr;
  }
  // The node to name in the next ping: every present one in turn.
  const Peer *nextNamed() {
    for (size_t i = 1; i <= N; i++) {
      size_t k = (named_ + i) % N;
      if (p[k].present) { named_ = k; return &p[k]; }
    }
    return nullptr;
  }
  const Peer *find(uint16_t id) const {
    for (auto &x : p) if (x.present && x.id == id) return &x;
    return nullptr;
  }
  const Peer *best() const {
    const Peer *b = nullptr;
    for (auto &x : p) if (x.present && (!b || x.rssi > b->rssi)) b = &x;
    return b;
  }

 private:
  size_t named_ = N - 1;
};

// When a node may start a LoRa packet: free -> (busy heard) waiting -> free; sent -> quiet -> free.
// A packet already on the air when we start listening cannot be detected (its preamble is missed), so
// after its own packet a node stays quiet for longer than the longest packet (~1.1 s).
class ChannelAccess {
 public:
  static constexpr uint32_t QUIET_MIN_MS = 1200, QUIET_MAX_MS = 2000, BUSY_MAX_MS = 3000;
  bool quiet(uint32_t now) const { return sent_ && now - sentAt_ < quietMs_; }
  bool mayStart(bool busy, uint32_t now) {
    if (quiet(now)) return false;
    if (!busy) { waiting_ = false; return true; }
    if (!waiting_) { waiting_ = true; busyAt_ = now; }
    return now - busyAt_ >= BUSY_MAX_MS;  // longer than any packet: noise, not a node
  }
  void onSent(uint32_t now, uint32_t quietMs) { sent_ = true; waiting_ = false; sentAt_ = now; quietMs_ = quietMs; }

 private:
  bool sent_ = false, waiting_ = false;
  uint32_t sentAt_ = 0, quietMs_ = 0, busyAt_ = 0;
};

// 10 % duty cycle of the 433 MHz band, with up to a minute of airtime saved up.
class DutyBudget {
 public:
  // Milliseconds of airtime that may be used now.
  uint32_t available(uint32_t now) {
    uint32_t add = (now - last_) / 10;
    last_ += add * 10;
    have_ = have_ + add > CAP ? CAP : have_ + add;
    return have_;
  }
  bool take(uint32_t airMs, uint32_t now) {
    if (airMs > available(now)) return false;
    have_ -= airMs;
    return true;
  }

 private:
  static constexpr uint32_t CAP = 60000;
  uint32_t have_ = CAP, last_ = 0;
};

// Signal and traffic of the last minutes: one bucket per minute, so the window can change at any time.
class Recent {
 public:
  static constexpr int MAX_MINUTES = 60, RADIOS = 2;
  struct Signal { uint32_t n; int avg, min; };  // dBm; n = packets heard, 0: avg and min mean nothing
  void heard(int radio, int rssi, uint32_t nowMs) {
    Radio &r = at(nowMs).r[radio];
    if (!r.n || rssi < r.min) r.min = rssi;
    r.sum += rssi;
    r.n++;
  }
  void in(uint32_t nowMs) { at(nowMs).in++; }
  void out(uint32_t nowMs) { at(nowMs).out++; }
  Signal signal(int radio, int minutes, uint32_t nowMs) const {
    int32_t sum = 0;
    Signal s = {0, 0, 0};
    each(minutes, nowMs, [&](const Bucket &b) {
      const Radio &r = b.r[radio];
      if (!r.n) return;
      if (!s.n || r.min < s.min) s.min = r.min;
      s.n += r.n;
      sum += r.sum;
    });
    if (s.n) s.avg = (sum - (int32_t)s.n / 2) / (int32_t)s.n;  // rounded, the values are negative
    return s;
  }
  void traffic(int minutes, uint32_t nowMs, uint32_t &in, uint32_t &out) const {
    in = out = 0;
    each(minutes, nowMs, [&](const Bucket &b) { in += b.in; out += b.out; });
  }

 private:
  struct Radio { int32_t sum; uint16_t n; int16_t min; };
  struct Bucket { uint32_t minute; Radio r[RADIOS]; uint16_t in, out; };
  Bucket b_[MAX_MINUTES] = {};  // minute is stored + 1, 0 = never used
  Bucket &at(uint32_t nowMs) {
    uint32_t m = nowMs / 60000;
    Bucket &b = b_[m % MAX_MINUTES];
    if (b.minute != m + 1) { b = Bucket{}; b.minute = m + 1; }
    return b;
  }
  template <class F> void each(int minutes, uint32_t nowMs, F f) const {
    uint32_t m = nowMs / 60000;
    for (uint32_t i = 0; i < (uint32_t)minutes && i <= m; i++) {
      const Bucket &b = b_[(m - i) % MAX_MINUTES];
      if (b.minute == m - i + 1) f(b);
    }
  }
};

// Recent per node, for the display: in the order the nodes appeared. A new node takes the place of the
// one silent for longest. Recent's "out" counts here the frames that came from that node.
class PeerHistory {
 public:
  static constexpr size_t N = 5;
  struct Entry { uint16_t id; uint32_t last; Recent recent; };
  ~PeerHistory() { for (Entry *e : e_) delete e; }
  Recent *of(uint16_t id, uint32_t nowMs) {
    Entry **slot = nullptr;
    for (Entry *&e : e_) {
      if (e && e->id == id) { e->last = nowMs; return &e->recent; }
      if (!slot || (*slot && (!e || (int32_t)(e->last - (*slot)->last) < 0))) slot = &e;
    }
    if (!*slot) *slot = new (std::nothrow) Entry;  // on the heap: static memory is full
    if (!*slot) return nullptr;
    **slot = Entry{id, nowMs, Recent()};
    return &(*slot)->recent;
  }
  // The i-th node heard within the last minutes; null = no more.
  const Entry *shown(size_t i, int minutes, uint32_t nowMs) const {
    for (const Entry *e : e_)
      if (e && nowMs - e->last < (uint32_t)minutes * 60000 && i-- == 0) return e;
    return nullptr;
  }

 private:
  Entry *e_[N] = {};
};

// The last log lines, kept for the phone: each has a number, so a phone asks only for what it has not read.
class LogRing {
 public:
  static constexpr size_t LINES = 48, WIDTH = 200;
  void add(uint32_t upMs, const char *text) {
    Line &l = lines_[next_ % LINES];
    l.up = upMs;
    snprintf(l.text, WIDTH, "%s", text);
    next_++;
  }
  uint32_t next() const { return next_; }
  uint32_t first() const { return next_ > LINES ? next_ - LINES : 0; }
  const char *get(uint32_t seq, uint32_t &upMs) const {
    if (seq < first() || seq >= next_) return nullptr;
    upMs = lines_[seq % LINES].up;
    return lines_[seq % LINES].text;
  }

 private:
  struct Line { uint32_t up; char text[WIDTH]; };
  Line lines_[LINES] = {};
  uint32_t next_ = 0;
};

// What a phone or a terminal may change. The node describes its settings itself, so the app needs no
// knowledge of the radios.
struct Setting { const char *key, *unit; int min, max, value; };

// Control channel, one text per frame (or per line typed on USB):
//   hello                  -> node <id> <firmware> <boot>, then every setting
//   set <key> <value>      -> setting <key> <value> <min> <max> <unit>   or   error <why>
//   hello also answers       radio <name> <ok|error> <detail>   for each radio of the board, and so does stats
//   stats                  -> stats <minutes> <in> <out>, then signal <radio> <now> <back> <average> <lowest>
//                             for each radio that hears a node; back = how that node hears this one, 0 = unknown.
//                             Answered in main.cpp, which knows the radios.
//   log <boot> <from>      -> line <number> <uptime ms> <text> ..., end <next> <newest> <uptime ms> <boot>
// Asked with another boot number (the node restarted since), log starts from the oldest line kept.
class Control {
 public:
  static constexpr int LINES_PER_ANSWER = 16;
  using Out = void (*)(const char *text);
  Control(Setting *s, size_t n, LogRing &log) : s_(s), n_(n), log_(log) {}
  void hideLast() { n_--; }  // a setting this board has no use for
  void begin(const char *id, int firmware, uint32_t boot) { id_ = id; fw_ = firmware; boot_ = boot; }

  // Returns the setting that was changed, for the caller to apply and store; nullptr when none was.
  const Setting *handle(const char *text, uint32_t upMs, Out out) {
    char key[24], b[LogRing::WIDTH + 48];
    int value;
    unsigned long boot, from;
    char rest;
    if (!strcmp(text, "hello")) {
      snprintf(b, sizeof b, "node %s %d %lu", id_, fw_, (unsigned long)boot_);
      out(b);
      for (size_t i = 0; i < n_; i++) describe(s_[i], out);
    } else if (sscanf(text, "set %23s %d %c", key, &value, &rest) == 2) {
      for (size_t i = 0; i < n_; i++) {
        if (strcmp(s_[i].key, key)) continue;
        if (value < s_[i].min || value > s_[i].max) {
          snprintf(b, sizeof b, "error %s takes %d to %d", key, s_[i].min, s_[i].max);
          out(b);
          return nullptr;
        }
        s_[i].value = value;
        describe(s_[i], out);
        return &s_[i];
      }
      out("error no such setting");
    } else if (sscanf(text, "log %lu %lu %c", &boot, &from, &rest) == 2) {
      uint32_t seq = boot == boot_ && from >= log_.first() && from <= log_.next() ? from : log_.first();
      for (int i = 0; i < LINES_PER_ANSWER && seq < log_.next(); i++, seq++) {
        uint32_t at = 0;
        const char *l = log_.get(seq, at);
        snprintf(b, sizeof b, "line %lu %lu %s", (unsigned long)seq, (unsigned long)at, l);
        out(b);
      }
      snprintf(b, sizeof b, "end %lu %lu %lu %lu", (unsigned long)seq, (unsigned long)log_.next(), (unsigned long)upMs,
               (unsigned long)boot_);
      out(b);
    } else {
      out("error unknown command");
    }
    return nullptr;
  }

 private:
  static void describe(const Setting &s, Out out) {
    char b[80];
    snprintf(b, sizeof b, "setting %s %d %d %d %s", s.key, s.value, s.min, s.max, s.unit);
    out(b);
  }
  Setting *s_;
  size_t n_;
  LogRing &log_;
  const char *id_ = "";
  int fw_ = 0;
  uint32_t boot_ = 0;
};
