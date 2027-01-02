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
        repeat(LogBook.MAX_LINES + 5) { LogBook.add(Kind.APP, it.toLong(), "line $it") }
        LogBook.add(Kind.LINKS, 1, "radio to=ON")
        val all = LogBook.newest(Kind.APP)
        assertEquals(LogBook.MAX_LINES, all.size)
        assertEquals("line 504", all.first().text)
        assertEquals("line 5", all.last().text)
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertEquals(listOf("line 499"), LogBook.newest(Kind.APP, " LINE 499 ").map { it.text })
        assertEquals(listOf("radio to=ON"), LogBook.newest(Kind.LINKS).map { it.text })
    }

    @Test
    fun `events as people read them`() {
        val node = event("""{"t":"x","ms":1,"ev":"node","member":null,"node":"62DE","at":"y","seq":3,"what":"stat","lora_dbm":-56}""")
        assertEquals(Kind.NODE, LogBook.kindOf(node))
        assertEquals("stat node=62DE lora_dbm=-56", LogBook.readable(node))
        val link = event("""{"t":"x","ms":1,"ev":"radio","from":null,"to":"ON","ble":{"central":1}}""")
        assertEquals(Kind.LINKS, LogBook.kindOf(link))
        assertEquals("""radio to=ON ble={"central":1}""", LogBook.readable(link))
        assertEquals("", LogBook.readable(event("{}")))
    }
}
