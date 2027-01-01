package app.shilex.android

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.shilex.android.assistant.Phase
import app.shilex.android.assistant.VoiceService
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.local.LocalPhase
import app.shilex.android.local.LocalTurn
import app.shilex.android.orb.FloatingOrb
import app.shilex.android.orb.HomeAssistOrb
import app.shilex.android.ui.Accent
import app.shilex.android.ui.Muted
import app.shilex.android.ui.ShilexTheme
import app.shilex.android.ui.Surface
import app.shilex.android.ui.TypeField
import app.shilex.android.ui.Warning

/**
 * Compact bottom assistant overlay launched when JARVIS is the phone's Default Assistant
 * (long-press Home / corner swipe). Keeps the current app visible above, animates the Orb at
 * the bottom, and hands off to [FloatingOrb] over other apps so the conversation continues
 * seamlessly while using other apps.
 */
class AssistActivity : ComponentActivity() {
    private var startFullScreenCounter by androidx.compose.runtime.mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.getBooleanExtra(EXTRA_START_FULLSCREEN, false) == true) {
            startFullScreenCounter++
        }
        runCatching { WindowCompat.setDecorFitsSystemWindows(window, false) }
        runCatching {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setBackgroundDrawableResource(android.R.color.transparent)
            window.attributes = window.attributes.apply { dimAmount = 0f }
        }
        setContent {
            ShilexTheme {
                AssistBottomDock(
                    startFullScreenTrigger = startFullScreenCounter,
                    onDismissKeepRunning = { finish() },
                    onStopAndClose = {
                        runCatching { VoiceSession.get(this).stop("assist close") }
                        runCatching { LocalTurn.get(this).stop() }
                        finish()
                    },
                    onOpenApp = {
                        runCatching {
                            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.onFailure {
                            Diag.w("assist: failed opening MainActivity (${it.javaClass.simpleName})")
                        }
                        finish()
                    },
                    onRequestOverlay = {
                        app.shilex.android.permissions.PermissionManager.openOverlaySettings(this)
                    },
                )
            }
        }
        window?.decorView?.post { activateAssistant() } ?: activateAssistant()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_START_FULLSCREEN, false)) {
            startFullScreenCounter++
        }
        window?.decorView?.post { activateAssistant() } ?: activateAssistant()
    }

    override fun onResume() {
        super.onResume()
    }

    override fun onStop() {
        super.onStop()
        runCatching { FloatingOrb.sync(this) }
    }

    private fun activateAssistant() {
        if (isFinishing || isDestroyed) return
        val micAllowed = runCatching {
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!micAllowed) return
        val keyguard = runCatching { getSystemService(KeyguardManager::class.java) }.getOrNull()
        if (keyguard == null || !keyguard.isKeyguardLocked) {
            beginListening()
            return
        }
        runCatching {
            keyguard.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() {
                        if (!isFinishing && !isDestroyed) beginListening()
                    }
                },
            )
        }.onFailure { err ->
            Diag.w("assist: requestDismissKeyguard failed (${err.javaClass.simpleName})")
        }
    }

    private fun beginListening() {
        runCatching {
            val session = VoiceSession.get(this)
            val local = LocalTurn.get(this)
            when {
                session.active || local.active -> Unit
                session.state.value.hasKey -> session.start()
                local.start(fromWake = false) -> Unit
            }
        }.onFailure { err ->
            Diag.w("assist: beginListening failed (${err.javaClass.simpleName}: ${err.message})")
        }
    }

    companion object {
        const val EXTRA_START_FULLSCREEN = "app.shilex.android.extra.START_FULLSCREEN"
    }
}

