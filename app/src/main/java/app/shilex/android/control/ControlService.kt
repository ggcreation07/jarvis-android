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
import app.shilex.android.Diag
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * JARVIS's phone control (Android Accessibility). It only acts when a tool asks, never on
 * its own; risky taps wait for the user's Allow on [ControlOverlay]. Nothing it reads is
 * stored or logged.
 */
class ControlService : AccessibilityService() {
    // Lazy: Android can destroy the service before it ever connects.
    private val overlayLazy = lazy { ControlOverlay(this) }
    val overlay: ControlOverlay by overlayLazy
    private val numbersLazy = lazy { NumberOverlay(this) }

    /** "Show numbers" (voice navigation). */
    val numbers: NumberOverlay by numbersLazy
    private val indicatorLazy = lazy { ActiveIndicator(this) }
    val indicator: ActiveIndicator by indicatorLazy

    // The power button locks the phone: the control session ends and the screen stays off.
    private val screenOff = ScreenOffReceiver()

    // Numbers from the last ui_read, so "tap 4" means what the model just saw.
    @Volatile private var lastNodes: Map<Int, AccessibilityNodeInfo> = emptyMap()

    override fun onServiceConnected() {
        instance = this
        Diag.i("control: on")
        promoteToForeground()
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                screenOff,
                android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.onFailure { Diag.w("control: screenOff receiver error: ${it.message}") }
    }

