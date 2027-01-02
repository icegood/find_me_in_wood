// Host tests: pio test -e native
#include <string>
#include <vector>
#include <unity.h>
#include <initializer_list>
#include "protocol.h"

void setUp() {}
void tearDown() {}
static uint8_t frame[MAX_FRAME];
static uint8_t pkt[MAX_PARTS][PACKET_MAX];
static size_t pktLen[MAX_PARTS];
static size_t split(uint16_t id, size_t len) {
  for (size_t i = 0; i < len; i++) frame[i] = i * 7 + id;
  for (size_t k = 0; k < partsOf(len); k++) pktLen[k] = buildPart(pkt[k], 0xABCD, id, frame, len, k);
  return partsOf(len);
}

void parser_resyncs_and_keeps_magic_in_body() {
  static FrameParser p;
  const uint8_t s[] = {0, 'x', 0x46, 0x46, 0x4D, 0, 3, 0x46, 0x4D, 9};
  int n = 0;
  for (uint8_t b : s) n += p.feed(b);
  TEST_ASSERT_EQUAL(1, n);
  TEST_ASSERT_EQUAL(3, p.len);
  TEST_ASSERT_EQUAL(0x46, p.data[0]);
}
void parser_drops_bad_lengths() {
  static FrameParser p;
  const uint8_t s[] = {0x46, 0x4D, 0, 0, 0x46, 0x4D, 0xFF, 0xFF, 0x46, 0x4D, 0, 1, 5};
  int n = 0;
  for (uint8_t b : s) n += p.feed(b);
  TEST_ASSERT_EQUAL(1, n);
  TEST_ASSERT_EQUAL(5, p.data[0]);
}
void every_size_survives_reverse_order_and_duplicates() {
  static Reassembler r;
  uint16_t id = 0;
  for (size_t len : {1, 239, 240, 241, 480, 1000, 2926, (int)MAX_FRAME}) {
    size_t k = split(++id, len), out = 0;
    int done = 0;
    for (int rep = 0; rep < 2; rep++)
      for (size_t i = k; i-- > 0;)
        if (const uint8_t *f = r.add(pkt[i], pktLen[i], 1, out)) {
          done++;
          TEST_ASSERT_EQUAL(len, out);
          TEST_ASSERT_EQUAL_MEMORY(frame, f, len);
        }
    TEST_ASSERT_EQUAL(1, done);
  }
}
void malformed_parts_are_ignored() {
  static Reassembler r;
  size_t out;
  split(1, 500);
  TEST_ASSERT_NULL(r.add(pkt[0], 8, 1, out));    // no body
  TEST_ASSERT_NULL(r.add(pkt[0], 100, 1, out));  // short middle part
  pkt[2][6] = 7;                                 // part >= parts
  TEST_ASSERT_NULL(r.add(pkt[2], pktLen[2], 1, out));
  split(2, 2040);
  pkt[8][7] = 200;                               // parts over the limit
  TEST_ASSERT_NULL(r.add(pkt[8], pktLen[8], 1, out));
}
void peers_found_lost_found() {
  Peers p;
  bool f;
  p.heard(5, -70, 9, 1000, f);
  TEST_ASSERT_TRUE(f);
  p.heard(5, -60, 9, 2000, f);
  TEST_ASSERT_FALSE(f);
  TEST_ASSERT_NULL(p.nextLost(12000, 10000));
  TEST_ASSERT_EQUAL(5, p.nextLost(12001, 10000)->id);
  TEST_ASSERT_NULL(p.best());
  p.heard(5, -80, 9, 13000, f);
  TEST_ASSERT_TRUE(f);
}
static std::vector<std::string> said;
static void hear(const char *t) { said.push_back(t); }

void parser_tells_control_from_frames() {
  FrameParser p;
  const uint8_t in[] = {0x46, 0x43, 0, 2, 'h', 'i', 0, 0x46, 0x4D, 0, 1, 9};
  std::vector<bool> kinds;
  for (uint8_t b : in) if (p.feed(b)) kinds.push_back(p.control);
  TEST_ASSERT_EQUAL(2, kinds.size());
  TEST_ASSERT_TRUE(kinds[0]);
  TEST_ASSERT_FALSE(kinds[1]);
  for (uint8_t b : {0x46, 0x43, 0x20, 0x20}) TEST_ASSERT_FALSE(p.feed(b));  // text, not a length
  TEST_ASSERT_TRUE(p.idle());
}

void parser_tells_the_radio_a_frame_is_for() {
  FrameParser p;
  int want[][2] = {{1, 1}, {1, 0}, {0, 1}};
  int i = 0;
  for (uint8_t kind : {0x4D, 0x4C, 0x57}) {
    bool whole = false;
    for (uint8_t b : {(uint8_t)0x46, kind, (uint8_t)0, (uint8_t)1, (uint8_t)9}) whole = p.feed(b);
    TEST_ASSERT_TRUE(whole);
    TEST_ASSERT_FALSE(p.control);
    TEST_ASSERT_EQUAL(want[i][0], p.lora);
    TEST_ASSERT_EQUAL(want[i++][1], p.wifi);
  }
}

