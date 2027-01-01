package app.shilex.android.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.core.content.ContextCompat
import app.shilex.android.Branding
import app.shilex.android.assistant.ChatMessageCommandParser
import app.shilex.android.assistant.Line
import app.shilex.android.assistant.ParsedChatMessage
import app.shilex.android.assistant.Phase
import app.shilex.android.assistant.UiState
import app.shilex.android.data.NetworkQuality
import app.shilex.android.learn.HabitKeys
import app.shilex.android.local.ActivityLog
import app.shilex.android.local.LocalCommand
import app.shilex.android.local.LocalPhase
import app.shilex.android.local.MediaKey
import app.shilex.android.notify.BusyCallState
import app.shilex.android.task.Task
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width

/** What the assistant is doing, in words and a colour, from the session and the local turn. */
private data class Status(
    val title: String,
    val hint: String,
    val badge: String,
    val orb: Phase,
    val live: Boolean,
    val warnBadge: Boolean = false,
)

private fun status(state: UiState, local: LocalPhase, session: Boolean, userName: String, assistantName: String): Status {
    val net = state.networkQuality
    return when {
        local == LocalPhase.Listening -> Status("Listening", "Say a command. Simple ones run on this phone.", "On phone", Phase.Listening, true)
        local == LocalPhase.Doing -> Status("Working", "Doing it on this phone.", "On phone", Phase.Connecting, true)
        local == LocalPhase.Speaking -> Status("Speaking", "Tap the orb to interrupt.", "On phone", Phase.Speaking, true)
        state.phase == Phase.Connecting && net == NetworkQuality.Offline -> Status(
            "No internet",
            "Waiting for internet… Phone controls still work offline.",
            "Offline",
            Phase.Connecting,
            true,
            warnBadge = true,
        )
        state.phase == Phase.Connecting && net == NetworkQuality.Poor -> Status(
            "Connecting",
            "Weak network — optimizing for low bandwidth…",
            "Weak net",
            Phase.Connecting,
            true,
            warnBadge = true,
        )
        state.phase == Phase.Connecting -> Status("Thinking", "Connecting to Gemini…", "Gemini", Phase.Connecting, true)
        state.phase == Phase.Listening && state.micActive -> Status(
            "Listening",
            if (net == NetworkQuality.Poor) "Weak network — keeping audio smooth." else "Talk any time, in your language.",
            if (net == NetworkQuality.Poor) "Weak net" else "Gemini",
            Phase.Listening,
            true,
            warnBadge = net == NetworkQuality.Poor,
        )
        state.phase == Phase.Listening -> Status(
            "Text chat",
            if (net == NetworkQuality.Offline) "No internet — phone commands still work." else "Type below — mic is off. Tap the mic to talk.",
            if (net == NetworkQuality.Offline) "Offline" else "Text",
            Phase.Off,
            false,
            warnBadge = net != NetworkQuality.Good,
        )
        state.phase == Phase.Speaking -> Status("Speaking", "Speak or tap the orb to interrupt.", "Gemini", Phase.Speaking, true)
        session && state.problem == null -> Status(
            "Active",
            "The screen stays on. Tap the mic or use the Home button for the next command.",
            "$assistantName active",
            Phase.Off,
            false,
        )
        else -> Status(
            if (state.problem == null && userName.isNotBlank()) "Hi, $userName" else "Standby",
            state.problem ?: when (net) {
                NetworkQuality.Offline -> "No internet — phone controls still work."
                NetworkQuality.Poor -> "Weak network detected. Phone controls are instant."
                NetworkQuality.Good -> "Tap the mic to talk."
            },
            when (net) {
                NetworkQuality.Offline -> "Offline"
                NetworkQuality.Poor -> "Weak net"
                NetworkQuality.Good -> "Standby"
            },
            Phase.Off,
            false,
            warnBadge = net != NetworkQuality.Good,
        )
    }
}

