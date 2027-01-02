package com.icegood.findmeinwood.app

import com.icegood.findmeinwood.core.storage.SecretBox
import com.icegood.findmeinwood.core.storage.SecureStorage
import android.content.Context
import com.icegood.findmeinwood.core.model.ThemeMode
import java.util.Base64

object Prefs {
    private const val FILE = "prefs"
    private const val KEY_LORA_NODE = "lora_node"
    private const val KEY_DEVICES = "devices"
    private const val KEY_DEVICE_NAME_PREFIX = "device_name_"
    private const val KEY_DEVICE_PICKS = "device_picks"
    private const val KEY_CURRENT_UID = "current_uid"
    private const val KEY_CURRENT_NAME = "current_display_name"
    private const val KEY_MY_NAME = "my_display_name"
    private const val KEY_INTERVAL_MS = "beacon_interval_ms"
    private const val KEY_SECRET_PREFIX = "secret_"
    private const val KEY_UNVERIFIED_PREFIX = "join_code_"
    private const val KEY_PAUSED_PREFIX = "sharing_paused_"
    private const val KEY_MAP_PROVIDER = "map_provider"
    private const val KEY_MAP_OFFLINE = "map_offline"
    private const val KEY_TILE_OPTION_PREFIX = "tile_option_"
    private const val KEY_P2P_OWNER = "p2p_group_owner"
    private const val KEY_WIFI_BAND = "wifi_direct_band"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_MY_PHONE = "my_phone_number"
    private const val KEY_HOME_ICON_OFFERED = "home_icon_offered"
    private const val KEY_LINK_DECISIONS_PREFIX = "link_decisions_"
    private const val KEY_ACTIVE_NETWORK = "active_network"

