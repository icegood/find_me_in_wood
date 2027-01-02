package com.icegood.findmeinwood.transport.lora

import com.icegood.findmeinwood.core.model.TransportId
import com.icegood.findmeinwood.transport.api.RadioState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Waits of a [RadioDevice]. */
class DeviceTimers(
    val reconnectDelayMs: Long = 5_000,
    /** The reconnect delay doubles on every failure in a row, up to this. */
    val maxReconnectDelayMs: Long = 60_000,
    val watchdogPeriodMs: Long = 10_000,
    val watchdogTimeoutMs: Long = 30_000,
    val controlPollMs: Long = NodeControl.POLL_MS,
    /** A device that has not listed its radios by then is an old one: one channel for all it has. */
    val describeMs: Long = 2_000,
)

/**
 * One radio device linked to this phone (T5.2, US-7): an opaque byte pipe (BLE or USB link),
 * stream framing with magic, watchdog + auto-reconnect (FR-7.4), TX queue N=5 per radio (FR-7.5).
 * It says itself which radios it has; each is a channel of its own ([channels]).
 * States (the link to the device; its radios are shared-air pipes behind it):
 *
 * ```
 *                  ┌─────────┐
 *  stop (any) ────▶│ Stopped │
 *                  └────┬────┘
 *                 start │
 *                       ▼
 *                ┌────────────┐  device found,   ┌────────────┐ radios listed, ┌───────┐
 *         ┌─────▶│ Connecting │─────────────────▶│ Describing │───────────────▶│ Ready │
 *         │      └─────┬──────┘  its link opened └─────┬──────┘ or describeMs  └───┬───┘
 *         │            │ (1)                           │ (2)                       │ (2)
 *         │            ▼                               │                           │
 *         │      ┌──────────┐                          │                           │
 *         └─(3)──│ LinkDown │◀─────────────────────────┴───────────────────────────┘
 *                └──────────┘
 *
 *  (1) no Bluetooth scanner, the connect refused, or the device has no serial service
 *  (2) the device disconnected, or nothing was received for watchdogTimeoutMs
 *  (3) after reconnectDelayMs, doubled on every failure in a row up to
 *     maxReconnectDelayMs (back to the start once its link is open): connect again
 * ```
 *
 * Sending: Ready flushes the queue at once; in any other running state the last
 * [TX_QUEUE] frames of each radio wait for Ready.
 *
 * The same link carries a control channel to the device: its settings and log ([control]).
 */
