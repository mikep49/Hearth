package dev.hearth.casaos.ui.dashboard

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DashboardCustomize
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.hearth.casaos.data.AppAction
import dev.hearth.casaos.data.AppState
import dev.hearth.casaos.data.AppUsage
import dev.hearth.casaos.data.AppUsageSource
import dev.hearth.casaos.data.CasaClient
import dev.hearth.casaos.data.CasaException
import dev.hearth.casaos.data.ContainerUsage
import dev.hearth.casaos.data.DiskStats
import dev.hearth.casaos.data.Drive
import dev.hearth.casaos.data.HomeLayout
import dev.hearth.casaos.data.HomeSize
import dev.hearth.casaos.data.HomeWidget
import dev.hearth.casaos.data.InstalledApp
import dev.hearth.casaos.data.ServerRoute
import dev.hearth.casaos.data.SshUnavailable
import dev.hearth.casaos.data.groupUsage
import dev.hearth.casaos.data.shortcutApps
import dev.hearth.casaos.data.webUrl
import dev.hearth.casaos.data.homeSections
import dev.hearth.casaos.data.SystemStats
import dev.hearth.casaos.ui.components.CardPadding
import dev.hearth.casaos.ui.components.CardRadius
import dev.hearth.casaos.ui.components.Chevron
import dev.hearth.casaos.ui.components.EmptyState
import dev.hearth.casaos.ui.components.HearthCard
import dev.hearth.casaos.ui.components.ListRow
import dev.hearth.casaos.ui.components.ScreenHeader
import dev.hearth.casaos.ui.components.ReadableWidth
import dev.hearth.casaos.ui.components.RingGauge
import dev.hearth.casaos.ui.components.SectionLabel
import dev.hearth.casaos.ui.components.Sparkline
import dev.hearth.casaos.ui.components.formatBytes
import dev.hearth.casaos.ui.components.formatRate
import dev.hearth.casaos.ui.components.readableWidth
import dev.hearth.casaos.ui.theme.hearth
import java.util.Calendar
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val POLL_MS = 2_500L

/**
 * The longest wait between tries while the server doesn't answer. Each try can take the whole connect timeout, so
 * trying every [POLL_MS] kept the radio busy all the time on a tablet left on Home with the server off.
 */
internal const val OFFLINE_POLL_MS = 15_000L

/**
 * How long to wait before reading the server again after [failures] failed tries in a row. One failure keeps the
 * usual pace, since a single dropped request is common; after that the wait doubles up to [OFFLINE_POLL_MS].
 */
internal fun serverPollDelayMs(failures: Int): Long =
    if (failures <= 1) POLL_MS
    else (POLL_MS shl minOf(failures - 1, 3)).coerceAtMost(OFFLINE_POLL_MS)

/** How many processor readings are kept: five minutes' worth, which the Task manager shows in full. */
internal const val CPU_HISTORY = 120

/** How many readings the graphs on Home show: the last two minutes. */
internal const val HOME_HISTORY = 48
private const val APPS_POLL_MS = 3_000L
private const val APPS_LIST_MS = 60_000L
/**
 * Each reading makes CasaOS run smartctl on every drive, which wakes a sleeping hard drive. Read every minute,
 * as they once were, they never spun down while a wall tablet kept Home on screen. Health and free space change slowly.
 */
internal const val DRIVES_POLL_MS = 30 * 60_000L
/** After a reading fails, which gave nothing to show, the next try comes sooner. */
internal const val DRIVES_RETRY_MS = 60_000L
/** Apps start and stop now and then, and the App shortcuts widget only greys out the stopped ones. */
private const val SHORTCUTS_POLL_MS = 10_000L

