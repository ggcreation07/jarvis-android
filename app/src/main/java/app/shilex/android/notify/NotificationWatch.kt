package app.shilex.android.notify

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import app.shilex.android.Diag

/**
 * Keeps the last notifications in memory so "what did I miss?" can be answered. Nothing is
 * stored on disk or logged (the log gets counts only), and nothing leaves the phone until the
 * user asks; then [Triage] sorts them and the model gets only its summary.
 */
class NotificationWatch : NotificationListenerService() {
    override fun onListenerConnected() {
        connected = true
        instance = this
        Diag.i("notifications: access on")
        runCatching { activeNotifications?.forEach { keep(it); note(it) } }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        if (IncomingMonitor.onCallNotification(this, sbn)) return
        note(sbn)
        keep(sbn)?.let { seen ->
            MessageWatch.posted(this, seen)
            notifyIncomingIfNeeded(sbn, seen)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        synchronized(active) { active.remove(sbn.key) }
        IncomingMonitor.onCallNotificationRemoved(this, sbn)
    }

    override fun onListenerDisconnected() {
        connected = false
        if (instance === this) instance = null
        Diag.w("notifications: listener disconnected")
        synchronized(active) { active.clear() }
        if (allowed(this)) {
            runCatching {
                requestRebind(ComponentName(this, NotificationWatch::class.java))
                Diag.i("notifications: requested auto-rebind")
            }.onFailure { Diag.w("notifications: auto-rebind failed (${it.javaClass.simpleName})") }
        }
    }

    /** The notification as the briefing reads it ([Briefing]): its messages, in memory only. */
    private fun note(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        val extras = n.extras
        val style = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) }.getOrNull()
        val rawLabel = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault("")
        val label = IncomingFormatter.resolveAppName(sbn.packageName, rawLabel)
        val ranking = Ranking()
        val silent = runCatching { currentRanking.getRanking(sbn.key, ranking) && ranking.importance < android.app.NotificationManager.IMPORTANCE_DEFAULT }.getOrDefault(false)
        val note = Briefing.Note(
            key = sbn.key,
            packageName = sbn.packageName,
            app = label,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
            text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty(),
            atMillis = sbn.postTime,
            conversation = style?.conversationTitle?.toString().orEmpty(),
            messages = style?.messages.orEmpty().map { Briefing.Msg(it.person?.name?.toString().orEmpty(), it.text?.toString().orEmpty(), it.timestamp) },
            groupSummary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            ongoing = sbn.isOngoing || n.category in BACKGROUND,
            silent = silent,
        )
        synchronized(active) { active[sbn.key] = note }
    }

    /** Remembers [sbn] and returns it as JARVIS keeps it, or null when it isn't kept. */
    private fun keep(sbn: StatusBarNotification): Seen? {
        val n = sbn.notification ?: return null
        if (sbn.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val extras = n.extras
        val rawLabel = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault("")
        val label = IncomingFormatter.resolveAppName(sbn.packageName, rawLabel)
        val group = extras.getBoolean(NotificationCompat.EXTRA_IS_GROUP_CONVERSATION) ||
            extras.getCharSequence(NotificationCompat.EXTRA_CONVERSATION_TITLE) != null
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val resolvedTitle = if (app.shilex.android.tools.ContactMatch.looksLikePhoneNumber(rawTitle)) {
            app.shilex.android.tools.ContactsReader(this).lookupName(rawTitle) ?: rawTitle
        } else {
            rawTitle
        }
        val rawText = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        val hasMessagingStyle = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) != null }.getOrDefault(false)
        val seen = Seen(
            packageName = sbn.packageName,
            app = label,
            title = resolvedTitle,
            text = rawText,
            atMillis = sbn.postTime,
            group = group,
            category = n.category.orEmpty(),
            hasMessagingStyle = hasMessagingStyle,
        ).let { s ->
            // Only people's own chats can be answered hands-free, never groups.
            if (group) s else s.copy(replyId = Replies.register(sbn.key, s.title.ifBlank { label }, label, sbn.packageName, n, sbn.postTime))
        }
        synchronized(recent) {
            recent.removeAll { it.atMillis < System.currentTimeMillis() - KEEP_MS }
            recent.add(seen)
            while (recent.size > MAX_KEPT) recent.removeAt(0)
        }
        return seen
    }

    private fun notifyIncomingIfNeeded(sbn: StatusBarNotification, seen: Seen) {
        val n = sbn.notification ?: return
        if (n.category in BACKGROUND) return
        val ranking = Ranking()
        val silent = runCatching { currentRanking.getRanking(sbn.key, ranking) && ranking.importance < android.app.NotificationManager.IMPORTANCE_DEFAULT }.getOrDefault(false)
        if (silent) return
        val item = Triage.classify(seen)
        val shouldAnnounce = item.kind == Triage.Kind.Needs ||
            item.kind == Triage.Kind.Code ||
            item.kind == Triage.Kind.Suspicious
        if (!shouldAnnounce && (seen.packageName == "android" || seen.packageName == "com.android.systemui" || seen.category == "promo")) return

        val style = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) }.getOrNull()
        val lastMsg = style?.messages?.lastOrNull()
        val classified = NotificationClassifier.classify(seen)
        val rawSender = lastMsg?.person?.name?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: classified.actor.ifBlank { seen.title.ifBlank { seen.app } }
        val numberIfPhone = rawSender.takeIf { app.shilex.android.tools.ContactMatch.looksLikePhoneNumber(it) }
        val resolvedSender = if (numberIfPhone != null) {
            app.shilex.android.tools.ContactsReader(this).lookupName(numberIfPhone) ?: rawSender
        } else {
            rawSender
        }
        val msgText = lastMsg?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: seen.text
        IncomingMonitor.onMessageNotification(
            context = this,
            packageName = seen.packageName,
            appLabel = seen.app,
            sender = resolvedSender,
            rawSender = rawSender,
            text = msgText,
            replyId = seen.replyId,
            phoneNumber = numberIfPhone,
            isGroup = seen.group,
            isCode = item.kind == Triage.Kind.Code,
            isSuspicious = item.kind == Triage.Kind.Suspicious,
            atMillis = seen.atMillis,
            announce = shouldAnnounce,
            eventType = classified.type,
        )
    }

    companion object {
        @Volatile var connected: Boolean = false
            private set

        @Volatile private var instance: NotificationWatch? = null

        /** Cancels dismissible non-ongoing notifications across apps. Returns count cleared, or -1 if access off. */
        fun cancelAllDismissible(): Int {
            val svc = instance ?: return -1
            return runCatching {
                val keys = svc.activeNotifications
                    ?.filter { !it.isOngoing && it.packageName != svc.packageName }
                    ?.map { it.key }
                    .orEmpty()
                if (keys.isEmpty()) return 0
                svc.cancelNotifications(keys.toTypedArray())
                keys.size
            }.getOrDefault(0)
        }

        private val recent = mutableListOf<Seen>()
        private val active = LinkedHashMap<String, Briefing.Note>()
        private val BACKGROUND = setOf(Notification.CATEGORY_SERVICE, Notification.CATEGORY_PROGRESS, Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_SYSTEM)

        /** Notifications showing now, for the briefing (reading them never removes them). */
        fun showing(): List<Briefing.Note> = synchronized(active) { active.values.toList() }
        private const val MAX_KEPT = 60
        private const val KEEP_MS = 12 * 60 * 60 * 1000L

        /** The kept notifications since [sinceMillis], oldest first. */
        fun since(sinceMillis: Long): List<Seen> = synchronized(recent) { recent.filter { it.atMillis >= sinceMillis } }

        fun clear() = synchronized(recent) { recent.clear() }

        /** Whether the user gave JARVIS notification access in Android settings. */
        fun allowed(context: Context): Boolean {
            val me = ComponentName(context, NotificationWatch::class.java).flattenToString()
            return Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty().split(':').contains(me)
        }

        /** Requests OS rebind if notification listener permission is enabled but Android disconnected the service. */
        fun ensureConnected(context: Context) {
            if (connected || !allowed(context)) return
            runCatching {
                requestRebind(ComponentName(context, NotificationWatch::class.java))
                Diag.i("notifications: ensureConnected triggered requestRebind")
            }.onFailure {
                Diag.w("notifications: ensureConnected failed (${it.javaClass.simpleName})")
            }
        }
    }
}
