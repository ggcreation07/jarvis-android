package app.shilex.android.orb

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.shilex.android.AssistActivity
import app.shilex.android.Branding
import app.shilex.android.Diag
import app.shilex.android.MainActivity
import app.shilex.android.R
import app.shilex.android.assistant.Phase
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.data.AvatarStyle
import app.shilex.android.data.Settings
import app.shilex.android.local.LocalPhase
import app.shilex.android.local.LocalTurn
import app.shilex.android.ui.AnimeGlowBackdrop
import app.shilex.android.ui.ShilexTheme
import app.shilex.android.ui.vrm.VrmActionMode
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Animated 4:4 assistant orb shown ONLY when JARVIS is activated from the Home button
 * ([showFromHomeButton]). Starting a conversation inside the app never pops this overlay over
 * the Home screen or other apps. The window stays non-focusable so tapping any text field in
 * the app underneath opens the keyboard normally.
 */
object FloatingOrb {
    private val main = Handler(Looper.getMainLooper())
    private var host: OverlayHost? = null
    private var params: WindowManager.LayoutParams? = null

    @Volatile private var homeAssistVisible = false
    @Volatile private var anchoredBottomCenter = true
    @Volatile private var currentWidthPx = 0
    @Volatile private var currentHeightPx = 0
    private val roamController = CompanionRoamController()

    /** True while MainActivity is in front (which already displays the in-app orb). */
    @Volatile var appVisible = false

    fun allowed(context: Context) = AndroidSettings.canDrawOverlays(context)

    /** Brings the large 4:4 assistant orb straight to bottom-center above the Home button. */
    fun showFromHomeButton(context: Context) {
        showFromHomeButtonOrFallback(context) {}
    }