data class DashboardState(
    val stats: SystemStats? = null,
    val cpuHistory: List<Float> = emptyList(),
    val rxHistory: List<Float> = emptyList(),
    val txHistory: List<Float> = emptyList(),
    val rxRate: Long = 0,
    val txRate: Long = 0,
    val error: String? = null,
    val apps: AppsUsageState = AppsUsageState.Loading,
    /** Null until the first reading, and on servers without the disks API. */
    val drives: List<Drive>? = null,
    /** The server's apps, for the App shortcuts widget, which is the only time they're read. Null until then. */
    val installed: List<InstalledApp>? = null,
    /** Apps started from the App shortcuts widget that haven't finished starting. */
    val starting: Set<String> = emptySet(),
    /** Home was pulled down and the drives are being read again. */
    val refreshing: Boolean = false,
)

/** The last time the drives were read, or tried: [atMs] is 0 before the first. */
internal data class DrivesRead(val atMs: Long = 0, val failed: Boolean = false)

/** How long until the drives are next read: straight away the first time, sooner after a failed try. */
internal fun DrivesRead.dueInMs(nowMs: Long): Long =
    if (atMs == 0L) 0 else (atMs + (if (failed) DRIVES_RETRY_MS else DRIVES_POLL_MS) - nowMs).coerceAtLeast(0)

/** The Task manager's list of apps, which comes over SSH and so can be unavailable while the server totals still work. */
sealed interface AppsUsageState {
    data object Loading : AppsUsageState

    /** [needsSignIn]: the Terminal tab can fix it by saving an SSH sign-in. */
    data class Unavailable(val message: String, val needsSignIn: Boolean) : AppsUsageState

    /** [error] is set when the latest reading failed and [apps] is the last good one. */
    data class Ready(val apps: List<AppUsage>, val error: String? = null) : AppsUsageState
}

/** A failed reading keeps the last list on screen; with nothing to show, it replaces it. */
internal fun AppsUsageState.failed(e: SshUnavailable): AppsUsageState =
    if (this is AppsUsageState.Ready && !e.needsSignIn) copy(error = e.message)
    else AppsUsageState.Unavailable(e.message.orEmpty(), e.needsSignIn)

internal fun DashboardState.advance(next: SystemStats): DashboardState {
    val prev = stats
    var rx = 0L
    var tx = 0L
    if (prev != null) {
        val dt = (next.sampledAtMs - prev.sampledAtMs) / 1000.0
        if (dt > 0) {
            // Counters can reset (interface restart); clamp so the graph never dips negative.
            rx = ((next.netRxBytes - prev.netRxBytes) / dt).toLong().coerceAtLeast(0)
            tx = ((next.netTxBytes - prev.netTxBytes) / dt).toLong().coerceAtLeast(0)
        }
    }
    fun List<Float>.push(v: Float, keep: Int) = (this + v).takeLast(keep)
    return copy(
        stats = next,
        cpuHistory = cpuHistory.push(next.cpuPercent.toFloat() / 100f, CPU_HISTORY),
        rxHistory = rxHistory.push(rx.toFloat(), HOME_HISTORY),
        txHistory = txHistory.push(tx.toFloat(), HOME_HISTORY),
        rxRate = rx,
        txRate = tx,
        error = null,
    )
}