class RadioDevice(
    /** The device chosen by the user (address or [UsbSerialLink.PINNED]); null = the first one found. */
    val pinned: String?,
    private val link: LoraNodeLink,
    private val timers: DeviceTimers = DeviceTimers(),
    /** An app frame and the channel it came over. */
    private val onFrame: (ByteArray, TransportId) -> Unit,
    /** [state] or what the device says of itself changed. */
    private val onChange: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Settings and log of the device. */
    val control: NodeControl = NodeControl(System::currentTimeMillis) { text ->
        scope.launch { if (linkReady) link.write(StreamFramer.control(text)) }
    }
    private val framer = StreamFramer(control::onText)

    private class Waiting(val wire: ByteArray, val radio: TransportId)
    private val txQueue = ArrayDeque<Waiting>()
    private val flushing = Mutex()

    @Volatile private var running = false
    @Volatile private var linkReady = false
    @Volatile private var described = false
    @Volatile private var lastRxMs = 0L
    /** Delay before the next reconnect; back to the first one once the link is open. */
    private var nextReconnectMs = timers.reconnectDelayMs
    private var reconnectJob: Job? = null

    @Volatile var state: RadioState = RadioState.STOPPED
        private set

    /** What identifies it in the settings and in the picks per member; null until the first one is found. */
    val key: String? get() = pinned ?: link.address

    val ready: Boolean get() = state == RadioState.READY

    /** The working radios; empty while not [ready]. */
    val channels: Set<TransportId> get() = if (ready) channelsOf(control.info.value) else emptySet()

    fun start() {
        if (running) return
        running = true
        state(RadioState.SCANNING)
        scope.launch {
            link.connect().collect { ev ->
                when (ev) {
                    is LoraNodeLink.NodeLinkEvent.State -> onLinkState(ev.state)
                    is LoraNodeLink.NodeLinkEvent.Bytes -> onLinkBytes(ev.data)
                }
            }
        }
        scope.launch {
            control.info.collect { info ->
                if (linkReady && info?.radios?.isNotEmpty() == true) describedNow()
                onChange()
            }
        }
        scope.launch { watchdogLoop() }
        scope.launch {
            while (true) {
                delay(timers.controlPollMs)
                if (linkReady) control.tick()
            }
        }
    }

    suspend fun stop() {
        running = false
        linkReady = false
        described = false
        synchronized(this) { reconnectJob = null; nextReconnectMs = timers.reconnectDelayMs }
        synchronized(txQueue) { txQueue.clear() }
        link.disconnect()
        scope.coroutineContext.cancelChildren()
        control.linkDown()
        state(RadioState.STOPPED)
    }

    /** True when it goes out now; else it waits for the device. */
    fun send(wire: ByteArray, radio: TransportId): Boolean {
        if (!running) return false
        synchronized(txQueue) {
            txQueue.addLast(Waiting(wire, radio))
            if (txQueue.count { it.radio == radio } > TX_QUEUE) txQueue.remove(txQueue.first { it.radio == radio })
        }
        if (!ready) return false
        flushQueue()
        return true
    }

    private fun flushQueue() {
        scope.launch {
            flushing.withLock {
                while (ready) {
                    val w = synchronized(txQueue) { txQueue.removeFirstOrNull() } ?: return@launch
                    if (w.radio !in channels) continue // it turned out not to have this radio
                    if (link.write(StreamFramer.packet(w.wire, w.radio.takeIf { control.info.value.choosesRadio() }))) continue
                    synchronized(txQueue) { txQueue.addFirst(w) }
                    return@launch
                }
            }
        }
    }

    private fun onLinkState(s: NodeLinkState) {
        when (s) {
            NodeLinkState.READY -> {
                linkReady = true
                synchronized(this) { nextReconnectMs = timers.reconnectDelayMs }
                lastRxMs = System.currentTimeMillis()
                state(RadioState.CONNECTING)
                control.linkUp()
                scope.launch {
                    delay(timers.describeMs)
                    if (linkReady) describedNow()
                }
            }
            NodeLinkState.DOWN -> {
                linkReady = false
                described = false
                control.linkDown()
                state(RadioState.LINK_DOWN)
                if (running) scheduleReconnect()
            }
            NodeLinkState.CONNECTING -> state(RadioState.CONNECTING)
        }
    }

    @Synchronized
    private fun describedNow() {
        if (described) return
        described = true
        state(RadioState.READY)
        flushQueue()
    }

    /**
     * One reconnect at a time, each failure in a row waiting twice as long as the one
     * before (capped): a device that is gone is not hammered, one that is back within
     * seconds is found at once.
     */
    @Synchronized
    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true) return
        val wait = nextReconnectMs
        nextReconnectMs = (wait * 2).coerceAtMost(timers.maxReconnectDelayMs)
        reconnectJob = scope.launch {
            delay(wait)
            if (running && !linkReady) link.connect() // a DOWN it reports schedules the next
        }
    }

    private suspend fun watchdogLoop() {
        while (true) {
            delay(timers.watchdogPeriodMs)
            if (linkReady && System.currentTimeMillis() - lastRxMs > timers.watchdogTimeoutMs) {
                link.disconnect() // else connect() takes the silent link for a live one
                onLinkState(NodeLinkState.DOWN)
            }
        }
    }

    private fun onLinkBytes(data: ByteArray) {
        lastRxMs = System.currentTimeMillis()
        framer.offer(data) { frame, via -> onFrame(frame, radioOf(via) ?: TransportId.LORA) }
    }

    private fun state(s: RadioState) {
        state = s
        onChange()
    }

    companion object {
        const val TX_QUEUE = 5

        /** From this firmware on a frame can be sent on one radio only. */
        const val RADIO_CHOICE = 7

        /** The channel of a radio as the device names it ([NodeRadio.name]); null = not known to this app. */
        fun radioOf(name: String?): TransportId? = when (name) {
            "LoRa" -> TransportId.LORA
            "Wi-Fi" -> TransportId.WIFI_LONG
            else -> null
        }

        private fun NodeInfo?.choosesRadio() = this != null && firmware >= RADIO_CHOICE && radios.isNotEmpty()

        /** An older device sends everything on all its radios: one channel, [TransportId.LORA]. */
        fun channelsOf(info: NodeInfo?): Set<TransportId> =
            if (!info.choosesRadio()) setOf(TransportId.LORA)
            else info!!.radios.filter { it.works }.mapNotNull { radioOf(it.name) }.toSet()
    }
}