void control_describes_and_changes_settings() {
  static LogRing log;
  Setting s[] = {{"lora_power", "dBm", 2, 10, 2}, {"wifi_power", "dBm", 2, 18, 18}};
  Control c(s, 2, log);
  c.begin("62DE", 2, 77);
  said.clear();
  TEST_ASSERT_NULL(c.handle("hello", 5, hear));
  TEST_ASSERT_EQUAL(3, said.size());
  TEST_ASSERT_EQUAL_STRING("node 62DE 2 77", said[0].c_str());
  TEST_ASSERT_EQUAL_STRING("setting lora_power 2 2 10 dBm", said[1].c_str());
  said.clear();
  TEST_ASSERT_EQUAL_PTR(&s[0], c.handle("set lora_power 10", 5, hear));
  TEST_ASSERT_EQUAL(10, s[0].value);
  TEST_ASSERT_EQUAL_STRING("setting lora_power 10 2 10 dBm", said[0].c_str());
  for (const char *bad : {"set lora_power 11", "set lora_power 1", "set lora_power", "set nope 3", "set lora_power 5 x", "", "log 1"}) {
    said.clear();
    TEST_ASSERT_NULL(c.handle(bad, 5, hear));
    TEST_ASSERT_EQUAL(1, said.size());
    TEST_ASSERT_EQUAL(0, said[0].find("error "));
  }
  TEST_ASSERT_EQUAL(10, s[0].value);
}

void log_is_read_in_pieces_and_restarts_after_a_reboot() {
  static LogRing log;
  Control c(nullptr, 0, log);
  c.begin("62DE", 2, 77);
  for (int i = 0; i < 70; i++) log.add(i * 10, ("stat n=" + std::to_string(i)).c_str());
  said.clear();
  c.handle("log 77 60", 900, hear);
  TEST_ASSERT_EQUAL(11, said.size());
  TEST_ASSERT_EQUAL_STRING("line 60 600 stat n=60", said[0].c_str());
  TEST_ASSERT_EQUAL_STRING("end 70 70 900 77", said[10].c_str());
  said.clear();
  c.handle("log 5 60", 900, hear);  // the phone knew an earlier boot
  TEST_ASSERT_EQUAL(Control::LINES_PER_ANSWER + 1, said.size());
  TEST_ASSERT_EQUAL_STRING("line 22 220 stat n=22", said[0].c_str());  // 48 lines kept
  TEST_ASSERT_EQUAL_STRING("end 38 70 900 77", said.back().c_str());
  said.clear();
  c.handle("log 77 70", 900, hear);
  TEST_ASSERT_EQUAL(1, said.size());
}

void recent_counts_only_the_window() {
  static Recent r;
  const uint32_t MIN = 60000;
  r.heard(0, -50, 0);
  r.heard(0, -61, 1 * MIN);
  r.heard(0, -40, 9 * MIN);
  r.heard(1, -30, 9 * MIN);
  r.in(0); r.in(9 * MIN); r.out(9 * MIN);
  Recent::Signal s = r.signal(0, 10, 9 * MIN + 5);
  TEST_ASSERT_EQUAL(3, s.n);
  TEST_ASSERT_EQUAL(-50, s.avg);  // -50.3
  TEST_ASSERT_EQUAL(-61, s.min);
  TEST_ASSERT_EQUAL(-30, r.signal(1, 10, 9 * MIN).avg);
  TEST_ASSERT_EQUAL(-40, r.signal(0, 1, 9 * MIN).min);   // a shorter window at once
  TEST_ASSERT_EQUAL(2, r.signal(0, 10, 10 * MIN).n);     // the first minute fell out
  TEST_ASSERT_EQUAL(0, r.signal(0, 10, 30 * MIN).n);
  uint32_t in, out;
  r.traffic(10, 9 * MIN, in, out);
  TEST_ASSERT_EQUAL(2, in);
  TEST_ASSERT_EQUAL(1, out);
  r.heard(0, -70, 60 * MIN);                             // reuses the first minute's bucket
  TEST_ASSERT_EQUAL(-70, r.signal(0, 1, 60 * MIN).min);
  TEST_ASSERT_EQUAL(3, r.signal(0, 60, 60 * MIN).n);
}

