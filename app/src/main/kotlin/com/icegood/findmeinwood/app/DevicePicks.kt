package com.icegood.findmeinwood.app

import com.icegood.findmeinwood.core.model.MemberId
import com.icegood.findmeinwood.core.model.TransportId
import com.icegood.findmeinwood.core.session.LinkNegotiator

/** Which of this phone's devices carries a channel to a member (member hex -> transport -> device key). */
internal object DevicePicks {
    private fun hex(id: MemberId) = id.bytes.joinToString("") { "%02x".format(it) }

    /** [key] null = automatic again. */
    fun pick(picks: Map<String, Map<String, String>>, member: MemberId, t: TransportId, key: String?): Map<String, Map<String, String>> {
        val id = hex(member)
        val of = picks[id].orEmpty().let { if (key == null) it - t.name else it + (t.name to key) }
        return if (of.isEmpty()) picks - id else picks + (id to of)
    }

    /** The device [key] was removed: who used it is back to automatic. */
    fun without(picks: Map<String, Map<String, String>>, key: String): Map<String, Map<String, String>> =
        picks.mapValues { (_, of) -> of.filterValues { it != key } }.filterValues { it.isNotEmpty() }

    fun of(picks: Map<String, Map<String, String>>, member: MemberId, t: TransportId): String? = picks[hex(member)]?.get(t.name)

    /** The device per member whose link may use [t] (null = automatic), for RadioDevices.wanted. */
    fun wanted(picks: Map<String, Map<String, String>>, links: List<LinkNegotiator.LinkView>, t: TransportId): Set<String?> =
        links.filter { t in it.allowedByMe }.map { of(picks, it.peer, t) }.toSet()
}
