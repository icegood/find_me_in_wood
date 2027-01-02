package com.icegood.findmeinwood.transport.lora

import com.icegood.findmeinwood.core.crypto.FrameCodec
import com.icegood.findmeinwood.core.crypto.MgmtCodec
import com.icegood.findmeinwood.core.model.LinkDevice
import com.icegood.findmeinwood.core.model.TransportId
import com.icegood.findmeinwood.transport.api.RadioState
import com.icegood.findmeinwood.transport.api.SendResult
import com.icegood.findmeinwood.transport.api.SessionConfig
import com.icegood.findmeinwood.transport.api.Transport
import com.icegood.findmeinwood.transport.api.TransportEvent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A device as the settings show it. */
class DeviceView(val key: String?, val pinned: Boolean, val ready: Boolean, val info: NodeInfo?, val control: NodeControl) {
    val name: String? get() = info?.name ?: key
    override fun equals(other: Any?) =
        other is DeviceView && key == other.key && pinned == other.pinned && ready == other.ready && info == other.info && control === other.control
    override fun hashCode() = key.hashCode() * 31 + info.hashCode()
}

/**
 * All radio devices of this phone. Members agree on the kind of radio (LoRa, Wi-Fi Long Range):
 * each kind is one [Transport] here, whichever device carries it. Which of this phone's own
 * devices that is, per member, is the user's pick and nobody else's business ([wanted]).
 */
class RadioDevices(
    private val timers: DeviceTimers = DeviceTimers(),
    /** Opens the link to a chosen device, or to the first one found (null). */
    private val open: (String?) -> LoraNodeLink,
) {
    /**
     * The devices picked for a channel, one per member that uses it; null among them = no pick:
     * the first ready device that has the radio.
     */
    @Volatile var wanted: (TransportId) -> Set<String?> = { emptySet() }

    private var onDevice: (NodeControl) -> Unit = {}

    /** [f] gets the control channel of every device, those added later included. */
    @Synchronized
    fun eachDevice(f: (NodeControl) -> Unit) {
        onDevice = f
        devices.forEach { f(it.control) }
    }

    @Volatile private var devices: List<RadioDevice> = emptyList()
    private var started = 0
    private val channels = CHANNELS.map { Channel(it) }

    private val _view = MutableStateFlow<List<DeviceView>>(emptyList())
    val view: StateFlow<List<DeviceView>> = _view

    fun transports(): List<Transport> = channels

    /** The user's devices, in their order; none = the first one found. Running links of kept ones stay. */
    suspend fun use(keys: List<String>) {
        val pins: List<String?> = keys.distinct().ifEmpty { listOf(null) }
        val (gone, added) = synchronized(this) {
            val old = devices
            devices = pins.map { pin -> old.firstOrNull { it.pinned == pin } ?: device(pin) }
            old - devices.toSet() to devices - old.toSet()
        }
        gone.forEach { it.stop() }
        if (synchronized(this) { added.forEach { onDevice(it.control) }; started > 0 }) added.forEach { it.start() }
        changed()
    }

    private fun device(pin: String?) = RadioDevice(pin, open(pin), timers, ::received, ::changed)

    /** This phone's devices that have radio [t], for the user's pick. */
    fun carriers(t: TransportId): List<LinkDevice> =
        devices.filter { t in it.channels }.mapNotNull { d -> d.key?.let { LinkDevice(it, d.control.info.value?.name ?: it, true) } }

    private fun received(wire: ByteArray, radio: TransportId) = channels.first { it.id == radio }.received(wire)

    @Synchronized
    private fun changed() {
        _view.value = devices.map { DeviceView(it.key, it.pinned != null, it.ready, it.control.info.value, it.control) }
        channels.forEach { it.refresh() }
    }

    /** The devices a frame for channel [t] goes to. */
    private fun targets(t: TransportId): List<RadioDevice> {
        val all = devices
        val auto = all.firstOrNull { t in it.channels } ?: all.firstOrNull { !it.ready }
        return wanted(t).ifEmpty { setOf(null) }
            .mapNotNull { key -> all.firstOrNull { key != null && it.key == key } ?: auto }.distinct()
    }

    private inner class Channel(override val id: TransportId) : Transport {
        private val events = MutableSharedFlow<TransportEvent>(
            replay = 64, extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        private var on = false
        private var shown: RadioState? = null

        override fun start(config: SessionConfig): Flow<TransportEvent> {
            val first = synchronized(this@RadioDevices) {
                if (on) return events
                on = true
                started++ == 0
            }
            if (first) devices.forEach { it.start() }
            refresh()
            return events
        }

        override suspend fun stop() {
            val last = synchronized(this@RadioDevices) {
                if (!on) return
                on = false
                --started == 0
            }
            if (last) devices.forEach { it.stop() }
            refresh()
        }

        override suspend fun send(wireFrame: ByteArray): SendResult {
            if (!on) return SendResult.Failed("stopped")
            val sent = targets(id).map { it.send(wireFrame, id) }
            return if (sent.any { it }) SendResult.Sent else SendResult.Failed("no device ready")
        }

        /** Both radios of a device reach about the same people: passing frames between them only costs LoRa airtime. */
        override fun relaysFrom(source: TransportId) = source !in CHANNELS

        fun received(wire: ByteArray) {
            if (MgmtCodec.isMgmt(wire)) {
                events.tryEmit(TransportEvent.MgmtFrameReceived(wire, id))
            } else {
                // A resync on a false magic yields garbage: drop it instead of letting the
                // exception kill the link collector (and with it all reception).
                runCatching { FrameCodec.decode(wire) }.getOrNull()
                    ?.let { events.tryEmit(TransportEvent.FrameReceived(it, id)) }
            }
        }

        /** Ready while any device carries this channel, else how far the devices are. */
        @Synchronized
        fun refresh() {
            val all = devices
            val s = when {
                !on -> RadioState.STOPPED
                all.any { id in it.channels } -> RadioState.READY
                all.any { it.state == RadioState.CONNECTING } -> RadioState.CONNECTING
                all.any { it.state == RadioState.SCANNING || it.state == RadioState.STOPPED } -> RadioState.SCANNING
                else -> RadioState.LINK_DOWN
            }
            if (s == shown || (shown == null && s == RadioState.STOPPED)) return
            shown = s
            events.tryEmit(TransportEvent.StateChanged(s))
        }
    }

    companion object {
        /** The channels a device can offer. Not Bluetooth: that one is for the phone itself. */
        val CHANNELS = listOf(TransportId.WIFI_LONG, TransportId.LORA)
    }
}
