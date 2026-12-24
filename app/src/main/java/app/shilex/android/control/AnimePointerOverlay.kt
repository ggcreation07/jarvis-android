package app.shilex.android.control

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import app.shilex.android.Diag
import app.shilex.android.data.Settings
import app.shilex.android.ui.AnimeCharacterCatalog
import app.shilex.android.ui.AnimeCharacterSpec
import app.shilex.android.ui.AnimeCutoutProcessor
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Floating mini Anime character overlay shown whenever JARVIS controls the phone (tap, long-press,
 * scroll, swipe, type). It glides smoothly near each touch target, extends an animated hand to
 * visibly tap/swipe the exact coordinate with glowing ripples, and gently roams between actions.
 *
 * Clicking the Anime avatar opens a compact popup with:
 * - **Stop** button (immediately stops JARVIS / ongoing phone control)
 * - **Opacity slider** (0%–100%, saved in [Settings.animePointerOpacity]; 0% hides the anime)
 */
class AnimePointerOverlay(
    private val service: AccessibilityService,
    private val onStopJarvis: () -> Unit,
) {
    private val windows = service.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val settings by lazy { Settings(service) }
    private val density = service.resources.displayMetrics.density

    private val avatarPx = (AVATAR_DP * density).roundToInt()
    private val marginPx = 12f * density
    private val gapPx = 22f * density
    private val topSafePx = 68f * density
    private val bottomSafePx = 56f * density

    private var active = false
    private var menuOpen = false
    private var userDragged = false
    private var activeSpecId: String? = null
    private var avatarBitmap: Bitmap? = null
    private var accentColor: Int = Color.rgb(56, 214, 245)

    private var avatarParams: WindowManager.LayoutParams? = null
    private var avatarView: MiniAnimeView? = null
    private var effectsView: HandEffectsView? = null
    private var menuView: View? = null
    private var menuParams: WindowManager.LayoutParams? = null

    private var currentX = 0f
    private var currentY = 0f
    private var startX = 0f
    private var startY = 0f
    private var targetX = 0f
    private var targetY = 0f
    private var moveStartMs = 0L
    private var moveDurationMs = 240L

    private var gestureKind = AnimePointerMath.GestureKind.Idle
    private var gX1 = 0f
    private var gY1 = 0f
    private var gX2 = 0f
    private var gY2 = 0f
    private var gestureStartMs = 0L
    private var gestureDurationMs = 600L

    private var lastFrameMs = 0L
    private var roamClockSec = 0f
    private var lastActionMs = 0L
    private var ticking = false

    private val frameLoop = object : Runnable {
        override fun run() {
            if (!active) {
                ticking = false
                return
            }
            stepFrame()
            main.postDelayed(this, FRAME_MS)
        }
    }

    private val autoHideIdle = Runnable {
        if (!menuOpen) hide()
    }

    /** True when user saved opacity at 0% (hidden). */
    val isHiddenByOpacity: Boolean
        get() = AnimePointerMath.isHidden(settings.animePointerOpacity)

    /** Ensures the mini Anime helper is visible & gently roaming while JARVIS controls the phone. */
    fun showIdle() = main.post {
        refreshSpecIfNeeded()
        val now = SystemClock.elapsedRealtime()
        lastActionMs = now
        active = true
        main.removeCallbacks(autoHideIdle)
        main.postDelayed(autoHideIdle, IDLE_HIDE_MS)

        if (isHiddenByOpacity && !menuOpen) {
            setOverlaysVisible(false)
            return@post
        }

        ensureViews()
        setOverlaysVisible(true)
        applyOpacity(settings.animePointerOpacity)
        if (!ticking) {
            ticking = true
            lastFrameMs = now
            main.post(frameLoop)
        }
    }

    /** Animates the mini Anime gliding beside `(x, y)` and reaching out with its hand to tap. */
    fun showTap(x: Float, y: Float) = startGesture(AnimePointerMath.GestureKind.Tap, x, y, x, y, TAP_ANIM_MS)

    /** Animates the mini Anime holding its hand down at `(x, y)` with a glowing progress ring. */
    fun showLongPress(x: Float, y: Float, holdMs: Long = 750L) =
        startGesture(AnimePointerMath.GestureKind.LongPress, x, y, x, y, (holdMs + 360L).coerceIn(900L, 1800L))

    /** Animates the mini Anime gliding and dragging its hand along `(x1, y1) -> (x2, y2)`. */
    fun showSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 340L) =
        startGesture(AnimePointerMath.GestureKind.Swipe, x1, y1, x2, y2, (durationMs + 420L).coerceIn(650L, 1500L))

    /** Restores visibility when user taps "Show" on the top bar after hiding opacity to 0%. */
    fun revealFromHidden() = main.post {
        if (isHiddenByOpacity) {
            settings.animePointerOpacity = 0.85f
        }
        showIdle()
        openMenu()
    }

    /** Removes all floating Anime pointer windows immediately. */
    fun hide(): Unit {
        main.post {
            active = false
            ticking = false
            userDragged = false
            gestureKind = AnimePointerMath.GestureKind.Idle
            main.removeCallbacks(frameLoop)
            main.removeCallbacks(autoHideIdle)
            dismissMenuImmediate()
            removeSafe(avatarView)
            removeSafe(effectsView)
            avatarView = null
            avatarParams = null
            effectsView = null
        }
    }

    private fun startGesture(
        kind: AnimePointerMath.GestureKind,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
    ) = main.post {
        refreshSpecIfNeeded()
        val now = SystemClock.elapsedRealtime()
        active = true
        lastActionMs = now
        userDragged = false
        main.removeCallbacks(autoHideIdle)
        main.postDelayed(autoHideIdle, IDLE_HIDE_MS)

        gestureKind = kind
        gX1 = x1
        gY1 = y1
        gX2 = x2
        gY2 = y2
        gestureStartMs = now
        gestureDurationMs = durationMs

        val (sw, sh) = screenSize()
        val anchorX = if (kind == AnimePointerMath.GestureKind.Swipe) (x1 + x2) * 0.5f else x1
        val anchorY = if (kind == AnimePointerMath.GestureKind.Swipe) (y1 + y2) * 0.5f else y1
        val dest = AnimePointerMath.avatarAnchorFor(
            targetX = anchorX,
            targetY = anchorY,
            screenW = sw,
            screenH = sh,
            avatarPx = avatarPx.toFloat(),
            marginPx = marginPx,
            gapPx = gapPx,
            topSafePx = topSafePx,
            bottomSafePx = bottomSafePx,
        )

        if (avatarView == null) {
            currentX = dest.x
            currentY = dest.y
        }
        startX = currentX
        startY = currentY
        targetX = dest.x
        targetY = dest.y
        moveStartMs = now
        moveDurationMs = MOVE_MS

        if (isHiddenByOpacity && !menuOpen) {
            setOverlaysVisible(false)
            return@post
        }

        ensureViews()
        setOverlaysVisible(true)
        applyOpacity(settings.animePointerOpacity)
        if (menuOpen) positionMenu()
        if (!ticking) {
            ticking = true
            lastFrameMs = now
            main.post(frameLoop)
        }
    }

    private fun stepFrame() {
        val now = SystemClock.elapsedRealtime()
        val dt = ((now - lastFrameMs) / 1000f).coerceIn(0f, 0.05f)
        lastFrameMs = now
        roamClockSec += dt

        val av = avatarView ?: return
        val ap = avatarParams ?: return
        val ef = effectsView ?: return
        val (sw, sh) = screenSize()

        val opacity = settings.animePointerOpacity
        if (AnimePointerMath.isHidden(opacity) && !menuOpen) {
            setOverlaysVisible(false)
            return
        }

        // Move toward active gesture target, or gently roam along screen edge when idle.
        if (gestureKind != AnimePointerMath.GestureKind.Idle) {
            val gProgress = ((now - gestureStartMs).toFloat() / gestureDurationMs).coerceIn(0f, 1f)
            val mProgress = ((now - moveStartMs).toFloat() / moveDurationMs).coerceIn(0f, 1f)
            val eased = 1f - (1f - mProgress) * (1f - mProgress) * (1f - mProgress)
            currentX = startX + (targetX - startX) * eased
            currentY = startY + (targetY - startY) * eased

            val ext = AnimePointerMath.handExtension(gProgress, gestureKind)
            val finger = when (gestureKind) {
                AnimePointerMath.GestureKind.Swipe -> {
                    val slideT = ((gProgress - 0.14f) / 0.68f).coerceIn(0f, 1f)
                    AnimePointerMath.pointAlongSwipe(gX1, gY1, gX2, gY2, slideT)
                }
                else -> AnimePointerMath.Point(gX1, gY1)
            }

            val avatarCenterX = currentX + avatarPx * 0.5f
            val avatarCenterY = currentY + avatarPx * 0.56f
            val facingRight = finger.x >= avatarCenterX
            val tilt = (if (facingRight) 9f else -9f) * ext
            val bounce = if (gestureKind == AnimePointerMath.GestureKind.Tap && gProgress in 0.25f..0.55f) 1.07f else 1f
            av.updateAnim(tiltDeg = tilt, scale = bounce, activeAction = true)

            ef.update(
                kind = gestureKind,
                progress = gProgress,
                extension = ext,
                shoulderX = avatarCenterX + (if (facingRight) avatarPx * 0.26f else -avatarPx * 0.26f),
                shoulderY = avatarCenterY + avatarPx * 0.10f,
                fingerX = finger.x,
                fingerY = finger.y,
                startX = gX1,
                startY = gY1,
                endX = gX2,
                endY = gY2,
            )

            if (gProgress >= 1f) {
                gestureKind = AnimePointerMath.GestureKind.Idle
                ef.clear()
            }
        } else {
            // Playful gentle roaming along the side edge between actions (unless the user dragged it or opened menu).
            if (!menuOpen && !userDragged) {
                val roam = AnimePointerMath.roamPosition(
                    clockSec = roamClockSec,
                    screenW = sw,
                    screenH = sh,
                    avatarPx = avatarPx.toFloat(),
                    marginPx = marginPx,
                    topSafePx = topSafePx,
                    bottomSafePx = bottomSafePx,
                )
                val blend = (dt * 2.2f).coerceIn(0f, 0.2f)
                currentX += (roam.x - currentX) * blend
                currentY += (roam.y - currentY) * blend
            }
            av.updateAnim(
                tiltDeg = AnimePointerMath.idleTiltDegrees(roamClockSec),
                scale = 1f,
                activeAction = false,
            )
            ef.clear()
        }

        val nextX = currentX.roundToInt().coerceIn(0, (sw - avatarPx).roundToInt().coerceAtLeast(0))
        val nextY = currentY.roundToInt().coerceIn(0, (sh - avatarPx).roundToInt().coerceAtLeast(0))
        if (ap.x != nextX || ap.y != nextY) {
            ap.x = nextX
            ap.y = nextY
            runCatching { windows.updateViewLayout(av, ap) }
            if (menuOpen) positionMenu()
        }
    }

    private fun refreshSpecIfNeeded() {
        val spec = AnimeCharacterCatalog.resolve(settings.assistantCategory, settings.activeAvatarCharacterId())
        if (spec.id == activeSpecId && avatarBitmap != null) return
        activeSpecId = spec.id
        accentColor = composeColorToArgb(spec.glowPrimary)
        avatarBitmap = decodeCircularAnimeIcon(service, spec, avatarPx)
        avatarView?.setCharacter(avatarBitmap, accentColor, spec.name)
        effectsView?.setAccent(accentColor)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureViews() {
        if (effectsView == null) {
            effectsView = HandEffectsView(service, accentColor).also { ef ->
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
                runCatching { windows.addView(ef, params) }
                    .onFailure { Diag.w("animePointer: effects overlay failed (${it.javaClass.simpleName})") }
            }
        }
        if (avatarView == null) {
            val (sw, sh) = screenSize()
            if (currentX == 0f && currentY == 0f) {
                val init = AnimePointerMath.roamPosition(0f, sw, sh, avatarPx.toFloat(), marginPx, topSafePx, bottomSafePx)
                currentX = init.x
                currentY = init.y
            }
            val spec = AnimeCharacterCatalog.resolve(settings.assistantCategory, settings.activeAvatarCharacterId())
            val view = MiniAnimeView(service, avatarPx).apply {
                setCharacter(avatarBitmap, accentColor, spec.name)
                contentDescription = "${spec.name} pointer. Tap for Stop and opacity slider."
            }
            val params = WindowManager.LayoutParams(
                avatarPx,
                avatarPx,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = currentX.roundToInt()
                y = currentY.roundToInt()
            }

            val slop = ViewConfiguration.get(service).scaledTouchSlop
            var downRawX = 0f
            var downRawY = 0f
            var downWinX = 0f
            var downWinY = 0f
            var dragging = false
            var downMs = 0L

            view.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        downWinX = currentX
                        downWinY = currentY
                        downMs = SystemClock.elapsedRealtime()
                        dragging = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (!dragging && hypot(dx, dy) > slop) dragging = true
                        if (dragging) {
                            userDragged = true
                            val (w, h) = screenSize()
                            currentX = (downWinX + dx).coerceIn(marginPx, (w - avatarPx - marginPx).coerceAtLeast(marginPx))
                            currentY = (downWinY + dy).coerceIn(topSafePx, (h - avatarPx - bottomSafePx).coerceAtLeast(topSafePx))
                            params.x = currentX.roundToInt()
                            params.y = currentY.roundToInt()
                            runCatching { windows.updateViewLayout(view, params) }
                            if (menuOpen) positionMenu()
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val elapsed = SystemClock.elapsedRealtime() - downMs
                        if (!dragging && elapsed < 450L) {
                            if (menuOpen) dismissMenu() else openMenu()
                        }
                        true
                    }
                    else -> false
                }
            }

            runCatching { windows.addView(view, params) }
                .onSuccess {
                    avatarView = view
                    avatarParams = params
                }
                .onFailure { Diag.w("animePointer: avatar overlay failed (${it.javaClass.simpleName})") }
        }
    }

    private fun openMenu() {
        if (menuOpen) return
        menuOpen = true
        main.removeCallbacks(autoHideIdle)
        ensureViews()
        setOverlaysVisible(true)

        val spec = AnimeCharacterCatalog.resolve(settings.assistantCategory, settings.activeAvatarCharacterId())
        val assistantLabel = settings.assistantName
        val pad = (14 * density).roundToInt()
        val menuWidth = (224 * density).roundToInt()
        val currentPct = (settings.animePointerOpacity * 100f).roundToInt().coerceIn(0, 100)

        val opacityLabel = TextView(service).apply {
            text = opacityText(currentPct)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.argb(220, 226, 232, 240))
        }

        val hintText = TextView(service).apply {
            text = if (currentPct == 0) "Hidden — drag slider right to show again" else "Drag left to fade or hide"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.argb(175, 148, 163, 184))
        }

        val seekBar = SeekBar(service).apply {
            max = 100
            progress = currentPct
            minimumHeight = (48 * density).roundToInt()
            progressTintList = ColorStateList.valueOf(accentColor)
            thumbTintList = ColorStateList.valueOf(accentColor)
            progressBackgroundTintList = ColorStateList.valueOf(Color.argb(95, 148, 163, 184))
            contentDescription = "Anime pointer opacity slider"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val alpha = (progress / 100f).coerceIn(0f, 1f)
                    settings.animePointerOpacity = alpha
                    opacityLabel.text = opacityText(progress)
                    hintText.text = if (progress == 0) {
                        "Hidden — slide right to bring back"
                    } else {
                        "Drag left to fade or hide"
                    }
                    applyOpacity(alpha)
                }

                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }

        val stopButton = Button(service).apply {
            text = "Stop $assistantLabel"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.WHITE)
            minimumHeight = (48 * density).roundToInt()
            background = GradientDrawable().apply {
                cornerRadius = 14f * density
                setColor(Color.rgb(239, 68, 68))
            }
            contentDescription = "Stop $assistantLabel"
            setOnClickListener {
                Diag.i("animePointer: Stop pressed by user")
                dismissMenuImmediate()
                hide()
                onStopJarvis()
            }
        }

        val card = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * density).roundToInt(), pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = 20f * density
                setColor(Color.argb(244, 18, 24, 34))
                setStroke((1.5f * density).roundToInt().coerceAtLeast(1), accentColor)
            }

            addView(
                LinearLayout(service).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(
                        TextView(service).apply {
                            text = spec.name
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            setTextColor(Color.WHITE)
                            paint.isFakeBoldText = true
                        },
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    addView(
                        TextView(service).apply {
                            text = "✕"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                            setTextColor(Color.argb(200, 203, 213, 225))
                            minimumWidth = (48 * density).roundToInt()
                            minimumHeight = (40 * density).roundToInt()
                            gravity = Gravity.CENTER
                            contentDescription = "Close menu"
                            setOnClickListener { dismissMenu() }
                        },
                    )
                },
            )
            addView(opacityLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (2 * density).roundToInt()
            })
            addView(seekBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(hintText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (10 * density).roundToInt()
            })
            addView(stopButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (48 * density).roundToInt()))
        }

        val (sw, sh) = screenSize()
        val estH = 210f * density
        val pos = AnimePointerMath.menuAnchorFor(
            avatarX = currentX,
            avatarY = currentY,
            avatarPx = avatarPx.toFloat(),
            menuW = menuWidth.toFloat(),
            menuH = estH,
            screenW = sw,
            screenH = sh,
            marginPx = marginPx,
            topSafePx = topSafePx,
            bottomSafePx = bottomSafePx,
        )

        val params = WindowManager.LayoutParams(
            menuWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = pos.x.roundToInt()
            y = pos.y.roundToInt()
        }

        card.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                dismissMenu()
                true
            } else {
                false
            }
        }

        runCatching { windows.addView(card, params) }
            .onSuccess {
                menuView = card
                menuParams = params
            }
            .onFailure {
                menuOpen = false
                Diag.w("animePointer: menu overlay failed (${it.javaClass.simpleName})")
            }
    }

    private fun positionMenu() {
        val mv = menuView ?: return
        val mp = menuParams ?: return
        val (sw, sh) = screenSize()
        val mw = (mv.width.takeIf { it > 0 } ?: mp.width).toFloat()
        val mh = mv.height.takeIf { it > 0 }?.toFloat() ?: (210f * density)
        val pos = AnimePointerMath.menuAnchorFor(
            avatarX = currentX,
            avatarY = currentY,
            avatarPx = avatarPx.toFloat(),
            menuW = mw,
            menuH = mh,
            screenW = sw,
            screenH = sh,
            marginPx = marginPx,
            topSafePx = topSafePx,
            bottomSafePx = bottomSafePx,
        )
        mp.x = pos.x.roundToInt()
        mp.y = pos.y.roundToInt()
        runCatching { windows.updateViewLayout(mv, mp) }
    }

    private fun dismissMenu() {
        dismissMenuImmediate()
        if (isHiddenByOpacity) {
            setOverlaysVisible(false)
        }
        main.removeCallbacks(autoHideIdle)
        main.postDelayed(autoHideIdle, IDLE_HIDE_MS)
    }

    private fun dismissMenuImmediate() {
        menuOpen = false
        removeSafe(menuView)
        menuView = null
        menuParams = null
    }

    private fun applyOpacity(raw: Float) {
        val alpha = AnimePointerMath.clampOpacity(raw)
        val visualAlpha = if (menuOpen && alpha <= 0.01f) 0.14f else alpha
        avatarView?.alpha = visualAlpha
        effectsView?.setMasterAlpha(alpha)
    }

    private fun setOverlaysVisible(visible: Boolean) {
        val vis = if (visible) View.VISIBLE else View.GONE
        avatarView?.visibility = vis
        effectsView?.visibility = vis
    }

    private fun screenSize(): Pair<Float, Float> {
        val m = service.resources.displayMetrics
        return m.widthPixels.toFloat() to m.heightPixels.toFloat()
    }

    private fun removeSafe(view: View?) {
        if (view != null && view.isAttachedToWindow) {
            runCatching { windows.removeView(view) }
        }
    }

    private fun opacityText(percent: Int): String =
        if (percent == 0) "Opacity · 0% (Hidden)" else "Opacity · $percent%"

    private fun composeColorToArgb(color: androidx.compose.ui.graphics.Color): Int = Color.argb(
        (color.alpha * 255f).roundToInt().coerceIn(0, 255),
        (color.red * 255f).roundToInt().coerceIn(0, 255),
        (color.green * 255f).roundToInt().coerceIn(0, 255),
        (color.blue * 255f).roundToInt().coerceIn(0, 255),
    )

    /** Decodes the selected anime portrait, keys out chroma-green, and crops a crisp circular floating badge. */
    private fun decodeCircularAnimeIcon(context: Context, spec: AnimeCharacterSpec, sizePx: Int): Bitmap {
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val raw = BitmapFactory.decodeResource(context.resources, spec.idleRes, opts) ?: return out
        val side = min(raw.width, raw.height)
        val sx = ((raw.width - side) * 0.5f).roundToInt().coerceAtLeast(0)
        // Bias slightly upward so the character's face & eyes sit centered in the circular badge.
        val sy = ((raw.height - side) * 0.25f).roundToInt().coerceIn(0, (raw.height - side).coerceAtLeast(0))
        val cropped = Bitmap.createBitmap(raw, sx, sy, side, side)
        val scaled = Bitmap.createScaledBitmap(cropped, sizePx, sizePx, true)
        if (cropped !== raw) cropped.recycle()
        raw.recycle()

        val px = IntArray(sizePx * sizePx)
        scaled.getPixels(px, 0, sizePx, 0, 0, sizePx, sizePx)
        for (i in px.indices) {
            px[i] = AnimeCutoutProcessor.chromaKeyPixel(px[i])
        }
        val keyed = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        keyed.setPixels(px, 0, sizePx, 0, 0, sizePx, sizePx)
        scaled.recycle()

        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = sizePx * 0.5f
        canvas.drawCircle(r, r, r, maskPaint)
        maskPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        // Dark translucent portrait backing so glowing hair/face stays crisp on bright white apps.
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, sizePx.toFloat(), Color.rgb(20, 28, 42), Color.rgb(12, 16, 26), Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, sizePx.toFloat(), sizePx.toFloat(), bgPaint)
        val srcRect = RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat())
        canvas.drawBitmap(keyed, null, srcRect, maskPaint)
        keyed.recycle()
        return out
    }

    /** Circular floating mini Anime badge with glowing rim, active status dot, and spring tilt. */
    private class MiniAnimeView(context: Context, private val sizePx: Int) : View(context) {
        private val density = context.resources.displayMetrics.density
        private var portrait: Bitmap? = null
        private var accent: Int = Color.rgb(56, 214, 245)
        private var tiltDeg = 0f
        private var scaleFactor = 1f
        private var activeAction = false

        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        fun setCharacter(bitmap: Bitmap?, accentColor: Int, name: String) {
            portrait = bitmap
            accent = accentColor
            contentDescription = "$name pointer"
            invalidate()
        }

        fun updateAnim(tiltDeg: Float, scale: Float, activeAction: Boolean) {
            this.tiltDeg = tiltDeg
            this.scaleFactor = scale
            this.activeAction = activeAction
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width * 0.5f
            val cy = height * 0.5f
            val baseR = min(width, height) * 0.42f

            canvas.save()
            canvas.translate(cx, cy)
            canvas.scale(scaleFactor, scaleFactor)
            canvas.rotate(tiltDeg)

            // Soft glowing outer halo
            haloPaint.color = Color.argb(if (activeAction) 96 else 56, Color.red(accent), Color.green(accent), Color.blue(accent))
            canvas.drawCircle(0f, 0f, baseR + 4.5f * density, haloPaint)

            portrait?.let { bmp ->
                val dst = RectF(-baseR, -baseR, baseR, baseR)
                canvas.drawBitmap(bmp, null, dst, imgPaint)
            }

            // Crisp luminous rim
            ringPaint.color = accent
            ringPaint.strokeWidth = (if (activeAction) 2.8f else 2.0f) * density
            canvas.drawCircle(0f, 0f, baseR, ringPaint)

            // Tiny live indicator dot on top-right rim
            val dotX = baseR * 0.72f
            val dotY = -baseR * 0.72f
            dotPaint.color = Color.rgb(15, 23, 42)
            canvas.drawCircle(dotX, dotY, 6.2f * density, dotPaint)
            dotPaint.color = if (activeAction) Color.rgb(52, 211, 153) else accent
            canvas.drawCircle(dotX, dotY, 4.2f * density, dotPaint)

            canvas.restore()
        }
    }

    /**
     * Full-screen pass-through Canvas rendering the articulated anime arm & pointing hand extending
     * to the exact touch point, plus glowing tap ripples, long-press hold rings, and swipe trails.
     */
    private class HandEffectsView(context: Context, initialAccent: Int) : View(context) {
        private val density = context.resources.displayMetrics.density
        private var accent: Int = initialAccent
        private var masterAlpha: Float = 1f
        private var kind: AnimePointerMath.GestureKind = AnimePointerMath.GestureKind.Idle
        private var progress = 0f
        private var extension = 0f
        private var shoulderX = 0f
        private var shoulderY = 0f
        private var fingerX = 0f
        private var fingerY = 0f
        private var startX = 0f
        private var startY = 0f
        private var endX = 0f
        private var endY = 0f
        private val loc = IntArray(2)

        private val armPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val sparkPath = Path()

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        fun setAccent(color: Int) {
            accent = color
            invalidate()
        }

        fun setMasterAlpha(alpha: Float) {
            masterAlpha = alpha.coerceIn(0f, 1f)
            invalidate()
        }

        fun update(
            kind: AnimePointerMath.GestureKind,
            progress: Float,
            extension: Float,
            shoulderX: Float,
            shoulderY: Float,
            fingerX: Float,
            fingerY: Float,
            startX: Float,
            startY: Float,
            endX: Float,
            endY: Float,
        ) {
            this.kind = kind
            this.progress = progress
            this.extension = extension
            this.shoulderX = shoulderX
            this.shoulderY = shoulderY
            this.fingerX = fingerX
            this.fingerY = fingerY
            this.startX = startX
            this.startY = startY
            this.endX = endX
            this.endY = endY
            invalidate()
        }

        fun clear() {
            if (kind == AnimePointerMath.GestureKind.Idle) return
            kind = AnimePointerMath.GestureKind.Idle
            extension = 0f
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (kind == AnimePointerMath.GestureKind.Idle || masterAlpha <= 0.01f || extension <= 0.02f) return
            getLocationOnScreen(loc)
            val ox = loc[0].toFloat()
            val oy = loc[1].toFloat()

            val sx = shoulderX - ox
            val sy = shoulderY - oy
            val tx = fingerX - ox
            val ty = fingerY - oy
            val x1 = startX - ox
            val y1 = startY - oy

            val tipX = sx + (tx - sx) * extension
            val tipY = sy + (ty - sy) * extension
            val aR = Color.red(accent)
            val aG = Color.green(accent)
            val aB = Color.blue(accent)

            // 1. Swipe / scroll glowing trail
            if (kind == AnimePointerMath.GestureKind.Swipe) {
                val trailAlpha = (masterAlpha * (1f - max(0f, progress - 0.72f) / 0.28f) * 200f).roundToInt().coerceIn(0, 220)
                trailPaint.strokeWidth = 6.5f * density
                trailPaint.color = Color.argb(trailAlpha, aR, aG, aB)
                canvas.drawLine(x1, y1, tx, ty, trailPaint)

                // Bright arrow tip along swipe direction
                val angle = atan2((endY - startY).toDouble(), (endX - startX).toDouble())
                val arrowLen = 12f * density
                val p1x = tx - arrowLen * cos(angle - 0.55).toFloat()
                val p1y = ty - arrowLen * sin(angle - 0.55).toFloat()
                val p2x = tx - arrowLen * cos(angle + 0.55).toFloat()
                val p2y = ty - arrowLen * sin(angle + 0.55).toFloat()
                trailPaint.strokeWidth = 3.2f * density
                trailPaint.color = Color.argb((trailAlpha * 1.1f).roundToInt().coerceIn(0, 255), 255, 255, 255)
                canvas.drawLine(tx, ty, p1x, p1y, trailPaint)
                canvas.drawLine(tx, ty, p2x, p2y, trailPaint)
            }

            // 2. Tap ripple burst & bright center touch indicator
            if (extension > 0.72f) {
                val contactAlpha = ((extension - 0.72f) / 0.28f).coerceIn(0f, 1f) * masterAlpha
                val rippleT = if (kind == AnimePointerMath.GestureKind.Tap) {
                    ((progress - 0.22f) / 0.52f).coerceIn(0f, 1f)
                } else {
                    (progress * 1.8f) % 1f
                }
                val outerR = (10f + rippleT * 30f) * density
                ringPaint.strokeWidth = (3.2f - rippleT * 1.6f) * density
                ringPaint.color = Color.argb(((1f - rippleT) * 235f * contactAlpha).roundToInt().coerceIn(0, 255), aR, aG, aB)
                canvas.drawCircle(tx, ty, outerR, ringPaint)

                // Long-press progress ring
                if (kind == AnimePointerMath.GestureKind.LongPress) {
                    val holdT = ((progress - 0.16f) / 0.68f).coerceIn(0f, 1f)
                    val holdR = 24f * density
                    ringPaint.strokeWidth = 3.6f * density
                    ringPaint.color = Color.argb((230f * masterAlpha).roundToInt().coerceIn(0, 255), 255, 255, 255)
                    canvas.drawArc(tx - holdR, ty - holdR, tx + holdR, ty + holdR, -90f, holdT * 360f, false, ringPaint)
                }

                // Glowing touch core dot
                fillPaint.color = Color.argb((220f * contactAlpha).roundToInt().coerceIn(0, 255), 255, 255, 255)
                canvas.drawCircle(tx, ty, 5.8f * density, fillPaint)
                fillPaint.color = Color.argb((130f * contactAlpha).roundToInt().coerceIn(0, 255), aR, aG, aB)
                canvas.drawCircle(tx, ty, 11f * density, fillPaint)

                // Cute tiny 4-point sparkle beside fingertip on tap impact
                if (kind == AnimePointerMath.GestureKind.Tap && rippleT in 0.05f..0.85f) {
                    val sparkA = (sin(rippleT * PI).toFloat() * 235f * contactAlpha).roundToInt().coerceIn(0, 255)
                    drawSpark(canvas, tx + 16f * density, ty - 14f * density, 6.5f * density, Color.argb(sparkA, 255, 255, 255))
                    drawSpark(canvas, tx - 14f * density, ty - 12f * density, 4.8f * density, Color.argb(sparkA, aR, aG, aB))
                }
            }

            // 3. Cute articulated anime arm + pointing hand connecting avatar to fingertip
            val dx = tipX - sx
            val dy = tipY - sy
            val dist = hypot(dx, dy).coerceAtLeast(1f)
            val ux = dx / dist
            val uy = dy / dist
            val wristBack = (22f * density).coerceAtMost(dist * 0.48f)
            val wx = tipX - ux * wristBack
            val wy = tipY - uy * wristBack
            val inkAlpha = (240f * masterAlpha).roundToInt().coerceIn(0, 255)
            val skinAlpha = (252f * masterAlpha).roundToInt().coerceIn(0, 255)

            // Subtle curved anime forearm sleeve with clean dark outline
            val ctrlX = (sx + wx) * 0.5f - uy * (12f * density)
            val ctrlY = (sy + wy) * 0.5f + ux * (12f * density)
            val armPath = Path().apply {
                moveTo(sx, sy)
                quadTo(ctrlX, ctrlY, wx, wy)
            }
            outlinePaint.color = Color.argb(inkAlpha, 15, 23, 42)
            outlinePaint.strokeWidth = 11.5f * density
            canvas.drawPath(armPath, outlinePaint)

            armPaint.color = Color.argb(skinAlpha, 248, 250, 252)
            armPaint.strokeWidth = 8.0f * density
            canvas.drawPath(armPath, armPaint)

            // Accent wrist cuff
            fillPaint.color = Color.argb(inkAlpha, aR, aG, aB)
            canvas.drawCircle(wx, wy, 6.2f * density, fillPaint)
            ringPaint.strokeWidth = 1.6f * density
            ringPaint.color = Color.argb(inkAlpha, 15, 23, 42)
            canvas.drawCircle(wx, wy, 6.2f * density, ringPaint)

            // Stylized anime pointing hand rotated to face fingertip exactly
            val angleDeg = Math.toDegrees(atan2(uy.toDouble(), ux.toDouble())).toFloat()
            val pressScale = if (extension > 0.88f && kind != AnimePointerMath.GestureKind.Idle) 0.92f else 1f
            canvas.save()
            canvas.translate(tipX, tipY)
            canvas.rotate(angleDeg)
            canvas.scale(pressScale, pressScale)

            // Pointing index finger reaching cleanly to (0, 0)
            val fingerRect = RectF(-19f * density, -3.6f * density, 1f * density, 3.6f * density)
            fillPaint.color = Color.argb(skinAlpha, 255, 236, 222)
            canvas.drawRoundRect(fingerRect, 4f * density, 4f * density, fillPaint)
            ringPaint.strokeWidth = 1.7f * density
            ringPaint.color = Color.argb(inkAlpha, 15, 23, 42)
            canvas.drawRoundRect(fingerRect, 4f * density, 4f * density, ringPaint)

            // Cute rounded palm & tucked fingers behind index finger
            val palmRect = RectF(-24f * density, -6.5f * density, -10f * density, 8.5f * density)
            fillPaint.color = Color.argb(skinAlpha, 255, 232, 214)
            canvas.drawRoundRect(palmRect, 6f * density, 6f * density, fillPaint)
            canvas.drawRoundRect(palmRect, 6f * density, 6f * density, ringPaint)

            canvas.restore()
        }

        private fun drawSpark(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
            val inner = r * 0.32f
            sparkPath.reset()
            sparkPath.moveTo(cx, cy - r)
            sparkPath.lineTo(cx + inner, cy - inner)
            sparkPath.lineTo(cx + r, cy)
            sparkPath.lineTo(cx + inner, cy + inner)
            sparkPath.lineTo(cx, cy + r)
            sparkPath.lineTo(cx - inner, cy + inner)
            sparkPath.lineTo(cx - r, cy)
            sparkPath.lineTo(cx - inner, cy - inner)
            sparkPath.close()
            fillPaint.color = color
            canvas.drawPath(sparkPath, fillPaint)
        }
    }

    private companion object {
        const val AVATAR_DP = 64f
        const val FRAME_MS = 16L
        const val MOVE_MS = 230L
        const val TAP_ANIM_MS = 780L
        const val IDLE_HIDE_MS = 60_000L
    }
}
