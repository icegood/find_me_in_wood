package com.icegood.findmeinwood.feature.map

import com.icegood.findmeinwood.core.model.LinkDevice
import com.icegood.findmeinwood.core.model.LinkStatus
import com.icegood.findmeinwood.core.model.TransportId
import kotlin.test.Test
import kotlin.test.assertEquals

class DeviceChoicesTest {
    private fun lines(pick: String?, vararg keys: String) = deviceChoices(
        listOf(LinkStatus("LoRa", TransportId.LORA, devices = keys.map { LinkDevice(it, it, true) })), TransportId.LORA, pick,
    ).map { (if (it.picked) "+" else "") + (it.device?.name ?: "auto") + (if (it.device?.ready == false) "?" else "") }

    @Test
    fun `a choice only where there is one, the picked device stays while away`() {
        assertEquals(emptyList(), lines(null))
        assertEquals(listOf("a"), lines(null, "a"))
        assertEquals(listOf("+auto", "a", "b"), lines(null, "a", "b"))
        assertEquals(listOf("auto", "a", "+b"), lines("b", "a", "b"))
        assertEquals(listOf("auto", "a", "+b?"), lines("b", "a"))
        assertEquals(emptyList(), deviceChoices(emptyList(), TransportId.WIFI_LONG, null))
    }
}
