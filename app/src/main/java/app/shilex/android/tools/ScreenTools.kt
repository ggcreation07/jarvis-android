package app.shilex.android.tools

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo
import app.shilex.android.Branding
import app.shilex.android.control.ActionGate
import app.shilex.android.control.ControlRules
import app.shilex.android.control.ControlService
import app.shilex.android.control.ScreenText
import app.shilex.android.control.SightAim
import app.shilex.android.data.KeyVault
import app.shilex.android.data.Network
import org.json.JSONObject

/**
 * Accessibility-based screen control, same tool names as desktop. The model reads the
 * screen, then taps / types / scrolls by element number. Risky taps wait for the user's
 * Allow on JARVIS's own card; money, password and settings apps are never touched.
 */
object ScreenTools {
    fun all(): List<PhoneTool> = listOf(UiRead, UiSee, ScreenShareTool, UiClick, UiLongPress, UiTapSeen, UiType, UiScroll, UiSwipe, UiGesture, UiKey, HandToUser)

    /** The control service, or the tool result explaining why it can't be used. */
    private fun control(): Pair<ControlService?, JSONObject?> {
        val service = ControlService.instance
            ?: return null to Results.failed(
                "control_off",
                "Accessibility permission is off. Tell the user to turn it on: open ${Branding.ASSISTANT_NAME} and turn on Accessibility.",
            )
        if (service.overlay.stopped) {
            return null to Results.failed("stopped_by_user", "The user pressed Stop. Don't control the phone until they ask again.")
        }
        return service to null
    }

    /** Reads the screen after an action, so the model sees the result without another call. */
    private suspend fun afterAction(
        service: ControlService,
        did: String,
        sinceEventAt: Long,
        minWaitMs: Long = 140L,
        maxWaitMs: Long = 420L,
    ): JSONObject {
        service.overlay.showActive()
        service.awaitSettle(sinceEventAt, minWaitMs, maxWaitMs)
        val snap = service.snapshot() ?: return Results.done("$did The screen couldn't be read.")
        if (snap.blocked) return Results.done("$did Now in ${snap.appLabel}, which ${Branding.ASSISTANT_NAME} doesn't read.")
        return Results.done("$did Screen now:\n" + ScreenText.describe(snap.appLabel, snap.elements, snap.more))
    }

    private fun blocked(app: String) = Results.failed(
        "blocked",
        "${Branding.ASSISTANT_NAME} doesn't read or touch $app (money, passwords or app store). The user does this part.",
    )

    /** Paying is always the user's: a pay or buy tap is refused, not offered on the Allow card. */
    private fun payment(label: String) = Results.failed(
        "payment_is_users",
        "\"${ScreenText.shorten(label.ifEmpty { "This" })}\" pays. Stop here: tell the user the total on screen and that they " +
            "tap it and pay themselves. Don't try another way.",
    )

    private object UiRead : PhoneTool {
        override val name = "ui_read"

        override fun declaration() = Schema.function(
            name,
            "Reads the app on screen as a numbered list of buttons, fields and text. Use before tapping.",
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val (service, problem) = control()
            service ?: return problem!!
            val snap = service.snapshot() ?: return Results.failed("no_screen", "The screen couldn't be read.")
            if (snap.packageName == host.context.packageName) {
                return Results.failed(
                    "own_screen",
                    "The user is looking at ${Branding.ASSISTANT_NAME} itself. Ask them to open the app they mean, or offer open_app.",
                )
            }
            if (snap.blocked) return blocked(snap.appLabel)
            return Results.done(ScreenText.describe(snap.appLabel, snap.elements, snap.more))
        }
    }

    private object UiSee : PhoneTool {
        override val name = "ui_see"