void peers_are_named_in_turn() {
  Peers t;
  bool found;
  TEST_ASSERT_NULL(t.nextNamed());
  t.heard(0xA, -50, 0, 0, found);
  TEST_ASSERT_EQUAL(0xA, t.nextNamed()->id);
  TEST_ASSERT_EQUAL(0xA, t.nextNamed()->id);
  t.heard(0xB, -90, 0, 0, found);
  TEST_ASSERT_EQUAL(0xB, t.nextNamed()->id);
  TEST_ASSERT_EQUAL(0xA, t.nextNamed()->id);
  TEST_ASSERT_EQUAL(-90, t.find(0xB)->rssi);
  TEST_ASSERT_NULL(t.find(0xC));
  Peer p = {};
  p.onPing(1, 1, -60);
  for (int i = 0; i < 7; i++) p.onPing(1, 2, -40);  // it names others, too
  TEST_ASSERT_EQUAL(-60, p.hearsMe);
  p.onPing(1, 2, -40);
  TEST_ASSERT_EQUAL(0, p.hearsMe);                  // but never me any more
  p.onPing(1, 1, -61);
  p.onPing(1, 0, 0);                                // it hears nobody
  TEST_ASSERT_EQUAL(0, p.hearsMe);
}

void history_keeps_each_node_apart() {
  PeerHistory h;
  const uint32_t MIN = 60000;
  h.of(0xA, 0)->heard(0, -50, 0);
  h.of(0xB, 1000)->heard(0, -80, 1000);
  h.of(0xA, 2000)->heard(0, -60, 2000);
  TEST_ASSERT_EQUAL(0xA, h.shown(0, 10, 3000)->id);  // in the order they appeared
  TEST_ASSERT_EQUAL(-55, h.shown(0, 10, 3000)->recent.signal(0, 10, 3000).avg);
  TEST_ASSERT_EQUAL(-80, h.shown(1, 10, 3000)->recent.signal(0, 10, 3000).min);
  TEST_ASSERT_NULL(h.shown(2, 10, 3000));
  h.of(0xB, 9 * MIN);
  TEST_ASSERT_EQUAL(0xB, h.shown(0, 5, 9 * MIN)->id);  // 0xA is silent for too long
  TEST_ASSERT_NULL(h.shown(1, 5, 9 * MIN));
  for (uint16_t id = 1; id < PeerHistory::N; id++) h.of(id, 10 * MIN + id);  // one too many: 0xA gives way
  TEST_ASSERT_NULL(h.shown(PeerHistory::N, 60, 11 * MIN));
  for (size_t i = 0; i < PeerHistory::N; i++) TEST_ASSERT_NOT_EQUAL(0xA, h.shown(i, 60, 11 * MIN)->id);
}

void channel_waits_for_others_and_stays_quiet_after_own() {
  ChannelAccess c;
  TEST_ASSERT_TRUE(c.mayStart(false, 0));
  for (uint32_t t : {1000u, 1001u, 3999u}) TEST_ASSERT_FALSE(c.mayStart(true, t));  // even and odd start
  TEST_ASSERT_TRUE(c.mayStart(true, 4000));   // stuck busy: noise
  c.onSent(5000, 1200);
  TEST_ASSERT_FALSE(c.mayStart(false, 6199));
  TEST_ASSERT_FALSE(c.mayStart(true, 6200));  // the busy wait starts anew
  TEST_ASSERT_TRUE(c.mayStart(false, 6300));
  c.onSent(0xFFFFFF00u, 1200);                // the clock wraps after 49 days
  TEST_ASSERT_FALSE(c.mayStart(false, 100));
  TEST_ASSERT_TRUE(c.mayStart(false, 1000));
}

void duty_is_ten_percent() {
  DutyBudget d;
  TEST_ASSERT_TRUE(d.take(60000, 0));
  TEST_ASSERT_EQUAL(900, d.available(9000));
  TEST_ASSERT_FALSE(d.take(1000, 9000));
  TEST_ASSERT_TRUE(d.take(1000, 10000));
}
int main() {
  UNITY_BEGIN();
  RUN_TEST(parser_resyncs_and_keeps_magic_in_body);
  RUN_TEST(parser_drops_bad_lengths);
  RUN_TEST(every_size_survives_reverse_order_and_duplicates);
  RUN_TEST(malformed_parts_are_ignored);
  RUN_TEST(peers_found_lost_found);
  RUN_TEST(parser_tells_control_from_frames);
  RUN_TEST(parser_tells_the_radio_a_frame_is_for);
  RUN_TEST(control_describes_and_changes_settings);
  RUN_TEST(log_is_read_in_pieces_and_restarts_after_a_reboot);
  RUN_TEST(recent_counts_only_the_window);
  RUN_TEST(peers_are_named_in_turn);
  RUN_TEST(history_keeps_each_node_apart);
  RUN_TEST(channel_waits_for_others_and_stays_quiet_after_own);
  RUN_TEST(duty_is_ten_percent);
  return UNITY_END();
}
