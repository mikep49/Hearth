package dev.hearth.casaos.ui.connect

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.hearth.casaos.R
import dev.hearth.casaos.data.CasaClient
import dev.hearth.casaos.data.CasaException
import dev.hearth.casaos.data.FoundServer
import dev.hearth.casaos.data.ServerFinder
import dev.hearth.casaos.data.ServerProfile
import dev.hearth.casaos.data.Tailnet
import dev.hearth.casaos.data.TailnetPhase
import dev.hearth.casaos.data.TailnetState
import dev.hearth.casaos.data.TwoFactorChallenge
import dev.hearth.casaos.data.mergeFound
import dev.hearth.casaos.data.tailnetProblem
import dev.hearth.casaos.ui.components.ListGroup
import dev.hearth.casaos.ui.components.ListRow
import dev.hearth.casaos.ui.components.SectionHeader
import dev.hearth.casaos.ui.servers.ServerRow
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import dev.hearth.casaos.ui.components.readableWidth

data class ConnectState(
    val server: String = "",
    val username: String = "",
    val password: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    /** Set once a sign-in worked, so the "Add a server" page can close. */
    val signedIn: Boolean = false,
    val finding: Boolean = false,
    val found: List<FoundServer> = emptyList(),
    /** Why the last search came back empty, if it did. */
    val findResult: FindResult? = null,
    /** The same for the tailnet, once Hearth is signed in to Tailscale. */
    val findingOnTailnet: Boolean = false,
    val noneOnTailnet: Boolean = false,
    /** Set once the password was right on a ReCasaOS account with two-factor sign-in: the form asks for [code]. */
    val twoFactor: TwoFactorChallenge? = null,
    val code: String = "",
) {
    val canSubmit get() = !loading && if (twoFactor != null) code.isNotBlank() else server.isNotBlank() && username.isNotBlank() && password.isNotEmpty()
}

enum class FindResult { NoneFound, NotOnWifi }

private const val APPROVAL_POLL_MS = 5_000L

/**
 * [prefill] is a saved server to sign in to again; its address and username start filled in. [tailnet] is Hearth's own
 * Tailscale, for reaching a server that isn't on this network, and [tailnetFinder] finds the ones on it.
 */
