package com.icegood.findmeinwood.core.session

import com.icegood.findmeinwood.core.model.BeaconPayload
import com.icegood.findmeinwood.core.model.BeaconPosition
import com.icegood.findmeinwood.core.model.DecryptedBeacon
import com.icegood.findmeinwood.core.model.MemberId
import com.icegood.findmeinwood.core.model.TransportId
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals

class PeerTrackerConcurrencyTest {
    @Test
    fun `a beacon is not lost to link info, a name or a tick written at the same moment`() {
        val id = MemberId(ByteArray(32) { 1 })
        val tracker = PeerTracker(keepAliveMs = 1_000, nowMs = { 1_000L })
        val beacons = 20_000
        fun beacon(n: Int) = tracker.onBeacon(
            DecryptedBeacon(id, n.toUInt(), 1_000, BeaconPayload(BeaconPosition(n, 0, 0, 0))), TransportId.SMS,
        )
        beacon(1)
        var done = false
        val lock = Any()
        val others = listOf<(Int) -> Unit>(
            { tracker.setLinkInfo(id, TransportId.entries[it % 2], emptyList(), null) },
            { tracker.setNickname(id, "n$it") },
            { tracker.tick() },
        ).map { write -> thread { var i = 0; while (!synchronized(lock) { done }) write(i++) } }
        var lost = 0
        try {
            for (n in 2..beacons) {
                beacon(n)
                if (tracker.peersFlow.value.getValue(id).lastPosition?.latE7 != n) lost++
            }
        } finally {
            synchronized(lock) { done = true }
            others.forEach { it.join() }
        }
        assertEquals(0, lost, "beacons overwritten by an older copy of the table")
    }
}