        override fun declaration() = Schema.function(
            name,
            "Looks at a live screenshot of the current phone screen using vision. Use when the user asks what is on screen, " +
                "when ui_read misses icons/sliders/popups (like 3 dots, gear, arrows, or quick settings), or to find where an option lives.",
            Schema.string("question", "Optional focus question about what to look for, e.g. \"Where is the 3-dots menu or brightness slider?\"."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val (service, problem) = control()
            service ?: return problem!!
            val pkg = service.foregroundPackage()
            if (pkg == host.context.packageName) {
                return Results.failed(
                    "own_screen",
                    "The user is looking at ${Branding.ASSISTANT_NAME} itself. Open another app first or ask them what app they want.",
                )
            }
            if (ControlRules.blocked(pkg)) return blocked("this app")
            val key = KeyVault(host.context).read(KeyVault.GEMINI_KEY)
                ?: return Results.failed("no_key", "Looking at the live screen needs the Gemini key.")
            val shot = service.screenshot() ?: return Results.failed(
                "no_sight",
                "This screen can't be looked at (protected window or Android older than 11). Use ui_read instead.",
            )
            val snap = service.snapshot()
            val lowBw = Network.isPoorOrOffline(host.context)
            val visionText = when (val seen = SightAim(host.http, key, lowBandwidth = lowBw).describeScreen(shot, args.text("question"))) {
                is SightAim.DescribeOutcome.Ready -> seen.description
                is SightAim.DescribeOutcome.Failed -> return Results.failed("sight_failed", seen.message)
            }
            val treeText = snap?.takeUnless { it.blocked }
                ?.let { "\n\nNumbered controls for ui_click / ui_long_press:\n" + ScreenText.describe(it.appLabel, it.elements, it.more) }
                .orEmpty()
            return Results.done("Live screen sight:\n$visionText$treeText")
        }
    }

    private object ScreenShareTool : PhoneTool {
        override val name = "screen_share"

        override fun declaration() = Schema.function(
            name,
            "Starts or stops live continuous screen sharing directly into this voice session so you can watch the user's phone screen in real time. " +
                "Call with action=\"start\" when the user says \"mere phone ki screen dekho\", \"screen dekho\", \"screen share karo\", or \"look at my screen\". " +
                "Call with action=\"stop\" when they ask to stop sharing.",
            Schema.string("action", "Whether to start or stop live screen sharing.", required = true, choices = listOf("start", "stop")),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val enable = args.text("action").lowercase() != "stop"
            val outcome = host.setScreenSharing(enable)
            return if (outcome.ok) Results.done(outcome.message) else Results.failed(outcome.code, outcome.message)
        }
    }

    private object UiClick : PhoneTool {
        override val name = "ui_click"

        override fun declaration() = Schema.function(
            name,
            "Taps an element from the last ui_read, by number (preferred) or exact label. Actions the user asked for " +
                "(sharing reels/posts, sending messages, replying, installing, confirming, calling) run automatically; only payments are refused.",
            Schema.integer("number", "Element number from ui_read."),
            Schema.string("label", "The element's label, if no number."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val (service, problem) = control()
            service ?: return problem!!
            val node = target(service, args) ?: return Results.failed(
                "not_found",
                "No such element on screen now. Call ui_read and use a number from it.",
            )
            node.second?.let { return it }
            val target = node.first!!
            val pkg = target.packageName?.toString().orEmpty()
            if (ControlRules.blocked(pkg)) return blocked(pkg)
            val label = service.labelOf(target)
            val risk = ControlRules.clickRisk(label, target.viewIdResourceName.orEmpty())
            if (risk == ControlRules.Risk.Money) return payment(label)
            var approval: ActionGate.Approval? = null
            if (risk != ControlRules.Risk.Safe) {
                val gateKey = service.approvalKey(target)
                val viewId = target.viewIdResourceName.orEmpty()
                approval = host.autoActionApproval(pkg, risk, gateKey, label, viewId)
                    ?: service.overlay.approve(
                        "Tap \"${ScreenText.shorten(label.ifEmpty { "this button" })}\"",
                        gateKey,
                        risk,
                    )
                    ?: return Results.failed("cancelled", "The user didn't allow it. Don't try again unless they ask.")
            }
            val since = service.lastUiEventAt
            if (!service.click(target, approval)) return Results.failed("tap_failed", "The tap didn't go through.")
            return afterAction(service, "Tapped \"${ScreenText.shorten(label)}\".", since)
        }

        /** (node, null) when found, (null, question) when several labels match, null when none. */
        private fun target(service: ControlService, args: JSONObject): Pair<AccessibilityNodeInfo?, JSONObject?>? {
            val number = args.optInt("number", 0)
            if (number > 0) return service.node(number)?.let { it to null }
            val label = args.text("label")
            val snap = service.snapshot() ?: return null
            if (snap.blocked) return null to blocked(snap.appLabel)
            val matches = ScreenText.find(snap.elements, label)
            return when {
                matches.isEmpty() -> null
                matches.size > 1 -> null to Results.ask(
                    "Several elements match. Ask which, or use a number.",
                    matches.take(6).map { "${it.number}. ${it.label}" },
                )
                else -> service.node(matches.single().number)?.let { it to null }
            }
        }
    }