class ConnectViewModel(
    private val client: CasaClient,
    prefill: ServerProfile?,
    private val finder: ServerFinder? = null,
    val tailnet: Tailnet? = null,
    private val tailnetFinder: ServerFinder? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(ConnectState(server = prefill?.address.orEmpty(), username = prefill?.username.orEmpty()))
    val state: StateFlow<ConnectState> = _state.asStateFlow()
    private var findJob: Job? = null
    private var tailnetJob: Job? = null

    init {
        // A new user has nothing typed yet, so start looking right away.
        if (prefill == null) {
            find()
            findOnTailnet()
        }
        if (tailnet != null) {
            viewModelScope.launch { tailnet.signInFinished.collect { findOnTailnet() } }
            // An approval can take long after signing in, with Hearth closed and opened again in between.
            viewModelScope.launch {
                var waited = false
                tailnet.state.map { it.phase }.distinctUntilChanged().collectLatest { phase ->
                    if (phase == TailnetPhase.On && waited) findOnTailnet()
                    waited = phase == TailnetPhase.Approval
                    while (waited) {
                        delay(APPROVAL_POLL_MS)
                        tailnet.refresh()
                    }
                }
            }
        }
    }

    /** Looks for CasaOS servers on the local network. With exactly one found and no address typed, fills it in. */
    fun find() {
        val finder = finder ?: return
        if (findJob?.isActive == true) return
        val flow = finder.find()
        if (flow == null) {
            _state.update { s -> s.copy(finding = false, found = s.found.filter { it.onTailnet }, findResult = FindResult.NotOnWifi) }
            return
        }
        _state.update { s -> s.copy(finding = true, found = s.found.filter { it.onTailnet }, findResult = null) }
        findJob = viewModelScope.launch {
            flow.collect { server -> _state.update { it.copy(found = mergeFound(it.found, server)) } }
            _state.update { s ->
                val here = s.found.filter { !it.onTailnet }
                val only = here.singleOrNull()
                s.copy(
                    finding = false,
                    findResult = if (here.isEmpty()) FindResult.NoneFound else null,
                    server = if (only != null && s.server.isBlank()) only.address else s.server,
                )
            }
        }
    }

    /** Looks for CasaOS servers on the tailnet, if Hearth is signed in to Tailscale, and fills in the only one there is. */
    fun findOnTailnet() {
        if (tailnetJob?.isActive == true) return
        val flow = tailnetFinder?.find() ?: return
        _state.update { s -> s.copy(findingOnTailnet = true, found = s.found.filter { !it.onTailnet }, noneOnTailnet = false) }
        tailnetJob = viewModelScope.launch {
            flow.collect { server -> _state.update { it.copy(found = mergeFound(it.found, server)) } }
            _state.update { s ->
                val (there, here) = s.found.partition { it.onTailnet }
                val only = there.singleOrNull()
                // Over an address that was filled in the same way, but not over one that was typed.
                val typed = s.server.isNotBlank() && here.none { it.address == s.server }
                s.copy(
                    findingOnTailnet = false,
                    noneOnTailnet = there.isEmpty(),
                    server = if (only != null && !typed) only.address else s.server,
                )
            }
        }
    }

    /** Signs Hearth out of Tailscale, and takes the servers found there off the list. */
    fun signOutOfTailscale() {
        val tailnet = tailnet ?: return
        tailnetJob?.cancel()
        _state.update { s ->
            val there = s.found.filter { it.onTailnet }
            s.copy(
                findingOnTailnet = false, noneOnTailnet = false, found = s.found - there.toSet(),
                server = if (there.any { it.address == s.server }) "" else s.server,
            )
        }
        viewModelScope.launch { tailnet.signOut() }
    }

    /** Fills the form in for a saved server that's signed out. */
    fun prefill(profile: ServerProfile) =
        _state.update { it.copy(server = profile.address, username = profile.username, password = "", error = null) }

    fun onServer(v: String) = _state.update { it.copy(server = v, error = null) }
    fun onUsername(v: String) = _state.update { it.copy(username = v, error = null) }
    fun onPassword(v: String) = _state.update { it.copy(password = v, error = null) }
    fun onCode(v: String) = _state.update { it.copy(code = v, error = null) }

    /** Signs in with the password, or, at the second step, with the code. */
    fun submit() {
        val s = _state.value
        if (!s.canSubmit) return
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                val challenge = if (s.twoFactor != null) {
                    client.verifyTwoFactor(s.twoFactor, s.code)
                    null
                } else {
                    client.login(s.server, s.username.trim(), s.password)
                }
                // Signed in: SessionStore flips and the root composable swaps this screen out.
                _state.update {
                    if (challenge != null) it.copy(loading = false, password = "", twoFactor = challenge, code = "")
                    else it.copy(loading = false, password = "", twoFactor = null, code = "", signedIn = true)
                }
            } catch (e: CasaException.SignInExpired) {
                _state.update { it.copy(loading = false, twoFactor = null, code = "", error = e.message) }
            } catch (e: CasaException) {
                _state.update { it.copy(loading = false, code = "", error = e.tailnetProblem?.messageBySignIn ?: e.message) }
            }
        }
    }

    /** Back from the code to the password. */
    fun cancelTwoFactor() = _state.update { it.copy(twoFactor = null, code = "", error = null) }
}

