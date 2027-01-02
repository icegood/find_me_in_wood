package com.icegood.findmeinwood.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.core.view.WindowCompat
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.icegood.findmeinwood.transport.api.DebugLog
import com.icegood.findmeinwood.core.model.ThemeMode
import com.icegood.findmeinwood.feature.map.OfflineRegion
import com.icegood.findmeinwood.feature.map.OfflineRegions
import com.icegood.findmeinwood.feature.map.TileProvider
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.icegood.findmeinwood.core.auth.AuthManager
import com.icegood.findmeinwood.core.auth.UserProfile
import com.icegood.findmeinwood.core.chat.ChatRepository
import com.icegood.findmeinwood.core.p2p.MultiProtocolP2PManager
import com.icegood.findmeinwood.transport.lora.BleNodeLink
import com.icegood.findmeinwood.transport.lora.DeviceView
import com.icegood.findmeinwood.transport.lora.NodeControl
import com.icegood.findmeinwood.transport.lora.NodeRadio
import com.icegood.findmeinwood.transport.lora.NodeSetting
import com.icegood.findmeinwood.transport.lora.UsbSerialLink
import com.icegood.findmeinwood.core.session.GnssSource
import com.icegood.findmeinwood.transport.api.SendResult
import com.icegood.findmeinwood.feature.map.MapScreen
import com.icegood.findmeinwood.transport.share.ShareTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class MainActivity : ComponentActivity() {
    /**
     * Runtime permissions are requested per OS level: the BLUETOOTH_* / NEARBY_WIFI_DEVICES
     * names only exist from API 31/33, and asking for an unknown permission makes
     * checkSelfPermission report "denied" forever (which silently blocked Start on API 29).
     */
    private val permissions = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        if (Build.VERSION.SDK_INT < 31) {
            add(Manifest.permission.BLUETOOTH)
            add(Manifest.permission.BLUETOOTH_ADMIN)
        }
    }
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (granted()) SessionService.resume(this)
            offerHomeScreenIcon()
        }
    /** SMS rung (LNP/3): send + receive, and phone state for the satellite note in the log. */
    private val smsPermissions = arrayOf(
        Manifest.permission.SEND_SMS,
        Manifest.permission.RECEIVE_SMS,
        Manifest.permission.READ_PHONE_STATE,
    )
    private val smsPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    private val shareTransport by lazy { ShareTransport(this) }
    private val authManager by lazy { AuthManager(this) }

    /** FR-2.6: an invite QR code opened with the phone's camera app, waiting to be joined. */
    private var pendingInvite by mutableStateOf<JoinInvite?>(null)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        takeInvite(intent)
    }

    private fun takeInvite(intent: android.content.Intent?) {
        if (intent?.action == android.content.Intent.ACTION_VIEW) {
            JoinInvite.parse(intent.dataString)?.let { pendingInvite = it }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) takeInvite(intent)
        // Only when something is missing: an (even instantly answered) permission request
        // puts a transparent screen on top that swallowed the first tap after every launch.
        if (!granted()) {
            permissionLauncher.launch(permissions.toTypedArray())
        } else {
            // The network left active before an update or a force stop runs again by itself.
            SessionService.resume(this)
            offerHomeScreenIcon()
        }
        MemberNames.load(this)
        setContent {
            var themeMode by remember { mutableStateOf(Prefs.themeMode(this@MainActivity)) }
            val darkTheme = when (themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            // The window chrome (status/nav bar icons + launch background) follows the
            // explicit choice too, otherwise it would keep tracking the system setting.
            LaunchedEffect(darkTheme) {
                val w = window
                w.setBackgroundDrawable(
                    android.graphics.drawable.ColorDrawable(
                        if (darkTheme) 0xFF1A1A1A.toInt() else android.graphics.Color.WHITE,
                    ),
                )
                WindowCompat.getInsetsController(w, w.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }
            MaterialTheme(
                colorScheme = if (darkTheme) darkColorScheme() else lightColorScheme(),
            ) {
                var currentUser by remember { mutableStateOf<UserProfile?>(null) }
                // Signed in = a saved uid. While its profile loads from the encrypted DB the
                // screen stays empty: drawing Sign In meanwhile flashed it on every launch.
                var loading by remember { mutableStateOf(Prefs.currentUid(this@MainActivity) != null) }
                LaunchedEffect(Unit) {
                    authManager.setCurrentUserId(Prefs.currentUid(this@MainActivity))
                    currentUser = authManager.getCurrentUser()
                    Prefs.setCurrentDisplayName(this@MainActivity, currentUser?.displayName)
                    loading = false
                }
                if (loading) {
                    Surface(Modifier.fillMaxSize()) {}
                } else if (currentUser == null) {
                    AuthScreen(
                        onAuthenticated = {
                            Prefs.setCurrentUid(this@MainActivity, it.uid)
                            Prefs.setCurrentDisplayName(this@MainActivity, it.displayName)
                            currentUser = it
                        },
                        authManager = authManager,
                    )
                } else {
                    MainApp(
                        user = currentUser!!,
                        onLogout = {
                            Prefs.setCurrentUid(this@MainActivity, null)
                            Prefs.setCurrentDisplayName(this@MainActivity, null)
                            currentUser = null
                        },
                        themeMode = themeMode,
                        onThemeModeChange = {
                            Prefs.setThemeMode(this@MainActivity, it)
                            themeMode = it
                        },
                        darkTheme = darkTheme,
                    )
                }
            }
        }
    }

    private fun smsPermitted() = smsPermissions.take(2).all {
        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    @Composable
    private fun MainApp(
        user: UserProfile,
        onLogout: () -> Unit,
        themeMode: ThemeMode,
        onThemeModeChange: (ThemeMode) -> Unit,
        darkTheme: Boolean,
    ) {
        var tab by remember { mutableStateOf("networks") }
        LaunchedEffect(pendingInvite) { if (pendingInvite != null) tab = "networks" }
        var mapLayer by remember {
            mutableStateOf(
                com.icegood.findmeinwood.feature.map.MapLayer(
                    Prefs.mapProvider(this@MainActivity)?.let { TileProvider.byId(it) }
                        ?: com.icegood.findmeinwood.feature.map.MapLayer.DEFAULT.provider,
                    Prefs.mapOffline(this@MainActivity),
                ),
            )
        }
        // Each provider's own options (key, token…), stored per provider and parameter.
        var tileOptions by remember {
            mutableStateOf(
                TileProvider.entries.associateWith { p ->
                    p.options.associate { it.param to Prefs.tileOption(this@MainActivity, p.id, it.param) }
                        .filterValues { it.isNotEmpty() }
                },
            )
        }
        var openChat by remember { mutableStateOf<String?>(null) }
        // The member being searched for: shared by the map and the peer list, kept across tabs.
        var findTarget by remember { mutableStateOf<com.icegood.findmeinwood.core.model.MemberId?>(null) }
        val profile by SessionBus.profile.collectAsState()
        val running by SessionBus.sessionRunning.collectAsState()
        val scope = rememberCoroutineScope()
        val chatRepo = remember { mutableStateOf<ChatRepository?>(null) }
        // Members as shown: their announced names, overridden by labels given on this phone.
        val namedPeers = remember {
            kotlinx.coroutines.flow.combine(SessionBus.peers, MemberNames.labels) { p, l -> MemberNaming.apply(p, l) }
                .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyMap())
        }

        LaunchedEffect(profile) {
            // Always drop the repo bound to the previous manager first: on Restart the
            // profile can go old -> new without an observed null, and the old repo would
            // keep sending into a stopped session.
            chatRepo.value = null
            val p = profile
            if (p == null) {
                findTarget = null // session over: that member is no longer tracked
                return@LaunchedEffect
            }
            // The service may still be starting: without retrying here the inbox is
            // never wired and every incoming chat message is dropped for the session.
            var manager = SessionService.activeManager
            while (manager == null) {
                delay(500)
                manager = SessionService.activeManager
            }
            val repo = ChatRepository(
                this@MainActivity, manager, p.myMemberId, scope,
                Prefs.currentDisplayName(this@MainActivity) ?: user.displayName,
                network = p.networkId.bytes.joinToString("") { "%02x".format(it) },
            )
            chatRepo.value = repo
            // Collected inside the effect so it is cancelled with it; SessionBus.clear()
            // swaps the flow, so a collector outliving the session would hear nothing.
            SessionBus.incomingPayloads.collect { (payload, sender) ->
                repo.handleIncomingPayload(payload, sender)
            }
        }

        Scaffold(bottomBar = {
            // A scrollable row instead of NavigationBar: six tabs no longer squeeze into
            // ~60dp each, so long labels ("Налаштування") stay full size and swipe sideways.
            val decide = com.icegood.findmeinwood.feature.map.needsLinkDecision(namedPeers.collectAsState().value.values)
            val tabs = listOf(
                "map" to stringResource(R.string.tab_map),
                "networks" to stringResource(R.string.tab_networks),
                "chat" to stringResource(R.string.tab_chat),
                // "!" while a member waits for this user to allow a link: nothing connects before.
                "peers" to (if (decide) "! " else "") + stringResource(R.string.tab_peers),
                "discover" to stringResource(R.string.tab_discover),
                "settings" to stringResource(R.string.tab_settings),
            )
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                @OptIn(ExperimentalMaterial3Api::class)
                PrimaryScrollableTabRow(
                    selectedTabIndex = tabs.indexOfFirst { it.first == tab }.coerceAtLeast(0),
                    modifier = Modifier.navigationBarsPadding(),
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    edgePadding = 0.dp,
                ) {
                    tabs.forEach { (id, label) ->
                        Tab(
                            selected = tab == id,
                            onClick = { tab = id },
                            modifier = Modifier.heightIn(min = 56.dp),
                            text = { Text(label, maxLines = 1, softWrap = false) },
                        )
                    }
                }
            }
        }) { pad ->
            Box(Modifier.padding(pad)) {
                val repo = chatRepo.value
                when {
                    tab == "chat" && openChat != null && repo != null && running -> {
                        ChatScreen(openChat!!, repo, onBack = { openChat = null })
                    }
                    tab == "chat" && repo != null && running -> {
                        ChatListScreen(repo, onSelectChannel = { openChat = it })
                    }
                    tab == "chat" -> ChatListPlaceholder()
                    tab == "map" -> MapScreen(
                        profile = SessionBus.profile,
                        peers = namedPeers,
                        isDarkTheme = darkTheme,
                        layer = mapLayer,
                        tileOptions = tileOptions,
                        onLayerChange = {
                            Prefs.setMapLayer(this@MainActivity, it.provider.id, it.offline)
                            mapLayer = it
                        },
                        onTileOptions = { p, values ->
                            p.options.forEach { Prefs.setTileOption(this@MainActivity, p.id, it.param, values[it.param]) }
                            tileOptions = tileOptions + (p to values)
                        },
                        findTarget = findTarget,
                        onFindTargetChange = { findTarget = it },
                    )
                    tab == "peers" -> com.icegood.findmeinwood.feature.map.PeerList(
                        namedPeers,
                        onRename = { id, name -> MemberNames.rename(this@MainActivity, id, name) },
                        onSelectLink = { id, t -> SessionService.activeManager?.selectLink(id, t) },
                        onAllowLink = { id, t, on -> SessionService.activeManager?.allowLink(id, t, on) },
                        onPickHost = { id, me -> SessionService.activeManager?.pickWifiDirectHost(id, me) },
                        linkStatuses = SessionBus.linkStatuses.collectAsState().value,
                        devicePicks = SessionBus.devicePicks.collectAsState().value.let { picks ->
                            { id, t -> DevicePicks.of(picks, id, t) }
                        },
                        onPickDevice = { id, t, key -> SessionService.pickDevice(this@MainActivity, id, t, key) },
                        onLinkFix = { fix ->
                            when (fix) {
                                com.icegood.findmeinwood.core.model.LinkFix.TURN_ON_BLUETOOTH ->
                                    openRadioControl(this@MainActivity, Radio.BLUETOOTH, on = false)
                                com.icegood.findmeinwood.core.model.LinkFix.TURN_ON_WIFI ->
                                    openRadioControl(this@MainActivity, Radio.WIFI, on = false)
                                com.icegood.findmeinwood.core.model.LinkFix.TURN_ON_LOCATION ->
                                    openRadioControl(this@MainActivity, Radio.LOCATION, on = false)
                                com.icegood.findmeinwood.core.model.LinkFix.SET_PHONE_NUMBER -> tab = "settings"
                                com.icegood.findmeinwood.core.model.LinkFix.ALLOW_SMS -> smsPermissionLauncher.launch(smsPermissions)
                            }
                        },
                        emptyText = if (profile == null) {
                            stringResource(R.string.peers_no_network)
                        } else {
                            stringResource(R.string.peers_none_heard, profile?.name.orEmpty())
                        },
                        findTarget = findTarget,
                        onFind = { id ->
                            findTarget = id
                            if (id != null) tab = "map" // go straight to the arrow
                        },
                    )
                    tab == "discover" -> DiscoverScreen(
                        context = this@MainActivity,
                        onListen = { if (granted()) SessionService.listen(this@MainActivity) else requestRadioPermissions() },
                        onStart = { p -> if (granted()) SessionService.start(this@MainActivity, p) else requestRadioPermissions() },
                    )
                    tab == "settings" -> SettingsScreen(
                        themeMode = themeMode,
                        onThemeModeChange = onThemeModeChange,
                    )
                    tab == "members" -> MembersScreen(onBack = { tab = "networks" })
                    else -> NetworksScreen(onDiscover = { tab = "discover" }, onMembers = { tab = "members" })
                }
            }
        }
    }

    @Composable
    private fun ChatListPlaceholder() {
        val running by SessionBus.sessionRunning.collectAsState()
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.tab_chat), style = MaterialTheme.typography.headlineSmall)
            Text(
                if (running && !SessionBus.listening.collectAsState().value) {
                    stringResource(R.string.chat_opening)
                } else {
                    stringResource(R.string.chat_placeholder)
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun NetworksScreen(onDiscover: () -> Unit, onMembers: () -> Unit) {
        var profiles by remember { mutableStateOf(ProfileStore.load(this)) }
        var showCreate by remember { mutableStateOf(false) }
        var showJoin by remember { mutableStateOf(false) }
        /** Network whose password is being shown for sharing. */
        var sharing by remember { mutableStateOf<StoredProfile?>(null) }
        var deleting by remember { mutableStateOf<StoredProfile?>(null) }
        /** Bumped to re-read the "unverified" flags after the user confirms a code. */
        var verifyTick by remember { mutableStateOf(0) }
        val current by SessionBus.profile.collectAsState()
        val runningId = current?.networkId?.bytes?.joinToString("") { "%02x".format(it) }
        var createError by remember { mutableStateOf<String?>(null) }
        val snackbar = remember { SnackbarHostState() }
        val uiScope = rememberCoroutineScope()
        val lastWire by SessionBus.lastWireFrame.collectAsState()
        val listening by SessionBus.listening.collectAsState()
        val radios by SessionBus.radioStates.collectAsState()
        val findableUntil by SessionBus.findableUntil.collectAsState()
        val book by SessionBus.book.collectAsState()
        /** Bumped to re-read the per-network "sharing paused" flag after a toggle. */
        var pausedTick by remember { mutableStateOf(0) }
        // Ticks so "findable: N min left" counts down and ends by itself.
        var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
        LaunchedEffect(findableUntil) {
            while (true) { nowMs = System.currentTimeMillis(); kotlinx.coroutines.delay(10_000) }
        }

        Scaffold(
            topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { pad ->
            Column(
                Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = { showCreate = true; createError = null },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.create_network)) }
                OutlinedButton(
                    onClick = { showJoin = true; createError = null },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.join_by_password)) }
                OutlinedButton(
                    onClick = onDiscover,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.find_networks_nearby)) }
                createError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    profiles.forEach { p ->
                        val isRunning = runningId == p.networkIdHex
                        val code = if (verifyTick >= 0) Prefs.unverifiedCode(this@MainActivity, p.networkIdHex) else null
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(p.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    stringResource(if (isRunning) R.string.net_active else R.string.net_not_active),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (isRunning) {
                                    val paused = pausedTick >= 0 && Prefs.sharingPaused(this@MainActivity, p.networkIdHex)
                                    SwitchRow(
                                        title = stringResource(R.string.share_my_position),
                                        hint = stringResource(if (paused) R.string.position_paused else R.string.position_shared),
                                        checked = !paused,
                                        onCheckedChange = { share ->
                                            DebugLog.d { FeatureSwitches.tapLog(FeatureSwitches.SHARE_POSITION, share) }
                                            SessionService.setSharingPaused(this@MainActivity, p.networkIdHex, !share)
                                            pausedTick++
                                        },
                                    )
                                }
                                // The master learns at once when radios stop new people from finding it.
                                val blocked = isRunning && book?.iAmMaster == true &&
                                    nowMs >= 0 && DiscoveryBlockers(this@MainActivity, finding = false)
                                // Discovery only: the network keeps running for its members either way.
                                if (isRunning && book?.iAmMaster == true) SwitchRow(
                                    title = stringResource(R.string.discoverable),
                                    hint = UiText.findable(this@MainActivity, findableUntil, nowMs),
                                    checked = FeatureSwitches.discoverable(findableUntil, nowMs),
                                    enabled = FeatureSwitches.discoverableEnabled(
                                        on = FeatureSwitches.discoverable(findableUntil, nowMs),
                                        blocked = blocked,
                                    ),
                                    onCheckedChange = { on ->
                                        DebugLog.d { FeatureSwitches.tapLog(FeatureSwitches.DISCOVERABLE, on) }
                                        SessionBus.setFindable(on)
                                    },
                                ) else if (isRunning) Text(
                                    stringResource(R.string.only_master_lets_in),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (code != null) {
                                    Text(
                                        stringResource(R.string.joined_without_password, code),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    TextButton(onClick = {
                                        Prefs.setUnverifiedCode(this@MainActivity, p.networkIdHex, null)
                                        verifyTick++
                                    }) { Text(stringResource(R.string.codes_matched)) }
                                }
                                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (isRunning) {
                                        if (book?.iAmMaster == true) {
                                            OutlinedButton(onClick = { sharing = p; SessionBus.setFindable(true) }) { Text(stringResource(R.string.invite)) }
                                        }
                                        OutlinedButton(onClick = onMembers) { Text(stringResource(R.string.members)) }
                                    } else {
                                        Button(onClick = {
                                            if (!granted()) { requestRadioPermissions(); return@Button }
                                            SessionService.start(this@MainActivity, p)
                                        }) { Text(stringResource(R.string.use_this_network)) }
                                    }
                                    TextButton(onClick = { deleting = p }) { Text(stringResource(R.string.delete)) }
                                }
                            }
                        }
                    }
                }
                if (runningId != null) OutlinedButton(
                    onClick = {
                        val wire = SessionBus.lastWireFrame.value
                        uiScope.launch {
                            val r = wire?.let { shareTransport.shareBeacon(it) }
                            snackbar.showSnackbar(
                                when (r) {
                                    is SendResult.HandedToUser -> getString(R.string.beacon_shared)
                                    is SendResult.Sent -> getString(R.string.beacon_shared)
                                    else -> getString(R.string.beacon_none)
                                }
                            )
                        }
                    },
                    enabled = lastWire != null && runningId != null,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.send_position_messenger)) }
                if (runningId == null) Text(
                    when {
                        listening -> stringResource(R.string.looking_see_discover)
                        profiles.isEmpty() -> stringResource(R.string.no_networks_yet)
                        else -> stringResource(R.string.no_network_active)
                    },
                    style = MaterialTheme.typography.labelMedium,
                )
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.radios), style = MaterialTheme.typography.titleSmall)
                        RadioSwitches()
                        UiText.radios(this@MainActivity, radios).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }

        if (showCreate) {
            CreateDialog(
                error = createError,
                onDismiss = { showCreate = false; createError = null },
                onCreate = { name, passphrase ->
                    when (val r = ProfileStore.create(name, passphrase)) {
                        is CreateResult.Ok -> {
                            ProfileStore.add(this, r.profile)
                            Prefs.setSecretFor(this, r.profile.networkIdHex, r.password)
                            profiles = ProfileStore.load(this)
                            showCreate = false
                            createError = null
                            sharing = r.profile
                            // New and nothing else running: start it, so it can be found
                            // as the invite says (a running network is never switched away).
                            if (runningId == null && granted()) SessionService.start(this, r.profile)
                        }
                        is CreateResult.Error -> createError = r.text(this)
                    }
                },
            )
        }
        if (showJoin || pendingInvite != null) {
            PasswordDialog(
                title = stringResource(R.string.join_by_password),
                askName = true,
                initial = pendingInvite,
                onDismiss = { showJoin = false; pendingInvite = null },
                onJoin = { null },
                onJoinNamed = { name, password ->
                    // If the network is around, take its real name and catch a mistyped password.
                    val heard = SessionBus.discovered.value
                        .firstOrNull { it.networkId == ProfileStore.networkIdOf(password) }
                    when (val r = ProfileStore.join(heard?.name ?: name, password)) {
                        is JoinResult.Ok -> {
                            ProfileStore.add(this, r.profile)
                            Prefs.setSecretFor(this, r.profile.networkIdHex, password)
                            profiles = ProfileStore.load(this)
                            showJoin = false
                            pendingInvite = null
                            createError = null
                            null
                        }
                        is JoinResult.Error -> r.text(this)
                    }
                },
            )
        }
        deleting?.let { p ->
            AlertDialog(
                onDismissRequest = { deleting = null },
                title = { Text(stringResource(R.string.delete_named, p.name)) },
                text = {
                    Text(stringResource(R.string.delete_explain))
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (runningId == p.networkIdHex) SessionService.stop(this@MainActivity)
                        runBlocking { ProfileStore.remove(this@MainActivity, p.networkIdHex) }
                        Prefs.setSecretFor(this@MainActivity, p.networkIdHex, null)
                        // Its chat goes with it: a network made again later starts empty.
                        com.icegood.findmeinwood.core.chat.ChatRepository.deleteNetwork(this@MainActivity, p.networkIdHex)
                        MemberBookStore.delete(
                            this@MainActivity,
                            com.icegood.findmeinwood.core.model.NetworkId(p.networkIdHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()),
                        )
                        profiles = ProfileStore.load(this@MainActivity)
                        deleting = null
                    }) { Text(stringResource(R.string.delete)) }
                },
                dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
            )
        }
        sharing?.let { p ->
            InviteDialog(p, Prefs.secretFor(this, p.networkIdHex)) { sharing = null }
        }
    }

    /**
     * The "Radios" card body: Wi-Fi, Bluetooth and Location as switch rows that always show
     * the system state, re-polled every 3 s since the user flips them in system UI. A tap opens
     * the system control; the row follows once the radio really changes. A radio that is off
     * is the usual reason nobody is found, so it shows in error colour, with an explanation
     * for Wi-Fi and Location.
     */
    @Composable
    private fun RadioSwitches() {
        var tick by remember { mutableStateOf(0) }
        LaunchedEffect(Unit) { while (true) { delay(3_000); tick++ } }
        val rows = if (tick >= 0) RadioToggles.rows(RadioScreen.NETWORKS) { radioOn(this, it) } else emptyList()
        RadioSwitchRows(this, rows, withHints = true)
    }

    /** Shows a network's password, to read out or send to someone who should join. */
    @Composable
    private fun InviteDialog(p: StoredProfile, password: String?, onDismiss: () -> Unit) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.invite_to, p.name)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (password == null) {
                        Text(stringResource(R.string.no_password_here))
                    } else {
                        val qr = remember(p.name, password) {
                            qrBitmap(JoinInvite(p.name, password).toUri(), 600).asImageBitmap()
                        }
                        androidx.compose.foundation.Image(
                            qr, contentDescription = stringResource(R.string.invite_qr),
                            modifier = Modifier.size(220.dp).align(Alignment.CenterHorizontally),
                        )
                        Text(stringResource(R.string.password), style = MaterialTheme.typography.labelMedium)
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(password, style = MaterialTheme.typography.titleLarge)
                        }
                        Text(
                            stringResource(R.string.invite_explain, p.name),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                if (password != null) Row {
                    TextButton(onClick = {
                        val clip = android.content.ClipData.newPlainText(getString(R.string.password), password)
                        // Android 13+: keep the password out of the clipboard preview.
                        clip.description.extras = android.os.PersistableBundle().apply {
                            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                        getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(clip)
                        // Android 13+ confirms a copy itself; older versions show nothing.
                        if (Build.VERSION.SDK_INT < 33) {
                            android.widget.Toast.makeText(this@MainActivity, getString(R.string.password_copied), android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }) { Text(stringResource(R.string.copy)) }
                    TextButton(onClick = {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(
                                android.content.Intent.EXTRA_TEXT,
                                getString(R.string.share_password_text, p.name, password),
                            )
                        startActivity(android.content.Intent.createChooser(send, getString(R.string.send_password_with)))
                    }) { Text(stringResource(R.string.send_via_app)) }
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        )
    }

    @Composable
    private fun themeName(mode: ThemeMode) = stringResource(
        when (mode) {
            ThemeMode.SYSTEM -> R.string.theme_system
            ThemeMode.LIGHT -> R.string.theme_light
            ThemeMode.DARK -> R.string.theme_dark
        },
    )

    /** Dedicated settings screen: theme, offline maps and device/beacon options. */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SettingsScreen(
        themeMode: ThemeMode,
        onThemeModeChange: (ThemeMode) -> Unit,
    ) {
        var showNodePicker by remember { mutableStateOf(false) }
        var intervalMs by remember { mutableLongStateOf(Prefs.intervalMs(this@MainActivity)) }
        var intervalInput by remember { mutableStateOf((Prefs.intervalMs(this@MainActivity) / 1000).toString()) }
        var intervalError by remember { mutableStateOf<String?>(null) }
        var p2pOwner by remember { mutableStateOf(Prefs.p2pGroupOwner(this@MainActivity)) }
        var wifiBand by remember { mutableStateOf(Prefs.wifiBand(this@MainActivity)) }
        val snackbar = remember { SnackbarHostState() }
        val uiScope = rememberCoroutineScope()
        val diag by SessionBus.diagnostics.collectAsState()
        val devices by SessionBus.devices.collectAsState()
        var addedDevices by remember { mutableStateOf(Prefs.devices(this@MainActivity)) }

        Scaffold(
            topBar = { TopAppBar(title = { Text(stringResource(R.string.tab_settings)) }) },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { pad ->
            Column(
                Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.theme), style = MaterialTheme.typography.titleSmall)
                        Text(
                            stringResource(R.string.theme_hint),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        SegmentedChoice(
                            name = Choices.THEME,
                            options = ThemeMode.entries,
                            selected = themeMode,
                            label = { themeName(it) },
                            onSelect = onThemeModeChange,
                        )
                    }
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.offline_maps), style = MaterialTheme.typography.titleSmall)
                        var regions by remember { mutableStateOf<List<OfflineRegion>>(emptyList()) }
                        var totalBytes by remember { mutableLongStateOf(0L) }
                        fun refreshRegions() {
                            OfflineRegions.load(this@MainActivity) { r ->
                                regions = r
                                totalBytes = OfflineRegions.cacheSizeBytes(this@MainActivity)
                            }
                        }
                        LaunchedEffect(Unit) { refreshRegions() }
                        // Deleting map data costs a new download: both ways ask first.
                        var deletingRegion by remember { mutableStateOf<OfflineRegion?>(null) }
                        var clearingAll by remember { mutableStateOf(false) }
                        deletingRegion?.let { r ->
                            AlertDialog(
                                onDismissRequest = { deletingRegion = null },
                                title = { Text(stringResource(R.string.delete_named, r.name)) },
                                confirmButton = {
                                    TextButton(onClick = {
                                        deletingRegion = null
                                        OfflineRegions.delete(this@MainActivity, r) {
                                            refreshRegions()
                                            uiScope.launch { snackbar.showSnackbar(getString(R.string.offline_area_deleted)) }
                                        }
                                    }) { Text(stringResource(R.string.delete)) }
                                },
                                dismissButton = { TextButton(onClick = { deletingRegion = null }) { Text(stringResource(R.string.cancel)) } },
                            )
                        }
                        if (clearingAll) AlertDialog(
                            onDismissRequest = { clearingAll = false },
                            title = { Text(stringResource(R.string.clear_all)) },
                            text = {
                                Text(stringResource(R.string.saved_areas, regions.size, "%.1f".format(totalBytes / (1024.0 * 1024.0))))
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    clearingAll = false
                                    OfflineRegions.clear(this@MainActivity) {
                                        refreshRegions()
                                        uiScope.launch { snackbar.showSnackbar(getString(R.string.offline_cleared)) }
                                    }
                                }) { Text(stringResource(R.string.clear_all)) }
                            },
                            dismissButton = { TextButton(onClick = { clearingAll = false }) { Text(stringResource(R.string.cancel)) } },
                        )
                        Text(
                            stringResource(R.string.saved_areas, regions.size, "%.1f".format(totalBytes / (1024.0 * 1024.0))),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            stringResource(R.string.offline_maps_hint),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        regions.forEach { r ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(r.name, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "${TileProvider.byId(r.providerId)?.label ?: r.providerId} · " +
                                            stringResource(R.string.size_mb, "%.1f".format(r.sizeBytes / (1024.0 * 1024.0))) +
                                            if (r.complete) "" else " · " + stringResource(R.string.incomplete),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                VerticalDivider(
                                    modifier = Modifier.height(32.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                                TextButton(onClick = { deletingRegion = r }) { Text(stringResource(R.string.delete), maxLines = 1, softWrap = false) }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            OutlinedButton(
                                onClick = { clearingAll = true },
                                enabled = regions.isNotEmpty(),
                                modifier = Modifier.weight(1f),
                            ) { Text(stringResource(R.string.clear_all), maxLines = 1, softWrap = false) }
                            Button(
                                onClick = { refreshRegions() },
                                modifier = Modifier.weight(1f),
                            ) { Text(stringResource(R.string.refresh), maxLines = 1, softWrap = false) }
                        }
                    }
                }
                SmsLinkCard(snackbar, uiScope)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.lora_node), style = MaterialTheme.typography.titleSmall)
                        if (addedDevices.isEmpty()) {
                            Text(stringResource(R.string.lora_auto), style = MaterialTheme.typography.bodySmall)
                            devices.filter { !it.pinned }.forEach { d -> DeviceRows(d.key, d, onRemove = null) }
                        }
                        addedDevices.forEach { key ->
                            DeviceRows(key, devices.firstOrNull { it.key == key }) {
                                SessionService.removeDevice(this@MainActivity, key)
                                addedDevices = Prefs.devices(this@MainActivity)
                            }
                            HorizontalDivider()
                        }
                        TextButton(onClick = { showNodePicker = true }) { Text(stringResource(R.string.add_device)) }
                    }
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.transport_wifi_direct), style = MaterialTheme.typography.titleSmall)
                        SwitchRow(
                            title = stringResource(R.string.p2p_always_host),
                            hint = stringResource(if (p2pOwner) R.string.p2p_host_hint else R.string.p2p_auto_hint),
                            checked = p2pOwner,
                            onCheckedChange = { host ->
                                DebugLog.d { FeatureSwitches.tapLog(FeatureSwitches.ALWAYS_HOST, host) }
                                p2pOwner = host
                                SessionService.setP2pGroupOwner(this@MainActivity, host)
                            },
                        )
                        // Band of the group this phone hosts; its joiners follow it.
                        Text(
                            stringResource(
                                if (wifiBand == com.icegood.findmeinwood.core.model.WifiBand.GHZ_5) R.string.wd_band_5_hint
                                else R.string.wd_band_24_hint,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        SegmentedChoice(
                            name = Choices.WIFI_BAND,
                            options = com.icegood.findmeinwood.core.model.WifiBand.entries,
                            selected = wifiBand,
                            label = { it.label },
                            onSelect = { band ->
                                wifiBand = band
                                SessionService.setWifiBand(this@MainActivity, band)
                            },
                        )
                    }
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.beacon_interval), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.beacon_interval_hint, (intervalMs / 1000).toInt()),
                            style = MaterialTheme.typography.bodySmall)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = intervalInput,
                                onValueChange = { intervalInput = it; intervalError = null },
                                label = { Text(stringResource(R.string.seconds)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.width(120.dp),
                            )
                            Button(onClick = {
                                val sec = intervalInput.trim().toLongOrNull()
                                if (sec == null || sec * 1000 !in Prefs.MIN_INTERVAL_MS..Prefs.MAX_INTERVAL_MS) {
                                    intervalError = getString(R.string.interval_range, (Prefs.MIN_INTERVAL_MS / 1000).toInt(), (Prefs.MAX_INTERVAL_MS / 1000).toInt())
                                } else {
                                    Prefs.setIntervalMs(this@MainActivity, sec * 1000L)
                                    intervalMs = sec * 1000L
                                    intervalError = null
                                }
                            }) { Text(stringResource(R.string.set)) }
                        }
                        intervalError?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.diagnostics), style = MaterialTheme.typography.titleSmall)
                        Text(
                            stringResource(R.string.diag_counts, diag.sent, diag.received, diag.relayed),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            stringResource(R.string.diag_failures, diag.authFailed, diag.dropped),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                        if (BuildConfig.DEBUG) {
                            SessionService.linkLogFile?.let {
                                Text(stringResource(R.string.log_file, it), style = MaterialTheme.typography.bodySmall)
                            }
                            var showLogs by remember { mutableStateOf(false) }
                            TextButton(onClick = { showLogs = true }) { Text(stringResource(R.string.logs)) }
                            if (showLogs) LogDialog { showLogs = false }
                        }
                    }
                }
            }
        }

        if (showNodePicker) {
            NodePickerDialog(
                onDismiss = { showNodePicker = false },
                onPick = { addr ->
                    SessionService.addDevice(this@MainActivity, addr)
                    addedDevices = Prefs.devices(this@MainActivity)
                    showNodePicker = false
                },
            )
        }
    }

    /**
     * LNP/3 SMS link: the only input is this phone's number. With it (and SMS permitted)
     * SMS is offered to members like any other transport; nothing else to switch on.
     */
    @Composable
    private fun SmsLinkCard(snackbar: SnackbarHostState, uiScope: kotlinx.coroutines.CoroutineScope) {
        var number by remember { mutableStateOf(Prefs.myPhoneNumber(this@MainActivity)) }
        var myName by remember { mutableStateOf(Prefs.myName(this@MainActivity)) }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.your_name), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.your_name_hint), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = myName, onValueChange = { myName = it },
                        placeholder = { Text(Prefs.currentDisplayName(this@MainActivity) ?: stringResource(R.string.name_example)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = {
                        Prefs.setMyName(this@MainActivity, myName)
                        myName = Prefs.myName(this@MainActivity)
                        uiScope.launch { snackbar.showSnackbar(getString(R.string.members_will_see, Prefs.currentDisplayName(this@MainActivity).orEmpty())) }
                    }) { Text(stringResource(R.string.save)) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(stringResource(R.string.phone_number), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.phone_number_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = number, onValueChange = { number = it },
                        placeholder = { Text("+380…") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = {
                        Prefs.setMyPhoneNumber(this@MainActivity, number)
                        number = Prefs.myPhoneNumber(this@MainActivity)
                        if (number.isNotEmpty() && !smsPermitted()) smsPermissionLauncher.launch(smsPermissions)
                        uiScope.launch { snackbar.showSnackbar(getString(if (number.isEmpty()) R.string.number_removed else R.string.saved)) }
                    }) { Text(stringResource(R.string.save)) }
                }
            }
        }
    }

    /** One radio device: its state and, while linked, its radios and settings. */
    @Composable
    private fun DeviceRows(key: String?, d: DeviceView?, onRemove: (() -> Unit)?) {
        val linked = d?.ready == true
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                listOfNotNull(
                    d?.info?.name ?: key?.let { deviceName(it) },
                    stringResource(if (linked) R.string.node_connected else R.string.node_not_connected),
                ).joinToString(" · "),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            onRemove?.let { TextButton(onClick = it) { Text(stringResource(R.string.remove)) } }
        }
        val info = d?.info ?: return
        NodeStatsRows(d.control, info.radios)
        val lastPower = info.settings.lastOrNull { it.key.endsWith("_power") }
        info.settings.forEach {
            NodeSettingRow(d.control, it)
            if (it == lastPower) Text(stringResource(R.string.node_power_hint), style = MaterialTheme.typography.bodySmall)
        }
    }

    /** What the linked device has: each radio with its signal, and the traffic of the last minutes, fresh while on screen. */
    @Composable
    private fun NodeStatsRows(control: NodeControl, radios: List<NodeRadio>) {
        val stats by control.stats.collectAsState()
        LaunchedEffect(control) {
            while (true) {
                control.askStats()
                kotlinx.coroutines.delay(3_000)
            }
        }
        val none = "–"
        val s = stats
        // A device with older firmware does not list its radios, only their signals.
        val all = radios.ifEmpty { s?.signals.orEmpty().map { NodeRadio(it.radio, true, "") } }
        all.forEach { r ->
            Text("${r.name} ${r.detail}".trim(), style = MaterialTheme.typography.titleSmall)
            if (!r.works) {
                Text(
                    stringResource(R.string.radio_broken),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            val signal = s?.signals?.firstOrNull { it.radio == r.name }
            if (r.works && s != null && signal != null) {
                Text(
                    stringResource(R.string.node_signal_now, r.name, signal.now?.toString() ?: none, signal.back?.toString() ?: none),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    stringResource(R.string.node_signal_past, s.minutes, signal.average?.toString() ?: none, signal.lowest?.toString() ?: none),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (s == null) return
        Text(stringResource(R.string.node_traffic, s.minutes, s.received, s.sent), style = MaterialTheme.typography.bodySmall)
    }

    /** One setting of the linked node, as the node describes it; shows what the node confirmed. */
    @Composable
    private fun NodeSettingRow(control: NodeControl, s: NodeSetting) {
        var value by remember(control, s) { mutableFloatStateOf(s.value.toFloat()) }
        val name = when (s.key) {
            "lora_power" -> stringResource(R.string.node_lora_power)
            "wifi_power" -> stringResource(R.string.node_wifi_power)
            "window" -> stringResource(R.string.node_window)
            "page_time" -> stringResource(R.string.node_page_time)
            else -> s.key // a newer node's setting this app has no text for
        }
        val unit = when (s.unit) {
            "min" -> stringResource(R.string.unit_min)
            "s" -> stringResource(R.string.unit_s)
            else -> s.unit // dBm is the same everywhere
        }
        Text("$name: ${Math.round(value)} $unit", style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = value,
            onValueChange = { value = it },
            onValueChangeFinished = { control.set(s.key, Math.round(value)) },
            valueRange = s.min.toFloat()..s.max.toFloat(),
            steps = (s.max - s.min - 1).coerceAtLeast(0),
            modifier = Modifier.semantics { contentDescription = name },
        )
    }

    /** Android asks the user once per plugged-in device; the link opens as soon as they agree. */
    private fun askUsbPermission(device: android.hardware.usb.UsbDevice) {
        val manager = getSystemService(android.hardware.usb.UsbManager::class.java)
        if (manager.hasPermission(device)) return
        val answer = android.content.Intent("$packageName.USB_PERMISSION").setPackage(packageName)
        manager.requestPermission(
            device,
            // Mutable: the system adds the answer to it.
            android.app.PendingIntent.getBroadcast(
                this, 0, answer,
                if (android.os.Build.VERSION.SDK_INT >= 31) android.app.PendingIntent.FLAG_MUTABLE else 0,
            ),
        )
    }

    @Composable
    private fun deviceName(key: String): String =
        if (key == UsbSerialLink.PINNED) stringResource(R.string.node_usb) else Prefs.deviceName(this, key) ?: key

    /** Devices in reach, each with the radios it says it has. */
    @Composable
    private fun NodePickerDialog(onDismiss: () -> Unit, onPick: (String) -> Unit) {
        var nodes by remember { mutableStateOf(listOf<BleNodeLink.ScannedNode>()) }
        LaunchedEffect(Unit) {
            val link = BleNodeLink(this@MainActivity)
            while (true) {
                link.scan(15_000) /* Android allows five scan starts in 30 s */.collect { n -> nodes = nodes.filter { it.address != n.address } + n }
                kotlinx.coroutines.delay(1_000)
            }
        }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.choose_node)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val usb = remember { UsbSerialLink.device(this@MainActivity) }
                    if (usb != null) {
                        TextButton(onClick = { askUsbPermission(usb); onPick(UsbSerialLink.PINNED) }) {
                            Text(stringResource(R.string.node_usb))
                        }
                    }
                    nodes.sortedBy { it.name ?: it.address }.forEach { n ->
                        TextButton(onClick = { onPick(n.address) }) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(n.name ?: n.address)
                                if (n.radios.isNotEmpty()) {
                                    Text(n.radios.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    Text(stringResource(R.string.scanning_nodes), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.node_hidden_hint), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        )
    }

    @Composable
    private fun CreateDialog(error: String?, onDismiss: () -> Unit, onCreate: (String, String) -> Unit) {
        var name by remember { mutableStateOf("") }
        var pass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.create_network)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it },
                        label = { Text(stringResource(R.string.network_name)) }, singleLine = true,
                    )
                    OutlinedTextField(
                        value = pass, onValueChange = { pass = it },
                        label = { Text(stringResource(R.string.password_or_generate)) }, singleLine = true,
                        // No suggestions or autocorrect: keyboards otherwise mangle and remember passwords.
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(autoCorrectEnabled = false, keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
                    )
                    // Shown here: behind the dialog nobody would see why Create did nothing.
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = name.length in 1..64,
                    onClick = { onCreate(name.trim(), pass) },
                ) { Text(stringResource(R.string.create)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        )
    }

    /**
     * FR-12.3: an APK installed by hand lands only in the app drawer (launchers add Play Store
     * installs to the home screen by themselves), so the first launch offers Android's own
     * "Add to Home screen" once. Launchers that put every app on the home screen anyway
     * (Huawei, Honor) are not asked, or the icon would appear twice.
     */
    private fun offerHomeScreenIcon() {
        if (Prefs.homeIconOffered(this)) return
        Prefs.setHomeIconOffered(this)
        val launcher = packageManager.resolveActivity(
            android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName.orEmpty()
        if (!homeScreenNeedsOffer(launcher)) return
        if (!androidx.core.content.pm.ShortcutManagerCompat.isRequestPinShortcutSupported(this)) return
        val shortcut = androidx.core.content.pm.ShortcutInfoCompat.Builder(this, "home")
            .setShortLabel(getString(R.string.app_name))
            .setIcon(androidx.core.graphics.drawable.IconCompat.createWithResource(this, R.mipmap.ic_launcher))
            .setIntent(
                android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                    .setClass(this, MainActivity::class.java),
            )
            .build()
        runCatching { androidx.core.content.pm.ShortcutManagerCompat.requestPinShortcut(this, shortcut, null) }
    }

    private fun requestRadioPermissions() = permissionLauncher.launch(permissions.toTypedArray())

    private fun granted(): Boolean = permissions.all {
        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }
}