    private object UiLongPress : PhoneTool {
        override val name = "ui_long_press"

        override fun declaration() = Schema.function(
            name,
            "Long-presses (press and hold) an element from ui_read by number or label, OR by visual description (target) when not listed.",
            Schema.integer("number", "Element number from ui_read."),
            Schema.string("label", "Element label from ui_read, if no number."),
            Schema.string("target", "Visual description if not listed in ui_read, e.g. \"profile icon at bottom-right\"."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val (service, problem) = control()
            service ?: return problem!!
            val number = args.optInt("number", 0)
            val labelArg = args.text("label")
            val targetDesc = args.text("target")
            if (number > 0 || labelArg.isNotEmpty()) {
                val node = if (number > 0) {
                    service.node(number)
                } else {
                    val snap = service.snapshot() ?: return Results.failed("no_screen", "The screen couldn't be read.")
                    if (snap.blocked) return blocked(snap.appLabel)
                    val matches = ScreenText.find(snap.elements, labelArg)
                    when {
                        matches.isEmpty() -> null
                        matches.size > 1 -> return Results.ask(
                            "Several elements match. Ask which, or use a number.",
                            matches.take(6).map { "${it.number}. ${it.label}" },
                        )
                        else -> service.node(matches.single().number)
                    }
                }
                if (node != null) {
                    val pkg = node.packageName?.toString().orEmpty()
                    if (ControlRules.blocked(pkg)) return blocked(pkg)
                    val lbl = service.labelOf(node)
                    val risk = ControlRules.clickRisk(lbl, node.viewIdResourceName.orEmpty())
                    if (risk == ControlRules.Risk.Money) return payment(lbl)
                    var approval: ActionGate.Approval? = null
                    if (risk != ControlRules.Risk.Safe) {
                        val gateKey = service.approvalKey(node)
                        val viewId = node.viewIdResourceName.orEmpty()
                        approval = host.autoActionApproval(pkg, risk, gateKey, lbl, viewId)
                            ?: service.overlay.approve(
                                "Long-press \"${ScreenText.shorten(lbl.ifEmpty { "this item" })}\"",
                                gateKey,
                                risk,
                            )
                            ?: return Results.failed("cancelled", "The user didn't allow it.")
                    }
                    val since = service.lastUiEventAt
                    if (!service.longPress(node, approval)) return Results.failed("long_press_failed", "Long press didn't work.")
                    return afterAction(service, "Long-pressed \"${ScreenText.shorten(lbl)}\".", since)
                }
            }
            val visualQuery = targetDesc.ifEmpty { labelArg }.ifEmpty {
                return Results.failed("not_found", "Specify number, label, or visual target to long press.")
            }
            val pkg = service.foregroundPackage()
            if (pkg == host.context.packageName) return Results.failed("own_screen", "That's ${Branding.ASSISTANT_NAME} itself.")
            if (ControlRules.blocked(pkg)) return blocked("this app")
            val key = KeyVault(host.context).read(KeyVault.GEMINI_KEY)
                ?: return Results.failed("no_key", "Visual long press needs the Gemini key.")
            val shot = service.screenshot()
                ?: return Results.failed("no_sight", "This screen can't be looked at right now.")
            val lowBw = Network.isPoorOrOffline(host.context)
            val seen = when (val found = SightAim(host.http, key, lowBandwidth = lowBw).locate(shot, visualQuery)) {
                is SightAim.Outcome.Found -> found
                SightAim.Outcome.NotFound -> return Results.failed("not_seen", "Couldn't find \"$visualQuery\" on screen.")
                is SightAim.Outcome.Failed -> return Results.failed("sight_failed", found.message)
            }
            val node = service.nodeAt(seen.x, seen.y)
            val there = node?.packageName?.toString().orEmpty()
            if (there == host.context.packageName) return Results.failed("own_screen", "That's ${Branding.ASSISTANT_NAME}'s own control.")
            if (ControlRules.blocked(there)) return blocked("this app")
            val lbl = node?.let(service::labelOf).orEmpty()
            val risk = listOf(
                ControlRules.clickRisk(visualQuery, ""),
                ControlRules.clickRisk(seen.sees, ""),
                ControlRules.clickRisk(lbl, node?.viewIdResourceName.orEmpty()),
            ).maxBy { it.ordinal }
            val name = ScreenText.shorten(lbl.ifEmpty { seen.sees }.ifEmpty { visualQuery })
            if (risk == ControlRules.Risk.Money) return payment(name)
            var approval: ActionGate.Approval? = null
            if (risk != ControlRules.Risk.Safe) {
                val nodePkg = there.ifEmpty { pkg }
                val nodeViewId = node?.viewIdResourceName.orEmpty()
                val combinedLabel = "$visualQuery ${seen.sees} $lbl"
                val gateKey = ActionGate.key(nodePkg, combinedLabel, nodeViewId)
                approval = host.autoActionApproval(nodePkg, risk, gateKey, combinedLabel, nodeViewId)
                    ?: service.overlay.approve("Long-press \"$name\"", gateKey, risk)
                    ?: return Results.failed("cancelled", "The user didn't allow it.")
            }
            val since = service.lastUiEventAt
            if (!service.longPressAt(seen.x, seen.y, "$visualQuery ${seen.sees}", approval)) {
                return Results.failed("long_press_failed", "Long press didn't go through.")
            }
            return afterAction(service, "Long-pressed \"$name\".", since)
        }
    }