@Composable
private fun AssistBottomDock(
    startFullScreenTrigger: Int,
    onDismissKeepRunning: () -> Unit,
    onStopAndClose: () -> Unit,
    onOpenApp: () -> Unit,
    onRequestOverlay: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val session = remember { VoiceSession.get(context) }
    val local = remember { LocalTurn.get(context) }
    val state by session.state.collectAsStateWithLifecycle()
    val localPhase by local.phase.collectAsStateWithLifecycle()
    val level by session.level.collectAsStateWithLifecycle()
    var micAllowed by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micAllowed = granted
        if (granted) {
            when {
                state.hasKey -> session.start()
                else -> local.start(fromWake = false)
            }
        }
    }
    val askForTool = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        session.permissionAnswered(granted)
    }
    androidx.compose.runtime.LaunchedEffect(state.permissionNeeded) {
        state.permissionNeeded?.let(askForTool::launch)
    }

    val phase = when {
        state.phase == Phase.Listening && !state.micActive -> Phase.Off
        state.phase != Phase.Off -> state.phase
        localPhase == LocalPhase.Listening -> Phase.Listening
        localPhase == LocalPhase.Doing -> Phase.Connecting
        localPhase == LocalPhase.Speaking -> Phase.Speaking
        else -> Phase.Off
    }
    val active = phase != Phase.Off
    val latestLine = state.lines.lastOrNull()?.text
    val statusText = when {
        !micAllowed -> "Allow microphone to talk"
        state.problem != null && !active -> state.problem!!
        !state.hasKey && !active && local.recogniser() == null -> "Add your Gemini key in settings to chat"
        phase == Phase.Connecting -> "Connecting…"
        phase == Phase.Listening -> "Listening… tap anime for Full screen"
        phase == Phase.Speaking -> "Speaking… tap anime for Full screen"
        state.phase == Phase.Listening && !state.micActive -> "Type below, or tap anime"
        else -> "Tap anime to talk or open Full screen"
    }

    val prefs = remember { app.shilex.android.data.Settings(context) }
    var avatarStyle by remember { mutableStateOf(prefs.avatarStyle) }
    var assistantCategory by remember { mutableStateOf(prefs.assistantCategory) }
    var avatarCharacterId by remember { mutableStateOf(prefs.activeAvatarCharacterId()) }
    var assistantAvatarSize by remember { mutableStateOf(prefs.assistantAvatarSize) }
    var roamEnabled by remember { mutableStateOf(prefs.companionRoamEnabled) }
    androidx.compose.runtime.DisposableEffect(prefs) {
        val listener = prefs.watch {
            avatarStyle = prefs.avatarStyle
            assistantCategory = prefs.assistantCategory
            avatarCharacterId = prefs.activeAvatarCharacterId()
            assistantAvatarSize = prefs.assistantAvatarSize
            roamEnabled = prefs.companionRoamEnabled
        }
        onDispose { prefs.unwatch(listener) }
    }

    var isFullScreen by remember { mutableStateOf(startFullScreenTrigger > 0) }
    var showAnimeActions by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(startFullScreenTrigger) {
        if (startFullScreenTrigger > 0) {
            isFullScreen = true
            showAnimeActions = false
        }
    }
    androidx.compose.runtime.LaunchedEffect(showAnimeActions) {
        if (showAnimeActions) {
            kotlinx.coroutines.delay(5_500L)
            showAnimeActions = false
        }
    }

    val lastAssistantReply = state.lines.lastOrNull { !it.fromUser }?.text.orEmpty()
    val lastUserMessage = state.lines.lastOrNull { it.fromUser }?.text.orEmpty()
    val onAvatarTap: () -> Unit = {
        when {
            !micAllowed -> askMic.launch(Manifest.permission.RECORD_AUDIO)
            phase == Phase.Speaking && session.active -> session.interrupt("assist orb")
            !active && state.hasKey -> session.start()
            !active && local.start(fromWake = false) -> Unit
            !state.hasKey -> onOpenApp()
            else -> session.stop("assist orb")
        }
    }

    if (isFullScreen && avatarStyle == app.shilex.android.data.AvatarStyle.Anime) {
        app.shilex.android.ui.FullScreenAnimeStage(
            category = assistantCategory,
            characterId = avatarCharacterId,
            phase = phase,
            level = level,
            latestLine = latestLine,
            latestAssistantReply = lastAssistantReply,
            latestUserMessage = lastUserMessage,
            statusText = statusText,
            hasProblem = state.problem != null,
            active = active,
            onAvatarTap = onAvatarTap,
            onStopAndClose = onStopAndClose,
            onExitFullScreen = { isFullScreen = false },
            onRequestOverlayPermission = onRequestOverlay,
        )
        return
    }

    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    Box(
        Modifier
            .fillMaxSize()
            .clickable(remember { MutableInteractionSource() }, indication = null) {
                onDismissKeepRunning()
            },
    ) {
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clickable(remember { MutableInteractionSource() }, indication = null) { /* consume touches on dock */ },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AnimatedVisibility(visible = !imeVisible) {
                BoxWithConstraints(
                    Modifier
                        .fillMaxWidth()
                        .testTag("assist_bottom_orb")
                        .semantics { contentDescription = "${Branding.ASSISTANT_NAME}: $statusText" }
                        .clickable(remember { MutableInteractionSource() }, indication = null) {
                            if (avatarStyle == app.shilex.android.data.AvatarStyle.Anime) {
                                showAnimeActions = !showAnimeActions
                            } else {
                                onAvatarTap()
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val isAnime = avatarStyle == app.shilex.android.data.AvatarStyle.Anime
                    val config = androidx.compose.ui.platform.LocalConfiguration.current
                    val frameSpec = remember(maxWidth, config.screenHeightDp, assistantAvatarSize, isAnime) {
                        app.shilex.android.ui.AssistantOverlayFraming.computeAssistDock(
                            availableWidthDp = maxWidth.value,
                            availableHeightDp = config.screenHeightDp.toFloat(),
                            avatarSize = assistantAvatarSize,
                            isAnime = isAnime,
                        )
                    }
                    if (isAnime) {
                        val activeSpec = remember(assistantCategory, avatarCharacterId) {
                            app.shilex.android.ui.AnimeCharacterCatalog.resolve(assistantCategory, avatarCharacterId)
                        }
                        val visualTheme = remember(activeSpec.id) {
                            app.shilex.android.ui.AvatarConfigRegistry.themeFor(activeSpec)
                        }
                        Box(
                            modifier = Modifier
                                .padding(
                                    horizontal = frameSpec.safeMarginHorizontalDp.dp,
                                    vertical = frameSpec.safeMarginBottomDp.dp,
                                )
                                .size(width = frameSpec.widthDp.dp, height = frameSpec.heightDp.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            app.shilex.android.ui.AnimeGlowBackdrop(
                                primaryGlow = activeSpec.glowPrimary,
                                secondaryGlow = activeSpec.glowSecondary,
                                accentGlow = visualTheme.accentAura,
                                gradientTop = visualTheme.gradientTop,
                                gradientMid = visualTheme.gradientMid,
                                gradientBottom = visualTheme.gradientBottom,
                                phase = phase,
                                transparentOverlay = true,
                                modifier = Modifier.fillMaxSize(),
                            )
                            app.shilex.android.ui.AnimeTalkingAvatar(
                                category = assistantCategory,
                                characterId = avatarCharacterId,
                                phase = phase,
                                level = level,
                                latestReply = lastAssistantReply,
                                latestUserMessage = lastUserMessage,
                                contentDescription = "${Branding.ASSISTANT_NAME}: $statusText",
                                modifier = Modifier.fillMaxSize(),
                            )
                            androidx.compose.animation.AnimatedVisibility(
                                visible = showAnimeActions,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 8.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .background(
                                            androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.72f),
                                            RoundedCornerShape(999.dp),
                                        )
                                        .border(
                                            1.dp,
                                            androidx.compose.ui.graphics.Color.White.copy(alpha = 0.24f),
                                            RoundedCornerShape(999.dp),
                                        )
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    TextButton(
                                        onClick = {
                                            showAnimeActions = false
                                            isFullScreen = true
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("assist_fullscreen_button")
                                            .semantics { contentDescription = "Full Screen" },
                                    ) {
                                        Icon(
                                            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_fullscreen),
                                            contentDescription = null,
                                            tint = androidx.compose.ui.graphics.Color.White,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.size(4.dp))
                                        Text(
                                            text = "Full",
                                            color = androidx.compose.ui.graphics.Color.White,
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            showAnimeActions = false
                                            if (!roamEnabled && !FloatingOrb.allowed(context)) {
                                                onRequestOverlay()
                                            } else {
                                                val next = !roamEnabled
                                                prefs.companionRoamEnabled = next
                                                roamEnabled = next
                                                FloatingOrb.sync(context)
                                            }
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("assist_roam_toggle_button")
                                            .semantics { contentDescription = if (roamEnabled) "Turn off roam over apps" else "Roam over apps" },
                                    ) {
                                        Text(
                                            text = if (roamEnabled) "Roam ON" else "Roam",
                                            color = if (roamEnabled) activeSpec.glowPrimary else androidx.compose.ui.graphics.Color.White,
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                    }
                                    FilledIconButton(
                                        onClick = {
                                            showAnimeActions = false
                                            onAvatarTap()
                                        },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("assist_voice_action_button"),
                                        colors = IconButtonDefaults.filledIconButtonColors(
                                            containerColor = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.16f),
                                            contentColor = androidx.compose.ui.graphics.Color.White,
                                        ),
                                    ) {
                                        Icon(
                                            imageVector = if (active) Icons.Filled.Close else app.shilex.android.ui.MicIcon,
                                            contentDescription = if (phase == Phase.Speaking) "Interrupt" else if (active) "Mute mic" else "Talk",
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        HomeAssistOrb(
                            phase = phase,
                            level = level,
                            modifier = Modifier.size(frameSpec.widthDp.dp).aspectRatio(1f),
                        )
                    }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Surface.copy(alpha = 0.92f), RoundedCornerShape(24.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(24.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        Branding.ASSISTANT_NAME,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        latestLine ?: statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.problem != null && !active) Warning else Muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (active) {
                    FilledIconButton(
                        onClick = onStopAndClose,
                        modifier = Modifier.size(48.dp).testTag("assist_stop_button"),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Stop")
                    }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Surface.copy(alpha = 0.92f), RoundedCornerShape(24.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(24.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TypeField(Modifier.weight(1f))
                if (!micAllowed) {
                    TextButton(onClick = { askMic.launch(Manifest.permission.RECORD_AUDIO) }) {
                        Text("Allow mic", color = Accent)
                    }
                } else if (!FloatingOrb.allowed(context)) {
                    TextButton(
                        onClick = onRequestOverlay,
                        modifier = Modifier.testTag("assist_overlay_button"),
                    ) {
                        Text("Float over apps", color = Accent)
                    }
                } else if (!state.hasKey) {
                    TextButton(onClick = onOpenApp) {
                        Text("Add key", color = Accent)
                    }
                }
            }
        }
    }
}
