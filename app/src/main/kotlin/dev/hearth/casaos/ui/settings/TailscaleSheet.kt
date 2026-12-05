package dev.hearth.casaos.ui.settings

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.hearth.casaos.data.TailscaleBackend
import dev.hearth.casaos.data.TailscaleDevice
import dev.hearth.casaos.data.TailscalePath
import dev.hearth.casaos.data.TailscaleStatus
import dev.hearth.casaos.data.isIpAddress
import dev.hearth.casaos.ui.components.CardPadding
import dev.hearth.casaos.ui.components.GroupFootnote
import dev.hearth.casaos.ui.components.GroupRowShape
import dev.hearth.casaos.ui.components.HearthCard
import dev.hearth.casaos.ui.components.IconTile
import dev.hearth.casaos.ui.components.ListGroup
import dev.hearth.casaos.ui.components.StatusDot
import dev.hearth.casaos.ui.components.formatBytes
import dev.hearth.casaos.ui.theme.hearth
import java.time.Instant

/**
 * The sheet that slides up from Home's connection bar while Hearth reaches the server through Tailscale:
 * the path between this phone and the server, and the main facts about the tailnet. [onOpenDetails] opens
 * Settings › Tailscale, and [onSwitchServer] the server switcher, which the bar opens otherwise.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TailscaleSheet(
    viewModel: TailscaleViewModel,
    onDismiss: () -> Unit,
    onOpenDetails: () -> Unit,
    onSwitchServer: () -> Unit,
    onOpenTerminal: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        TailscaleSheetContent(viewModel.host, state, onOpenDetails, onSwitchServer, onOpenTerminal)
    }
}

/** What [TailscaleSheet] shows, for [host] as it was typed at sign-in. */
@Composable
internal fun TailscaleSheetContent(
    host: String,
    state: TailscaleState,
    onOpenDetails: () -> Unit,
    onSwitchServer: () -> Unit,
    onOpenTerminal: () -> Unit,
) {
    val server = state.server
    val status = (server as? ServerTailscale.Ready)?.status
    val me = status?.deviceWith(state.phone.addresses)
    val summary = connectionSummary(host, state, me)

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp).animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val problem = summary.kind == ConnectionSummary.Kind.Problem
            IconTile(
                Icons.Rounded.VpnLock,
                tint = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.hearth.good,
                size = 48.dp,
            )
            Column(Modifier.padding(start = 16.dp)) {
                Text(summary.title, style = MaterialTheme.typography.titleLarge)
                Text(summary.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        PathCard(host, state, status, me)

        when (server) {
            ServerTailscale.Loading -> ListGroup {
                FactRow("Checking Tailscale on the server…", leading = {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                })
            }

            ServerTailscale.NotInstalled -> Notice(
                "Tailscale wasn't found on the server itself, so the server's side can't be shown. " +
                    "It may be reached through another device on your tailnet.",
            )

            is ServerTailscale.Unavailable -> Notice(server.message, onOpenTerminal.takeIf { server.needsSignIn })

            is ServerTailscale.Ready -> {
                ListGroup { ServerFacts(server.status, me) }
                server.status.health.forEach { GroupFootnote(it, color = MaterialTheme.colorScheme.error) }
                server.error?.let { GroupFootnote("$it · showing last reading", color = MaterialTheme.colorScheme.error) }
            }
        }

        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onSwitchServer, Modifier.weight(1f).height(48.dp)) {
                Icon(Icons.Rounded.SwapHoriz, null, Modifier.size(18.dp))
                Text("Switch server", Modifier.padding(start = 8.dp), maxLines = 1)
            }
            FilledTonalButton(onClick = onOpenDetails, Modifier.weight(1f).height(48.dp)) {
                Text("All details", maxLines = 1)
            }
        }
    }
}