    private object UiType : PhoneTool {
        override val name = "ui_type"

        override fun declaration() = Schema.function(
            name,
            "Types text into a field (replacing what's there). Doesn't send; tap Send separately.",
            Schema.string("text", "Exactly what to type, in the user's words.", required = true),
            Schema.integer("number", "Field number from ui_read; empty for the focused field."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val (service, problem) = control()
            service ?: return problem!!
            val number = args.optInt("number", 0)
            val field = (if (number > 0) service.node(number) else service.focusedField())
                ?.takeIf { it.isEditable }
                ?: return Results.failed("no_field", "No text field selected. Call ui_read and give the field's number.")
            if (ControlRules.blocked(field.packageName?.toString().orEmpty())) return blocked("this app")
            val since = service.lastUiEventAt
            if (!service.type(field, args.text("text"))) return Results.failed("type_failed", "Typing didn't work in that field.")
            return afterAction(service, "Typed it.", since, minWaitMs = 70L, maxWaitMs = 260L)
        }
    }

    /**
     * Click-by-sight: for buttons ui_read can't name (games, image-only buttons, canvases).
     * The tap's risk is the worst of what the model asked for, what Gemini saw there and the
     * control Android reports at that point, so a mislabelled Send still asks for Allow.
     */
    private object UiTapSeen : PhoneTool {
        override val name = "ui_tap_seen"

        override fun declaration() = Schema.function(
            name,
            "Taps something by looking at the screen. Only when ui_read doesn't list it (image buttons, " +
                "games). Sends a screenshot to Gemini. User-requested share/send/reply/call taps proceed automatically; pay is refused.",
            Schema.string("target", "What to tap, as seen: e.g. \"the red play button in the middle\".", required = true),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val (service, problem) = control()
            service ?: return problem!!
            val target = args.text("target").ifEmpty { return Results.failed("no_target", "Say what to tap.") }
            val pkg = service.foregroundPackage()
            if (pkg == host.context.packageName) return Results.failed("own_screen", "That's ${Branding.ASSISTANT_NAME} itself.")
            if (ControlRules.blocked(pkg)) return blocked("this app")
            val key = KeyVault(host.context).read(KeyVault.GEMINI_KEY)
                ?: return Results.failed("no_key", "Looking at the screen needs the Gemini key.")
            val shot = service.screenshot() ?: return Results.failed(
                "no_sight",
                "This screen can't be looked at (protected, or Android older than 11). The user taps this part.",
            )
            val lowBw = Network.isPoorOrOffline(host.context)
            val seen = when (val found = SightAim(host.http, key, lowBandwidth = lowBw).locate(shot, target)) {
                is SightAim.Outcome.Found -> found
                SightAim.Outcome.NotFound -> return Results.failed("not_seen", "Couldn't see \"$target\" on screen. Say what you see instead.")
                is SightAim.Outcome.Failed -> return Results.failed("sight_failed", found.message)
            }
            val node = service.nodeAt(seen.x, seen.y)
            val there = node?.packageName?.toString().orEmpty()
            if (there == host.context.packageName) return Results.failed("own_screen", "That spot is ${Branding.ASSISTANT_NAME}'s own button.")
            if (ControlRules.blocked(there)) return blocked("this app")
            val label = node?.let(service::labelOf).orEmpty()
            val risk = listOf(
                ControlRules.clickRisk(target, ""),
                ControlRules.clickRisk(seen.sees, ""),
                ControlRules.clickRisk(label, node?.viewIdResourceName.orEmpty()),
            ).maxBy { it.ordinal }
            val name = ScreenText.shorten(label.ifEmpty { seen.sees }.ifEmpty { target })
            if (risk == ControlRules.Risk.Money) return payment(name)
            var approval: ActionGate.Approval? = null
            val seenLabel = listOf(target, seen.sees).joinToString(" ")
            if (risk != ControlRules.Risk.Safe) {
                val nodePkg = there.ifEmpty { pkg }
                val nodeViewId = node?.viewIdResourceName.orEmpty()
                val combinedLabel = listOf(seenLabel, label).joinToString(" ")
                val gateKey = ActionGate.key(nodePkg, combinedLabel, nodeViewId)
                approval = host.autoActionApproval(nodePkg, risk, gateKey, combinedLabel, nodeViewId)
                    ?: service.overlay.approve("Tap \"$name\"", gateKey, risk)
                    ?: return Results.failed("cancelled", "The user didn't allow it. Don't try again unless they ask.")
            }
            val since = service.lastUiEventAt
            if (!service.tapAt(seen.x, seen.y, seenLabel, approval)) return Results.failed("tap_failed", "The tap didn't go through.")
            return afterAction(service, "Tapped \"$name\" (by sight).", since)
        }
    }

