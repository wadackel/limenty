package dev.wadackel.limenty.ui.terminal

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.wadackel.limenty.core.common.log.LogTags
import dev.wadackel.limenty.core.common.log.TermLog
import dev.wadackel.limenty.core.input.GestureBehaviour
import dev.wadackel.limenty.core.input.PasteEncoder
import dev.wadackel.limenty.core.input.TerminalInputPipeline
import dev.wadackel.limenty.core.session.TerminalSession
import dev.wadackel.limenty.core.terminal.TerminalFont
import dev.wadackel.limenty.core.transport.ConnectionState
import dev.wadackel.limenty.core.transport.TransportError
import dev.wadackel.limenty.data.TerminalPreferences
import dev.wadackel.limenty.terminal.SelectionBounds
import dev.wadackel.limenty.terminal.TerminalTypefaces
import dev.wadackel.limenty.terminal.TerminalView
import dev.wadackel.limenty.ui.components.RedactedCover
import dev.wadackel.limenty.ui.theme.LimentyColors

/** What the password prompt says about the host it asks for, and whether it is the first question. */
data class PasswordPromptContext(
    /** `user@host` as saved. */
    val account: String,
    val keepsPassword: Boolean,
    /** The session was never dialled, because there was nothing to dial with. */
    val awaiting: Boolean,
    /** The kept password was deleted because the device's screen lock changed. */
    val lost: Boolean = false,
    /** This device has no screen lock, so nothing can be kept however the host is set. */
    val noScreenLock: Boolean = false,
)

/**
 * The terminal, occupying the whole screen apart from the auxiliary key row.
 *
 * The screen owns no session state: it renders whatever [session] currently holds and sends input
 * back to it, so being torn down by a rotation or a fold changes nothing about the connection.
 */
