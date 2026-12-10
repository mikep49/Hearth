package dev.hearth.casaos.shortcuts

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.hearth.casaos.HearthApp
import dev.hearth.casaos.OpenPage
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import dev.hearth.casaos.widget.WidgetStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * The Quick Settings tile: whether the server open in Hearth is online, and its CPU load. It reads the server
 * only while Quick Settings is open, every few seconds, sharing the readings the home screen widget keeps.
 * Tapping it opens Home.
 */
class ServerTileService : TileService() {
    private var scope: CoroutineScope? = null

    private val container get() = (application as HearthApp).container

    override fun onStartListening() {
        super.onStartListening()
        scope?.cancel()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }
        // Whether the server has been read since Quick Settings opened: a saved "offline" may be hours old.
        val checked = MutableStateFlow(false)
        val sessions = container.session.session
        s.launch {
            combine(sessions, container.widgetStats.state, checked) { session, stats, read ->
                tileLook(session?.label, session?.let { stats[it.id] }, read, System.currentTimeMillis())
            }.collect(::draw)
        }
        s.launch {
            sessions.collectLatest { session ->
                checked.value = false
                if (session == null) return@collectLatest
                while (true) {
                    if (refresh(session.id)) checked.value = true
                    delay(REFRESH_MS)
                }
            }
        }
    }

    /**
     * Reads [server] once. True once there's a reading to go by, or the server failed to answer.
     *
     * Quick Settings doesn't count as Hearth being in use, so on Android 15 and later Hearth's network is cut
     * off once it has been in the background for a while: a request would only wait until it timed out, and the
     * tile would say the server is offline. Then the reading is fetched by a short job, which Android lets
     * through, and the tile shows it when it lands in the store.
     */
    private suspend fun refresh(server: String): Boolean {
        if (networkBlocked() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // The job runs in Hearth's process, so its reading comes through the same store, which redraws the tile.
            return withTimeoutOrNull(JOB_WAIT_MS) { TileRefreshWorker.run(this@ServerTileService) } != null
        }
        try {
            container.widgetStats.refresh(server)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Anything the store doesn't turn into "offline" itself; the next round tries again.
            return false
        }
        return true
    }

    /** Whether Android is keeping Hearth off the network, rather than the phone having none. */
    @Suppress("DEPRECATION") // NetworkInfo is the only place the blocked state for this app shows.
    private fun networkBlocked(): Boolean =
        getSystemService(ConnectivityManager::class.java)?.activeNetworkInfo?.detailedState == NetworkInfo.DetailedState.BLOCKED

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        super.onStopListening()
    }

    override fun onDestroy() {
        scope?.cancel()
        scope = null
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        val intent = LauncherShortcuts.intent(this, OpenPage.Home)
        if (isLocked) unlockAndRun { open(intent) } else open(intent)
    }

    @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
    private fun open(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            startActivityAndCollapse(intent)
        }
    }

    private fun draw(look: TileLook) {
        val tile = qsTile ?: return
        tile.label = look.label
        tile.subtitle = look.subtitle
        tile.state = if (look.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) tile.stateDescription = look.description
        tile.updateTile()
    }

    private companion object {
        const val REFRESH_MS = 5_000L

        /** How long to wait for the job's reading before trying again. */
        const val JOB_WAIT_MS = 15_000L
    }
}

/** Reads the open server's stats for the tile while Android keeps Hearth itself off the network. */
class TileRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as HearthApp).container
        val server = container.session.session.value?.id ?: return Result.success()
        // A failed reading is kept as "offline" by the store, so there's nothing to retry.
        runCatching { container.widgetStats.refresh(server) }
        return Result.success()
    }

    companion object {
        private const val WORK = "tile_refresh"

        /**
         * Runs the job now (Android 12+, where a quick job needs no notification), or joins the one already
         * waiting, and returns once it's done.
         */
        suspend fun run(context: Context) {
            val request = OneTimeWorkRequestBuilder<TileRefreshWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            val work = WorkManager.getInstance(context)
            work.enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request).await()
            work.getWorkInfosForUniqueWorkFlow(WORK).first { infos -> infos.all { it.state.isFinished } }
        }
    }
}

/** What the tile says. [active] lights it up, which it does while the server is online. */
internal data class TileLook(val label: String, val subtitle: String, val active: Boolean, val description: String)

/** How long a reading still counts as current, before the server has been read again. */
private const val FRESH_MS = 60_000L

/**
 * The tile for the server labelled [server] (null when signed out), given its last [stats]. Until the server
 * has been [checked] since Quick Settings opened, only a recent reading is shown as it is.
 */
internal fun tileLook(server: String?, stats: WidgetStats?, checked: Boolean, now: Long): TileLook {
    if (server == null) return TileLook("Hearth", "Not signed in", active = false, description = "Not signed in")
    val snapshot = stats?.snapshot
    val fresh = snapshot != null && now - snapshot.sampledAtMs in 0..FRESH_MS
    return when {
        stats?.error == null && snapshot != null && (checked || fresh) -> {
            val cpu = "CPU ${snapshot.cpuPercent.roundToInt().coerceIn(0, 100)}%"
            TileLook(server, cpu, active = true, description = "Online, $cpu")
        }
        checked && stats?.error != null -> TileLook(server, "Offline", active = false, description = "Offline")
        else -> TileLook(server, "Checking…", active = false, description = "Checking")
    }
}
