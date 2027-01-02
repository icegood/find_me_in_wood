package com.icegood.findmeinwood.app

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Debug builds only: the newest log lines since the app started, for the log screen
 * ([LogDialog]). [LinkLog] and [FmiwApp] fill it with the same lines that they write out.
 */
internal object LogBook {
    enum class Kind { NODE, LINKS, APP }

    /** [id] grows over all kinds and never repeats. */
    data class Line(val id: Long, val atMs: Long, val text: String)

    const val MAX_LINES = 500
    private val lines = Kind.entries.associateWith { ArrayDeque<Line>() }
    private var nextId = 0L

    @Synchronized
    fun add(kind: Kind, atMs: Long, text: String) {
        val q = lines.getValue(kind)
        q.addLast(Line(nextId++, atMs, text))
        if (q.size > MAX_LINES) q.removeFirst()
    }

    /** Newest first; only the lines that contain [filter]. */
    @Synchronized
    fun newest(kind: Kind, filter: String = ""): List<Line> =
        lines.getValue(kind).filter { it.text.contains(filter.trim(), ignoreCase = true) }.asReversed()

    /** A link log event as people read it: "what key=value …", without its time and empty values. */
    fun readable(event: JsonObject): String {
        val name = if (event.isNode()) "what" else "ev"
        val rest = event.filterKeys { it !in HIDDEN && it != name }.filterValues { it !is JsonNull }
        return (listOf(plain(event[name])) + rest.map { (k, v) -> "$k=${plain(v)}" }).joinToString(" ")
    }

    fun kindOf(event: JsonObject): Kind = if (event.isNode()) Kind.NODE else Kind.LINKS

    private fun JsonObject.isNode() = plain(this["ev"]) == "node"

    private fun plain(v: JsonElement?): String = if (v is JsonPrimitive) v.content else v?.toString().orEmpty()

    private val HIDDEN = setOf("t", "ms", "ev", "at", "seq")
}