class DashboardViewModel(
    private val client: CasaClient,
    private val usage: AppUsageSource,
) : ViewModel() {
    private val _state = MutableStateFlow(DashboardState())
    val state: StateFlow<DashboardState> = _state.asStateFlow()

    /** Only the Task manager shows what each app uses, so that's only read while it's open. */
    private val taskManagerOpen = MutableStateFlow(false)

    fun setTaskManagerOpen(open: Boolean) {
        taskManagerOpen.value = open
    }

    /** The server's apps are only read while Home has the App shortcuts widget on it. */
    private val shortcutsShown = MutableStateFlow(false)

    fun setShortcutsShown(shown: Boolean) {
        shortcutsShown.value = shown
    }

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** What went wrong starting an app, for a message at the bottom of the screen. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /**
     * Kept across visits to Home, so switching tabs doesn't read the drives again. Home reads them when the
     * last reading is due, which on the first visit is straight away.
     */
    private val drivesRead = MutableStateFlow(DrivesRead())
    private val drivesLock = Mutex()

    /** Installed apps, for names and icons. Refreshed now and then, and when an unknown app shows up. */
    private var installed: List<InstalledApp>? = null
    private var installedAtMs = 0L

    /** Runs until cancelled; the screen scopes it to the STARTED lifecycle so it stops in the background. */
    suspend fun poll() = coroutineScope {
        launch { pollServer() }
        launch { pollDrives() }
        // Closing the Task manager stops the per-app readings and closes their SSH login.
        launch { taskManagerOpen.collectLatest { open -> if (open) pollApps() } }
        launch { shortcutsShown.collectLatest { shown -> if (shown) pollShortcuts() } }
    }

    private suspend fun pollShortcuts() {
        while (true) {
            readApps()
            delay(SHORTCUTS_POLL_MS)
        }
    }

    /** Reads the server's apps for the App shortcuts widget. A failed reading keeps the last list. */
    private suspend fun readApps() {
        try {
            val apps = client.apps()
            // The Task manager names apps from the same list.
            installed = apps
            installedAtMs = System.currentTimeMillis()
            _state.update { it.copy(installed = apps) }
        } catch (e: CasaException) {
            // The server banner already reports a connection problem.
        }
    }

    /** Starts [app], tapped on the App shortcuts widget while it was stopped. */
    fun start(app: InstalledApp) {
        if (app.id in _state.value.starting) return
        _state.update { it.copy(starting = it.starting + app.id) }
        viewModelScope.launch {
            try {
                client.setAppStatus(app.id, AppAction.Start)
                readApps()
            } catch (e: CasaException) {
                _messages.emit("Couldn't start ${app.name}: ${e.message}")
            } finally {
                _state.update { it.copy(starting = it.starting - app.id) }
            }
        }
    }

    /** Pulling Home down while the server isn't answering tries it again now, rather than after the longer wait. */
    private val retryServer = Channel<Unit>(Channel.CONFLATED)

    private suspend fun pollServer() {
        // Starts at 0 each time Home comes back to the screen, so returning to the app tries at the usual pace.
        var failures = 0
        while (true) {
            failures = try {
                val sample = client.utilization()
                _state.update { it.advance(sample) }
                0
            } catch (e: CasaException) {
                // Keep the last good sample on screen and flag staleness instead of blanking the dashboard.
                _state.update { it.copy(error = e.message) }
                failures + 1
            }
            retryServer.tryReceive() // a pull that came in during this try was answered by it
            withTimeoutOrNull(serverPollDelayMs(failures)) { retryServer.receive() }
        }
    }

    private suspend fun pollDrives() {
        // Starts over with each reading, including one from pulling Home down, so the next comes a full wait later.
        drivesRead.collectLatest { last ->
            delay(last.dueInMs(System.currentTimeMillis()))
            readDrives(System.currentTimeMillis())
        }
    }

    /** Reads the drives, unless a reading that finished after [askedAtMs] already did. */
    private suspend fun readDrives(askedAtMs: Long) = drivesLock.withLock {
        val last = drivesRead.value
        if (!last.failed && last.atMs >= askedAtMs) return@withLock
        val failed = try {
            val drives = client.drives()
            _state.update { it.copy(drives = drives) }
            false
        } catch (e: CasaException) {
            // Keep the last list; the server banner already reports a connection problem.
            true
        }
        drivesRead.value = DrivesRead(System.currentTimeMillis(), failed)
    }

    /**
     * Pulling Home down reads what Home otherwise reads only now and then: the drives, and the apps for App shortcuts.
     * While the server isn't answering, it's also tried again straight away.
     */
    fun refresh() {
        if (_state.value.refreshing) return
        if (_state.value.error != null) retryServer.trySend(Unit)
        val askedAt = System.currentTimeMillis()
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                coroutineScope {
                    launch { readDrives(askedAt) }
                    if (shortcutsShown.value) launch { readApps() }
                }
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }

    private suspend fun pollApps() {
        try {
            while (true) {
                try {
                    val containers = usage.sample()
                    val apps = installedApps(containers)
                    _state.update { it.copy(apps = AppsUsageState.Ready(groupUsage(containers, apps))) }
                } catch (e: SshUnavailable) {
                    _state.update { it.copy(apps = it.apps.failed(e)) }
                }
                // `docker stats` itself takes about two seconds, so this refreshes every five or so.
                delay(APPS_POLL_MS)
            }
        } finally {
            usage.close() // don't hold an SSH login open while nothing shows the list
        }
    }

    private suspend fun installedApps(containers: List<ContainerUsage>): List<InstalledApp> {
        val known = installed
        val now = System.currentTimeMillis()
        val unknown = known != null && containers.any { c -> c.project != null && known.none { it.id == c.project } }
        if (known != null && !unknown && now - installedAtMs < APPS_LIST_MS) return known
        return try {
            client.apps().also { installed = it; installedAtMs = now }
        } catch (e: CasaException) {
            known.orEmpty() // names fall back to container names until the next try
        }
    }
}