    /** The network this user made active and has not stopped: it comes back after a restart. */
    fun activeNetwork(ctx: Context): String? =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_ACTIVE_NETWORK, null)

    fun setActiveNetwork(ctx: Context, networkIdHex: String?) =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().apply {
            if (networkIdHex == null) remove(KEY_ACTIVE_NETWORK) else putString(KEY_ACTIVE_NETWORK, networkIdHex)
        }.apply()

    private val picksSerializer = kotlinx.serialization.serializer<Map<String, Map<String, String>>>()
    private val decisionsSerializer = kotlinx.serialization.serializer<Map<String, Map<String, Boolean>>>()

    /**
     * FR-3.7: this user's Allow / No per member and transport in a network (member id hex ->
     * decision key -> allowed). Sealed: the keys carry the members' addresses (SMS numbers).
     */
    fun linkDecisions(ctx: Context, networkIdHex: String): Map<String, Map<String, Boolean>> =
        sealedString(ctx, KEY_LINK_DECISIONS_PREFIX + networkIdHex)
            ?.let { runCatching { kotlinx.serialization.json.Json.decodeFromString(decisionsSerializer, it) }.getOrNull() }
            .orEmpty()

    fun setLinkDecisions(ctx: Context, networkIdHex: String, decisions: Map<String, Map<String, Boolean>>) =
        putSealedString(
            ctx, KEY_LINK_DECISIONS_PREFIX + networkIdHex,
            decisions.takeIf { it.isNotEmpty() }?.let { kotlinx.serialization.json.Json.encodeToString(decisionsSerializer, it) },
        )

    /** The one-time "Add to Home screen" offer was made (FR-12.3). */
    fun homeIconOffered(ctx: Context): Boolean =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_HOME_ICON_OFFERED, false)

    fun setHomeIconOffered(ctx: Context) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_HOME_ICON_OFFERED, true).apply()
    }

    /** FR-4.2/FR-9.2: beacon + share cadence, 5–300 s, default 60 s. */
    const val MIN_INTERVAL_MS = 5_000L
    const val MAX_INTERVAL_MS = 300_000L
    const val DEFAULT_INTERVAL_MS = 60_000L

    fun intervalMs(ctx: Context): Long =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getLong(KEY_INTERVAL_MS, DEFAULT_INTERVAL_MS)
            .coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)

    fun setIntervalMs(ctx: Context, ms: Long) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putLong(KEY_INTERVAL_MS, ms.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)).apply()
    }

    /** The radio devices the user added, by address, in order; none = the first one found. */
    fun devices(ctx: Context): List<String> {
        val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        // Up to v0.3.109 there was one.
        return p.getString(KEY_DEVICES, null)?.split(',')?.filter { it.isNotEmpty() } ?: listOfNotNull(p.getString(KEY_LORA_NODE, null))
    }

    fun setDevices(ctx: Context, keys: List<String>) =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_DEVICES, keys.distinct().joinToString(",")).apply()

    /** What a device called itself when last linked: shown while it is away. */
    fun deviceName(ctx: Context, key: String): String? =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_DEVICE_NAME_PREFIX + key, null)

    fun setDeviceName(ctx: Context, key: String, name: String) =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_DEVICE_NAME_PREFIX + key, name).apply()

    /** Member (hex) -> transport -> the device picked to carry it; no entry = automatic. */
    fun devicePicks(ctx: Context): Map<String, Map<String, String>> =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_DEVICE_PICKS, null)
            ?.let { runCatching { kotlinx.serialization.json.Json.decodeFromString(picksSerializer, it) }.getOrNull() }
            .orEmpty()

    fun setDevicePicks(ctx: Context, picks: Map<String, Map<String, String>>) =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_DEVICE_PICKS, kotlinx.serialization.json.Json.encodeToString(picksSerializer, picks)).apply()

    /**
     * FR-8.3: the owner needs the network secret to seal it for approved joiners. Kept in
     * app-private storage so a fresh session can answer join requests without the user
     * re-entering the code, sealed by [SecureStorage.box] (Android Keystore).
     */
    fun secretFor(ctx: Context, networkIdHex: String): String? = sealedString(ctx, KEY_SECRET_PREFIX + networkIdHex)

    fun setSecretFor(ctx: Context, networkIdHex: String, secret: String?) =
        putSealedString(ctx, KEY_SECRET_PREFIX + networkIdHex, secret)

    /**
     * Secrets in prefs are stored only sealed by the Android Keystore key (Base64 of the
     * [SecretBox] blob). Anything unsealed or undecryptable reads as absent.
     */
    private fun sealedString(ctx: Context, key: String): String? {
        val stored = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(key, null) ?: return null
        val raw = runCatching { Base64.getDecoder().decode(stored) }.getOrNull() ?: return null
        if (!SecretBox.isSealed(raw)) return null
        return runCatching { SecureStorage.box.open(raw).decodeToString() }.getOrNull()
    }

    private fun putSealedString(ctx: Context, key: String, value: String?) {
        val sealed = value?.let { Base64.getEncoder().encodeToString(SecureStorage.box.seal(it.toByteArray())) }
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().apply {
            if (sealed == null) remove(key) else putString(key, sealed)
        }.apply()
    }

    /** FR-8.4: member joined without a confirmed SAS comparison. */
    /** FR-8.4: the 6-digit code of a password-less join still to be compared; null = done. */
    fun unverifiedCode(ctx: Context, networkIdHex: String): String? =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_UNVERIFIED_PREFIX + networkIdHex, null)

    /** FR-4.4: my position is not sent in this network (beacons still are). */
    fun sharingPaused(ctx: Context, networkIdHex: String): Boolean =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_PAUSED_PREFIX + networkIdHex, false)

    fun setSharingPaused(ctx: Context, networkIdHex: String, paused: Boolean) =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_PAUSED_PREFIX + networkIdHex, paused).apply()

    fun setUnverifiedCode(ctx: Context, networkIdHex: String, code: String?) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().apply {
            if (code == null) remove(KEY_UNVERIFIED_PREFIX + networkIdHex) else putString(KEY_UNVERIFIED_PREFIX + networkIdHex, code)
        }.apply()
    }

    /** FR-6.2: map provider id and whether only saved tiles are shown (default, NFR-2). */
    fun mapProvider(ctx: Context): String? =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_MAP_PROVIDER, null)
    fun mapOffline(ctx: Context): Boolean =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_MAP_OFFLINE, true)

    fun setMapLayer(ctx: Context, providerId: String, offline: Boolean) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_MAP_PROVIDER, providerId).putBoolean(KEY_MAP_OFFLINE, offline).apply()
    }

    /**
     * One option of one tile provider (API key, access token…), by the provider's id and
     * the option's query parameter. Credentials are secrets: sealed like network secrets.
     */
    fun tileOption(ctx: Context, providerId: String, param: String): String =
        sealedString(ctx, "$KEY_TILE_OPTION_PREFIX$providerId.$param").orEmpty()

    fun setTileOption(ctx: Context, providerId: String, param: String, value: String?) =
        putSealedString(ctx, "$KEY_TILE_OPTION_PREFIX$providerId.$param", value?.trim()?.ifBlank { null })

    /**
     * This phone's own number, offered to members as the LNP/3 SMS link. Android cannot
     * read it reliably, so the user types it once. Sealed (personal data).
     */
    fun myPhoneNumber(ctx: Context): String = sealedString(ctx, KEY_MY_PHONE).orEmpty()
    fun setMyPhoneNumber(ctx: Context, number: String) =
        putSealedString(ctx, KEY_MY_PHONE, SmsLogic.parseNumbers(number).firstOrNull())

    /** Wi-Fi Direct role: host the P2P group (server) instead of letting the system pick. */
    fun p2pGroupOwner(ctx: Context): Boolean =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_P2P_OWNER, false)

    fun setP2pGroupOwner(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_P2P_OWNER, value).apply()
    }

    /** Band of the Wi-Fi Direct group this phone hosts; 2.4 GHz (longest range) unless chosen. */
    fun wifiBand(ctx: Context): com.icegood.findmeinwood.core.model.WifiBand =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_WIFI_BAND, null)
            ?.let { name -> com.icegood.findmeinwood.core.model.WifiBand.entries.firstOrNull { it.name == name } }
            ?: com.icegood.findmeinwood.core.model.WifiBand.GHZ_2_4

    fun setWifiBand(ctx: Context, band: com.icegood.findmeinwood.core.model.WifiBand) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_WIFI_BAND, band.name).apply()
    }

    /** Explicit light/dark selection; SYSTEM follows the device setting. */
    fun themeMode(ctx: Context): ThemeMode {
        val stored = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_THEME_MODE, null)
        return runCatching { ThemeMode.valueOf(stored ?: ThemeMode.SYSTEM.name) }.getOrDefault(ThemeMode.SYSTEM)
    }

    fun setThemeMode(ctx: Context, mode: ThemeMode) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY_THEME_MODE, mode.name).apply()
    }

    fun currentUid(ctx: Context): String? =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_CURRENT_UID, null)

    fun setCurrentUid(ctx: Context, uid: String?) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().apply {
            if (uid == null) remove(KEY_CURRENT_UID) else putString(KEY_CURRENT_UID, uid)
        }.apply()
    }

    /**
     * The name members see: the one chosen in Settings, else the signed-in account's name.
     * Sent with link control (LNP/3), as the join nick and on chat messages.
     */
    fun currentDisplayName(ctx: Context): String? =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).let {
            it.getString(KEY_MY_NAME, null) ?: it.getString(KEY_CURRENT_NAME, null)
        }

    fun myName(ctx: Context): String =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_MY_NAME, null).orEmpty()

    /** Own name shown to members; blank falls back to the account name. */
    fun setMyName(ctx: Context, name: String) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().apply {
            val n = name.trim().take(32)
            if (n.isEmpty()) remove(KEY_MY_NAME) else putString(KEY_MY_NAME, n)
        }.apply()
    }

    fun setCurrentDisplayName(ctx: Context, name: String?) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().apply {
            if (name.isNullOrBlank()) remove(KEY_CURRENT_NAME) else putString(KEY_CURRENT_NAME, name)
        }.apply()
    }
}
