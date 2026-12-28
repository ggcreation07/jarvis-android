package app.shilex.android.notify

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import app.shilex.android.Diag
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.control.ControlService
import app.shilex.android.control.ControlSession
import app.shilex.android.data.Settings
import app.shilex.android.local.LocalTurn
import app.shilex.android.tools.ContactMatch
import app.shilex.android.tools.ContactsReader
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure formatting and filtering helpers for proactive incoming call/message alerts.
 * Unit-tested without Android framework dependencies.
 */
object IncomingFormatter {
    fun callerLabel(name: String, number: String): String {
        val cleanName = name.trim()
        if (cleanName.isNotEmpty()) return cleanName
        val cleanNum = number.trim()
        if (cleanNum.isNotEmpty()) return cleanNum
        return "Unknown caller"
    }

    /**
     * Auto-answer gate: when a phone number is available, require a Contacts lookup hit for that
     * number (so carrier/caller-ID names for unsaved numbers don't bypass the check). Otherwise
     * require an exact saved contact name match.
     */
    fun isSavedContactCall(
        number: String,
        lookupNameFromNumber: String?,
        savedContactByName: Boolean,
    ): Boolean {
        val cleanNum = number.trim()
        if (cleanNum.isNotEmpty()) return !lookupNameFromNumber.isNullOrBlank()
        return savedContactByName
    }

    fun callAnnouncement(caller: String, isVoip: Boolean = false, app: String = ""): String {
        val who = caller.trim().ifEmpty { "Unknown caller" }
        return if (isVoip && app.isNotBlank()) {
            "$app par $who ka call aa raha hai."
        } else {
            "$who ka call aa raha hai."
        }
    }

    fun messageAnnouncement(
        sender: String,
        app: String,
        isCode: Boolean = false,
        isSuspicious: Boolean = false,
        eventType: NotificationEventType = NotificationEventType.MESSAGE,
    ): String {
        val who = NotificationClassifier.cleanDisplayName(sender, fallback = app)
        return when {
            isSuspicious -> "$app par $who se ek link wala message aaya hai, dhyan rakhein."
            isCode -> "$app par $who se verification code aaya hai."
            eventType != NotificationEventType.MESSAGE -> NotificationClassifier.announcement(eventType, who, app)
            else -> "$app par $who ka message aaya hai."
        }
    }

    fun isSensitiveOtpOrBank(vararg parts: String): Boolean {
        val combined = parts.joinToString(" ")
        return SENSITIVE_BANK_OR_OTP.containsMatchIn(combined)
    }