/**
 * [route] is how Hearth reaches the server, which picks the icon beside its address. [layout] is what the
 * page shows under that, in order and at what size, as arranged in Customize Home, which [onCustomize] opens.
 * [shortcuts] are the apps chosen for the App shortcuts widget there, null until any are. [onOpenApp] opens a
 * running app's web page, and [onOpenApps] goes to the Apps tab, for the apps that don't fit on the widget.
 * While the server answers through Tailscale, the connection bar calls [onOpenTailscale] instead of [onOpenServers].
 */
@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    username: String,
    serverLabel: String,
    serverBaseUrl: String,
    route: ServerRoute,
    layout: HomeLayout,
    shortcuts: List<String>?,
    snackbar: SnackbarHostState,
    onOpenServers: () -> Unit,
    onOpenTaskManager: () -> Unit,
    onCustomize: () -> Unit,
    onOpenApp: (app: InstalledApp, url: String) -> Unit,
    onOpenApps: () -> Unit,
    onOpenTailscale: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val shortcutsShown = HomeWidget.AppShortcuts in layout.widgets
    LaunchedEffect(viewModel, shortcutsShown) { viewModel.setShortcutsShown(shortcutsShown) }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    HomeContent(
        state, username, serverLabel, route, layout, onOpenServers, onOpenTaskManager, onCustomize,
        shortcuts = state.installed?.let { shortcutApps(it, shortcuts, serverBaseUrl) },
        onShortcut = { app ->
            val url = app.webUrl(serverBaseUrl)
            if (app.state == AppState.Running && url != null) {
                onOpenApp(app, url)
            } else if (app.id !in state.starting) {
                // Opening a stopped app would only show an error page, so it's offered a start instead.
                scope.launch {
                    snackbar.currentSnackbarData?.dismiss()
                    val stopped = app.state == AppState.Stopped
                    val result = snackbar.showSnackbar(
                        if (stopped) "${app.name} is stopped" else "${app.name} isn't running",
                        actionLabel = if (stopped) "Start" else null,
                        withDismissAction = true,
                    )
                    if (result == SnackbarResult.ActionPerformed) viewModel.start(app)
                }
            }
        },
        onMoreShortcuts = onOpenApps,
        onOpenTailscale = onOpenTailscale,
        onRefresh = viewModel::refresh,
    )
}