    /**
     * Attempts to show the Home-button floating overlay; invokes [onFailed] if Android/OEM blocks
     * `addView` (e.g. MIUI/ColorOS/Vivo background pop-up restriction) so caller can open [AssistActivity].
     */
    fun showFromHomeButtonOrFallback(context: Context, onFailed: () -> Unit): Boolean {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post {
                if (!showFromHomeButtonOrFallback(app, onFailed)) {
                    onFailed()
                }
            }
            return true
        }
        homeAssistVisible = true
        anchoredBottomCenter = true
        appVisible = false
        val ok = applySync(app)
        if (ok && host != null) {
            applySize(app, active = true, forceBottomCenter = true)
        }
        if (!ok) {
            homeAssistVisible = false
        }
        return ok
    }

    /** Hides ONLY the Home-button animation (e.g. on Back press or entering app) without stopping JARVIS. */
    fun dismiss(context: Context) {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { dismiss(app) }
            return
        }
        homeAssistVisible = false
        hide(app)
    }

    /** Keeps the Home-button or roaming companion overlay in sync with live state and settings. */
    fun sync(context: Context) {
        val app = context.applicationContext
        main.post { applySync(app) }
    }

    private fun applySync(app: Context): Boolean {
        val settings = Settings(app)
        val sessionActive = VoiceSession.get(app).active || LocalTurn.get(app).active
        val roamWanted = settings.companionRoamEnabled && settings.avatarStyle == AvatarStyle.Anime
        if (!sessionActive) homeAssistVisible = false
        val want = (homeAssistVisible && sessionActive || roamWanted) && allowed(app) && !appVisible
        return when {
            want && host == null -> show(app, startActive = sessionActive, startRoaming = roamWanted && !sessionActive)
            !want && host != null -> {
                hide(app)
                true
            }
            want && host != null && !roamWanted -> {
                applySize(app, active = sessionActive, forceBottomCenter = false)
                true
            }
            else -> want
        }
    }

    private fun computeOverlaySpec(
        context: Context,
        active: Boolean,
        isAnime: Boolean = Settings(context).avatarStyle == AvatarStyle.Anime,
        avatarSize: app.shilex.android.data.AssistantAvatarSize = Settings(context).assistantAvatarSize,
    ): app.shilex.android.ui.AssistantOverlayFraming.OverlayFrameDp {
        val dm = context.resources.displayMetrics
        val density = dm.density.coerceAtLeast(1f)
        return app.shilex.android.ui.AssistantOverlayFraming.computeFloatingOverlay(
            screenWidthDp = dm.widthPixels / density,
            screenHeightDp = dm.heightPixels / density,
            avatarSize = avatarSize,
            isAnime = isAnime,
            isActive = active,
        )
    }

    private fun applySize(
        context: Context,
        active: Boolean,
        forceBottomCenter: Boolean,
        isAnime: Boolean = Settings(context).avatarStyle == AvatarStyle.Anime,
        avatarSize: app.shilex.android.data.AssistantAvatarSize = Settings(context).assistantAvatarSize,
    ) {
        val p = params ?: return
        val dm = context.resources.displayMetrics
        val density = dm.density.coerceAtLeast(1f)
        val spec = computeOverlaySpec(context, active, isAnime, avatarSize)
        val nextW = spec.widthPx(density)
        val nextH = spec.heightPx(density)
        if (nextW == currentWidthPx && nextH == currentHeightPx && !forceBottomCenter) return
        val centerX = p.x + p.width / 2
        val centerY = p.y + p.height / 2
        val minMarginX = spec.marginHorizontalPx(density)
        val minMarginTop = spec.marginTopPx(density)
        val bottomMargin = spec.marginBottomPx(density)
        p.width = nextW
        p.height = nextH
        if (forceBottomCenter || anchoredBottomCenter) {
            p.x = ((dm.widthPixels - nextW) / 2).coerceAtLeast(minMarginX)
            p.y = (dm.heightPixels - nextH - bottomMargin).coerceAtLeast(minMarginTop)
        } else {
            p.x = (centerX - nextW / 2).coerceIn(minMarginX, (dm.widthPixels - nextW - minMarginX).coerceAtLeast(minMarginX))
            p.y = (centerY - nextH / 2).coerceIn(minMarginTop, (dm.heightPixels - nextH - bottomMargin).coerceAtLeast(minMarginTop))
        }
        currentWidthPx = nextW
        currentHeightPx = nextH
        update(context, p)
    }

    private fun show(context: Context, startActive: Boolean, startRoaming: Boolean = false): Boolean {
        val overlayContext = OverlayHost.buildOverlayContext(context)
        val windows = overlayContext.getSystemService(WindowManager::class.java)
            ?: context.getSystemService(WindowManager::class.java)
            ?: return false
        val dm = context.resources.displayMetrics
        val density = dm.density.coerceAtLeast(1f)
        val settings = Settings(context)
        val startAnime = settings.avatarStyle == AvatarStyle.Anime
        val startSize = settings.assistantAvatarSize
        val frameSpec = computeOverlaySpec(context, startActive, startAnime, startSize)
        val widthPx = frameSpec.widthPx(density)
        val heightPx = frameSpec.heightPx(density)
        val minMarginX = frameSpec.marginHorizontalPx(density)
        val minMarginTop = frameSpec.marginTopPx(density)
        val bottomMargin = frameSpec.marginBottomPx(density)
        val defaultX = ((dm.widthPixels - widthPx) / 2).coerceAtLeast(minMarginX)
        val defaultY = (dm.heightPixels - heightPx - bottomMargin).coerceAtLeast(minMarginTop)
        val useDefault = anchoredBottomCenter || startActive || settings.orbX < 0 || settings.orbY < 0
        currentWidthPx = widthPx
        currentHeightPx = heightPx
        val startX = if (useDefault) defaultX else settings.orbX.coerceIn(minMarginX, (dm.widthPixels - widthPx - minMarginX).coerceAtLeast(minMarginX))
        val startY = if (useDefault) defaultY else settings.orbY.coerceIn(minMarginTop, (dm.heightPixels - heightPx - bottomMargin).coerceAtLeast(minMarginTop))
        if (startRoaming) {
            roamController.initialize(
                startX = startX.toFloat(),
                startY = startY.toFloat(),
                screenW = dm.widthPixels,
                screenH = dm.heightPixels,
                baseW = widthPx,
                baseH = heightPx,
                safeTopPx = minMarginTop,
                safeBottomPx = bottomMargin,
            )
        }
        val p = WindowManager.LayoutParams(
            widthPx,
            heightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Non-focusable so underlying apps keep window focus, Back presses, and soft keyboard (IME).
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            dimAmount = 0f
            x = startX
            y = startY
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val orb = OverlayHost(overlayContext, onBack = null)
        val openResult = runCatching {
        orb.open {
            val session = VoiceSession.get(context)
            val local = LocalTurn.get(context)
            val state by session.state.collectAsStateWithLifecycle()
            val localPhase by local.phase.collectAsStateWithLifecycle()
            val level by session.level.collectAsStateWithLifecycle()
            val prefs = remember { Settings(context) }
            var avatarStyle by remember { mutableStateOf(prefs.avatarStyle) }
            var assistantCategory by remember { mutableStateOf(prefs.assistantCategory) }
            var avatarCharacterId by remember { mutableStateOf(prefs.activeAvatarCharacterId()) }
            var assistantAvatarSize by remember { mutableStateOf(prefs.assistantAvatarSize) }
            var roamEnabled by remember { mutableStateOf(prefs.companionRoamEnabled) }
            var roamActionOverride by remember { mutableStateOf<VrmActionMode?>(null) }
            var animeControlsVisible by remember { mutableStateOf(false) }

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
            val phase = when {
                state.phase != Phase.Off -> state.phase
                localPhase == LocalPhase.Listening -> Phase.Listening
                localPhase == LocalPhase.Doing -> Phase.Connecting
                localPhase == LocalPhase.Speaking -> Phase.Speaking
                else -> Phase.Off
            }
            val isActive = phase != Phase.Off
            val isAnime = avatarStyle == AvatarStyle.Anime
            val isRoaming = roamEnabled && isAnime
            LaunchedEffect(isActive, isAnime, assistantAvatarSize, isRoaming) {
                if (!isRoaming) {
                    roamActionOverride = null
                    applySize(
                        context = context,
                        active = isActive,
                        forceBottomCenter = false,
                        isAnime = isAnime,
                        avatarSize = assistantAvatarSize,
                    )
                }
            }
            // Playful autonomous roam loop (edge perch, bezel peek, bent-knee stroll, hop, spin, adaptive size).
            LaunchedEffect(isRoaming, isActive, assistantAvatarSize) {
                if (!isRoaming) return@LaunchedEffect
                var lastMs = android.os.SystemClock.elapsedRealtime()
                while (true) {
                    delay(33L)
                    val nowMs = android.os.SystemClock.elapsedRealtime()
                    val dt = ((nowMs - lastMs) / 1000f).coerceIn(0.01f, 0.12f)
                    lastMs = nowMs
                    val lp = params ?: continue
                    val metrics = context.resources.displayMetrics
                    val dens = metrics.density.coerceAtLeast(1f)
                    val baseSpec = computeOverlaySpec(context, active = true, isAnime = true, avatarSize = assistantAvatarSize)
                    val frame = roamController.step(
                        dtSeconds = dt,
                        isVoiceActive = isActive,
                        screenW = metrics.widthPixels,
                        screenH = metrics.heightPixels,
                        baseW = baseSpec.widthPx(dens),
                        baseH = baseSpec.heightPx(dens),
                        safeTopPx = baseSpec.marginTopPx(dens),
                        safeBottomPx = baseSpec.marginBottomPx(dens),
                    )
                    if (lp.x != frame.xPx || lp.y != frame.yPx || lp.width != frame.widthPx || lp.height != frame.heightPx) {
                        lp.x = frame.xPx
                        lp.y = frame.yPx
                        lp.width = frame.widthPx
                        lp.height = frame.heightPx
                        currentWidthPx = frame.widthPx
                        currentHeightPx = frame.heightPx
                        update(context, lp)
                    }
                    val nextAction = if (isActive) null else frame.actionMode
                    if (roamActionOverride != nextAction) {
                        roamActionOverride = nextAction
                    }
                }
            }
            LaunchedEffect(animeControlsVisible) {
                if (animeControlsVisible) {
                    delay(5_500L)
                    animeControlsVisible = false
                }
            }

            ShilexTheme {
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(if (isAnime) Modifier else Modifier.aspectRatio(1f))
                        .semantics {
                            contentDescription = if (isAnime) {
                                "${Branding.ASSISTANT_NAME}: tap for Full Screen, double-tap to type"
                            } else {
                                "${Branding.ASSISTANT_NAME}: tap to talk, double-tap to type"
                            }
                        }
                        .pointerInput(isAnime) {
                            detectTapGestures(
                                onTap = {
                                    if (isAnime) {
                                        animeControlsVisible = !animeControlsVisible
                                    } else {
                                        tap(context)
                                    }
                                },
                                onDoubleTap = { TypeBox.show(context) },
                            )
                        }
                        .pointerInput(isRoaming) {
                            detectDragGestures(
                                onDragStart = {
                                    if (isRoaming) roamController.onDragStart()
                                },
                                onDragEnd = {
                                    if (isRoaming) {
                                        val lp = params ?: return@detectDragGestures
                                        val metrics = context.resources.displayMetrics
                                        val dens = metrics.density.coerceAtLeast(1f)
                                        val baseSpec = computeOverlaySpec(context, active = true, isAnime = true, avatarSize = assistantAvatarSize)
                                        roamController.onDragEnd(
                                            screenW = metrics.widthPixels,
                                            screenH = metrics.heightPixels,
                                            baseW = baseSpec.widthPx(dens),
                                            baseH = baseSpec.heightPx(dens),
                                            safeTopPx = baseSpec.marginTopPx(dens),
                                            safeBottomPx = baseSpec.marginBottomPx(dens),
                                        )
                                        Settings(context).apply {
                                            orbX = lp.x
                                            orbY = lp.y
                                        }
                                    } else {
                                        settle(context)
                                    }
                                },
                                onDragCancel = {
                                    if (isRoaming) {
                                        val metrics = context.resources.displayMetrics
                                        val dens = metrics.density.coerceAtLeast(1f)
                                        val baseSpec = computeOverlaySpec(context, active = true, isAnime = true, avatarSize = assistantAvatarSize)
                                        roamController.onDragEnd(
                                            screenW = metrics.widthPixels,
                                            screenH = metrics.heightPixels,
                                            baseW = baseSpec.widthPx(dens),
                                            baseH = baseSpec.heightPx(dens),
                                            safeTopPx = baseSpec.marginTopPx(dens),
                                            safeBottomPx = baseSpec.marginBottomPx(dens),
                                        )
                                    }
                                },
                                onDrag = { change, delta ->
                                    change.consume()
                                    anchoredBottomCenter = false
                                    move(context, delta.x.roundToInt(), delta.y.roundToInt())
                                    if (isRoaming) {
                                        params?.let { roamController.onDragMove(it.x, it.y) }
                                    }
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (isAnime) {
                        val lastAssistantReply = state.lines.lastOrNull { !it.fromUser }?.text.orEmpty()
                        val lastUserMessage = state.lines.lastOrNull { it.fromUser }?.text.orEmpty()
                        val activeSpec = remember(assistantCategory, avatarCharacterId) {
                            app.shilex.android.ui.AnimeCharacterCatalog.resolve(assistantCategory, avatarCharacterId)
                        }
                        val visualTheme = remember(activeSpec.id) {
                            app.shilex.android.ui.AvatarConfigRegistry.themeFor(activeSpec)
                        }
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            AnimeGlowBackdrop(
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
                                showAmbientMist = false,
                                explicitActionOverride = if (isRoaming && !isActive) roamActionOverride else null,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        AnimatedVisibility(
                            visible = animeControlsVisible,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 4.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .background(Color(0xFF0A0F1E).copy(alpha = 0.86f), RoundedCornerShape(999.dp))
                                    .border(1.dp, visualTheme.glowTop.copy(alpha = 0.50f), RoundedCornerShape(999.dp))
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                TextButton(
                                    onClick = {
                                        animeControlsVisible = false
                                        openFullScreenStage(context)
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("floating_fullscreen_button")
                                        .semantics { contentDescription = "Open full screen anime" },
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_fullscreen),
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.size(4.dp))
                                    Text(
                                        text = "Full",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                                if (isRoaming) {
                                    TextButton(
                                        onClick = {
                                            animeControlsVisible = false
                                            Settings(context).companionRoamEnabled = false
                                            sync(context)
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("floating_stop_roam_button")
                                            .semantics { contentDescription = "Stop roaming over apps" },
                                    ) {
                                        Text(
                                            text = "Hide",
                                            color = Color(0xFFFFB4D6),
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                    }
                                }
                                FilledIconButton(
                                    onClick = {
                                        animeControlsVisible = false
                                        tap(context)
                                    },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("floating_voice_button"),
                                    colors = IconButtonDefaults.filledIconButtonColors(
                                        containerColor = Color.White.copy(alpha = 0.16f),
                                        contentColor = Color.White,
                                    ),
                                ) {
                                    Icon(
                                        imageVector = if (isActive) Icons.Filled.Close else app.shilex.android.ui.MicIcon,
                                        contentDescription = if (phase == Phase.Speaking) "Interrupt" else if (isActive) "Stop" else "Talk",
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        HomeAssistOrb(phase = phase, level = level, modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
        }
        if (openResult.isFailure) {
            Diag.w("orb: open failed (${openResult.exceptionOrNull()?.javaClass?.simpleName})")
            orb.close()
            return false
        }
        val added = runCatching { windows.addView(orb.view, p) }
            .onSuccess {
                host = orb
                params = p
                Diag.i("orb: shown (active=$startActive, anime=$startAnime, size=${frameSpec.widthDp.roundToInt()}x${frameSpec.heightDp.roundToInt()}dp)")
            }
            .onFailure {
                Diag.w("orb: couldn't show (${it.javaClass.simpleName}: ${it.message})")
                orb.close()
            }
            .isSuccess
        return added
    }

    /** Hides the compact floating overlay and launches [FullScreenAnimeStage] while keeping the live session running. */
    private fun openFullScreenStage(context: Context) {
        dismiss(context)
        runCatching {
            context.startActivity(
                Intent(context, AssistActivity::class.java)
                    .putExtra(AssistActivity.EXTRA_START_FULLSCREEN, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
        }.onFailure { err -> Diag.w("orb: failed opening full-screen stage (${err.javaClass.simpleName})") }
    }

    private fun hide(context: Context) {
        val orb = host ?: return
        runCatching { orb.view.context.getSystemService(WindowManager::class.java)?.removeView(orb.view) }
            .onFailure { runCatching { context.getSystemService(WindowManager::class.java)?.removeView(orb.view) } }
        orb.close()
        host = null
        params = null
        TypeBox.hide(context)
        Diag.i("orb: hidden")
    }

    private fun tap(context: Context) {
        val session = VoiceSession.get(context)
        val local = LocalTurn.get(context)
        val micAllowed = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        when {
            !micAllowed -> openApp(context)
            session.active && session.state.value.phase == Phase.Speaking -> session.interrupt("orb")
            session.active -> session.stop("orb tap")
            local.active -> local.stop()
            session.state.value.hasKey -> session.start()
            local.start(fromWake = false) -> Unit
            else -> openApp(context)
        }
    }

    private fun move(context: Context, dx: Int, dy: Int) {
        val p = params ?: return
        val screen = context.resources.displayMetrics
        p.x = (p.x + dx).coerceIn(0, screen.widthPixels - p.width)
        p.y = (p.y + dy).coerceIn(0, screen.heightPixels - p.height)
        update(context, p)
    }

    /** Keeps bottom-center if placed there, otherwise slides to the nearest side and remembers the spot. */
    private fun settle(context: Context) {
        val p = params ?: return
        val screen = context.resources.displayMetrics
        val centerX = (screen.widthPixels - p.width) / 2
        val inBottomBand = p.y > screen.heightPixels * 0.72f
        val nearCenter = abs(p.x - centerX) < screen.widthPixels * 0.18f
        p.x = when {
            inBottomBand && nearCenter -> {
                anchoredBottomCenter = true
                centerX
            }
            p.x + p.width / 2 < screen.widthPixels / 2 -> 0
            else -> screen.widthPixels - p.width
        }
        update(context, p)
        Settings(context).apply {
            orbX = p.x
            orbY = p.y
        }
    }

    private fun update(context: Context, p: WindowManager.LayoutParams) {
        val view = host?.view ?: return
        runCatching {
            (view.context.getSystemService(WindowManager::class.java)
                ?: context.getSystemService(WindowManager::class.java))
                ?.updateViewLayout(view, p)
        }
    }

    /** The app asks for the mic or the key; the orb can't. */
    fun openApp(context: Context) {
        runCatching {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { err -> Diag.w("orb: openApp failed (${err.javaClass.simpleName})") }
    }
}