@Composable
fun TerminalScreen(
    session: TerminalSession,
    preferences: TerminalPreferences,
    typefaces: TerminalTypefaces,
    onFontSizeChanged: (Float) -> Unit,
    onKeySetSwitched: (delta: Int) -> Unit,
    onBack: () -> Unit,
    onReconnect: () -> Unit,
    passwordPrompt: PasswordPromptContext,
    onConnectWithPassword: (String) -> Unit,
    onCancelConnect: () -> Unit,
    onNotice: (String) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * The app is locked: redacted bars stand in for the view and the key bar, nothing is composed
     * that could take input or show the session, and the keyboard is closed.
     */
    locked: Boolean = false,
    /** The lock as it is now, not as of the last composition: the collector below asks it per write. */
    isLocked: () -> Boolean = { locked },
    /** Bring the keyboard back once an unlock returns the terminal. */
    reopenKeyboard: Boolean = false,
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    val density = LocalDensity.current
    val log = remember { TermLog.logger(LogTags.TERMINAL) }

    val revision by session.revision.collectAsState()
    val modes by session.modes.collectAsState()

    var terminalView by remember { mutableStateOf<TerminalView?>(null) }
    var selectionActive by remember { mutableStateOf(false) }
    var selectionLink by remember { mutableStateOf<String?>(null) }
    var selectionBounds by remember { mutableStateOf<SelectionBounds?>(null) }
    // Held with `remember`, never `rememberSaveable`: the saved-instance state is written to disk.
    var typedPassword by remember { mutableStateOf("") }
    val keyGroups = rememberKeyGroupPopupState()

    val pipeline = remember(session) {
        TerminalInputPipeline(
            modes = { session.modes.value.keys },
            sink = { bytes -> session.send(bytes) },
        )
    }

    // Kept awake only while the terminal is on screen, and back to normal Android behaviour when
    // it is not — which is exactly the lifetime of this composable.
    DisposableEffect(preferences.keepScreenAwake) {
        hostView.keepScreenOn = preferences.keepScreenAwake
        onDispose { hostView.keepScreenOn = false }
    }

    // Back closes the keyboard first, and only then leaves the terminal. Neither step touches the
    // connection, except from the prompt of a session never dialled, which closes that session.
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    val keyboard = LocalSoftwareKeyboardController.current
    val state by session.state.collectAsState()
    val passwordRejected = state.let { it is ConnectionState.Disconnected && it.error is TransportError.Authentication }
    val asking = passwordRejected || (state is ConnectionState.Idle && passwordPrompt.awaiting)
    // A session never dialled has nothing worth keeping, and one left on the host card would look
    // like a connection that failed; one the server refused is left as the failure it was.
    val leavePrompt = if (passwordPrompt.awaiting) onCancelConnect else onBack
    BackHandler(enabled = true) {
        when {
            // Nothing in a locked terminal to close or leave but the terminal itself.
            locked -> onBack()
            selectionActive -> {
                terminalView?.selection = null
                selectionActive = false
            }
            asking && imeVisible -> keyboard?.hide()
            asking -> leavePrompt()
            imeVisible -> terminalView?.hideSoftKeyboard()
            else -> onBack()
        }
    }

    // The overlay that replaces a session is drawn over the bar, and a popup left open under it would
    // still be open, over other keys, when the session came back.
    LaunchedEffect(state) {
        if (state !is ConnectionState.Connected) keyGroups.close()
    }

    LaunchedEffect(revision, terminalView) {
        terminalView?.invalidate()
    }

    // Only while resumed: a session outlives this screen, and Android lets a background app write
    // the clipboard, so without the gate a remote could replace it while the user is elsewhere.
    val lifecycleOwner = LocalLifecycleOwner.current
    val lockedNow by rememberUpdatedState(isLocked)
    LaunchedEffect(session, lifecycleOwner, locked) {
        // Resumed is not enough: the sheet over a locked terminal leaves the activity resumed, and a
        // remote that wrote the clipboard then would hand the session to whoever holds the phone.
        if (locked) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            session.clipboardWrites.collect { text ->
                if (lockedNow()) return@collect
                runCatching { copyToClipboard(context, text) }
                    .onFailure { log.w(it, "osc52.copyFailed", "length" to text.length) }
            }
        }
    }

    // The keyboard is closed with the view it was typing into, and comes back with the next one only
    // if it was open: the view is created again on unlock, and a focus request alone raises nothing.
    val reopen by rememberUpdatedState(reopenKeyboard)
    var reopenOnUnlock by remember { mutableStateOf(false) }
    LaunchedEffect(locked) {
        if (locked) {
            reopenOnUnlock = true
            keyboard?.hide()
        }
    }
    LaunchedEffect(locked, terminalView) {
        if (!locked && reopenOnUnlock && terminalView != null) {
            reopenOnUnlock = false
            if (reopen) terminalView?.showSoftKeyboard()
        }
    }

    LaunchedEffect(preferences.gestures, terminalView) {
        terminalView?.gestures = preferences.gestures
    }

    LaunchedEffect(preferences.doubleTapDragZoom, terminalView) {
        terminalView?.doubleTapDragZoom = preferences.doubleTapDragZoom
    }

    LaunchedEffect(preferences.arrowPad, terminalView) {
        terminalView?.arrowPad = preferences.arrowPad
    }

    // Keyed on the palette's colours rather than its id: editing a custom theme changes the colours
    // and keeps the id, and the open session has to repaint as each one changes.
    LaunchedEffect(preferences.typography, preferences.palette, terminalView) {
        terminalView?.let { view ->
            view.palette = preferences.palette
            val font = TerminalFont.byId(preferences.typography.fontId)
            view.setTypefaces(typefaces.regular(font), typefaces.bold(font))
            view.refreshTypography(preferences.typography)
        }
    }

    // Changing this restarts the input connection, so it is applied on its own rather than
    // alongside typography, which would drop a conversion in flight on every font change.
    LaunchedEffect(preferences.allowPersonalizedLearning, terminalView) {
        terminalView?.allowPersonalizedLearning = preferences.allowPersonalizedLearning
    }

    Box(modifier = modifier.fillMaxSize().background(Color(preferences.palette.background))) {
        // Not composed while locked, rather than composed and covered: a view that is there can be
        // typed into, selected, and asked for its text, and none of that is the cover's to stop.
        if (!locked) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)),
            ) {
                // The toolbar shares this box with the view so the selection's position, which the view
                // reports in its own pixels, places it without converting between coordinate systems.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(bottom = 12.dp),
                ) {
                    AndroidView(
                        factory = { viewContext ->
                            TerminalView(viewContext).apply {
                                this.session = session
                                palette = preferences.palette
                                val font = TerminalFont.byId(preferences.typography.fontId)
                                setTypefaces(typefaces.regular(font), typefaces.bold(font))
                                refreshTypography(preferences.typography)
                                allowPersonalizedLearning = preferences.allowPersonalizedLearning
                                onInputEvents = { events -> pipeline.send(events) }
                                gestures = preferences.gestures
                                doubleTapDragZoom = preferences.doubleTapDragZoom
                                arrowPad = preferences.arrowPad
                                onMouseReport = { bytes -> session.send(bytes) }
                                onGestureBehaviour = { behaviour ->
                                    when (behaviour) {
                                        is GestureBehaviour.Paste ->
                                            pasteFromClipboard(context)?.let { text ->
                                                session.send(
                                                    PasteEncoder.encode(text, session.modes.value.bracketedPaste),
                                                )
                                            }
                                        is GestureBehaviour.Copy ->
                                            terminalView?.selectedText()
                                                ?.takeIf { it.isNotEmpty() }
                                                ?.let { copyToClipboard(context, it) }
                                        else -> Unit
                                    }
                                }
                                this.onFontSizeChanged = onFontSizeChanged
                                onSelectionChanged = { range ->
                                    selectionActive = range != null
                                    selectionLink = range?.let { selectedLink() }
                                }
                                onSelectionBoundsChanged = { selectionBounds = it }
                                onUnhandledKey = { false }
                                terminalView = this
                                requestFocus()
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        onRelease = { terminalView = null },
                    )

                    val anchor = selectionBounds
                    if (selectionActive && anchor != null) {
                        SelectionToolbar(
                            anchor = anchor,
                            // Read again on the press rather than taken from selectionLink, which was settled
                            // when the selection last moved: output redrawing the cells since then would have
                            // Open go somewhere other than what is highlighted.
                            onOpen = if (selectionLink == null) {
                                null
                            } else {
                                {
                                    terminalView?.selectedLink()?.let { url ->
                                        if (!openLink(context, url)) onNotice("No app can open this link")
                                    }
                                    terminalView?.selection = null
                                    selectionActive = false
                                }
                            },
                            onCopy = {
                                val text = terminalView?.selectedText().orEmpty()
                                if (text.isNotEmpty()) copyToClipboard(context, text)
                                terminalView?.selection = null
                                selectionActive = false
                            },
                            onPaste = {
                                pasteFromClipboard(context)?.let { text ->
                                    session.send(PasteEncoder.encode(text, modes.bracketedPaste))
                                }
                                terminalView?.selection = null
                                selectionActive = false
                            },
                        )
                    }
                }

                // One UI declares a 15dp navigation bar and then takes 32dp for the home swipe, so keys
                // that cleared `safeDrawing` still had their lower two fifths inside the swipe, and a
                // thumb aiming for Esc went Home. `systemGestureExclusion` buys none of that back — the
                // bottom swipe is not one an app may opt out of — and a fixed inset would overpay on
                // stock Android, where the two measurements already agree and this correctly adds
                // nothing.
                //
                // The band is painted rather than left to the session behind it: chrome is deliberately
                // darker than any terminal background, so a lighter strip below the bar reads as the bar
                // floating loose. It is a wrapper rather than a modifier handed to `AuxiliaryKeyBar`,
                // which paints its own background over whatever the caller passes — whether the band
                // came out painted would then depend on an ordering that lives in the bar, not here.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(LimentyColors.Surface)
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing
                                .union(WindowInsets.mandatorySystemGestures)
                                .only(WindowInsetsSides.Bottom),
                        ),
                ) {
                    AuxiliaryKeyBar(
                        keys = preferences.keySet.scrolling,
                        pinnedKeys = preferences.keySet.pinned,
                        onKeyPressed = { key ->
                            val events = key.toEvents()
                            if (events.isNotEmpty()) {
                                log.d("aux.press", "label" to key.label, "steps" to events.size)
                                pipeline.send(events)
                            }
                            terminalView?.requestFocus()
                        },
                        switcher = KeySetSwitcher(
                            index = preferences.keySetIndex,
                            count = preferences.keySets.size,
                            name = preferences.keySet.name,
                            onSwitch = { delta ->
                                // Positions only: a set's name is the owner's words, and stays out of the log.
                                log.d(
                                    "aux.keySet",
                                    "index" to preferences.switchKeySet(delta).keySetIndex,
                                    "count" to preferences.keySets.size,
                                )
                                onKeySetSwitched(delta)
                            },
                        ),
                        groups = keyGroups,
                    )
                }
            }
        }

        RedactedCover(
            locked = locked,
            seed = session.hostId,
            palette = preferences.palette,
            lineHeight = with(density) {
                (preferences.typography.fontSizeSp * preferences.typography.lineHeight).sp.toDp()
            },
            modifier = Modifier.fillMaxSize(),
            contentPadding = WindowInsets.safeDrawing
                .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top).asPaddingValues(),
            glyphInset = 16.dp,
        )

        val current = state
        val prompt: @Composable (Boolean) -> Unit = { rejected ->
            PasswordPromptOverlay(
                account = passwordPrompt.account.ifBlank { session.hostName },
                keepsPassword = passwordPrompt.keepsPassword,
                lost = passwordPrompt.lost,
                noScreenLock = passwordPrompt.noScreenLock,
                rejected = rejected,
                password = typedPassword,
                onPasswordChange = { typedPassword = it },
                onConnect = {
                    val entered = typedPassword
                    typedPassword = ""
                    onConnectWithPassword(entered)
                },
                onBack = leavePrompt,
            )
        }
        when {
            // Nothing is asked or reported behind the bars: what an overlay says is about the session.
            locked -> Unit
            // Asked before anything is dialled: the session is still Idle, and nothing is known about
            // whether the host is reachable. Ahead of the connecting overlay, which Idle also gets.
            current is ConnectionState.Idle && passwordPrompt.awaiting ->
                prompt(false)
            // Idle as well as Connecting: the password is fetched off the main thread after the
            // screen has already changed, and a terminal sitting behind nothing at all for that
            // moment looked like a connection that had silently failed. Authenticating too: a
            // server slow to refuse a password left a blank screen with no way to cancel.
            current is ConnectionState.Idle ||
                current is ConnectionState.Connecting ||
                current is ConnectionState.Authenticating ->
                ConnectingOverlay(session.hostName, onCancel = onCancelConnect)
            current is ConnectionState.Disconnected && current.error == null ->
                DisconnectedOverlay(session.hostName, onReconnect = onReconnect, onBack = onBack)
            // Authentication is the one failure the user can fix without leaving the terminal, so
            // it gets a field rather than a message telling them to go back and edit the host.
            current is ConnectionState.Disconnected && current.error is TransportError.Authentication ->
                prompt(true)
            current is ConnectionState.Disconnected && current.error is TransportError.HostKeyMismatch ->
                HostKeyMismatchOverlay(
                    hostName = session.hostName,
                    error = current.error as TransportError.HostKeyMismatch,
                    onBack = onBack,
                )
            current is ConnectionState.Disconnected ->
                ConnectionFailedOverlay(
                    hostName = session.hostName,
                    error = current.error!!,
                    wasConnected = session.connectedFor() != null,
                    onRetry = onReconnect,
                    onBack = onBack,
                )
            else -> Unit
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("terminal", text))
    TermLog.logger(LogTags.CLIPBOARD).i("copy", "length" to text.length)
}

/**
 * Hands a link to whatever the user has set to open it, and says whether anything took it.
 *
 * BROWSABLE limits the candidates to activities that agreed to be opened from a link; without it
 * a crafted address printed by the remote could reach an activity that never expected one.
 */
private fun openLink(context: Context, url: String): Boolean {
    val log = TermLog.logger(LogTags.TERMINAL)
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url).normalizeScheme())
        .addCategory(Intent.CATEGORY_BROWSABLE)
    return try {
        context.startActivity(intent)
        log.i("link.open", "length" to url.length)
        true
    } catch (_: ActivityNotFoundException) {
        log.w("link.noHandler", "length" to url.length)
        false
    }
}

private fun pasteFromClipboard(context: Context): String? {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return null
    val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
    TermLog.logger(LogTags.CLIPBOARD).i("paste", "length" to (text?.length ?: 0))
    return text
}