/**
 * Home for the readings in [state]. [shortcuts] are the apps the App shortcuts widget shows, null until
 * they're read; [onShortcut] is a tap on one, and [onMoreShortcuts] a tap on the button for those that don't fit.
 * [onOpenTailscale] is a tap on the connection bar while the server answers through Tailscale. Pulling the page
 * down calls [onRefresh].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeContent(
    state: DashboardState,
    username: String,
    serverLabel: String,
    route: ServerRoute,
    layout: HomeLayout,
    onOpenServers: () -> Unit,
    onOpenTaskManager: () -> Unit,
    onCustomize: () -> Unit,
    shortcuts: List<InstalledApp>? = null,
    onShortcut: (InstalledApp) -> Unit = {},
    onMoreShortcuts: () -> Unit = {},
    onOpenTailscale: (() -> Unit)? = null,
    onRefresh: () -> Unit = {},
) {
    val stats = state.stats
    // Read again with each reading, so a Hearth left open all day, as a tablet's home screen is, keeps up with the clock.
    val hello = greeting(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))

    PullToRefreshBox(state.refreshing, onRefresh, Modifier.fillMaxSize()) {
        // Wide screens put cards side by side rather than all in one column.
        BoxWithConstraints {
            val twoColumns = maxWidth >= TwoColumnWidth
            Column(
                Modifier.verticalScroll(rememberScrollState())
                    .readableWidth(if (twoColumns) TwoColumnMaxWidth else ReadableWidth)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                ScreenHeader(if (username.isBlank()) hello else "$hello, $username")

                val link = when {
                    state.error != null -> Link.Offline
                    stats == null -> Link.Connecting
                    else -> Link.Connected
                }
                // Connected through Tailscale, the bar shows how; the sheet it opens can still switch servers.
                val tailscale = onOpenTailscale.takeIf { route == ServerRoute.Tailscale && link == Link.Connected }
                if (tailscale != null) ConnectionBar(serverLabel, route, link, tailscale, "Show Tailscale details")
                else ConnectionBar(serverLabel, route, link, onOpenServers, "Switch server")

                ServerUnreachable(state)

                if (stats == null) {
                    if (state.error == null) {
                        Column(Modifier.fillMaxWidth().padding(top = 80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                        }
                    } else {
                        EmptyState("No data yet", "We'll keep trying while this screen is open.", icon = Icons.Rounded.CloudOff)
                    }
                    return@Column
                }

                val drives = state.drives.orEmpty()
                // A widget this server has no reading for is left out, and the ones around it close up.
                val shown = layout.only { it.hasReading(stats, drives, shortcuts) }
                if (shown.widgets.isEmpty()) {
                    NothingOnHome(nothingChosen = layout.widgets.isEmpty(), onCustomize)
                    return@Column
                }
                val widget: @Composable (HomeWidget, HomeSize, Modifier) -> Unit = { widget, size, modifier ->
                    if (widget == HomeWidget.AppShortcuts) AppShortcutsWidget(size, shortcuts, state.starting, onShortcut, onMoreShortcuts, modifier)
                    else HomeWidgetView(widget, size, state, stats, drives, onOpenTaskManager, modifier)
                }
                homeSections(shown).forEach { section ->
                    when {
                        section.tiles -> TileRows(section.widgets, widget)
                        // Side by side: the first half of the cards down the left, the rest down the right.
                        twoColumns && section.widgets.size > 1 -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            val left = (section.widgets.size + 1) / 2
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                section.widgets.take(left).forEach { widget(it, shown.sizeOf(it), Modifier.fillMaxWidth()) }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                section.widgets.drop(left).forEach { widget(it, shown.sizeOf(it), Modifier.fillMaxWidth()) }
                            }
                        }
                        else -> section.widgets.forEach { widget(it, shown.sizeOf(it), Modifier.fillMaxWidth()) }
                    }
                }
                TextButton(onClick = onCustomize, Modifier.align(Alignment.CenterHorizontally)) {
                    Icon(Icons.Rounded.DashboardCustomize, null, Modifier.size(18.dp))
                    Text("Customize Home", Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

/** Home with no widgets to show: either none were chosen, or the server has no reading for the ones that were. */
@Composable
private fun NothingOnHome(nothingChosen: Boolean, onCustomize: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            if (nothingChosen) "Nothing is on Home yet." else "This server has no readings for the widgets on Home.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        FilledTonalButton(onClick = onCustomize) {
            Icon(Icons.Rounded.DashboardCustomize, null, Modifier.size(18.dp))
            Text("Add widgets", Modifier.padding(start = 8.dp))
        }
    }
}

