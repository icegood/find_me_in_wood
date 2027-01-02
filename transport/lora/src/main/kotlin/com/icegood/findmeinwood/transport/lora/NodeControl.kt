package com.icegood.findmeinwood.transport.lora

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A whole-number setting the node offers, as the node itself describes it. */
data class NodeSetting(val key: String, val value: Int, val min: Int, val max: Int, val unit: String)

data class NodeInfo(val id: String, val firmware: Int, val settings: List<NodeSetting> = emptyList())

/** One line of the node's own log; [atMs] is this phone's time, [boot] + [seq] identify the line. */
data class NodeLogLine(val node: String, val boot: Long, val seq: Long, val atMs: Long, val text: String)

/**
 * Control channel to the member's own node, beside the frames it carries: settings and the
 * node's log. The node says which settings it has, so nothing here knows its radios
 * (constitution P3). Texts are listed at `Control` in radio_extensions/lora_bridge/src/protocol.h.
 *
 * ```
 *  link up ──▶ Asking ──"node …"──▶ Known ──▶ every tick: "log" (or "hello" without a log reader)
 *                │ (1)                │
 *                ▼                    └── link down ──▶ nothing known
 *              Silent
 *  (1) MAX_HELLOS unanswered: a node without a control channel, left alone until the next link
 * ```
 */
class NodeControl(
    private val clock: () -> Long,
    private val send: (String) -> Unit,
) {
    /** Gets new lines of the node's log, oldest first; null = the log is not read. */
    @Volatile var onLog: ((List<NodeLogLine>) -> Unit)? = null

    private val _info = MutableStateFlow<NodeInfo?>(null)
    val info: StateFlow<NodeInfo?> = _info

    private var hellos = 0
    private var boot = 0L
    private var nextSeq = 0L
    private val pending = mutableListOf<Triple<Long, Long, String>>() // seq, node uptime, text

    @Synchronized
    fun linkUp() {
        linkDown()
        hello()
    }

    @Synchronized
    fun linkDown() {
        _info.value = null
        hellos = 0
        pending.clear()
    }

    /** Called every [POLL_MS] while the link is up. */
    @Synchronized
    fun tick() {
        when {
            _info.value == null -> if (hellos < MAX_HELLOS) hello()
            onLog != null -> askLog()
            else -> send("hello") // a node on USB goes back to its text log when the phone is silent
        }
    }

    fun set(key: String, value: Int) = send("set $key $value")

    @Synchronized
    fun onText(text: String) {
        val w = text.split(' ')
        when (w[0]) {
            "node" -> {
                val firmware = w.getOrNull(2)?.toIntOrNull() ?: return
                val first = _info.value == null
                _info.value = NodeInfo(w[1], firmware, _info.value?.settings.orEmpty())
                if (first && onLog != null) askLog()
            }
            "setting" -> setting(w)
            "line" -> {
                val parts = text.split(' ', limit = 4)
                val seq = parts.getOrNull(1)?.toLongOrNull() ?: return
                val up = parts.getOrNull(2)?.toLongOrNull() ?: return
                if (pending.size < MAX_PENDING) pending += Triple(seq, up, parts.getOrElse(3) { "" })
            }
            "end" -> end(w.drop(1).mapNotNull { it.toLongOrNull() })
        }
    }

    private fun setting(w: List<String>) {
        val node = _info.value ?: return
        val (value, min, max) = w.drop(2).take(3).mapNotNull { it.toIntOrNull() }.takeIf { it.size == 3 } ?: return
        if (min >= max || value !in min..max) return
        val s = NodeSetting(w[1], value, min, max, w.getOrElse(5) { "" })
        val known = node.settings
        _info.value = node.copy(
            settings = if (known.any { it.key == s.key }) known.map { if (it.key == s.key) s else it } else known + s,
        )
    }

    private fun end(n: List<Long>) {
        val node = _info.value
        // The same lines can come twice (asked again before the first answer was in).
        val known = if (n.size == 4 && n[3] == boot) nextSeq else 0
        val lines = pending.filter { it.first >= known }.distinctBy { it.first }
        pending.clear()
        if (node == null || n.size != 4) return
        val (next, newest, up, nodeBoot) = n
        val now = clock()
        val moved = nodeBoot != boot || next != nextSeq
        boot = nodeBoot
        nextSeq = next
        if (lines.isNotEmpty()) {
            onLog?.invoke(lines.map { (seq, at, text) -> NodeLogLine(node.id, nodeBoot, seq, now - (up - at), text) })
        }
        if (next < newest && moved) askLog() // the rest of a long log
        // Changed from elsewhere (USB, another phone): show what the node has now.
        if (lines.any { it.third.startsWith("set ") }) send("hello")
    }

    private fun hello() {
        hellos++
        send("hello")
    }

    private fun askLog() = send("log $boot $nextSeq")

    companion object {
        /** The node keeps about an hour of log, and a node on USB waits 90 s for its phone. */
        const val POLL_MS = 30_000L
        /** A board on USB restarts when the port opens and misses the first one. */
        const val MAX_HELLOS = 3
        private const val MAX_PENDING = 64
    }
}