/** This phone and the server side by side, with how traffic gets between them on the line joining them. */
@Composable
private fun PathCard(host: String, state: TailscaleState, status: TailscaleStatus?, me: TailscaleDevice?) {
    val path = pathLabel(state.server, me)
    val color = when (path.kind) {
        PathKind.Direct -> MaterialTheme.hearth.good
        PathKind.Relayed -> MaterialTheme.hearth.warn
        PathKind.Unknown -> MaterialTheme.colorScheme.outline
    }
    val phoneName = me?.name ?: "This phone"
    val phoneAddress = state.phone.address ?: "Tailscale off"
    // Until the server's Tailscale answers, its address as typed at sign-in stands in, with the name's first part above it.
    val serverName = status?.self?.name ?: if (isIpAddress(host)) host else host.substringBefore('.')
    val serverAddress = status?.self?.address ?: host.takeIf { it != serverName }
    HearthCard(
        Modifier.fillMaxWidth().clearAndSetSemantics {
            contentDescription = "$phoneName, $phoneAddress, to $serverName${serverAddress?.let { ", $it" }.orEmpty()}: ${path.text}"
        },
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = CardPadding), verticalAlignment = Alignment.Top) {
            Endpoint(Icons.Rounded.Smartphone, phoneName, phoneAddress, Modifier.weight(1f))
            Column(
                Modifier.weight(0.9f).padding(top = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    path.text,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (path.kind == PathKind.Unknown) MaterialTheme.colorScheme.onSurfaceVariant else color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                PathLine(color, dashed = path.kind != PathKind.Direct)
            }
            Endpoint(Icons.Rounded.Dns, serverName, serverAddress, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Endpoint(icon: ImageVector, name: String, address: String?, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        IconTile(icon, size = 44.dp)
        Text(
            name,
            Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (address != null) {
            Text(
                address,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The line between the two ends: solid for a direct connection, dashed otherwise, with a dot at each end. */
@Composable
private fun PathLine(color: Color, dashed: Boolean) {
    Canvas(Modifier.fillMaxWidth().height(10.dp)) {
        val y = size.height / 2
        val r = 4.dp.toPx()
        drawLine(
            color,
            Offset(r, y),
            Offset(size.width - r, y),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round,
            pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())) else null,
        )
        drawCircle(color, r, Offset(r, y))
        drawCircle(color, r, Offset(size.width - r, y))
    }
}

internal enum class PathKind { Direct, Relayed, Unknown }

internal data class PathLabel(val text: String, val kind: PathKind)

/** What the line between this phone and the server says: how traffic gets there, as far as the server knows. */
internal fun pathLabel(server: ServerTailscale, me: TailscaleDevice?): PathLabel = when {
    server == ServerTailscale.Loading -> PathLabel("Checking…", PathKind.Unknown)
    me == null -> PathLabel("Tailnet", PathKind.Unknown)
    me.path == TailscalePath.Direct -> PathLabel("Direct", PathKind.Direct)
    me.path == TailscalePath.Relayed -> PathLabel(me.relay?.let { "Relay · ${it.uppercase()}" } ?: "Relayed", PathKind.Relayed)
    else -> PathLabel("Idle", PathKind.Unknown)
}

@Composable
private fun ServerFacts(status: TailscaleStatus, me: TailscaleDevice?) {
    val self = status.self
    if (status.backend != TailscaleBackend.Running) {
        FactRow("Tailscale on the server", status.backend.label, dot = when (status.backend) {
            TailscaleBackend.Starting -> MaterialTheme.hearth.warn
            else -> MaterialTheme.hearth.bad
        })
    }
    status.tailnet?.let { FactRow("Tailnet", it) }
    self?.dnsName?.let { FactRow("MagicDNS", it, copy = true) }
    // The server counts what it received and sent, so the phone's figures are the other way round.
    if (me != null && (me.rxBytes > 0 || me.txBytes > 0)) {
        FactRow("Data", "${formatBytes(me.rxBytes)} sent · ${formatBytes(me.txBytes)} received")
    }
    exitNodeText(status)?.let { FactRow("Exit node", it) }
    self?.keyExpiry?.let { FactRow(if (it.isBefore(Instant.now())) "Sign-in expired" else "Sign-in expires", formatDate(it)) }
    status.version?.let { FactRow("Version", it) }
}

/** A fact on one line: what it is on the left, its value on the right. [copy] makes a tap copy the value. */
@Composable
private fun FactRow(
    label: String,
    value: String? = null,
    copy: Boolean = false,
    dot: Color? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val click = if (copy && value != null) ({ copyToClipboard(context, label, value) }) else null
    val content: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            leading?.invoke()
            // The label takes the room it needs, and the value the rest.
            Text(
                label,
                if (value != null) Modifier else Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                color = if (value != null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            )
            if (value != null) {
                Text(
                    value,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.End,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when {
                click != null -> Icon(Icons.Rounded.ContentCopy, "Copy", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                dot != null -> StatusDot(dot)
            }
        }
    }
    val color = MaterialTheme.colorScheme.surfaceContainer
    if (click != null) Surface(onClick = click, shape = GroupRowShape, color = color, content = content)
    else Surface(shape = GroupRowShape, color = color, content = content)
}