/** One of Home's widgets at [size], in the space [modifier] gives it. */
@Composable
private fun HomeWidgetView(
    widget: HomeWidget,
    size: HomeSize,
    state: DashboardState,
    stats: SystemStats,
    drives: List<Drive>,
    onOpenTaskManager: () -> Unit,
    modifier: Modifier,
) {
    val c = MaterialTheme.hearth
    val small = size == HomeSize.Small
    when (widget) {
        HomeWidget.CpuTile -> UsageWidget(
            small, "CPU", cpuName(stats.cpuModel), formatCpuTotal(stats.cpuPercent), stats.cpuPercent, c.cpu, modifier,
            caption = if (stats.cpuCores > 0) "${stats.cpuCores} cores" else null,
            onClick = onOpenTaskManager,
        )
        HomeWidget.TemperatureTile -> stats.cpuTempC?.let { TemperatureWidget(small, it, modifier) }
        HomeWidget.MemoryTile -> UsageWidget(
            small, "Memory", "${formatBytes(stats.memUsed)} of ${formatBytes(stats.memTotal)}",
            "${stats.memPercent.toInt()}%", stats.memPercent, c.memory, modifier,
        )
        HomeWidget.StorageTile -> stats.disk?.let { disk ->
            UsageWidget(
                small, "Storage", "${formatBytes(disk.usedBytes)} of ${formatBytes(disk.totalBytes)}",
                "${disk.percent.toInt()}%", disk.percent, c.storage, modifier,
            )
        }
        HomeWidget.ProcessorGraph ->
            if (small) CpuTile(stats, state.cpuHistory, onOpenTaskManager, modifier)
            else CpuCard(stats, state.cpuHistory, tall = size == HomeSize.Large, onOpenTaskManager, modifier)
        HomeWidget.Network ->
            if (small) NetworkTile(state, modifier) else NetworkCard(state, stacked = size == HomeSize.Large, modifier)
        HomeWidget.MemoryBar -> MemoryCard(stats, modifier)
        HomeWidget.Drives -> if (drives.isNotEmpty()) StorageCard(drives, stats.disk, modifier) else stats.disk?.let { StorageTotalCard(it, modifier) }
        // Drawn by [AppShortcutsWidget], which takes what the readings don't have.
        HomeWidget.AppShortcuts -> Unit
    }
}

/**
 * Whether this server has anything for the widget to show. [shortcuts] are the apps for App shortcuts, which
 * shows while they're being read and is left out if there are none.
 */
internal fun HomeWidget.hasReading(stats: SystemStats, drives: List<Drive>, shortcuts: List<InstalledApp>? = null): Boolean = when (this) {
    HomeWidget.TemperatureTile -> stats.cpuTempC != null
    HomeWidget.StorageTile -> stats.disk != null
    HomeWidget.Drives -> drives.isNotEmpty() || stats.disk != null
    HomeWidget.AppShortcuts -> shortcuts == null || shortcuts.isNotEmpty()
    else -> true
}

/** Shown while the server isn't answering. Any readings still on screen are the last ones it gave. */
@Composable
internal fun ColumnScope.ServerUnreachable(state: DashboardState) {
    AnimatedVisibility(state.error != null) {
        ListRow(
            "Can't reach your server",
            subtitle = state.error.orEmpty() + (if (state.stats != null) " · showing last reading" else ""),
            icon = Icons.Rounded.CloudOff,
            iconTint = MaterialTheme.colorScheme.error,
            shape = RoundedCornerShape(CardRadius),
        )
    }
}

/** From this width Home shows two columns of cards, up to [TwoColumnMaxWidth] across. */
private val TwoColumnWidth = 840.dp
private val TwoColumnMaxWidth = 1200.dp

/** The greeting for [hour] of the day, 0 to 23. */
internal fun greeting(hour: Int): String = when (hour) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
}

/** Whether the server is answering. */
private enum class Link { Connecting, Connected, Offline }

/**
 * The bar under the greeting: whether the server is answering, and the address Hearth reaches it at.
 * Tapping it calls [onClick], which [action] describes to accessibility services.
 */
