// Host tests: pio test -e native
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
  RUN_TEST(channel_waits_for_others_and_stays_quiet_after_own);
  RUN_TEST(duty_is_ten_percent);
  return UNITY_END();
}
