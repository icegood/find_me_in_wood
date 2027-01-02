package com.icegood.findmeinwood.transport.lora

import com.icegood.findmeinwood.core.model.TransportId

/**
 * Stream framing over the node byte pipe (lora-node.wsd):
 * 0x46 0x4D magic + u16be(len) + frame; resyncs on magic after reconnect garbage.
 * 0x46 0x43 instead of the magic marks a control text ([NodeControl]), handed to [onControl];
 * the text "via <radio>" belongs to the next frame instead: the radio that frame came over.
 * Towards the device 0x46 0x4C and 0x46 0x57 mark a frame for its LoRa or Wi-Fi only.
 * Pure Kotlin, JVM-testable.
 */
class StreamFramer(private val onControl: (String) -> Unit = {}) {
    private var state = State.MAGIC0
    private var len = 0
    private var acc = ByteArray(0)
    private var got = 0
    private var control = false

    private enum class State { MAGIC0, MAGIC1, LEN_HI, LEN_LO, PAYLOAD }

    private var via: String? = null

    /** Feeds stream bytes; returns each complete frame. */
    fun offer(bytes: ByteArray): List<ByteArray> = buildList { offer(bytes) { frame, _ -> add(frame) } }

    /** Feeds stream bytes; [onFrame] gets each complete frame and the radio it came over (null = not told). */
    fun offer(bytes: ByteArray, onFrame: (ByteArray, String?) -> Unit) {
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i]
            when (state) {
                State.MAGIC0 -> if (b == MAGIC0_BYTE) state = State.MAGIC1
                State.MAGIC1 -> state = when (b) {
                    MAGIC1_BYTE, CONTROL_BYTE -> { control = b == CONTROL_BYTE; State.LEN_HI }
                    MAGIC0_BYTE -> State.MAGIC1 // overlapping prefix: 0x46 0x46 0x4D...
                    else -> State.MAGIC0
                }
                State.LEN_HI -> { len = (b.toInt() and 0xFF) shl 8; state = State.LEN_LO }
                State.LEN_LO -> {
                    len = len or (b.toInt() and 0xFF)
                    if (len in 1..(if (control) MAX_CONTROL else MAX_FRAME)) { acc = ByteArray(len); got = 0; state = State.PAYLOAD }
                    else state = State.MAGIC0
                }
                State.PAYLOAD -> {
                    val n = minOf(bytes.size - i, len - got)
                    bytes.copyInto(acc, got, i, i + n)
                    got += n
                    i += n - 1 // loop increments
                    if (got == len) {
                        state = State.MAGIC0
                        if (control) {
                            val text = acc.decodeToString()
                            if (text.startsWith("via ")) via = text.removePrefix("via ") else onControl(text)
                        } else {
                            onFrame(acc.copyOf(), via.also { via = null })
                        }
                    }
                }
            }
            i++
        }
    }

    companion object {
        const val MAGIC0_BYTE: Byte = 0x46
        const val MAGIC1_BYTE: Byte = 0x4D
        const val CONTROL_BYTE: Byte = 0x43
        const val LORA_BYTE: Byte = 0x4C
        const val WIFI_BYTE: Byte = 0x57
        const val MAX_FRAME = 65_507
        /** Below two text characters read as a length, so text in the stream is no control frame. */
        const val MAX_CONTROL = 512

        /** [radio] null: for every radio the device has. */
        fun packet(wire: ByteArray, radio: TransportId? = null): ByteArray = framed(
            when (radio) {
                TransportId.LORA -> LORA_BYTE
                TransportId.WIFI_LONG -> WIFI_BYTE
                else -> MAGIC1_BYTE
            },
            wire,
        )

        fun control(text: String): ByteArray = framed(CONTROL_BYTE, text.encodeToByteArray())

        private fun framed(kind: Byte, wire: ByteArray): ByteArray {
            val out = ByteArray(4 + wire.size)
            out[0] = MAGIC0_BYTE; out[1] = kind
            out[2] = ((wire.size ushr 8) and 0xFF).toByte()
            out[3] = (wire.size and 0xFF).toByte()
            wire.copyInto(out, 4)
            return out
        }
    }
}
