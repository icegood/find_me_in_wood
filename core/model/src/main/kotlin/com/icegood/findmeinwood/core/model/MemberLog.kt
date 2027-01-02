package com.icegood.findmeinwood.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor

/** One log line: [seq] counts up within a [MemberLog.boot], [at] is the member's clock (ms). */
@Serializable
data class MemberLogLine(val seq: Long, val at: Long, val text: String)

/**
 * Log lines of a member's [device] (its radio node) for the network's master, who keeps them.
 * Never holds a position (constitution P5).
 */
@Serializable
data class MemberLog(val device: String, val boot: Long, val lines: List<MemberLogLine>)

object MemberLogCodec {
    /** Prefix that marks an encrypted payload as a member's log (not a beacon, chat or member list). */
    val MAGIC = byteArrayOf(0x46, 0x4D, 0x4E, 0x4C) // "FMNL"

    private val lenient = Cbor { ignoreUnknownKeys = true }

    fun encode(l: MemberLog): ByteArray = MAGIC + lenient.encodeToByteArray(MemberLog.serializer(), l)

    fun decode(plain: ByteArray): MemberLog? =
        if (plain.size <= MAGIC.size || MAGIC.indices.any { plain[it] != MAGIC[it] }) null
        else runCatching { lenient.decodeFromByteArray(MemberLog.serializer(), plain.copyOfRange(MAGIC.size, plain.size)) }.getOrNull()
}
