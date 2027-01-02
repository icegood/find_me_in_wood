package com.icegood.findmeinwood.feature.map

import android.location.Location
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class MapMathTest {
    private val ctx: android.content.Context = org.robolectric.RuntimeEnvironment.getApplication()
    private fun loc(lat: Double, lon: Double) = Location("test").apply { latitude = lat; longitude = lon }

    @Test
    fun `distance and bearing to a point north of me`() {
        val me = loc(50.0, 30.0)
        val (meters, bearing) = distanceBearing(me, (50.01 * 1e7).toInt(), (30.0 * 1e7).toInt())
        assertTrue(meters > 1000 && meters < 1200, "expected ~1112 m, got $meters")
        assertTrue(bearing < 5 || bearing > 355, "expected ~0 deg, got $bearing")
    }

    @Test
    fun `bearing to the east is about 90 degrees`() {
        val me = loc(0.0, 0.0)
        val (_, bearing) = distanceBearing(me, 0, (0.01 * 1e7).toInt())
        assertTrue(bearing in 85.0..95.0, "expected ~90 deg, got $bearing")
    }

    @Test
    fun `heading smoothing takes the short way round`() {
        val wrap = blendHeading(350f, 10f)
        assertTrue(wrap > 350f || wrap < 10f, "expected near north, got $wrap")
        val same = blendHeading(90f, 90f)
        assertTrue(same in 89.9f..90.1f, "expected 90, got $same")
        assertTrue(blendHeading(null, 370f) in 9.9f..10.1f)
    }

    @Test
    fun `arrow ends on a visible target`() {
        val e = arrowEnd(100f, 100f, 300f, 200f, 1000f, 800f, 10f)!!
        assertTrue(!e.offScreen && e.x == 300f && e.y == 200f, "$e")
    }

    @Test
    fun `arrow to an off-screen target stops on the edge in the right direction`() {
        // Target far to the right: the tip lands on the right edge at the same height.
        val right = arrowEnd(500f, 400f, 5000f, 400f, 1000f, 800f, 10f)!!
        assertTrue(right.offScreen && right.x == 990f && right.y == 400f, "$right")
        // Target up and to the left: tip on the top edge, left of me.
        val up = arrowEnd(500f, 400f, 300f, -2000f, 1000f, 800f, 10f)!!
        assertTrue(up.offScreen && up.y == 10f && up.x < 500f && up.x >= 10f, "$up")
    }

    @Test
    fun `no arrow when the target is exactly here`() {
        assertTrue(arrowEnd(50f, 50f, 50f, 50f, 100f, 100f, 5f) == null)
    }

    @Test
    fun `distance label switches to km`() {
        assertTrue(formatDistance(ctx, 850.4) == "850 m")
        // decimal separator follows the device locale
        assertTrue(formatDistance(ctx, 1530.0).matches(Regex("1[.,]5 km")), formatDistance(ctx, 1530.0))
    }

    @Test
    fun `distance uncertainty is shown only when the fixes are rough`() {
        kotlin.test.assertEquals("", uncertainty(ctx, 10, 15))
        kotlin.test.assertEquals(" (±518 m)", uncertainty(ctx, 500, 18))
        kotlin.test.assertEquals("", uncertainty(ctx, -1, 0))
    }

    @Test
    fun `a direct radio link overrides positions that contradict it`() {
        val bt = com.icegood.findmeinwood.core.model.TransportId.BLUETOOTH
        // Side by side, one phone on a ±500 m network fix that is 1.9 km off.
        kotlin.test.assertEquals("nearby (≤100 m: Bluetooth range)", distanceText(ctx, 1877.0, 500, 18, bt, heardRecently = true))
        // Plausible positions keep their distance.
        kotlin.test.assertEquals("40 m", distanceText(ctx, 40.0, 5, 5, bt, heardRecently = true))
        // Only relayed, or not heard lately: no radio evidence, positions are all there is.
        kotlin.test.assertEquals("1.9 km (±518 m)".replace('.', java.text.DecimalFormatSymbols.getInstance().decimalSeparator), distanceText(ctx, 1877.0, 500, 18, null, heardRecently = true))
        kotlin.test.assertEquals(null, radioBoundM(1877.0, bt, heardRecently = false))
        kotlin.test.assertEquals(200, radioBoundM(1877.0, com.icegood.findmeinwood.core.model.TransportId.WIFI_DIRECT, heardRecently = true))
        kotlin.test.assertEquals(null, radioRangeM(com.icegood.findmeinwood.core.model.TransportId.SMS))
    }

    @Test
    fun `unavailable links - off here, not offered by them, and notes last`() {
        val st = listOf(
            com.icegood.findmeinwood.core.model.LinkStatus("Bluetooth", com.icegood.findmeinwood.core.model.TransportId.BLUETOOTH),
            com.icegood.findmeinwood.core.model.LinkStatus("Wi-Fi Direct", com.icegood.findmeinwood.core.model.TransportId.WIFI_DIRECT),
            com.icegood.findmeinwood.core.model.LinkStatus("SMS", com.icegood.findmeinwood.core.model.TransportId.SMS, "set this phone's number", com.icegood.findmeinwood.core.model.LinkFix.SET_PHONE_NUMBER),
            com.icegood.findmeinwood.core.model.LinkStatus("Satellite", null, "not supported before Android 15"),
            // No device with LoRa: not ours to list.
            com.icegood.findmeinwood.core.model.LinkStatus("LoRa", com.icegood.findmeinwood.core.model.TransportId.LORA, "no radio device connected"),
        )
        val peer = com.icegood.findmeinwood.core.session.PeerState(
            com.icegood.findmeinwood.core.model.MemberId(ByteArray(32)), nickname = "Ira", lastSeenMs = 0, lastSeq = 0u,
        )
        kotlin.test.assertEquals(
            listOf("SMS" to "set this phone's number", "Satellite" to "not supported before Android 15"),
            unavailableLinks(ctx, peer, st), "offers not known yet: only what is off here",
        )
        val agreed = peer.copy(link = com.icegood.findmeinwood.core.model.TransportId.BLUETOOTH, linkOptions = listOf(com.icegood.findmeinwood.core.model.TransportId.BLUETOOTH))
        kotlin.test.assertEquals(
            listOf("Wi-Fi Direct" to "not offered by Ira", "SMS" to "set this phone's number", "Satellite" to "not supported before Android 15"),
            unavailableLinks(ctx, agreed, st),
        )
        kotlin.test.assertEquals("Set number", fixLabel(ctx, com.icegood.findmeinwood.core.model.LinkFix.SET_PHONE_NUMBER))
    }

    @Test
    fun `the link verdict says what the pair still lacks`() {
        val bt = com.icegood.findmeinwood.core.model.TransportId.BLUETOOTH
        val wd = com.icegood.findmeinwood.core.model.TransportId.WIFI_DIRECT
        val base = com.icegood.findmeinwood.core.session.PeerState(
            com.icegood.findmeinwood.core.model.MemberId(ByteArray(32)), lastSeenMs = 1_000_000, lastSeq = 0u,
        )
        val now = 1_000_000L
        kotlin.test.assertNull(linkVerdict(base, now), "offers not exchanged yet")
        val common = base.copy(linkCommon = listOf(bt, wd))
        kotlin.test.assertEquals(LinkVerdict(LinkVerdict.Kind.DECIDE, listOf(wd, bt)), linkVerdict(common.copy(linkAllowedByPeer = listOf(wd)), now))
        kotlin.test.assertTrue(needsLinkDecision(listOf(common)))
        kotlin.test.assertEquals(LinkVerdict(LinkVerdict.Kind.WAIT_PEER, listOf(wd)), linkVerdict(common.copy(linkAllowedByMe = listOf(wd), linkDeniedByMe = listOf(bt)), now))
        kotlin.test.assertEquals(LinkVerdict.Kind.ALL_OFF, linkVerdict(common.copy(linkDeniedByMe = listOf(bt, wd), linkAllowedByPeer = listOf(wd)), now)?.kind)
        val agreed = common.copy(link = wd, linkAllowedByMe = listOf(wd), linkAllowedByPeer = listOf(wd), linkDeniedByMe = listOf(bt), transport = wd, linkHeard = listOf(wd))
        kotlin.test.assertEquals(LinkVerdict(LinkVerdict.Kind.CONNECTED, listOf(wd)), linkVerdict(agreed, now))
        kotlin.test.assertEquals(
            LinkVerdict(LinkVerdict.Kind.CONNECTED, listOf(wd)), linkVerdict(agreed.copy(transport = bt, linkHeard = listOf(bt, wd)), now),
            "Bluetooth's copies come first, Wi-Fi Direct's arrive too: connected over Wi-Fi Direct",
        )
        kotlin.test.assertEquals(
            LinkVerdict(LinkVerdict.Kind.OTHER_RADIO, listOf(bt)), linkVerdict(agreed.copy(transport = bt, linkHeard = listOf(bt)), now),
            "agreed on Wi-Fi Direct, frames over Bluetooth only: not connected over Wi-Fi Direct",
        )
        kotlin.test.assertEquals(LinkVerdict.Kind.RELAYED, linkVerdict(agreed.copy(transport = null, linkHeard = emptyList()), now)?.kind)
        kotlin.test.assertEquals(LinkVerdict.Kind.SILENT, linkVerdict(agreed, now + 4 * 60_000)?.kind)
        kotlin.test.assertFalse(needsLinkDecision(listOf(agreed)))
    }

    @Test
    fun `a link is off, not allowed, allowed or connected, and only one is connected`() {
        val t = com.icegood.findmeinwood.core.model.TransportId.entries.toList()
        val bt = com.icegood.findmeinwood.core.model.TransportId.BLUETOOTH
        val wd = com.icegood.findmeinwood.core.model.TransportId.WIFI_DIRECT
        val long = com.icegood.findmeinwood.core.model.TransportId.WIFI_LONG
        val lora = com.icegood.findmeinwood.core.model.TransportId.LORA
        val peer = com.icegood.findmeinwood.core.session.PeerState(
            com.icegood.findmeinwood.core.model.MemberId(ByteArray(32)), lastSeenMs = 0, lastSeq = 0u,
            link = wd, linkCommon = listOf(bt, wd, long, lora), linkOptions = listOf(bt, wd),
            linkAllowedByMe = listOf(bt, wd), linkAllowedByPeer = listOf(bt, wd, long), linkDeniedByMe = listOf(lora),
        )
        val states = t.associateWith { linkStateOf(peer, it) }
        kotlin.test.assertEquals(listOf(wd), states.filterValues { it == LinkState.CONNECTED }.keys.toList())
        kotlin.test.assertEquals(LinkState.ALLOWED, states[bt], "agreed by both, but not the one in use")
        kotlin.test.assertEquals(listOf(LinkState.NOT_ALLOWED, LinkState.NOT_ALLOWED), listOf(states[long], states[lora]))
        kotlin.test.assertEquals(LinkState.OFF, states[com.icegood.findmeinwood.core.model.TransportId.SMS])
    }

    @Test
    fun `the Wi-Fi Direct host is named on members it is agreed with`() {
        val wd = com.icegood.findmeinwood.core.model.TransportId.WIFI_DIRECT
        val idP = com.icegood.findmeinwood.core.model.MemberId(ByteArray(32) { 2 })
        val idQ = com.icegood.findmeinwood.core.model.MemberId(ByteArray(32) { 3 })
        val p = com.icegood.findmeinwood.core.session.PeerState(idP, nickname = "Pixel", lastSeenMs = 0, lastSeq = 0u, linkOptions = listOf(wd))
        val q = p.copy(memberId = idQ, nickname = "Huawei")
        val peers = mapOf(idP to p, idQ to q)
        kotlin.test.assertNull(wifiDirectHostLine(p, peers), "agreed with nobody")
        val me = com.icegood.findmeinwood.core.session.WifiDirectHost(null)
        kotlin.test.assertEquals(WifiDirectHostLine(byMe = true), wifiDirectHostLine(p.copy(wifiDirectHost = me), peers))
        val byQ = com.icegood.findmeinwood.core.session.WifiDirectHost(idQ)
        kotlin.test.assertEquals(WifiDirectHostLine(byMe = false, host = "Huawei"), wifiDirectHostLine(p.copy(wifiDirectHost = byQ), peers))
        kotlin.test.assertNull(wifiDirectHostLine(p.copy(wifiDirectHost = byQ, linkOptions = emptyList()), peers), "not agreed with this one")
        val named = com.icegood.findmeinwood.core.session.WifiDirectHost(idQ, group = "DIRECT-fm-0a0b0c0d")
        kotlin.test.assertEquals("DIRECT-fm-0a0b0c0d", wifiDirectHostLine(p.copy(wifiDirectHost = named), peers)?.group, "the pair's group name is shown")
        val banded = named.copy(band = com.icegood.findmeinwood.core.model.WifiBand.GHZ_5)
        kotlin.test.assertEquals(com.icegood.findmeinwood.core.model.WifiBand.GHZ_5, wifiDirectHostLine(p.copy(wifiDirectHost = banded), peers)?.band)
        kotlin.test.assertEquals(com.icegood.findmeinwood.core.model.WifiBand.GHZ_5, wifiDirectHostLine(p.copy(wifiDirectHost = banded.copy(member = null)), peers)?.band)
    }
}
