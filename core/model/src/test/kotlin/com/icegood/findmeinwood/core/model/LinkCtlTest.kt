package com.icegood.findmeinwood.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinkCtlTest {
    @Test
    fun `link control survives the beacon codec and is absent by default`() {
        val sel = LinkSel(byteArrayOf(1, 2, 3, 4), TransportId.SMS, 7)
        val ctl = LinkCtl(
            offers = listOf(LinkOffer(TransportId.BLUETOOTH), LinkOffer(TransportId.SMS, "+380001")),
            acks = listOf(LinkAck(byteArrayOf(5, 6, 7, 8), 42)),
            sel = listOf(sel),
            name = "Ira",
            hubs = listOf(LinkHub(byteArrayOf(9, 9, 9, 9), picked = true)),
        )
        val back = PayloadCodec.decode(PayloadCodec.encode(BeaconPayload(link = ctl))).link!!
        assertEquals(3, back.v)
        assertEquals(ctl.offers, back.offers)
        assertTrue(back.sel.single().p.contentEquals(byteArrayOf(1, 2, 3, 4)))
        assertEquals(TransportId.SMS, back.sel.single().t)
        assertEquals(7, back.sel.single().e)
        assertEquals(42, back.acks.single().h)
        assertEquals("Ira", back.name)
        assertTrue(back.hubs.single().p.contentEquals(byteArrayOf(9, 9, 9, 9)) && back.hubs.single().picked)
        assertNull(PayloadCodec.decode(PayloadCodec.encode(BeaconPayload())).link)
        assertEquals(LinkCtl(), LinkCtl(v = 3, offers = emptyList(), acks = emptyList(), sel = emptyList()))
        assertEquals("+1", LinkOffer(TransportId.SMS, "+1").copy().addr)
    }

    @Test
    fun `link status - usable without a reason, greyed with one`() {
        val ok = LinkStatus("SMS", TransportId.SMS, addr = "+1")
        assertEquals(null, ok.reason)
        assertEquals(null, ok.fix)
        val off = ok.copy(reason = "set this phone's number", fix = LinkFix.SET_PHONE_NUMBER, addr = null)
        kotlin.test.assertNotEquals(ok, off)
        assertEquals(5, LinkFix.entries.size)
        assertEquals(LinkFix.ALLOW_SMS, LinkFix.valueOf("ALLOW_SMS"))
    }

    /** What an app before Wi-Fi Long Range decodes: its enum has no such name. */
    @Suppress("unused")
    private enum class OldTransport { WIFI_DIRECT, BLUETOOTH, LORA, INTERNET, SMS }
    @kotlinx.serialization.Serializable private class OldOffer(val t: OldTransport)
    @kotlinx.serialization.Serializable private class OldAck(val h: Int, val t: List<OldTransport>? = null)
    @kotlinx.serialization.Serializable private class OldSel(val t: OldTransport)
    @kotlinx.serialization.Serializable
    private class OldCtl(val offers: List<OldOffer> = emptyList(), val acks: List<OldAck> = emptyList(), val sel: List<OldSel> = emptyList())
    @kotlinx.serialization.Serializable private class OldBeacon(val link: OldCtl? = null)

    @Test
    fun `Wi-Fi Long Range gets through and an older app still reads the beacon`() {
        val me = byteArrayOf(1, 2, 3, 4)
        val both = listOf(TransportId.LORA, TransportId.WIFI_LONG)
        val wire = PayloadCodec.encode(
            BeaconPayload(
                link = LinkCtl(
                    offers = both.map { LinkOffer(it) },
                    acks = listOf(LinkAck(me, 5, both), LinkAck(me, 6)),
                    sel = both.map { LinkSel(me, it, 2) },
                ),
            ),
        )
        val back = PayloadCodec.decode(wire).link!!
        assertEquals(both, back.offers.map { it.t })
        assertEquals(listOf(both, null), back.acks.map { it.t })
        assertEquals(both, back.sel.map { it.t })
        assertTrue(back.xOffers.isEmpty() && back.xSel.isEmpty() && back.acks.all { it.x.isEmpty() })

        val old = kotlinx.serialization.cbor.Cbor { ignoreUnknownKeys = true }.decodeFromByteArray(OldBeacon.serializer(), wire).link!!
        assertEquals(listOf(OldTransport.LORA), old.offers.map { it.t })
        assertEquals(listOf(OldTransport.LORA), old.acks.first().t)
        assertEquals(listOf(OldTransport.LORA), old.sel.map { it.t })
    }

    @Test
    fun `a transport of a newer app is left out`() {
        val ctl = LinkCtl(xOffers = listOf("LASER", "WIFI_LONG"), xSel = listOf(LinkSelNamed(byteArrayOf(1), "LASER", 1))).fromWire()
        assertEquals(listOf(TransportId.WIFI_LONG), ctl.offers.map { it.t })
        assertTrue(ctl.sel.isEmpty())
    }
}