/**
 * Signs in to a server. With [onClose] it's the "Add a server" page, opened over a signed-in app; without,
 * it's the first screen, listing [saved] servers (other than the one in the form) to switch to.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ConnectScreen(
    viewModel: ConnectViewModel,
    saved: List<ServerProfile> = emptyList(),
    onSwitch: (ServerProfile) -> Unit = {},
    onClose: (() -> Unit)? = null,
    /** Set while Hearth is the home screen, when nothing else on the tablet leads to Android's settings. */
    onAndroidSettings: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val adding = onClose != null
    if (adding) {
        BackHandler(onBack = onClose)
        LaunchedEffect(state.signedIn) { if (state.signedIn) onClose() }
    }
    // Declared after the one above, so at the code step Back goes to the password first.
    BackHandler(enabled = state.twoFactor != null, onBack = viewModel::cancelTwoFactor)
    var showPassword by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val haptic = LocalHapticFeedback.current
    val ember = MaterialTheme.colorScheme.primary

    fun submit() {
        keyboard?.hide()
        focus.clearFocus()
        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
        viewModel.submit()
    }

    // A Surface (not a bare background) so untinted text gets onBackground instead of defaulting to black.
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Box(Modifier.fillMaxSize()) {
        // Soft ember glow behind the hero.
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(ember.copy(alpha = 0.22f), Color.Transparent),
                    center = Offset(size.width / 2, size.height * 0.12f),
                    radius = size.width * 0.95f,
                ),
                radius = size.width * 0.95f,
                center = Offset(size.width / 2, size.height * 0.12f),
            )
        }

        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .readableWidth(480.dp)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (onClose != null) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close")
                    }
                }
            }
            Spacer(Modifier.height(if (adding) 16.dp else 72.dp))
            Box(
                Modifier
                    .size(84.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.foundation.Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(84.dp))
            }
            Spacer(Modifier.height(20.dp))
            Text(if (adding) "Add a server" else "Hearth", style = MaterialTheme.typography.displaySmall)
            Text(
                if (adding) "Sign in to another CasaOS server." else "Your home server, in your pocket.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(40.dp))

            val challenge = state.twoFactor
            if (challenge != null) {
                TwoFactorStep(challenge, state.code, viewModel::onCode, onSubmit = ::submit, onBack = viewModel::cancelTwoFactor)
            } else Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                OutlinedTextField(
                    value = state.server,
                    onValueChange = viewModel::onServer,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Server address") },
                    placeholder = { Text("192.168.1.10 or casaos.local") },
                    leadingIcon = { Icon(Icons.Rounded.Dns, null) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                )
                FoundServers(state, onFind = viewModel::find, onPick = { viewModel.onServer(it.address) })
                viewModel.tailnet?.let { tailnet ->
                    val signIn by tailnet.state.collectAsStateWithLifecycle()
                    TailscaleSignIn(
                        signIn, state.findingOnTailnet, state.noneOnTailnet,
                        onSignIn = tailnet::signIn,
                        onOpenPage = tailnet::openSignInPage,
                        onCancel = tailnet::cancelSignIn,
                        onFind = viewModel::findOnTailnet,
                        onSignOut = viewModel::signOutOfTailscale,
                    )
                }
                OutlinedTextField(
                    value = state.username,
                    onValueChange = viewModel::onUsername,
                    modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Username },
                    label = { Text("Username") },
                    leadingIcon = { Icon(Icons.Rounded.Person, null) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                OutlinedTextField(
                    value = state.password,
                    onValueChange = viewModel::onPassword,
                    modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
                    label = { Text("Password") },
                    leadingIcon = { Icon(Icons.Rounded.Lock, null) },
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showPassword) "Hide password" else "Show password",
                            )
                        }
                    },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { submit() }),
                )
            }

            AnimatedVisibility(state.error != null) {
                Text(
                    state.error.orEmpty(),
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            Spacer(Modifier.height(24.dp))
            Button(
                onClick = ::submit,
                enabled = state.canSubmit,
                modifier = Modifier.fillMaxWidth().height(56.dp),
                colors = ButtonDefaults.buttonColors(),
            ) {
                if (state.loading) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Text(if (challenge != null) "Verify" else "Connect", style = MaterialTheme.typography.titleMedium)
                }
            }

            // Other saved servers: signed-in ones open right away, signed-out ones fill the form in.
            val others = saved.filterNot { it.address.equals(state.server.trim(), ignoreCase = true) && it.username.equals(state.username.trim(), ignoreCase = true) }
            if (!adding && challenge == null && others.isNotEmpty()) {
                Spacer(Modifier.height(28.dp))
                SectionHeader("Your servers", Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                ListGroup {
                    others.forEach { profile ->
                        ServerRow(profile, selected = false, onClick = { if (profile.signedIn) onSwitch(profile) else viewModel.prefill(profile) })
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Text(
                "Use the same login as your CasaOS web dashboard. Over plain HTTP your password travels unencrypted, so keep to your home network or a VPN.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            if (onAndroidSettings != null) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onAndroidSettings) { Text("Android settings") }
            }
            Spacer(Modifier.height(24.dp))
        }
    } }
}

/**
 * The second step of signing in to a ReCasaOS account with two-factor sign-in: the code from the authenticator
 * app, or one of the recovery codes the server handed out when it was turned on.
 */
@Composable
private fun TwoFactorStep(
    challenge: TwoFactorChallenge,
    code: String,
    onCode: (String) -> Unit,
    onSubmit: () -> Unit,
    onBack: () -> Unit,
) {
    // Recovery codes have letters, so they need the full keyboard; app codes are digits only.
    var recovery by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(recovery) { focus.requestFocus() }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            if (recovery) "Enter one of the recovery codes you saved when you turned on two-factor sign-in for ${challenge.username}. Each one works once."
            else "Enter the 6-digit code from your authenticator app for ${challenge.username}.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = code,
            onValueChange = onCode,
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            label = { Text(if (recovery) "Recovery code" else "Code") },
            leadingIcon = { Icon(Icons.Rounded.Key, null) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (recovery) KeyboardType.Ascii else KeyboardType.NumberPassword,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(onGo = { onSubmit() }),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onBack) { Text("Back") }
            TextButton(onClick = { recovery = !recovery; onCode("") }) {
                Text(if (recovery) "Use the app's code" else "Use a recovery code")
            }
        }
    }
}