@Composable
private fun ConnectionBar(address: String, route: ServerRoute, link: Link, onClick: () -> Unit, action: String) {
    val (label, color) = when (link) {
        Link.Connecting -> "Connecting…" to MaterialTheme.colorScheme.onSurfaceVariant
        Link.Connected -> "Connected" to MaterialTheme.hearth.good
        Link.Offline -> "Offline" to MaterialTheme.hearth.bad
    }
    val icon = when {
        link == Link.Offline -> Icons.Rounded.CloudOff
        route == ServerRoute.Tailscale -> Icons.Rounded.VpnLock
        route == ServerRoute.LocalNetwork -> Icons.Rounded.Wifi
        else -> Icons.Rounded.Public
    }
    HearthCard(
        Modifier.fillMaxWidth().semantics { onClick(action) { onClick(); true } },
        onClick = onClick,
    ) {
        Row(
            Modifier.heightIn(min = 56.dp).padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, Modifier.size(20.dp), tint = color)
            Text(label, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleMedium, color = color, maxLines = 1)
            Text(
                address,
                Modifier.weight(1f).padding(start = 16.dp),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Rounded.ExpandMore, null, Modifier.padding(start = 4.dp).size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Tapping it opens the Task manager, which has the same graph over a longer time and what each app uses.
 * A [tall] one gives the graph more than twice the height, and a label on its middle line.
 */
@Composable
private fun CpuCard(stats: SystemStats, history: List<Float>, tall: Boolean, onOpenTaskManager: () -> Unit, modifier: Modifier) {
    HearthCard(modifier, onClick = onOpenTaskManager) {
        Column(Modifier.padding(start = 20.dp, top = 20.dp, end = 12.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ProcessorHeader(stats) { Chevron() }
            UsageChart(
                history, HOME_HISTORY, MaterialTheme.hearth.cpu,
                Modifier.fillMaxWidth().padding(end = 8.dp).height(if (tall) 184.dp else 80.dp),
                labelMiddle = tall,
            )
        }
    }
}

/** The processor graph as a small tile: the load now, over as much of the graph as fits. */
@Composable
private fun CpuTile(stats: SystemStats, history: List<Float>, onOpenTaskManager: () -> Unit, modifier: Modifier) {
    HearthCard(modifier, onClick = onOpenTaskManager) {
        Column(Modifier.weight(1f).fillMaxWidth().padding(TilePadding)) {
            SectionLabel("Processor")
            Text(formatCpuTotal(stats.cpuPercent), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.headlineMedium, maxLines = 1)
            UsageChart(history, HOME_HISTORY, MaterialTheme.hearth.cpu, Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp).heightIn(min = 56.dp))
        }
    }
}

/** The processor's load now, with its core count, temperature and model. [trailing] ends the row. */
@Composable
internal fun ProcessorHeader(stats: SystemStats, trailing: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            SectionLabel("Processor")
            MetricValue(formatCpuTotal(stats.cpuPercent))
        }
        Column(horizontalAlignment = Alignment.End) {
            val parts = buildList {
                if (stats.cpuCores > 0) add("${stats.cpuCores} cores")
                stats.cpuTempC?.let { add("$it°C") }
            }
            if (parts.isNotEmpty()) {
                Text(parts.joinToString(" · "), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (stats.cpuModel.isNotBlank()) {
                Text(stats.cpuModel.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
            }
        }
        trailing()
    }
}

/** Download and upload side by side, or [stacked] one over the other with a taller, wider graph each. */
@Composable
private fun NetworkCard(state: DashboardState, stacked: Boolean, modifier: Modifier) {
    val c = MaterialTheme.hearth
    HearthCard(modifier) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionLabel("Network")
            if (stacked) {
                RateColumn("Download", state.rxRate, state.rxHistory, c.download, Icons.Rounded.ArrowDownward, Modifier.fillMaxWidth(), graph = 64.dp)
                RateColumn("Upload", state.txRate, state.txHistory, c.upload, Icons.Rounded.ArrowUpward, Modifier.fillMaxWidth(), graph = 64.dp)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    RateColumn("Download", state.rxRate, state.rxHistory, c.download, Icons.Rounded.ArrowDownward, Modifier.weight(1f))
                    RateColumn("Upload", state.txRate, state.txHistory, c.upload, Icons.Rounded.ArrowUpward, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun RateColumn(
    label: String,
    rate: Long,
    history: List<Float>,
    color: Color,
    icon: ImageVector,
    modifier: Modifier,
    graph: Dp = 44.dp,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(16.dp), tint = color)
            Text(label, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(formatRate(rate), style = MaterialTheme.typography.titleLarge)
        Sparkline(history, color, Modifier.fillMaxWidth().height(graph), slots = HOME_HISTORY)
    }
}

/** The network as a small tile: the two speeds, each over its graph. */
@Composable
private fun NetworkTile(state: DashboardState, modifier: Modifier) {
    val c = MaterialTheme.hearth
    val described = modifier.clearAndSetSemantics {
        contentDescription = "Network, download ${formatRate(state.rxRate)}, upload ${formatRate(state.txRate)}"
    }
    HearthCard(described) {
        Column(Modifier.weight(1f).fillMaxWidth().padding(TilePadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionLabel("Network")
            TileRate(state.rxRate, state.rxHistory, c.download, Icons.Rounded.ArrowDownward)
            TileRate(state.txRate, state.txHistory, c.upload, Icons.Rounded.ArrowUpward)
        }
    }
}

/** One direction on the small network tile, taking half of what's left of its height. */
@Composable
private fun ColumnScope.TileRate(rate: Long, history: List<Float>, color: Color, icon: ImageVector) {
    Column(Modifier.weight(1f).fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(16.dp), tint = color)
            Text(formatRate(rate), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1)
        }
        Sparkline(history, color, Modifier.fillMaxWidth().weight(1f).padding(top = 2.dp).heightIn(min = 16.dp), slots = HOME_HISTORY)
    }
}

/** A card's headline figure, e.g. CPU use, the same size on every card. */
@Composable
internal fun MetricValue(value: String, unit: String? = null) {
    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.Bottom) {
        Text(value, style = MaterialTheme.typography.headlineMedium)
        if (unit != null) {
            Text(
                unit,
                Modifier.padding(start = 6.dp, bottom = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MemoryCard(stats: SystemStats, modifier: Modifier) {
    HearthCard(modifier) {
        Column(Modifier.padding(CardPadding)) {
            UsedOf("Memory", stats.memUsed, stats.memTotal, MaterialTheme.hearth.memory, "${stats.memPercent.toInt()}% used")
        }
    }
}

/** The Drives widget on servers that can't list each drive: the system disk's total. */
@Composable
private fun StorageTotalCard(disk: DiskStats, modifier: Modifier) {
    HearthCard(modifier) {
        Column(Modifier.padding(CardPadding)) {
            UsedOf("Storage", disk.usedBytes, disk.totalBytes, MaterialTheme.hearth.storage, "${disk.percent.toInt()}% used")
        }
    }
}

/** e.g. MEMORY  6.4 GB of 16 GB, with a bar. */
@Composable
internal fun UsedOf(label: String, used: Long, total: Long, color: Color, detail: String) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                SectionLabel(label)
                MetricValue(formatBytes(used), "of ${formatBytes(total)}")
            }
            Text(detail, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        UsageBar(if (total > 0) used.toFloat() / total else 0f, color, height = 8.dp)
    }
}

/**
 * A thin bar filled to [fraction] of its width. Like [RingGauge], it fills from empty when it first shows,
 * then glides to each new reading rather than jumping.
 */
@Composable
internal fun UsageBar(fraction: Float, color: Color, height: Dp = 4.dp) {
    val target = fraction.coerceIn(0f, 1f)
    val animated = remember { Animatable(0f) }
    LaunchedEffect(target) { animated.animateTo(target, tween(700, easing = FastOutSlowInEasing)) }
    // A storage bar turns amber, then red, as the drive fills.
    val fill by animateColorAsState(color, tween(700), label = "barColor")
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    // The animated value is only read when drawing, so the animation never recomposes.
    Spacer(
        Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50)).drawBehind {
            drawRect(track)
            val width = size.width * animated.value
            if (width <= 0f) return@drawBehind
            val left = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
            drawRoundRect(fill, Offset(left, 0f), Size(width, size.height), CornerRadius(size.height / 2))
        },
    )
}