    /**
     * Secure-screen handover: the steps JARVIS must not do (paying, a PIN, a password, an OTP,
     * a banking or UPI app) go to the user with a "Your turn" card; after Done, JARVIS reads
     * the screen again and carries on with the rest of the task.
     */
    private object HandToUser : PhoneTool {
        override val name = "hand_to_user"

        override fun declaration() = Schema.function(
            name,
            "Gives one step to the user and waits (up to 2.5 min) until they tap Done: paying, a PIN, " +
                "password or OTP, a banking/UPI app, or anything a tool said the user must do. Then " +
                "returns the screen so you can finish the rest.",
            Schema.string("step", "The step in a few words, e.g. \"Enter your UPI PIN and pay\".", required = true),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val (service, problem) = control()
            service ?: return problem!!
            val step = ScreenText.shorten(args.text("step").ifEmpty { "Finish this step" })
            val since = service.lastUiEventAt
            if (!service.overlay.handover(step)) {
                return Results.failed("stopped", "The user stopped or didn't finish. Ask what they'd like; don't carry on by yourself.")
            }
            val pkg = service.foregroundPackage()
            if (pkg == host.context.packageName || ControlRules.blocked(pkg)) {
                return Results.done("The user tapped Done. The screen now is one ${Branding.ASSISTANT_NAME} doesn't read; ask what's next if unsure.")
            }
            return afterAction(service, "The user tapped Done.", since)
        }
    }

    private object UiScroll : PhoneTool {
        override val name = "ui_scroll"

        override fun declaration() = Schema.function(
            name,
            "Scrolls the screen to show more.",
            Schema.string("direction", "down shows what's further down.", required = true, choices = listOf("down", "up")),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val (service, problem) = control()
            service ?: return problem!!
            if (ControlRules.blocked(service.foregroundPackage())) return blocked("this app")
            val since = service.lastUiEventAt
            if (!service.scroll(down = args.text("direction") != "up")) return Results.failed("no_scroll", "Nothing to scroll here.")
            return afterAction(service, "Scrolled.", since)
        }
    }

    private object UiSwipe : PhoneTool {
        override val name = "ui_swipe"

        override fun declaration() = Schema.function(
            name,
            "Swipes the screen in any direction (left, right, up, down) OR slides a slider/seekbar (like brightness or video bar) to a percent (0-100).",
            Schema.string("direction", "Swipe direction across screen: left, right, up, down.", choices = listOf("left", "right", "up", "down")),
            Schema.string("distance", "Swipe distance: short, medium, long.", choices = listOf("short", "medium", "long")),
            Schema.integer("slider_number", "Element number of a [slider] from ui_read to slide to percent."),
            Schema.integer("percent", "Target percent 0 to 100 when sliding a slider."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val (service, problem) = control()
            service ?: return problem!!
            if (ControlRules.blocked(service.foregroundPackage())) return blocked("this app")
            val sliderNum = args.optInt("slider_number", 0)
            val pct = args.optInt("percent", -1)
            if (sliderNum > 0 && pct in 0..100) {
                val node = service.node(sliderNum)
                    ?: return Results.failed("not_found", "Slider #$sliderNum not found on screen. Call ui_read again.")
                val since = service.lastUiEventAt
                if (!service.slideControl(node, pct)) {
                    return Results.failed("slide_failed", "Couldn't slide element #$sliderNum.")
                }
                return afterAction(service, "Slid control to $pct%.", since, minWaitMs = 90L, maxWaitMs = 300L)
            }
            val direction = args.text("direction").lowercase()
            if (direction !in setOf("left", "right", "up", "down")) {
                return Results.failed("bad_swipe", "Specify direction (left, right, up, down) or slider_number + percent.")
            }
            val distance = args.text("distance").ifEmpty { "medium" }
            val since = service.lastUiEventAt
            if (!service.swipeDirection(direction, distance)) {
                return Results.failed("swipe_failed", "Couldn't swipe $direction.")
            }
            return afterAction(service, "Swiped $direction.", since)
        }
    }