@Composable
fun HomeScreen(
    state: UiState,
    localPhase: LocalPhase,
    level: Float,
    task: Task?,
    activity: List<ActivityLog.Entry>,
    wakeOn: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onInterrupt: () -> Unit,
    onClearChat: () -> Unit = {},
    onMicDenied: () -> Unit,
    onPermissionAnswered: (Boolean) -> Unit,
    onQuick: (LocalCommand) -> String,
    onSeeActivity: () -> Unit,
    favourites: List<LocalCommand> = emptyList(),
    userName: String = "",
    assistantName: String = Branding.ASSISTANT_NAME,
    assistantCategory: app.shilex.android.data.AssistantCategory = app.shilex.android.data.AssistantCategory.Male,
    avatarStyle: app.shilex.android.data.AvatarStyle = app.shilex.android.data.AvatarStyle.Orb,
    avatarCharacterId: String? = null,
    busyCallState: BusyCallState = BusyCallState(),
    onTakeOverCall: () -> Unit = {},
    onEndBusyCall: () -> Unit = {},
    onDismissBusySummary: () -> Unit = {},
    updateState: app.shilex.android.update.UpdateUiState = app.shilex.android.update.UpdateUiState(),
    onUpdateArrowClick: () -> Unit = {},
) {
    val context = LocalContext.current
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onStart() else onMicDenied()
    }
    val askForTool = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), onPermissionAnswered)
    LaunchedEffect(state.permissionNeeded) {
        state.permissionNeeded?.let(askForTool::launch)
    }
    val startListening = {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) onStart() else askMic.launch(Manifest.permission.RECORD_AUDIO)
    }
    val session by app.shilex.android.control.ControlSession.active.collectAsStateWithLifecycle()
    val now = status(state, localPhase, session, userName, assistantName)
    val problem = state.problem != null && !now.live
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val hasChat = state.lines.isNotEmpty()
    val recentTask = task?.takeIf { now.live || System.currentTimeMillis() - it.at < TASK_SHOWN_MS }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(assistantName, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (hasChat && !now.live) {
                TextButton(
                    onClick = onClearChat,
                    modifier = Modifier.testTag("clear_chat_button"),
                ) { Text("Clear") }
            }
            UpdateArrowButton(
                hasUpdate = updateState.hasUpdateBadge,
                busy = updateState.isBusy,
                onClick = onUpdateArrowClick,
            )
            Spacer(Modifier.width(4.dp))
            Pill(
                now.badge,
                when {
                    state.networkQuality == NetworkQuality.Offline -> MaterialTheme.colorScheme.error
                    now.warnBadge -> Warning
                    now.live -> Accent
                    else -> Muted
                },
            )
        }

        // Hide the animated orb/avatar while the soft keyboard is open so typing and chat stay fully visible.
        AnimatedVisibility(
            visible = !imeVisible,
            modifier = if (!hasChat) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth(),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .then(if (!hasChat) Modifier.fillMaxSize() else Modifier.padding(vertical = 8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                val isAnime = avatarStyle == app.shilex.android.data.AvatarStyle.Anime
                val homePrefs = remember { app.shilex.android.data.Settings(context) }
                var assistantAvatarSize by remember { mutableStateOf(homePrefs.assistantAvatarSize) }
                androidx.compose.runtime.DisposableEffect(homePrefs) {
                    val listener = homePrefs.watch {
                        assistantAvatarSize = homePrefs.assistantAvatarSize
                    }
                    onDispose { homePrefs.unwatch(listener) }
                }
                val homeFrame = remember(hasChat, assistantAvatarSize, isAnime) {
                    AssistantOverlayFraming.computeHomeStage(
                        hasChat = hasChat,
                        avatarSize = assistantAvatarSize,
                        isAnime = isAnime,
                    )
                }
                val orbModifier = Modifier
                    .size(width = homeFrame.widthDp.dp, height = homeFrame.heightDp.dp)
                    .testTag("jarvis_orb")
                    .semantics { contentDescription = "$assistantName: ${now.title}" }
                    .clickable(remember { MutableInteractionSource() }, indication = null) {
                        when {
                            state.phase == Phase.Off && localPhase == LocalPhase.Idle -> startListening()
                            state.phase == Phase.Listening && !state.micActive -> startListening()
                            state.phase == Phase.Speaking || localPhase == LocalPhase.Speaking -> onInterrupt()
                            else -> Unit
                        }
                    }
                if (isAnime) {
                    val lastAssistantReply = state.lines.lastOrNull { !it.fromUser }?.text.orEmpty()
                    val lastUserMessage = state.lines.lastOrNull { it.fromUser }?.text.orEmpty()
                    val spec = remember(assistantCategory, avatarCharacterId) {
                        AnimeCharacterCatalog.resolve(assistantCategory, avatarCharacterId)
                    }
                    val visualTheme = remember(spec.id) {
                        AvatarConfigRegistry.themeFor(spec)
                    }
                    var roamEnabled by remember { mutableStateOf(homePrefs.companionRoamEnabled) }
                    androidx.compose.runtime.DisposableEffect(homePrefs) {
                        val l = homePrefs.watch { roamEnabled = homePrefs.companionRoamEnabled }
                        onDispose { homePrefs.unwatch(l) }
                    }
                    Box(
                        modifier = orbModifier
                            .border(
                                width = 1.dp,
                                brush = androidx.compose.ui.graphics.Brush.linearGradient(
                                    colors = listOf(
                                        spec.glowPrimary.copy(alpha = 0.48f),
                                        visualTheme.accentAura.copy(alpha = 0.35f),
                                        spec.glowSecondary.copy(alpha = 0.42f),
                                    ),
                                ),
                                shape = RoundedCornerShape(32.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(32.dp)),
                        ) {
                            AnimeGlowBackdrop(
                                primaryGlow = spec.glowPrimary,
                                secondaryGlow = spec.glowSecondary,
                                accentGlow = visualTheme.accentAura,
                                gradientTop = visualTheme.gradientTop,
                                gradientMid = visualTheme.gradientMid,
                                gradientBottom = visualTheme.gradientBottom,
                                phase = now.orb,
                                transparentOverlay = false,
                                showFloorShadow = !hasChat,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        AnimeTalkingAvatar(
                            category = assistantCategory,
                            characterId = avatarCharacterId,
                            phase = now.orb,
                            level = level,
                            latestReply = lastAssistantReply,
                            latestUserMessage = lastUserMessage,
                            contentDescription = "$assistantName: ${now.title}",
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (!hasChat) {
                            Row(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 10.dp)
                                    .background(
                                        androidx.compose.ui.graphics.Color(0xFF0A0F1E).copy(alpha = 0.72f),
                                        RoundedCornerShape(999.dp),
                                    )
                                    .border(
                                        1.dp,
                                        spec.glowPrimary.copy(alpha = 0.42f),
                                        RoundedCornerShape(999.dp),
                                    )
                                    .padding(horizontal = 4.dp, vertical = 1.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                TextButton(
                                    onClick = {
                                        runCatching {
                                            context.startActivity(
                                                android.content.Intent(context, app.shilex.android.AssistActivity::class.java)
                                                    .putExtra(app.shilex.android.AssistActivity.EXTRA_START_FULLSCREEN, true)
                                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP),
                                            )
                                        }
                                    },
                                    modifier = Modifier
                                        .testTag("home_fullscreen_button")
                                        .semantics { contentDescription = "Open full screen anime" },
                                ) {
                                    Icon(
                                        painter = androidx.compose.ui.res.painterResource(app.shilex.android.R.drawable.ic_fullscreen),
                                        contentDescription = null,
                                        tint = androidx.compose.ui.graphics.Color.White,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.size(4.dp))
                                    Text(
                                        text = "Full",
                                        color = androidx.compose.ui.graphics.Color.White,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        if (!roamEnabled && !app.shilex.android.orb.FloatingOrb.allowed(context)) {
                                            runCatching {
                                                context.startActivity(
                                                    android.content.Intent(
                                                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                        android.net.Uri.parse("package:${context.packageName}"),
                                                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                                )
                                            }
                                            android.widget.Toast.makeText(
                                                context,
                                                "Allow Display over other apps to let ${spec.name} roam!",
                                                android.widget.Toast.LENGTH_SHORT,
                                            ).show()
                                        } else {
                                            val next = !roamEnabled
                                            homePrefs.companionRoamEnabled = next
                                            roamEnabled = next
                                            app.shilex.android.orb.FloatingOrb.sync(context)
                                            android.widget.Toast.makeText(
                                                context,
                                                if (next) "Roam ON — exit app to watch ${spec.name} play!" else "Roam OFF",
                                                android.widget.Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    },
                                    modifier = Modifier
                                        .testTag("home_roam_toggle_button")
                                        .semantics { contentDescription = if (roamEnabled) "Disable roaming over apps" else "Enable roaming over apps" },
                                ) {
                                    Text(
                                        text = if (roamEnabled) "Roam ON" else "Roam",
                                        color = if (roamEnabled) spec.glowPrimary else androidx.compose.ui.graphics.Color.White,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Orb(
                        phase = now.orb,
                        level = level,
                        modifier = orbModifier,
                    )
                }
            }
        }

        if (!imeVisible || !hasChat) {
            if (!imeVisible) {
                AnimatedContent(now.title, label = "status") { title ->
                    Text(title, style = MaterialTheme.typography.displaySmall, modifier = Modifier.fillMaxWidth())
                }
                Text(
                    now.hint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (problem) Warning else Muted,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = if (hasChat) 10.dp else 16.dp),
                )
            }
            recentTask?.let { TaskCard(it, Modifier.padding(bottom = 8.dp)) }
            BusyCallCard(
                busyCallState = busyCallState,
                assistantName = assistantName,
                onTakeOver = onTakeOverCall,
                onEndCall = onEndBusyCall,
                onDismissSummary = onDismissBusySummary,
            )
            val deniedPerms by app.shilex.android.permissions.PermissionManager.permanentlyDenied.collectAsStateWithLifecycle()
            if (deniedPerms.isNotEmpty()) {
                val labels = app.shilex.android.permissions.PermissionManager.summarizedLabels(deniedPerms)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .testTag("permanently_denied_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "$labels denied — allow in App Info if needed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    TextButton(
                        onClick = { app.shilex.android.permissions.PermissionManager.openAppInfo(context) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("permanently_denied_app_info"),
                    ) {
                        Text("App Info")
                    }
                }
            }
        }

        if (hasChat) {
            Conversation(state.lines, imeVisible, assistantName, Modifier.fillMaxWidth().weight(1f))
        } else if (imeVisible) {
            // Keep the whole page above the keyboard scrollable while typing before a chat starts.
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 8.dp, bottom = 8.dp),
            ) {
                Text(
                    if (userName.isNotBlank()) "Hi $userName — type a message or command below." else "Type a message or command below.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Muted,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                QuickActions(onQuick, favourites)
                Spacer(Modifier.height(16.dp))
                Recent(activity.take(2), onSeeActivity)
            }
        } else {
            QuickActions(onQuick, favourites)
            Spacer(Modifier.height(16.dp))
            Recent(activity.take(2), onSeeActivity)
        }

        Row(
            Modifier.fillMaxWidth().padding(vertical = if (imeVisible) 8.dp else 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val live = now.live
            TypeField(Modifier.weight(1f), assistantName = assistantName)
            FilledIconButton(
                onClick = { if (live) onStop() else startListening() },
                modifier = Modifier.size(if (imeVisible) 52.dp else 64.dp).testTag("mic_toggle_button"),
                colors = if (live) {
                    IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurface)
                } else {
                    IconButtonDefaults.filledIconButtonColors()
                },
            ) {
                Icon(if (live) Icons.Filled.Close else MicIcon, contentDescription = if (live) "Stop" else "Talk", modifier = Modifier.size(if (imeVisible) 24.dp else 30.dp))
            }
        }
    }
}

@Composable
private fun QuickActions(onQuick: (LocalCommand) -> String, favourites: List<LocalCommand>) {
    var torchOn by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf<String?>(null) }
    val learned = favourites.mapNotNull { command -> HabitKeys.key(command)?.let { HabitKeys.describe(it).replaceFirstChar(Char::uppercase) to { command } } }
    val defaults = listOf(
        (if (torchOn) "Torch off" else "Torch") to {
            torchOn = !torchOn
            LocalCommand.Torch(torchOn)
        },
        "Battery" to { LocalCommand.Battery },
        "Time" to { LocalCommand.Time },
        "Pause" to { LocalCommand.Media(MediaKey.Pause) },
    )
    val actions = (learned + defaults.filter { d -> learned.none { it.first.startsWith(d.first, ignoreCase = true) } }).take(4)
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            actions.forEach { (label, command) ->
                Box(
                    Modifier
                        .weight(1f)
                        .background(Surface, MaterialTheme.shapes.small)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)
                        .clickable { answer = onQuick(command()) }
                        .padding(vertical = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }
        answer?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(top = 8.dp, start = 4.dp)) }
    }
}

@Composable
private fun Recent(entries: List<ActivityLog.Entry>, onSeeAll: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("RECENT", style = MaterialTheme.typography.titleSmall, color = Muted, modifier = Modifier.weight(1f).padding(start = 4.dp))
        TextButton(onClick = onSeeAll) { Text("See all") }
    }
    if (entries.isEmpty()) {
        Text("Nothing yet. What you ask shows up here.", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(start = 4.dp))
    }
    entries.forEach { ActivityRow(it) }
}

@Composable
private fun Conversation(lines: List<Line>, imeVisible: Boolean, assistantName: String, modifier: Modifier) {
    val list = rememberLazyListState()
    val clipboard = LocalClipboardManager.current
    var copiedKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(copiedKey) {
        if (copiedKey != null) {
            delay(COPIED_FEEDBACK_MS)
            copiedKey = null
        }
    }

    LaunchedEffect(lines.size, lines.lastOrNull()?.text, lines.lastOrNull()?.commands, imeVisible) {
        if (lines.isNotEmpty()) list.animateScrollToItem(lines.lastIndex)
    }
    LazyColumn(
        modifier.testTag("chat_conversation_list"),
        state = list,
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items(lines, key = { it.id }) { line ->
            val parsed = if (line.fromUser) {
                ParsedChatMessage(proseText = line.text, commands = emptyList())
            } else {
                remember(line.id, line.text, line.commands) {
                    ChatMessageCommandParser.parse(line.text, line.commands)
                }
            }
            val msgCopyKey = "msg_${line.id}"
            val msgCopied = copiedKey == msgCopyKey
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = if (line.fromUser) Alignment.End else Alignment.Start,
            ) {
                Text(
                    text = if (line.fromUser) "You" else assistantName,
                    style = MaterialTheme.typography.labelMedium,
                    color = Muted,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
                if (parsed.proseText.isNotBlank() || parsed.commands.isEmpty()) {
                    SelectionContainer {
                        Text(
                            parsed.proseText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (line.fromUser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .widthIn(max = 300.dp)
                                .background(if (line.fromUser) Accent else Surface, RoundedCornerShape(16.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                    TextButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(parsed.proseText))
                            copiedKey = msgCopyKey
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("copy_message_button_${line.id}"),
                    ) {
                        Icon(
                            imageVector = if (msgCopied) Icons.Filled.Check else CopyIcon,
                            contentDescription = if (msgCopied) "Message copied" else "Copy message",
                            tint = if (msgCopied) Accent else Muted,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.size(4.dp))
                        Text(
                            text = if (msgCopied) "Copied" else "Copy",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (msgCopied) Accent else Muted,
                        )
                    }
                }
                if (parsed.commands.isNotEmpty()) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = if (parsed.proseText.isNotBlank()) 4.dp else 2.dp, bottom = 6.dp),
                    ) {
                        parsed.commands.forEachIndexed { idx, cmd ->
                            val cmdCopyKey = "cmd_${line.id}_$idx"
                            val cmdCopied = copiedKey == cmdCopyKey
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 320.dp)
                                    .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(14.dp))
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                                    .padding(start = 12.dp, end = 6.dp, top = 2.dp, bottom = 10.dp)
                                    .testTag("command_card_${line.id}_$idx"),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = if (parsed.commands.size > 1) "COMMAND ${idx + 1}" else "COMMAND",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Accent,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = {
                                            clipboard.setText(AnnotatedString(cmd))
                                            copiedKey = cmdCopyKey
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("copy_command_button_${line.id}_$idx"),
                                    ) {
                                        Icon(
                                            imageVector = if (cmdCopied) Icons.Filled.Check else CopyIcon,
                                            contentDescription = if (cmdCopied) "Command copied" else "Copy command",
                                            tint = if (cmdCopied) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.size(4.dp))
                                        Text(
                                            text = if (cmdCopied) "Copied" else "Copy",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (cmdCopied) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                SelectionContainer {
                                    Text(
                                        text = cmd,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(end = 6.dp)
                                            .testTag("command_text_${line.id}_$idx"),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BusyCallCard(
    busyCallState: BusyCallState,
    assistantName: String,
    onTakeOver: () -> Unit,
    onEndCall: () -> Unit,
    onDismissSummary: () -> Unit,
) {
    if (busyCallState.active) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.medium)
                .border(1.dp, Accent, MaterialTheme.shapes.medium)
                .padding(14.dp)
                .testTag("busy_call_banner"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Call, contentDescription = null, tint = Accent, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "$assistantName is talking: ${busyCallState.callerName}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            val showWarningStatus = busyCallState.uplinkSilenced || !busyCallState.speakerRouted || !busyCallState.remoteCallerVerified
            Text(
                if (busyCallState.uplinkSilenced || !busyCallState.speakerRouted) {
                    busyCallState.statusText
                } else {
                    busyCallState.callerMessages.lastOrNull()?.let { "Caller heard locally: \"$it\"" } ?: busyCallState.statusText
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (showWarningStatus) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                },
            )
            if (!busyCallState.remoteCallerVerified) {
                Text(
                    "Remote uplink unverified — Android blocks direct AI voice injection into cellular calls (local speaker only).",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("busy_call_uplink_warning"),
                )
            }
            if (busyCallState.routedDeviceLabel.isNotBlank()) {
                Text(
                    "Route: ${busyCallState.routedDeviceLabel} · ${busyCallState.routeState.name}" +
                        if (busyCallState.aecSafeMode) " · AEC-safe 72%" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onTakeOver,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("take_over_call_button"),
                ) { Text("Take over") }
                Button(
                    onClick = onEndCall,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("end_busy_call_button"),
                ) { Text("End call") }
            }
        }
        return
    }
    busyCallState.lastRecord?.let { record ->
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp)
                .background(Surface, MaterialTheme.shapes.medium)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .testTag("busy_call_summary_card"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Call handled · ${record.callerName} (${record.timeLabel})",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onDismissSummary,
                    modifier = Modifier.testTag("dismiss_busy_summary_button"),
                ) { Text("Dismiss") }
            }
            Text(record.summary, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

private const val TASK_SHOWN_MS = 2 * 60_000L
private const val COPIED_FEEDBACK_MS = 1_800L
