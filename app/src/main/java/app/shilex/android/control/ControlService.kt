package app.shilex.android.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import app.shilex.android.Diag
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * JARVIS's Accessibility service. It only acts when a tool asks, never on
 * its own; risky taps wait for the user's Allow on [ControlOverlay]. Nothing it reads is
 * stored or logged.
 */
class ControlService : AccessibilityService() {
    // Lazy: Android can destroy the service before it ever connects.
    private val overlayLazy = lazy {
        ControlOverlay(
            service = this,
            onStopAll = ::stopAllByUser,
        )
    }
    val overlay: ControlOverlay by overlayLazy
    private val numbersLazy = lazy { NumberOverlay(this) }

    /** "Show numbers" (voice navigation). */
    val numbers: NumberOverlay by numbersLazy
    private val indicatorLazy = lazy { ActiveIndicator(this) }
    val indicator: ActiveIndicator by indicatorLazy

    // The power button locks the phone: the control session ends and the screen stays off.
    private val screenOff = ScreenOffReceiver()
    private var screenOffRegistered = false

    // Numbers from the last ui_read, so "tap 4" means what the model just saw.
    @Volatile private var lastNodes: Map<Int, AccessibilityNodeInfo> = emptyMap()
    @Volatile var lastUiEventAt: Long = 0L
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        attachServiceState("on")
    }

    override fun onRebind(intent: android.content.Intent?) {
        super.onRebind(intent)
        attachServiceState("rebound by system")
    }

    private fun attachServiceState(reason: String) {
        instance = this
        Diag.i("control: $reason")
        if (!screenOffRegistered) {
            runCatching {
                androidx.core.content.ContextCompat.registerReceiver(
                    this,
                    screenOff,
                    android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF),
                    androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                screenOffRegistered = true
            }.onFailure { Diag.w("control: screenOff receiver error: ${it.message}") }
        }
    }

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        Diag.w("control: task removed (service still enabled=${isEnabledInSettings(this)})")
        super.onTaskRemoved(rootIntent)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        Diag.w("control: unbound by system (stillEnabled=${isEnabledInSettings(this)})")
        cleanup()
        // Return true so Android calls onRebind() when re-attaching instead of leaving the service detached.
        return true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.packageName?.toString() != packageName) {
            lastUiEventAt = android.os.SystemClock.elapsedRealtime()
        }
        if (!numbersLazy.isInitialized() || !numbers.showing) return
        runCatching {
            numbers.onScreenEvent(event)
        }.onFailure { Diag.w("control: onAccessibilityEvent error: ${it.message}") }
    }

    override fun onInterrupt() {
        runCatching { Diag.w("control: interrupted") }
    }

    override fun onDestroy() {
        cleanup()
        Diag.i("control: off")
        super.onDestroy()
    }

    private fun cleanup() {
        runCatching {
            if (instance === this) instance = null
            lastNodes = emptyMap()
            ControlSession.end("accessibility stopped")
            if (screenOffRegistered) {
                runCatching { unregisterReceiver(screenOff) }
                screenOffRegistered = false
            }
            if (indicatorLazy.isInitialized()) indicator.hide()
            if (overlayLazy.isInitialized()) overlay.hideAll()
            if (numbersLazy.isInitialized()) numbers.hide()
        }
    }

    /** Stops ongoing voice + local control immediately when the user presses Stop on the overlay strip. */
    fun stopAllByUser() {
        Diag.i("control: stopped all by user")
        if (overlayLazy.isInitialized()) {
            overlay.stopped = true
            overlay.cancelPending()
        }
        runCatching { app.shilex.android.assistant.VoiceSession.get(this).stop("stopped by user") }
        runCatching { app.shilex.android.local.LocalTurn.get(this).stop() }
        ControlSession.end("stopped by user")
        if (overlayLazy.isInitialized()) overlay.hideAll()
    }

    class Snapshot(val packageName: String, val appLabel: String, val elements: List<ScreenElement>, val more: Boolean) {
        val blocked get() = ControlRules.blocked(packageName)
    }

    fun foregroundPackage(): String = appRoot()?.packageName?.toString().orEmpty()

    /**
     * The root of the app the user is looking at: the top application window that isn't
     * JARVIS's own. Android's "active window" can briefly be empty or another window (a
     * keyboard, an overlay, a system bar) while YouTube changes between an ad and the video,
     * and reading that instead made "skip ad" and the numbers see no YouTube at all.
     */
    fun appRoot(): AccessibilityNodeInfo? = runCatching {
        val active = rootInActiveWindow
        val activePkg = active?.packageName?.toString()
        val own = { pkg: String? -> pkg == packageName && !Practice.active }
        val windowsList = runCatching { windows }.getOrDefault(emptyList())
        val minPanelHeight = resources.displayMetrics.heightPixels / 5
        val systemOverlay = windowsList
            .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM }
            .sortedByDescending { it.layer }
            .firstNotNullOfOrNull { w ->
                w.root?.takeIf { r ->
                    val pkg = r.packageName?.toString()
                    if (pkg != "com.android.systemui" || own(pkg)) return@takeIf false
                    val b = Rect().also(r::getBoundsInScreen)
                    b.height() >= minPanelHeight
                }
            }
        val systemActive = activePkg == "com.android.systemui" ||
            windowsList.any { it.isActive && it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM }
        if (systemOverlay != null && systemActive) return systemOverlay
        if (active != null && !own(activePkg) && activeIsApp()) return active
        val top = windowsList
            .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { it.layer }
            .firstNotNullOfOrNull { w -> w.root?.takeIf { !own(it.packageName?.toString()) } }
        if (top?.packageName?.toString() != activePkg) {
            Diag.i("control: active window is ${activePkg ?: "none"}, reading the app ${top?.packageName ?: "none"}")
        }
        top ?: systemOverlay ?: active
    }.getOrNull()

    private fun activeIsApp(): Boolean = runCatching {
        windows.firstOrNull { it.isActive }?.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
    }.getOrDefault(true)

    /** Reads the app in front. Blocked apps come back without their contents. */
    fun snapshot(): Snapshot? = runCatching {
        val root = appRoot() ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        val label = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
        if (ControlRules.blocked(pkg)) {
            lastNodes = emptyMap()
            return Snapshot(pkg, label, emptyList(), false)
        }
        val metrics = resources.displayMetrics
        val sw = metrics.widthPixels.coerceAtLeast(1)
        val sh = metrics.heightPixels.coerceAtLeast(1)
        val elements = mutableListOf<ScreenElement>()
        val nodes = mutableMapOf<Int, AccessibilityNodeInfo>()
        var more = false
        fun visit(node: AccessibilityNodeInfo, insideTappable: Boolean) {
            runCatching {
                if (!node.isVisibleToUser) return
                if (node.isScrollable) more = true
                val isSlider = node.rangeInfo != null
                val tappable = node.isClickable || node.isLongClickable || node.isEditable || node.isCheckable || isSlider
                val own = ownLabel(node)
                val include = when {
                    tappable -> true
                    own.isNotEmpty() && !insideTappable -> true
                    else -> false
                }
                if (include && elements.size < ScreenText.MAX_ELEMENTS) {
                    val pos = regionHint(node, sw, sh)
                    val idFallback = node.viewIdResourceName?.substringAfterLast('/')?.replace('_', ' ').orEmpty()
                    val baseText = own.ifEmpty { childText(node) }.ifEmpty { idFallback }
                    val text = if (baseText.isNotEmpty()) baseText else if (tappable) "icon (${pos.ifEmpty { "control" }})" else ""
                    if (text.isNotEmpty() || node.isEditable) {
                        val number = elements.size + 1
                        val value = when {
                            isSlider -> sliderPercent(node)?.let { "$it%" }.orEmpty()
                            node.isEditable -> node.text?.toString().orEmpty()
                            else -> ""
                        }
                        val hintParts = buildList {
                            if (pos.isNotEmpty() && (tappable || isSlider)) add(pos)
                            if (node.isLongClickable && !node.isClickable) add("long-press")
                        }
                        elements += ScreenElement(number, role(node), text, value, hintParts.joinToString(", "))
                        nodes[number] = node
                    }
                }
                for (i in 0 until node.childCount) {
                    runCatching { node.getChild(i)?.let { visit(it, insideTappable || tappable) } }
                }
            }
        }
        visit(root, false)
        lastNodes = nodes
        Snapshot(pkg, label, elements, more || elements.size >= ScreenText.MAX_ELEMENTS)
    }.getOrNull()

    fun node(number: Int): AccessibilityNodeInfo? = runCatching {
        lastNodes[number]?.takeIf { it.refresh() }
    }.getOrNull()

    /** The first visible node (screen order) that matches [test]. */
    fun findFirst(test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? = runCatching {
        val root = appRoot() ?: return null
        fun visit(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
            if (depth > MAX_TREE_DEPTH) return null
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            if (!visible) return null
            if (runCatching { test(node) }.getOrDefault(false)) return node
            val count = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until count) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                visit(child, depth + 1)?.let { return it }
            }
            return null
        }
        visit(root, 0)
    }.getOrNull()

    /** JARVIS's own package is never operated, except its practice screen while it's in front. */
    fun guardPackage(): String = if (Practice.active) "" else packageName

    fun labelOf(node: AccessibilityNodeInfo): String = ownLabel(node).ifEmpty { childText(node) }

    /** Whether a tap on [node] may run ([ActionGate]); checked again inside [click]. */
    fun decide(node: AccessibilityNodeInfo, approval: ActionGate.Approval? = null): ActionGate.Decision {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        val acting = target ?: node
        // The label of the control and of what was pointed at: a mislabelled Send still counts.
        val label = gateLabel(node, acting)
        return ActionGate.tap(
            packageName = node.packageName?.toString().orEmpty(),
            ownPackage = guardPackage(),
            label = label,
            viewId = acting.viewIdResourceName ?: node.viewIdResourceName.orEmpty(),
            password = node.isPassword || acting.isPassword,
            locked = locked(),
            approval = approval,
            now = android.os.SystemClock.elapsedRealtime(),
            adNearby = nearAd(acting),
        )
    }

    /** True when [node] is part of an ad ([AdNearby]). */
    fun nearAd(node: AccessibilityNodeInfo): Boolean =
        AdNearby.check(node, resources.displayMetrics.widthPixels.toLong() * resources.displayMetrics.heightPixels / 2)

    /** The approval key [ControlOverlay.approve] must be given for [node]. */
    fun approvalKey(node: AccessibilityNodeInfo): String {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        val acting = target ?: node
        val label = gateLabel(node, acting)
        return ActionGate.key(node.packageName?.toString().orEmpty(), label, acting.viewIdResourceName ?: node.viewIdResourceName.orEmpty())
    }

    /**
     * What a tap on [acting] means, for [ActionGate]: the control's own text or description, and
     * its inner text when it is button-sized. A large content card (a video, a post) is judged by
     * its own label only, so a title like "Send me your songs" doesn't make it a Send button.
     */
    private fun gateLabel(node: AccessibilityNodeInfo, acting: AccessibilityNodeInfo): String {
        val screen = resources.displayMetrics.widthPixels.toLong() * resources.displayMetrics.heightPixels
        fun label(n: AccessibilityNodeInfo): String {
            val own = ownLabel(n)
            if (own.isNotEmpty()) return own
            val r = Rect().also(n::getBoundsInScreen)
            return if (r.width().toLong() * r.height() < screen * CARD_SHARE) childText(n) else ""
        }
        return listOf(label(node), label(acting)).distinct().joinToString(" ").trim()
    }

    fun locked(): Boolean = runCatching {
        getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
    }.getOrDefault(false)

    /** Taps [node] if [ActionGate] allows it (risky ones need the finger's [approval]). */
    fun click(node: AccessibilityNodeInfo, approval: ActionGate.Approval? = null): Boolean {
        val decision = decide(node, approval)
        if (decision.verdict != ActionGate.Verdict.Allow) {
            Diag.i("control: tap refused (${decision.reason})")
            return false
        }
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        val bounds = Rect().also((target ?: node)::getBoundsInScreen)
        if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
            overlay.showActive()
            return true
        }
        return tap(bounds.exactCenterX(), bounds.exactCenterY())
    }

    /** Long-presses [node] via ACTION_LONG_CLICK or a 750ms hold gesture, guarded by [ActionGate]. */
    fun longPress(node: AccessibilityNodeInfo, approval: ActionGate.Approval? = null): Boolean {
        val decision = decide(node, approval)
        if (decision.verdict != ActionGate.Verdict.Allow) {
            Diag.i("control: long-press refused (${decision.reason})")
            return false
        }
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isLongClickable && !target.isClickable) target = target.parent
        val bounds = Rect().also((target ?: node)::getBoundsInScreen)
        if (target?.isLongClickable == true && target.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
            overlay.showActive()
            return true
        }
        if (bounds.isEmpty) return false
        return swipe(bounds.exactCenterX(), bounds.exactCenterY(), bounds.exactCenterX(), bounds.exactCenterY(), durationMs = LONG_PRESS_MS)
    }

    /** Long-presses a screen coordinate (for image-only controls found via SightAim). */
    fun longPressAt(x: Float, y: Float, label: String = "", approval: ActionGate.Approval? = null): Boolean {
        if (overlay.confirming) return false
        val node = nodeAt(x, y)
        val pkg = node?.packageName?.toString() ?: foregroundPackage()
        val decision = ActionGate.tap(
            pkg, guardPackage(), listOfNotNull(label, node?.let(::labelOf)).joinToString(" "),
            node?.viewIdResourceName.orEmpty(), node?.isPassword == true, locked(), approval,
            android.os.SystemClock.elapsedRealtime(),
            adNearby = node?.let(::nearAd) == true,
        )
        if (decision.verdict != ActionGate.Verdict.Allow) {
            Diag.i("control: longPressAt refused (${decision.reason})")
            return false
        }
        return swipe(x, y, x, y, durationMs = LONG_PRESS_MS)
    }

    /** Performs a directional swipe ("left", "right", "up", "down") or drag on the screen. */
    fun swipeDirection(direction: String, distance: String = "medium"): Boolean = runCatching {
        if (ActionGate.navigate(foregroundPackage(), guardPackage(), locked()).verdict != ActionGate.Verdict.Allow) return false
        val m = resources.displayMetrics
        val w = m.widthPixels.toFloat()
        val h = m.heightPixels.toFloat()
        val ratio = when (distance.lowercase()) {
            "short" -> 0.25f
            "long" -> 0.72f
            else -> 0.5f
        }
        val dur = when (distance.lowercase()) {
            "short" -> 160L
            "long" -> 320L
            else -> 230L
        }
        val dir = direction.lowercase().trim()
        val (x1, y1, x2, y2) = when (dir) {
            "left" -> arrayOf(w * (0.5f + ratio / 2f), h * 0.5f, w * (0.5f - ratio / 2f), h * 0.5f)
            "right" -> arrayOf(w * (0.5f - ratio / 2f), h * 0.5f, w * (0.5f + ratio / 2f), h * 0.5f)
            "up" -> arrayOf(w * 0.5f, h * (0.5f + ratio / 2f), w * 0.5f, h * (0.5f - ratio / 2f))
            else -> arrayOf(w * 0.5f, h * (0.5f - ratio / 2f), w * 0.5f, h * (0.5f + ratio / 2f))
        }
        swipe(x1, y1, x2, y2, dur)
    }.getOrDefault(false)

    /** Adjusts a slider/seekbar node to [percent] (0..100) via progress action or horizontal drag. */
    fun slideControl(node: AccessibilityNodeInfo, percent: Int): Boolean {
        val pkg = node.packageName?.toString().orEmpty()
        if (ActionGate.navigate(pkg, guardPackage(), locked()).verdict != ActionGate.Verdict.Allow) return false
        val p = percent.coerceIn(0, 100)
        val range = node.rangeInfo
        val bounds = Rect().also(node::getBoundsInScreen)
        val pad = (bounds.width() * 0.04f).coerceAtMost(12f)
        val left = bounds.left + pad
        val right = bounds.right - pad
        val currentRatio = if (range != null && range.max > range.min) {
            ((range.current - range.min) / (range.max - range.min)).coerceIn(0f, 1f)
        } else {
            0.5f
        }
        val startX = left + (right - left) * currentRatio
        val endX = left + (right - left) * (p / 100f)
        val cy = bounds.exactCenterY()
        if (range != null && range.max > range.min && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val target = range.min + (range.max - range.min) * (p / 100f)
            val args = Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, target)
            }
            if (node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, args)) {
                overlay.showActive()
                return true
            }
        }
        if (bounds.isEmpty || bounds.width() < 8) return false
        return swipe(startX, cy, endX, cy, durationMs = 360L)
    }

    /** Fallback brightness adjustment via Quick Settings slider when WRITE_SETTINGS isn't granted. */
    suspend fun adjustBrightnessViaQuickSettings(targetPercent: Int?, stepUp: Boolean?): Int? {
        if (locked()) return null
        val alreadySystemUi = foregroundPackage() == "com.android.systemui"
        if (!alreadySystemUi) {
            performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            delay(220)
        }
        var slider = findBrightnessSlider()
        if (slider == null) {
            val m = resources.displayMetrics
            swipe(m.widthPixels * 0.5f, m.heightPixels * 0.16f, m.widthPixels * 0.5f, m.heightPixels * 0.65f, 220L)
            delay(200)
            slider = findBrightnessSlider()
        }
        if (slider == null) {
            if (!alreadySystemUi && foregroundPackage() == "com.android.systemui") {
                performGlobalAction(GLOBAL_ACTION_BACK)
            }
            return null
        }
        val current = sliderPercent(slider) ?: 50
        val next = when {
            targetPercent != null -> targetPercent.coerceIn(1, 100)
            stepUp == true -> (current + 20).coerceIn(5, 100)
            stepUp == false -> (current - 20).coerceIn(5, 100)
            else -> current
        }
        val moved = slideControl(slider, next)
        delay(120)
        if (!alreadySystemUi) {
            repeat(2) {
                if (foregroundPackage() == "com.android.systemui") {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    delay(90)
                }
            }
        }
        return if (moved) next else null
    }

    private fun findBrightnessSlider(): AccessibilityNodeInfo? {
        val roots = buildList {
            runCatching {
                windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM }
                    .sortedByDescending { it.layer }
                    .mapNotNull { it.root }
            }.getOrDefault(emptyList()).forEach(::add)
            appRoot()?.let { if (it !in this) add(it) }
        }
        fun search(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
            if (depth > MAX_TREE_DEPTH) return null
            if (runCatching { node.isVisibleToUser }.getOrDefault(false)) {
                val label = runCatching { labelOf(node).lowercase() }.getOrDefault("")
                val viewId = runCatching { node.viewIdResourceName?.lowercase().orEmpty() }.getOrDefault("")
                val cls = runCatching { node.className?.toString()?.lowercase().orEmpty() }.getOrDefault("")
                val isSeek = node.rangeInfo != null || "seekbar" in cls || "slider" in cls
                if (isSeek && ("bright" in label || "bright" in viewId || node.packageName?.toString() == "com.android.systemui")) {
                    return node
                }
            }
            val count = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until count) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                search(child, depth + 1)?.let { return it }
            }
            return null
        }
        for (r in roots) {
            search(r, 0)?.let { return it }
        }
        return null
    }

    /**
     * Taps the WhatsApp / WhatsApp Business Send button for a user-initiated whatsapp_send
     * tool call once the message text is already visible in the chat box.
     */
    fun autoSendWhatsAppClick(node: AccessibilityNodeInfo): Boolean {
        if (locked()) return false
        val pkg = node.packageName?.toString().orEmpty()
        if (pkg != "com.whatsapp" && pkg != "com.whatsapp.w4b") return false
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        val bounds = Rect().also((target ?: node)::getBoundsInScreen)
        if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
            overlay.showActive()
            return true
        }
        return tap(bounds.exactCenterX(), bounds.exactCenterY())
    }

    fun type(node: AccessibilityNodeInfo, text: String): Boolean {
        val decision = ActionGate.type(
            node.packageName?.toString().orEmpty(), guardPackage(), node.isPassword,
            "${node.hintText ?: ""} ${node.contentDescription ?: ""} ${node.viewIdResourceName ?: ""}", locked(),
        )
        if (decision.verdict != ActionGate.Verdict.Allow) {
            Diag.i("control: typing refused (${decision.reason})")
            return false
        }
        overlay.showActive()
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun focusedField(): AccessibilityNodeInfo? = runCatching {
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
    }.getOrNull()

    /** Scrolls the biggest scrollable area; "down" shows what is further down. */
    fun scroll(down: Boolean): Boolean = runCatching {
        if (ActionGate.navigate(foregroundPackage(), guardPackage(), locked()).verdict != ActionGate.Verdict.Allow) {
            Diag.w("control: scroll refused by ActionGate")
            return false
        }
        val root = appRoot() ?: return false
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > MAX_TREE_DEPTH) return
            runCatching {
                if (node.isScrollable && node.isVisibleToUser) {
                    val r = Rect().also(node::getBoundsInScreen)
                    if (r.width() * r.height() > bestArea) {
                        best = node
                        bestArea = r.width() * r.height()
                    }
                }
                for (i in 0 until node.childCount) {
                    runCatching { node.getChild(i)?.let { visit(it, depth + 1) } }
                }
            }
        }
        visit(root, 0)
        val metrics = resources.displayMetrics
        val scrollBox = best?.let { Rect().also(it::getBoundsInScreen) }?.takeUnless { it.isEmpty }
        val sx = scrollBox?.exactCenterX() ?: (metrics.widthPixels / 2f)
        val topY = scrollBox?.let { it.top + it.height() * 0.25f } ?: (metrics.heightPixels * 0.3f)
        val botY = scrollBox?.let { it.top + it.height() * 0.75f } ?: (metrics.heightPixels * 0.7f)
        val (from, to) = if (down) botY to topY else topY to botY
        val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (best?.performAction(action) == true) {
            overlay.showActive()
            return true
        }
        swipe(sx, from, sx, to)
    }.getOrDefault(false)

    /**
     * The screen as a software bitmap, or null when Android refuses: before Android 11, or a
     * protected window (banking, payments and password screens come back as an error).
     */
    suspend fun screenshot(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { done ->
            ScreenshotApi30.take(this, done)
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private object ScreenshotApi30 {
        fun take(service: ControlService, done: CancellableContinuation<Bitmap?>) {
            runCatching {
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    service.mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(result: ScreenshotResult) {
                            val shot = runCatching {
                                result.hardwareBuffer.use { buffer ->
                                    Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                                }
                            }.getOrNull()
                            if (done.isActive) done.resume(shot)
                        }

                        override fun onFailure(errorCode: Int) {
                            Diag.w("control: screenshot refused ($errorCode)")
                            if (done.isActive) done.resume(null)
                        }
                    },
                )
            }.onFailure { err ->
                Diag.w("control: screenshot error (${err.javaClass.simpleName})")
                if (done.isActive) done.resume(null)
            }
        }
    }

    /**
     * Taps a screen point (click-by-sight, the grid). [ActionGate] judges whatever Android
     * reports under the point; a point with no control there counts as unlabelled and safe
     * only outside protected apps. [label] adds what the caller believes is there.
     */
    fun tapAt(x: Float, y: Float, label: String = "", approval: ActionGate.Approval? = null): Boolean {
        if (overlay.confirming) return false
        val node = nodeAt(x, y)
        val pkg = node?.packageName?.toString() ?: foregroundPackage()
        val decision = ActionGate.tap(
            pkg, guardPackage(), listOfNotNull(label, node?.let(::labelOf)).joinToString(" "),
            node?.viewIdResourceName.orEmpty(), node?.isPassword == true, locked(), approval,
            android.os.SystemClock.elapsedRealtime(),
            adNearby = node?.let(::nearAd) == true,
        )
        if (decision.verdict != ActionGate.Verdict.Allow) {
            Diag.i("control: tap refused (${decision.reason})")
            return false
        }
        return tap(x, y)
    }

    /** Back / Home / Recents through [ActionGate.navigate]. */
    fun globalAction(action: Int): ActionGate.Decision {
        val decision = ActionGate.navigate(foregroundPackage(), guardPackage(), locked())
        if (decision.verdict == ActionGate.Verdict.Allow && !performGlobalAction(action)) {
            Diag.w("control: globalAction($action) failed")
            return ActionGate.Decision(ActionGate.Verdict.Refuse, ActionGate.Reason.None)
        }
        return decision
    }

    /** The deepest visible node under a screen point, if the app exposes one there. */
    fun nodeAt(x: Float, y: Float): AccessibilityNodeInfo? = runCatching {
        val point = Rect()
        fun visit(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
            if (depth > MAX_TREE_DEPTH) return null
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            if (!visible) return null
            runCatching { node.getBoundsInScreen(point) }.onFailure { return null }
            if (!point.contains(x.toInt(), y.toInt())) return null
            val count = runCatching { node.childCount }.getOrDefault(0)
            for (i in count - 1 downTo 0) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                visit(child, depth + 1)?.let { return it }
            }
            return node
        }
        // Top window first, so JARVIS's own overlay (Allow / Stop) is found when it is there.
        windows.sortedByDescending { it.layer }.firstNotNullOfOrNull { it.root?.let { r -> visit(r, 0) } }
    }.getOrNull()

    /** Waits until [packageName] is in front (after opening an app). */
    suspend fun waitFor(packageName: String, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (foregroundPackage() == packageName) return true
            delay(60)
        }
        return false
    }

    /**
     * Waits briefly after an action for the next accessibility UI update instead of sleeping a flat 900 ms.
     * Once a UI event arrives after [sinceEventAt], waits 70 ms for adjacent views to finish layout.
     */
    suspend fun awaitSettle(sinceEventAt: Long, minWaitMs: Long = 140L, maxWaitMs: Long = 420L) {
        val started = android.os.SystemClock.elapsedRealtime()
        if (minWaitMs > 0L) delay(minWaitMs)
        while (android.os.SystemClock.elapsedRealtime() - started < maxWaitMs) {
            if (lastUiEventAt > sinceEventAt) {
                delay(70L)
                return
            }
            delay(50L)
        }
    }

    private fun tap(x: Float, y: Float) = swipe(x, y, x, y, durationMs = 35L)

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300): Boolean = runCatching {
        overlay.showActive()
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val ok = dispatchGesture(gesture, null, null)
        if (!ok) Diag.w("control: dispatchGesture rejected by system")
        ok
    }.onFailure { Diag.w("control: swipe error (${it.javaClass.simpleName})") }.getOrDefault(false)

    /** Double-taps at normalized screen coordinates (xFrac, yFrac in 0..1), e.g., liking a reel or zooming maps. */
    fun doubleTapNormalized(xFrac: Float, yFrac: Float): Boolean = runCatching {
        val m = resources.displayMetrics
        val x = (xFrac.coerceIn(0.05f, 0.95f) * m.widthPixels).coerceAtLeast(1f)
        val y = (yFrac.coerceIn(0.05f, 0.95f) * m.heightPixels).coerceAtLeast(1f)
        overlay.showActive()
        val p1 = Path().apply { moveTo(x, y); lineTo(x, y) }
        val p2 = Path().apply { moveTo(x, y); lineTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0, 45L))
            .addStroke(GestureDescription.StrokeDescription(p2, 110L, 45L))
            .build()
        dispatchGesture(gesture, null, null)
    }.onFailure { Diag.w("control: doubleTap error (${it.javaClass.simpleName})") }.getOrDefault(false)

    /** Two-finger pinch zoom in or out centered on screen (zoomIn=true spreads fingers apart). */
    fun pinchZoom(zoomIn: Boolean): Boolean = runCatching {
        val m = resources.displayMetrics
        val cx = m.widthPixels * 0.5f
        val cy = m.heightPixels * 0.5f
        val near = minOf(m.widthPixels, m.heightPixels) * 0.08f
        val far = minOf(m.widthPixels, m.heightPixels) * 0.34f
        val startOffset = if (zoomIn) near else far
        val endOffset = if (zoomIn) far else near
        overlay.showActive()
        val fingerA = Path().apply {
            moveTo(cx - startOffset, cy)
            lineTo(cx - endOffset, cy)
        }
        val fingerB = Path().apply {
            moveTo(cx + startOffset, cy)
            lineTo(cx + endOffset, cy)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(fingerA, 0, 320L))
            .addStroke(GestureDescription.StrokeDescription(fingerB, 0, 320L))
            .build()
        dispatchGesture(gesture, null, null)
    }.onFailure { Diag.w("control: pinchZoom error (${it.javaClass.simpleName})") }.getOrDefault(false)

    /** Drags from normalized (x1, y1) to (x2, y2) in 0..1 screen space. */
    fun dragNormalized(x1Frac: Float, y1Frac: Float, x2Frac: Float, y2Frac: Float, durationMs: Long = 450L): Boolean {
        val m = resources.displayMetrics
        val x1 = x1Frac.coerceIn(0.03f, 0.97f) * m.widthPixels
        val y1 = y1Frac.coerceIn(0.03f, 0.97f) * m.heightPixels
        val x2 = x2Frac.coerceIn(0.03f, 0.97f) * m.widthPixels
        val y2 = y2Frac.coerceIn(0.03f, 0.97f) * m.heightPixels
        return swipe(x1, y1, x2, y2, durationMs.coerceIn(150L, 1200L))
    }

    private fun ownLabel(node: AccessibilityNodeInfo): String =
        (node.text ?: node.contentDescription ?: node.hintText)?.toString()?.trim().orEmpty()

    private fun childText(node: AccessibilityNodeInfo): String {
        val parts = mutableListOf<String>()
        fun visit(n: AccessibilityNodeInfo) {
            if (parts.size >= 3) return
            ownLabel(n).takeIf { it.isNotEmpty() && n !== node }?.let { parts += it }
            for (i in 0 until n.childCount) n.getChild(i)?.let(::visit)
        }
        visit(node)
        return parts.joinToString(" · ")
    }

    private fun role(node: AccessibilityNodeInfo): String = when {
        node.rangeInfo != null -> "slider"
        node.isEditable -> "field"
        node.isCheckable -> if (node.isChecked) "switch on" else "switch off"
        node.isClickable || node.isLongClickable -> "button"
        else -> "text"
    }

    private fun sliderPercent(node: AccessibilityNodeInfo): Int? {
        val range = node.rangeInfo ?: return null
        if (range.max <= range.min) return null
        return (((range.current - range.min) / (range.max - range.min)) * 100f).toInt().coerceIn(0, 100)
    }

    private fun regionHint(node: AccessibilityNodeInfo, sw: Int, sh: Int): String {
        val r = Rect().also(node::getBoundsInScreen)
        if (r.isEmpty) return ""
        val cx = r.exactCenterX()
        val cy = r.exactCenterY()
        val v = when {
            cy < sh * 0.16f -> "top"
            cy > sh * 0.84f -> "bottom"
            else -> ""
        }
        val h = when {
            cx < sw * 0.25f -> "left"
            cx > sw * 0.75f -> "right"
            else -> ""
        }
        return listOfNotNull(v.ifEmpty { null }, h.ifEmpty { null }).joinToString("-")
    }


    data class MapsUiState(
        val inActiveNav: Boolean,
        val startButton: AccessibilityNodeInfo?,
        val hasChooserOrError: Boolean,
    )

    /** Inspects Google Maps's current screen to tell active turn-by-turn navigation from route preview. */
    fun inspectMapsScreen(): MapsUiState = runCatching {
        val root = appRoot()
        if (root?.packageName?.toString() != GoogleMapsPip.MAPS_PACKAGE) {
            return MapsUiState(inActiveNav = false, startButton = null, hasChooserOrError = false)
        }
        var navSignals = 0
        var startBtn: AccessibilityNodeInfo? = null
        var chooserOrError = false

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > MAX_TREE_DEPTH) return
            runCatching {
                if (!node.isVisibleToUser) return
                val own = ownLabel(node).lowercase()
                val full = if (node.isClickable && own.isEmpty()) childText(node).lowercase() else own
                val viewId = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()

                if (startBtn == null && (node.isClickable || hasClickableParent(node))) {
                    val isStart = own == "start" ||
                        own == "start navigation" ||
                        own == "शुरू करें" ||
                        own == "नेविगेशन शुरू करें" ||
                        full == "start" ||
                        full == "start navigation" ||
                        viewId == "start_button" ||
                        "start_navigation" in viewId
                    if (isStart) startBtn = node
                }

                if (
                    "exit navigation" in full ||
                    "close navigation" in full ||
                    "stop navigation" in full ||
                    "re-center" in full ||
                    "recenter" in full ||
                    "route overview" in full ||
                    "search along route" in full ||
                    "mute voice" in full ||
                    "alerts only" in full ||
                    "नेविगेशन बंद" in full ||
                    "नेविगेशन से बाहर" in full ||
                    "recenter" in viewId ||
                    "close_navigation" in viewId ||
                    "exit_navigation" in viewId ||
                    "nav_close" in viewId ||
                    "route_overview" in viewId ||
                    "navigation_eta" in viewId ||
                    "turn_card" in viewId
                ) {
                    navSignals++
                }

                if (
                    "did you mean" in full ||
                    "choose a destination" in full ||
                    "choose destination" in full ||
                    "no route found" in full ||
                    "can't find a way" in full ||
                    "couldn't find" in full
                ) {
                    chooserOrError = true
                }

                for (i in 0 until node.childCount) {
                    runCatching { node.getChild(i)?.let { visit(it, depth + 1) } }
                }
            }
        }
        visit(root, 0)
        MapsUiState(
            inActiveNav = navSignals > 0 && startBtn == null,
            startButton = startBtn,
            hasChooserOrError = chooserOrError,
        )
    }.getOrDefault(MapsUiState(inActiveNav = false, startButton = null, hasChooserOrError = false))

    /** True if Google Maps has an open window (foreground or PiP) right now. */
    fun isGoogleMapsOpen(): Boolean = runCatching {
        foregroundPackage() == GoogleMapsPip.MAPS_PACKAGE ||
            windows.any { it.root?.packageName?.toString() == GoogleMapsPip.MAPS_PACKAGE }
    }.getOrDefault(false)

    /** Attempts to close/exit active Google Maps navigation (foreground or PiP window). */
    fun exitGoogleMapsNavigation(): Boolean {
        val mapsRoots = buildList {
            appRoot()?.takeIf { it.packageName?.toString() == GoogleMapsPip.MAPS_PACKAGE }?.let(::add)
            runCatching {
                windows.sortedByDescending { it.layer }.mapNotNull { w ->
                    w.root?.takeIf { it.packageName?.toString() == GoogleMapsPip.MAPS_PACKAGE }
                }
            }.getOrDefault(emptyList()).forEach(::add)
        }
        for (root in mapsRoots) {
            val target = findExitNode(root)
            if (target != null && click(target)) return true
        }
        return false
    }

    private fun findExitNode(node: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > MAX_TREE_DEPTH) return null
        val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
        if (!visible) return null
        val label = runCatching { labelOf(node).lowercase() }.getOrDefault("")
        val viewId = runCatching { node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty() }.getOrDefault("")
        val matches = "exit navigation" in label ||
            "close navigation" in label ||
            "stop navigation" in label ||
            label == "exit" ||
            label == "close" ||
            "close_navigation" in viewId ||
            "exit_navigation" in viewId ||
            "nav_close" in viewId ||
            "dismiss_pip" in viewId
        if (matches && (runCatching { node.isClickable }.getOrDefault(false) || hasClickableParent(node))) return node
        val count = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            findExitNode(child, depth + 1)?.let { return it }
        }
        return null
    }

    /** Fallback for answering or declining/ending an incoming or active call when TelecomManager needs UI help (e.g. VoIP/OEM dialers). */
    fun tapCallButton(accept: Boolean): Boolean = runCatching {
        val roots = currentCallRoots()
        for (root in roots) {
            val target = findCallControlNode(root, accept) ?: continue
            var clickable: AccessibilityNodeInfo? = target
            var steps = 0
            while (clickable != null && steps < MAX_TREE_DEPTH && !runCatching { clickable!!.isClickable }.getOrDefault(false)) {
                clickable = runCatching { clickable?.parent }.getOrNull()
                steps++
            }
            if (runCatching { clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false) == true) {
                Diag.i("control: tapCallButton(accept=$accept) clicked via node")
                return true
            }
            val bounds = Rect()
            if (runCatching { target.getBoundsInScreen(bounds) }.isSuccess && !bounds.isEmpty) {
                if (tap(bounds.exactCenterX(), bounds.exactCenterY())) {
                    Diag.i("control: tapCallButton(accept=$accept) tapped via bounds")
                    return true
                }
                if (accept) {
                    val viewId = runCatching { target.viewIdResourceName?.lowercase().orEmpty() }.getOrDefault("")
                    val label = runCatching { labelOf(target).lowercase() }.getOrDefault("")
                    val swipeHint = "swipe" in viewId || "slide" in viewId || "answer" in viewId || "swipe" in label
                    if (swipeHint && swipe(
                            bounds.exactCenterX(),
                            bounds.exactCenterY(),
                            bounds.exactCenterX(),
                            (bounds.exactCenterY() - 320f).coerceAtLeast(100f),
                            durationMs = 320L,
                        )
                    ) {
                        Diag.i("control: tapCallButton(accept=true) swiped up on answer control")
                        return true
                    }
                }
            }
        }
        Diag.w("control: tapCallButton(accept=$accept) found no matching call UI control")
        false
    }.onFailure { Diag.w("control: tapCallButton error (${it.javaClass.simpleName})") }.getOrDefault(false)

    /** True when a visible non-JARVIS incoming call answer/accept button is still on screen. */
    fun hasIncomingAnswerUiVisible(): Boolean = runCatching {
        currentCallRoots().any { findCallControlNode(it, accept = true) != null }
    }.getOrDefault(false)

    /**
     * True when a visible non-JARVIS call screen shows active/ongoing call controls
     * (end/hangup/mute/speaker) and no incoming answer/accept button.
     */
    fun isActiveCallUiVisible(): Boolean = runCatching {
        val roots = currentCallRoots()
        if (roots.any { findCallControlNode(it, accept = true) != null }) return@runCatching false
        roots.any { findActiveCallIndicator(it) }
    }.getOrDefault(false)

    private fun currentCallRoots(): List<AccessibilityNodeInfo> = buildList {
        appRoot()?.let(::add)
        runCatching {
            windows.sortedByDescending { it.layer }.mapNotNull { it.root }
        }.getOrDefault(emptyList()).forEach { if (it !in this) add(it) }
    }

    private fun findActiveCallIndicator(node: AccessibilityNodeInfo, depth: Int = 0): Boolean {
        if (depth > MAX_TREE_DEPTH) return false
        val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
        if (!visible) return false
        val pkg = runCatching { node.packageName?.toString().orEmpty() }.getOrDefault("")
        if (pkg == packageName) return false
        val label = runCatching { labelOf(node).lowercase() }.getOrDefault("")
        val viewId = runCatching { node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty() }.getOrDefault("")
        val looksLikeTimer = ACTIVE_CALL_TIMER.matches(label.trim())
        val isOngoing = "ongoing voice call" in label || "ongoing video call" in label ||
            "end call" in label || "hang up" in label ||
            "end_call" in viewId || "hangup" in viewId || "leave_call" in viewId ||
            "call_duration" in viewId || "call_timer" in viewId
        if (looksLikeTimer || isOngoing) return true
        val count = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            if (findActiveCallIndicator(child, depth + 1)) return true
        }
        return false
    }

    private fun findCallControlNode(node: AccessibilityNodeInfo, accept: Boolean, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > MAX_TREE_DEPTH) return null
        val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
        if (!visible) return null
        val pkg = runCatching { node.packageName?.toString().orEmpty() }.getOrDefault("")
        if (pkg == packageName) return null
        val label = runCatching { labelOf(node).lowercase() }.getOrDefault("")
        val viewId = runCatching { node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty() }.getOrDefault("")
        val matches = if (accept) {
            val bad = "decline" in label || "reject" in label || "end" in label || "hang" in label ||
                "sms" in label || "message" in label || "reply" in label || "callback" in label ||
                "call back" in label || "missed" in label || "mute" in label || "speaker" in label ||
                "decline" in viewId || "reject" in viewId || "end_call" in viewId || "hangup" in viewId ||
                "reply" in viewId || "message" in viewId
            !bad && (
                label == "answer" || label == "accept" || label == "pick up" || label == "receive" ||
                    label == "join" || label == "answer call" || label == "accept call" ||
                    "answer call" in label || "accept call" in label || "swipe up to answer" in label ||
                    "उत्तर" in label || "स्वीकार" in label || "उठाओ" in label || "जवाब" in label ||
                    "answer_call" in viewId || "accept_call" in viewId ||
                    "answer_btn" in viewId || "accept_btn" in viewId ||
                    "voip_answer" in viewId || "incoming_call_answer" in viewId ||
                    "call_answer" in viewId || "answer_button" in viewId ||
                    "accept_button" in viewId || viewId == "answer" || viewId == "accept"
                )
        } else {
            label == "decline" || label == "reject" || label == "dismiss" || label == "end" ||
                "end call" in label || "hang up" in label || "disconnect" in label ||
                "decline call" in label || "reject call" in label || "leave call" in label ||
                "काटें" in label || "काट" in label || "अस्वीकार" in label ||
                "decline" in viewId || "reject" in viewId || "end_call" in viewId ||
                "hangup" in viewId || "leave_call" in viewId
        }
        val actionable = runCatching { node.isClickable }.getOrDefault(false) ||
            hasClickableParent(node) ||
            (accept && ("swipe" in viewId || "slide" in viewId || "swipe up to answer" in label))
        if (matches && actionable) return node
        val count = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until count) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            findCallControlNode(child, accept, depth + 1)?.let { return it }
        }
        return null
    }

    private fun hasClickableParent(node: AccessibilityNodeInfo): Boolean {
        var p = runCatching { node.parent }.getOrNull()
        var steps = 0
        while (p != null && steps < MAX_TREE_DEPTH) {
            if (runCatching { p!!.isClickable }.getOrDefault(false)) return true
            p = runCatching { p?.parent }.getOrNull()
            steps++
        }
        return false
    }

    companion object {
        private val ACTIVE_CALL_TIMER = Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$")
        private const val MAX_TREE_DEPTH = 40
        private const val CARD_SHARE = 0.12 // a control bigger than this part of the screen is content
        private const val LONG_PRESS_MS = 750L
        @Volatile var instance: ControlService? = null
            private set

        fun isEnabledInSettings(context: android.content.Context): Boolean {
            val wanted = android.content.ComponentName(context, ControlService::class.java).flattenToString()
            val enabled = runCatching {
                android.provider.Settings.Secure.getString(
                    context.contentResolver,
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            }.getOrNull().orEmpty()
            return enabled.split(':').any { it.equals(wanted, ignoreCase = true) }
        }
    }
}
