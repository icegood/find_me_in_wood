package com.icegood.findmeinwood.app

import com.icegood.findmeinwood.core.model.MemberLog
import com.icegood.findmeinwood.core.model.MemberLogLine
import com.icegood.findmeinwood.transport.lora.NodeInfo
import com.icegood.findmeinwood.transport.lora.NodeLogLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NodeLogTest {
    private fun line(seq: Long, text: String, boot: Long = 1) = NodeLogLine("62DE", boot, seq, seq * 10, text)

    @Test
    fun `a line is taken apart`() {
        assertEquals(NodeEvent("found", mapOf("peer" to "9BF7", "dbm" to "-45")), NodeEvent.parse("found peer=9BF7  dbm=-45 junk"))
        assertEquals(NodeEvent("", emptyMap()), NodeEvent.parse(""))
        assertEquals("-45", NodeEvent.json("-45").toString())
        assertEquals("\"9BF7\"", NodeEvent.json("9BF7").toString())
    }

    @Test
    fun `events are kept, of the stat lines the newest, once per interval`() {
        val box = NodeLogOutbox(intervalMs = 1_000)
        assertNull(box.take(0))
        box.add(listOf(line(1, "boot a=1"), line(2, "stat n=1"), line(3, "found peer=9BF7"), line(4, "stat n=2")))
        val batch = box.take(5)!!
        assertEquals("62DE", batch.device)
        assertEquals(listOf(1L, 3L, 4L), batch.lines.map { it.seq })
        assertEquals(40L, batch.lines.last().at)
        box.add(listOf(line(5, "lost peer=9BF7")))
        assertNull(box.take(900))
        assertEquals(listOf(5L), box.take(1_005)!!.lines.map { it.seq })
    }

    @Test
    fun `batches stay small, one node start each, and the queue is bounded`() {
        val box = NodeLogOutbox(intervalMs = 0, maxChars = 30, maxLines = 4)
        box.add((1L..6L).map { line(it, "event number=$it") }) // 14 chars: two fit
        assertEquals(listOf(3L, 4L), box.take(1)!!.lines.map { it.seq })
        box.add(listOf(line(0, "boot", boot = 2)))
        assertEquals(listOf(5L, 6L), box.take(2)!!.lines.map { it.seq })
        assertEquals(2L, box.take(3)!!.boot)
        assertNull(box.take(4))
        box.add(listOf(line(1, "x".repeat(100))))
        assertEquals(1, box.take(5)!!.lines.size, "a long line still goes, alone")
    }

    @Test
    fun `the master keeps a repeated line once`() {
        val inbox = NodeLogInbox()
        fun log(boot: Long, vararg seq: Long) = MemberLog("62DE", boot, seq.map { MemberLogLine(it, 0, "x") })
        assertEquals(2, inbox.fresh("aa", log(1, 1, 2)).size)
        assertEquals(listOf(3L), inbox.fresh("aa", log(1, 1, 2, 3)).map { it.seq })
        assertTrue(inbox.fresh("aa", log(1, 2)).isEmpty())
        assertEquals(1, inbox.fresh("aa", log(2, 0)).size, "the node restarted")
        assertEquals(1, inbox.fresh("bb", log(1, 1)).size, "another member")
    }

    @Test
    fun `the linked node shows until the session ends`() {
        val control = com.icegood.findmeinwood.transport.lora.NodeControl({ 0 }) {}
        SessionBus.publishDevices(listOf(com.icegood.findmeinwood.transport.lora.DeviceView("a", true, true, NodeInfo("62DE", 2), control)))
        assertEquals("FMIW-62DE", SessionBus.devices.value.single().name)
        SessionBus.clear()
        assertTrue(SessionBus.devices.value.isEmpty())
    }
}
