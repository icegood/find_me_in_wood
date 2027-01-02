package com.icegood.findmeinwood.transport.lora

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NodeControlTest {
    private val sent = mutableListOf<String>()
    private val control = NodeControl({ 1_000_000L }, { sent += it })

    private fun known() {
        control.linkUp()
        control.onText("node 62DE 2 77")
        control.onText("setting lora_power 2 2 10 dBm")
        control.onText("setting wifi_power 18 2 18 dBm")
    }

    @Test
    fun `the node describes its settings and a change shows once confirmed`() {
        known()
        assertEquals("hello", sent.first())
        assertEquals(
            NodeInfo("62DE", 2, listOf(NodeSetting("lora_power", 2, 2, 10, "dBm"), NodeSetting("wifi_power", 18, 2, 18, "dBm"))),
            control.info.value,
        )
        control.set("lora_power", 10)
        assertEquals("set lora_power 10", sent.last())
        assertEquals(2, control.info.value!!.settings[0].value, "not before the node says so")
        control.onText("setting lora_power 10 2 10 dBm")
        assertEquals(listOf(10, 18), control.info.value!!.settings.map { it.value })
        control.linkDown()
        assertNull(control.info.value)
    }

    @Test
    fun `a node without a control channel is asked three times`() {
        control.linkUp()
        repeat(10) { control.tick() }
        assertEquals(List(NodeControl.MAX_HELLOS) { "hello" }, sent)
    }

    @Test
    fun `without a log reader a known node is only greeted`() {
        known()
        sent.clear()
        control.tick()
        assertEquals(listOf("hello"), sent)
    }

    @Test
    fun `the log is read in pieces, in phone time, and again after a restart of the node`() {
        val got = mutableListOf<NodeLogLine>()
        control.onLog = { got += it }
        known()
        assertEquals("log 0 0", sent.last())
        control.onText("line 6 60 stat a=1 b=2")
        control.onText("line 7 400 found peer=9BF7")
        control.onText("end 8 9 1000 77")
        assertEquals(
            listOf(
                NodeLogLine("62DE", 77, 6, 999_060, "stat a=1 b=2"),
                NodeLogLine("62DE", 77, 7, 999_400, "found peer=9BF7"),
            ),
            got,
        )
        assertEquals("log 77 8", sent.last(), "the rest at once")
        control.onText("line 8 900 x")
        control.onText("end 9 9 1000 77")
        sent.clear()
        control.tick()
        assertEquals(listOf("log 77 9"), sent)
        control.onText("end 9 9 1500 77")
        assertEquals(3, got.size, "nothing new, nothing reported")
        control.onText("line 0 5 boot reason=1")
        control.onText("end 1 1 10 78")
        assertEquals(78, got.last().boot)
    }

    @Test
    fun `a log answered twice is reported once`() {
        val got = mutableListOf<NodeLogLine>()
        control.onLog = { got += it }
        known()
        repeat(2) {
            control.onText("line 0 5 boot reason=1")
            control.onText("line 1 9 found peer=9BF7")
            control.onText("end 2 2 100 77")
        }
        assertEquals(listOf(0L, 1L), got.map { it.seq })
    }

    @Test
    fun `a setting changed from elsewhere is asked for again`() {
        control.onLog = {}
        known()
        sent.clear()
        control.onText("line 0 5 set lora_power=10")
        control.onText("end 1 1 100 77")
        assertEquals(listOf("hello"), sent)
    }

    @Test
    fun `signal and traffic of the window`() {
        control.askStats()
        assertTrue(sent.isEmpty(), "no node yet")
        control.onText("signal LoRa -52 -50 -55 -63") // before its stats
        assertNull(control.stats.value)
        known()
        control.askStats()
        assertEquals("stats", sent.last())
        control.onText("stats 10 14 12")
        control.onText("signal LoRa -52 -50 -55 -63")
        control.onText("signal Wi-Fi 0 0 0 0")
        val lora = NodeSignal("LoRa", -52, -50, -55, -63)
        assertEquals(NodeStats(10, 14, 12, listOf(lora, NodeSignal("Wi-Fi", null, null, null, null))), control.stats.value)
        control.onText("stats 5 1 2")
        control.onText("signal LoRa 0 0 -60 -70")
        control.onText("signal LoRa 1")
        control.onText("stats 5 x")
        assertEquals(NodeSignal("LoRa", null, null, -60, -70), control.stats.value!!.signals.last())
        assertEquals(5, control.stats.value!!.minutes)
        control.linkDown()
        assertNull(control.stats.value)
    }

    @Test
    fun `the device tells which radios it has`() {
        control.onText("radio LoRa ok 434.5 MHz SF9") // before its name
        assertNull(control.info.value)
        known()
        control.onText("radio LoRa ok 434.5 MHz SF9")
        control.onText("radio Wi-Fi ok Long Range, channel 1")
        control.onText("radio LoRa error 434.5 MHz SF9")
        control.onText("radio LoRa")
        val radios = listOf(NodeRadio("LoRa", false, "434.5 MHz SF9"), NodeRadio("Wi-Fi", true, "Long Range, channel 1"))
        assertEquals(radios, control.info.value!!.radios)
        control.onText("node 62DE 6 1") // asked again
        assertEquals(radios, control.info.value!!.radios)
        assertEquals("FMIW-62DE", control.info.value!!.name)
    }

    @Test
    fun `radios in the advertising packet`() {
        fun of(vararg b: Int) = NodeRadio.advertised(ByteArray(b.size) { b[it].toByte() })
        assertEquals(listOf("LoRa", "Wi-Fi Long Range"), of(0x46, 0x57, 3))
        assertEquals(listOf("LoRa"), of(0x46, 0x57, 1))
        assertEquals(listOf("Wi-Fi Long Range"), of(0x46, 0x57, 2, 9))
        assertTrue(of(0x46, 0x57).isEmpty())
        assertTrue(of(0x46, 0x58, 3).isEmpty())
        assertTrue(NodeRadio.advertised(null).isEmpty())
    }

    @Test
    fun `broken texts change nothing`() {
        control.onText("setting lora_power 2 2 10 dBm") // before the node named itself
        control.onText("end 1 1 1 1")
        control.onText("node")
        control.onText("node 62DE x")
        assertNull(control.info.value)
        known()
        val before = control.info.value
        for (t in listOf("", "setting", "setting a 1 2", "setting a 9 2 5 dBm", "setting a 1 1 1", "line", "line 1 x", "end 1", "error no such setting")) {
            control.onText(t)
        }
        assertEquals(before, control.info.value)
    }

    @Test
    fun `control texts and frames share one stream`() {
        val texts = mutableListOf<String>()
        val framer = StreamFramer { texts += it }
        val frame = byteArrayOf(1, 2, 3)
        val stream = StreamFramer.control("hello") + byteArrayOf(0) + StreamFramer.packet(frame) + StreamFramer.control("log 1 2")
        val out = stream.toList().flatMap { framer.offer(byteArrayOf(it)) }
        assertEquals(listOf("hello", "log 1 2"), texts)
        assertContentEquals(frame, out.single())
        // "FC  " in plain text is not a control frame: the next real one still gets through.
        framer.offer("FC  text".encodeToByteArray())
        framer.offer(StreamFramer.control("hi"))
        assertTrue(texts.last() == "hi")
    }
}