/** The "Find servers" button, and what the last search found. */
@Composable
private fun FoundServers(state: ConnectState, onFind: () -> Unit, onPick: (FoundServer) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onFind, enabled = !state.finding) {
            if (state.finding) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Rounded.Radar, null, Modifier.size(18.dp))
            }
            Spacer(Modifier.size(8.dp))
            Text(if (state.finding) "Looking for servers…" else "Find servers on this network")
        }
        val note = when (state.findResult) {
            FindResult.NotOnWifi -> "Connect to your home Wi-Fi to find your server."
            FindResult.NoneFound -> "No CasaOS server found. Type its address instead."
            null -> null
        }
        if (note != null) {
            Text(
                note,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }
        if (state.found.isNotEmpty()) {
            ListGroup {
                state.found.forEach { server ->
                    val picked = server.address.equals(state.server.trim(), ignoreCase = true)
                    ListRow(
                        server.address,
                        subtitle = listOfNotNull("Tailscale".takeIf { server.onTailnet }, server.ip.takeIf { it != server.address })
                            .joinToString(" · ").ifEmpty { null },
                        icon = Icons.Rounded.Dns,
                        trailing = if (picked) { { Icon(Icons.Rounded.Check, "Selected", tint = MaterialTheme.colorScheme.primary) } } else null,
                        onClick = { onPick(server) },
                    )
                }
            }
        }
    }
}

/**
 * Signing in to Tailscale right in Hearth, for a server that's reached over a tailnet: then the phone needs neither
 * the Tailscale app nor its VPN. Once signed in, it says what was found on the tailnet.
 */
@Composable
private fun TailscaleSignIn(
    tailnet: TailnetState,
    finding: Boolean,
    noneFound: Boolean,
    onSignIn: () -> Unit,
    onOpenPage: () -> Unit,
    onCancel: () -> Unit,
    onFind: () -> Unit,
    onSignOut: () -> Unit,
) {
    @Composable
    fun Note(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
        Text(text, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodyMedium, color = color)

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (tailnet.phase) {
            TailnetPhase.Off -> {
                TextButton(onClick = onSignIn) {
                    Icon(Icons.Rounded.Hub, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text("Sign in with Tailscale")
                }
                Note("Away from home? Reach your server over Tailscale, without the Tailscale app.")
            }

            TailnetPhase.Starting, TailnetPhase.SignIn, TailnetPhase.Approval -> {
                Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(signInText(tailnet.phase), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FlowRow {
                    if (tailnet.phase == TailnetPhase.SignIn) TextButton(onClick = onOpenPage) { Text("Open the page again") }
                    if (tailnet.phase == TailnetPhase.Approval) TextButton(onClick = onSignOut) { Text("Sign out of Tailscale") }
                    else TextButton(onClick = onCancel) { Text("Cancel") }
                }
            }

            TailnetPhase.On -> {
                TextButton(onClick = if (tailnet.signInEnded) onSignIn else onFind, enabled = !finding) {
                    if (finding) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Rounded.Hub, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(
                        when {
                            finding -> "Looking on your tailnet…"
                            tailnet.signInEnded -> "Sign in to Tailscale again"
                            else -> "Find servers on your tailnet"
                        },
                    )
                }
                if (noneFound && tailnet.problem == null) {
                    Note("No CasaOS server found on your tailnet. If yours has Tailscale and uses another port, type its name and port, like casaos:8080.")
                }
                if (!finding) TextButton(onClick = onSignOut) { Text("Sign out of Tailscale") }
            }
        }
        if (tailnet.problem != null && !finding) Note(tailnet.problem.messageBySignIn, MaterialTheme.colorScheme.error)
    }
}

/** What a sign-in to Tailscale that's under way waits for. */
internal fun signInText(phase: TailnetPhase): String = when (phase) {
    TailnetPhase.SignIn -> "Sign in on the Tailscale page that opened, then come back here."
    TailnetPhase.Approval -> "Waiting for an admin to approve Hearth in Tailscale's admin console."
    else -> "Connecting to Tailscale…"
}
