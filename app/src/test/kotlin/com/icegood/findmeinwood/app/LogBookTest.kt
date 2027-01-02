package com.icegood.findmeinwood.app

import com.icegood.findmeinwood.app.LogBook.Kind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class LogBookTest {
    private fun event(json: String) = Json.parseToJsonElement(json).jsonObject

    @Test
    fun `newest first, filtered, old lines dropped, kinds apart`() {
        repeat(Kind.APP.max + 5) { LogBook.add(Kind.APP, it.toLong(), "line $it") }
        LogBook.add(Kind.LINKS, 1, "radio to=ON")
        val all = LogBook.newest(Kind.APP)
        assertEquals(Kind.APP.max, all.size)
        assertEquals("line 3004", all.first().text)
        assertEquals("line 5", all.last().text)
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertEquals(listOf("line 2999"), LogBook.newest(Kind.APP, " LINE 2999 ").map { it.text })
        assertEquals(listOf("radio to=ON"), LogBook.newest(Kind.LINKS).map { it.text })
    }

    @Test
    fun `events as people read them`() {
        val node = event("""{"t":"x","ms":1,"ev":"node","member":null,"node":"62DE","at":"y","seq":3,"what":"stat","lora_dbm":-56}""")
        assertEquals("stat node=62DE lora_dbm=-56", LogBook.readable(node))
        val link = event("""{"t":"x","ms":1,"ev":"radio","from":null,"to":"ON","ble":{"central":1}}""")
        assertEquals("""radio to=ON ble={"central":1}""", LogBook.readable(link))
        assertEquals("", LogBook.readable(event("{}")))
    }

    @Test
    fun `only the pair under check`() {
        val ira = "aaaa1111"
        val oleh = "bbbb2222"
        fun shown(kind: Kind, about: LogBook.About?) = LogBook.newest(kind, "#pair", about).map { it.text.substringBefore(" #") }
        val pair = LogBook.About(ira, setOf(oleh))

        LogBook.add(Kind.APP, 1, "rx LORA from $ira #pair")
        LogBook.add(Kind.APP, 2, "rx LORA from $oleh #pair")
        LogBook.add(Kind.APP, 3, "scan paused #pair")
        assertEquals(3, shown(Kind.APP, null).size)
        assertEquals(listOf("rx LORA from $ira"), shown(Kind.APP, pair))
        assertEquals(listOf("scan paused", "rx LORA from $ira"), shown(Kind.APP, pair.copy(general = true)))

        LogBook.add(4, event("""{"ev":"snapshot","peers":[{"id":"$ira","via":"LORA"},{"id":"$oleh"}],"x":"#pair"}"""))
        LogBook.add(5, event("""{"ev":"peer_lost","peer":"$oleh","x":"#pair"}"""))
        assertEquals(listOf("""snapshot peers=[{"id":"$ira","via":"LORA"}] x="""), LogBook.newest(Kind.LINKS, "#pair", pair).map { it.text.substringBefore("#") })

        fun node(member: String?, node: String, what: String, peer: String? = null) = LogBook.add(
            6,
            event("""{"ev":"node","member":${member?.let { "\"$it\"" }},"node":"$node","what":"$what","peer":${peer?.let { "\"$it\"" }},"x":"#pair"}"""),
        )
        node(ira, "62DE", "boot")
        node(oleh, "0B0B", "boot")
        node(null, "9BF7", "stat")
        node(null, "9BF7", "found", "62DE")
        node(null, "9BF7", "lost", "0B0B")
        node(null, "9BF7", "found", "7777") // nobody knows whose
        assertEquals(
            listOf("found", "found", "stat", "boot"),
            LogBook.newest(Kind.NODE, "#pair", pair).map { it.text.substringBefore(" ") },
        )
    }
}
