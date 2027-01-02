package com.icegood.findmeinwood.app

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Debug builds only: the newest log lines since the app started, for the log screen
 * ([LogDialog]). [LinkLog] and [FmiwApp] fill it with the same lines that they write out.
 */
internal object LogBook {
    /** [max]: lines kept; the app log is the chatty one. */
    enum class Kind(val max: Int) { NODE(500), LINKS(500), APP(3000) }

    /** [id] grows over all kinds and never repeats. */
    data class Line(val id: Long, val atMs: Long, val text: String, val event: JsonObject? = null)

    /**
     * Lines about one member: [id] as the logs write it (8 hex digits), [others]: the ids of everyone else.
     * [general]: also the lines that name nobody, e.g. a radio switched off.
     */
    data class About(val id: String, val others: Set<String>, val general: Boolean = false)

    /** LoRa node id -> its member, learned from the node logs that members send to the master. */
    private val nodeOwner = HashMap<String, String>()
    private val lines = Kind.entries.associateWith { ArrayDeque<Line>() }
    private var nextId = 0L

    @Synchronized
    fun add(kind: Kind, atMs: Long, text: String, event: JsonObject? = null) {
        val q = lines.getValue(kind)
        q.addLast(Line(nextId++, atMs, text, event))
        if (q.size > kind.max) q.removeFirst()
    }

    @Synchronized
    fun add(atMs: Long, event: JsonObject) {
        val kind = if (event.isNode()) Kind.NODE else Kind.LINKS
        val member = plain(event["member"]).takeIf { event["member"] !is JsonNull }.orEmpty()
        if (kind == Kind.NODE && member.isNotEmpty()) nodeOwner[plain(event["node"])] = member
        add(kind, atMs, readable(event), event)
    }

    /** Newest first; only the lines that contain [filter] and are about [about]. */
    @Synchronized
    fun newest(kind: Kind, filter: String = "", about: About? = null): List<Line> =
        lines.getValue(kind)
            .filter { about == null || concerns(kind, it, about) }
            .map { l -> about?.let { ofMember(l, it.id) } ?: l }
            .filter { it.text.contains(filter.trim(), ignoreCase = true) }
            .asReversed()

    private fun concerns(kind: Kind, line: Line, about: About): Boolean {
        if (about.id in line.text) return true
        if (about.others.any { it in line.text }) return false
        if (kind != Kind.NODE) return about.general
        // This phone's own node is one end of the pair, unless the line is about somebody else's node.
        val owner = nodeOwner[plain(line.event?.get("peer"))]
        return owner == null || owner == about.id
    }

    /** A snapshot lists every member: only what it says about [id]; null for any other line. */
    private fun ofMember(line: Line, id: String): Line? {
        val member = (line.event?.get("peers") as? JsonArray)
            ?.firstOrNull { it is JsonObject && plain(it["id"]) == id } as? JsonObject ?: return null
        return line.copy(text = readable(JsonObject(mapOf("ev" to JsonPrimitive("snapshot")) + member)))
    }

    /** A link log event as people read it: "what key=value …", without its time and empty values. */
    fun readable(event: JsonObject): String {
        val name = if (event.isNode()) "what" else "ev"
        val rest = event.filterKeys { it !in HIDDEN && it != name }.filterValues { it !is JsonNull }
        return (listOf(plain(event[name])) + rest.map { (k, v) -> "$k=${plain(v)}" }).joinToString(" ")
    }

    private fun JsonObject.isNode() = plain(this["ev"]) == "node"

    private fun plain(v: JsonElement?): String = if (v is JsonPrimitive) v.content else v?.toString().orEmpty()

    private val HIDDEN = setOf("t", "ms", "ev", "at", "seq")
}
