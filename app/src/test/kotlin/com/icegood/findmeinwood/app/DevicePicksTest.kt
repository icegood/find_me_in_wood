package com.icegood.findmeinwood.app

import com.icegood.findmeinwood.core.model.MemberId
import com.icegood.findmeinwood.core.model.TransportId.LORA
import com.icegood.findmeinwood.core.model.TransportId.WIFI_LONG
import com.icegood.findmeinwood.core.session.LinkNegotiator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DevicePicksTest {
    private val ira = MemberId(ByteArray(32) { 1 })
    private val oleh = MemberId(ByteArray(32) { 2 })
    private fun link(id: MemberId, vararg mine: com.icegood.findmeinwood.core.model.TransportId) =
        LinkNegotiator.LinkView(id, mine.toList(), mine.toList(), mine.toList(), emptyList(), mine.toList(), null, null, 0)

    @Test
    fun `a device is picked per member and channel, and forgotten with the device`() {
        var p = DevicePicks.pick(emptyMap(), ira, LORA, "a")
        p = DevicePicks.pick(p, ira, WIFI_LONG, "b")
        assertEquals("a", DevicePicks.of(p, ira, LORA))
        assertNull(DevicePicks.of(p, oleh, LORA))
        val links = listOf(link(ira, LORA, WIFI_LONG), link(oleh, LORA))
        assertEquals(setOf("a", null), DevicePicks.wanted(p, links, LORA))
        assertEquals(setOf<String?>("b"), DevicePicks.wanted(p, links, WIFI_LONG))
        assertEquals("b", DevicePicks.of(DevicePicks.without(p, "a"), ira, WIFI_LONG))
        assertTrue(DevicePicks.without(DevicePicks.without(p, "a"), "b").isEmpty())
        assertTrue(DevicePicks.pick(DevicePicks.pick(p, ira, LORA, null), ira, WIFI_LONG, null).isEmpty())
    }
}
