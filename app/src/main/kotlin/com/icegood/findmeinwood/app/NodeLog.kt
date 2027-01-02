package com.icegood.findmeinwood.app

import com.icegood.findmeinwood.core.model.MemberLog
import com.icegood.findmeinwood.core.model.MemberLogLine
import com.icegood.findmeinwood.transport.lora.NodeLogLine
import kotlinx.serialization.json.JsonPrimitive

/** A node's log line "what key=value …" taken apart, for the link log. */
internal data class NodeEvent(val what: String, val values: Map<String, String>) {
    companion object {
        /** A number as a number, so the log can be charted. */
        fun json(value: String): JsonPrimitive = value.toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(value)

        fun parse(text: String): NodeEvent {
            val words = text.split(' ').filter { it.isNotEmpty() }
            return NodeEvent(
                words.firstOrNull().orEmpty(),
                words.drop(1).filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') },
            )
        }
    }
}

/**
 * Lines of this phone's node waiting to go to the master. Made for LoRa: every event is kept,
 * of the periodic "stat" lines only the newest, one small batch per [intervalMs].
 */
internal class NodeLogOutbox(
    private val intervalMs: Long = 5 * 60_000L,
    /** Text per batch; with its envelope it stays within three LoRa packets. */
    private val maxChars: Int = 450,
    private val maxLines: Int = 100,
) {
    private val queue = ArrayDeque<NodeLogLine>()
    private var lastAt: Long? = null

    @Synchronized
    fun add(lines: List<NodeLogLine>) {
        for (l in lines) {
            if (l.isStat()) queue.removeAll { it.isStat() }
            queue.addLast(l)
        }
        while (queue.size > maxLines) queue.removeFirst()
    }

    /** The next batch, or null when it is too early or nothing waits. */
    @Synchronized
    fun take(nowMs: Long): MemberLog? {
        val first = queue.firstOrNull() ?: return null
        if (lastAt?.let { nowMs - it < intervalMs } == true) return null
        lastAt = nowMs
        val batch = mutableListOf<MemberLogLine>()
        var chars = 0
        while (true) {
            val l = queue.firstOrNull() ?: break
            if (l.node != first.node || l.boot != first.boot) break
            if (batch.isNotEmpty() && chars + l.text.length > maxChars) break
            queue.removeFirst()
            chars += l.text.length
            batch += MemberLogLine(l.seq, l.atMs, l.text)
        }
        return MemberLog(first.node, first.boot, batch)
    }

    private fun NodeLogLine.isStat() = text.startsWith("stat ")
}

/** On the master: drops lines that came before (a member's app restarted and read its node again). */
internal class NodeLogInbox {
    private val seen = HashMap<String, Long>()

    @Synchronized
    fun fresh(member: String, log: MemberLog): List<MemberLogLine> {
        val key = "$member ${log.device} ${log.boot}"
        val last = seen[key] ?: -1L
        return log.lines.filter { it.seq > last }.also { new -> new.maxOfOrNull { it.seq }?.let { seen[key] = it } }
    }
}