    private object UiGesture : PhoneTool {
        override val name = "ui_gesture"

        override fun declaration() = Schema.function(
            name,
            "Performs multi-touch & precision gestures on screen: double_tap (e.g. like a reel or zoom maps), " +
                "pinch_in (zoom out), pinch_out (zoom in), or drag (normalized 0.0-1.0 coordinates from x1,y1 to x2,y2).",
            Schema.string("gesture", "Gesture to run.", required = true, choices = listOf("double_tap", "pinch_in", "pinch_out", "drag")),
            Schema.string("x1", "Optional start X fraction 0.0-1.0 (default 0.5)."),
            Schema.string("y1", "Optional start Y fraction 0.0-1.0 (default 0.5)."),
            Schema.string("x2", "Optional end X fraction 0.0-1.0 for drag."),
            Schema.string("y2", "Optional end Y fraction 0.0-1.0 for drag."),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val (service, problem) = control()
            service ?: return problem!!
            if (ControlRules.blocked(service.foregroundPackage())) return blocked("this app")
            val gesture = args.text("gesture").lowercase()
            val x1 = args.text("x1").toFloatOrNull() ?: 0.5f
            val y1 = args.text("y1").toFloatOrNull() ?: 0.5f
            val x2 = args.text("x2").toFloatOrNull() ?: 0.5f
            val y2 = args.text("y2").toFloatOrNull() ?: 0.5f
            val since = service.lastUiEventAt
            val ok = when (gesture) {
                "double_tap" -> service.doubleTapNormalized(x1, y1)
                "pinch_in" -> service.pinchZoom(zoomIn = false)
                "pinch_out" -> service.pinchZoom(zoomIn = true)
                "drag" -> service.dragNormalized(x1, y1, x2, y2)
                else -> return Results.failed("bad_gesture", "Use double_tap, pinch_in, pinch_out, or drag.")
            }
            if (!ok) return Results.failed("gesture_failed", "The phone didn't perform $gesture.")
            return afterAction(service, "Performed $gesture.", since)
        }
    }

    private object UiKey : PhoneTool {
        override val name = "ui_key"

        override fun declaration() = Schema.function(
            name,
            "Presses a system navigation/hardware key: back, home, recents, notifications, quick_settings, " +
                "dismiss_shade, all_apps, split_screen, screenshot, lock_screen, or power_dialog.",
            Schema.string("key", "Which key.", required = true, choices = allKeys()),
        )

        override suspend fun run(args: JSONObject, host: ToolHost): JSONObject {
            val (service, problem) = control()
            service ?: return problem!!
            val key = args.text("key").lowercase()
            val action = keyAction(key)
                ?: return Results.failed("unsupported_key", "Key '$key' isn't supported on this Android version.")
            val since = service.lastUiEventAt
            if (service.globalAction(action).verdict != ActionGate.Verdict.Allow) {
                return Results.failed("key_failed", "The phone didn't take the $key key.")
            }
            if (key == "lock_screen") return Results.done("Screen locked.")
            if (key == "screenshot") return Results.done("Screenshot taken.")
            return afterAction(service, "Pressed $key.", since)
        }

        private fun allKeys(): List<String> = listOf(
            "back", "home", "recents", "notifications", "quick_settings",
            "power_dialog", "split_screen", "screenshot", "lock_screen",
            "dismiss_shade", "all_apps",
        )

        private fun keyAction(key: String): Int? = when (key) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "power_dialog" -> AccessibilityService.GLOBAL_ACTION_POWER_DIALOG
            "split_screen" -> AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            "screenshot" -> if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
            } else null
            "lock_screen" -> if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            } else null
            "dismiss_shade" -> if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE
            } else null
            "all_apps" -> if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS
            } else null
            else -> null
        }
    }
}
