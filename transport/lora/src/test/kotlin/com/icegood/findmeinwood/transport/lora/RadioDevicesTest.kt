package com.icegood.findmeinwood.transport.lora

import com.icegood.findmeinwood.core.crypto.FrameCodec
import com.icegood.findmeinwood.core.model.EncryptedFrame
import com.icegood.findmeinwood.core.model.MemberId
import com.icegood.findmeinwood.core.model.NetworkId
import com.icegood.findmeinwood.core.model.TransportId
import com.icegood.findmeinwood.core.model.TransportId.LORA
import com.icegood.findmeinwood.core.model.TransportId.WIFI_LONG
import com.icegood.findmeinwood.transport.api.RadioState
import com.icegood.findmeinwood.transport.api.SendResult
import com.icegood.findmeinwood.transport.api.SessionConfig
import com.icegood.findmeinwood.transport.api.TransportEvent
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** A board as the firmware behaves: describes itself when greeted, keeps what it gets. */
private class Board(
    private val id: String,
    private val firmware: Int = RadioDevice.RADIO_CHOICE,
    private val radios: List<String> = listOf("radio LoRa ok 434.5 MHz SF9", "radio Wi-Fi ok Long Range"),
) : LoraNodeLink {
    override val mtuPayload = 200
    override val address = "addr-$id"
    val events = MutableSharedFlow<LoraNodeLink.NodeLinkEvent>(replay = 16, extraBufferCapacity = 64)
    /** Kind byte + first payload byte of every frame, e.g. "L1". */
    val got = CopyOnWriteArrayList<String>()
    @Volatile var disconnects = 0
    private val framer = StreamFramer { text ->
        if (text == "hello") (listOf("node $id $firmware 1") + radios).forEach { say(it) }
    }

    fun say(text: String) = events.tryEmit(LoraNodeLink.NodeLinkEvent.Bytes(StreamFramer.control(text)))
    fun up() = events.tryEmit(LoraNodeLink.NodeLinkEvent.State(NodeLinkState.READY))
    override fun connect(): Flow<LoraNodeLink.NodeLinkEvent> = events
    override suspend fun disconnect() { disconnects++ }
    override suspend fun write(bytes: ByteArray): Boolean {
        if (bytes[1] == StreamFramer.CONTROL_BYTE) framer.offer(bytes) else got += "${bytes[1].toInt().toChar()}${bytes[4]}"
        return true
    }
}

class RadioDevicesTest {
    private val cfg = SessionConfig(NetworkId(ByteArray(8)), setOf(LORA, WIFI_LONG))
    private val boards = mapOf("a" to Board("AAAA"), "b" to Board("BBBB"), "old" to Board("0000", firmware = 5, radios = emptyList()))
    private val devices = RadioDevices(DeviceTimers(describeMs = 100)) { key -> boards.getValue(key ?: "a") }
    private val wifi = devices.transports().first { it.id == WIFI_LONG }
    private val lora = devices.transports().first { it.id == LORA }

    private suspend fun until(cond: () -> Boolean) = withTimeout(5_000) { while (!cond()) delay(5) }
    private suspend fun run(vararg keys: String) {
        devices.use(keys.toList())
        lora.start(cfg); wifi.start(cfg)
        keys.forEach { boards.getValue(it).up() }
        until { devices.view.value.size == keys.size && devices.view.value.all { it.ready } }
    }
    private fun names(t: TransportId) = devices.carriers(t).map { it.name }

    @Test
    fun `each device offers its radios and a frame goes to one radio of one device`() = runBlocking<Unit> {
        run("a", "b")
        until { names(WIFI_LONG) == listOf("FMIW-AAAA", "FMIW-BBBB") && names(LORA).size == 2 }
        assertIs<SendResult.Sent>(lora.send(byteArrayOf(1)))
        assertIs<SendResult.Sent>(wifi.send(byteArrayOf(2)))
        until { boards["a"]!!.got.size == 2 }
        assertEquals(setOf("L1", "W2"), boards["a"]!!.got.toSet())
        // One member's Wi-Fi is picked to go by b, another one has no pick.
        devices.wanted = { t -> if (t == WIFI_LONG) setOf("b", null) else setOf("b") }
        wifi.send(byteArrayOf(3)); lora.send(byteArrayOf(4))
        until { boards["a"]!!.got.size == 3 && boards["b"]!!.got.size == 2 }
        assertEquals("W3", boards["a"]!!.got.last())
        assertEquals(setOf("W3", "L4"), boards["b"]!!.got.toSet())
        devices.wanted = { setOf("removed long ago") }
        lora.send(byteArrayOf(5))
        until { "L5" in boards["a"]!!.got }
        assertFalse(lora.relaysFrom(WIFI_LONG) || wifi.relaysFrom(LORA))
        assertTrue(lora.relaysFrom(TransportId.BLUETOOTH))
    }

    @Test
    fun `an old device is one channel for all its radios`() = runBlocking<Unit> {
        run("old")
        assertEquals(listOf("FMIW-0000"), names(LORA))
        assertTrue(names(WIFI_LONG).isEmpty())
        lora.send(byteArrayOf(1))
        assertIs<SendResult.Failed>(wifi.send(byteArrayOf(2)))
        until { boards["old"]!!.got.isNotEmpty() }
        delay(50)
        assertEquals(listOf("M1"), boards["old"]!!.got.toList())
    }

    @Test
    fun `a broken radio is no channel, and a received frame counts for the radio it came over`() = runBlocking<Unit> {
        assertEquals(
            setOf(WIFI_LONG),
            RadioDevice.channelsOf(NodeInfo("1", 7, radios = listOf(NodeRadio("LoRa", false, ""), NodeRadio("Wi-Fi", true, ""), NodeRadio("Laser", true, "")))),
        )
        run("a")
        val events = wifi.start(cfg)
        val wire = FrameCodec.encode(EncryptedFrame(NetworkId(ByteArray(8)), MemberId(ByteArray(32) { 1 }), 9u, 3u, 0L, ByteArray(20)))
        boards["a"]!!.say("via Wi-Fi")
        boards["a"]!!.events.tryEmit(LoraNodeLink.NodeLinkEvent.Bytes(StreamFramer.packet(wire)))
        val got = withTimeout(5_000) { events.first { it is TransportEvent.FrameReceived } } as TransportEvent.FrameReceived
        assertEquals(WIFI_LONG, got.source)
        withTimeout(5_000) { events.first { it == TransportEvent.StateChanged(RadioState.READY) } }
    }

    @Test
    fun `devices come and go while running, a kept one is not touched`() = runBlocking<Unit> {
        val seen = mutableListOf<NodeControl>()
        run("a")
        devices.eachDevice { seen += it }
        devices.use(listOf("a", "b"))
        boards["b"]!!.up()
        until { devices.view.value.size == 2 && devices.view.value.all { it.ready } }
        assertEquals(2, seen.size)
        devices.use(listOf("b"))
        assertEquals(0, boards["b"]!!.disconnects)
        assertEquals(1, boards["a"]!!.disconnects)
        assertEquals(listOf("FMIW-BBBB"), devices.view.value.map { it.name })
        devices.use(emptyList())
        assertFalse(devices.view.value.single().pinned)
        assertEquals("addr-AAAA", devices.view.value.single().key)
        assertEquals(devices.view.value.toSet().size, 1)
        lora.stop()
        assertEquals(1, boards["a"]!!.disconnects, "the other channel still needs it")
        wifi.stop(); wifi.stop()
        assertEquals(2, boards["a"]!!.disconnects)
        assertIs<SendResult.Failed>(wifi.send(byteArrayOf(1)))
    }
}
