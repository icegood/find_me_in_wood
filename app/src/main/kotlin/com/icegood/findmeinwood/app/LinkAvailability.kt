package com.icegood.findmeinwood.app

import android.content.Context
import com.icegood.findmeinwood.core.model.LinkDevice
import com.icegood.findmeinwood.core.model.LinkFix
import com.icegood.findmeinwood.core.model.LinkOffer
import com.icegood.findmeinwood.core.model.LinkStatus
import com.icegood.findmeinwood.core.model.TransportId

/**
 * Every supported link on this phone, usable or greyed with the reason.
 * The usable ones are exactly what this phone offers in the LNP/3 handshake.
 */
internal object LinkAvailability {
    data class Inputs(
        val bluetoothOn: Boolean,
        val wifiOn: Boolean,
        /** Location switched on (Wi-Fi Direct needs it up to Android 12). */
        val locationOn: Boolean = true,
        /** This phone's linked devices per radio of theirs. */
        val devices: Map<TransportId, List<LinkDevice>>,
        /** Some device is linked, whatever radios it has. */
        val deviceLinked: Boolean = devices.values.any { it.isNotEmpty() },
        val phoneNumber: String,
        val smsPermitted: Boolean,
        val sdk: Int,
        /** Phone is on a satellite (non-terrestrial) network now; null when unknown. */
        val onSatellite: Boolean?,
    )

    fun statuses(ctx: Context, i: Inputs): List<LinkStatus> {
        fun s(id: Int) = ctx.getString(id)
        val smsLabel = s(R.string.transport_sms)
        val sms = when {
            i.phoneNumber.isBlank() -> LinkStatus(smsLabel, TransportId.SMS, s(R.string.link_set_number), LinkFix.SET_PHONE_NUMBER)
            !i.smsPermitted -> LinkStatus(smsLabel, TransportId.SMS, s(R.string.link_allow_sms), LinkFix.ALLOW_SMS)
            else -> LinkStatus(smsLabel, TransportId.SMS, addr = i.phoneNumber.trim())
        }
        val satellite = when {
            i.sdk < 35 -> s(R.string.satellite_unsupported)
            sms.reason != null -> s(R.string.satellite_needs_sms)
            i.onSatellite == true -> s(R.string.satellite_now)
            else -> s(R.string.satellite_not_now)
        }
        val bt = s(R.string.transport_bluetooth)
        val wd = s(R.string.transport_wifi_direct)
        fun device(label: Int, t: TransportId): LinkStatus {
            val with = i.devices[t].orEmpty()
            return LinkStatus(
                s(label), t, devices = with,
                reason = when {
                    with.isNotEmpty() -> null
                    i.deviceLinked -> s(R.string.no_device_radio)
                    else -> s(R.string.no_lora_node)
                },
            )
        }
        return listOf(
            if (i.bluetoothOn) LinkStatus(bt, TransportId.BLUETOOTH)
            else LinkStatus(bt, TransportId.BLUETOOTH, s(R.string.bluetooth_is_off), LinkFix.TURN_ON_BLUETOOTH),
            when {
                !i.wifiOn -> LinkStatus(wd, TransportId.WIFI_DIRECT, s(R.string.wifi_is_off), LinkFix.TURN_ON_WIFI)
                // From Android 13 the app asserts it never locates by Wi-Fi, so Location may stay off.
                !i.locationOn && i.sdk < 33 ->
                    LinkStatus(wd, TransportId.WIFI_DIRECT, s(R.string.wifi_direct_needs_location), LinkFix.TURN_ON_LOCATION)
                else -> LinkStatus(wd, TransportId.WIFI_DIRECT)
            },
            device(R.string.transport_wifi_long, TransportId.WIFI_LONG),
            device(R.string.transport_lora, TransportId.LORA),
            sms,
            LinkStatus(
                s(R.string.satellite), null,
                // Satellite is never a link of its own: the note just says how it is used.
                satellite,
                if (i.sdk >= 35) sms.fix else null,
            ),
        )
    }

    /** What this phone offers in the handshake: the usable links only. */
    fun offers(statuses: List<LinkStatus>): List<LinkOffer> =
        statuses.filter { it.transport != null && it.reason == null }.map { LinkOffer(it.transport!!, it.addr) }
}