    private val SENSITIVE_BANK_OR_OTP = Regex(
        """\b(otp|one[- ]time|passcode|mpin|tpin|cvv|atm\s*pin|upi\s*pin|debited|credited|a/c|acct|ifsc|avl\.?\s*bal|available\s*balance|verification\s*code|security\s*code|login\s*code)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun readMessageText(
        sender: String,
        app: String,
        text: String,
        isCode: Boolean = false,
        eventType: NotificationEventType = NotificationEventType.MESSAGE,
    ): String {
        val who = NotificationClassifier.cleanDisplayName(sender, fallback = app)
        val mask = isCode || isSensitiveOtpOrBank(sender, text)
        return when {
            mask -> "$app par $who se ek security code ya banking alert aaya hai, safety ke liye digits nahi padh raha hoon."
            eventType != NotificationEventType.MESSAGE -> NotificationClassifier.readAloud(eventType, who, app, text, isCode = false)
            else -> "$who ne $app par likha hai: $text"
        }
    }

    /** Formats a human-readable notification announcement line without attributing it to Jarvis. */
    fun readNotificationText(app: String, title: String, text: String, isCode: Boolean = false): String {
        val cleanApp = resolveAppName("", app)
        val cleanTitle = NotificationClassifier.cleanDisplayName(title, fallback = "")
        val cleanText = text.trim()
        val mask = isCode || isSensitiveOtpOrBank(title, cleanText)
        return when {
            mask -> "$cleanApp se ek security code ya banking alert aaya hai, safety ke liye digits nahi padh raha hoon."
            cleanTitle.isNotEmpty() && cleanText.isNotEmpty() && !cleanTitle.equals(cleanApp, ignoreCase = true) ->
                "$cleanApp par $cleanTitle: $cleanText"
            cleanText.isNotEmpty() -> "$cleanApp notification: $cleanText"
            cleanTitle.isNotEmpty() -> "$cleanApp notification: $cleanTitle"
            else -> "$cleanApp se ek naya notification aaya hai."
        }
    }

    /**
     * Resolves a human-friendly Android app name even when Android 11+ package visibility blocks
     * getApplicationInfo() and returns a raw package name like "com.snapchat.android".
     */
    fun resolveAppName(packageName: String, resolvedLabel: String): String {
        val label = resolvedLabel.trim()
        if (label.isNotEmpty() && !looksLikePackageName(label)) return label
        val pkg = packageName.trim().lowercase().ifEmpty { label.lowercase() }
        KNOWN_APPS[pkg]?.let { return it }
        val parts = pkg.split('.').filter { it.isNotBlank() && it !in PACKAGE_NOISE }
        val best = parts.lastOrNull() ?: pkg.substringAfterLast('.')
        return best.replace('_', ' ')
            .replace('-', ' ')
            .split(' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            .ifEmpty { "Unknown app" }
    }

    private fun looksLikePackageName(value: String): Boolean =
        '.' in value && ' ' !in value && value == value.lowercase()

    private val PACKAGE_NOISE = setOf(
        "com", "org", "net", "in", "io", "app", "apps", "android", "google", "mobile",
        "client", "lite", "prod", "global", "release", "official", "free", "hd",
    )

    private val KNOWN_APPS = mapOf(
        "com.instagram.android" to "Instagram",
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "org.telegram.messenger" to "Telegram",
        "com.facebook.katana" to "Facebook",
        "com.facebook.orca" to "Messenger",
        "com.facebook.lite" to "Facebook Lite",
        "com.snapchat.android" to "Snapchat",
        "com.google.android.youtube" to "YouTube",
        "com.google.android.apps.youtube.music" to "YouTube Music",
        "com.google.android.gm" to "Gmail",
        "com.google.android.apps.messaging" to "Messages",
        "com.samsung.android.messaging" to "Messages",
        "com.microsoft.office.outlook" to "Outlook",
        "com.twitter.android" to "X",
        "com.reddit.frontpage" to "Reddit",
        "com.discord" to "Discord",
        "com.linkedin.android" to "LinkedIn",
        "com.spotify.music" to "Spotify",
        "in.swiggy.android" to "Swiggy",
        "com.application.zomato" to "Zomato",
        "in.amazon.mShop.android.shopping" to "Amazon",
        "com.amazon.mShop.android.shopping" to "Amazon",
        "com.flipkart.android" to "Flipkart",
        "com.google.android.apps.maps" to "Google Maps",
        "com.android.chrome" to "Chrome",
    )

    fun isBoilerplateText(text: String): Boolean {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return true
        return t == "checking for new messages" ||
            t == "checking for messages" ||
            t == "syncing messages" ||
            t == "whatsapp web is currently active" ||
            t == "new messages" ||
            Regex("^\\d+ new messages?$").matches(t) ||
            Regex("^new message$").matches(t)
    }

    fun isActiveCallStatusText(title: String, text: String): Boolean {
        val combined = "$title $text".lowercase()
        return "ongoing call" in combined ||
            "ongoing voice call" in combined ||
            "ongoing video call" in combined ||
            "ongoing audio call" in combined ||
            "call in progress" in combined ||
            "call connected" in combined ||
            "dialing" in combined ||
            "calling..." in combined ||
            "call ended" in combined ||
            "missed call" in combined ||
            "returning to call" in combined ||
            "tap to return to call" in combined ||
            ACTIVE_TIMER_TEXT.containsMatchIn(text.trim())
    }

    fun isEndedCallStatusText(title: String, text: String): Boolean {
        val combined = "$title $text".lowercase()
        return "call ended" in combined || "missed call" in combined || "missed voice call" in combined || "missed video call" in combined
    }

    private val ACTIVE_TIMER_TEXT = Regex("(^|\\s)\\d{1,2}:\\d{2}(:\\d{2})?(\\s|$)")

    fun matchesAnswerAction(label: String): Boolean {
        val l = label.trim().lowercase()
        if (l.isEmpty()) return false
        if ("decline" in l || "reject" in l || "end" in l || "hang" in l ||
            "sms" in l || "message" in l || "reply" in l || "callback" in l || "call back" in l || "missed" in l
        ) return false
        return l == "answer" || l == "accept" || l == "pick up" || l == "receive" || l == "join" ||
            "answer" in l || "accept" in l || "pick up" in l ||
            "उत्तर" in l || "स्वीकार" in l || "उठाओ" in l || "जवाब" in l || "कॉल उठा" in l
    }

    fun matchesRejectAction(label: String): Boolean {
        val l = label.trim().lowercase()
        if (l.isEmpty()) return false
        return l == "decline" || l == "reject" || l == "dismiss" || l == "end" ||
            "decline" in l || "reject" in l || "hang up" in l || "end call" in l || "leave call" in l ||
            "काट" in l || "अस्वीकार" in l
    }

    /**
     * Pure honesty check for VoIP (WhatsApp/Telegram) answer verification.
     * Never reports a call as answered unless the OS/UI/notification actually confirmed it.
     */
    fun isVoipAnswerConfirmed(
        phaseIsActive: Boolean,
        audioModeInCallOrComm: Boolean,
        incomingAnswerUiStillVisible: Boolean,
        activeCallUiVisible: Boolean,
        ringingNotificationStillPresent: Boolean,
    ): Boolean {
        if (incomingAnswerUiStillVisible) return false
        if (phaseIsActive) return true
        if (activeCallUiVisible) return true
        if (audioModeInCallOrComm && !ringingNotificationStillPresent) return true
        return false
    }
}

/** In-memory deduplicator so reposted notifications don't speak twice. */
class IncomingDeduper(private val windowMs: Long = DEFAULT_WINDOW_MS) {
    private val seen = linkedMapOf<String, Long>()

    @Synchronized
    fun shouldAnnounce(key: String, now: Long): Boolean {
        val prev = seen[key]
        if (prev != null && now - prev < windowMs) return false
        seen[key] = now
        val iter = seen.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (now - entry.value >= windowMs || seen.size > MAX_ENTRIES) iter.remove() else break
        }
        return true
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 60_000L
        private const val MAX_ENTRIES = 60
    }
}

/**
 * Proactive incoming call & message monitor when JARVIS is active.
 * Keeps everything strictly in memory only; nothing is logged with PII or written to disk.
 */
object IncomingMonitor {
    enum class CallPhase { IDLE, RINGING, ACTIVE }

    data class IncomingCall(
        val number: String,
        val name: String,
        val app: String,
        val packageName: String,
        val isVoip: Boolean,
        val savedContact: Boolean = false,
        val answerAction: Notification.Action? = null,
        val rejectAction: Notification.Action? = null,
        val answerPendingIntent: PendingIntent? = null,
        val rejectPendingIntent: PendingIntent? = null,
        val fullScreenIntent: PendingIntent? = null,
        val notificationKey: String? = null,
        val atMillis: Long = System.currentTimeMillis(),
    ) {
        val displayCaller: String get() = IncomingFormatter.callerLabel(name, number)
        val effectiveAnswerIntent: PendingIntent? get() = answerPendingIntent ?: answerAction?.actionIntent
        val effectiveRejectIntent: PendingIntent? get() = rejectPendingIntent ?: rejectAction?.actionIntent
    }

    data class MessageEntry(
        val id: Long,
        val packageName: String,
        val app: String,
        val sender: String,
        val rawSender: String,
        val text: String,
        val replyId: Int?,
        val phoneNumber: String?,
        val isGroup: Boolean,
        val isCode: Boolean,
        val isSuspicious: Boolean,
        val atMillis: Long,
        val readAloud: Boolean = false,
        val eventType: NotificationEventType = NotificationEventType.MESSAGE,
    )

    sealed interface CallOutcome {
        data class Done(val message: String) : CallOutcome
        data class NeedsPermission(val permission: String) : CallOutcome
        data class Failed(val message: String) : CallOutcome
    }

    private val main = Handler(Looper.getMainLooper())
    private val deduper = IncomingDeduper()
    private val nextMsgId = AtomicLong(1L)
    private val lock = Any()

    @Volatile var callPhase: CallPhase = CallPhase.IDLE
        private set
    @Volatile var currentCall: IncomingCall? = null
        private set
    @Volatile private var announcedCallCycle = false
    @Volatile private var pendingCallAnnounce: Runnable? = null
    @Volatile private var answeringVoipInProgress = false
    @Volatile private var lastVoipNotificationRemovedAt = 0L

    private val messages = mutableListOf<MessageEntry>()

    private val DIALER_PACKAGES = setOf(
        "com.android.phone",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.samsung.android.dialer",
        "com.android.incallui",
        "com.samsung.android.incallui",
        "com.vivo.dialer",
        "com.android.contacts",
        "com.android.server.telecom",
    )

    /** True whenever JARVIS's voice/control session is currently active. */
    fun isJarvisActive(context: Context): Boolean =
        VoiceSession.get(context).active || LocalTurn.get(context).active || ControlSession.active.value

    /** Called by [PhoneStateReceiver] on TelephonyManager state changes. */
    fun onPhoneStateChanged(context: Context, state: String?, rawNumber: String?) {
        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                val number = rawNumber?.trim().orEmpty()
                val contacts = ContactsReader(context)
                val resolvedName = if (number.isNotEmpty()) contacts.lookupName(number).orEmpty() else ""
                synchronized(lock) {
                    callPhase = CallPhase.RINGING
                    val existing = currentCall
                    val mergedNumber = number.ifEmpty { existing?.number.orEmpty() }
                    val mergedLookup = if (number.isNotEmpty()) {
                        resolvedName
                    } else if (mergedNumber.isNotEmpty()) {
                        contacts.lookupName(mergedNumber).orEmpty()
                    } else {
                        ""
                    }
                    val isSaved = IncomingFormatter.isSavedContactCall(
                        number = mergedNumber,
                        lookupNameFromNumber = mergedLookup.ifEmpty { null },
                        savedContactByName = existing?.savedContact == true,
                    )
                    // Preserve any already-captured notification actions or resolved name for this ring cycle.
                    currentCall = IncomingCall(
                        number = mergedNumber,
                        name = resolvedName.ifEmpty { existing?.name.orEmpty() },
                        app = existing?.app?.ifEmpty { "Phone" } ?: "Phone",
                        packageName = existing?.packageName.orEmpty(),
                        isVoip = false,
                        savedContact = isSaved,
                        answerAction = existing?.answerAction,
                        rejectAction = existing?.rejectAction,
                        atMillis = System.currentTimeMillis(),
                    )
                }
                VoiceSession.get(context).setInActiveCall(false)
                val callSnapshot = currentCall ?: return
                val busySettings = Settings(context)
                val autoBusy = busySettings.busyAutoAnswer
                if (autoBusy) {
                    if (callSnapshot.savedContact) {
                        BusyCallManager.scheduleAutoHandle(context, callSnapshot.displayCaller)
                        return
                    }
                    Diag.i("busy-call: skipping auto-answer for unsaved caller (${callSnapshot.displayCaller})")
                }
                if (!isJarvisActive(context)) return
                if (callSnapshot.name.isNotEmpty() || callSnapshot.number.isNotEmpty()) {
                    cancelPendingCallAnnounce()
                    announceIncomingCallIfNeeded(context, callSnapshot)
                } else if (!announcedCallCycle) {
                    // Wait briefly: a second broadcast with EXTRA_INCOMING_NUMBER or Dialer notification often arrives right after.
                    scheduleFallbackCallAnnounce(context)
                }
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                cancelPendingCallAnnounce()
                synchronized(lock) {
                    callPhase = CallPhase.ACTIVE
                }
                BusyCallManager.onCallOffhook(context)
                VoiceSession.get(context).setInActiveCall(!BusyCallManager.isHandlingCall)
            }
            TelephonyManager.EXTRA_STATE_IDLE -> {
                cancelPendingCallAnnounce()
                synchronized(lock) {
                    callPhase = CallPhase.IDLE
                    announcedCallCycle = false
                    if (currentCall?.isVoip != true) currentCall = null
                }
                BusyCallManager.onCallEnded(context)
                VoiceSession.get(context).setInActiveCall(false)
            }
        }
    }

    /** Called by [NotificationWatch] if a posted notification looks like an incoming or ongoing call (Dialer or VoIP like WhatsApp). */
    fun onCallNotification(context: Context, sbn: StatusBarNotification): Boolean {
        val n = sbn.notification ?: return false
        val pkg = sbn.packageName
        if (pkg == context.packageName) return false

        val actions = n.actions.orEmpty()
        val extras = n.extras
        val answerAction = actions.firstOrNull { IncomingFormatter.matchesAnswerAction(it.title?.toString().orEmpty()) }
        val rejectAction = actions.firstOrNull { IncomingFormatter.matchesRejectAction(it.title?.toString().orEmpty()) }
        val styleAnswerIntent = extractPendingIntentExtra(extras, "android.answerIntent")
        val styleDeclineIntent = extractPendingIntentExtra(extras, "android.declineIntent")
            ?: extractPendingIntentExtra(extras, "android.hangUpIntent")
        val resolvedAnswerIntent = styleAnswerIntent ?: answerAction?.actionIntent
        val resolvedRejectIntent = styleDeclineIntent ?: rejectAction?.actionIntent
        val fullScreenIntent = n.fullScreenIntent
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString()?.trim().orEmpty()

        val isDialer = pkg in DIALER_PACKAGES
        val hasIncomingText = "incoming" in "$title $text".lowercase() || "calling" in "$title $text".lowercase()
        val isCall = n.category == Notification.CATEGORY_CALL ||
            resolvedAnswerIntent != null ||
            (isDialer && hasIncomingText)
        if (!isCall) return false

        val hasAnswer = resolvedAnswerIntent != null
        val isVoip = !isDialer

        // Ended / missed call notifications clear any stale ringing state for this package.
        if (IncomingFormatter.isEndedCallStatusText(title, text) && !hasAnswer) {
            val shouldEnd = synchronized(lock) {
                val cur = currentCall
                if (cur != null && cur.packageName == pkg) {
                    callPhase = CallPhase.IDLE
                    currentCall = null
                    announcedCallCycle = false
                    true
                } else {
                    false
                }
            }
            if (shouldEnd) {
                BusyCallManager.onCallEnded(context)
                VoiceSession.get(context).setInActiveCall(false)
            }
            return true
        }

        // Ongoing/connected call notification (e.g., WhatsApp "Ongoing voice call"): promote VoIP phase to ACTIVE!
        if (IncomingFormatter.isActiveCallStatusText(title, text) && !hasAnswer) {
            if (isVoip) {
                var promoted = false
                synchronized(lock) {
                    val prev = currentCall
                    if (prev == null || prev.packageName == pkg) {
                        currentCall = (prev ?: IncomingCall(
                            number = "",
                            name = title,
                            app = resolveAppLabel(context, pkg),
                            packageName = pkg,
                            isVoip = true,
                        )).copy(
                            answerAction = null,
                            answerPendingIntent = null,
                            rejectAction = rejectAction ?: prev?.rejectAction,
                            rejectPendingIntent = resolvedRejectIntent ?: prev?.rejectPendingIntent,
                            fullScreenIntent = fullScreenIntent ?: prev?.fullScreenIntent,
                            notificationKey = sbn.key,
                            atMillis = System.currentTimeMillis(),
                        )
                        callPhase = CallPhase.ACTIVE
                        promoted = true
                    }
                }
                if (promoted) {
                    Diag.i("incoming: VoIP call transitioned to ACTIVE ($pkg)")
                    BusyCallManager.onCallOffhook(context)
                }
            }
            return true
        }
        // Cellular call already OFFHOOK (dialing out or already talking): ignore dialer active-call banner.
        if (isDialer && callPhase == CallPhase.ACTIVE && !hasAnswer) return true

        val appLabel = resolveAppLabel(context, pkg)

        val contacts = ContactsReader(context)
        val numberCandidate = if (ContactMatch.looksLikePhoneNumber(title)) title else ""
        val lookedUp = if (numberCandidate.isNotEmpty()) contacts.lookupName(numberCandidate).orEmpty() else ""
        val cleanTitle = if (lookedUp.isNotEmpty()) lookedUp else title
        val nameMatchedSaved = if (numberCandidate.isEmpty() && cleanTitle.isNotEmpty() && !ContactMatch.looksLikePhoneNumber(cleanTitle)) {
            contacts.hasSavedContactName(cleanTitle)
        } else {
            false
        }

        var updated: IncomingCall
        synchronized(lock) {
            val prev = currentCall
            // Never carry stale PendingIntents across different calls, packages, or notification keys.
            val sameActiveCall = prev != null &&
                prev.packageName == pkg &&
                (prev.notificationKey == null || prev.notificationKey == sbn.key) &&
                (cleanTitle.isEmpty() || prev.name.isEmpty() || prev.name.equals(cleanTitle, ignoreCase = true)) &&
                (System.currentTimeMillis() - prev.atMillis < 90_000L)
            val basePrev = if (sameActiveCall) prev else null
            val mergedName = cleanTitle.takeUnless { ContactMatch.looksLikePhoneNumber(it) }
                ?: lookedUp.ifEmpty { basePrev?.name.orEmpty() }
            val mergedNumber = numberCandidate.ifEmpty { basePrev?.number.orEmpty() }
            val mergedLookup = lookedUp.ifEmpty {
                if (mergedNumber.isNotEmpty()) contacts.lookupName(mergedNumber).orEmpty() else ""
            }
            val isSaved = IncomingFormatter.isSavedContactCall(
                number = mergedNumber,
                lookupNameFromNumber = mergedLookup.ifEmpty { null },
                savedContactByName = nameMatchedSaved || (basePrev?.savedContact == true),
            )
            updated = IncomingCall(
                number = mergedNumber,
                name = mergedName,
                app = if (isVoip) appLabel else "Phone",
                packageName = pkg,
                isVoip = isVoip,
                savedContact = isSaved,
                answerAction = answerAction ?: basePrev?.answerAction,
                rejectAction = rejectAction ?: basePrev?.rejectAction,
                answerPendingIntent = resolvedAnswerIntent ?: basePrev?.effectiveAnswerIntent,
                rejectPendingIntent = resolvedRejectIntent ?: basePrev?.effectiveRejectIntent,
                fullScreenIntent = fullScreenIntent ?: basePrev?.fullScreenIntent,
                notificationKey = sbn.key,
                atMillis = System.currentTimeMillis(),
            )
            currentCall = updated
            if (isVoip && (hasAnswer || updated.effectiveAnswerIntent != null || hasIncomingText)) {
                callPhase = CallPhase.RINGING
            }
        }

        val busySettings = Settings(context)
        val autoBusyEnabled = busySettings.busyAutoAnswer
        if (autoBusyEnabled && updated.savedContact && callPhase == CallPhase.RINGING) {
            BusyCallManager.scheduleAutoHandle(context, updated.displayCaller)
        } else {
            if (autoBusyEnabled && !updated.savedContact) {
                Diag.i("busy-call: skipping auto-answer for unsaved caller notification (${updated.displayCaller})")
            }
            if (isJarvisActive(context)) {
                if (!isVoip) {
                    cancelPendingCallAnnounce()
                    announceIncomingCallIfNeeded(context, updated)
                } else if (deduper.shouldAnnounce("voip_call|$pkg|${updated.displayCaller}", System.currentTimeMillis())) {
                    announceIncomingCallNow(context, updated)
                }
            }
        }
        return true
    }

    /** Called by [NotificationWatch] when a notification disappears so stale VoIP call state is cleared. */
    fun onCallNotificationRemoved(context: Context, sbn: StatusBarNotification) {
        val removedKey = sbn.key
        var clearedCall = false
        synchronized(lock) {
            val cur = currentCall ?: return
            if (!cur.isVoip || cur.notificationKey != removedKey) return
            lastVoipNotificationRemovedAt = System.currentTimeMillis()
            if (answeringVoipInProgress) {
                // Keep snapshot briefly while verify loop inspects AudioManager / UI for ongoing transition.
                currentCall = cur.copy(answerAction = null, answerPendingIntent = null, notificationKey = null)
                return
            }
            currentCall = null
            callPhase = CallPhase.IDLE
            announcedCallCycle = false
            clearedCall = true
        }
        if (clearedCall) {
            Diag.i("incoming: VoIP call notification removed (${sbn.packageName}) — clearing call state")
            BusyCallManager.onCallEnded(context)
            VoiceSession.get(context).setInActiveCall(false)
        }
    }

    private fun resolveAppLabel(context: Context, pkg: String): String {
        val raw = runCatching {
            context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
        return IncomingFormatter.resolveAppName(pkg, raw)
    }

    @Suppress("DEPRECATION")
    private fun extractPendingIntentExtra(extras: android.os.Bundle?, key: String): PendingIntent? = runCatching {
        if (extras == null) return@runCatching null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelable(key, PendingIntent::class.java)
        } else {
            extras.getParcelable(key) as? PendingIntent
        }
    }.getOrNull()

    private fun sendPendingIntentSafely(pi: PendingIntent?): Boolean {
        if (pi == null) return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val opts = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                    )
                pi.send(null, 0, null, null, null, null, opts.toBundle())
            } else {
                pi.send()
            }
            true
        }.onFailure {
            Diag.w("incoming: PendingIntent.send failed (${it.javaClass.simpleName})")
        }.getOrDefault(false)
    }

    /** Records an incoming message notification and announces it proactively when JARVIS is active. */
    fun onMessageNotification(
        context: Context,
        packageName: String,
        appLabel: String,
        sender: String,
        rawSender: String,
        text: String,
        replyId: Int?,
        phoneNumber: String?,
        isGroup: Boolean,
        isCode: Boolean,
        isSuspicious: Boolean,
        atMillis: Long,
        announce: Boolean = true,
        eventType: NotificationEventType = NotificationEventType.MESSAGE,
    ) {
        if (IncomingFormatter.isBoilerplateText(text)) return
        if (!deduper.shouldAnnounce("msg|$packageName|$sender|$text", System.currentTimeMillis())) return

        val cleanApp = IncomingFormatter.resolveAppName(packageName, appLabel)
        val entry = MessageEntry(
            id = nextMsgId.getAndIncrement(),
            packageName = packageName,
            app = cleanApp,
            sender = sender,
            rawSender = rawSender,
            text = text,
            replyId = replyId,
            phoneNumber = phoneNumber,
            isGroup = isGroup,
            isCode = isCode,
            isSuspicious = isSuspicious,
            atMillis = atMillis,
            eventType = eventType,
        )
        synchronized(lock) {
            messages.add(entry)
            while (messages.size > MAX_MESSAGES) messages.removeAt(0)
        }
        if (!announce || !isJarvisActive(context)) return

        val spokenName = NotificationClassifier.cleanDisplayName(sender, fallback = cleanApp)
        val spoken = IncomingFormatter.messageAnnouncement(
            sender = spokenName,
            app = cleanApp,
            isCode = isCode,
            isSuspicious = isSuspicious,
            eventType = eventType,
        )
        val note = if (isSuspicious) {
            "Notification came from $cleanApp (NOT from Jarvis). Suspicious link from $spokenName (id=${entry.id}). " +
                "Warn the user in 1 short sentence that $spokenName sent a suspicious link on $cleanApp; do not open any app or link."
        } else {
            val typeDesc = eventType.shortLabel
            "Notification came from the app \"$cleanApp\" (NOT from Jarvis — never say Jarvis sent it!). " +
                "Type: $typeDesc. Clean display name: \"$spokenName\" (id=${entry.id}, reply_id=${replyId ?: "none"}). " +
                "Say ONLY the clean name naturally — NEVER read underscores, dashes, emojis, fancy symbols, or spell characters one by one. " +
                "Do NOT call it a \"message\" unless Type is \"message\"! " +
                "Say concisely in 1 short sentence: \"$spoken\" " +
                "Do NOT open any app. If the user asks for details, call read_latest_message and read it straight away."
        }
        deliverAnnouncement(context, note, spoken)
        Diag.i("incoming: announced ${eventType.shortLabel} on $cleanApp")
    }

    /** Returns the most recent incoming message (optionally matching [senderQuery] against sender or app), preferring unread ones when querying all. */
    fun latestMessage(senderQuery: String = ""): MessageEntry? = synchronized(lock) {
        val q = senderQuery.trim().lowercase()
        if (q.isNotEmpty()) {
            return messages.lastOrNull {
                Replies.sameName(it.sender.lowercase(), q) ||
                    q in it.sender.lowercase() ||
                    q in it.app.lowercase()
            }
        }
        messages.lastOrNull { !it.readAloud } ?: messages.lastOrNull()
    }

    fun markRead(id: Long) = synchronized(lock) {
        val idx = messages.indexOfFirst { it.id == id }
        if (idx >= 0) messages[idx] = messages[idx].copy(readAloud = true)
    }

    fun latestReplyId(): Int? = synchronized(lock) {
        messages.lastOrNull { it.replyId != null }?.replyId ?: Replies.latestId()
    }

    /** Answers a ringing cellular or VoIP call with honest verification for WhatsApp/VoIP. */
    @SuppressLint("MissingPermission")
    fun answerCall(context: Context): CallOutcome {
        val call = currentCall
        // 1. VoIP call (WhatsApp / WhatsApp Business / Telegram): NEVER claim answered without confirming transition!
        if (call?.isVoip == true) {
            return answerVoipCallWithVerification(context, call)
        }
        // 2. Cellular call via TelecomManager (API 26+)
        val hasAnswerPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) ==
            PackageManager.PERMISSION_GRANTED
        if (hasAnswerPerm) {
            val telecom = context.getSystemService(TelecomManager::class.java)
            val accepted = runCatching {
                @Suppress("DEPRECATION")
                telecom?.acceptRingingCall()
                true
            }.getOrDefault(false)
            if (accepted) {
                VoiceSession.get(context).silenceOutput()
                Diag.i("incoming: answered cellular call via TelecomManager")
                val who = call?.displayCaller ?: "Incoming"
                return CallOutcome.Done("$who ka call utha liya hai.")
            }
        }
        // 3. Dialer notification PendingIntent fallback
        call?.effectiveAnswerIntent?.let { pi ->
            if (sendPendingIntentSafely(pi)) {
                VoiceSession.get(context).silenceOutput()
                Diag.i("incoming: answered call via notification PendingIntent")
                return CallOutcome.Done("${call.displayCaller} ka call utha liya hai.")
            }
        }
        // 4. Accessibility UI fallback (works on VoIP and OEM dialers even without ANSWER_PHONE_CALLS)
        if (ControlService.instance?.tapCallButton(accept = true) == true) {
            VoiceSession.get(context).silenceOutput()
            Diag.i("incoming: answered call via Accessibility UI")
            val who = call?.displayCaller ?: "Incoming"
            return CallOutcome.Done("$who ka call utha liya hai.")
        }
        if (!hasAnswerPerm) {
            return CallOutcome.NeedsPermission(Manifest.permission.ANSWER_PHONE_CALLS)
        }
        return CallOutcome.Failed("Abhi koi incoming call nahi dikh rahi hai.")
    }

    private fun answerVoipCallWithVerification(context: Context, call: IncomingCall): CallOutcome {
        val isMainThread = Looper.myLooper() == Looper.getMainLooper()
        answeringVoipInProgress = true
        try {
            // Try 1: notification Answer PendingIntent (with API 34+ BAL opt-in)
            val intentSent = sendPendingIntentSafely(call.effectiveAnswerIntent)
            if (intentSent) {
                Diag.i("incoming: sent VoIP answer PendingIntent (${call.app}), verifying...")
                if (waitForVoipAnswerConfirmation(context, timeoutMs = if (isMainThread) 0L else 1_400L)) {
                    VoiceSession.get(context).silenceOutput()
                    synchronized(lock) { callPhase = CallPhase.ACTIVE }
                    Diag.i("incoming: VoIP call answer CONFIRMED via notification action (${call.app})")
                    return CallOutcome.Done("${call.app} par ${call.displayCaller} ka call utha liya hai.")
                }
            }

            // Try 2: Accessibility UI tap (bring fullScreenIntent forward first if available & still ringing)
            val control = ControlService.instance
            if (control != null) {
                if (!control.hasIncomingAnswerUiVisible() && call.fullScreenIntent != null) {
                    sendPendingIntentSafely(call.fullScreenIntent)
                    if (!isMainThread) runCatching { Thread.sleep(350L) }
                }
                if (control.tapCallButton(accept = true)) {
                    Diag.i("incoming: tapped VoIP answer control via Accessibility (${call.app}), verifying...")
                    if (waitForVoipAnswerConfirmation(context, timeoutMs = if (isMainThread) 0L else 1_400L)) {
                        VoiceSession.get(context).silenceOutput()
                        synchronized(lock) { callPhase = CallPhase.ACTIVE }
                        Diag.i("incoming: VoIP call answer CONFIRMED via Accessibility (${call.app})")
                        return CallOutcome.Done("${call.app} par ${call.displayCaller} ka call utha liya hai.")
                    }
                }
            }

            // Honest failure — NEVER claim we answered or start talking like a caller!
            val stillHasNotification = synchronized(lock) { currentCall?.notificationKey != null }
            if (!stillHasNotification && callPhase != CallPhase.ACTIVE) {
                synchronized(lock) {
                    currentCall = null
                    callPhase = CallPhase.IDLE
                    announcedCallCycle = false
                }
            }
            Diag.w("incoming: VoIP call (${call.app}) answer could NOT be confirmed — reporting failure honestly")
            return if (control == null) {
                CallOutcome.Failed("${call.app} call utha nahi paya. Android ne background answer block kiya ho sakta hai — Phone control (Accessibility) on karein ya call khud uthayein.")
            } else {
                CallOutcome.Failed("${call.app} call utha nahi paya — call abhi tak connect nahi hua hai. Kripya manually answer karein.")
            }
        } finally {
            answeringVoipInProgress = false
        }
    }

    private fun waitForVoipAnswerConfirmation(context: Context, timeoutMs: Long): Boolean {
        val audio = context.getSystemService(AudioManager::class.java)
        val control = ControlService.instance
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val mode = runCatching { audio?.mode ?: AudioManager.MODE_NORMAL }.getOrDefault(AudioManager.MODE_NORMAL)
            val audioActive = mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_IN_CALL
            val ringingStillPresent = synchronized(lock) { currentCall?.notificationKey != null && callPhase == CallPhase.RINGING }
            val incomingUiVisible = control?.hasIncomingAnswerUiVisible() == true
            val activeUiVisible = control?.isActiveCallUiVisible() == true
            val confirmed = IncomingFormatter.isVoipAnswerConfirmed(
                phaseIsActive = callPhase == CallPhase.ACTIVE,
                audioModeInCallOrComm = audioActive,
                incomingAnswerUiStillVisible = incomingUiVisible,
                activeCallUiVisible = activeUiVisible,
                ringingNotificationStillPresent = ringingStillPresent,
            )
            if (confirmed) return true
            if (System.currentTimeMillis() >= deadline) return false
            runCatching { Thread.sleep(150L) }.onFailure { return false }
        }
    }

    /** Rejects a ringing call or ends an active call. */
    @SuppressLint("MissingPermission")
    fun rejectCall(context: Context): CallOutcome {
        val call = currentCall
        // 1. VoIP call with captured Reject/Decline PendingIntent
        if (call?.isVoip == true && call.effectiveRejectIntent != null) {
            val sent = sendPendingIntentSafely(call.effectiveRejectIntent)
            if (sent) {
                synchronized(lock) {
                    callPhase = CallPhase.IDLE
                    currentCall = null
                    announcedCallCycle = false
                }
                BusyCallManager.onCallEnded(context)
                VoiceSession.get(context).setInActiveCall(false)
                Diag.i("incoming: rejected VoIP call via notification action")
                return CallOutcome.Done("${call.displayCaller} ka call reject kar diya.")
            }
        }
        // 2. Cellular call via TelecomManager.endCall() (API 28+)
        val hasAnswerPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) ==
            PackageManager.PERMISSION_GRANTED
        if (hasAnswerPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val telecom = context.getSystemService(TelecomManager::class.java)
            val ended = runCatching { telecom?.endCall() == true }.getOrDefault(false)
            if (ended) {
                synchronized(lock) {
                    callPhase = CallPhase.IDLE
                    currentCall = null
                    announcedCallCycle = false
                }
                BusyCallManager.onCallEnded(context)
                VoiceSession.get(context).setInActiveCall(false)
                Diag.i("incoming: rejected/ended call via TelecomManager")
                val who = call?.displayCaller?.let { "$it ka " } ?: ""
                return CallOutcome.Done("${who}call cut kar diya.")
            }
        }
        // 3. Dialer notification PendingIntent fallback
        call?.effectiveRejectIntent?.let { pi ->
            if (sendPendingIntentSafely(pi)) {
                synchronized(lock) {
                    callPhase = CallPhase.IDLE
                    currentCall = null
                    announcedCallCycle = false
                }
                BusyCallManager.onCallEnded(context)
                VoiceSession.get(context).setInActiveCall(false)
                Diag.i("incoming: rejected call via notification PendingIntent")
                return CallOutcome.Done("${call.displayCaller} ka call cut kar diya.")
            }
        }
        // 4. Accessibility UI fallback
        if (ControlService.instance?.tapCallButton(accept = false) == true) {
            synchronized(lock) {
                callPhase = CallPhase.IDLE
                currentCall = null
                announcedCallCycle = false
            }
            BusyCallManager.onCallEnded(context)
            VoiceSession.get(context).setInActiveCall(false)
            Diag.i("incoming: rejected call via Accessibility UI")
            val who = call?.displayCaller?.let { "$it ka " } ?: ""
            return CallOutcome.Done("${who}call cut kar diya.")
        }
        if (!hasAnswerPerm && call?.isVoip != true) {
            return CallOutcome.NeedsPermission(Manifest.permission.ANSWER_PHONE_CALLS)
        }
        return CallOutcome.Failed("Abhi koi call nahi chal rahi ya cut nahi ho saki.")
    }

    private fun scheduleFallbackCallAnnounce(context: Context) {
        cancelPendingCallAnnounce()
        val task = Runnable {
            val call = synchronized(lock) {
                if (callPhase != CallPhase.RINGING || announcedCallCycle) return@Runnable
                currentCall
            } ?: return@Runnable
            if (isJarvisActive(context)) announceIncomingCallIfNeeded(context, call)
        }
        pendingCallAnnounce = task
        main.postDelayed(task, NUMBER_WAIT_MS)
    }

    private fun cancelPendingCallAnnounce() {
        pendingCallAnnounce?.let(main::removeCallbacks)
        pendingCallAnnounce = null
    }

    private fun announceIncomingCallIfNeeded(context: Context, call: IncomingCall) {
        val shouldSpeak = synchronized(lock) {
            if (callPhase != CallPhase.RINGING || announcedCallCycle) return
            announcedCallCycle = true
            true
        }
        if (shouldSpeak) announceIncomingCallNow(context, call)
    }

    private fun announceIncomingCallNow(context: Context, call: IncomingCall) {
        val caller = call.displayCaller
        val busyMode = BusyCallManager.CALL_AI_TALK_ENABLED && Settings(context).busyCallMode
        val spoken = IncomingFormatter.callAnnouncement(caller, isVoip = call.isVoip, app = call.app) +
            if (busyMode) " Agar aap busy hain to boliye call utha ke baat karo." else ""
        val optionsPrompt = if (busyMode) {
            "ask whether to answer, let you answer and talk on their behalf, or reject it."
        } else {
            "ask whether to answer or reject it."
        }
        val appNote = if (call.isVoip) {
            "Incoming ${call.app} call right now from $caller. Immediately announce out loud who is calling and $optionsPrompt"
        } else {
            "Incoming phone call right now from $caller. Immediately announce out loud who is calling and $optionsPrompt"
        }
        deliverAnnouncement(context, appNote, spoken)
        Diag.i("incoming: announced call (voip=${call.isVoip})")
    }

    private fun deliverAnnouncement(context: Context, appNote: String, spokenFallback: String) {
        val appCtx = context.applicationContext
        main.post {
            val session = VoiceSession.get(appCtx)
            if (session.active && session.notifyIncoming(appNote)) {
                return@post
            }
            LocalTurn.get(appCtx).speak(spokenFallback)
        }
    }

    private const val NUMBER_WAIT_MS = 400L
    private const val MAX_MESSAGES = 15
}

/** Receives cellular phone ringing / answered / ended broadcasts while JARVIS process is active. */
class PhoneStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE)
        @Suppress("DEPRECATION")
        val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
        IncomingMonitor.onPhoneStateChanged(context.applicationContext, state, number)
    }
}