    private fun promoteToForeground() {
        val channelId = "jarvis_control_channel"
        val channel = android.app.NotificationChannel(
            channelId,
            "JARVIS Accessibility",
            android.app.NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
            description = "Keeps JARVIS phone control active without system battery termination."
        }
        runCatching {
            getSystemService(android.app.NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = androidx.core.app.NotificationCompat.Builder(this, channelId)
            .setContentTitle("${app.shilex.android.Branding.ASSISTANT_NAME} Accessibility")
            .setContentText("Phone control active")
            .setSmallIcon(app.shilex.android.R.drawable.ic_notification)
            .setCategory(androidx.core.app.NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setSilent(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        runCatching {
            androidx.core.app.ServiceCompat.startForeground(this, CONTROL_NOTIFICATION_ID, notification, type)
        }.onFailure { err ->
            Diag.w("control: startForeground(type=$type) failed (${err.javaClass.simpleName}: ${err.message}); retrying fallback")
            runCatching { startForeground(CONTROL_NOTIFICATION_ID, notification) }
                .onFailure { Diag.w("control: fallback startForeground failed: ${it.message}") }
        }
    }

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        Diag.i("control: task removed (kept alive)")
        promoteToForeground()
        super.onTaskRemoved(rootIntent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !numbersLazy.isInitialized() || !numbers.showing) return
        runCatching {
            numbers.onScreenEvent(event)
        }.onFailure { Diag.w("control: onAccessibilityEvent error: ${it.message}") }
    }

    override fun onInterrupt() {
        runCatching { Diag.i("control: interrupt") }
    }

    override fun onDestroy() {
        runCatching {
            if (instance === this) instance = null
            ControlSession.end("phone control stopped")
            runCatching { unregisterReceiver(screenOff) }
            if (indicatorLazy.isInitialized()) indicator.hide()
            if (overlayLazy.isInitialized()) overlay.hideAll()
            if (numbersLazy.isInitialized()) numbers.hide()
            stopForeground(STOP_FOREGROUND_REMOVE)
            Diag.i("control: off")
        }
        super.onDestroy()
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
        if (active != null && !own(activePkg) && activeIsApp()) return active
        val top = runCatching {
            windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
                .sortedByDescending { it.layer }
                .firstNotNullOfOrNull { w -> w.root?.takeIf { !own(it.packageName?.toString()) } }
        }.getOrNull()
        if (top?.packageName?.toString() != activePkg) {
            Diag.i("control: active window is ${activePkg ?: "none"}, reading the app ${top?.packageName ?: "none"}")
        }
        top ?: active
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
        val elements = mutableListOf<ScreenElement>()
        val nodes = mutableMapOf<Int, AccessibilityNodeInfo>()
        var more = false
        fun visit(node: AccessibilityNodeInfo, insideTappable: Boolean) {
            runCatching {
                if (!node.isVisibleToUser) return
                if (node.isScrollable) more = true
                val tappable = node.isClickable || node.isEditable || node.isCheckable
                val own = ownLabel(node)
                val include = when {
                    tappable -> true
                    own.isNotEmpty() && !insideTappable -> true
                    else -> false
                }
                if (include && elements.size < ScreenText.MAX_ELEMENTS) {
                    val text = own.ifEmpty { childText(node) }.ifEmpty { node.viewIdResourceName?.substringAfterLast('/').orEmpty() }
                    if (text.isNotEmpty() || node.isEditable) {
                        val number = elements.size + 1
                        elements += ScreenElement(number, role(node), text, if (node.isEditable) node.text?.toString().orEmpty() else "")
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

    fun node(number: Int): AccessibilityNodeInfo? = lastNodes[number]?.takeIf { it.refresh() }

    /** The first visible node (screen order) that matches [test]. */
    fun findFirst(test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val root = appRoot() ?: return null
        fun visit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (!node.isVisibleToUser) return null
            if (test(node)) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)?.let { return it }
            return null
        }
        return visit(root)
    }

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

    fun locked(): Boolean = getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked

    /** Taps [node] if [ActionGate] allows it (risky ones need the finger's [approval]). */
    fun click(node: AccessibilityNodeInfo, approval: ActionGate.Approval? = null): Boolean {
        val decision = decide(node, approval)
        if (decision.verdict != ActionGate.Verdict.Allow) {
            Diag.i("control: tap refused (${decision.reason})")
            return false
        }
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        val bounds = Rect().also(node::getBoundsInScreen)
        return tap(bounds.exactCenterX(), bounds.exactCenterY())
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
        if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        val bounds = Rect().also(node::getBoundsInScreen)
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
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun focusedField(): AccessibilityNodeInfo? =
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }

    /** Scrolls the biggest scrollable area; "down" shows what is further down. */
    fun scroll(down: Boolean): Boolean {
        if (ActionGate.navigate(foregroundPackage(), packageName, locked()).verdict != ActionGate.Verdict.Allow) return false
        val root = appRoot() ?: return false
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0
        fun visit(node: AccessibilityNodeInfo) {
            if (node.isScrollable && node.isVisibleToUser) {
                val r = Rect().also(node::getBoundsInScreen)
                if (r.width() * r.height() > bestArea) {
                    best = node
                    bestArea = r.width() * r.height()
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        visit(root)
        val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (best?.performAction(action) == true) return true
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels / 2f
        val (from, to) = if (down) metrics.heightPixels * 0.7f to metrics.heightPixels * 0.3f else metrics.heightPixels * 0.3f to metrics.heightPixels * 0.7f
        return swipe(x, from, x, to)
    }

    /**
     * The screen as a software bitmap, or null when Android refuses: before Android 11, or a
     * protected window (banking, payments and password screens come back as an error).
     */
    suspend fun screenshot(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { done ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val shot = result.hardwareBuffer.use { buffer ->
                            Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                        }
                        done.resume(shot)
                    }

                    override fun onFailure(errorCode: Int) {
                        Diag.w("control: screenshot refused ($errorCode)")
                        done.resume(null)
                    }
                },
            )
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
        val decision = ActionGate.navigate(foregroundPackage(), packageName, locked())
        if (decision.verdict == ActionGate.Verdict.Allow && !performGlobalAction(action)) {
            return ActionGate.Decision(ActionGate.Verdict.Refuse, ActionGate.Reason.None)
        }
        return decision
    }

    /** The deepest visible node under a screen point, if the app exposes one there. */
    fun nodeAt(x: Float, y: Float): AccessibilityNodeInfo? {
        val point = Rect()
        fun visit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (!node.isVisibleToUser) return null
            node.getBoundsInScreen(point)
            if (!point.contains(x.toInt(), y.toInt())) return null
            for (i in node.childCount - 1 downTo 0) node.getChild(i)?.let(::visit)?.let { return it }
            return node
        }
        // Top window first, so JARVIS's own overlay (Allow / Stop) is found when it is there.
        return windows.sortedByDescending { it.layer }.firstNotNullOfOrNull { it.root?.let(::visit) }
    }

    /** Waits until [packageName] is in front (after opening an app). */
    suspend fun waitFor(packageName: String, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (foregroundPackage() == packageName) return true
            delay(250)
        }
        return false
    }

    private fun tap(x: Float, y: Float) = swipe(x, y, x, y, durationMs = 60)

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return dispatchGesture(gesture, null, null)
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
        node.isEditable -> "field"
        node.isCheckable -> if (node.isChecked) "switch on" else "switch off"
        node.isClickable -> "button"
        else -> "text"
    }


    data class MapsUiState(
        val inActiveNav: Boolean,
        val startButton: AccessibilityNodeInfo?,
        val hasChooserOrError: Boolean,
    )

    /** Inspects Google Maps's current screen to tell active turn-by-turn navigation from route preview. */
    fun inspectMapsScreen(): MapsUiState {
        val root = appRoot()
        if (root?.packageName?.toString() != GoogleMapsPip.MAPS_PACKAGE) {
            return MapsUiState(inActiveNav = false, startButton = null, hasChooserOrError = false)
        }
        var navSignals = 0
        var startBtn: AccessibilityNodeInfo? = null
        var chooserOrError = false

        fun visit(node: AccessibilityNodeInfo) {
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
                node.getChild(i)?.let(::visit)
            }
        }
        visit(root)
        return MapsUiState(
            inActiveNav = navSignals > 0 && startBtn == null,
            startButton = startBtn,
            hasChooserOrError = chooserOrError,
        )
    }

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

    private fun findExitNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (!node.isVisibleToUser) return null
        val label = labelOf(node).lowercase()
        val viewId = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()
        val matches = "exit navigation" in label ||
            "close navigation" in label ||
            "stop navigation" in label ||
            label == "exit" ||
            label == "close" ||
            "close_navigation" in viewId ||
            "exit_navigation" in viewId ||
            "nav_close" in viewId ||
            "dismiss_pip" in viewId
        if (matches && (node.isClickable || hasClickableParent(node))) return node
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let(::findExitNode)?.let { return it }
        }
        return null
    }

    /** Fallback for answering or declining/ending an incoming or active call when TelecomManager needs UI help (e.g. VoIP/OEM dialers). */
    fun tapCallButton(accept: Boolean): Boolean {
        val roots = buildList {
            appRoot()?.let(::add)
            runCatching {
                windows.sortedByDescending { it.layer }.mapNotNull { it.root }
            }.getOrDefault(emptyList()).forEach { if (it !in this) add(it) }
        }
        for (root in roots) {
            val target = findCallControlNode(root, accept) ?: continue
            var clickable: AccessibilityNodeInfo? = target
            while (clickable != null && !clickable.isClickable) clickable = clickable.parent
            if (clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
            val bounds = Rect().also(target::getBoundsInScreen)
            if (!bounds.isEmpty && tap(bounds.exactCenterX(), bounds.exactCenterY())) return true
        }
        return false
    }

    private fun findCallControlNode(node: AccessibilityNodeInfo, accept: Boolean): AccessibilityNodeInfo? {
        if (!node.isVisibleToUser) return null
        val pkg = node.packageName?.toString().orEmpty()
        if (pkg == packageName) return null
        val label = labelOf(node).lowercase()
        val viewId = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()
        val matches = if (accept) {
            val bad = "decline" in label || "reject" in label || "end" in label || "sms" in label || "message" in label
            !bad && (
                label == "answer" || label == "accept" || label == "pick up" || label == "receive" ||
                    "answer call" in label || "accept call" in label || "उत्तर दें" in label || "स्वीकार" in label ||
                    "answer" in viewId || "accept" in viewId
                )
        } else {
            label == "decline" || label == "reject" || label == "dismiss" || label == "end" ||
                "end call" in label || "hang up" in label || "decline call" in label || "reject call" in label ||
                "काटें" in label || "अस्वीकार" in label ||
                "decline" in viewId || "reject" in viewId || "end_call" in viewId || "hangup" in viewId
        }
        if (matches && (node.isClickable || hasClickableParent(node))) return node
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { findCallControlNode(it, accept) }?.let { return it }
        }
        return null
    }

    private fun hasClickableParent(node: AccessibilityNodeInfo): Boolean {
        var p = node.parent
        while (p != null) {
            if (p.isClickable) return true
            p = p.parent
        }
        return false
    }

    companion object {
        private const val CONTROL_NOTIFICATION_ID = 777
        private const val CARD_SHARE = 0.12 // a control bigger than this part of the screen is content
        @Volatile var instance: ControlService? = null
            private set
    }
}
