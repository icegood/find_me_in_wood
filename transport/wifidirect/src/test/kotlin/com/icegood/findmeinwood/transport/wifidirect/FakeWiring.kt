package com.icegood.findmeinwood.transport.wifidirect

import android.net.wifi.p2p.WifiP2pManager
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Records what the transport asked the platform to do and lets a test answer
 * with peers / group state (the real wiring is device-verified).
 */
internal open class FakeWiring : WifiDirectWiring(
    org.mockito.Mockito.mock(android.content.Context::class.java),
) {
    val peerCallbacks = mutableListOf<(List<String>) -> Unit>()
    val infoCallbacks = mutableListOf<(GroupInfo) -> Unit>()
    var createGroupCalls = 0
    var removeGroupCalls = 0
    var discoverCalls = 0
    var boundPort: Int? = null
    var failBind = false
    var socketToReturn: Socket? = null

    override fun initialize(): WifiP2pManager.Channel? =
        org.mockito.Mockito.mock(WifiP2pManager.Channel::class.java)

    override fun discoverPeers(channel: WifiP2pManager.Channel?, done: (P2pResult) -> Unit) {
        discoverCalls++
        done(P2pResult.OK)
    }

    var stopDiscoverCalls = 0
    var station: Int? = null

    override fun stationMhz(): Int? = station

    override fun stopPeerDiscovery(channel: WifiP2pManager.Channel?) {
        stopDiscoverCalls++
    }

    override fun requestPeers(channel: WifiP2pManager.Channel?, peers: (List<String>) -> Unit) {
        peerCallbacks += peers
    }

    override fun requestConnectionInfo(
        channel: WifiP2pManager.Channel?,
        info: (GroupInfo) -> Unit,
    ) {
        infoCallbacks += info
    }

    val joins = java.util.concurrent.CopyOnWriteArrayList<GroupCredentials>()
    val created = java.util.concurrent.CopyOnWriteArrayList<GroupCredentials>()
    /** Per request: on the group's channel only (true) or its band. */
    val joinExact = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
    val createExact = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
    var failJoin = false

    override fun join(channel: WifiP2pManager.Channel?, creds: GroupCredentials, exact: Boolean, done: (P2pResult) -> Unit) {
        joins += creds
        joinExact += exact
        done(if (failJoin) P2pResult.FAILED else P2pResult.OK)
    }

    override fun createGroup(channel: WifiP2pManager.Channel?, creds: GroupCredentials, exact: Boolean, done: (P2pResult) -> Unit) {
        createGroupCalls++
        created += creds
        createExact += exact
        done(P2pResult.OK)
    }

    var cancelCalls = 0
    /** Group owners in sight. */
    var owners: Set<String> = emptySet()

    override fun requestOwners(channel: WifiP2pManager.Channel?, owners: (Set<String>) -> Unit) = owners(this.owners)
    /** The group this phone is in (associated, maybe without an address yet). */
    var groupName: String? = null

    override fun requestGroupName(channel: WifiP2pManager.Channel?, name: (String?) -> Unit) = name(groupName)

    override fun cancelConnect(channel: WifiP2pManager.Channel?) {
        cancelCalls++
    }

    override fun removeGroup(channel: WifiP2pManager.Channel?) {
        removeGroupCalls++
    }

    override fun bind(port: Int): ServerSocket? {
        if (failBind) return null
        boundPort = port
        return ServerSocket().apply { bind(InetSocketAddress(port)) }
    }

    override fun connectSocket(host: String, port: Int, timeoutMs: Int): Socket? = socketToReturn

    /** Deliver a peer list to the most recent request. */
    fun answerPeers(addresses: List<String>) {
        peerCallbacks.last()(addresses)
    }

    fun answerInfo(formed: Boolean, owner: Boolean, host: String?) {
        infoCallbacks.last()(GroupInfo(formed, owner, host))
    }
}
