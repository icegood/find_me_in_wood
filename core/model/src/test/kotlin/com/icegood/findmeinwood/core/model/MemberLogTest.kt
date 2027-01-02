package com.icegood.findmeinwood.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MemberLogTest {
    private val log = MemberLog("62DE", 77, listOf(MemberLogLine(5, 1_000, "found peer=9BF7"), MemberLogLine(6, 2_000, "stat in=1")))

    @Test
    fun `roundtrip, and nothing else reads as a member log`() {
        val wire = MemberLogCodec.encode(log)
        assertEquals(log, MemberLogCodec.decode(wire))
        assertNull(MemberLogCodec.decode(wire.copyOf(20)), "cut short")
        assertNull(MemberLogCodec.decode(MemberLogCodec.MAGIC))
        assertNull(MemberLogCodec.decode(PayloadCodec.encode(BeaconPayload())))
        assertNull(RosterCodec.decode(wire))
        assertNull(RekeyCodec.decode(wire))
        assertNull(PayloadCodec.tryDecodeChat(wire))
    }
}
